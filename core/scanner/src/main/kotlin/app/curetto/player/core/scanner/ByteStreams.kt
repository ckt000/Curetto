package app.curetto.player.core.scanner

import java.io.IOException
import java.io.InputStream

internal object ByteStreams {
    /** Initial read buffer; the buffer only grows as bytes actually arrive. */
    private const val READ_CHUNK_BYTES = 64 * 1024

    fun readFully(input: InputStream, length: Int): ByteArray {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read < 0) throw IOException("Unexpected end of stream")
            if (read > 0) offset += read
        }
        return buffer
    }

    /**
     * Reads at most [length] bytes, growing the buffer only as bytes actually arrive so a
     * declared block size far larger than the stream never allocates it up front.
     */
    fun readUpTo(input: InputStream, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        var buffer = ByteArray(minOf(length, READ_CHUNK_BYTES))
        var offset = 0
        while (offset < length) {
            if (offset == buffer.size) {
                val grown = minOf(length.toLong(), buffer.size.toLong() * 2L).toInt()
                buffer = buffer.copyOf(grown)
            }
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) break
            if (read > 0) offset += read
        }
        return if (offset == buffer.size) buffer else buffer.copyOf(offset)
    }

    /**
     * Clamps [length] to the bytes left in a file of [fileLength] after [consumed] bytes, so a
     * declared block size larger than the file never allocates a buffer the file cannot fill.
     */
    fun clampToRemaining(length: Int, fileLength: Long, consumed: Long): Int {
        if (length <= 0) return 0
        if (fileLength <= 0L) return length
        val remaining = fileLength - consumed
        if (remaining <= 0L) return 0
        return minOf(length.toLong(), remaining).toInt()
    }

    fun skipFully(input: InputStream, length: Long): Long {
        if (length <= 0L) return 0L
        var remaining = length
        val scratch = ByteArray(8192)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
                continue
            }
            val request = minOf(scratch.size.toLong(), remaining).toInt()
            val read = input.read(scratch, 0, request)
            if (read < 0) break
            remaining -= read.toLong()
        }
        return length - remaining
    }
}

internal object ByteOps {
    fun readShortLE(bytes: ByteArray, offset: Int): Int = (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    fun readIntLE(bytes: ByteArray, offset: Int): Int = (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    fun readIntBE(bytes: ByteArray, offset: Int): Int = ((bytes[offset].toInt() and 0xFF) shl 24) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
        (bytes[offset + 3].toInt() and 0xFF)

    fun readInt24BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            (bytes[offset + 2].toInt() and 0xFF)

    fun readLongLE(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (index in 7 downTo 0) {
            value = (value shl 8) or (bytes[offset + index].toLong() and 0xFF)
        }
        return value
    }

    fun readLongBE(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (index in 0 until 8) {
            value = (value shl 8) or (bytes[offset + index].toLong() and 0xFF)
        }
        return value
    }

    fun synchsafeToInt(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)

    fun toHex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val chars = CharArray(bytes.size * 2)
        for (index in bytes.indices) {
            val value = bytes[index].toInt() and 0xFF
            chars[index * 2] = digits[value ushr 4]
            chars[index * 2 + 1] = digits[value and 0x0F]
        }
        return String(chars)
    }
}

internal fun parseLeadingInt(value: String?): Int? {
    if (value == null) return null
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    val digits = buildString {
        for (char in trimmed) {
            if (char.isDigit()) append(char) else break
        }
    }
    return digits.toIntOrNull()
}

internal fun parseYear(value: String?): Int? {
    if (value == null) return null
    val match = Regex("(\\d{4})").find(value) ?: return null
    return match.groupValues[1].toIntOrNull()
}

internal fun String?.usableText(): String? {
    val trimmed = this?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    if (trimmed.equals("<unknown>", ignoreCase = true)) return null
    return trimmed
}
