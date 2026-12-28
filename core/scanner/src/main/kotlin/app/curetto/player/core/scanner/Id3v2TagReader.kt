package app.curetto.player.core.scanner

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin ID3v2.3 / ID3v2.4 tag reader.
 *
 * Only the tag body is decoded; the audio frames that follow are never read. The returned
 * [AudioTags.audioStartOffset] points at the first byte after the tag (and footer, if any).
 * APIC frames and unhandled frames are skipped without copying their payloads into memory, only
 * flipping [AudioTags.hasArtwork] when a non-empty APIC frame is present.
 */
object Id3v2TagReader {
    private const val HEADER_SIZE = 10
    private const val FRAME_HEADER_SIZE = 10
    private const val MAX_TAG_BYTES = 32 * 1024 * 1024
    private const val MAX_HANDLED_FRAME_BYTES = 2 * 1024 * 1024
    private const val SYNCHSAFE_MSB_MASK = 0x80808080.toInt()
    private val HANDLED_FRAMES = setOf(
        "TIT2", "TPE1", "TPE2", "TALB", "TDRC", "TYER",
        "TRCK", "TPOS", "TCON", "TSOT", "TSOP", "TIT1", "USLT"
    )

    fun read(bytes: ByteArray): AudioTags? = read(ByteArrayInputStream(bytes), bytes.size.toLong())

    fun read(input: InputStream, fileLength: Long = -1L): AudioTags? = try {
        readInternal(input, fileLength)
    } catch (e: IOException) {
        null
    }

    private fun readInternal(input: InputStream, fileLength: Long): AudioTags? {
        val header = ByteStreams.readUpTo(input, HEADER_SIZE)
        if (header.size < HEADER_SIZE) return null
        if (header[0] != 'I'.code.toByte() ||
            header[1] != 'D'.code.toByte() ||
            header[2] != '3'.code.toByte()
        ) {
            return null
        }
        val major = header[3].toInt() and 0xFF
        val flags = header[5].toInt() and 0xFF
        val tagSize = ByteOps.synchsafeToInt(header, 6)
        val hasFooter = major == 4 && (flags and 0x10) != 0
        val footerSize = if (hasFooter) 10 else 0
        val declaredAudioStart =
            HEADER_SIZE.toLong() + tagSize.toLong() + footerSize.toLong()
        // A declared tag size past end of file cannot describe real audio; clamping keeps the
        // offset inside the file without changing it for any tag that fits.
        val audioStart = if (fileLength > 0L) {
            minOf(declaredAudioStart, fileLength)
        } else {
            declaredAudioStart
        }
        val effectiveTagSize = ByteStreams.clampLongToRemaining(
            tagSize.toLong(),
            fileLength,
            HEADER_SIZE.toLong()
        )
        if (tagSize < 0 || tagSize > MAX_TAG_BYTES) {
            if (tagSize > 0) {
                val toSkip = ByteStreams.clampLongToRemaining(
                    tagSize.toLong() + footerSize.toLong(),
                    fileLength,
                    HEADER_SIZE.toLong()
                )
                ByteStreams.skipFully(input, toSkip)
            }
            return AudioTags(audioStartOffset = audioStart)
        }
        if (major != 3 && major != 4) {
            ByteStreams.skipFully(input, effectiveTagSize + footerSize.toLong())
            return AudioTags(audioStartOffset = audioStart)
        }
        val unsynchronised = (flags and 0x80) != 0
        val fields = Id3TagFields()
        if (major == 3 && unsynchronised) {
            // ID3v2.3 unsynchronisation applies across the entire tag body (including frame
            // headers), so de-unsync once before walking frames.
            val bodyBytes = ByteStreams.readUpTo(input, effectiveTagSize.toInt())
            if (hasFooter) ByteStreams.skipFully(input, footerSize.toLong())
            val body = deUnsync(bodyBytes)
            parseV23Frames(body, flags, fields)
        } else {
            // ID3v2.4 unsynchronisation (when set) applies per frame payload, and v2.3 tags
            // without tag-level unsync are framed directly: stream frames to avoid buffering
            // multi-MiB APIC or unknown payloads into RAM.
            parseFramesStreaming(input, effectiveTagSize, major, flags, unsynchronised, fields)
            if (hasFooter) ByteStreams.skipFully(input, footerSize.toLong())
        }
        return AudioTags(
            title = fields.title,
            album = fields.album,
            artists = fields.artists.toList(),
            albumArtists = fields.albumArtists.toList(),
            genres = fields.genres.toList(),
            year = fields.year,
            trackNumber = fields.trackNumber,
            discNumber = fields.discNumber,
            titleSort = fields.titleSort,
            artistSort = fields.artistSort,
            contentGroup = fields.contentGroup,
            lyrics = fields.lyrics,
            hasArtwork = fields.hasArtwork,
            audioStartOffset = audioStart,
            audioEndOffset = if (fileLength > 0L) fileLength else null
        )
    }

    private fun parseV23Frames(body: ByteArray, flags: Int, fields: Id3TagFields) {
        var position = 0
        if ((flags and 0x40) != 0) {
            if (position + 4 > body.size) return
            val extendedSize = ByteOps.readIntBE(body, position)
            if (extendedSize < 0 || extendedSize > body.size - position - 4) return
            position += 4 + extendedSize
        }
        while (position + FRAME_HEADER_SIZE <= body.size) {
            if (body[position] == 0.toByte()) break
            val id = String(body, position, 4, StandardCharsets.ISO_8859_1)
            if (!isValidFrameId(id)) break
            val frameSize = ByteOps.readIntBE(body, position + 4)
            val frameStart = position + FRAME_HEADER_SIZE
            val maxFrameSize = body.size - frameStart
            // Compare against the remaining bytes: an absolute end offset overflows Int for a
            // declared frame size near Int.MAX_VALUE and would index past the body.
            if (frameSize < 0 || frameSize > maxFrameSize) break
            val frameEnd = frameStart + frameSize
            val formatFlags = body[position + 9].toInt() and 0xFF
            val skipHeaderBytes = if ((formatFlags and 0x20) != 0) 1 else 0
            val usable = (formatFlags and 0x80) == 0 && (formatFlags and 0x40) == 0
            val dataStart = frameStart + skipHeaderBytes
            if (usable && dataStart <= frameEnd) {
                when (id) {
                    "APIC" -> if (dataStart < frameEnd) fields.hasArtwork = true
                    in HANDLED_FRAMES -> {
                        val payloadSize = frameEnd - dataStart
                        if (payloadSize <= MAX_HANDLED_FRAME_BYTES) {
                            handleFrame(id, body.copyOfRange(dataStart, frameEnd), fields)
                        }
                    }
                }
            }
            position = frameEnd
        }
    }

    private fun parseFramesStreaming(
        input: InputStream,
        tagSize: Long,
        major: Int,
        flags: Int,
        tagUnsynchronised: Boolean,
        fields: Id3TagFields
    ) {
        var consumed = 0L
        var lookahead = ByteArray(0)

        fun readFromTag(requested: Int): ByteArray {
            if (requested <= 0) return ByteArray(0)
            val available = (tagSize - consumed).coerceAtMost(requested.toLong()).toInt()
            if (available <= 0) return ByteArray(0)
            if (lookahead.isEmpty()) {
                val data = ByteStreams.readUpTo(input, available)
                consumed += data.size.toLong()
                return data
            }
            val fromLookahead = minOf(available, lookahead.size)
            val result = ByteArray(available)
            System.arraycopy(lookahead, 0, result, 0, fromLookahead)
            lookahead = if (fromLookahead == lookahead.size) {
                ByteArray(0)
            } else {
                lookahead.copyOfRange(fromLookahead, lookahead.size)
            }
            val remaining = available - fromLookahead
            val readExtra = if (remaining > 0) {
                ByteStreams.readUpTo(input, remaining).also { extra ->
                    System.arraycopy(extra, 0, result, fromLookahead, extra.size)
                }.size
            } else {
                0
            }
            val total = fromLookahead + readExtra
            consumed += total.toLong()
            return if (total == result.size) result else result.copyOf(total)
        }

        fun skipFromTag(requested: Long): Long {
            if (requested <= 0L) return 0L
            val available = minOf(requested, (tagSize - consumed).coerceAtLeast(0L))
            if (available <= 0L) return 0L
            var skipped = 0L
            if (lookahead.isNotEmpty()) {
                val fromLookahead = minOf(available, lookahead.size.toLong()).toInt()
                lookahead = if (fromLookahead == lookahead.size) {
                    ByteArray(0)
                } else {
                    lookahead.copyOfRange(fromLookahead, lookahead.size)
                }
                skipped += fromLookahead.toLong()
            }
            val rest = available - skipped
            if (rest > 0L) {
                skipped += ByteStreams.skipFully(input, rest)
            }
            consumed += skipped
            return skipped
        }

        fun pushBack(bytes: ByteArray) {
            if (bytes.isEmpty()) return
            consumed -= bytes.size.toLong()
            lookahead = if (lookahead.isEmpty()) bytes else bytes + lookahead
        }

        if ((flags and 0x40) != 0) {
            val extHeader = readFromTag(4)
            if (extHeader.size < 4) return finishTagSkip(input, tagSize, consumed, lookahead)
            val skipExt = if (major == 3) {
                val extSize = ByteOps.readIntBE(extHeader, 0)
                if (extSize < 0 || extSize.toLong() > tagSize - consumed) {
                    return finishTagSkip(input, tagSize, consumed, lookahead)
                }
                extSize.toLong()
            } else {
                val extSize = ByteOps.synchsafeToInt(extHeader, 0)
                if (extSize < 4 || (extSize - 4).toLong() > tagSize - consumed) {
                    return finishTagSkip(input, tagSize, consumed, lookahead)
                }
                (extSize - 4).toLong()
            }
            if (skipFromTag(skipExt) < skipExt) {
                return finishTagSkip(input, tagSize, consumed, lookahead)
            }
        }

        while (tagSize - consumed >= FRAME_HEADER_SIZE) {
            val frameHeader = readFromTag(FRAME_HEADER_SIZE)
            if (frameHeader.size < FRAME_HEADER_SIZE) break
            if (frameHeader[0] == 0.toByte()) break
            val id = String(frameHeader, 0, 4, StandardCharsets.ISO_8859_1)
            if (!isValidFrameId(id)) break
            val rawSize = ByteOps.readIntBE(frameHeader, 4)
            val remainingAfterHeader = tagSize - consumed
            val synchsafeSize = if (major == 4) {
                ByteOps.synchsafeToInt(frameHeader, 4)
            } else {
                rawSize
            }
            val needsV24Probe = major == 4 &&
                (rawSize and SYNCHSAFE_MSB_MASK) == 0 &&
                rawSize != synchsafeSize &&
                synchsafeSize.toLong() < remainingAfterHeader
            val initialSize = when {
                major == 4 && (rawSize and SYNCHSAFE_MSB_MASK) != 0 -> rawSize
                else -> synchsafeSize
            }
            if (initialSize < 0 || initialSize.toLong() > remainingAfterHeader) break
            val formatFlags = frameHeader[9].toInt() and 0xFF
            val usable: Boolean
            val extraHeaderBytes: Int
            val frameUnsync: Boolean
            if (major == 4) {
                usable = (formatFlags and 0x04) == 0 && (formatFlags and 0x08) == 0
                extraHeaderBytes = (if ((formatFlags and 0x40) != 0) 1 else 0) +
                    (if ((formatFlags and 0x01) != 0) 4 else 0)
                frameUnsync = (formatFlags and 0x02) != 0 || tagUnsynchronised
            } else {
                usable = (formatFlags and 0x80) == 0 && (formatFlags and 0x40) == 0
                extraHeaderBytes = if ((formatFlags and 0x20) != 0) 1 else 0
                frameUnsync = false
            }
            val shouldReadPayload = usable &&
                id in HANDLED_FRAMES &&
                initialSize <= MAX_HANDLED_FRAME_BYTES
            if (!shouldReadPayload) {
                if (usable && id == "APIC" && initialSize > extraHeaderBytes) {
                    fields.hasArtwork = true
                }
                val skipped = skipFromTag(initialSize.toLong())
                if (skipped < initialSize.toLong()) break
                if (needsV24Probe) {
                    val probeLen = minOf(
                        FRAME_HEADER_SIZE.toLong(),
                        tagSize - consumed
                    ).toInt()
                    val probe = readFromTag(probeLen)
                    val remainingAfterProbe = tagSize - consumed
                    if (isValidNextFrameHeader(probe, remainingAfterProbe)) {
                        pushBack(probe)
                    } else if (rawSize in initialSize..remainingAfterHeader.toInt()) {
                        val extraSkip = (rawSize - initialSize - probe.size).toLong()
                        if (extraSkip > 0L) {
                            if (skipFromTag(extraSkip) < extraSkip) break
                        }
                        if (usable && id == "APIC" && rawSize > extraHeaderBytes) {
                            fields.hasArtwork = true
                        }
                    } else {
                        break
                    }
                }
                continue
            }
            var payload = readFromTag(initialSize)
            if (payload.size < initialSize) break
            if (needsV24Probe) {
                val probeLen = minOf(FRAME_HEADER_SIZE.toLong(), tagSize - consumed).toInt()
                val probe = readFromTag(probeLen)
                val remainingAfterProbe = tagSize - consumed
                if (isValidNextFrameHeader(probe, remainingAfterProbe)) {
                    pushBack(probe)
                } else if (rawSize in initialSize..remainingAfterHeader.toInt()) {
                    val restLen = rawSize - initialSize - probe.size
                    if (restLen >= 0 && rawSize <= MAX_HANDLED_FRAME_BYTES) {
                        val rest = readFromTag(restLen)
                        if (rest.size < restLen) break
                        payload = concat(payload, probe, rest)
                    } else {
                        if (restLen > 0 && skipFromTag(restLen.toLong()) < restLen.toLong()) break
                        continue
                    }
                } else {
                    break
                }
            }
            if (extraHeaderBytes <= payload.size) {
                val sliced = if (extraHeaderBytes > 0) {
                    payload.copyOfRange(extraHeaderBytes, payload.size)
                } else {
                    payload
                }
                val finalData = if (frameUnsync) deUnsync(sliced) else sliced
                handleFrame(id, finalData, fields)
            }
        }
        finishTagSkip(input, tagSize, consumed, lookahead)
    }

    private fun finishTagSkip(
        input: InputStream,
        tagSize: Long,
        consumed: Long,
        lookahead: ByteArray
    ) {
        val remaining = tagSize - consumed - lookahead.size.toLong()
        if (remaining > 0L) {
            ByteStreams.skipFully(input, remaining)
        }
    }

    private fun isValidFrameId(id: String): Boolean =
        id.length == 4 && id.all { it in 'A'..'Z' || it in '0'..'9' }

    private fun isValidNextFrameHeader(probe: ByteArray, remainingAfterProbe: Long): Boolean {
        if (probe.isEmpty()) return true
        if (probe[0] == 0.toByte()) return true
        if (probe.size < FRAME_HEADER_SIZE) return false
        val id = String(probe, 0, 4, StandardCharsets.ISO_8859_1)
        if (!isValidFrameId(id)) return false
        val rawSize = ByteOps.readIntBE(probe, 4)
        val synchsafeSize = ByteOps.synchsafeToInt(probe, 4)
        return synchsafeSize in 0..remainingAfterProbe.toInt() ||
            rawSize in 0..remainingAfterProbe.toInt()
    }

    private fun concat(a: ByteArray, b: ByteArray, c: ByteArray): ByteArray {
        val out = ByteArray(a.size + b.size + c.size)
        System.arraycopy(a, 0, out, 0, a.size)
        System.arraycopy(b, 0, out, a.size, b.size)
        System.arraycopy(c, 0, out, a.size + b.size, c.size)
        return out
    }

    private fun handleFrame(id: String, data: ByteArray, fields: Id3TagFields) {
        when (id) {
            "TIT2" -> if (fields.title == null) {
                fields.title = decodeTextFrame(data).firstOrNull()?.takeIf { it.isNotBlank() }
            }
            "TPE1" -> fields.artists += decodeTextFrame(data).filter { it.isNotBlank() }
            "TPE2" -> fields.albumArtists += decodeTextFrame(data).filter { it.isNotBlank() }
            "TALB" -> if (fields.album == null) {
                fields.album = decodeTextFrame(data).firstOrNull()?.takeIf { it.isNotBlank() }
            }
            "TDRC", "TYER" -> if (fields.year == null) {
                fields.year = parseYear(decodeTextFrame(data).firstOrNull())
            }
            "TRCK" -> if (fields.trackNumber == null) {
                fields.trackNumber = parseLeadingInt(decodeTextFrame(data).firstOrNull())
            }
            "TPOS" -> if (fields.discNumber == null) {
                fields.discNumber = parseLeadingInt(decodeTextFrame(data).firstOrNull())
            }
            "TCON" -> fields.genres += decodeTextFrame(data).filter { it.isNotBlank() }
            "TSOT" -> if (fields.titleSort == null) {
                fields.titleSort = decodeTextFrame(data).firstOrNull()?.takeIf { it.isNotBlank() }
            }
            "TSOP" -> if (fields.artistSort == null) {
                fields.artistSort = decodeTextFrame(data).firstOrNull()?.takeIf { it.isNotBlank() }
            }
            "TIT1" -> if (fields.contentGroup == null) {
                fields.contentGroup =
                    decodeTextFrame(data).firstOrNull()?.takeIf { it.isNotBlank() }
            }
            "USLT" -> if (fields.lyrics == null) {
                fields.lyrics = decodeLyricsFrame(data)
            }
            "APIC" -> if (data.isNotEmpty()) fields.hasArtwork = true
        }
    }

    private fun decodeTextFrame(data: ByteArray): List<String> {
        if (data.isEmpty()) return emptyList()
        val encoding = data[0].toInt() and 0xFF
        val body = data.copyOfRange(1, data.size)
        val decoded = decodeBody(body, encoding)
        return decoded.split('\u0000')
            .map { it.trim().trim('\uFEFF') }
            .filter { it.isNotEmpty() }
    }

    private fun decodeLyricsFrame(data: ByteArray): String? {
        if (data.size < 5) return null
        val encoding = data[0].toInt() and 0xFF
        val headerEnd = 4
        val terminator = findTerminator(data, headerEnd, encoding) ?: return null
        val textStart = if (usesDoubleByteTerminator(encoding)) terminator + 2 else terminator + 1
        if (textStart >= data.size) return null
        val inheritedUtf16 = if (encoding == 1) {
            detectUtf16BomCharset(data, headerEnd, terminator)
        } else {
            null
        }
        return decodeBody(data.copyOfRange(textStart, data.size), encoding, inheritedUtf16)
            .trimEnd('\u0000')
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    private fun detectUtf16BomCharset(data: ByteArray, start: Int, end: Int): Charset? {
        if (end - start < 2) return null
        val first = data[start].toInt() and 0xFF
        val second = data[start + 1].toInt() and 0xFF
        return when {
            first == 0xFF && second == 0xFE -> StandardCharsets.UTF_16LE
            first == 0xFE && second == 0xFF -> StandardCharsets.UTF_16BE
            else -> null
        }
    }

    private fun decodeBody(
        body: ByteArray,
        encoding: Int,
        inheritedUtf16: Charset? = null
    ): String = when (encoding) {
        1 -> when {
            SafeCharsetDecoder.hasUtf16Bom(body) -> SafeCharsetDecoder.decode(body)
            inheritedUtf16 != null -> String(body, inheritedUtf16)
            else -> String(body, StandardCharsets.UTF_16)
        }
        2 -> String(body, StandardCharsets.UTF_16BE)
        3 -> SafeCharsetDecoder.decode(body)
        else -> SafeCharsetDecoder.decode(body)
    }

    private fun findTerminator(data: ByteArray, start: Int, encoding: Int): Int? {
        if (usesDoubleByteTerminator(encoding)) {
            var index = start
            while (index + 1 < data.size) {
                if (data[index] == 0.toByte() && data[index + 1] == 0.toByte()) return index
                index += 2
            }
            return null
        }
        for (index in start until data.size) {
            if (data[index] == 0.toByte()) return index
        }
        return null
    }

    private fun usesDoubleByteTerminator(encoding: Int): Boolean = encoding == 1 || encoding == 2

    private fun deUnsync(data: ByteArray): ByteArray {
        val output = ByteArray(data.size)
        var write = 0
        var index = 0
        while (index < data.size) {
            val value = data[index]
            output[write++] = value
            if ((value.toInt() and 0xFF) == 0xFF && index + 1 < data.size &&
                data[index + 1] == 0.toByte()
            ) {
                index += 2
            } else {
                index++
            }
        }
        return output.copyOf(write)
    }

    private class Id3TagFields {
        var title: String? = null
        var album: String? = null
        val artists = mutableListOf<String>()
        val albumArtists = mutableListOf<String>()
        val genres = mutableListOf<String>()
        var year: Int? = null
        var trackNumber: Int? = null
        var discNumber: Int? = null
        var titleSort: String? = null
        var artistSort: String? = null
        var contentGroup: String? = null
        var lyrics: String? = null
        var hasArtwork: Boolean = false
    }
}
