package app.curetto.player.core.designsystem.format

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.curetto.player.core.designsystem.R
import app.curetto.player.core.model.TrackSummary
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Formats a duration as `m:ss` or `h:mm:ss`. Negative values keep their magnitude. */
fun formatDurationMs(durationMs: Long): String {
    val totalSeconds = if (durationMs == Long.MIN_VALUE) {
        Long.MAX_VALUE / 1000L
    } else {
        abs(durationMs) / 1000L
    }
    val seconds = totalSeconds % 60L
    val minutes = (totalSeconds / 60L) % 60L
    val hours = totalSeconds / 3600L
    return if (hours > 0L) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}

/** Formats a sample rate as an integer kHz value when possible (96kHz, 44.1kHz). */
fun formatSampleRateKHz(sampleRate: Int): String? {
    if (sampleRate <= 0) return null
    val khz = sampleRate / 1000.0
    val number = if (sampleRate % 1000 == 0) {
        (sampleRate / 1000).toString()
    } else {
        String.format(Locale.ROOT, "%.1f", khz)
    }
    return "${number}kHz"
}

/** e.g. `FLAC · 96kHz / 24bit` for a Hi-Res FLAC track. */
fun formatAudioSpec(track: TrackSummary): String {
    val format = track.format.trim().uppercase(Locale.ROOT)
    val sampleRate = formatSampleRateKHz(track.sampleRate)
    val bitDepth = if (track.bitDepth > 0) "${track.bitDepth}bit" else null
    val quality = listOfNotNull(sampleRate, bitDepth).joinToString(separator = " / ")
    return listOfNotNull(
        format.takeIf { it.isNotEmpty() },
        quality.takeIf { it.isNotEmpty() }
    ).joinToString(separator = " · ")
}

/** Artists shown for a track, falling back to album artists when the performer list is empty. */
fun formatArtists(track: TrackSummary, fallbackArtist: String): String {
    val primary = track.artists.map(String::trim).filter(String::isNotEmpty)
    val names = primary.ifEmpty {
        track.albumArtists.map(String::trim).filter(String::isNotEmpty)
    }
    return names.joinToString(separator = " / ").ifEmpty { fallbackArtist }
}

/** Formats a byte count using decimal (1000-based) units matching Android Storage. */
fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    return when {
        bytes < 1_000L -> String.format(Locale.ROOT, "%d B", bytes)
        bytes < 1_000_000L -> String.format(Locale.ROOT, "%.1f KB", bytes / 1_000.0)
        bytes < 1_000_000_000L -> String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)
        bytes < 1_000_000_000_000L ->
            String.format(Locale.ROOT, "%.1f GB", bytes / 1_000_000_000.0)
        else -> String.format(Locale.ROOT, "%.2f TB", bytes / 1_000_000_000_000.0)
    }
}

/** Formats a share fraction in `[0, 1]` as a compact integer percentage label. */
fun formatSharePercent(share: Float): String = when {
    share.isNaN() || share <= 0f -> "0%"
    share < 0.01f -> "<1%"
    share >= 1f -> "100%"
    else -> "${(share * 100f).roundToInt().coerceIn(1, 99)}%"
}

/** [formatArtists] with the localized unknown-artist fallback, for use in Compose UI. */
@Composable
fun formatArtistsLocalized(track: TrackSummary): String =
    formatArtists(track, stringResource(R.string.unknown_artist))
