package app.curetto.player.core.database

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackSearchQueryTest {
    @Test
    fun blankAndWhitespaceQueriesReturnEmpty() {
        assertEquals(ParsedTrackSearchQuery("", "", ""), parseTrackSearchQuery(""))
        assertEquals(ParsedTrackSearchQuery("", "", ""), parseTrackSearchQuery("   \t\n  "))
    }

    @Test
    fun shortAsciiAndCjkQueriesUseLikeSlots() {
        assertEquals(
            ParsedTrackSearchQuery("", "夜", "TV"),
            parseTrackSearchQuery("夜 TV")
        )
        assertEquals(
            ParsedTrackSearchQuery("", "a", ""),
            parseTrackSearchQuery("  a  ")
        )
    }

    @Test
    fun longTokensBuildQuotedFts5MatchQuery() {
        assertEquals(
            ParsedTrackSearchQuery("\"starlight\"", "", ""),
            parseTrackSearchQuery("starlight")
        )
        assertEquals(
            ParsedTrackSearchQuery("\"starlight\" \"collection\"", "", ""),
            parseTrackSearchQuery("starlight   collection")
        )
    }

    @Test
    fun mixedLongAndShortTokensSplitCorrectly() {
        assertEquals(
            ParsedTrackSearchQuery("\"プリキュア\"", "TV", ""),
            parseTrackSearchQuery("プリキュア TV")
        )
    }

    @Test
    fun deduplicatesTokensCaseInsensitively() {
        assertEquals(
            ParsedTrackSearchQuery("\"abc\"", "tv", ""),
            parseTrackSearchQuery("abc ABC tv TV")
        )
    }

    @Test
    fun truncatesShortTokensAfterFirstTwo() {
        assertEquals(
            ParsedTrackSearchQuery("\"long\"", "ab", "cd"),
            parseTrackSearchQuery("ab cd ef long")
        )
    }

    @Test
    fun escapesDoubleQuotesInFts5Tokens() {
        assertEquals(
            ParsedTrackSearchQuery("\"a\"\"b\"", "", ""),
            parseTrackSearchQuery("a\"b")
        )
        assertEquals(
            ParsedTrackSearchQuery("\"\"\"hi\"\"\"", "", ""),
            parseTrackSearchQuery("\"hi\"")
        )
    }

    @Test
    fun escapesLikeWildcardsAndBackslashes() {
        assertEquals("\\%\\_", escapeLikeQuery("%_"))
        assertEquals("a\\\\b\\%c\\_d", escapeLikeQuery("a\\b%c_d"))
        assertEquals(
            ParsedTrackSearchQuery("", "\\%\\_", "a\\\\"),
            parseTrackSearchQuery("%_ a\\")
        )
    }
}
