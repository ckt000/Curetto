package app.curetto.player.core.scanner

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TagExtractorTest {
    @Test
    fun dispatchesFlacHeaderAndReadsStreamInfo() {
        val bytes = flacBytes(audioBytes = 8)
        val tags = extract(bytes, "song.flac")

        assertEquals("FLAC", tags.format)
        assertEquals(48000, tags.sampleRate)
        assertEquals(24, tags.bitDepth)
        assertEquals(4_000L, tags.durationMs)
        assertEquals(42L, tags.audioStartOffset)
        assertEquals(bytes.size.toLong(), tags.audioEndOffset)
    }

    @Test
    fun dispatchesRiffWaveHeaderAndReadsFormatChunk() {
        val bytes = wavBytes(dataSize = 16)
        val tags = extract(bytes, "song.wav")

        assertEquals("WAV", tags.format)
        assertEquals(44100, tags.sampleRate)
        assertEquals(16, tags.bitDepth)
        assertEquals(44L, tags.audioStartOffset)
        assertEquals(bytes.size.toLong(), tags.audioEndOffset)
        assertEquals(1_411_200, tags.bitRate)
    }

    @Test
    fun dispatchesId3HeaderAndFindsMpegFrameInfo() {
        val bytes = id3WithMpegFrame()
        val tags = extract(bytes, "song.mp3")

        assertEquals("MP3", tags.format)
        assertEquals(44100, tags.sampleRate)
        assertEquals(128_000, tags.bitRate)
        assertEquals(10L, tags.audioStartOffset)
        assertEquals(bytes.size.toLong(), tags.audioEndOffset)
    }

    @Test
    fun parsesMpeg1Layer3At48kHzFrameLength() {
        val bytes = id3WithTwoMpegFrames(
            header = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x94.toByte(), 0x00),
            frameLength = 384
        )
        val tags = extract(bytes, "song.mp3")

        assertEquals("MP3", tags.format)
        assertEquals(48000, tags.sampleRate)
        assertEquals(128_000, tags.bitRate)
        assertEquals(10L, tags.audioStartOffset)
        assertEquals(bytes.size.toLong(), tags.audioEndOffset)
    }

    @Test
    fun parsesMpeg1Layer3At32kHzFrameLength() {
        val bytes = id3WithTwoMpegFrames(
            header = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x98.toByte(), 0x00),
            frameLength = 576
        )
        val tags = extract(bytes, "song.mp3")

        assertEquals("MP3", tags.format)
        assertEquals(32000, tags.sampleRate)
        assertEquals(128_000, tags.bitRate)
        assertEquals(10L, tags.audioStartOffset)
        assertEquals(bytes.size.toLong(), tags.audioEndOffset)
    }

    @Test
    fun computesMp4MdatAudioRange() {
        val bytes = mp4Bytes(mdatPayloadSize = 32)
        val tags = extract(bytes, "song.m4a")

        assertEquals("M4A", tags.format)
        assertEquals(24L, tags.audioStartOffset)
        assertEquals(56L, tags.audioEndOffset)
        assertEquals(32L, tags.audioEndOffset!! - tags.audioStartOffset)
    }

    @Test
    fun skipsZeroGranuleOggHeaderPageAndFindsAudioPageStart() {
        val bytes = oggBytes()
        val tags = extract(bytes, "song.ogg")

        assertEquals("OGG", tags.format)
        assertEquals(64L, tags.audioStartOffset)
        assertEquals(bytes.size.toLong(), tags.audioEndOffset)
    }

    @Test
    fun parsesFlacWithLeadingId3v2Tag() {
        val id3 = id3WithArtworkAndTitle("ID3 Title")
        val flac = flacBytes(audioBytes = 8)
        val combined = id3 + flac
        val tags = extract(combined, "song.flac")

        assertEquals("FLAC", tags.format)
        assertEquals("ID3 Title", tags.title)
        assertTrue(tags.hasArtwork)
        assertEquals(48000, tags.sampleRate)
        assertEquals(id3.size.toLong() + 42L, tags.audioStartOffset)
        assertEquals(combined.size.toLong(), tags.audioEndOffset)
    }

    @Test
    fun supportsZeroSizedMp4MdatExtendingToEof() {
        val out = ByteArrayOutputStream()
        writeIntBE(out, 16)
        out.write("ftyp".toByteArray(StandardCharsets.ISO_8859_1))
        out.write("M4A ".toByteArray(StandardCharsets.ISO_8859_1))
        writeIntBE(out, 0)
        writeIntBE(out, 0)
        out.write("mdat".toByteArray(StandardCharsets.ISO_8859_1))
        repeat(20) { out.write(0x33) }
        val bytes = out.toByteArray()
        val tags = extract(bytes, "song.m4a")

        assertEquals("M4A", tags.format)
        assertEquals(24L, tags.audioStartOffset)
        assertEquals(bytes.size.toLong(), tags.audioEndOffset)
    }

    @Test
    fun zeroesBitRateForXingVbrHeaderFrame() {
        val out = ByteArrayOutputStream()
        val id3 = ByteArray(10)
        id3[0] = 'I'.code.toByte()
        id3[1] = 'D'.code.toByte()
        id3[2] = '3'.code.toByte()
        id3[3] = 3
        out.write(id3)
        val frame = ByteArray(417)
        frame[0] = 0xFF.toByte()
        frame[1] = 0xFB.toByte()
        frame[2] = 0x90.toByte()
        frame[3] = 0x00
        "Xing".toByteArray(StandardCharsets.ISO_8859_1).copyInto(frame, 36)
        out.write(frame)
        val secondFrame = ByteArray(417)
        secondFrame[0] = 0xFF.toByte()
        secondFrame[1] = 0xFB.toByte()
        secondFrame[2] = 0x90.toByte()
        secondFrame[3] = 0x00
        out.write(secondFrame)
        val bytes = out.toByteArray()
        val tags = extract(bytes, "song.mp3")

        assertEquals("MP3", tags.format)
        assertEquals(44100, tags.sampleRate)
        assertEquals(0, tags.bitRate)
    }

    @Test
    fun delegatesSkipThroughPrefixedInputStream() {
        val bytes = wavBytes(dataSize = 4096)
        var skipCalls = 0
        val recording = object : FilterInputStream(ByteArrayInputStream(bytes)) {
            override fun skip(n: Long): Long {
                skipCalls++
                return super.skip(n)
            }
        }
        val tags = TagExtractor.extract(recording, "song.wav", bytes.size.toLong())

        assertEquals("WAV", tags.format)
        assertTrue(skipCalls > 0)
    }

    private fun id3WithArtworkAndTitle(title: String): ByteArray {
        val body = ByteArrayOutputStream()
        val titlePayload = byteArrayOf(3) + title.toByteArray(StandardCharsets.UTF_8)
        body.write("TIT2".toByteArray(StandardCharsets.ISO_8859_1))
        writeIntBE(body, titlePayload.size)
        body.write(byteArrayOf(0, 0))
        body.write(titlePayload)
        val apicPayload = byteArrayOf(0, 'i'.code.toByte(), 0, 3, 0, 1, 2)
        body.write("APIC".toByteArray(StandardCharsets.ISO_8859_1))
        writeIntBE(body, apicPayload.size)
        body.write(byteArrayOf(0, 0))
        body.write(apicPayload)
        val frames = body.toByteArray()
        val header = ByteArray(10)
        header[0] = 'I'.code.toByte()
        header[1] = 'D'.code.toByte()
        header[2] = '3'.code.toByte()
        header[3] = 3
        header[6] = ((frames.size ushr 21) and 0x7F).toByte()
        header[7] = ((frames.size ushr 14) and 0x7F).toByte()
        header[8] = ((frames.size ushr 7) and 0x7F).toByte()
        header[9] = (frames.size and 0x7F).toByte()
        return header + frames
    }

    private fun extract(bytes: ByteArray, fileName: String): AudioTags =
        TagExtractor.extract(ByteArrayInputStream(bytes), fileName, bytes.size.toLong())

    private fun flacBytes(audioBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.ISO_8859_1))
        val info = ByteArray(34)
        val sampleRate = 48000
        val channels = 2
        val bitDepth = 24
        val totalSamples = 192000L
        val packed = (sampleRate.toLong() shl 44) or
            ((channels - 1).toLong() shl 41) or
            ((bitDepth - 1).toLong() shl 36) or
            totalSamples
        for (index in 0 until 8) {
            info[10 + index] = (packed ushr (56 - index * 8)).toByte()
        }
        out.write(0x80)
        out.write(0)
        out.write(0)
        out.write(34)
        out.write(info)
        repeat(audioBytes) { out.write(0xAA) }
        return out.toByteArray()
    }

    private fun wavBytes(dataSize: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(StandardCharsets.ISO_8859_1))
        writeIntLE(out, 36 + dataSize)
        out.write("WAVE".toByteArray(StandardCharsets.ISO_8859_1))
        out.write("fmt ".toByteArray(StandardCharsets.ISO_8859_1))
        writeIntLE(out, 16)
        writeShortLE(out, 1)
        writeShortLE(out, 2)
        writeIntLE(out, 44100)
        writeIntLE(out, 176400)
        writeShortLE(out, 4)
        writeShortLE(out, 16)
        out.write("data".toByteArray(StandardCharsets.ISO_8859_1))
        writeIntLE(out, dataSize)
        repeat(dataSize) { out.write(0x55) }
        return out.toByteArray()
    }

    private fun id3WithMpegFrame(): ByteArray {
        val out = ByteArrayOutputStream()
        val header = ByteArray(10)
        header[0] = 'I'.code.toByte()
        header[1] = 'D'.code.toByte()
        header[2] = '3'.code.toByte()
        header[3] = 3
        header[4] = 0
        header[5] = 0
        header[6] = 0
        header[7] = 0
        header[8] = 0
        header[9] = 0
        out.write(header)
        out.write(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00))
        return out.toByteArray()
    }

    private fun id3WithTwoMpegFrames(header: ByteArray, frameLength: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val id3 = ByteArray(10)
        id3[0] = 'I'.code.toByte()
        id3[1] = 'D'.code.toByte()
        id3[2] = '3'.code.toByte()
        id3[3] = 3
        out.write(id3)
        repeat(2) {
            out.write(header)
            repeat(frameLength - header.size) { out.write(0) }
        }
        return out.toByteArray()
    }

    private fun mp4Bytes(mdatPayloadSize: Int): ByteArray {
        val out = ByteArrayOutputStream()
        writeIntBE(out, 16)
        out.write("ftyp".toByteArray(StandardCharsets.ISO_8859_1))
        out.write("M4A ".toByteArray(StandardCharsets.ISO_8859_1))
        writeIntBE(out, 0)
        writeIntBE(out, 8 + mdatPayloadSize)
        out.write("mdat".toByteArray(StandardCharsets.ISO_8859_1))
        repeat(mdatPayloadSize) { out.write(0x33) }
        return out.toByteArray()
    }

    private fun oggBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        writeOggPage(
            out = out,
            granulePosition = 0L,
            payload = "OpusHead".toByteArray(StandardCharsets.ISO_8859_1)
        )
        writeOggPage(
            out = out,
            granulePosition = 960L,
            payload = byteArrayOf(1, 2, 3, 4)
        )
        return out.toByteArray()
    }

    private fun writeOggPage(
        out: ByteArrayOutputStream,
        granulePosition: Long,
        payload: ByteArray
    ) {
        out.write("OggS".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(0)
        out.write(0)
        writeLongLE(out, granulePosition)
        writeIntLE(out, 1)
        writeIntLE(out, 0)
        writeIntLE(out, 0)
        out.write(1)
        out.write(payload.size)
        out.write(payload)
    }

    private fun writeShortLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeIntBE(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeLongLE(out: ByteArrayOutputStream, value: Long) {
        for (shift in 0 until 64 step 8) {
            out.write(((value ushr shift) and 0xFFL).toInt())
        }
    }
}
