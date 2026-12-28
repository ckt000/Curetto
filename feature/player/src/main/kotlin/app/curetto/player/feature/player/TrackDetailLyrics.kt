package app.curetto.player.feature.player

import java.util.Locale

/**
 * Returns the embedded lyrics tag label for formats parsed by the scanner, or null when the
 * format has no embedded lyrics reader.
 */
internal fun embeddedLyricsFormatLabel(format: String): String? =
    when (format.trim().uppercase(Locale.ROOT)) {
        "MP3", "WAV" -> "ID3 USLT"
        "FLAC" -> "Vorbis Comment"
        else -> null
    }

/** Rounds bits-per-second to kbps without Int overflow; returns 0 for non-positive inputs. */
internal fun bitrateKbps(bitRate: Int): Int =
    if (bitRate > 0) ((bitRate.toLong() + 500L) / 1000L).toInt() else 0

/** Joins a relative directory and filename, inserting a `/` separator when missing. */
internal fun joinTrackPath(relativePath: String, fileName: String): String =
    if (relativePath.isNotEmpty() && !relativePath.endsWith('/')) {
        "$relativePath/$fileName"
    } else {
        relativePath + fileName
    }
