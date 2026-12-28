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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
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
    private val exceptionHandler = CoroutineExceptionHandler { _, error ->
        Log.w(TAG, "Unhandled playback gateway error", error)
    }
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler
    )
    private val connectMutex = Mutex()
    private val commandMutex = Mutex()
    private val persistChannel = Channel<PersistCommand>(Channel.UNLIMITED)
    private val knownTracks = HashMap<String, TrackSummary>()
    private var currentController: MediaController? = null
    private val mutablePlayerState = MutableStateFlow(PlaybackState())
    private val smartQueueRanker = SmartQueueRanker()
    private var originalQueue: List<TrackSummary> = emptyList()
    private val manuallyQueuedCounts = HashMap<Long, Int>()
    private var currentOrderMode: PlayOrderMode = PlayOrderMode.SEQUENTIAL
    private var queueGeneration: Long = 0L
    private var lastObservedQueueIndex: Int = -1
    private var wrapReorderJob: Job? = null
    private var reorderExpectedQueueIds: List<Long>? = null
    private var reorderAnchorFileId: Long = -1L
    private var reorderGuardAwaitingServiceEvent: Boolean = false
    private var reorderFallbackJob: Job? = null
    private var lastManualPruneIndex: Int = Int.MIN_VALUE
    private var pendingRestoredQueue: Boolean = false
    private var hasLocalQueueInteraction: Boolean = false
    private var latestPersistSeq: Long = 0L
    private var lastPersistedQueueIds: List<Long> = emptyList()
    private var lastPersistedCurrentFileId: Long? = null
    private var lastPersistedCurrentIndex: Int = -1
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
            refreshState(
                controller = controller,
                rebuildQueue = queueChanged,
                fromServiceEvent = queueChanged
            )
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
            val expectedGeneration = queueGeneration
            wrapReorderJob = scope.launch {
                try {
                    commandMutex.withLock {
                        if (queueGeneration != expectedGeneration ||
                            currentController !== controller ||
                            currentOrderMode != modeToApply
                        ) {
                            return@withLock
                        }
                        reorderLiveQueueLocked(controller, modeToApply)
                    }
                    if (queueGeneration == expectedGeneration && currentController === controller) {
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

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            val wasCurrent = currentController === controller
            releaseController(controller)
            if (!wasCurrent) return
            cancelPendingReorder()
            queueGeneration += 1
            pendingRestoredQueue = false
            knownTracks.clear()
            manuallyQueuedCounts.clear()
            originalQueue = emptyList()
            lastObservedQueueIndex = -1
            lastManualPruneIndex = Int.MIN_VALUE
            currentOrderMode = PlayOrderMode.SEQUENTIAL
            hasLocalQueueInteraction = false
            resetPersistedSnapshot()
            mutablePlayerState.value = PlaybackState()
            scope.launch { restoreLastQueue() }
        }
    }

    init {
        startPersistenceActor()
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

    private fun startPersistenceActor() {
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
                                resetPersistedSnapshot()
                            }
                        }
                    }
                }
            }
        }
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
                    repeatMode = command.repeatMode
                )
            }
            is PersistCommand.ClearQueue -> {
                val shouldClear = if (command.onlyIfNoLocalInteraction) {
                    withContext(Dispatchers.Main.immediate) {
                        !hasLocalQueueInteraction &&
                            currentController == null &&
                            mutablePlayerState.value.queue.isEmpty()
                    }
                } else {
                    true
                }
                if (shouldClear) {
                    localDeviceStateStore.saveLastPlaybackQueue(null)
                }
            }
        }
    }

    private fun resetPersistedSnapshot() {
        lastPersistedQueue = null
        lastPersistedQueueIds = emptyList()
        lastPersistedCurrentFileId = null
        lastPersistedCurrentIndex = -1
        lastPersistedOrderMode = null
        lastPersistedRepeatMode = null
    }

    private fun positionTicker(): Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(POSITION_POLL_INTERVAL_MS)
        }
    }

    private suspend fun restoreLastQueue() {
        try {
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
                val uniqueIds = saved.fileIds.distinct()
                val byId = trackDao.getVisibleTrackProjectionsByIds(uniqueIds)
                    .associateBy { projection -> projection.fileId }
                saved.fileIds.mapNotNull { fileId -> byId[fileId]?.toSummary() }
            }
            if (restoredQueue.isEmpty()) {
                if (!hasLocalQueueInteraction &&
                    currentController == null &&
                    mutablePlayerState.value.queue.isEmpty()
                ) {
                    persistChannel.trySend(
                        PersistCommand.ClearQueue(seq = null, onlyIfNoLocalInteraction = true)
                    )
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
            knownTracks.clear()
            restoredQueue.forEach { track ->
                knownTracks[track.fileId.toString()] = track
            }
            originalQueue = restoredQueue
            currentOrderMode = orderMode
            pendingRestoredQueue = true
            lastPersistedQueueIds = restoredQueue.map { it.fileId }
            lastPersistedCurrentFileId = currentTrack.fileId
            lastPersistedCurrentIndex = resolvedIndex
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
        hasLocalQueueInteraction = true
        pendingRestoredQueue = false
        val controller = connectedController(
            hydrateRestored = false,
            refreshOnConnect = false
        ) ?: return
        val mediaItems = withContext(Dispatchers.Default) {
            orderedTracks.map { track -> track.toMediaItem() }
        }
        val safeStart = startIndex.coerceIn(0, mediaItems.lastIndex)
        val expectedMediaId = orderedTracks.getOrNull(safeStart)?.fileId?.toString()
        originalQueue = originalTracks
        manuallyQueuedCounts.clear()
        lastManualPruneIndex = Int.MIN_VALUE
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
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@runOnGateway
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
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@runOnGateway
            controller.seekTo(positionMs.coerceAtLeast(0L))
            refreshState(controller, rebuildQueue = false)
        }
    }

    override suspend fun skipNext() {
        runOnGateway {
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@runOnGateway
            controller.seekToNext()
            refreshState(controller, rebuildQueue = false)
        }
    }

    override suspend fun skipPrevious() {
        runOnGateway {
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@runOnGateway
            controller.seekToPrevious()
            refreshState(controller, rebuildQueue = false)
        }
    }

    override suspend fun skipToQueueIndex(index: Int) {
        runOnGateway {
            commandMutex.withLock {
                hasLocalQueueInteraction = true
                val controller = connectedController() ?: return@withLock
                if (index in 0 until controller.mediaItemCount) {
                    val targetMediaId = controller.getMediaItemAt(index).mediaId
                    withContext(NonCancellable) {
                        controller.markManualSelection(
                            markCurrentSession = index == controller.currentMediaItemIndex,
                            expectedMediaId = targetMediaId
                        )
                        controller.seekTo(index, 0L)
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
        cancelPendingReorder()
        val generation = ++queueGeneration
        commandMutex.withLock {
            if (generation != queueGeneration) return@withLock
            hasLocalQueueInteraction = true
            val controller = connectedController() ?: return@withLock
            val mode = fixedMode ?: when (currentOrderMode) {
                PlayOrderMode.SEQUENTIAL -> PlayOrderMode.SHUFFLE
                PlayOrderMode.SHUFFLE -> PlayOrderMode.SMART_PICK
                PlayOrderMode.SMART_PICK -> PlayOrderMode.SEQUENTIAL
            }
            if (mode == currentOrderMode) {
                refreshState(controller, rebuildQueue = false)
                return@withLock
            }
            currentOrderMode = mode
            if (controller.mediaItemCount > 0) {
                reorderLiveQueueLocked(controller, mode, generation)
            }
            if (generation != queueGeneration || currentController !== controller) {
                return@withLock
            }
            controller.shuffleModeEnabled = false
            refreshState(controller, rebuildQueue = true)
            persistSnapshot(mutablePlayerState.value)
        }
    }

    override suspend fun cycleRepeatMode() {
        runOnGateway {
            commandMutex.withLock {
                hasLocalQueueInteraction = true
                val controller = connectedController() ?: return@withLock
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
            commandMutex.withLock {
                cancelPendingReorder()
                hasLocalQueueInteraction = true
                val controller = connectedController() ?: return@withLock
                val count = controller.mediaItemCount
                val insertIndex = if (count == 0) {
                    0
                } else {
                    (controller.currentMediaItemIndex + 1).coerceIn(0, count)
                }
                knownTracks[track.fileId.toString()] = track
                manuallyQueuedCounts[track.fileId] =
                    (manuallyQueuedCounts[track.fileId] ?: 0) + 1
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
            commandMutex.withLock {
                cancelPendingReorder()
                hasLocalQueueInteraction = true
                val controller = connectedController() ?: return@withLock
                if (index in 0 until controller.mediaItemCount) {
                    val removedMediaId = controller.getMediaItemAt(index).mediaId
                    val removedFileId = removedMediaId.toLongOrNull()
                    controller.removeMediaItem(index)
                    if (removedFileId != null) {
                        decrementManualCount(removedFileId)
                    }
                    originalQueue = originalQueue.removeSingleOccurrence(removedMediaId, index)
                    refreshState(controller, rebuildQueue = true)
                    persistSnapshot(mutablePlayerState.value)
                }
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
    private suspend fun connectedController(
        hydrateRestored: Boolean = true,
        refreshOnConnect: Boolean = true
    ): MediaController? {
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
                if (refreshOnConnect) {
                    refreshState(controller, rebuildQueue = true, persist = hydrateRestored)
                }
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
        val future = MediaController.Builder(context, token)
            .setListener(controllerListener)
            .buildAsync()
        return try {
            future.await()
        } catch (cancellation: CancellationException) {
            MediaController.releaseFuture(future)
            throw cancellation
        } catch (error: Exception) {
            MediaController.releaseFuture(future)
            Log.w(TAG, "Unable to connect to CurettoPlaybackService", error)
            null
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
        val guardIds = reorderExpectedQueueIds
        val anchorFileId = reorderAnchorFileId
        val queue = if (guardIds != null || rebuildQueue || previousQueue.size != count) {
            buildQueue(controller, count)
        } else {
            previousQueue
        }
        if (guardIds != null) {
            if (reorderGuardAwaitingServiceEvent && !fromServiceEvent) {
                return
            }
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
        if (manuallyQueuedCounts.isNotEmpty() &&
            currentIndex >= 0 &&
            currentIndex != lastManualPruneIndex
        ) {
            lastManualPruneIndex = currentIndex
            pruneManualCounts(queue, currentIndex)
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

    private fun pruneManualCounts(queue: List<TrackSummary>, currentIndex: Int) {
        val upcomingCounts = HashMap<Long, Int>()
        if (currentIndex + 1 < queue.size) {
            for (index in currentIndex + 1 until queue.size) {
                val id = queue[index].fileId
                upcomingCounts[id] = (upcomingCounts[id] ?: 0) + 1
            }
        }
        val iterator = manuallyQueuedCounts.entries.iterator()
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

    private fun decrementManualCount(fileId: Long) {
        val current = manuallyQueuedCounts[fileId] ?: return
        if (current <= 1) {
            manuallyQueuedCounts.remove(fileId)
        } else {
            manuallyQueuedCounts[fileId] = current - 1
        }
    }

    private fun persistSnapshot(state: PlaybackState) {
        if (reorderExpectedQueueIds != null) return
        if (!hasLocalQueueInteraction && currentController == null) return
        val currentId = state.currentTrack?.fileId
        val currentIndex = state.currentIndex
        val orderMode = state.playOrderMode
        val repeatMode = state.repeatMode
        if (state.queue === lastPersistedQueue) {
            if (lastPersistedQueueIds.isNotEmpty()) {
                persistCurrentAndModes(currentId, currentIndex, orderMode, repeatMode)
            }
            return
        }
        val ids = state.queue.map { track -> track.fileId }
        if (ids.isEmpty()) {
            lastPersistedQueue = state.queue
            if (lastPersistedQueueIds.isNotEmpty()) {
                val seq = ++latestPersistSeq
                lastPersistedQueueIds = emptyList()
                lastPersistedCurrentFileId = null
                lastPersistedCurrentIndex = -1
                lastPersistedOrderMode = null
                lastPersistedRepeatMode = null
                persistChannel.trySend(
                    PersistCommand.ClearQueue(seq = seq, onlyIfNoLocalInteraction = false)
                )
            }
            return
        }
        if (ids != lastPersistedQueueIds) {
            val seq = ++latestPersistSeq
            val resolvedCurrentId = currentId ?: ids.first()
            lastPersistedQueue = state.queue
            lastPersistedQueueIds = ids
            lastPersistedCurrentFileId = resolvedCurrentId
            lastPersistedCurrentIndex = currentIndex
            lastPersistedOrderMode = orderMode
            lastPersistedRepeatMode = repeatMode
            val savedQueue = SavedPlaybackQueue(
                fileIds = ids,
                currentFileId = resolvedCurrentId,
                playOrderMode = orderMode.name,
                repeatMode = repeatMode.name,
                currentIndex = currentIndex
            )
            persistChannel.trySend(
                PersistCommand.SaveQueue(seq = seq, queue = savedQueue)
            )
            return
        }
        lastPersistedQueue = state.queue
        persistCurrentAndModes(currentId, currentIndex, orderMode, repeatMode)
    }

    private fun persistCurrentAndModes(
        currentId: Long?,
        currentIndex: Int,
        orderMode: PlayOrderMode,
        repeatMode: RepeatMode
    ) {
        val resolvedCurrentId = currentId ?: return
        if (resolvedCurrentId != lastPersistedCurrentFileId ||
            currentIndex != lastPersistedCurrentIndex ||
            orderMode != lastPersistedOrderMode ||
            repeatMode != lastPersistedRepeatMode
        ) {
            val seq = ++latestPersistSeq
            lastPersistedCurrentFileId = resolvedCurrentId
            lastPersistedCurrentIndex = currentIndex
            lastPersistedOrderMode = orderMode
            lastPersistedRepeatMode = repeatMode
            persistChannel.trySend(
                PersistCommand.UpdateState(
                    seq = seq,
                    currentFileId = resolvedCurrentId,
                    currentIndex = currentIndex,
                    orderMode = orderMode,
                    repeatMode = repeatMode
                )
            )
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

    private suspend fun reorderLiveQueueLocked(
        controller: MediaController,
        mode: PlayOrderMode,
        expectedGeneration: Long = queueGeneration
    ) {
        val count = controller.mediaItemCount
        if (count <= 0) return
        val currentIdx = controller.currentMediaItemIndex.coerceIn(0, count - 1)
        val visibleQueue = buildQueue(controller, count)
        val currentTrack = visibleQueue.getOrNull(currentIdx) ?: return
        val currentFileId = currentTrack.fileId
        // Keep the pre-buffered next track in place whenever it already matches the target order.
        val nextFileId = visibleQueue.getOrNull(currentIdx + 1)?.fileId
        val originalSnapshot = originalQueue.toList()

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
            if (originalIndex < 0) return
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
            if (expectedGeneration != queueGeneration || currentController !== controller) return
            val liveCount = controller.mediaItemCount
            if (liveCount <= 0) return
            val liveIdx = controller.currentMediaItemIndex.coerceIn(0, liveCount - 1)
            if (controller.getMediaItemAt(liveIdx).mediaId != currentFileId.toString()) {
                return
            }
            if (keepNextFileId != null &&
                !isLiveNextItem(controller, liveIdx, liveCount, keepNextFileId)
            ) {
                return
            }
            val beforeItems = items.first
            val afterItems = items.second
            beginReorderGuard(
                controller = controller,
                expectedIds = before.map { track -> track.fileId } +
                    currentFileId +
                    listOfNotNull(keepNextFileId) +
                    combinedAfter.map { track -> track.fileId },
                anchorFileId = currentFileId
            )
            val removeFrom = if (keepNextFileId != null) liveIdx + 2 else liveIdx + 1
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
        if (expectedGeneration != queueGeneration || currentController !== controller) return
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

    private fun List<TrackSummary>.removeSingleOccurrence(
        mediaId: String,
        preferredIndex: Int
    ): List<TrackSummary> {
        val targetIndex = if (preferredIndex in indices &&
            get(preferredIndex).fileId.toString() == mediaId
        ) {
            preferredIndex
        } else {
            indexOfFirst { track -> track.fileId.toString() == mediaId }
        }
        if (targetIndex < 0) return this
        return toMutableList().apply { removeAt(targetIndex) }
    }

    private fun beginReorderGuard(
        controller: MediaController,
        expectedIds: List<Long>,
        anchorFileId: Long
    ) {
        reorderExpectedQueueIds = expectedIds
        reorderAnchorFileId = anchorFileId
        reorderGuardAwaitingServiceEvent = true
        reorderFallbackJob?.cancel()
        reorderFallbackJob = scope.launch {
            delay(REORDER_GUARD_TIMEOUT_MS)
            if (reorderExpectedQueueIds === expectedIds) {
                clearReorderGuard()
                if (currentController === controller) {
                    refreshState(controller, rebuildQueue = true, fromServiceEvent = true)
                }
            }
        }
    }

    private fun clearReorderGuard() {
        reorderFallbackJob?.cancel()
        reorderFallbackJob = null
        reorderExpectedQueueIds = null
        reorderAnchorFileId = -1L
        reorderGuardAwaitingServiceEvent = false
    }

    private fun cancelPendingReorder() {
        wrapReorderJob?.cancel()
        wrapReorderJob = null
        clearReorderGuard()
    }

    private suspend fun MediaController.markManualSelection(
        markCurrentSession: Boolean = false,
        expectedMediaId: String? = null
    ) {
        try {
            val args = Bundle().apply {
                putBoolean(ARG_MARK_CURRENT_SESSION, markCurrentSession)
                if (!expectedMediaId.isNullOrBlank()) {
                    putString(ARG_EXPECTED_MEDIA_ID, expectedMediaId)
                }
            }
            sendCustomCommand(
                SessionCommand(CMD_MARK_MANUAL_SELECTION, Bundle.EMPTY),
                args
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

    private sealed interface PersistCommand {
        val seq: Long?

        data class SaveQueue(
            override val seq: Long,
            val queue: SavedPlaybackQueue
        ) : PersistCommand

        data class UpdateState(
            override val seq: Long,
            val currentFileId: Long,
            val currentIndex: Int,
            val orderMode: PlayOrderMode,
            val repeatMode: RepeatMode
        ) : PersistCommand

        data class ClearQueue(
            override val seq: Long?,
            val onlyIfNoLocalInteraction: Boolean
        ) : PersistCommand
    }

    private companion object {
        const val TAG = "PlayerGateway"
        const val POSITION_POLL_INTERVAL_MS = 500L
        const val REORDER_GUARD_TIMEOUT_MS = 2_000L
    }
}
