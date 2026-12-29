package app.curetto.player.core.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanObserverGateTest {
    @Test
    fun `background events set pendingRescan without scheduling and coalesce`() {
        val gate = ScanObserverGate()

        val first = gate.onMediaChanged("content://media/external/file/1")
        val second = gate.onMediaChanged("content://media/external/file/2")

        assertEquals(ScanObserverDecision.None, first)
        assertEquals(ScanObserverDecision.None, second)
        assertTrue(gate.pendingRescan)

        val flush = gate.onForegroundChanged(true)
        assertEquals(
            ScanObserverDecision.ScheduleScan(
                delayMs = ScanObserverGate.FOREGROUND_FLUSH_DELAY_MS,
                uriToInspect = null
            ),
            flush
        )
        assertFalse(gate.pendingRescan)
        assertTrue(gate.isForeground)
    }

    @Test
    fun `foreground transition is a no-op when clean`() {
        val gate = ScanObserverGate()

        assertEquals(ScanObserverDecision.None, gate.onForegroundChanged(true))
        assertTrue(gate.isForeground)
        assertFalse(gate.pendingRescan)
    }

    @Test
    fun `background transition cancels pending debounce and marks pendingRescan`() {
        val gate = ScanObserverGate()
        gate.onForegroundChanged(true)

        val scheduled = gate.onMediaChanged("content://media/external/file/10")
        assertEquals(
            ScanObserverDecision.ScheduleScan(
                delayMs = ScanObserverGate.DEBOUNCE_MS,
                uriToInspect = "content://media/external/file/10"
            ),
            scheduled
        )

        val backgroundDecision = gate.onForegroundChanged(false)
        assertEquals(ScanObserverDecision.None, backgroundDecision)
        assertFalse(gate.isForeground)
        assertTrue(gate.pendingRescan)

        val resumeDecision = gate.onForegroundChanged(true)
        assertEquals(
            ScanObserverDecision.ScheduleScan(
                delayMs = ScanObserverGate.FOREGROUND_FLUSH_DELAY_MS,
                uriToInspect = null
            ),
            resumeDecision
        )
        assertFalse(gate.pendingRescan)
    }

    @Test
    fun `foreground debounce tracks single item URI and widens on multiple or null URIs`() {
        val gate = ScanObserverGate()
        gate.onForegroundChanged(true)

        val first = gate.onMediaChanged("content://media/external/file/42")
        assertEquals(
            ScanObserverDecision.ScheduleScan(
                delayMs = ScanObserverGate.DEBOUNCE_MS,
                uriToInspect = "content://media/external/file/42"
            ),
            first
        )

        val second = gate.onMediaChanged("content://media/external/file/43")
        assertEquals(
            ScanObserverDecision.ScheduleScan(
                delayMs = ScanObserverGate.DEBOUNCE_MS,
                uriToInspect = null
            ),
            second
        )

        gate.onScanDispatched()

        val afterDispatch = gate.onMediaChanged("content://media/external/file/44")
        assertEquals(
            ScanObserverDecision.ScheduleScan(
                delayMs = ScanObserverGate.DEBOUNCE_MS,
                uriToInspect = "content://media/external/file/44"
            ),
            afterDispatch
        )

        gate.onScanDispatched()

        val nullUri = gate.onMediaChanged(null)
        assertEquals(
            ScanObserverDecision.ScheduleScan(
                delayMs = ScanObserverGate.DEBOUNCE_MS,
                uriToInspect = null
            ),
            nullUri
        )
    }

    @Test
    fun `isRelevantMediaFilesRow matches audio and sidecar lyric files`() {
        assertTrue(isRelevantMediaFilesRow(mediaType = 2, displayName = "track.flac"))
        assertTrue(isRelevantMediaFilesRow(mediaType = 0, displayName = "track.lrc"))
        assertTrue(isRelevantMediaFilesRow(mediaType = 0, displayName = "TRACK.LRC"))
        assertTrue(isRelevantMediaFilesRow(mediaType = 0, displayName = "track.ttml"))
        assertTrue(isRelevantMediaFilesRow(mediaType = 0, displayName = "TRACK.TTML"))
        assertTrue(
            isRelevantMediaFilesRow(mediaType = 9, displayName = null, audioMediaType = 9)
        )

        assertFalse(isRelevantMediaFilesRow(mediaType = 1, displayName = "photo.jpg"))
        assertFalse(isRelevantMediaFilesRow(mediaType = 0, displayName = "notes.txt"))
        assertFalse(isRelevantMediaFilesRow(mediaType = null, displayName = null))
        assertFalse(isRelevantMediaFilesRow(mediaType = 1, displayName = null))
    }
}
