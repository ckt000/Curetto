package app.curetto.player.core.scanner

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin RIFF/WAVE chunk walker.
 *
 * Reads `fmt ` (sample rate, bit depth, channels, byte rate), `data` (location and size used for
 * duration and fingerprint slicing), optional `LIST/INFO` text fields and an optional
 * `id3 ` chunk (delegated to [Id3v2TagReader]). The `data` payload is skipped, never buffered.
 */
object WavTagReader {
    private const val MIN_FMT_BYTES = 16L
    private const val MAX_CHUNKS = 4096
    private const val MAX_LIST_BYTES = 1024 * 1024
    private const val MAX_ID3_CHUNK_BYTES = 8 * 1024 * 1024
    private const val MAX_PLAUSIBLE_SAMPLE_RATE = 768_000
    private const val MAX_PLAUSIBLE_CHANNELS = 64
    private const val MAX_PLAUSIBLE_BITS_PER_SAMPLE = 64

    fun read(bytes: ByteArray): AudioTags? = read(ByteArrayInputStream(bytes), bytes.size.toLong())

    fun read(input: InputStream, fileLength: Long = -1L): AudioTags? = try {
        readInternal(input, fileLength)
    } catch (e: IOException) {
        null
    }

    private fun readInternal(input: InputStream, fileLength: Long): AudioTags? {
        val header = ByteStreams.readUpTo(input, 12)
        if (header.size < 12) return null
        if (!isTag(header, 0, "RIFF") || !isTag(header, 8, "WAVE")) return null
        var sampleRate = 0
        var channels = 0
        var bitsPerSample = 0
        var byteRate = 0
        var dataOffset = -1L
        var dataSize = 0L
        var listTitle: String? = null
        var listArtist: String? = null
        var listAlbum: String? = null
        var listGenre: String? = null
        var listYear: Int? = null
        var listTrack: Int? = null
        var id3Tags: AudioTags? = null
        var position = 12L
        var chunkCount = 0
        while (chunkCount < MAX_CHUNKS) {
            val chunkHeader = ByteStreams.readUpTo(input, 8)
            if (chunkHeader.size < 8) break
            chunkCount++
            val chunkId = String(chunkHeader, 0, 4, StandardCharsets.ISO_8859_1)
            val chunkSize = ByteOps.readIntLE(chunkHeader, 4).toLong() and 0xFFFFFFFFL
            position += 8L
            val payloadStart = position
            when (chunkId) {
                "fmt " -> {
                    if (chunkSize >= MIN_FMT_BYTES) {
                        val data = ByteStreams.readUpTo(input, MIN_FMT_BYTES.toInt())
                        position += data.size.toLong()
                        if (data.size >= MIN_FMT_BYTES.toInt()) {
                            channels = ByteOps.readShortLE(data, 2)
                            sampleRate = ByteOps.readIntLE(data, 4)
                            byteRate = ByteOps.readIntLE(data, 8)
                            bitsPerSample = ByteOps.readShortLE(data, 14)
                        } else {
                            break
                        }
                        val remainder = chunkSize - MIN_FMT_BYTES
                        if (remainder > 0L) {
                            val skipped = ByteStreams.skipFully(input, remainder)
                            position += skipped
                            if (skipped < remainder) break
                        }
                    } else {
                        val skipped = ByteStreams.skipFully(input, chunkSize)
                        position += skipped
                        if (skipped < chunkSize) break
                    }
                }
                "data" -> {
                    if (dataOffset < 0L) {
                        dataOffset = payloadStart
                        dataSize = chunkSize
                    }
                    val skipped = ByteStreams.skipFully(input, chunkSize)
                    position += skipped
                    if (skipped < chunkSize) break
                }
                "LIST" -> {
                    if (chunkSize > MAX_LIST_BYTES.toLong()) {
                        val skipped = ByteStreams.skipFully(input, chunkSize)
                        position += skipped
                        if (skipped < chunkSize) break
                    } else {
                        val data = ByteStreams.readUpTo(input, chunkSize.toInt())
                        val info = parseListInfo(data)
                        if (listTitle == null) listTitle = info.title
                        if (listArtist == null) listArtist = info.artist
                        if (listAlbum == null) listAlbum = info.album
                        if (listGenre == null) listGenre = info.genre
                        if (listYear == null) listYear = info.year
                        if (listTrack == null) listTrack = info.track
                        position += data.size.toLong()
                        if (data.size.toLong() < chunkSize) break
                    }
                }
                "id3 ", "ID3 " -> {
                    if (chunkSize > MAX_ID3_CHUNK_BYTES.toLong()) {
                        val skipped = ByteStreams.skipFully(input, chunkSize)
                        position += skipped
                        if (skipped < chunkSize) break
                    } else {
                        val data = ByteStreams.readUpTo(input, chunkSize.toInt())
                        Id3v2TagReader.read(data)?.let { id3Tags = it }
                        position += data.size.toLong()
                        if (data.size.toLong() < chunkSize) break
                    }
                }
                else -> {
                    val skipped = ByteStreams.skipFully(input, chunkSize)
                    position += skipped
                    if (skipped < chunkSize) break
                }
            }
            if ((chunkSize and 1L) == 1L) {
                val skippedPad = ByteStreams.skipFully(input, 1L)
                position += skippedPad
                if (skippedPad < 1L) break
            }
        }
        val effectiveDataSize = when {
            dataOffset < 0L -> 0L
            fileLength > 0L -> minOf(dataSize, (fileLength - dataOffset).coerceAtLeast(0L))
            else -> dataSize
        }
        // Header values outside these bounds cannot describe real PCM; deriving a duration or
        // bit rate from them only produces overflowed garbage.
        val plausibleFmt = sampleRate in 1..MAX_PLAUSIBLE_SAMPLE_RATE &&
            channels in 1..MAX_PLAUSIBLE_CHANNELS &&
            bitsPerSample in 1..MAX_PLAUSIBLE_BITS_PER_SAMPLE
        val safeSampleRate = if (plausibleFmt) sampleRate else 0
        val safeBitDepth = if (plausibleFmt) bitsPerSample else 0
        val safeByteRate = if (plausibleFmt && byteRate > 0) byteRate else 0
        val durationMs = when {
            safeByteRate > 0 && effectiveDataSize > 0L -> runCatching {
                Math.multiplyExact(effectiveDataSize, 1000L) / safeByteRate
            }.getOrDefault(0L)
            plausibleFmt && effectiveDataSize > 0L -> {
                val bitsPerSecond = runCatching {
                    Math.multiplyExact(
                        Math.multiplyExact(safeSampleRate.toLong(), channels.toLong()),
                        safeBitDepth.toLong()
                    )
                }.getOrNull()
                if (bitsPerSecond != null && bitsPerSecond > 0L) {
                    runCatching {
                        Math.multiplyExact(effectiveDataSize, 8000L) / bitsPerSecond
                    }.getOrDefault(0L)
                } else {
                    0L
                }
            }
            else -> 0L
        }
        val resolvedByteRate: Long = when {
            safeByteRate > 0 -> safeByteRate.toLong()
            plausibleFmt -> runCatching {
                Math.multiplyExact(
                    Math.multiplyExact(safeSampleRate.toLong(), channels.toLong()),
                    (safeBitDepth / 8).toLong()
                )
            }.getOrDefault(0L)
            else -> 0L
        }
        val title = id3Tags?.title?.takeIf { it.isNotBlank() } ?: listTitle
        val album = id3Tags?.album?.takeIf { it.isNotBlank() } ?: listAlbum
        val artists = id3Tags?.artists?.takeIf { it.isNotEmpty() } ?: listOfNotNull(listArtist)
        val albumArtists = id3Tags?.albumArtists.orEmpty()
        val genres = id3Tags?.genres?.takeIf { it.isNotEmpty() } ?: listOfNotNull(listGenre)
        return AudioTags(
            title = title,
            album = album,
            artists = artists,
            albumArtists = albumArtists,
            genres = genres,
            year = id3Tags?.year ?: listYear,
            trackNumber = id3Tags?.trackNumber ?: listTrack,
            discNumber = id3Tags?.discNumber,
            titleSort = id3Tags?.titleSort,
            artistSort = id3Tags?.artistSort,
            lyrics = id3Tags?.lyrics,
            hasArtwork = id3Tags?.hasArtwork ?: false,
            durationMs = durationMs,
            sampleRate = safeSampleRate,
            bitDepth = safeBitDepth,
            bitRate = (resolvedByteRate * 8L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            format = "WAV",
            audioStartOffset = if (dataOffset >= 0L) dataOffset else 0L,
            audioEndOffset = if (dataOffset >= 0L) dataOffset + effectiveDataSize else null
        )
    }

    private fun isTag(bytes: ByteArray, offset: Int, tag: String): Boolean =
        String(bytes, offset, 4, StandardCharsets.ISO_8859_1) == tag

    private fun parseListInfo(data: ByteArray): ListInfo {
        val info = ListInfo()
        if (data.size < 4 || !isTag(data, 0, "INFO")) return info
        var position = 4
        while (position + 8 <= data.size) {
            val id = String(data, position, 4, StandardCharsets.ISO_8859_1)
            val size = ByteOps.readIntLE(data, position + 4)
            position += 8
            if (position > data.size || size < 0 || size > data.size - position) break
            val text = decodeInfoText(data, position, size)
            position += size
            if ((size and 1) == 1) position++
            when (id) {
                "INAM" -> if (info.title == null) info.title = text
                "IART" -> if (info.artist == null) info.artist = text
                "IPRD" -> if (info.album == null) info.album = text
                "IGNR" -> if (info.genre == null) info.genre = text
                "ICRD" -> if (info.year == null) info.year = parseYear(text)
                "ITRK", "IPRT" -> if (info.track == null) info.track = parseLeadingInt(text)
            }
        }
        return info
    }

    private fun decodeInfoText(data: ByteArray, offset: Int, length: Int): String? =
        SafeCharsetDecoder.decode(data.copyOfRange(offset, offset + length))
            .trimEnd('\u0000')
            .trim()
            .takeIf { it.isNotEmpty() }

    private class ListInfo {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var genre: String? = null
        var year: Int? = null
        var track: Int? = null
    }
}
