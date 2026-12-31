package app.curetto.player.core.playback

import android.util.Log
import app.curetto.player.core.database.dao.TrackDao
import app.curetto.player.core.database.toSummary
import app.curetto.player.core.datastore.LocalDeviceStateStore
import app.curetto.player.core.datastore.SavedPlaybackQueue
import app.curetto.player.core.model.PlayOrderMode
import app.curetto.player.core.model.PlaybackState
import app.curetto.player.core.model.RepeatMode
import app.curetto.player.core.model.TrackSummary
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class RestoredPlaybackQueue(
    val queue: List<TrackSummary>,
    val currentIndex: Int,
    val orderMode: PlayOrderMode,
    val repeatMode: RepeatMode,
    val currentTrack: TrackSummary,
    val originalQueue: List<TrackSummary>,
    val positionMs: Long = 0L,
    val manualQueueCounts: Map<Long, Int> = emptyMap()
)

internal sealed interface SavedQueueLoadResult {
    data object Empty : SavedQueueLoadResult

    data object Stale : SavedQueueLoadResult

    data class Restored(val queue: RestoredPlaybackQueue) : SavedQueueLoadResult
}

internal suspend fun loadSavedPlaybackQueue(
    localDeviceStateStore: LocalDeviceStateStore,
    trackDao: TrackDao
): SavedQueueLoadResult {
    val saved = withContext(Dispatchers.IO) {
        localDeviceStateStore.getLastPlaybackQueue()
    } ?: return SavedQueueLoadResult.Empty
    val (restoredQueue, originalQueue) = withContext(Dispatchers.IO) {
        val uniqueIds = (saved.fileIds + saved.originalFileIds).distinct()
        val byId = trackDao.getVisibleTrackProjectionsByIds(uniqueIds)
            .associateBy { projection -> projection.fileId }
        val queue = saved.fileIds.mapNotNull { fileId -> byId[fileId]?.toSummary() }
        val original = saved.originalFileIds
            .mapNotNull { fileId -> byId[fileId]?.toSummary() }
            .ifEmpty { queue }
        queue to original
    }
    if (restoredQueue.isEmpty()) return SavedQueueLoadResult.Stale
    val orderMode = PlayOrderMode.entries.firstOrNull { it.name == saved.playOrderMode }
        ?: PlayOrderMode.SEQUENTIAL
    val repeatMode = RepeatMode.entries.firstOrNull { it.name == saved.repeatMode }
        ?: RepeatMode.OFF
    val resolvedIndex = if (saved.currentIndex in restoredQueue.indices &&
        restoredQueue[saved.currentIndex].fileId == saved.currentFileId
    ) {
        saved.currentIndex
    } else {
        restoredQueue.indexOfFirst { it.fileId == saved.currentFileId }
            .takeIf { it >= 0 }
            ?: 0
    }
    val currentTrack = restoredQueue[resolvedIndex]
    val restoredPositionMs = if (currentTrack.fileId == saved.currentFileId) {
        if (currentTrack.durationMs > 0L) {
            saved.positionMs.coerceIn(0L, currentTrack.durationMs)
        } else {
            saved.positionMs.coerceAtLeast(0L)
        }
    } else {
        0L
    }
    return SavedQueueLoadResult.Restored(
        RestoredPlaybackQueue(
            queue = restoredQueue,
            currentIndex = resolvedIndex,
            orderMode = orderMode,
            repeatMode = repeatMode,
            currentTrack = currentTrack,
            originalQueue = originalQueue,
            positionMs = restoredPositionMs,
            manualQueueCounts = saved.manualQueueCounts.filterValues { it > 0 }
        )
    )
}

/**
 * Serializes playback queue persistence off the main thread and coalesces redundant writes
 * by comparing the latest state against the last successfully queued snapshot.
 */
internal class PlaybackQueuePersistence(
    private val scope: CoroutineScope,
    private val localDeviceStateStore: LocalDeviceStateStore,
    private val trackDao: TrackDao,
    private val canClearQueue: () -> Boolean
) {
    private val persistChannel = Channel<PersistCommand>(Channel.UNLIMITED)
    private var latestPersistSeq: Long = 0L
    private var lastPersistedQueueIds: List<Long> = emptyList()
    private var lastPersistedOriginalQueueIds: List<Long> = emptyList()
    private var lastPersistedCurrentFileId: Long? = null
    private var lastPersistedCurrentIndex: Int = -1
    private var lastPersistedOrderMode: PlayOrderMode? = null
    private var lastPersistedRepeatMode: RepeatMode? = null
    private var lastPersistedPositionMs: Long = -1L
    private var lastPersistedManualQueueCounts: Map<Long, Int> = emptyMap()
    private var lastPersistedQueue: List<TrackSummary>? = null
    private var lastPersistedOriginalQueue: List<TrackSummary>? = null
    private var clearRetryPending: Boolean = false

    fun start() {
        scope.launch(Dispatchers.IO) {
            for (command in persistChannel) {
                try {
                    executePersistCommand(command)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Exception) {
                    Log.w(TAG, "Unable to persist playback queue state", error)
                    if (command.seq != null) {
                        withContext(Dispatchers.Main.immediate) {
                            if (command.seq == latestPersistSeq) {
                                resetSnapshot()
                                if (command is PersistCommand.ClearQueue) {
                                    clearRetryPending = true
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun resetSnapshot() {
        lastPersistedQueue = null
        lastPersistedOriginalQueue = null
        lastPersistedQueueIds = emptyList()
        lastPersistedOriginalQueueIds = emptyList()
        lastPersistedCurrentFileId = null
        lastPersistedCurrentIndex = -1
        lastPersistedOrderMode = null
        lastPersistedRepeatMode = null
        lastPersistedPositionMs = -1L
        lastPersistedManualQueueCounts = emptyMap()
    }

    fun clearPersistedQueue() {
        val seq = ++latestPersistSeq
        clearRetryPending = false
        resetSnapshot()
        persistChannel.trySend(
            PersistCommand.ClearQueue(seq = seq, onlyIfNoLocalInteraction = false)
        )
    }

    fun markRestored(restored: RestoredPlaybackQueue) {
        clearRetryPending = false
        lastPersistedQueueIds = restored.queue.map { it.fileId }
        lastPersistedOriginalQueueIds = restored.originalQueue.map { it.fileId }
        lastPersistedCurrentFileId = restored.currentTrack.fileId
        lastPersistedCurrentIndex = restored.currentIndex
        lastPersistedOrderMode = restored.orderMode
        lastPersistedRepeatMode = restored.repeatMode
        lastPersistedPositionMs = restored.positionMs.coerceAtLeast(0L)
        lastPersistedManualQueueCounts = restored.manualQueueCounts.toMap()
        lastPersistedQueue = restored.queue
        lastPersistedOriginalQueue = restored.originalQueue
    }

    suspend fun loadSavedQueue(canRestore: () -> Boolean): RestoredPlaybackQueue? {
        if (!canRestore()) return null
        return when (val result = loadSavedPlaybackQueue(localDeviceStateStore, trackDao)) {
            SavedQueueLoadResult.Empty -> null
            SavedQueueLoadResult.Stale -> {
                if (canRestore()) {
                    persistChannel.trySend(
                        PersistCommand.ClearQueue(seq = null, onlyIfNoLocalInteraction = true)
                    )
                }
                null
            }
            is SavedQueueLoadResult.Restored -> if (canRestore()) result.queue else null
        }
    }

    fun persistSnapshot(
        state: PlaybackState,
        originalQueue: List<TrackSummary>,
        manualQueueCounts: Map<Long, Int> = emptyMap()
    ) {
        val currentId = state.currentTrack?.fileId
        val currentIndex = state.currentIndex
        val orderMode = state.playOrderMode
        val repeatMode = state.repeatMode
        val positionMs = state.positionMs.coerceAtLeast(0L)
        val manualCountsSnapshot = if (manualQueueCounts.isEmpty()) {
            emptyMap()
        } else {
            manualQueueCounts.filterValues { it > 0 }
        }
        if (state.queue === lastPersistedQueue && originalQueue === lastPersistedOriginalQueue) {
            if (lastPersistedQueueIds.isNotEmpty()) {
                persistCurrentAndModes(
                    currentId = currentId,
                    currentIndex = currentIndex,
                    orderMode = orderMode,
                    repeatMode = repeatMode,
                    positionMs = positionMs,
                    isPlaying = state.isPlaying,
                    manualQueueCounts = manualCountsSnapshot
                )
                return
            }
            if (!clearRetryPending) {
                return
            }
        }
        val ids = state.queue.map { track -> track.fileId }
        if (ids.isEmpty()) {
            lastPersistedQueue = state.queue
            lastPersistedOriginalQueue = originalQueue
            if (clearRetryPending ||
                lastPersistedQueueIds.isNotEmpty() ||
                lastPersistedOriginalQueueIds.isNotEmpty()
            ) {
                val seq = ++latestPersistSeq
                clearRetryPending = false
                lastPersistedQueueIds = emptyList()
                lastPersistedOriginalQueueIds = emptyList()
                lastPersistedCurrentFileId = null
                lastPersistedCurrentIndex = -1
                lastPersistedOrderMode = null
                lastPersistedRepeatMode = null
                lastPersistedPositionMs = -1L
                lastPersistedManualQueueCounts = emptyMap()
                persistChannel.trySend(
                    PersistCommand.ClearQueue(seq = seq, onlyIfNoLocalInteraction = false)
                )
            }
            return
        }
        val originalIds = originalQueue.map { track -> track.fileId }
        if (ids != lastPersistedQueueIds || originalIds != lastPersistedOriginalQueueIds) {
            val seq = ++latestPersistSeq
            clearRetryPending = false
            val resolvedCurrentId = currentId ?: ids.first()
            lastPersistedQueue = state.queue
            lastPersistedOriginalQueue = originalQueue
            lastPersistedQueueIds = ids
            lastPersistedOriginalQueueIds = originalIds
            lastPersistedCurrentFileId = resolvedCurrentId
            lastPersistedCurrentIndex = currentIndex
            lastPersistedOrderMode = orderMode
            lastPersistedRepeatMode = repeatMode
            lastPersistedPositionMs = positionMs
            lastPersistedManualQueueCounts = manualCountsSnapshot
            val savedQueue = SavedPlaybackQueue(
                fileIds = ids,
                currentFileId = resolvedCurrentId,
                playOrderMode = orderMode.name,
                repeatMode = repeatMode.name,
                currentIndex = currentIndex,
                originalFileIds = originalIds,
                positionMs = positionMs,
                manualQueueCounts = manualCountsSnapshot
            )
            persistChannel.trySend(
                PersistCommand.SaveQueue(seq = seq, queue = savedQueue)
            )
            return
        }
        lastPersistedQueue = state.queue
        lastPersistedOriginalQueue = originalQueue
        persistCurrentAndModes(
            currentId = currentId,
            currentIndex = currentIndex,
            orderMode = orderMode,
            repeatMode = repeatMode,
            positionMs = positionMs,
            isPlaying = state.isPlaying,
            manualQueueCounts = manualCountsSnapshot
        )
    }

    private suspend fun executePersistCommand(command: PersistCommand) {
        when (command) {
            is PersistCommand.SaveQueue -> {
                localDeviceStateStore.saveLastPlaybackQueue(command.queue)
            }
            is PersistCommand.UpdateState -> {
                localDeviceStateStore.updateLastQueueState(
                    currentFileId = command.currentFileId,
                    currentIndex = command.currentIndex,
                    playOrderMode = command.orderMode,
                    repeatMode = command.repeatMode,
                    positionMs = command.positionMs,
                    manualQueueCounts = command.manualQueueCounts
                )
            }
            is PersistCommand.ClearQueue -> {
                val shouldClear = if (command.onlyIfNoLocalInteraction) {
                    withContext(Dispatchers.Main.immediate) { canClearQueue() }
                } else {
                    true
                }
                if (shouldClear) {
                    localDeviceStateStore.saveLastPlaybackQueue(null)
                }
            }
        }
    }

    private fun persistCurrentAndModes(
        currentId: Long?,
        currentIndex: Int,
        orderMode: PlayOrderMode,
        repeatMode: RepeatMode,
        positionMs: Long,
        isPlaying: Boolean,
        manualQueueCounts: Map<Long, Int> = emptyMap()
    ) {
        val resolvedCurrentId = currentId ?: return
        val metadataChanged = resolvedCurrentId != lastPersistedCurrentFileId ||
            currentIndex != lastPersistedCurrentIndex ||
            orderMode != lastPersistedOrderMode ||
            repeatMode != lastPersistedRepeatMode
        val manualCountsChanged = manualQueueCounts != lastPersistedManualQueueCounts
        val positionChanged = if (isPlaying) {
            lastPersistedPositionMs < 0L ||
                abs(positionMs - lastPersistedPositionMs) >= POSITION_CHECKPOINT_INTERVAL_MS
        } else {
            positionMs != lastPersistedPositionMs
        }
        if (metadataChanged || manualCountsChanged || positionChanged) {
            val seq = ++latestPersistSeq
            lastPersistedCurrentFileId = resolvedCurrentId
            lastPersistedCurrentIndex = currentIndex
            lastPersistedOrderMode = orderMode
            lastPersistedRepeatMode = repeatMode
            lastPersistedPositionMs = positionMs
            if (manualCountsChanged) {
                lastPersistedManualQueueCounts = manualQueueCounts
            }
            persistChannel.trySend(
                PersistCommand.UpdateState(
                    seq = seq,
                    currentFileId = resolvedCurrentId,
                    currentIndex = currentIndex,
                    orderMode = orderMode,
                    repeatMode = repeatMode,
                    positionMs = positionMs,
                    manualQueueCounts = if (manualCountsChanged) manualQueueCounts else null
                )
            )
        }
    }

    private sealed interface PersistCommand {
        val seq: Long?

        data class SaveQueue(override val seq: Long, val queue: SavedPlaybackQueue) : PersistCommand

        data class UpdateState(
            override val seq: Long,
            val currentFileId: Long,
            val currentIndex: Int,
            val orderMode: PlayOrderMode,
            val repeatMode: RepeatMode,
            val positionMs: Long,
            val manualQueueCounts: Map<Long, Int>? = null
        ) : PersistCommand

        data class ClearQueue(override val seq: Long?, val onlyIfNoLocalInteraction: Boolean) :
            PersistCommand
    }

    private companion object {
        const val TAG = "PlayerGateway"
        const val POSITION_CHECKPOINT_INTERVAL_MS = 10_000L
    }
}
