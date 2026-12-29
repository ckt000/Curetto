package app.curetto.player.core.model

import java.text.Normalizer
import java.util.Locale

/**
 * Canonical SQL-orderable sort components derived from one shared set of rules so SQLite
 * `ORDER BY`, fast-index sections, and in-memory Kotlin comparators never diverge.
 */
data class CanonicalSortKey(val category: Int, val orderKey: String, val sectionKey: String)

/**
 * Pure-Kotlin Japanese sort-key helpers shared by the scanner, database, and UI layers.
 *
 * Kanji titles cannot be read without a dictionary or an external AI reading, so they return a
 * null local sort key and fall into the fallback section. Katakana titles (full-width and
 * half-width via NFKC) are converted to full-width hiragana with a direct code-point offset (no
 * transliteration or pinyin guessing). Hiragana dakuten/handakuten and precomposed Hangul
 * syllables are preserved in local keys.
 */
object JapaneseSortText {
    private val WHITESPACE = Regex("\\s+")
    private const val SECONDARY_SEPARATOR = '\u0001'

    const val SECTION_KANJI = "漢"
    const val SECTION_HANGUL = "한"
    const val SECTION_OTHER = "#"

    const val CATEGORY_LATIN = 0
    const val CATEGORY_KANA = 1
    const val CATEGORY_HANGUL = 2
    const val CATEGORY_KANJI = 3
    const val CATEGORY_OTHER = 4

    fun containsKanji(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN) {
                return true
            }
            index += Character.charCount(codePoint)
        }
        return false
    }

    fun containsHiragana(text: String): Boolean = text.any { it in '\u3041'..'\u3096' }

    fun containsKatakana(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (codePoint in 0x30A1..0x30FA || codePoint in 0xFF66..0xFF9F) {
                return true
            }
            index += Character.charCount(codePoint)
        }
        return false
    }

    fun containsHangul(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (isHangul(codePoint)) return true
            index += Character.charCount(codePoint)
        }
        return false
    }

    fun hiraganaToKatakana(text: String): String = buildString(text.length) {
        for (char in text) {
            append(if (char in '\u3041'..'\u3096') (char.code + 0x60).toChar() else char)
        }
    }

    fun katakanaToHiragana(text: String): String = buildString(text.length) {
        for (char in text) {
            append(if (char in '\u30A1'..'\u30F6') (char.code - 0x60).toChar() else char)
        }
    }

    /** NFKC-folds [text] and maps full-width katakana to hiragana for kana-insensitive search. */
    fun foldForKanaSearch(text: String): String {
        if (text.isEmpty()) return ""
        val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC)
        return if (containsKatakana(nfkc)) katakanaToHiragana(nfkc) else nfkc
    }

    /** Returns true if [text] matches [rawQuery] directly or after kana/NFKC folding. */
    fun containsKanaInsensitive(
        text: String,
        rawQuery: String,
        foldedQuery: String = foldForKanaSearch(rawQuery)
    ): Boolean {
        if (rawQuery.isEmpty()) return false
        return text.contains(rawQuery, ignoreCase = true) ||
            foldForKanaSearch(text).contains(foldedQuery, ignoreCase = true)
    }

    /** Returns null when the title contains kanji and therefore needs an external reading. */
    fun localSortKey(title: String): String? {
        if (title.isEmpty()) return ""
        if (containsKanji(title)) return null
        val nfkc = Normalizer.normalize(title, Normalizer.Form.NFKC)
        val kanaFolded = if (containsKatakana(nfkc)) katakanaToHiragana(nfkc) else nfkc
        val normalized = stripLatinCombiningMarks(kanaFolded)
        return normalizeKey(normalized).orEmpty()
    }

    /** Normalizes an explicit sort key while preserving kana and voiced-sound marks. */
    fun normalizeKey(value: String?): String? {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return WHITESPACE.replace(trimmed, " ").lowercase(Locale.ROOT)
    }

    /**
     * Normalizes an explicit AI/manual reading key: NFKC-folds full-width ASCII letters/digits
     * and half-width katakana, folds full-width/half-width katakana readings to full-width
     * hiragana (preserving dakuten/handakuten and precomposed Hangul), collapses whitespace, and
     * lowercases Latin letters.
     */
    fun normalizeReadingKey(value: String?): String? {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val nfkc = Normalizer.normalize(trimmed, Normalizer.Form.NFKC)
        val kanaFolded = if (containsKatakana(nfkc)) katakanaToHiragana(nfkc) else nfkc
        return WHITESPACE.replace(kanaFolded, " ").lowercase(Locale.ROOT).trim().ifEmpty { null }
    }

    /**
     * Case-folded normalization that folds full-width ASCII/half-width katakana via NFKC and strips
     * combining diacritics from Latin characters only, leaving katakana dakuten/handakuten and
     * precomposed Hangul syllables intact.
     */
    fun normalizeLatin(value: String): String {
        if (value.isEmpty()) return ""
        val nfkc = Normalizer.normalize(value, Normalizer.Form.NFKC)
        val withoutLatinMarks = stripLatinCombiningMarks(nfkc)
        return withoutLatinMarks.lowercase(Locale.ROOT).replace(WHITESPACE, " ").trim()
    }

    /**
     * Final ordering rank: A-Z, kana (voiced marks folded into their base row), Hangul,
     * unresolved kanji fallback (`null` or Han-leading), then digits/symbols and empty non-null
     * keys.
     */
    fun sortCategory(sortKey: String?): Int {
        if (sortKey == null) return CATEGORY_KANJI
        val trimmed = sortKey.trim()
        if (trimmed.isEmpty()) return CATEGORY_OTHER
        val first = leadingCodePoint(trimmed) ?: return CATEGORY_OTHER
        val upper = Character.toUpperCase(first)
        if (upper in 'A'.code..'Z'.code) return CATEGORY_LATIN
        val kana = toKatakanaCodePoint(first)
        if (kana in 0x30A1..0x30FA) return CATEGORY_KANA
        if (isHangul(first)) return CATEGORY_HANGUL
        if (Character.UnicodeScript.of(first) == Character.UnicodeScript.HAN) {
            return CATEGORY_KANJI
        }
        return CATEGORY_OTHER
    }

    /** Section label used by the alphabet index: A-Z, あ/か/さ/..., 한, 漢 or #. */
    fun sectionKey(sortKey: String?): String {
        if (sortKey == null) return SECTION_KANJI
        val trimmed = sortKey.trim()
        if (trimmed.isEmpty()) return SECTION_OTHER
        val first = leadingCodePoint(trimmed) ?: return SECTION_OTHER
        val upper = Character.toUpperCase(first)
        if (upper in 'A'.code..'Z'.code) return upper.toChar().toString()
        val kana = toKatakanaCodePoint(first)
        if (kana in 0x30A1..0x30FA) return kanaSection(kana.toChar())
        if (isHangul(first)) return SECTION_HANGUL
        if (Character.UnicodeScript.of(first) == Character.UnicodeScript.HAN) {
            return SECTION_KANJI
        }
        return SECTION_OTHER
    }

    /** Canonical SQL sort components for a track title given its stored [sortKey]. */
    fun canonicalTitleSortKey(sortKey: String?, title: String): CanonicalSortKey =
        buildCanonicalSortKey(effectiveKey = sortKey, orderFallback = title)

    /**
     * Canonical SQL sort components for a track's primary artist. Uses [artistSortKey] when
     * present; otherwise derives the local key from [firstArtist] so mixed-script kanji artists
     * classify as [CATEGORY_KANJI] / [SECTION_KANJI] and missing artists classify as
     * [CATEGORY_OTHER] / [SECTION_OTHER].
     */
    fun canonicalArtistSortKey(artistSortKey: String?, firstArtist: String?): CanonicalSortKey {
        val artist = firstArtist.orEmpty()
        val effectiveKey = artistSortKey?.takeIf { it.isNotBlank() }
            ?: if (artist.isBlank()) "" else localSortKey(artist)
        return buildCanonicalSortKey(effectiveKey = effectiveKey, orderFallback = artist)
    }

    /**
     * Builds a BINARY-comparable SQLite sort string with primary weights (Latin accents stripped,
     * kana voiced/semi-voiced/small forms folded to their base row, hiragana folded to full-width
     * katakana, NFKC applied) followed by a secondary separator and normalized raw text.
     */
    fun buildOrderKey(text: String): String {
        if (text.isBlank()) return ""
        val nfkc = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC)
        val kanaFolded = if (containsHiragana(nfkc)) hiraganaToKatakana(nfkc) else nfkc
        val rawLower = WHITESPACE.replace(kanaFolded, " ").lowercase(Locale.ROOT).trim()
        if (rawLower.isEmpty()) return ""
        val primary = buildString(rawLower.length) {
            var lastWasLatin = false
            var index = 0
            while (index < rawLower.length) {
                val codePoint = rawLower.codePointAt(index)
                val charCount = Character.charCount(codePoint)
                if (isCombiningMark(codePoint)) {
                    if (!lastWasLatin && codePoint != 0x3099 && codePoint != 0x309A) {
                        appendCodePoint(codePoint)
                    }
                    index += charCount
                    continue
                }
                if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN) {
                    lastWasLatin = true
                    appendWithoutMarks(
                        Normalizer.normalize(
                            String(Character.toChars(codePoint)),
                            Normalizer.Form.NFKD
                        )
                    )
                } else {
                    lastWasLatin = false
                    if (codePoint in 0x30A1..0x30FA) {
                        append(baseKatakana(codePoint.toChar()))
                    } else {
                        appendCodePoint(codePoint)
                    }
                }
                index += charCount
            }
        }
        return "$primary$SECONDARY_SEPARATOR$rawLower"
    }

    private fun buildCanonicalSortKey(
        effectiveKey: String?,
        orderFallback: String
    ): CanonicalSortKey {
        val category = sortCategory(effectiveKey)
        val section = sectionKey(effectiveKey)
        val orderSource = effectiveKey?.takeIf { it.isNotBlank() } ?: orderFallback
        return CanonicalSortKey(
            category = category,
            orderKey = buildOrderKey(orderSource),
            sectionKey = section
        )
    }

    private fun stripLatinCombiningMarks(value: String): String = buildString(value.length) {
        var lastWasLatin = false
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            val charCount = Character.charCount(codePoint)
            if (isCombiningMark(codePoint)) {
                if (!lastWasLatin) {
                    appendCodePoint(codePoint)
                }
                index += charCount
                continue
            }
            if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN) {
                lastWasLatin = true
                appendWithoutMarks(
                    Normalizer.normalize(
                        String(Character.toChars(codePoint)),
                        Normalizer.Form.NFKD
                    )
                )
            } else {
                lastWasLatin = false
                appendCodePoint(codePoint)
            }
            index += charCount
        }
    }

    private fun StringBuilder.appendWithoutMarks(text: String) {
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (!isCombiningMark(codePoint)) {
                appendCodePoint(codePoint)
            }
            index += Character.charCount(codePoint)
        }
    }

    private fun isCombiningMark(codePoint: Int): Boolean {
        val type = Character.getType(codePoint)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
    }

    private fun isHangul(codePoint: Int): Boolean {
        val block = Character.UnicodeBlock.of(codePoint)
        return block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
            block == Character.UnicodeBlock.HANGUL_JAMO ||
            block == Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO ||
            block == Character.UnicodeBlock.HANGUL_JAMO_EXTENDED_A ||
            block == Character.UnicodeBlock.HANGUL_JAMO_EXTENDED_B
    }

    private fun leadingCodePoint(text: String): Int? {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKD)
        if (normalized.isEmpty()) return null
        return normalized.codePointAt(0)
    }

    private fun toKatakanaCodePoint(codePoint: Int): Int =
        if (codePoint in 0x3041..0x3096) codePoint + 0x60 else codePoint

    private fun baseKatakana(kana: Char): Char {
        val decomposed = Normalizer.normalize(kana.toString(), Normalizer.Form.NFKD)
        val unvoiced = decomposed.firstOrNull() ?: kana
        return when (unvoiced) {
            'ァ' -> 'ア'
            'ィ' -> 'イ'
            'ゥ' -> 'ウ'
            'ェ' -> 'エ'
            'ォ' -> 'オ'
            'ッ' -> 'ツ'
            'ャ' -> 'ヤ'
            'ュ' -> 'ユ'
            'ョ' -> 'ヨ'
            'ヮ' -> 'ワ'
            'ヵ' -> 'カ'
            'ヶ' -> 'ケ'
            else -> unvoiced
        }
    }

    private fun kanaSection(kana: Char): String = when (baseKatakana(kana)) {
        in "アイウエオ" -> "あ"
        in "カキクケコ" -> "か"
        in "サシスセソ" -> "さ"
        in "タチツテト" -> "た"
        in "ナニヌネノ" -> "な"
        in "ハヒフヘホ" -> "は"
        in "マミムメモ" -> "ま"
        in "ヤユヨ" -> "や"
        in "ラリルレロ" -> "ら"
        in "ワヰヱヲン" -> "わ"
        else -> SECTION_OTHER
    }
}
