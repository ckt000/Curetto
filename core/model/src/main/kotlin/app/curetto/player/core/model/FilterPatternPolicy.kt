package app.curetto.player.core.model

/** Reason a REGEX rule pattern is rejected by [FilterPatternPolicy]. */
enum class RulePatternError {
    /** Longer than [FilterPatternPolicy.MAX_RULE_PATTERN_LENGTH]. */
    TOO_LONG,

    /** Contains a nested quantifier such as `(a+)+` that can backtrack exponentially. */
    NESTED_QUANTIFIER,

    /** Empty or syntactically invalid regular expression. */
    SYNTAX
}

/**
 * Single source of truth for compiling stored REGEX filter patterns safely in both the scanner
 * and the settings rule tester. Pure Kotlin so neither caller needs to depend on the other.
 */
object FilterPatternPolicy {
    /** Longest pattern that is compiled; longer patterns are rejected. */
    const val MAX_RULE_PATTERN_LENGTH: Int = 200

    /**
     * Compiles [pattern] case-insensitively, or returns null when it is empty, longer than
     * [MAX_RULE_PATTERN_LENGTH], contains a nested quantifier, or fails to compile.
     */
    fun compileRegex(pattern: String): Regex? {
        if (pattern.isEmpty() || pattern.length > MAX_RULE_PATTERN_LENGTH) return null
        if (hasNestedQuantifier(pattern)) return null
        return try {
            Regex(pattern, RegexOption.IGNORE_CASE)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /**
     * Returns why [pattern] would be rejected by [compileRegex], or null when [compileRegex]
     * succeeds. An empty pattern is reported as [RulePatternError.SYNTAX]; callers that allow
     * empty input should apply their own non-empty guard first.
     */
    fun regexError(pattern: String): RulePatternError? {
        if (pattern.isEmpty()) return RulePatternError.SYNTAX
        if (pattern.length > MAX_RULE_PATTERN_LENGTH) return RulePatternError.TOO_LONG
        if (hasNestedQuantifier(pattern)) return RulePatternError.NESTED_QUANTIFIER
        return try {
            Regex(pattern, RegexOption.IGNORE_CASE)
            null
        } catch (e: IllegalArgumentException) {
            RulePatternError.SYNTAX
        }
    }

    /**
     * Returns whether [pattern] quantifies a group that already contains a quantifier, such as
     * `(a+)+`, which backtracks exponentially on non-matching input. Preserves the scanner's
     * historical heuristic: `?` is not treated as a group-quantifying suffix.
     */
    fun hasNestedQuantifier(pattern: String): Boolean {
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
}
