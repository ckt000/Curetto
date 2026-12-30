package app.curetto.player.core.scanner

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Zero-dependency charset detection for legacy text payloads.
 *
 * Detection order: BOM (UTF-8 / UTF-16LE / UTF-16BE), strict UTF-8, then Shift_JIS (Windows-31J)
 * and GB18030 trial decodes. When both trial decodes succeed, both results are scored - kana
 * counts for the candidate, halfwidth katakana, CJK extension A and private-use characters count
 * against it - and Windows-31J wins a tie; ISO-8859-1 is the final irreversible fallback.
 */
object SafeCharsetDecoder {
    private val UTF8 = StandardCharsets.UTF_8
    private val UTF16_LE = StandardCharsets.UTF_16LE
    private val UTF16_BE = StandardCharsets.UTF_16BE
    private val WINDOWS_31J = Charset.forName("Windows-31J")
    private val GB18030 = Charset.forName("GB18030")

    fun decode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val bom = detectBom(bytes)
        if (bom != null) {
            val offset = bom.first
            val charset = bom.second
            decodeStrict(bytes, offset, bytes.size - offset, charset)?.let { return it }
            if (charset == UTF16_LE || charset == UTF16_BE) {
                return decodeWithReplacement(bytes, offset, bytes.size - offset, charset)
            }
        }
        return decodeWithFallback(bytes)
    }

    fun hasUtf16Bom(bytes: ByteArray): Boolean {
        if (bytes.size < 2) return false
        val first = bytes[0].toInt() and 0xFF
        val second = bytes[1].toInt() and 0xFF
        return (first == 0xFF && second == 0xFE) || (first == 0xFE && second == 0xFF)
    }

    private fun decodeWithFallback(bytes: ByteArray): String {
        decodeStrict(bytes, 0, bytes.size, UTF8)?.let { return it }
        val windows31j = decodeStrict(bytes, 0, bytes.size, WINDOWS_31J)
        val gb18030 = decodeStrict(bytes, 0, bytes.size, GB18030)
        val sjisScore = windows31j?.let { score(it) + shiftJisLatinPenalty(bytes) }
        val gbScore = gb18030?.let { score(it) + gb18030LatinPenalty(bytes) }
        return when {
            sjisScore != null && gbScore != null -> when {
                sjisScore < 0 && gbScore < 0 -> String(bytes, StandardCharsets.ISO_8859_1)
                sjisScore >= gbScore -> windows31j
                else -> gb18030
            }
            sjisScore != null && sjisScore >= 0 -> windows31j
            gbScore != null && gbScore >= 0 -> gb18030
            else -> String(bytes, StandardCharsets.ISO_8859_1)
        }
    }

    private fun detectBom(bytes: ByteArray): Pair<Int, Charset>? = when {
        bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF -> 3 to UTF8
        bytes.size >= 2 &&
            (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xFE -> 2 to UTF16_LE
        bytes.size >= 2 &&
            (bytes[0].toInt() and 0xFF) == 0xFE &&
            (bytes[1].toInt() and 0xFF) == 0xFF -> 2 to UTF16_BE
        else -> null
    }

    private fun decodeStrict(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        charset: Charset
    ): String? = try {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
    } catch (e: CharacterCodingException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun decodeWithReplacement(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        charset: Charset
    ): String {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        return decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
    }

    private fun isAsciiLetter(byte: Int): Boolean = byte in 0x41..0x5A || byte in 0x61..0x7A

    private fun hasIso88591C1Control(bytes: ByteArray): Boolean =
        bytes.any { (it.toInt() and 0xFF) in 0x80..0x9F }

    private fun isAdjacentToAsciiLetter(bytes: ByteArray, pairStart: Int): Boolean =
        (pairStart > 0 && isAsciiLetter(bytes[pairStart - 1].toInt() and 0xFF)) ||
            (
                pairStart + 2 < bytes.size &&
                    isAsciiLetter(bytes[pairStart + 2].toInt() and 0xFF)
                )

    /**
     * Penalizes Shift_JIS level-2 pairs (0xE0..0xFC) whose trail byte is lowercase ASCII, which
     * typically represent ISO-8859-1 accented letters (e.g. "François", "Renée", "Björk").
     */
    private fun shiftJisLatinPenalty(bytes: ByteArray): Int {
        if (hasIso88591C1Control(bytes)) return 0
        var index = 0
        var penalty = 0
        while (index < bytes.size) {
            val lead = bytes[index].toInt() and 0xFF
            if (lead < 0x80 || lead in 0xA1..0xDF) {
                index++
            } else if (index + 1 < bytes.size) {
                val trail = bytes[index + 1].toInt() and 0xFF
                if (lead in 0xE0..0xFC &&
                    trail in 0x61..0x7A &&
                    isAdjacentToAsciiLetter(bytes, index)
                ) {
                    penalty -= 2
                }
                index += 2
            } else {
                break
            }
        }
        return penalty
    }

    /**
     * Penalizes GB18030 2-byte pairs whose trail byte is lowercase ASCII (outside GB2312's
     * 0xA1..0xFE range), preventing Western European ISO-8859-1 text like "Über" or "Björk"
     * from being decoded as rare GBK ideographs.
     */
    private fun gb18030LatinPenalty(bytes: ByteArray): Int {
        if (hasIso88591C1Control(bytes)) return 0
        var index = 0
        var penalty = 0
        while (index < bytes.size) {
            val lead = bytes[index].toInt() and 0xFF
            if (lead < 0x80) {
                index++
            } else if (index + 1 < bytes.size) {
                val trail = bytes[index + 1].toInt() and 0xFF
                if (trail in 0x30..0x39 && index + 3 < bytes.size) {
                    index += 4
                } else {
                    if (trail in 0x61..0x7A && isAdjacentToAsciiLetter(bytes, index)) {
                        penalty -= 2
                    }
                    index += 2
                }
            } else {
                break
            }
        }
        return penalty
    }

    private fun score(text: String): Int {
        var score = 0
        for (char in text) {
            score += when (char.code) {
                in 0x3040..0x30FF -> 3
                in 0xFF61..0xFF9F -> -2
                in 0x3400..0x4DBF -> -2
                in 0xE000..0xF8FF -> -2
                else -> 0
            }
        }
        return score
    }
}
