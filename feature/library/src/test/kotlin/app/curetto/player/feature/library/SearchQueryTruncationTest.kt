package app.curetto.player.feature.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SearchQueryTruncationTest {
    @Test
    fun leavesQueryShorterThanLimitUnchanged() {
        assertEquals("ambient", truncateSearchQuery("ambient", maxLength = 10))
    }

    @Test
    fun leavesQueryAtExactLimitUnchanged() {
        assertEquals("abcde", truncateSearchQuery("abcde", maxLength = 5))
    }

    @Test
    fun truncatesBmpOverflowAtExactLimit() {
        assertEquals("abcdef", truncateSearchQuery("abcdefgh", maxLength = 6))
    }

    @Test
    fun dropsDanglingHighSurrogateAtBoundary() {
        val emoji = "\uD83C\uDFB5"
        val truncated = truncateSearchQuery("a${emoji}b", maxLength = 2)

        assertEquals("a", truncated)
        assertFalse(truncated.last().isHighSurrogate())
    }

    @Test
    fun keepsFullSurrogatePairEndingExactlyAtLimit() {
        val emoji = "\uD83C\uDFB5"
        assertEquals("a$emoji", truncateSearchQuery("a${emoji}b", maxLength = 3))
    }

    @Test
    fun handlesZeroAndOneLimitWithLeadingSurrogatePair() {
        val emoji = "\uD83C\uDFB5"
        assertEquals("", truncateSearchQuery(emoji, maxLength = 0))
        assertEquals("", truncateSearchQuery(emoji, maxLength = 1))
    }
}
