package app.curetto.player.core.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaStoreScannerTest {
    @Test
    fun keepsPlainTrackNumbersWithoutDisc() {
        assertEquals(3 to null, parseMediaStoreTrackAndDisc(rawTrack = 3, rawDisc = null))
    }

    @Test
    fun splitsDiscAndTrackFromEncodedTrackColumn() {
        assertEquals(3 to 1, parseMediaStoreTrackAndDisc(rawTrack = 1003, rawDisc = null))
        assertEquals(1 to 2, parseMediaStoreTrackAndDisc(rawTrack = 2001, rawDisc = null))
    }

    @Test
    fun prefersExplicitDiscNumberColumn() {
        assertEquals(1 to 3, parseMediaStoreTrackAndDisc(rawTrack = 2001, rawDisc = 3))
    }

    @Test
    fun returnsNullTrackWhenEncodedTrackHasNoRemainder() {
        assertEquals(null to 1, parseMediaStoreTrackAndDisc(rawTrack = 1000, rawDisc = null))
    }

    @Test
    fun ignoresNonPositiveColumns() {
        assertEquals(null to null, parseMediaStoreTrackAndDisc(rawTrack = 0, rawDisc = 0))
        assertEquals(null to 2, parseMediaStoreTrackAndDisc(rawTrack = null, rawDisc = 2))
        assertEquals(null to null, parseMediaStoreTrackAndDisc(rawTrack = null, rawDisc = null))
    }

    @Test
    fun keepsFusePendingLrcRowsWithoutDateExpires() {
        assertEquals(false, shouldSkipPendingLrc(isPending = true, dateExpiresSec = null))
    }

    @Test
    fun skipsMediaStoreApiPendingLrcRowsWithDateExpires() {
        assertEquals(true, shouldSkipPendingLrc(isPending = true, dateExpiresSec = 1_700_000_000L))
    }

    @Test
    fun keepsPublishedLrcRowsEvenWithDateExpires() {
        assertEquals(false, shouldSkipPendingLrc(isPending = false, dateExpiresSec = null))
        assertEquals(false, shouldSkipPendingLrc(isPending = false, dateExpiresSec = 1L))
    }

    @Test
    fun ranksExternalLyricsPriorityTiers() {
        assertEquals(3, externalLyricsPriority(isTtml = true, isPending = false))
        assertEquals(2, externalLyricsPriority(isTtml = false, isPending = false))
        assertEquals(1, externalLyricsPriority(isTtml = true, isPending = true))
        assertEquals(0, externalLyricsPriority(isTtml = false, isPending = true))
    }

    @Test
    fun ordersPublishedTtmlAbovePublishedLrcAbovePendingTtmlAbovePendingLrc() {
        val publishedTtml = externalLyricsPriority(isTtml = true, isPending = false)
        val publishedLrc = externalLyricsPriority(isTtml = false, isPending = false)
        val pendingTtml = externalLyricsPriority(isTtml = true, isPending = true)
        val pendingLrc = externalLyricsPriority(isTtml = false, isPending = true)

        assertTrue(publishedTtml > publishedLrc)
        assertTrue(publishedLrc > pendingTtml)
        assertTrue(pendingTtml > pendingLrc)
        assertEquals(
            listOf(3, 2, 1, 0),
            listOf(publishedTtml, publishedLrc, pendingTtml, pendingLrc)
        )
    }

    @Test
    fun classifiesSafLyricsUrisBySchemeAndTreeSegment() {
        val safUri =
            "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/a.lrc"
        val safUpperUri = "CONTENT://com.example.docs/TREE/root/document/b.ttml"
        val mediaStoreUri = "content://media/external/file/42"

        assertTrue(isSafLyricsUri(safUri))
        assertTrue(isSafLyricsUri(safUpperUri))
        assertFalse(isSafLyricsUri(mediaStoreUri))
        assertFalse(isSafLyricsUri("https://example.com/tree/a.lrc"))
        assertFalse(isSafLyricsUri("file:///storage/emulated/0/tree/a.lrc"))
    }

    @Test
    fun resolveUriPreservesExistingUriOnlyForIncompleteSourceAndPrefersFreshMatch() {
        val key = "music/|song"
        val oldSafUri = "content://com.android.externalstorage.documents/tree/p/document/old.lrc"
        val oldMediaUri = "content://media/external/file/10"
        val freshUri = "content://media/external/file/99"

        val complete = ExternalLyricsScanResult(
            files = emptyMap(),
            mediaStoreComplete = true,
            safComplete = true
        )
        assertNull(complete.resolveUri(key, oldSafUri))
        assertNull(complete.resolveUri(key, oldMediaUri))
        assertNull(complete.resolveUri(key, null))

        val safIncomplete = ExternalLyricsScanResult(
            files = emptyMap(),
            mediaStoreComplete = true,
            safComplete = false
        )
        assertEquals(oldSafUri, safIncomplete.resolveUri(key, oldSafUri))
        assertNull(safIncomplete.resolveUri(key, oldMediaUri))
        assertNull(safIncomplete.resolveUri(key, null))

        val mediaIncomplete = ExternalLyricsScanResult(
            files = emptyMap(),
            mediaStoreComplete = false,
            safComplete = true
        )
        assertNull(mediaIncomplete.resolveUri(key, oldSafUri))
        assertEquals(oldMediaUri, mediaIncomplete.resolveUri(key, oldMediaUri))
        assertNull(mediaIncomplete.resolveUri(key, null))

        val bothIncompleteWithFresh = ExternalLyricsScanResult(
            files = mapOf(key to freshUri),
            mediaStoreComplete = false,
            safComplete = false
        )
        assertEquals(freshUri, bothIncompleteWithFresh.resolveUri(key, oldSafUri))
        assertEquals(freshUri, bothIncompleteWithFresh.resolveUri(key, oldMediaUri))
    }
}
