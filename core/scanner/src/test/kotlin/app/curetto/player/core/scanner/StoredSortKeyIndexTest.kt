package app.curetto.player.core.scanner

import app.curetto.player.core.database.entity.TrackSortKeyEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoredSortKeyIndexTest {
    @Test
    fun partialRowsDoNotShadowEachOtherBySemanticKey() {
        val olderTitleOnly = TrackSortKeyEntity(
            trackFingerprint = "fp-title",
            semanticKey = "sem-1",
            titleSortKey = "ヨルニカケル",
            artistSortKey = null,
            updatedAtMs = 100L
        )
        val newerArtistOnly = TrackSortKeyEntity(
            trackFingerprint = "fp-artist",
            semanticKey = "sem-1",
            titleSortKey = null,
            artistSortKey = "ヤオソビ",
            updatedAtMs = 200L
        )

        val index = StoredSortKeyIndex(listOf(olderTitleOnly, newerArtistOnly))
        assertEquals("よるにかける", index.findTitleSortKey("fp-other", "sem-1"))
        assertEquals("やおそび", index.findArtistSortKey("fp-other", "sem-1"))

        val reversedIndex = StoredSortKeyIndex(listOf(newerArtistOnly, olderTitleOnly))
        assertEquals("よるにかける", reversedIndex.findTitleSortKey("fp-other", "sem-1"))
        assertEquals("やおそび", reversedIndex.findArtistSortKey("fp-other", "sem-1"))
    }

    @Test
    fun exactFingerprintInheritsMissingSiblingFieldFromSemanticKey() {
        val exactTitleOnly = TrackSortKeyEntity(
            trackFingerprint = "fp-exact",
            semanticKey = "sem-1",
            titleSortKey = "あいうえお",
            artistSortKey = "   ",
            updatedAtMs = 50L
        )
        val siblingArtistOnly = TrackSortKeyEntity(
            trackFingerprint = "fp-sibling",
            semanticKey = "sem-1",
            titleSortKey = "かきくけこ",
            artistSortKey = "さしすせそ",
            updatedAtMs = 500L
        )

        val index = StoredSortKeyIndex(listOf(exactTitleOnly, siblingArtistOnly))
        assertEquals("あいうえお", index.findTitleSortKey("fp-exact", "sem-1"))
        assertEquals("さしすせそ", index.findArtistSortKey("fp-exact", "sem-1"))
    }

    @Test
    fun prefersNewestTimestampWithDeterministicTieBreak() {
        val oldEntry = TrackSortKeyEntity(
            trackFingerprint = "fp-z",
            semanticKey = "sem-1",
            titleSortKey = "ふるい",
            artistSortKey = null,
            updatedAtMs = 100L
        )
        val tieA = TrackSortKeyEntity(
            trackFingerprint = "fp-a",
            semanticKey = "sem-1",
            titleSortKey = "たいえー",
            artistSortKey = "あーてぃすとえー",
            updatedAtMs = 300L
        )
        val tieB = TrackSortKeyEntity(
            trackFingerprint = "fp-b",
            semanticKey = "sem-1",
            titleSortKey = "たいびー",
            artistSortKey = "あーてぃすとびー",
            updatedAtMs = 300L
        )

        val forward = StoredSortKeyIndex(listOf(oldEntry, tieA, tieB))
        val backward = StoredSortKeyIndex(listOf(tieB, tieA, oldEntry))

        assertEquals("たいびー", forward.findTitleSortKey("fp-none", "sem-1"))
        assertEquals("たいびー", backward.findTitleSortKey("fp-none", "sem-1"))
        assertEquals("あーてぃすとびー", forward.findArtistSortKey("fp-none", "sem-1"))
        assertEquals("あーてぃすとびー", backward.findArtistSortKey("fp-none", "sem-1"))
    }

    @Test
    fun semanticKeySetsAlignWithValidNonBlankEntriesOnly() {
        val blankSemantic = TrackSortKeyEntity(
            trackFingerprint = "fp-1",
            semanticKey = "  ",
            titleSortKey = "あ",
            artistSortKey = "い",
            updatedAtMs = 1L
        )
        val titleOnly = TrackSortKeyEntity(
            trackFingerprint = "fp-2",
            semanticKey = "sem-title",
            titleSortKey = "う",
            artistSortKey = null,
            updatedAtMs = 2L
        )
        val whitespaceOnly = TrackSortKeyEntity(
            trackFingerprint = "fp-3",
            semanticKey = "sem-empty",
            titleSortKey = "   ",
            artistSortKey = "",
            updatedAtMs = 3L
        )
        val artistOnly = TrackSortKeyEntity(
            trackFingerprint = "fp-4",
            semanticKey = "sem-artist",
            titleSortKey = null,
            artistSortKey = "え",
            updatedAtMs = 4L
        )

        val index = StoredSortKeyIndex(listOf(blankSemantic, titleOnly, whitespaceOnly, artistOnly))
        assertEquals(setOf("sem-title"), index.titleSemanticKeys)
        assertEquals(setOf("sem-artist"), index.artistSemanticKeys)
        assertNull(index.findTitleSortKey("fp-missing", "  "))
        assertNull(index.findArtistSortKey("fp-missing", "sem-empty"))
        assertNull(index.findTitleSortKey("fp-missing", "sem-artist"))
        assertNull(index.findArtistSortKey("fp-missing", "sem-title"))
    }
}
