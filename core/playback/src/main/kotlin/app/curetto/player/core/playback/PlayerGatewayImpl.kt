package app.curetto.player.core.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import app.curetto.player.core.database.dao.PlayEventDao
import app.curetto.player.core.database.dao.TrackDao
import app.curetto.player.core.database.toSummary
import app.curetto.player.core.datastore.LocalDeviceStateStore
import app.curetto.player.core.datastore.SavedPlaybackQueue
import app.curetto.player.core.model.PlayEndReason
import app.curetto.player.core.model.PlayOrderMode
import app.curetto.player.core.model.PlaybackState
import app.curetto.player.core.model.PlayerGateway
import app.curetto.player.core.model.RepeatMode
import app.curetto.player.core.model.TrackSummary
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * UI-facing implementation of [PlayerGateway]. It never touches ExoPlayer directly: all
 * commands and state observation go through a lazily connected Media3 [MediaController].
 *
 * Every controller interaction is marshalled onto the main thread because Media3 requires it.
 * The queue is mirrored from the controller's media items, with a small side map of the full
 * [TrackSummary] objects that were handed to [playTracks]/[enqueueNext]; if an item is not in
 * that map (for example when the queue was changed through another controller) it is
 * reconstructed from the MediaItem metadata and extras.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class PlayerGatewayImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sleepTimerCoordinator: SleepTimerCoordinator,
    private val playEventDao: PlayEventDao,
    private val trackDao: TrackDao,
    private val localDeviceStateStore: LocalDeviceStateStore
) : PlayerGateway {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connectMutex = Mutex()
    private val persistMutex = Mutex()
    private val reorderMutex = Mutex()
    private val knownTracks = HashMap<String, TrackSummary>()
    private var currentController: MediaController? = null
    private val mutablePlayerState = MutableStateFlow(PlaybackState())
    private val smartQueueRanker = SmartQueueRanker()
    private var originalQueue: List<TrackSummary> = emptyList()
    private val manuallyQueuedFileIds = mutableSetOf<Long>()
    private var currentOrderMode: PlayOrderMode = PlayOrderMode.SEQUENTIAL
    private var lastObservedQueueIndex: Int = -1
    private var wrapReorderJob: Job? = null
    private var reorderExpectedQueueIds: List<Long>? = null
    private var reorderAnchorFileId: Long = -1L
    private var reorderFallbackJob: Job? = null
    private var lastManualPruneIndex: Int = Int.MIN_VALUE
    private var pendingRestoredQueue: Boolean = false
    private var hasLocalQueueInteraction: Boolean = false
    private var lastPersistedQueueIds: List<Long> = emptyList()
    private var lastPersistedCurrentFileId: Long? = null
    private var lastPersistedOrderMode: PlayOrderMode? = null
    private var lastPersistedRepeatMode: RepeatMode? = null
    private var lastPersistedQueue: List<TrackSummary>? = null

    private val hasPlaybackSubscribers = MutableStateFlow(false)

    override val playbackState: StateFlow<PlaybackState> =
        combine(mutablePlayerState, sleepTimerCoordinator.state) { state, sleepTimer ->
            state.copy(sleepTimer = sleepTimer)
        }.onStart {
            hasPlaybackSubscribers.value = true
        }.onCompletion {
            hasPlaybackSubscribers.value = false
        }.stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = mutablePlayerState.value.copy(
                sleepTimer = sleepTimerCoordinator.state.value
            )
        )

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val controller = currentController ?: return
            if (player !== controller) return
            val queueChanged = events.contains(Player.EVENT_TIMELINE_CHANGED)
            refreshState(controller, rebuildQueue = queueChanged)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val controller = currentController ?: return
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) return
            val count = controller.mediaItemCount
            val newIndex = controller.currentMediaItemIndex
            val wrappedToStart = count > 2 &&
                lastObservedQueueIndex == count - 1 &&
                newIndex == 0 &&
                controller.repeatMode == Player.REPEAT_MODE_ALL
            if (!wrappedToStart || currentOrderMode == PlayOrderMode.SEQUENTIAL) return
            wrapReorderJob?.cancel()
            val modeToApply = currentOrderMode
            wrapReorderJob = scope.launch {
                reorderMutex.withLock {
                    if (currentController !== controller || currentOrderMode != modeToApply) {
                        return@withLock
                    }
                    reorderLiveQueueLocked(controller, modeToApply)
                }
                if (currentController === controller) {
                    refreshState(controller, rebuildQueue = true)
                    persistSnapshot(mutablePlayerState.value)
                }
            }
        }
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            val wasCurrent = currentController === controller
            releaseController(controller)
            if (!wasCurrent) return
            cancelPendingReorder()
            pendingRestoredQueue = false
            knownTracks.clear()
            manuallyQueuedFileIds.clear()
            originalQueue = emptyList()
            lastObservedQueueIndex = -1
            lastManualPruneIndex = Int.MIN_VALUE
            currentOrderMode = PlayOrderMode.SEQUENTIAL
            hasLocalQueueInteraction = false
            mutablePlayerState.value = PlaybackState()
            scope.launch { restoreLastQueue() }
        }
    }

    init {
        scope.launch {
            combine(
                mutablePlayerState.map { state -> state.isPlaying }.distinctUntilChanged(),
                hasPlaybackSubscribers
            ) { isPlaying, subscribed -> isPlaying && subscribed }
                .distinctUntilChanged()
                .flatMapLatest { active ->
                    if (active) positionTicker() else emptyFlow<Unit>()
                }
                .collect {
                    val controller = currentController ?: return@collect
                    if (controller.isPlaying) {
                        refreshState(controller, rebuildQueue = false)
                    }
                }
        }
        scope.launch {
            restoreLastQueue()
        }
    }

    private fun positionTicker(): Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(POSITION_POLL_INTERVAL_MS)
        }
    }

    private suspend fun restoreLastQueue() {
        val saved = withContext(Dispatchers.IO) {
            localDeviceStateStore.getLastPlaybackQueue()
        } ?: return
        if (hasLocalQueueInteraction ||
            currentController != null ||
            mutablePlayerState.value.queue.isNotEmpty()
        ) {
            return
        }
        val restoredQueue = withContext(Dispatchers.IO) {
            val byId = trackDao.getAllTrackProjections()
                .associateBy { projection -> projection.fileId }
            saved.fileIds.mapNotNull { fileId -> byId[fileId]?.toSummary() }
        }
        if (restoredQueue.isEmpty()) {
            if (!hasLocalQueueInteraction &&
                currentController == null &&
                mutablePlayerState.value.queue.isEmpty()
            ) {
                withContext(Dispatchers.IO) {
                    localDeviceStateStore.saveLastPlaybackQueue(null)
                }
            }
            return
        }
        if (hasLocalQueueInteraction ||
            currentController != null ||
            mutablePlayerState.value.queue.isNotEmpty()
        ) {
            return
        }
        val orderMode = PlayOrderMode.entries.firstOrNull { it.name == saved.playOrderMode }
            ?: PlayOrderMode.SEQUENTIAL
        val repeatMode = RepeatMode.entries.firstOrNull { it.name == saved.repeatMode }
            ?: RepeatMode.OFF
        val resolvedIndex = restoredQueue
            .indexOfFirst { it.fileId == saved.currentFileId }
            .takeIf { it >= 0 }
            ?: 0
        val currentTrack = restoredQueue[resolvedIndex]
        knownTracks.clear()
        restoredQueue.forEach { track ->
            knownTracks[track.fileId.toString()] = track
        }
        originalQueue = restoredQueue
        currentOrderMode = orderMode
        pendingRestoredQueue = true
        lastPersistedQueueIds = restoredQueue.map { it.fileId }
        lastPersistedCurrentFileId = currentTrack.fileId
        lastPersistedOrderMode = orderMode
        lastPersistedRepeatMode = repeatMode
        lastPersistedQueue = restoredQueue
        mutablePlayerState.value = PlaybackState(
            currentTrack = currentTrack,
            queue = restoredQueue,
            currentIndex = resolvedIndex,
            isPlaying = false,
            positionMs = 0L,
            durationMs = currentTrack.durationMs,
            repeatMode = repeatMode,
            playOrderMode = orderMode,
            shuffleEnabled = orderMode != PlayOrderMode.SEQUENTIAL
        )
    }

    override suspend fun playTracks(
        tracks: List<TrackSummary>,
        startIndex: Int,
        isManualSelection: Boolean,
        orderMode: PlayOrderMode?
    ) {
        if (tracks.isEmpty()) return
        val snapshotTracks = tracks.toList()
        withContext(Dispatchers.Main.immediate) {
            val mode = orderMode ?: currentOrderMode
            val safeStartIndex = startIndex.coerceIn(0, snapshotTracks.lastIndex)
            val orderedTracks = withContext(Dispatchers.Default) {
                when (mode) {
                    PlayOrderMode.SEQUENTIAL -> snapshotTracks
                    PlayOrderMode.SHUFFLE -> {
                        val selected = snapshotTracks[safeStartIndex]
                        val remaining = snapshotTracks.filterIndexed { index, _ ->
                            index != safeStartIndex
                        }
                        val (recentFps, recentSemanticKeys) = loadRecentPlaySets()
                        listOf(selected) + QueueSpacer.shuffleWithRecentDeprioritization(
                            tracks = remaining,
                            recentFingerprints = recentFps,
                            recentSemanticKeys = recentSemanticKeys,
                            anchorTracks = listOf(selected)
                        )
                    }
                    PlayOrderMode.SMART_PICK -> {
                        val selected = snapshotTracks[safeStartIndex]
                        val remaining = snapshotTracks.filterIndexed { index, _ ->
                            index != safeStartIndex
                        }
                        val signals = loadSmartPickSignals()
                        listOf(selected) + smartQueueRanker.rank(
                            tracks = remaining,
                            signals = signals,
                            anchorTracks = listOf(selected)
                        )
                    }
                }
            }
            val start = if (mode == PlayOrderMode.SEQUENTIAL) safeStartIndex else 0
            playPreparedTracks(
                originalTracks = snapshotTracks,
                orderedTracks = orderedTracks,
                startIndex = start,
                isManualSelection = isManualSelection,
                mode = mode
            )
        }
    }

    override suspend fun playRandom(tracks: List<TrackSummary>, smartPick: Boolean) {
        if (tracks.isEmpty()) return
        val snapshotTracks = tracks.toList()
        val mode = if (smartPick) PlayOrderMode.SMART_PICK else PlayOrderMode.SHUFFLE
        val orderedTracks = withContext(Dispatchers.Default) {
            if (smartPick) {
                val signals = loadSmartPickSignals()
                smartQueueRanker.rank(snapshotTracks, signals)
            } else {
                val (recentFps, recentSemanticKeys) = loadRecentPlaySets()
                QueueSpacer.shuffleWithRecentDeprioritization(
                    tracks = snapshotTracks,
                    recentFingerprints = recentFps,
                    recentSemanticKeys = recentSemanticKeys
                )
            }
        }
        playPreparedTracks(
            originalTracks = snapshotTracks,
            orderedTracks = orderedTracks,
            startIndex = 0,
            isManualSelection = false,
            mode = mode
        )
    }

    private suspend fun playPreparedTracks(
        originalTracks: List<TrackSummary>,
        orderedTracks: List<TrackSummary>,
        startIndex: Int,
        isManualSelection: Boolean,
        mode: PlayOrderMode
    ) {
        if (orderedTracks.isEmpty()) return
        withContext(Dispatchers.Main.immediate) {
            cancelPendingReorder()
            reorderMutex.withLock {
                hasLocalQueueInteraction = true
                pendingRestoredQueue = false
                val controller = connectedController(hydrateRestored = false)
                    ?: return@withLock
                val mediaItems = withContext(Dispatchers.Default) {
                    orderedTracks.map { track -> track.toMediaItem() }
                }
                originalQueue = originalTracks
                manuallyQueuedFileIds.clear()
                lastManualPruneIndex = Int.MIN_VALUE
                currentOrderMode = mode
                knownTracks.clear()
                originalTracks.forEach { track ->
                    knownTracks[track.fileId.toString()] = track
                }
                withContext(NonCancellable) {
                    if (isManualSelection) controller.markManualSelection()
                    controller.shuffleModeEnabled = false
                    controller.setMediaItems(
                        mediaItems,
                        startIndex.coerceIn(0, mediaItems.lastIndex),
                        0L
                    )
                }
                controller.prepare()
                controller.play()
                refreshState(controller, rebuildQueue = true)
                persistSnapshot(mutablePlayerState.value)
            }
        }
    }

    override suspend fun togglePlayPause() {
        withContext(Dispatchers.Main.immediate) {
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@withContext
            val activelyPlaying = controller.playWhenReady &&
                controller.playbackState != Player.STATE_ENDED &&
                controller.playbackState != Player.STATE_IDLE
            if (activelyPlaying) {
                controller.pause()
            } else {
                if (controller.playbackState == Player.STATE_IDLE) {
                    controller.prepare()
                }
                val ended = controller.playbackState == Player.STATE_ENDED
                if (ended && controller.mediaItemCount > 0) {
                    controller.seekTo(controller.currentMediaItemIndex.coerceAtLeast(0), 0L)
                }
                controller.play()
            }
            refreshState(controller, rebuildQueue = false)
        }
    }

    override suspend fun seekTo(positionMs: Long) {
        withContext(Dispatchers.Main.immediate) {
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@withContext
            controller.seekTo(positionMs.coerceAtLeast(0L))
            refreshState(controller, rebuildQueue = false)
        }
    }

    override suspend fun skipNext() {
        withContext(Dispatchers.Main.immediate) {
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@withContext
            controller.seekToNext()
            refreshState(controller, rebuildQueue = false)
        }
    }

    override suspend fun skipPrevious() {
        withContext(Dispatchers.Main.immediate) {
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@withContext
            controller.seekToPrevious()
            refreshState(controller, rebuildQueue = false)
        }
    }

    override suspend fun skipToQueueIndex(index: Int) {
        withContext(Dispatchers.Main.immediate) {
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@withContext
            if (index in 0 until controller.mediaItemCount) {
                withContext(NonCancellable) {
                    controller.markManualSelection(
                        markCurrentSession = index == controller.currentMediaItemIndex
                    )
                    controller.seekTo(index, 0L)
                }
                controller.play()
                refreshState(controller, rebuildQueue = false)
            }
        }
    }

    override suspend fun setShuffle(enabled: Boolean) {
        setPlayOrderMode(
            if (enabled) PlayOrderMode.SHUFFLE else PlayOrderMode.SEQUENTIAL
        )
    }

    override suspend fun setPlayOrderMode(mode: PlayOrderMode) {
        withContext(Dispatchers.Main.immediate) {
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@withContext
            if (mode == currentOrderMode) {
                refreshState(controller, rebuildQueue = false)
                return@withContext
            }
            cancelPendingReorder()
            currentOrderMode = mode
            if (controller.mediaItemCount > 0) {
                reorderLiveQueue(controller, mode)
            }
            controller.shuffleModeEnabled = false
            refreshState(controller, rebuildQueue = true)
            persistSnapshot(mutablePlayerState.value)
        }
    }

    override suspend fun cyclePlayOrderMode() {
        val nextMode = withContext(Dispatchers.Main.immediate) {
            when (currentOrderMode) {
                PlayOrderMode.SEQUENTIAL -> PlayOrderMode.SHUFFLE
                PlayOrderMode.SHUFFLE -> PlayOrderMode.SMART_PICK
                PlayOrderMode.SMART_PICK -> PlayOrderMode.SEQUENTIAL
            }
        }
        setPlayOrderMode(nextMode)
    }

    override suspend fun cycleRepeatMode() {
        withContext(Dispatchers.Main.immediate) {
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@withContext
            val nextMode = when (controller.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            controller.repeatMode = nextMode
            refreshState(controller, rebuildQueue = false)
            persistSnapshot(mutablePlayerState.value)
        }
    }

    override suspend fun enqueueNext(track: TrackSummary) {
        withContext(Dispatchers.Main.immediate) {
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@withContext
            cancelPendingReorder()
            val count = controller.mediaItemCount
            val insertIndex = if (count == 0) {
                0
            } else {
                (controller.currentMediaItemIndex + 1).coerceIn(0, count)
            }
            knownTracks[track.fileId.toString()] = track
            manuallyQueuedFileIds.add(track.fileId)
            if (originalQueue.isEmpty() && count > 0) {
                originalQueue = buildQueue(controller, count)
            }
            val currentId = mutablePlayerState.value.currentTrack?.fileId
            val anchorIndex = originalQueue.indexOfFirst { it.fileId == currentId }
            originalQueue = if (anchorIndex >= 0) {
                originalQueue.toMutableList().apply { add(anchorIndex + 1, track) }
            } else {
                originalQueue + track
            }
            controller.addMediaItem(insertIndex, track.toMediaItem())
            refreshState(controller, rebuildQueue = true)
            persistSnapshot(mutablePlayerState.value)
        }
    }

    override suspend fun removeFromQueue(index: Int) {
        withContext(Dispatchers.Main.immediate) {
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@withContext
            if (index in 0 until controller.mediaItemCount) {
                cancelPendingReorder()
                val removedMediaId = controller.getMediaItemAt(index).mediaId
                val removedFileId = removedMediaId.toLongOrNull()
                controller.removeMediaItem(index)
                if (removedFileId != null) {
                    manuallyQueuedFileIds.remove(removedFileId)
                }
                originalQueue = originalQueue.filterNot { it.fileId.toString() == removedMediaId }
                refreshState(controller, rebuildQueue = true)
                persistSnapshot(mutablePlayerState.value)
            }
        }
    }

    override suspend fun setSleepTimerMinutes(minutes: Int) {
        withContext(Dispatchers.Main.immediate) {
            sleepTimerCoordinator.setTimerMinutes(minutes)
        }
    }

    override suspend fun setSleepAfterCurrentTrack() {
        withContext(Dispatchers.Main.immediate) {
            sleepTimerCoordinator.setStopAfterCurrentTrack()
        }
    }

    override suspend fun cancelSleepTimer() {
        withContext(Dispatchers.Main.immediate) {
            sleepTimerCoordinator.cancel()
        }
    }

    /**
     * Must be called on the main thread. Returns the connected controller, connecting (and
     * thereby starting/binding the playback service) on first use.
     */
    private suspend fun connectedController(hydrateRestored: Boolean = true): MediaController? {
        currentController?.let { return it }
        return connectMutex.withLock {
            val existing = currentController
            if (existing != null) return@withLock existing
            val controller = connectController() ?: return@withLock null
            try {
                if (hydrateRestored) {
                    hydrateRestoredQueue(controller)
                }
                if (!controller.isConnected) {
                    releaseController(controller)
                    return@withLock null
                }
                if (!hydrateRestored) {
                    pendingRestoredQueue = false
                }
                currentController = controller
                controller.addListener(playerListener)
                refreshState(controller, rebuildQueue = true, persist = hydrateRestored)
                controller
            } catch (cancellation: CancellationException) {
                releaseController(controller)
                throw cancellation
            } catch (error: Exception) {
                Log.w(TAG, "Unable to finish connecting to CurettoPlaybackService", error)
                releaseController(controller)
                null
            }
        }
    }

    private fun releaseController(controller: MediaController) {
        if (currentController === controller) {
            currentController = null
        }
        runCatching {
            controller.removeListener(playerListener)
            controller.release()
        }.onFailure { error ->
            Log.w(TAG, "Unable to release the playback controller", error)
        }
    }

    private suspend fun hydrateRestoredQueue(controller: MediaController) {
        if (!controller.isConnected || !pendingRestoredQueue) return
        if (controller.mediaItemCount > 0) {
            pendingRestoredQueue = false
            return
        }
        val restoredState = mutablePlayerState.value
        val restoredQueue = restoredState.queue
        if (restoredQueue.isEmpty()) {
            pendingRestoredQueue = false
            return
        }
        val restoreIndex = restoredState.currentIndex
        val restoreRepeatMode = restoredState.repeatMode
        val mediaItems = withContext(Dispatchers.Default) {
            restoredQueue.map { track -> track.toMediaItem() }
        }
        if (!controller.isConnected) return
        if (!pendingRestoredQueue || controller.mediaItemCount > 0) {
            pendingRestoredQueue = false
            return
        }
        val safeIndex = restoreIndex.coerceIn(0, mediaItems.lastIndex)
        controller.shuffleModeEnabled = false
        controller.repeatMode = restoreRepeatMode.toMedia3RepeatMode()
        controller.setMediaItems(mediaItems, safeIndex, 0L)
        controller.prepare()
        pendingRestoredQueue = false
    }

    private suspend fun connectController(): MediaController? {
        val token = SessionToken(
            context,
            ComponentName(context, CurettoPlaybackService::class.java)
        )
        return try {
            MediaController.Builder(context, token)
                .setListener(controllerListener)
                .buildAsync()
                .await()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            Log.w(TAG, "Unable to connect to CurettoPlaybackService", error)
            null
        }
    }

    private fun refreshState(
        controller: MediaController,
        rebuildQueue: Boolean,
        persist: Boolean = true
    ) {
        val count = controller.mediaItemCount
        val previousQueue = mutablePlayerState.value.queue
        val guardIds = reorderExpectedQueueIds
        val anchorFileId = reorderAnchorFileId
        val queue = if (guardIds != null || rebuildQueue || previousQueue.size != count) {
            buildQueue(controller, count)
        } else {
            previousQueue
        }
        if (guardIds != null) {
            val ids = queue.map { it.fileId }
            if (ids != guardIds && ids.any { it == anchorFileId }) {
                return
            }
            clearReorderGuard()
        }
        if (originalQueue.isEmpty() && queue.isNotEmpty()) {
            originalQueue = queue
        }
        val currentIndex = if (count == 0) -1 else controller.currentMediaItemIndex
        lastObservedQueueIndex = currentIndex
        if (manuallyQueuedFileIds.isNotEmpty() &&
            currentIndex >= 0 &&
            currentIndex != lastManualPruneIndex
        ) {
            lastManualPruneIndex = currentIndex
            val upcomingIds = if (currentIndex >= 0 && currentIndex + 1 < queue.size) {
                queue.subList(currentIndex + 1, queue.size).mapTo(HashSet()) { it.fileId }
            } else {
                emptySet()
            }
            manuallyQueuedFileIds.retainAll(upcomingIds)
        }
        val currentTrack = queue.getOrNull(currentIndex)
        val durationMs = controller.duration.takeIf { it > 0L } ?: currentTrack?.durationMs ?: 0L
        val positionMs = if (currentIndex >= 0) {
            controller.currentPosition.coerceAtLeast(0L)
        } else {
            0L
        }
        val state = PlaybackState(
            currentTrack = currentTrack,
            queue = queue,
            currentIndex = currentIndex,
            isPlaying = controller.isPlaying,
            positionMs = positionMs,
            durationMs = durationMs,
            playOrderMode = currentOrderMode,
            shuffleEnabled = currentOrderMode != PlayOrderMode.SEQUENTIAL,
            repeatMode = controller.repeatMode.toDomainRepeatMode()
        )
        mutablePlayerState.value = state
        if (persist && currentController != null) {
            persistSnapshot(state)
        }
    }

    private fun persistSnapshot(state: PlaybackState) {
        if (reorderExpectedQueueIds != null) return
        if (!hasLocalQueueInteraction && currentController == null) return
        val currentId = state.currentTrack?.fileId
        val orderMode = state.playOrderMode
        val repeatMode = state.repeatMode
        if (state.queue === lastPersistedQueue) {
            if (lastPersistedQueueIds.isNotEmpty()) {
                persistCurrentAndModes(currentId, orderMode, repeatMode)
            }
            return
        }
        val ids = state.queue.map { track -> track.fileId }
        if (ids.isEmpty()) {
            lastPersistedQueue = state.queue
            if (lastPersistedQueueIds.isNotEmpty()) {
                lastPersistedQueueIds = emptyList()
                lastPersistedCurrentFileId = null
                lastPersistedOrderMode = null
                lastPersistedRepeatMode = null
                scope.launch(Dispatchers.IO) {
                    persistMutex.withLock {
                        localDeviceStateStore.saveLastPlaybackQueue(null)
                    }
                }
            }
            return
        }
        if (ids != lastPersistedQueueIds) {
            lastPersistedQueue = state.queue
            lastPersistedQueueIds = ids
            lastPersistedCurrentFileId = currentId
            lastPersistedOrderMode = orderMode
            lastPersistedRepeatMode = repeatMode
            val savedQueue = SavedPlaybackQueue(
                fileIds = ids,
                currentFileId = currentId ?: ids.first(),
                playOrderMode = orderMode.name,
                repeatMode = repeatMode.name
            )
            scope.launch(Dispatchers.IO) {
                persistMutex.withLock {
                    localDeviceStateStore.saveLastPlaybackQueue(savedQueue)
                }
            }
            return
        }
        lastPersistedQueue = state.queue
        persistCurrentAndModes(currentId, orderMode, repeatMode)
    }

    private fun persistCurrentAndModes(
        currentId: Long?,
        orderMode: PlayOrderMode,
        repeatMode: RepeatMode
    ) {
        val persistedCurrentId = currentId
        if (persistedCurrentId != null && persistedCurrentId != lastPersistedCurrentFileId) {
            lastPersistedCurrentFileId = persistedCurrentId
            scope.launch(Dispatchers.IO) {
                persistMutex.withLock {
                    localDeviceStateStore.updateLastQueueCurrentFileId(persistedCurrentId)
                }
            }
        }
        if (orderMode != lastPersistedOrderMode || repeatMode != lastPersistedRepeatMode) {
            lastPersistedOrderMode = orderMode
            lastPersistedRepeatMode = repeatMode
            scope.launch(Dispatchers.IO) {
                persistMutex.withLock {
                    localDeviceStateStore.updateLastQueueModes(orderMode.name, repeatMode.name)
                }
            }
        }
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

    private suspend fun reorderLiveQueue(controller: MediaController, mode: PlayOrderMode) {
        reorderMutex.withLock {
            reorderLiveQueueLocked(controller, mode)
        }
    }

    private suspend fun reorderLiveQueueLocked(controller: MediaController, mode: PlayOrderMode) {
        val count = controller.mediaItemCount
        if (count <= 0) return
        val currentIdx = controller.currentMediaItemIndex.coerceIn(0, count - 1)
        val visibleQueue = buildQueue(controller, count)
        val currentTrack = visibleQueue.getOrNull(currentIdx) ?: return
        val currentFileId = currentTrack.fileId
        // The item right after the current one stays in place so the pre-buffered next track is
        // not thrown away by the reorder.
        val nextFileId = visibleQueue.getOrNull(currentIdx + 1)?.fileId
        val originalSnapshot = originalQueue.toList()

        // Preserve manually enqueued "Play next" items in their exact live order after current.
        val upcomingLive = if (currentIdx + 1 < visibleQueue.size) {
            visibleQueue.subList(currentIdx + 1, visibleQueue.size)
        } else {
            emptyList()
        }
        val pendingManual = manuallyQueuedFileIds.toMutableSet()
        val preservedManualNext = mutableListOf<TrackSummary>()
        val consumedManualIds = mutableSetOf<Long>()
        if (pendingManual.isNotEmpty()) {
            for (track in upcomingLive) {
                if (pendingManual.remove(track.fileId)) {
                    preservedManualNext += track
                    consumedManualIds += track.fileId
                }
            }
        }

        val dropBudget = consumedManualIds.toMutableSet()
        fun removeOneOccurrencePerId(source: List<TrackSummary>): List<TrackSummary> {
            if (dropBudget.isEmpty()) return source
            return source.filter { track -> !dropBudget.remove(track.fileId) }
        }

        if (mode == PlayOrderMode.SEQUENTIAL) {
            val originalIndex = originalSnapshot.indexOfFirst { it.fileId == currentFileId }
            if (originalIndex < 0) return
            // Consume manual-next duplicates from upcoming tracks first, then earlier ones.
            val after = removeOneOccurrencePerId(
                originalSnapshot.subList(originalIndex + 1, originalSnapshot.size)
            )
            val before = removeOneOccurrencePerId(originalSnapshot.subList(0, originalIndex))
            val combinedAfter = (preservedManualNext + after).dropOneFileId(nextFileId)
            val items = withContext(Dispatchers.Default) {
                val beforeItems = before.map { track -> track.toMediaItem() }
                val afterItems = combinedAfter.map { track -> track.toMediaItem() }
                beforeItems to afterItems
            }
            if (currentController !== controller) return
            val liveCount = controller.mediaItemCount
            if (liveCount <= 0) return
            val liveIdx = controller.currentMediaItemIndex.coerceIn(0, liveCount - 1)
            if (controller.getMediaItemAt(liveIdx).mediaId != currentFileId.toString()) {
                return
            }
            if (nextFileId != null && !isLiveNextItem(controller, liveIdx, liveCount, nextFileId)) {
                return
            }
            val beforeItems = items.first
            val afterItems = items.second
            beginReorderGuard(
                controller = controller,
                expectedIds = before.map { track -> track.fileId } +
                    currentFileId +
                    listOfNotNull(nextFileId) +
                    combinedAfter.map { track -> track.fileId },
                anchorFileId = currentFileId
            )
            val removeFrom = if (nextFileId != null) liveIdx + 2 else liveIdx + 1
            if (removeFrom < liveCount) controller.removeMediaItems(removeFrom, liveCount)
            if (liveIdx > 0) controller.removeMediaItems(0, liveIdx)
            if (beforeItems.isNotEmpty()) {
                controller.addMediaItems(0, beforeItems)
            }
            if (afterItems.isNotEmpty()) {
                controller.addMediaItems(afterItems)
            }
            return
        }

        val candidates = removeOneOccurrencePerId(
            originalSnapshot.filter { it.fileId != currentFileId }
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
        if (currentController !== controller) return
        val liveCount = controller.mediaItemCount
        if (liveCount <= 0) return
        val liveIdx = controller.currentMediaItemIndex.coerceIn(0, liveCount - 1)
        if (controller.getMediaItemAt(liveIdx).mediaId != currentFileId.toString()) {
            return
        }
        if (nextFileId != null && !isLiveNextItem(controller, liveIdx, liveCount, nextFileId)) {
            return
        }
        beginReorderGuard(
            controller = controller,
            expectedIds = listOf(currentFileId) +
                listOfNotNull(nextFileId) +
                ordered.first.map { track -> track.fileId },
            anchorFileId = currentFileId
        )
        val removeFrom = if (nextFileId != null) liveIdx + 2 else liveIdx + 1
        if (removeFrom < liveCount) controller.removeMediaItems(removeFrom, liveCount)
        if (liveIdx > 0) controller.removeMediaItems(0, liveIdx)
        val orderedTracks = ordered.first
        if (orderedTracks.isNotEmpty()) {
            orderedTracks.forEach { track -> knownTracks[track.fileId.toString()] = track }
            controller.addMediaItems(ordered.second)
        }
    }

    private fun isLiveNextItem(
        controller: MediaController,
        liveIdx: Int,
        liveCount: Int,
        nextFileId: Long
    ): Boolean = liveIdx + 1 < liveCount &&
        controller.getMediaItemAt(liveIdx + 1).mediaId == nextFileId.toString()

    private fun List<TrackSummary>.dropOneFileId(fileId: Long?): List<TrackSummary> {
        if (fileId == null) return this
        val index = indexOfFirst { track -> track.fileId == fileId }
        if (index < 0) return this
        return toMutableList().apply { removeAt(index) }
    }

    private fun beginReorderGuard(
        controller: MediaController,
        expectedIds: List<Long>,
        anchorFileId: Long
    ) {
        reorderExpectedQueueIds = expectedIds
        reorderAnchorFileId = anchorFileId
        reorderFallbackJob?.cancel()
        reorderFallbackJob = scope.launch {
            delay(REORDER_GUARD_TIMEOUT_MS)
            if (reorderExpectedQueueIds === expectedIds) {
                clearReorderGuard()
                if (currentController === controller) {
                    refreshState(controller, rebuildQueue = true)
                }
            }
        }
    }

    private fun clearReorderGuard() {
        reorderFallbackJob?.cancel()
        reorderFallbackJob = null
        reorderExpectedQueueIds = null
        reorderAnchorFileId = -1L
    }

    private fun cancelPendingReorder() {
        wrapReorderJob?.cancel()
        wrapReorderJob = null
        clearReorderGuard()
    }

    private suspend fun MediaController.markManualSelection(markCurrentSession: Boolean = false) {
        try {
            sendCustomCommand(
                SessionCommand(CMD_MARK_MANUAL_SELECTION, Bundle.EMPTY),
                Bundle().apply { putBoolean(ARG_MARK_CURRENT_SESSION, markCurrentSession) }
            ).await()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            Log.w(TAG, "Unable to mark manual selection", error)
        }
    }

    private fun buildQueue(controller: MediaController, count: Int): List<TrackSummary> =
        (0 until count).map { index ->
            val mediaItem = controller.getMediaItemAt(index)
            knownTracks[mediaItem.mediaId] ?: mediaItem.toFallbackTrackSummary()
        }

    private fun Int.toDomainRepeatMode(): RepeatMode = when (this) {
        Player.REPEAT_MODE_ALL -> RepeatMode.ALL
        Player.REPEAT_MODE_ONE -> RepeatMode.ONE
        else -> RepeatMode.OFF
    }

    private fun RepeatMode.toMedia3RepeatMode(): Int = when (this) {
        RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        RepeatMode.ONE -> Player.REPEAT_MODE_ONE
        RepeatMode.OFF -> Player.REPEAT_MODE_OFF
    }

    private companion object {
        const val TAG = "PlayerGateway"
        const val POSITION_POLL_INTERVAL_MS = 500L
        const val REORDER_GUARD_TIMEOUT_MS = 1_000L
    }
}
