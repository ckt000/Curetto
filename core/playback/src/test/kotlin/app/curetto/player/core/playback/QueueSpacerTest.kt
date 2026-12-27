package app.curetto.player.core.playback

import app.curetto.player.core.model.TrackSummary
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueSpacerTest {
    private fun track(id: String, artist: String, albumKey: String = "album-$id"): TrackSummary =
        TrackSummary(
            fileId = id.hashCode().toLong(),
            trackFingerprint = "fp-$id",
            semanticKey = "sem-$id",
            contentUri = "content://$id",
            relativePath = "Music/sync/$id.flac",
            fileName = "$id.flac",
            title = id,
            sortKey = id,
            albumKey = albumKey,
            albumName = albumKey,
            albumArtists = listOf(artist),
            artists = listOf(artist),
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

    @Test
    fun `space separates consecutive tracks by the same artist`() {
        val tracks = listOf(
            track("a1", "Alpha", "alb-a1"),
            track("a2", "Alpha", "alb-a2"),
            track("a3", "Alpha", "alb-a3"),
            track("b1", "Beta", "alb-b1"),
            track("c1", "Gamma", "alb-c1")
        )

        val spaced = QueueSpacer.space(tracks)

        assertEquals(tracks.toSet(), spaced.toSet())
        assertEquals("a1", spaced[0].title)
        assertEquals("b1", spaced[1].title)
        assertEquals("c1", spaced[2].title)
    }

    @Test
    fun `space honors anchor tracks so the first queued song avoids matching current artist`() {
        val current = track("curr", "Alpha", "alb-alpha")
        val candidates = listOf(
            track("a1", "Alpha", "alb-alpha"),
            track("b1", "Beta", "alb-beta")
        )

        val spaced = QueueSpacer.space(candidates, anchorTracks = listOf(current))

        assertNotEquals("Alpha", spaced.first().artists.first())
        assertEquals(listOf("b1", "a1"), spaced.map { it.title })
    }

    @Test
    fun `space keeps all tracks when every song shares the same artist and album`() {
        val tracks = listOf(
            track("t1", "Solo", "alb-one"),
            track("t2", "Solo", "alb-one"),
            track("t3", "Solo", "alb-one")
        )

        val spaced = QueueSpacer.space(tracks)

        assertEquals(tracks.map { it.title }, spaced.map { it.title })
    }

    @Test
    fun `space evicts older anchors from the artist window`() {
        val current = track("curr", "Alpha", "alb-alpha")
        val manual1 = track("m1", "Beta", "alb-beta")
        val manual2 = track("m2", "Gamma", "alb-gamma")
        val candidates = listOf(track("a1", "Alpha", "alb-a1"))

        val spaced = QueueSpacer.space(
            candidates,
            anchorTracks = listOf(current, manual1, manual2)
        )

        assertEquals(listOf("a1"), spaced.map { it.title })
    }

    @Test
    fun `space blocks all anchor artists still inside the artist window`() {
        val current = track("curr", "Alpha", "alb-alpha")
        val manual1 = track("m1", "Beta", "alb-beta")
        val candidates = listOf(
            track("a1", "Alpha", "alb-a1"),
            track("b1", "Beta", "alb-b1"),
            track("c1", "Gamma", "alb-c1")
        )

        val spaced = QueueSpacer.space(
            candidates,
            anchorTracks = listOf(current, manual1)
        )

        assertEquals("c1", spaced.first().title)
        assertEquals(listOf("c1", "a1", "b1"), spaced.map { it.title })
    }

    @Test
    fun `shuffleWithRecentDeprioritization pushes recent tracks to the tail`() {
        val fresh1 = track("f1", "Alpha")
        val fresh2 = track("f2", "Beta")
        val fresh3 = track("f3", "Gamma")
        val recent1 = track("r1", "Delta")
        val recent2 = track("r2", "Epsilon")

        val shuffled = QueueSpacer.shuffleWithRecentDeprioritization(
            tracks = listOf(recent1, fresh1, recent2, fresh2, fresh3),
            recentFingerprints = setOf("fp-r1", "fp-r2"),
            random = Random(42)
        )

        assertEquals(5, shuffled.size)
        val firstThree = shuffled.take(3).map { it.title }.toSet()
        val lastTwo = shuffled.takeLast(2).map { it.title }.toSet()
        assertEquals(setOf("f1", "f2", "f3"), firstThree)
        assertEquals(setOf("r1", "r2"), lastTwo)
        assertTrue(shuffled.all { it in setOf(fresh1, fresh2, fresh3, recent1, recent2) })
    }
}
