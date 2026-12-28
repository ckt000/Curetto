package app.curetto.player.feature.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackDetailLyricsTest {
    @Test
    fun mapsSupportedEmbeddedLyricsFormats() {
        assertEquals("ID3 USLT", embeddedLyricsFormatLabel("mp3"))
        assertEquals("ID3 USLT", embeddedLyricsFormatLabel(" WAV "))
        assertEquals("Vorbis Comment", embeddedLyricsFormatLabel("flac"))
    }

    @Test
    fun returnsNullForFormatsWithoutEmbeddedLyricsReader() {
        assertNull(embeddedLyricsFormatLabel("M4A"))
        assertNull(embeddedLyricsFormatLabel("OGG"))
        assertNull(embeddedLyricsFormatLabel(""))
    }

    @Test
    fun roundsBitrateKbpsWithoutOverflow() {
        assertEquals(0, bitrateKbps(0))
        assertEquals(0, bitrateKbps(-1000))
        assertEquals(0, bitrateKbps(499))
        assertEquals(1, bitrateKbps(500))
        assertEquals(320, bitrateKbps(320_000))
        assertEquals(2_147_484, bitrateKbps(Int.MAX_VALUE))
    }

    @Test
    fun joinTrackPathInsertsMissingSlash() {
        assertEquals("Music/sync/song.flac", joinTrackPath("Music/sync/", "song.flac"))
        assertEquals("Music/sync/song.flac", joinTrackPath("Music/sync", "song.flac"))
        assertEquals("song.flac", joinTrackPath("", "song.flac"))
    }
}
