package app.curetto.player.feature.settings

import app.curetto.player.core.model.FilterRule
import app.curetto.player.core.model.RuleMatchType

/** Result of testing one [FilterRule] against the text typed in the rule tester. */
data class RuleTestEvaluation(
    val rule: FilterRule,
    val matched: Boolean,
    val invalidPattern: Boolean
)

/**
 * Evaluates every rule against [text] locally, mirroring the scanner's matching semantics:
 * case-insensitive substring matching for [RuleMatchType.CONTAINS_IGNORE_CASE] and a
 * case-insensitive regular expression for [RuleMatchType.REGEX]. An invalid regular expression
 * never matches and is reported through [RuleTestEvaluation.invalidPattern].
 *
 * [text] is truncated to [MAX_RULE_TEST_TEXT_LENGTH] so one keystroke cannot pin the caller.
 */
fun evaluateFilterRules(rules: List<FilterRule>, text: String): List<RuleTestEvaluation> {
    val boundedText = text.take(MAX_RULE_TEST_TEXT_LENGTH)
    return rules.map { rule ->
        when (rule.matchType) {
            RuleMatchType.CONTAINS_IGNORE_CASE -> RuleTestEvaluation(
                rule = rule,
                matched = boundedText.isNotEmpty() &&
                    rule.pattern.isNotEmpty() &&
                    boundedText.contains(rule.pattern, ignoreCase = true),
                invalidPattern = false
            )
            RuleMatchType.REGEX -> {
                val regex = compileRuleRegex(rule.pattern)
                RuleTestEvaluation(
                    rule = rule,
                    matched = regex != null && regex.containsMatchIn(boundedText),
                    invalidPattern = rule.pattern.isNotEmpty() && regex == null
                )
            }
        }
    }
}

/** Returns whether [pattern] is usable for [matchType]; blank patterns are never valid. */
fun isValidRulePattern(pattern: String, matchType: RuleMatchType): Boolean {
    if (pattern.isEmpty()) return false
    return when (matchType) {
        RuleMatchType.CONTAINS_IGNORE_CASE -> true
        RuleMatchType.REGEX -> compileRuleRegex(pattern) != null
    }
}

private fun compileRuleRegex(pattern: String): Regex? {
    if (pattern.isEmpty()) return null
    if (pattern.length > MAX_RULE_PATTERN_LENGTH) return null
    if (hasNestedQuantifier(pattern)) return null
    return runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()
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

/** Longest pattern the tester compiles; longer patterns are reported as invalid. */
private const val MAX_RULE_PATTERN_LENGTH = 200

/** Longest tester input that is matched; the remainder is ignored. */
private const val MAX_RULE_TEST_TEXT_LENGTH = 512
