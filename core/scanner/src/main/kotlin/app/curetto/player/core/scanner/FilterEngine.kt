package app.curetto.player.core.scanner

import app.curetto.player.core.model.FilterRule
import app.curetto.player.core.model.RuleMatchType
import app.curetto.player.core.model.RuleTargetField
import app.curetto.player.core.model.TrackSummary

/** Minimal projection of a track required by the filter rules. */
data class FilterTrack(
    val title: String,
    val fileName: String,
    val relativePath: String,
    val artists: List<String>,
    val durationMs: Long
) {
    companion object {
        fun from(summary: TrackSummary): FilterTrack = FilterTrack(
            title = summary.title,
            fileName = summary.fileName,
            relativePath = summary.relativePath,
            artists = summary.artists,
            durationMs = summary.durationMs
        )
    }
}

data class FilterEvaluation(
    val isExcluded: Boolean,
    val matchedRuleId: Long?,
    val matchedRuleName: String?
)

/**
 * Pre-compiled enabled rules in priority order. Patterns the scanner refuses (invalid, over-long
 * or exponentially backtracking) are compiled to a never-matching rule so neither a typo nor a
 * rule imported from a backup can crash a scan or exclude the whole library.
 */
class CompiledFilterRules internal constructor(private val entries: List<CompiledRule>) {
    fun firstMatch(track: FilterTrack): FilterRule? =
        entries.firstOrNull { it.matches(track) }?.rule

    internal class CompiledRule(val rule: FilterRule, private val regex: Regex?) {
        fun matches(track: FilterTrack): Boolean {
            val durationOk =
                rule.maxDurationSec?.let { track.durationMs <= it.toLong() * 1000L } ?: true
            if (!durationOk) return false
            if (rule.pattern.isBlank()) return rule.maxDurationSec != null
            val fields: List<String> = when (rule.targetField) {
                RuleTargetField.TITLE_OR_FILENAME -> listOf(track.title, track.fileName)
                RuleTargetField.RELATIVE_PATH -> listOf(track.relativePath)
                RuleTargetField.ARTIST -> listOf(track.artists.joinToString(" / "))
            }
            return when (rule.matchType) {
                RuleMatchType.CONTAINS_IGNORE_CASE ->
                    fields.any { it.contains(rule.pattern, ignoreCase = true) }
                RuleMatchType.REGEX -> {
                    val compiled = regex ?: return false
                    fields.any { compiled.containsMatchIn(it) }
                }
            }
        }
    }
}

/**
 * Evaluates structured filter rules. Rules are checked in list order; the first matching rule's
 * id/name is returned. A `maxDurationSec` on a rule is an additional condition (the track must
 * be at most that long) and combining it with an empty pattern gives a duration-only rule.
 * REGEX rules are matched case-insensitively so the seeded presets (`off vocal|オフボーカル`,
 * `tv mix|tv size`, ...) also catch title-cased tags.
 */
object FilterEngine {
    fun compile(rules: List<FilterRule>): CompiledFilterRules =
        CompiledFilterRules(rules.filter { it.isEnabled }.map { compileRule(it) })

    fun firstMatch(rules: List<FilterRule>, track: FilterTrack): FilterRule? =
        compile(rules).firstMatch(track)

    fun firstMatch(rules: List<FilterRule>, track: TrackSummary): FilterRule? =
        firstMatch(rules, FilterTrack.from(track))

    fun firstMatch(compiled: CompiledFilterRules, track: TrackSummary): FilterRule? =
        compiled.firstMatch(FilterTrack.from(track))

    fun evaluate(
        rules: List<FilterRule>,
        track: FilterTrack,
        forceIncluded: Boolean
    ): FilterEvaluation = evaluate(compile(rules), track, forceIncluded)

    fun evaluate(
        compiled: CompiledFilterRules,
        track: FilterTrack,
        forceIncluded: Boolean
    ): FilterEvaluation {
        if (forceIncluded) {
            return FilterEvaluation(
                isExcluded = false,
                matchedRuleId = null,
                matchedRuleName = null
            )
        }
        val matched = compiled.firstMatch(track)
        return FilterEvaluation(
            isExcluded = matched != null,
            matchedRuleId = matched?.id,
            matchedRuleName = matched?.name
        )
    }

    private fun compileRule(rule: FilterRule): CompiledFilterRules.CompiledRule {
        val regex = if (rule.matchType == RuleMatchType.REGEX && rule.pattern.isNotBlank()) {
            compileRuleRegex(rule.pattern)
        } else {
            null
        }
        return CompiledFilterRules.CompiledRule(rule, regex)
    }

    /**
     * Compiles a stored pattern, or returns null so the rule never matches. A pattern the scanner
     * refuses - longer than [MAX_RULE_PATTERN_LENGTH] or quantifying a group that already carries a
     * quantifier, such as `(a+)+` - is skipped instead of stalling a scan, which is what the rule
     * tester already enforces for rules typed in the UI.
     */
    private fun compileRuleRegex(pattern: String): Regex? {
        if (pattern.length > MAX_RULE_PATTERN_LENGTH) return null
        if (hasNestedQuantifier(pattern)) return null
        return try {
            Regex(pattern, RegexOption.IGNORE_CASE)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /**
     * Returns whether [pattern] quantifies a group that already contains a quantifier, such as
     * `(a+)+`, which backtracks exponentially on non-matching input.
     */
    private fun hasNestedQuantifier(pattern: String): Boolean {
        val enclosingQuantifiers = ArrayDeque<Boolean>()
        var quantifierInGroup = false
        var index = 0
        while (index < pattern.length) {
            when (pattern[index]) {
                '\\' -> index++
                '[' -> {
                    index++
                    while (index < pattern.length && pattern[index] != ']') {
                        if (pattern[index] == '\\') index++
                        index++
                    }
                }
                '(' -> {
                    enclosingQuantifiers.addLast(quantifierInGroup)
                    quantifierInGroup = false
                }
                ')' -> {
                    val innerQuantifier = quantifierInGroup
                    val enclosing = enclosingQuantifiers.removeLastOrNull() ?: false
                    val next = pattern.getOrNull(index + 1)
                    val groupIsQuantified = next == '*' || next == '+' || next == '{'
                    if (innerQuantifier && groupIsQuantified) return true
                    quantifierInGroup = enclosing || innerQuantifier || groupIsQuantified
                }
                '*', '+', '{' -> quantifierInGroup = true
            }
            index++
        }
        return false
    }

    /** Longest stored pattern the scanner compiles; longer rules never match. */
    private const val MAX_RULE_PATTERN_LENGTH = 200
}
