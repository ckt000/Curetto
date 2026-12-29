package app.curetto.player.core.playback

import androidx.media3.common.MediaItem
import app.curetto.player.core.database.dao.PlayEventDao
import app.curetto.player.core.model.PlayEndReason
import app.curetto.player.core.model.PlayOrderMode
import app.curetto.player.core.model.TrackSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val REORDER_GUARD_TIMEOUT_MS = 2_000L

/** Tracks pending manually enqueued "Play next" items and prunes consumed entries. */
internal class ManualQueueTracker {
    private val counts = HashMap<Long, Int>()
    private var lastPruneIndex: Int = Int.MIN_VALUE

    fun snapshot(): Map<Long, Int> = counts

    fun increment(fileId: Long) {
        counts[fileId] = (counts[fileId] ?: 0) + 1
    }

    fun decrement(fileId: Long) {
        val current = counts[fileId] ?: return
        if (current <= 1) {
            counts.remove(fileId)
        } else {
            counts[fileId] = current - 1
        }
    }

    fun clear() {
        counts.clear()
        lastPruneIndex = Int.MIN_VALUE
    }

    fun pruneIfIndexChanged(queue: List<TrackSummary>, currentIndex: Int) {
        if (counts.isEmpty() || currentIndex < 0 || currentIndex == lastPruneIndex) return
        lastPruneIndex = currentIndex
        val upcomingCounts = HashMap<Long, Int>()
        if (currentIndex + 1 < queue.size) {
            for (index in currentIndex + 1 until queue.size) {
                val id = queue[index].fileId
                upcomingCounts[id] = (upcomingCounts[id] ?: 0) + 1
            }
        }
        val iterator = counts.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val available = upcomingCounts[entry.key] ?: 0
            if (available <= 0) {
                iterator.remove()
            } else if (entry.value > available) {
                entry.setValue(available)
            }
        }
    }
}

/**
 * Suppresses intermediate timeline snapshots while a multi-step live queue reorder is settling
 * across the Media3 service boundary.
 */
internal class PlaybackReorderGuard(private val scope: CoroutineScope) {
    private var expectedQueueIds: List<Long>? = null
    private var anchorFileId: Long = -1L
    private var awaitingServiceEvent: Boolean = false
    private var fallbackJob: Job? = null

    val isActive: Boolean
        get() = expectedQueueIds != null

    /** Returns true when the refresh should be ignored until the reordered timeline arrives. */
    fun shouldIgnoreRefresh(queue: List<TrackSummary>, fromServiceEvent: Boolean): Boolean {
        val guardIds = expectedQueueIds ?: return false
        if (awaitingServiceEvent && !fromServiceEvent) return true
        val ids = queue.map { it.fileId }
        if (ids != guardIds && ids.any { it == anchorFileId }) return true
        clear()
        return false
    }

    fun begin(expectedIds: List<Long>, anchorFileId: Long, onTimeout: () -> Unit) {
        expectedQueueIds = expectedIds
        this.anchorFileId = anchorFileId
        awaitingServiceEvent = true
        fallbackJob?.cancel()
        fallbackJob = scope.launch {
            delay(REORDER_GUARD_TIMEOUT_MS)
            if (expectedQueueIds === expectedIds) {
                clear()
                onTimeout()
            }
        }
    }

    fun clear() {
        fallbackJob?.cancel()
        fallbackJob = null
        expectedQueueIds = null
        anchorFileId = -1L
        awaitingServiceEvent = false
    }
}

internal sealed interface LiveReorderPlan {
    val currentFileId: Long
    val keepNextFileId: Long?
    val expectedIds: List<Long>

    data class Sequential(
        override val currentFileId: Long,
        override val keepNextFileId: Long?,
        override val expectedIds: List<Long>,
        val beforeItems: List<MediaItem>,
        val afterItems: List<MediaItem>
    ) : LiveReorderPlan

    data class Reordered(
        override val currentFileId: Long,
        override val keepNextFileId: Long?,
        override val expectedIds: List<Long>,
        val upcomingTracks: List<TrackSummary>,
        val upcomingItems: List<MediaItem>
    ) : LiveReorderPlan
}

/**
 * Computes queue orderings and live reorder plans using recent play-event signals without
 * mutating the [androidx.media3.session.MediaController].
 */
internal class PlaybackQueueOrderer(
    private val playEventDao: PlayEventDao,
    private val smartQueueRanker: SmartQueueRanker
) {
    suspend fun orderTracksForPlay(
        tracks: List<TrackSummary>,
        safeStartIndex: Int,
        mode: PlayOrderMode
    ): List<TrackSummary> = when (mode) {
        PlayOrderMode.SEQUENTIAL -> tracks
        PlayOrderMode.SHUFFLE -> {
            val selected = tracks[safeStartIndex]
            val remaining = tracks.filterIndexed { index, _ -> index != safeStartIndex }
            val (recentFps, recentSemanticKeys) = loadRecentPlaySets()
            listOf(selected) + QueueSpacer.shuffleWithRecentDeprioritization(
                tracks = remaining,
                recentFingerprints = recentFps,
                recentSemanticKeys = recentSemanticKeys,
                anchorTracks = listOf(selected)
            )
        }
        PlayOrderMode.SMART_PICK -> {
            val selected = tracks[safeStartIndex]
            val remaining = tracks.filterIndexed { index, _ -> index != safeStartIndex }
            val signals = loadSmartPickSignals()
            listOf(selected) + smartQueueRanker.rank(
                tracks = remaining,
                signals = signals,
                anchorTracks = listOf(selected)
            )
        }
    }

    suspend fun orderTracksForRandom(
        tracks: List<TrackSummary>,
        smartPick: Boolean
    ): List<TrackSummary> = if (smartPick) {
        val signals = loadSmartPickSignals()
        smartQueueRanker.rank(tracks, signals)
    } else {
        val (recentFps, recentSemanticKeys) = loadRecentPlaySets()
        QueueSpacer.shuffleWithRecentDeprioritization(
            tracks = tracks,
            recentFingerprints = recentFps,
            recentSemanticKeys = recentSemanticKeys
        )
    }

    suspend fun prepareLiveReorder(
        visibleQueue: List<TrackSummary>,
        currentIdx: Int,
        originalSnapshot: List<TrackSummary>,
        manuallyQueuedCounts: Map<Long, Int>,
        mode: PlayOrderMode
    ): LiveReorderPlan? {
        val currentTrack = visibleQueue.getOrNull(currentIdx) ?: return null
        val currentFileId = currentTrack.fileId
        // Keep the pre-buffered next track in place whenever it already matches the target order.
        val nextFileId = visibleQueue.getOrNull(currentIdx + 1)?.fileId

        // Preserve manually enqueued "Play next" items in their exact live order after current.
        val upcomingLive = if (currentIdx + 1 < visibleQueue.size) {
            visibleQueue.subList(currentIdx + 1, visibleQueue.size)
        } else {
            emptyList()
        }
        val pendingManual = manuallyQueuedCounts.toMutableMap()
        val preservedManualNext = mutableListOf<TrackSummary>()
        val consumedManualCounts = HashMap<Long, Int>()
        if (pendingManual.isNotEmpty()) {
            for (track in upcomingLive) {
                val remaining = pendingManual[track.fileId] ?: continue
                if (remaining > 0) {
                    if (remaining == 1) {
                        pendingManual.remove(track.fileId)
                    } else {
                        pendingManual[track.fileId] = remaining - 1
                    }
                    preservedManualNext += track
                    consumedManualCounts[track.fileId] =
                        (consumedManualCounts[track.fileId] ?: 0) + 1
                }
            }
        }

        val dropBudget = consumedManualCounts.toMutableMap()
        fun removeOneOccurrencePerCount(source: List<TrackSummary>): List<TrackSummary> {
            if (dropBudget.isEmpty()) return source
            return source.filter { track ->
                val remaining = dropBudget[track.fileId] ?: return@filter true
                if (remaining <= 1) {
                    dropBudget.remove(track.fileId)
                } else {
                    dropBudget[track.fileId] = remaining - 1
                }
                false
            }
        }

        if (mode == PlayOrderMode.SEQUENTIAL) {
            val originalIndex = originalSnapshot.indexOfFirst { it.fileId == currentFileId }
            if (originalIndex < 0) return null
            // Consume manual-next duplicates from upcoming tracks first, then earlier ones.
            val after = removeOneOccurrencePerCount(
                originalSnapshot.subList(originalIndex + 1, originalSnapshot.size)
            )
            val before = removeOneOccurrencePerCount(originalSnapshot.subList(0, originalIndex))
            val targetUpcoming = preservedManualNext + after
            val keepNextFileId = nextFileId?.takeIf { id ->
                targetUpcoming.firstOrNull()?.fileId == id
            }
            val combinedAfter = if (keepNextFileId != null) {
                targetUpcoming.drop(1)
            } else {
                targetUpcoming
            }
            val items = withContext(Dispatchers.Default) {
                val beforeItems = before.map { track -> track.toMediaItem() }
                val afterItems = combinedAfter.map { track -> track.toMediaItem() }
                beforeItems to afterItems
            }
            return LiveReorderPlan.Sequential(
                currentFileId = currentFileId,
                keepNextFileId = keepNextFileId,
                expectedIds = before.map { track -> track.fileId } +
                    currentFileId +
                    listOfNotNull(keepNextFileId) +
                    combinedAfter.map { track -> track.fileId },
                beforeItems = items.first,
                afterItems = items.second
            )
        }

        val candidates = removeOneOccurrencePerCount(
            originalSnapshot.dropOneFileId(currentFileId)
        )
        val anchorTracks = listOf(currentTrack) + preservedManualNext
        val ordered = withContext(Dispatchers.Default) {
            val reorderedCandidates = when (mode) {
                PlayOrderMode.SHUFFLE -> {
                    val (recentFps, recentSemanticKeys) = loadRecentPlaySets()
                    QueueSpacer.shuffleWithRecentDeprioritization(
                        tracks = candidates,
                        recentFingerprints = recentFps,
                        recentSemanticKeys = recentSemanticKeys,
                        anchorTracks = anchorTracks
                    )
                }
                PlayOrderMode.SMART_PICK -> {
                    val signals = loadSmartPickSignals()
                    smartQueueRanker.rank(
                        tracks = candidates,
                        signals = signals,
                        anchorTracks = anchorTracks
                    )
                }
                PlayOrderMode.SEQUENTIAL -> emptyList()
            }
            val finalUpcoming = (preservedManualNext + reorderedCandidates)
                .dropOneFileId(nextFileId)
            finalUpcoming to finalUpcoming.map { track -> track.toMediaItem() }
        }
        return LiveReorderPlan.Reordered(
            currentFileId = currentFileId,
            keepNextFileId = nextFileId,
            expectedIds = listOf(currentFileId) +
                listOfNotNull(nextFileId) +
                ordered.first.map { track -> track.fileId },
            upcomingTracks = ordered.first,
            upcomingItems = ordered.second
        )
    }

    private suspend fun loadSmartPickSignals(nowMs: Long = System.currentTimeMillis()) =
        playEventDao.getSmartPickSignals(nowMs - SmartQueueRanker.SIGNAL_WINDOW_MS)

    private suspend fun loadRecentPlaySets(
        nowMs: Long = System.currentTimeMillis()
    ): Pair<Set<String>, Set<String>> {
        val recentSignals = playEventDao.getSmartPickSignals(
            nowMs - SmartQueueRanker.RECENT_COOLDOWN_WINDOW_MS
        )
        val fingerprints = HashSet<String>()
        val semanticKeys = HashSet<String>()
        for (signal in recentSignals) {
            val isExplicitSkip = !signal.isValidPlay &&
                signal.endReason == PlayEndReason.SKIPPED.name
            if (signal.isValidPlay || signal.isManualSelection || isExplicitSkip) {
                if (signal.trackFingerprint.isNotBlank()) {
                    fingerprints.add(signal.trackFingerprint)
                }
                if (signal.semanticKey.isNotBlank()) {
                    semanticKeys.add(signal.semanticKey)
                }
            }
        }
        return fingerprints to semanticKeys
    }
}
