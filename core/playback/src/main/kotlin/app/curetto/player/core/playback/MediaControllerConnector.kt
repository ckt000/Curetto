package app.curetto.player.core.playback

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.curetto.player.core.model.PlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Manages the lazily connected [MediaController] bound to [CurettoPlaybackService] and
 * hydrates any locally restored queue snapshot on first connection.
 */
internal class MediaControllerConnector(
    private val context: Context,
    private val playerListener: Player.Listener,
    private val getRestoredState: () -> PlaybackState,
    private val onConnected: (controller: MediaController, hydrateRestored: Boolean) -> Unit,
    private val onDisconnected: () -> Unit
) {
    private val connectMutex = Mutex()
    var currentController: MediaController? = null
        private set
    var pendingRestoredQueue: Boolean = false

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            val wasCurrent = currentController === controller
            release(controller)
            if (wasCurrent) {
                pendingRestoredQueue = false
                onDisconnected()
            }
        }
    }

    /**
     * Must be called on the main thread. Returns the connected controller, connecting (and
     * thereby starting/binding the playback service) on first use.
     */
    suspend fun connectedController(
        hydrateRestored: Boolean = true,
        refreshOnConnect: Boolean = true
    ): MediaController? {
        currentController?.let { existing ->
            if (!hydrateRestored || !pendingRestoredQueue) return existing
            return connectMutex.withLock {
                val current = currentController
                if (current != null && pendingRestoredQueue) {
                    hydrateRestoredQueue(current)
                }
                currentController
            }
        }
        return connectMutex.withLock {
            val existing = currentController
            if (existing != null) {
                if (hydrateRestored && pendingRestoredQueue) {
                    hydrateRestoredQueue(existing)
                }
                return@withLock existing
            }
            val controller = connectController() ?: return@withLock null
            try {
                if (hydrateRestored) {
                    hydrateRestoredQueue(controller)
                }
                if (!controller.isConnected) {
                    release(controller)
                    return@withLock null
                }
                if (controller.mediaItemCount > 0) {
                    pendingRestoredQueue = false
                }
                currentController = controller
                controller.addListener(playerListener)
                if (refreshOnConnect) {
                    onConnected(controller, hydrateRestored)
                }
                controller
            } catch (cancellation: CancellationException) {
                release(controller)
                throw cancellation
            } catch (error: Exception) {
                Log.w(TAG, "Unable to finish connecting to CurettoPlaybackService", error)
                release(controller)
                null
            }
        }
    }

    fun release(controller: MediaController) {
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
        val restoredState = getRestoredState()
        val restoredQueue = restoredState.queue
        if (restoredQueue.isEmpty()) {
            pendingRestoredQueue = false
            return
        }
        val restoreIndex = restoredState.currentIndex
        val restoreRepeatMode = restoredState.repeatMode
        val restoredEntryIds = restoredState.queueEntryIds
        val mediaItems = withContext(Dispatchers.Default) {
            restoredQueue.mapIndexed { index, track ->
                track.toMediaItem(entryId = restoredEntryIds.getOrNull(index) ?: 0L)
            }
        }
        if (!controller.isConnected) return
        if (!pendingRestoredQueue || controller.mediaItemCount > 0) {
            pendingRestoredQueue = false
            return
        }
        val safeIndex = restoreIndex.coerceIn(0, mediaItems.lastIndex)
        controller.shuffleModeEnabled = false
        controller.repeatMode = restoreRepeatMode.toMedia3RepeatMode()
        controller.setMediaItems(mediaItems, safeIndex, restoredState.positionMs.coerceAtLeast(0L))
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

    private companion object {
        const val TAG = "PlayerGateway"
    }
}
