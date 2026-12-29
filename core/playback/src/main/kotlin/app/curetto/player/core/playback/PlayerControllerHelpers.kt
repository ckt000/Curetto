package app.curetto.player.core.playback

import android.os.Bundle
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import app.curetto.player.core.model.RepeatMode
import app.curetto.player.core.model.TrackSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.guava.await

private const val TAG = "PlayerGateway"

internal fun MediaController.isLiveNextItem(
    liveIdx: Int,
    liveCount: Int,
    nextFileId: Long
): Boolean = liveIdx + 1 < liveCount &&
    getMediaItemAt(liveIdx + 1).mediaId == nextFileId.toString()

internal suspend fun MediaController.markManualSelection(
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

internal fun Int.toDomainRepeatMode(): RepeatMode = when (this) {
    Player.REPEAT_MODE_ALL -> RepeatMode.ALL
    Player.REPEAT_MODE_ONE -> RepeatMode.ONE
    else -> RepeatMode.OFF
}

internal fun RepeatMode.toMedia3RepeatMode(): Int = when (this) {
    RepeatMode.ALL -> Player.REPEAT_MODE_ALL
    RepeatMode.ONE -> Player.REPEAT_MODE_ONE
    RepeatMode.OFF -> Player.REPEAT_MODE_OFF
}

internal fun List<TrackSummary>.dropOneFileId(fileId: Long?): List<TrackSummary> {
    if (fileId == null) return this
    val index = indexOfFirst { track -> track.fileId == fileId }
    if (index < 0) return this
    return toMutableList().apply { removeAt(index) }
}

internal fun List<TrackSummary>.removeSingleOccurrence(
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
