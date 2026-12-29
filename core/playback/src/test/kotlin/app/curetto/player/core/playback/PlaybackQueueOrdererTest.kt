package app.curetto.player.core.playback

import app.curetto.player.core.database.dao.PlaySignalProjection
import app.curetto.player.core.model.PlayEndReason
import app.curetto.player.core.model.PlayOrderMode
import app.curetto.player.core.model.TrackSummary
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQueueOrdererTest {
    private val nowMs = 1_700_000_000_000L

    private fun orderer(signals: List<PlaySignalProjection> = emptyList()): PlaybackQueueOrderer =
        PlaybackQueueOrderer(
            loadSignals = { sinceMs -> signals.filter { it.startedAtMs >= sinceMs } },
            smartQueueRanker = SmartQueueRanker(
                nowMs = { nowMs },
                random = FixedRandom(0.5)
            ),
            nowMs = { nowMs }
        )

    private fun track(id: Long, name: String = "track-$id"): TrackSummary = TrackSummary(
        fileId = id,
        trackFingerprint = "fp-$id",
        semanticKey = "semantic-$id",
        contentUri = "content://$id",
        relativePath = "Music/$name.flac",
        fileName = "$name.flac",
        title = name,
        sortKey = name,
        albumKey = "album-$id",
        albumName = "Album $id",
        albumArtists = listOf("Artist $id"),
        artists = listOf("Artist $id"),
        genres = emptyList(),
        year = null,
        trackNumber = null,
        discNumber = null,
        durationMs = 180_000L,
        format = "flac",
        sampleRate = 44_100,
        bitRate = 1_000,
        bitDepth = 16,
        hasArtwork = false,
        isHiRes = false,
        dateAddedMs = 0L,
        isExcluded = false,
        isForceIncluded = false
    )

    private fun signal(
        id: Long,
        ageMs: Long,
        isValidPlay: Boolean = true,
        isManualSelection: Boolean = false,
        endReason: String = PlayEndReason.COMPLETED.name
    ): PlaySignalProjection = PlaySignalProjection(
        trackFingerprint = "fp-$id",
        semanticKey = "semantic-$id",
        startedAtMs = nowMs - ageMs,
        isValidPlay = isValidPlay,
        isManualSelection = isManualSelection,
        endReason = endReason
    )

    private fun minutes(count: Long): Long = count * 60L * 1_000L

    private fun days(count: Long): Long = count * 24L * 60L * 60L * 1_000L

    @Test
    fun `shuffle mode keeps current at index 0 includes all others and does not pin old next`() =
        runTest {
            val tracks = (1L..5L).map { id -> track(id) }
            // Track 3 is the old next track; mark it recently played so shuffle pushes it tail.
            val signals = listOf(signal(id = 3L, ageMs = minutes(10)))

            val plan = orderer(signals).prepareLiveReorderTracks(
                visibleQueue = tracks,
                currentIdx = 1,
                originalSnapshot = tracks,
                manuallyQueuedCounts = emptyMap(),
                mode = PlayOrderMode.SHUFFLE
            ) as LiveReorderTracksPlan.Reordered

            assertEquals(2L, plan.currentFileId)
            assertNull(plan.keepNextFileId)
            assertEquals(2L, plan.expectedIds.first())
            assertNotEquals(3L, plan.expectedIds[1])
            assertEquals(3L, plan.expectedIds.last())
            assertEquals(setOf(1L, 3L, 4L, 5L), plan.upcomingTracks.map { it.fileId }.toSet())
            assertEquals(
                listOf(2L) + plan.upcomingTracks.map { it.fileId },
                plan.expectedIds
            )
        }

    @Test
    fun `smart pick ranks all others cleanly without pinning old next`() = runTest {
        val tracks = (1L..5L).map { id -> track(id) }
        val signals = List(6) { signal(id = 5L, ageMs = days(2)) } +
            listOf(signal(id = 3L, ageMs = minutes(15), isValidPlay = false, endReason = "SKIPPED"))

        val plan = orderer(signals).prepareLiveReorderTracks(
            visibleQueue = tracks,
            currentIdx = 1,
            originalSnapshot = tracks,
            manuallyQueuedCounts = emptyMap(),
            mode = PlayOrderMode.SMART_PICK
        ) as LiveReorderTracksPlan.Reordered

        assertEquals(2L, plan.currentFileId)
        assertNull(plan.keepNextFileId)
        assertEquals(2L, plan.expectedIds.first())
        assertEquals(5L, plan.expectedIds[1])
        assertEquals(setOf(1L, 2L, 3L, 4L, 5L), plan.expectedIds.toSet())
        assertEquals(5, plan.expectedIds.size)
        assertEquals(plan.expectedIds.drop(1), plan.upcomingTracks.map { it.fileId })
    }

    @Test
    fun `smart pick keeps next without duplicating when target first matches old next`() = runTest {
        val tracks = (1L..5L).map { id -> track(id) }
        // Strong signals make old next (track 3) rank first in SMART_PICK.
        val signals = List(8) { signal(id = 3L, ageMs = days(1)) }

        val plan = orderer(signals).prepareLiveReorderTracks(
            visibleQueue = tracks,
            currentIdx = 1,
            originalSnapshot = tracks,
            manuallyQueuedCounts = emptyMap(),
            mode = PlayOrderMode.SMART_PICK
        ) as LiveReorderTracksPlan.Reordered

        assertEquals(2L, plan.currentFileId)
        assertEquals(3L, plan.keepNextFileId)
        assertEquals(listOf(2L, 3L), plan.expectedIds.take(2))
        assertTrue(plan.upcomingTracks.none { it.fileId == 3L })
        assertEquals(setOf(1L, 4L, 5L), plan.upcomingTracks.map { it.fileId }.toSet())
        assertEquals(
            listOf(2L, 3L) + plan.upcomingTracks.map { it.fileId },
            plan.expectedIds
        )
    }

    @Test
    fun `sequential mode restores original snapshot order around current track`() = runTest {
        val original = (1L..5L).map { id -> track(id) }
        val shuffledVisible = listOf(
            original[2],
            original[0],
            original[4],
            original[1],
            original[3]
        )

        val plan = orderer().prepareLiveReorderTracks(
            visibleQueue = shuffledVisible,
            currentIdx = 0,
            originalSnapshot = original,
            manuallyQueuedCounts = emptyMap(),
            mode = PlayOrderMode.SEQUENTIAL
        ) as LiveReorderTracksPlan.Sequential

        assertEquals(3L, plan.currentFileId)
        assertNull(plan.keepNextFileId)
        assertEquals(listOf(1L, 2L), plan.beforeTracks.map { it.fileId })
        assertEquals(listOf(4L, 5L), plan.afterTracks.map { it.fileId })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), plan.expectedIds)
    }

    @Test
    fun `manually enqueued items stay immediately after current in exact order`() = runTest {
        val original = (1L..5L).map { id -> track(id) }
        // User enqueued track 5 then track 1 as "Play next" right after track 2.
        val visible = listOf(
            original[0],
            original[1],
            original[4],
            original[0],
            original[2],
            original[3]
        )
        val signals = List(6) { signal(id = 4L, ageMs = days(1)) }

        val plan = orderer(signals).prepareLiveReorderTracks(
            visibleQueue = visible,
            currentIdx = 1,
            originalSnapshot = original,
            manuallyQueuedCounts = mapOf(5L to 1, 1L to 1),
            mode = PlayOrderMode.SMART_PICK
        ) as LiveReorderTracksPlan.Reordered

        assertEquals(2L, plan.currentFileId)
        assertEquals(5L, plan.keepNextFileId)
        assertEquals(listOf(1L, 4L, 3L), plan.upcomingTracks.map { it.fileId })
        assertEquals(listOf(2L, 5L, 1L, 4L, 3L), plan.expectedIds)
    }

    @Test
    fun `falls back to visible queue when original snapshot is empty or missing current`() =
        runTest {
            val visible = listOf(track(10L), track(20L), track(30L), track(40L))
            val signals = List(6) { signal(id = 40L, ageMs = days(1)) }

            val emptySeq = orderer().prepareLiveReorderTracks(
                visibleQueue = visible,
                currentIdx = 1,
                originalSnapshot = emptyList(),
                manuallyQueuedCounts = emptyMap(),
                mode = PlayOrderMode.SEQUENTIAL
            ) as LiveReorderTracksPlan.Sequential
            assertEquals(listOf(10L, 20L, 30L, 40L), emptySeq.expectedIds)

            val staleSnapshot = listOf(track(99L), track(100L))
            val missingSmart = orderer(signals).prepareLiveReorderTracks(
                visibleQueue = visible,
                currentIdx = 1,
                originalSnapshot = staleSnapshot,
                manuallyQueuedCounts = emptyMap(),
                mode = PlayOrderMode.SMART_PICK
            ) as LiveReorderTracksPlan.Reordered
            assertEquals(20L, missingSmart.currentFileId)
            assertNull(missingSmart.keepNextFileId)
            assertEquals(40L, missingSmart.expectedIds[1])
            assertEquals(setOf(10L, 20L, 30L, 40L), missingSmart.expectedIds.toSet())
        }

    private class FixedRandom(private val value: Double) : Random() {
        override fun nextBits(bitCount: Int): Int = 0

        override fun nextDouble(): Double = value
    }
}
