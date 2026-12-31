package app.curetto.player.core.playback

import android.content.Context
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import app.curetto.player.core.database.dao.PlayEventDao
import app.curetto.player.core.database.dao.TrackDao
import app.curetto.player.core.datastore.LocalDeviceStateStore
import app.curetto.player.core.model.AudioOutputInfo
import app.curetto.player.core.model.PlayOrderMode
import app.curetto.player.core.model.PlaybackState
import app.curetto.player.core.model.PlayerGateway
import app.curetto.player.core.model.TrackSummary
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
    private val localDeviceStateStore: LocalDeviceStateStore,
    private val audioOutputMonitor: AudioOutputMonitor
) : PlayerGateway {
    private val exceptionHandler = CoroutineExceptionHandler { _, error ->
        Log.w(TAG, "Unhandled playback gateway error", error)
    }
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler
    )
    private val commandMutex = Mutex()
    private val knownTracks = HashMap<String, TrackSummary>()
    private val mutablePlayerState = MutableStateFlow(PlaybackState())
    private val queueOrderer = PlaybackQueueOrderer(
        loadSignals = playEventDao::getSmartPickSignals,
        smartQueueRanker = SmartQueueRanker()
    )
    private val persistence = PlaybackQueuePersistence(
        scope = scope,
        localDeviceStateStore = localDeviceStateStore,
        trackDao = trackDao,
        canClearQueue = ::canRestoreOrClearEmptyQueue
    )
    private val manualQueue = ManualQueueTracker()
    private val reorderGuard = PlaybackReorderGuard(scope)
    private var originalQueue: List<TrackSummary> = emptyList()
    private var currentOrderMode: PlayOrderMode = PlayOrderMode.SEQUENTIAL
    private var queueGeneration: Long = 0L
    private var lastObservedQueueIndex: Int = -1
    private var wrapReorderJob: Job? = null
    private var initialRestoreJob: Job? = null
    private var hasLocalQueueInteraction: Boolean = false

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

    override val audioOutput: StateFlow<AudioOutputInfo?> = audioOutputMonitor.audioOutput

    private val playerListener: Player.Listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val controller = connector.currentController ?: return
            if (player !== controller) return
            if (controller.mediaItemCount > 0) {
                connector.pendingRestoredQueue = false
            } else if (connector.pendingRestoredQueue &&
                mutablePlayerState.value.queue.isNotEmpty()
            ) {
                return
            }
            val queueChanged = events.contains(Player.EVENT_TIMELINE_CHANGED)
            refreshState(
                controller = controller,
                rebuildQueue = queueChanged,
                fromServiceEvent = queueChanged
            )
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val controller = connector.currentController ?: return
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
            val expectedGeneration = queueGeneration
            wrapReorderJob = scope.launch {
                try {
                    val outcome = commandMutex.withLock {
                        if (queueGeneration != expectedGeneration ||
                            connector.currentController !== controller ||
                            currentOrderMode != modeToApply
                        ) {
                            return@withLock ReorderOutcome.ABORTED
                        }
                        reorderLiveQueueLocked(controller, modeToApply, expectedGeneration)
                    }
                    if (outcome == ReorderOutcome.EXECUTED &&
                        queueGeneration == expectedGeneration &&
                        connector.currentController === controller
                    ) {
                        refreshState(controller, rebuildQueue = true)
                        persistSnapshot(mutablePlayerState.value)
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (error: Exception) {
                    Log.w(TAG, "Unable to reorder queue after wrap", error)
                }
            }
        }
    }

    private val connector: MediaControllerConnector = MediaControllerConnector(
        context = context,
        playerListener = playerListener,
        getRestoredState = { mutablePlayerState.value },
        onConnected = { controller, hydrateRestored ->
            if (!hydrateRestored &&
                controller.mediaItemCount == 0 &&
                mutablePlayerState.value.queue.isNotEmpty()
            ) {
                return@MediaControllerConnector
            }
            if (controller.mediaItemCount > 0) {
                connector.pendingRestoredQueue = false
            }
            if (controller.mediaItemCount > 0 && originalQueue.isNotEmpty()) {
                val originalIds = originalQueue.mapTo(HashSet()) { it.fileId }
                val hasOverlap = (0 until controller.mediaItemCount).any { idx ->
                    controller.getMediaItemAt(idx).mediaId.toLongOrNull() in originalIds
                }
                if (!hasOverlap) {
                    originalQueue = emptyList()
                }
            }
            refreshState(controller, rebuildQueue = true, persist = hydrateRestored)
        },
        onDisconnected = {
            cancelPendingReorder()
            queueGeneration += 1
            knownTracks.clear()
            manualQueue.clear()
            originalQueue = emptyList()
            lastObservedQueueIndex = -1
            currentOrderMode = PlayOrderMode.SEQUENTIAL
            hasLocalQueueInteraction = false
            persistence.resetSnapshot()
            mutablePlayerState.value = PlaybackState()
            initialRestoreJob?.cancel()
            initialRestoreJob = scope.launch { restoreLastQueue() }
        }
    )

    init {
        persistence.start()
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
                    val controller = connector.currentController ?: return@collect
                    if (controller.isPlaying) {
                        refreshState(controller, rebuildQueue = false)
                    }
                }
        }
        initialRestoreJob = scope.launch {
            restoreLastQueue()
        }
        scope.launch {
            combine(
                hasPlaybackSubscribers,
                CurettoPlaybackService.isSessionActive
            ) { subscribed, active -> subscribed && active }
                .distinctUntilChanged()
                .collect { shouldAttach ->
                    if (!shouldAttach || connector.currentController != null) return@collect
                    ensureInitialRestoreCompleted()
                    if (CurettoPlaybackService.isSessionActive.value &&
                        connector.currentController == null
                    ) {
                        connector.connectedController(hydrateRestored = false)
                    }
                }
        }
    }

    private suspend fun ensureInitialRestoreCompleted() {
        initialRestoreJob?.join()
    }

    private fun canRestoreOrClearEmptyQueue(): Boolean = !hasLocalQueueInteraction &&
        connector.currentController == null &&
        mutablePlayerState.value.queue.isEmpty()

    private fun positionTicker(): Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(POSITION_POLL_INTERVAL_MS)
        }
    }

    private suspend fun restoreLastQueue() {
        try {
            val restored = persistence.loadSavedQueue(::canRestoreOrClearEmptyQueue) ?: return
            knownTracks.clear()
            restored.originalQueue.forEach { track ->
                knownTracks[track.fileId.toString()] = track
            }
            restored.queue.forEach { track ->
                knownTracks[track.fileId.toString()] = track
            }
            originalQueue = restored.originalQueue
            currentOrderMode = restored.orderMode
            connector.pendingRestoredQueue = true
            persistence.markRestored(restored)
            mutablePlayerState.value = PlaybackState(
                currentTrack = restored.currentTrack,
                queue = restored.queue,
                currentIndex = restored.currentIndex,
                isPlaying = false,
                positionMs = restored.positionMs,
                durationMs = restored.currentTrack.durationMs,
                repeatMode = restored.repeatMode,
                playOrderMode = restored.orderMode,
                shuffleEnabled = restored.orderMode != PlayOrderMode.SEQUENTIAL
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            Log.w(TAG, "Unable to restore last playback queue", error)
        }
    }

    private suspend fun <T> runOnGateway(block: suspend () -> T): T = scope.async {
        block()
    }.await()

    override suspend fun playTracks(
        tracks: List<TrackSummary>,
        startIndex: Int,
        isManualSelection: Boolean,
        orderMode: PlayOrderMode?
    ) {
        if (tracks.isEmpty()) return
        val snapshotTracks = tracks.toList()
        runOnGateway {
            cancelPendingReorder()
            val generation = ++queueGeneration
            val mode = orderMode ?: currentOrderMode
            val safeStartIndex = startIndex.coerceIn(0, snapshotTracks.lastIndex)
            val orderedTracks = withContext(Dispatchers.Default) {
                queueOrderer.orderTracksForPlay(snapshotTracks, safeStartIndex, mode)
            }
            val start = if (mode == PlayOrderMode.SEQUENTIAL) safeStartIndex else 0
            commandMutex.withLock {
                if (generation != queueGeneration) return@withLock
                playPreparedTracksLocked(
                    originalTracks = snapshotTracks,
                    orderedTracks = orderedTracks,
                    startIndex = start,
                    isManualSelection = isManualSelection,
                    mode = mode
                )
            }
        }
    }

    override suspend fun playRandom(tracks: List<TrackSummary>, smartPick: Boolean) {
        if (tracks.isEmpty()) return
        val snapshotTracks = tracks.toList()
        val mode = if (smartPick) PlayOrderMode.SMART_PICK else PlayOrderMode.SHUFFLE
        runOnGateway {
            cancelPendingReorder()
            val generation = ++queueGeneration
            val orderedTracks = withContext(Dispatchers.Default) {
                queueOrderer.orderTracksForRandom(snapshotTracks, smartPick)
            }
            commandMutex.withLock {
                if (generation != queueGeneration) return@withLock
                playPreparedTracksLocked(
                    originalTracks = snapshotTracks,
                    orderedTracks = orderedTracks,
                    startIndex = 0,
                    isManualSelection = false,
                    mode = mode
                )
            }
        }
    }

    private suspend fun playPreparedTracksLocked(
        originalTracks: List<TrackSummary>,
        orderedTracks: List<TrackSummary>,
        startIndex: Int,
        isManualSelection: Boolean,
        mode: PlayOrderMode
    ) {
        if (orderedTracks.isEmpty()) return
        initialRestoreJob?.cancel()
        hasLocalQueueInteraction = true
        connector.pendingRestoredQueue = false
        val controller = connector.connectedController(
            hydrateRestored = false,
            refreshOnConnect = false
        ) ?: return
        val mediaItems = withContext(Dispatchers.Default) {
            orderedTracks.map { track -> track.toMediaItem() }
        }
        val safeStart = startIndex.coerceIn(0, mediaItems.lastIndex)
        val expectedMediaId = orderedTracks.getOrNull(safeStart)?.fileId?.toString()
        originalQueue = originalTracks
        manualQueue.clear()
        currentOrderMode = mode
        knownTracks.clear()
        originalTracks.forEach { track ->
            knownTracks[track.fileId.toString()] = track
        }
        withContext(NonCancellable) {
            if (isManualSelection) {
                controller.markManualSelection(expectedMediaId = expectedMediaId)
            }
            controller.shuffleModeEnabled = false
            controller.setMediaItems(mediaItems, safeStart, 0L)
        }
        controller.prepare()
        controller.play()
        refreshState(controller, rebuildQueue = true)
        persistSnapshot(mutablePlayerState.value)
    }

    override suspend fun togglePlayPause() {
        runOnGateway {
            ensureInitialRestoreCompleted()
            hasLocalQueueInteraction = true
            val controller = connector.connectedController() ?: return@runOnGateway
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
        runOnGateway {
            ensureInitialRestoreCompleted()
            hasLocalQueueInteraction = true
            val controller = connector.connectedController() ?: return@runOnGateway
            controller.seekTo(positionMs.coerceAtLeast(0L))
            refreshState(controller, rebuildQueue = false)
        }
    }

    override suspend fun skipNext() {
        runOnGateway {
            ensureInitialRestoreCompleted()
            hasLocalQueueInteraction = true
            val controller = connector.connectedController() ?: return@runOnGateway
            controller.seekToNext()
            refreshState(controller, rebuildQueue = false)
        }
    }

    override suspend fun skipPrevious() {
        runOnGateway {
            ensureInitialRestoreCompleted()
            hasLocalQueueInteraction = true
            val controller = connector.connectedController() ?: return@runOnGateway
            controller.seekToPrevious()
            refreshState(controller, rebuildQueue = false)
        }
    }

    override suspend fun skipToQueueIndex(index: Int) {
        runOnGateway {
            ensureInitialRestoreCompleted()
            commandMutex.withLock {
                cancelPendingReorder()
                hasLocalQueueInteraction = true
                val controller = connector.connectedController() ?: return@withLock
                if (index in 0 until controller.mediaItemCount) {
                    val targetMediaId = controller.getMediaItemAt(index).mediaId
                    withContext(NonCancellable) {
                        controller.markManualSelection(
                            markCurrentSession = index == controller.currentMediaItemIndex,
                            expectedMediaId = targetMediaId
                        )
                        controller.seekTo(index, 0L)
                    }
                    if (controller.playbackState == Player.STATE_IDLE) {
                        controller.prepare()
                    }
                    controller.play()
                    refreshState(controller, rebuildQueue = false)
                }
            }
        }
    }

    override suspend fun setShuffle(enabled: Boolean) {
        setPlayOrderMode(
            if (enabled) PlayOrderMode.SHUFFLE else PlayOrderMode.SEQUENTIAL
        )
    }

    override suspend fun setPlayOrderMode(mode: PlayOrderMode) {
        runOnGateway {
            applyPlayOrderMode(fixedMode = mode)
        }
    }

    override suspend fun cyclePlayOrderMode() {
        runOnGateway {
            applyPlayOrderMode(fixedMode = null)
        }
    }

    private suspend fun applyPlayOrderMode(fixedMode: PlayOrderMode?) {
        ensureInitialRestoreCompleted()
        cancelPendingReorder()
        val generation = ++queueGeneration
        commandMutex.withLock {
            if (generation != queueGeneration) return@withLock
            hasLocalQueueInteraction = true
            val controller = connector.connectedController() ?: return@withLock
            val mode = fixedMode ?: when (currentOrderMode) {
                PlayOrderMode.SEQUENTIAL -> PlayOrderMode.SHUFFLE
                PlayOrderMode.SHUFFLE -> PlayOrderMode.SMART_PICK
                PlayOrderMode.SMART_PICK -> PlayOrderMode.SEQUENTIAL
            }
            if (mode == currentOrderMode) {
                refreshState(controller, rebuildQueue = false)
                return@withLock
            }
            val outcome = if (controller.mediaItemCount > 0) {
                reorderLiveQueueLocked(controller, mode, generation)
            } else {
                ReorderOutcome.ALREADY_SATISFIED
            }
            if (outcome == ReorderOutcome.ABORTED ||
                generation != queueGeneration ||
                connector.currentController !== controller
            ) {
                return@withLock
            }
            currentOrderMode = mode
            controller.shuffleModeEnabled = false
            refreshState(controller, rebuildQueue = true)
            persistSnapshot(mutablePlayerState.value)
        }
    }

    override suspend fun cycleRepeatMode() {
        runOnGateway {
            ensureInitialRestoreCompleted()
            commandMutex.withLock {
                hasLocalQueueInteraction = true
                val controller = connector.connectedController() ?: return@withLock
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
    }

    override suspend fun enqueueNext(track: TrackSummary) {
        runOnGateway {
            ensureInitialRestoreCompleted()
            commandMutex.withLock {
                cancelPendingReorder()
                hasLocalQueueInteraction = true
                val controller = connector.connectedController() ?: return@withLock
                val count = controller.mediaItemCount
                val insertIndex = if (count == 0) {
                    0
                } else {
                    (controller.currentMediaItemIndex + 1).coerceIn(0, count)
                }
                knownTracks[track.fileId.toString()] = track
                manualQueue.increment(track.fileId)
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
    }

    override suspend fun removeFromQueue(index: Int) {
        runOnGateway {
            ensureInitialRestoreCompleted()
            commandMutex.withLock {
                cancelPendingReorder()
                hasLocalQueueInteraction = true
                val controller = connector.connectedController() ?: return@withLock
                if (index in 0 until controller.mediaItemCount) {
                    val removedMediaId = controller.getMediaItemAt(index).mediaId
                    val removedFileId = removedMediaId.toLongOrNull()
                    controller.removeMediaItem(index)
                    if (removedFileId != null) {
                        manualQueue.decrement(removedFileId)
                    }
                    originalQueue = originalQueue.removeSingleOccurrence(removedMediaId, index)
                    refreshState(controller, rebuildQueue = true)
                    persistSnapshot(mutablePlayerState.value)
                }
            }
        }
    }

    override suspend fun clearQueue() {
        runOnGateway {
            commandMutex.withLock {
                initialRestoreJob?.cancel()
                cancelPendingReorder()
                queueGeneration += 1
                hasLocalQueueInteraction = true
                connector.pendingRestoredQueue = false
                knownTracks.clear()
                manualQueue.clear()
                originalQueue = emptyList()
                lastObservedQueueIndex = -1
                sleepTimerCoordinator.cancel()
                val controller = connector.currentController
                if (controller != null) {
                    // Pause and stop before clearing so playWhenReady becomes false and
                    // PlayEventTracker flushes any active session before the timeline clears.
                    controller.pause()
                    controller.stop()
                    controller.clearMediaItems()
                    refreshState(controller, rebuildQueue = true, persist = false)
                } else {
                    mutablePlayerState.value = PlaybackState(
                        repeatMode = mutablePlayerState.value.repeatMode,
                        playOrderMode = currentOrderMode,
                        shuffleEnabled = currentOrderMode != PlayOrderMode.SEQUENTIAL
                    )
                }
                persistence.clearPersistedQueue()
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

    private fun refreshState(
        controller: MediaController,
        rebuildQueue: Boolean,
        persist: Boolean = true,
        fromServiceEvent: Boolean = false
    ) {
        val count = controller.mediaItemCount
        val previousQueue = mutablePlayerState.value.queue
        val queue = if (reorderGuard.isActive || rebuildQueue || previousQueue.size != count) {
            buildQueue(controller, count)
        } else {
            previousQueue
        }
        if (reorderGuard.shouldIgnoreRefresh(queue, fromServiceEvent)) {
            return
        }
        if (originalQueue.isEmpty() && queue.isNotEmpty()) {
            originalQueue = queue
        }
        val currentIndex = if (count == 0) -1 else controller.currentMediaItemIndex
        lastObservedQueueIndex = currentIndex
        manualQueue.pruneIfIndexChanged(queue, currentIndex)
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
        if (persist && connector.currentController != null) {
            persistSnapshot(state)
        }
    }

    private fun persistSnapshot(state: PlaybackState) {
        if (reorderGuard.isActive) return
        if (!hasLocalQueueInteraction && connector.currentController == null) return
        persistence.persistSnapshot(state, originalQueue)
    }

    private enum class ReorderOutcome {
        EXECUTED,
        ALREADY_SATISFIED,
        ABORTED
    }

    private suspend fun reorderLiveQueueLocked(
        controller: MediaController,
        mode: PlayOrderMode,
        expectedGeneration: Long = queueGeneration
    ): ReorderOutcome {
        val count = controller.mediaItemCount
        if (count <= 0) return ReorderOutcome.ALREADY_SATISFIED
        val currentIdx = controller.currentMediaItemIndex.coerceIn(0, count - 1)
        val visibleQueue = buildQueue(controller, count)
        val plan = queueOrderer.prepareLiveReorder(
            visibleQueue = visibleQueue,
            currentIdx = currentIdx,
            originalSnapshot = originalQueue.toList(),
            manuallyQueuedCounts = manualQueue.snapshot().toMap(),
            mode = mode
        ) ?: return ReorderOutcome.ABORTED
        if (expectedGeneration != queueGeneration || connector.currentController !== controller) {
            return ReorderOutcome.ABORTED
        }
        val liveCount = controller.mediaItemCount
        if (liveCount <= 0) return ReorderOutcome.ABORTED
        val liveIdx = controller.currentMediaItemIndex.coerceIn(0, liveCount - 1)
        if (controller.getMediaItemAt(liveIdx).mediaId != plan.currentFileId.toString()) {
            return ReorderOutcome.ABORTED
        }
        val keepNextFileId = plan.keepNextFileId
        if (keepNextFileId != null &&
            !controller.isLiveNextItem(liveIdx, liveCount, keepNextFileId)
        ) {
            return ReorderOutcome.ABORTED
        }
        if (visibleQueue.map { it.fileId } == plan.expectedIds) {
            return ReorderOutcome.ALREADY_SATISFIED
        }
        reorderGuard.begin(
            expectedIds = plan.expectedIds,
            anchorFileId = plan.currentFileId,
            onTimeout = {
                if (connector.currentController === controller) {
                    refreshState(controller, rebuildQueue = true, fromServiceEvent = true)
                }
            }
        )
        val removeFrom = if (keepNextFileId != null) liveIdx + 2 else liveIdx + 1
        if (removeFrom < liveCount) controller.removeMediaItems(removeFrom, liveCount)
        if (liveIdx > 0) controller.removeMediaItems(0, liveIdx)
        when (plan) {
            is LiveReorderPlan.Sequential -> {
                if (plan.beforeItems.isNotEmpty()) {
                    controller.addMediaItems(0, plan.beforeItems)
                }
                if (plan.afterItems.isNotEmpty()) {
                    controller.addMediaItems(plan.afterItems)
                }
            }
            is LiveReorderPlan.Reordered -> {
                if (plan.upcomingTracks.isNotEmpty()) {
                    plan.upcomingTracks.forEach { track ->
                        knownTracks[track.fileId.toString()] = track
                    }
                    controller.addMediaItems(plan.upcomingItems)
                }
            }
        }
        return ReorderOutcome.EXECUTED
    }

    private fun cancelPendingReorder() {
        wrapReorderJob?.cancel()
        wrapReorderJob = null
        reorderGuard.clear()
    }

    private fun buildQueue(controller: MediaController, count: Int): List<TrackSummary> =
        (0 until count).map { index ->
            val mediaItem = controller.getMediaItemAt(index)
            knownTracks[mediaItem.mediaId] ?: mediaItem.toFallbackTrackSummary()
        }

    private companion object {
        const val TAG = "PlayerGateway"
        const val POSITION_POLL_INTERVAL_MS = 500L
    }
}
