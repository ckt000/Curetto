package app.curetto.player.core.scanner

import java.util.Locale

/**
 * Bracket-depth aware artist credit splitter for Japanese libraries.
 *
 * Only separators at nesting depth 0 are split points, so bracketed member lists such as
 * `QU4RTZ (相良茉優、鬼頭明里)` stay intact. Known group names (22/7, Aqours, 虹ヶ咲, ...),
 * numeric fractions and unspaced slashes between ASCII alphanumeric names (`AC/DC`, `K/DA`) are
 * protected from splitting.
 */
object ArtistSplitter {
    private const val OPEN_BRACKETS = "([{（［｛【「『〈《"
    private const val CLOSE_BRACKETS = ")]}）］｝】」』〉》"
    private const val SEPARATOR_CHARS = ",、;；・/／，"
    private val FRACTION_PATTERN = Regex("^\\d+\\s*[/／]\\s*\\d+$")
    private val PROTECTED_GROUP_NAMES = setOf(
        "22/7",
        "22／7",
        "aqours",
        "虹ヶ咲",
        "虹ヶ咲学園スクールアイドル同好会",
        "aqours・虹ヶ咲",
        "μ's",
        "liella!",
        "qu4rtz",
        "azalea",
        "cyaron",
        "guilty kiss",
        "saint snow",
        "saint aqours snow",
        "スリーズブーケ",
        "dollchestra",
        "みらくらぱーく!"
    )

    fun split(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val text = raw.trim()
        if (isProtectedWhole(text)) return listOf(text)
        val segments = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        for (index in text.indices) {
            val char = text[index]
            when {
                char in OPEN_BRACKETS -> {
                    depth++
                    current.append(char)
                }
                char in CLOSE_BRACKETS -> {
                    if (depth > 0) depth--
                    current.append(char)
                }
                depth == 0 && char in SEPARATOR_CHARS && !isProtectedSeparator(text, index) -> {
                    flush(current, segments)
                }
                else -> current.append(char)
            }
        }
        flush(current, segments)
        return segments.distinct()
    }

    private fun isProtectedWhole(text: String): Boolean {
        val normalized = text.lowercase(Locale.ROOT)
        if (normalized in PROTECTED_GROUP_NAMES) return true
        return FRACTION_PATTERN.matches(text)
    }

    private fun isProtectedSeparator(text: String, index: Int): Boolean {
        val char = text[index]
        if (char != '/' && char != '／' && char != '・') return false
        val left = leftToken(text, index)
        val right = rightToken(text, index)
        if (char == '/' || char == '／') {
            if (left.isNotEmpty() && right.isNotEmpty() &&
                left.all { it.isDigit() } && right.all { it.isDigit() }
            ) {
                return true
            }
            if (isUnspacedAlphanumericJoin(text, index, left, right)) {
                return true
            }
        }
        val before = text.getOrNull(index - 1) ?: return false
        val after = text.getOrNull(index + 1) ?: return false
        if (before.isWhitespace() || after.isWhitespace()) return false
        if (char == '・' && isKatakanaChar(before) && isKatakanaChar(after)) {
            return true
        }
        return "$left$char$right" in PROTECTED_GROUP_NAMES
    }

    private fun isKatakanaChar(c: Char): Boolean = c in '\u30A1'..'\u30FA' ||
        c == '\u30FC' ||
        c in '\u30FD'..'\u30FE' ||
        c in '\uFF66'..'\uFF9F'

    /**
     * Keeps names that carry a slash inside the name itself (`AC/DC`, `K/DA`): both neighbours
     * are ASCII alphanumeric and the separator has no whitespace around it.
     */
    private fun isUnspacedAlphanumericJoin(
        text: String,
        index: Int,
        left: String,
        right: String
    ): Boolean {
        if (left.isEmpty() || right.isEmpty()) return false
        if (!left.all { it.isAsciiAlphaNumeric() } ||
            !right.all { it.isAsciiAlphaNumeric() }
        ) {
            return false
        }
        val before = text.getOrNull(index - 1) ?: return false
        val after = text.getOrNull(index + 1) ?: return false
        return !before.isWhitespace() && !after.isWhitespace()
    }

    private fun Char.isAsciiAlphaNumeric(): Boolean =
        this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9'

    private fun leftToken(text: String, index: Int): String {
        var start = index
        var depth = 0
        while (start > 0) {
            val prev = text[start - 1]
            when {
                prev in CLOSE_BRACKETS -> depth++
                prev in OPEN_BRACKETS -> if (depth > 0) depth--
                depth == 0 && prev in SEPARATOR_CHARS -> break
            }
            start--
        }
        return text.substring(start, index).trim().lowercase(Locale.ROOT)
    }

    private fun rightToken(text: String, index: Int): String {
        var end = index + 1
        var depth = 0
        while (end < text.length) {
            val current = text[end]
            when {
                current in OPEN_BRACKETS -> depth++
                current in CLOSE_BRACKETS -> if (depth > 0) depth--
                depth == 0 && current in SEPARATOR_CHARS -> break
            }
            end++
        }
        return text.substring(index + 1, end).trim().lowercase(Locale.ROOT)
    }

    private fun flush(current: StringBuilder, segments: MutableList<String>) {
        val segment = current.toString().trim()
        current.setLength(0)
        if (segment.isNotEmpty()) segments.add(segment)
    }
}
