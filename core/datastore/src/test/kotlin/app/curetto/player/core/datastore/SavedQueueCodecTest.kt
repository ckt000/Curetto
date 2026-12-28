package app.curetto.player.core.datastore

import org.junit.Assert.assertEquals
import org.junit.Test

class SavedQueueCodecTest {
    @Test
    fun emptyListRoundTripsToEmptyString() {
        val encoded = encodeQueueFileIds(emptyList())
        assertEquals("", encoded)
        assertEquals(emptyList<Long>(), decodeQueueFileIds(encoded))
    }

    @Test
    fun nullDecodesToEmptyList() {
        assertEquals(emptyList<Long>(), decodeQueueFileIds(null))
    }

    @Test
    fun singleTrackRoundTrips() {
        val fileIds = listOf(42L)
        assertEquals("42", encodeQueueFileIds(fileIds))
        assertEquals(fileIds, decodeQueueFileIds("42"))
    }

    @Test
    fun multipleTracksRoundTrip() {
        val fileIds = listOf(1L, 23L, 456L)
        val encoded = encodeQueueFileIds(fileIds)
        assertEquals("1,23,456", encoded)
        assertEquals(fileIds, decodeQueueFileIds(encoded))
    }

    @Test
    fun blankAndInvalidTokensAreFiltered() {
        assertEquals(listOf(1L, 2L, 4L), decodeQueueFileIds(" 1, ,abc, 2 ,,3.5,4"))
    }

    @Test
    fun leadingAndTrailingCommasAreIgnored() {
        assertEquals(listOf(7L, 8L), decodeQueueFileIds(",7,,8,"))
    }

    @Test
    fun savedPlaybackQueueDefaultsCurrentIndexToUnset() {
        val queue = SavedPlaybackQueue(
            fileIds = listOf(1L, 2L),
            currentFileId = 2L,
            playOrderMode = "SEQUENTIAL",
            repeatMode = "OFF"
        )
        assertEquals(-1, queue.currentIndex)
    }

    @Test
    fun safTreeUrisRoundTripWithUnicodeAndSpecialCharacters() {
        val entries = mapOf(
            "Music/sync/" to "content://com.android.externalstorage.documents/tree/primary%3AMusic",
            "Music/日本語=テスト/" to "content://provider/tree/abc:def\nignored"
        )
        val encoded = encodeSafTreeUris(entries)
        assertEquals(entries, decodeSafTreeUris(encoded))
    }

    @Test
    fun safTreeUrisDecoderDropsInvalidAndEmptyInputs() {
        assertEquals(emptyMap<String, String>(), decodeSafTreeUris(null))
        assertEquals(emptyMap<String, String>(), decodeSafTreeUris(""))
        assertEquals(emptyMap<String, String>(), decodeSafTreeUris("invalid-line\n:missing\nfoo:"))
    }
}
