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
            decodeStrict(bytes, bom.first, bytes.size - bom.first, bom.second)?.let { return it }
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
        return when {
            windows31j != null && gb18030 != null -> {
                if (score(windows31j) >= score(gb18030)) windows31j else gb18030
            }
            windows31j != null -> windows31j
            gb18030 != null -> gb18030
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
