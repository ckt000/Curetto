package app.curetto.player.core.designsystem.format

import app.curetto.player.core.model.TrackSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioFormattingTest {
    @Test
    fun formatsDurationAcrossSecondsHoursAndNegativeValues() {
        assertEquals("0:00", formatDurationMs(0L))
        assertEquals("1:05", formatDurationMs(65_000L))
        assertEquals("1:01:01", formatDurationMs(3_661_000L))
        assertEquals("1:05", formatDurationMs(-65_000L))
        assertEquals("1:01:01", formatDurationMs(-3_661_000L))
        assertEquals(formatDurationMs(Long.MAX_VALUE), formatDurationMs(Long.MIN_VALUE))
    }

    @Test
    fun formatsSampleRatesAndRejectsNonPositiveValues() {
        assertNull(formatSampleRateKHz(0))
        assertNull(formatSampleRateKHz(-44_100))
        assertEquals("44.1kHz", formatSampleRateKHz(44_100))
        assertEquals("96kHz", formatSampleRateKHz(96_000))
        assertEquals("48kHz", formatSampleRateKHz(48_000))
    }

    @Test
    fun formatsAudioSpecWithOptionalSampleRateAndBitDepth() {
        assertEquals(
            "FLAC · 96kHz / 24bit",
            formatAudioSpec(track(format = "flac", sampleRate = 96_000, bitDepth = 24))
        )
        assertEquals(
            "FLAC · 96kHz",
            formatAudioSpec(track(format = "flac", sampleRate = 96_000, bitDepth = 0))
        )
        assertEquals(
            "FLAC · 24bit",
            formatAudioSpec(track(format = "flac", sampleRate = 0, bitDepth = 24))
        )
        assertEquals(
            "FLAC",
            formatAudioSpec(track(format = "flac", sampleRate = 0, bitDepth = 0))
        )
        assertEquals(
            "MP3 · 44.1kHz",
            formatAudioSpec(track(format = " Mp3 ", sampleRate = 44_100, bitDepth = 0))
        )
    }

    @Test
    fun formatArtistsPrefersArtistsThenAlbumArtistsThenFallback() {
        val withArtists = track(
            artists = listOf("Artist A", "Artist B"),
            albumArtists = listOf("Album Artist")
        )
        assertEquals("Artist A / Artist B", formatArtists(withArtists, "Unknown"))

        val withAlbumArtists = track(
            artists = emptyList(),
            albumArtists = listOf("Album Artist A", "Album Artist B")
        )
        assertEquals("Album Artist A / Album Artist B", formatArtists(withAlbumArtists, "Unknown"))

        val withoutArtists = track(artists = emptyList(), albumArtists = emptyList())
        assertEquals("Unknown", formatArtists(withoutArtists, "Unknown"))
        assertEquals("Fallback Artist", formatArtists(withoutArtists, "Fallback Artist"))

        val withBlankEntries = track(
            artists = listOf("  ", " Artist A ", "", "Artist B  "),
            albumArtists = listOf("Album Artist")
        )
        assertEquals("Artist A / Artist B", formatArtists(withBlankEntries, "Unknown"))

        val onlyBlankArtists = track(
            artists = listOf(" ", ""),
            albumArtists = listOf("  ", " Album Artist ")
        )
        assertEquals("Album Artist", formatArtists(onlyBlankArtists, "Unknown"))
    }

    @Test
    fun formatFileSizeHandlesZeroNegativeAndDecimalUnitBoundaries() {
        assertEquals("0 B", formatFileSize(-1L))
        assertEquals("0 B", formatFileSize(0L))
        assertEquals("999 B", formatFileSize(999L))
        assertEquals("1.0 KB", formatFileSize(1_000L))
        assertEquals("1000.0 KB", formatFileSize(999_999L))
        assertEquals("1.0 MB", formatFileSize(1_000_000L))
        assertEquals("1.5 MB", formatFileSize(1_500_000L))
        assertEquals("1000.0 MB", formatFileSize(999_999_999L))
        assertEquals("1.0 GB", formatFileSize(1_000_000_000L))
        assertEquals("1000.0 GB", formatFileSize(999_999_999_999L))
        assertEquals("1.00 TB", formatFileSize(1_000_000_000_000L))
        assertEquals("2.35 TB", formatFileSize(2_350_000_000_000L))
    }

    @Test
    fun formatSharePercentHandlesEdgeCasesAndRounding() {
        assertEquals("0%", formatSharePercent(Float.NaN))
        assertEquals("0%", formatSharePercent(-0.2f))
        assertEquals("0%", formatSharePercent(0f))
        assertEquals("<1%", formatSharePercent(0.0001f))
        assertEquals("<1%", formatSharePercent(0.0099f))
        assertEquals("1%", formatSharePercent(0.01f))
        assertEquals("42%", formatSharePercent(0.424f))
        assertEquals("43%", formatSharePercent(0.426f))
        assertEquals("99%", formatSharePercent(0.999f))
        assertEquals("100%", formatSharePercent(1f))
        assertEquals("100%", formatSharePercent(1.2f))
    }

    private fun track(
        format: String = "FLAC",
        sampleRate: Int = 44_100,
        bitDepth: Int = 16,
        artists: List<String> = listOf("Artist"),
        albumArtists: List<String> = listOf("Album Artist")
    ): TrackSummary = TrackSummary(
        fileId = 1L,
        trackFingerprint = "fp",
        semanticKey = "title|artist|180",
        contentUri = "content://1",
        relativePath = "Music/sync/",
        fileName = "song.flac",
        title = "Title",
        sortKey = "title",
        artistSortKey = null,
        albumKey = "album",
        albumName = "Album",
        albumArtists = albumArtists,
        artists = artists,
        genres = emptyList(),
        year = null,
        trackNumber = null,
        discNumber = null,
        durationMs = 180_000L,
        format = format,
        sampleRate = sampleRate,
        bitRate = 1_000_000,
        bitDepth = bitDepth,
        hasArtwork = false,
        isHiRes = false,
        dateAddedMs = 0L,
        isExcluded = false,
        isForceIncluded = false
    )
}
