package app.curetto.player.core.model

/** Reason a REGEX rule pattern is rejected by [FilterPatternPolicy]. */
enum class RulePatternError {
    /** Longer than [FilterPatternPolicy.MAX_RULE_PATTERN_LENGTH]. */
    TOO_LONG,

    /** Contains a nested quantifier, backreference, or backtracking construct. */
    NESTED_QUANTIFIER,

    /** Empty or syntactically invalid regular expression. */
    SYNTAX
}

/**
 * Single source of truth for compiling and evaluating stored REGEX filter patterns safely in both
 * the scanner and the settings rule tester. Pure Kotlin so neither caller needs to depend on the
 * other.
 */
object FilterPatternPolicy {
    /** Longest pattern that is compiled; longer patterns are rejected. */
    const val MAX_RULE_PATTERN_LENGTH: Int = 200

    /** Default per-match character access budget for [findWithBudget] / [matchWithBudget]. */
    const val MAX_REGEX_STEPS: Int = 50_000

    /** Threshold for consecutive unbounded quantifiers in one sequence branch (e.g. `.*.*.*`). */
    private const val MAX_CONSECUTIVE_UNBOUNDED_QUANTIFIERS = 3

    private const val CANCELLATION_CHECK_MASK = 0x3FF

    /**
     * Compiles [pattern] case-insensitively, or returns null when it is empty, longer than
     * [MAX_RULE_PATTERN_LENGTH], fails the backtracking safety check, or fails to compile.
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
        return if (compileRegex(pattern) == null) RulePatternError.SYNTAX else null
    }

    /**
     * Evaluates `regex.containsMatchIn(input)` with a bounded step counter and optional
     * cooperative cancellation callback. Returns false when the step budget is exceeded; any
     * cancellation exception thrown by [checkCancellation] propagates unchanged.
     */
    fun findWithBudget(
        regex: Regex,
        input: CharSequence,
        maxSteps: Int = MAX_REGEX_STEPS,
        checkCancellation: (() -> Unit)? = null
    ): Boolean = try {
        val counter = StepCounter(maxSteps.coerceAtLeast(1), checkCancellation)
        regex.containsMatchIn(BudgetedCharSequence(input, counter))
    } catch (_: RegexBudgetExceededException) {
        false
    }

    /**
     * Evaluates `regex.matches(input)` with a bounded step counter and optional cooperative
     * cancellation callback. Returns false when the step budget is exceeded; any cancellation
     * exception thrown by [checkCancellation] propagates unchanged.
     */
    fun matchWithBudget(
        regex: Regex,
        input: CharSequence,
        maxSteps: Int = MAX_REGEX_STEPS,
        checkCancellation: (() -> Unit)? = null
    ): Boolean = try {
        val counter = StepCounter(maxSteps.coerceAtLeast(1), checkCancellation)
        regex.matches(BudgetedCharSequence(input, counter))
    } catch (_: RegexBudgetExceededException) {
        false
    }

    /**
     * Returns whether [pattern] contains catastrophic backtracking constructs:
     * - a quantified group containing an inner quantifier (`(a+)+`, `(a?)+`, `(a?a)+`, `(ab+){2}`)
     * - a quantified group containing an alternation (`(a|a)+`)
     * - numbered or named backreferences (`\1`..`\9`, `\k<name>`)
     * - three or more consecutive unbounded quantifiers in one branch (`.*.*.*`)
     *
     * Handles `\Q...\E` literal quotes, inline flag groups (`(?x)`, `(?i:...)`, `(?<name>...)`),
     * and leading `]` inside character classes (`[]+`, `[^]]+`). Outer `?` on a group (`(a)?`)
     * remains allowed because it matches at most once.
     */
    fun hasNestedQuantifier(pattern: String): Boolean {
        val frames = ArrayDeque<GroupFrame>()
        var current = GroupFrame(
            hasQuantifier = false,
            hasAlternation = false,
            commentsMode = false
        )
        var inQuote = false
        var consecutiveUnbounded = 0
        var index = 0
        while (index < pattern.length) {
            if (inQuote) {
                if (pattern[index] == '\\' && pattern.getOrNull(index + 1) == 'E') {
                    inQuote = false
                    index += 2
                } else {
                    index++
                }
                continue
            }
            if (current.commentsMode) {
                val skipped = skipCommentsAndWhitespace(pattern, index)
                if (skipped != index) {
                    index = skipped
                    continue
                }
            }
            when (pattern[index]) {
                '\\' -> {
                    val next = pattern.getOrNull(index + 1)
                    if (next == 'Q') {
                        inQuote = true
                        consecutiveUnbounded = 0
                        index += 2
                        continue
                    }
                    if (next != null && (next in '1'..'9' || next == 'k')) {
                        return true
                    }
                    val atomEnd = (index + if (next != null) 2 else 1).coerceAtMost(pattern.length)
                    val quant = peekQuantifier(pattern, atomEnd, current.commentsMode)
                    if (quant != null) {
                        current = current.copy(hasQuantifier = true)
                        if (quant.unbounded) {
                            consecutiveUnbounded++
                            if (consecutiveUnbounded >= MAX_CONSECUTIVE_UNBOUNDED_QUANTIFIERS) {
                                return true
                            }
                        } else {
                            consecutiveUnbounded = 0
                        }
                        index = quant.endIndex
                    } else {
                        consecutiveUnbounded = 0
                        index = atomEnd
                    }
                    continue
                }
                '[' -> {
                    val classEnd = skipCharacterClass(pattern, index)
                    val quant = peekQuantifier(pattern, classEnd, current.commentsMode)
                    if (quant != null) {
                        current = current.copy(hasQuantifier = true)
                        if (quant.unbounded) {
                            consecutiveUnbounded++
                            if (consecutiveUnbounded >= MAX_CONSECUTIVE_UNBOUNDED_QUANTIFIERS) {
                                return true
                            }
                        } else {
                            consecutiveUnbounded = 0
                        }
                        index = quant.endIndex
                    } else {
                        consecutiveUnbounded = 0
                        index = classEnd
                    }
                    continue
                }
                '(' -> {
                    val parsed = parseGroupOpen(pattern, index, current.commentsMode)
                    if (parsed.standaloneFlags) {
                        current = current.copy(commentsMode = parsed.commentsMode)
                        index = parsed.nextIndex
                        continue
                    }
                    frames.addLast(current)
                    current = GroupFrame(
                        hasQuantifier = false,
                        hasAlternation = false,
                        commentsMode = parsed.commentsMode
                    )
                    consecutiveUnbounded = 0
                    index = parsed.nextIndex
                    continue
                }
                ')' -> {
                    val inner = current
                    val enclosing = frames.removeLastOrNull()
                        ?: GroupFrame(
                            hasQuantifier = false,
                            hasAlternation = false,
                            commentsMode = current.commentsMode
                        )
                    val quant = peekQuantifier(
                        pattern,
                        index + 1,
                        enclosing.commentsMode || inner.commentsMode
                    )
                    val groupIsQuantified = quant != null && !quant.isOptionalOnly
                    if ((inner.hasQuantifier || inner.hasAlternation) && groupIsQuantified) {
                        return true
                    }
                    if (quant != null && !quant.isOptionalOnly && quant.unbounded) {
                        consecutiveUnbounded++
                        if (consecutiveUnbounded >= MAX_CONSECUTIVE_UNBOUNDED_QUANTIFIERS) {
                            return true
                        }
                    } else {
                        consecutiveUnbounded = 0
                    }
                    current = enclosing.copy(
                        hasQuantifier = enclosing.hasQuantifier ||
                            inner.hasQuantifier ||
                            quant != null,
                        hasAlternation = enclosing.hasAlternation || inner.hasAlternation
                    )
                    index = quant?.endIndex ?: (index + 1)
                    continue
                }
                '|' -> {
                    current = current.copy(hasAlternation = true)
                    consecutiveUnbounded = 0
                }
                '*', '+', '{', '?' -> {
                    // Stray/orphan quantifier not consumed after a preceding atom.
                    current = current.copy(hasQuantifier = true)
                    val quant = peekQuantifier(pattern, index, current.commentsMode)
                    if (quant != null) {
                        if (quant.unbounded) {
                            consecutiveUnbounded++
                            if (consecutiveUnbounded >= MAX_CONSECUTIVE_UNBOUNDED_QUANTIFIERS) {
                                return true
                            }
                        } else {
                            consecutiveUnbounded = 0
                        }
                        index = quant.endIndex
                        continue
                    }
                }
                else -> {
                    val quant = peekQuantifier(pattern, index + 1, current.commentsMode)
                    if (quant != null) {
                        current = current.copy(hasQuantifier = true)
                        if (quant.unbounded) {
                            consecutiveUnbounded++
                            if (consecutiveUnbounded >= MAX_CONSECUTIVE_UNBOUNDED_QUANTIFIERS) {
                                return true
                            }
                        } else {
                            consecutiveUnbounded = 0
                        }
                        index = quant.endIndex
                        continue
                    }
                    consecutiveUnbounded = 0
                }
            }
            index++
        }
        return false
    }

    private fun peekQuantifier(
        pattern: String,
        startIndex: Int,
        commentsMode: Boolean
    ): QuantifierMatch? {
        val index = if (commentsMode) {
            skipCommentsAndWhitespace(pattern, startIndex)
        } else {
            startIndex
        }
        val ch = pattern.getOrNull(index) ?: return null
        val (baseEnd, unbounded, optionalOnly) = when (ch) {
            '*' -> Triple(index + 1, true, false)
            '+' -> Triple(index + 1, true, false)
            '?' -> Triple(index + 1, false, true)
            '{' -> {
                val close = pattern.indexOf('}', index + 1)
                if (close < 0) return null
                Triple(close + 1, isUnboundedQuantifier(pattern, index), false)
            }
            else -> return null
        }
        val modCheckIndex = if (commentsMode) {
            skipCommentsAndWhitespace(pattern, baseEnd)
        } else {
            baseEnd
        }
        val modifier = pattern.getOrNull(modCheckIndex)
        val endIndex = if (modifier == '?' || modifier == '+') modCheckIndex + 1 else baseEnd
        return QuantifierMatch(endIndex, unbounded, optionalOnly)
    }

    private fun skipCharacterClass(pattern: String, openBracketIndex: Int): Int {
        var index = openBracketIndex + 1
        var depth = 1
        var atClassStart = true
        while (index < pattern.length && depth > 0) {
            when (pattern[index]) {
                '\\' -> {
                    index += 2
                    atClassStart = false
                }
                '^' -> {
                    index++
                    // '^' only preserves the leading-']' rule right after '['.
                }
                ']' -> {
                    if (atClassStart) {
                        atClassStart = false
                        index++
                    } else {
                        depth--
                        index++
                        atClassStart = false
                    }
                }
                '[' -> {
                    depth++
                    atClassStart = true
                    index++
                }
                else -> {
                    atClassStart = false
                    index++
                }
            }
        }
        return index
    }

    private fun parseGroupOpen(
        pattern: String,
        openParenIndex: Int,
        currentCommentsMode: Boolean
    ): GroupOpenResult {
        if (pattern.getOrNull(openParenIndex + 1) != '?') {
            return GroupOpenResult(
                nextIndex = openParenIndex + 1,
                commentsMode = currentCommentsMode,
                standaloneFlags = false
            )
        }
        val marker = pattern.getOrNull(openParenIndex + 2)
            ?: return GroupOpenResult(openParenIndex + 2, currentCommentsMode, false)
        return when (marker) {
            ':', '=', '!', '>' -> GroupOpenResult(openParenIndex + 3, currentCommentsMode, false)
            '<' -> {
                val afterAngle = pattern.getOrNull(openParenIndex + 3)
                if (afterAngle == '=' || afterAngle == '!') {
                    GroupOpenResult(openParenIndex + 4, currentCommentsMode, false)
                } else {
                    val close = pattern.indexOf('>', openParenIndex + 3)
                    val next = if (close >= 0) close + 1 else openParenIndex + 3
                    GroupOpenResult(next, currentCommentsMode, false)
                }
            }
            else -> parseInlineFlags(pattern, openParenIndex + 2, currentCommentsMode)
        }
    }

    private fun parseInlineFlags(
        pattern: String,
        startIndex: Int,
        currentCommentsMode: Boolean
    ): GroupOpenResult {
        var index = startIndex
        var enabling = true
        var comments = currentCommentsMode
        while (index < pattern.length) {
            val ch = pattern[index]
            when (ch) {
                '-' -> enabling = false
                'x' -> comments = enabling
                'i', 'd', 'm', 's', 'u', 'U' -> Unit
                ')' -> return GroupOpenResult(index + 1, comments, standaloneFlags = true)
                ':' -> return GroupOpenResult(index + 1, comments, standaloneFlags = false)
                else -> return GroupOpenResult(startIndex, currentCommentsMode, false)
            }
            index++
        }
        return GroupOpenResult(index, currentCommentsMode, standaloneFlags = false)
    }

    private fun skipCommentsAndWhitespace(pattern: String, startIndex: Int): Int {
        var index = startIndex
        while (index < pattern.length) {
            when (pattern[index]) {
                ' ', '\t', '\r', '\n', '\u000B', '\u000C' -> index++
                '#' -> {
                    val newline = pattern.indexOf('\n', index + 1)
                    index = if (newline >= 0) newline + 1 else pattern.length
                }
                else -> return index
            }
        }
        return index
    }

    private fun isUnboundedQuantifier(pattern: String, index: Int): Boolean =
        when (pattern.getOrNull(index)) {
            '*', '+' -> true
            '{' -> {
                val close = pattern.indexOf('}', index + 1)
                if (close < 0) {
                    false
                } else {
                    val body = pattern.substring(index + 1, close)
                    val comma = body.indexOf(',')
                    comma >= 0 && body.substring(comma + 1).trim().isEmpty()
                }
            }
            else -> false
        }

    private data class GroupFrame(
        val hasQuantifier: Boolean,
        val hasAlternation: Boolean,
        val commentsMode: Boolean
    )

    private data class GroupOpenResult(
        val nextIndex: Int,
        val commentsMode: Boolean,
        val standaloneFlags: Boolean
    )

    private data class QuantifierMatch(
        val endIndex: Int,
        val unbounded: Boolean,
        val isOptionalOnly: Boolean
    )

    private class RegexBudgetExceededException : RuntimeException("Regex step budget exceeded")

    private class StepCounter(
        private val maxSteps: Int,
        private val checkCancellation: (() -> Unit)?
    ) {
        private var steps = 0

        fun tick() {
            val next = ++steps
            if (next > maxSteps) throw RegexBudgetExceededException()
            if ((next and CANCELLATION_CHECK_MASK) == 0) checkCancellation?.invoke()
        }
    }

    private class BudgetedCharSequence(
        private val delegate: CharSequence,
        private val counter: StepCounter
    ) : CharSequence {
        override val length: Int
            get() = delegate.length

        override fun get(index: Int): Char {
            counter.tick()
            return delegate[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            BudgetedCharSequence(delegate.subSequence(startIndex, endIndex), counter)

        override fun toString(): String = delegate.toString()
    }
}
