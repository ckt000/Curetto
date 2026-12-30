package app.curetto.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterPatternPolicyTest {
    @Test
    fun lengthBoundaryAllows200AndRejects201() {
        assertEquals(200, FilterPatternPolicy.MAX_RULE_PATTERN_LENGTH)
        val exact200 = "ab".repeat(100)
        val over201 = "${exact200}c"
        assertEquals(200, exact200.length)
        assertEquals(201, over201.length)

        assertFalse(FilterPatternPolicy.hasNestedQuantifier(exact200))
        assertNotNull(FilterPatternPolicy.compileRegex(exact200))
        assertNull(FilterPatternPolicy.regexError(exact200))

        assertNull(FilterPatternPolicy.compileRegex(over201))
        assertEquals(RulePatternError.TOO_LONG, FilterPatternPolicy.regexError(over201))

        val tooLongAndNested = "(a+)+" + "a".repeat(200)
        assertEquals(RulePatternError.TOO_LONG, FilterPatternPolicy.regexError(tooLongAndNested))
    }

    @Test
    fun nestedQuantifiersAndBacktrackingBypassesAreRejected() {
        listOf(
            "(a+)+",
            "(a*)+",
            "(ab+){2}",
            "(a|a)+",
            "((a|a))+",
            "((?:a|a))+",
            "(a?)+",
            "(a?a)+",
            ".*.*.*",
            ".*.*.*.*!$",
            "\\Q[\\E(a+)+$",
            "(?x)(a+) +$",
            "(a)\\1+",
            "(?<g>a)\\k<g>"
        ).forEach { pattern ->
            assertTrue(pattern, FilterPatternPolicy.hasNestedQuantifier(pattern))
            assertNull(pattern, FilterPatternPolicy.compileRegex(pattern))
            assertEquals(
                pattern,
                RulePatternError.NESTED_QUANTIFIER,
                FilterPatternPolicy.regexError(pattern)
            )
        }
        assertEquals(
            RulePatternError.NESTED_QUANTIFIER,
            FilterPatternPolicy.regexError("(a+)+[")
        )
    }

    @Test
    fun nonNestedEscapedAndQuestionMarkPatternsAreAllowed() {
        listOf(
            "a+",
            "[a+]+",
            "\\(",
            "\\(a+\\)+",
            "(a)?",
            "((a|b))",
            "((a|b))?",
            "off vocal|オフボーカル",
            "tv mix|tv size",
            "\\Q(a+)+\\E",
            "[^]]+"
        ).forEach { pattern ->
            assertFalse(pattern, FilterPatternPolicy.hasNestedQuantifier(pattern))
            assertNotNull(pattern, FilterPatternPolicy.compileRegex(pattern))
            assertNull(pattern, FilterPatternPolicy.regexError(pattern))
        }
        assertEquals(true, FilterPatternPolicy.compileRegex("\\(")?.matches("("))
    }

    @Test
    fun unbalancedGroupAndLeadingBracketClassAreReportedAsSyntax() {
        listOf("(a+", "[unclosed", "[]+", "a)").forEach { pattern ->
            assertFalse(pattern, FilterPatternPolicy.hasNestedQuantifier(pattern))
            assertNull(pattern, FilterPatternPolicy.compileRegex(pattern))
            assertEquals(pattern, RulePatternError.SYNTAX, FilterPatternPolicy.regexError(pattern))
        }
    }

    @Test
    fun emptyPatternIsRejected() {
        assertFalse(FilterPatternPolicy.hasNestedQuantifier(""))
        assertNull(FilterPatternPolicy.compileRegex(""))
        assertEquals(RulePatternError.SYNTAX, FilterPatternPolicy.regexError(""))
    }

    @Test
    fun compileRegexMatchesIgnoringCase() {
        val regex = FilterPatternPolicy.compileRegex("abc")
        assertNotNull(regex)
        assertTrue(regex?.containsMatchIn("Track (ABC)") == true)
        assertFalse(regex?.containsMatchIn("Track") == true)
    }

    @Test
    fun findAndMatchWithBudgetEnforceStepCapAndCancellation() {
        val regex = Regex(".*.*b")
        assertTrue(FilterPatternPolicy.findWithBudget(regex, "aaab", maxSteps = 500))
        assertFalse(
            FilterPatternPolicy.findWithBudget(regex, "a".repeat(200), maxSteps = 200)
        )
        assertTrue(FilterPatternPolicy.matchWithBudget(Regex("abc"), "abc", maxSteps = 100))

        var checks = 0
        var cancelled = false
        try {
            FilterPatternPolicy.findWithBudget(
                regex = Regex("a+b"),
                input = "a".repeat(3_000),
                maxSteps = 10_000,
                checkCancellation = {
                    checks++
                    throw IllegalStateException("cancelled")
                }
            )
        } catch (expected: IllegalStateException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertTrue(checks > 0)
    }
}
