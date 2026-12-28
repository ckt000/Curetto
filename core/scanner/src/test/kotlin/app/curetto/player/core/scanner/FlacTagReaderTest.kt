package app.curetto.player.core.scanner

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlacTagReaderTest {
    @Test
    fun readsStreamInfoVorbisCommentAndPicture() {
        val comments = listOf(
            "TITLE=夜に駆ける",
            "ALBUM=THE BOOK",
            "ARTIST=YOASOBI",
            "ARTIST=Guest",
            "ALBUMARTIST=YOASOBI",
            "GENRE=J-Pop",
            "GENRE=Anime",
            "DATE=2020-12-01",
            "TRACKNUMBER=3/12",
            "DISCNUMBER=1/2",
            "TITLESORT=Yoru ni Kakeru",
            "ARTISTSORT=YOASOBI",
            "LYRICS=[00:01.00]la",
            "UNSYNCEDLYRICS=backup"
        )
        val md5 = ByteArray(16) { (it + 1).toByte() }
        val bytes = buildFlac(comments, md5, audioBytes = 128)
        val tags = FlacTagReader.read(bytes)
        assertNotNull(tags)
        tags!!
        assertEquals("FLAC", tags.format)
        assertEquals("夜に駆ける", tags.title)
        assertEquals("THE BOOK", tags.album)
        assertEquals(listOf("YOASOBI", "Guest"), tags.artists)
        assertEquals(listOf("YOASOBI"), tags.albumArtists)
        assertEquals(listOf("J-Pop", "Anime"), tags.genres)
        assertEquals(2020, tags.year)
        assertEquals(3, tags.trackNumber)
        assertEquals(1, tags.discNumber)
        assertEquals("Yoru ni Kakeru", tags.titleSort)
        assertEquals("YOASOBI", tags.artistSort)
        assertEquals("[00:01.00]la", tags.lyrics)
        assertTrue(tags.hasArtwork)
        assertEquals(44100, tags.sampleRate)
        assertEquals(16, tags.bitDepth)
        assertEquals(3000L, tags.durationMs)
        assertEquals("flac_md5:0102030405060708090a0b0c0d0e0f10", tags.fingerprint)
        assertTrue(tags.bitRate > 0)
        assertEquals(bytes.size.toLong() - 128L, tags.audioStartOffset)
        assertEquals(bytes.size.toLong(), tags.audioEndOffset)
    }

    @Test
    fun zeroMd5LeavesFingerprintNullForFrameHashFallback() {
        val bytes = buildFlac(listOf("TITLE=No Hash"), ByteArray(16), audioBytes = 32)
        val tags = FlacTagReader.read(ByteArrayInputStream(bytes), bytes.size.toLong())
        assertNotNull(tags)
        tags!!
        assertNull(tags.fingerprint)
        assertEquals(32L, bytes.size.toLong() - tags.audioStartOffset)
        assertEquals("No Hash", tags.title)
    }

    @Test
    fun rejectsNonFlacInput() {
        assertNull(FlacTagReader.read("not a flac file".toByteArray()))
    }

    @Test
    fun decodesGb18030VorbisComments() {
        val gbk = java.nio.charset.Charset.forName("GB18030")
        val bytes = buildFlac(
            listOf("TITLE=彩虹相遇", "GENRE=未知流派"),
            ByteArray(16),
            audioBytes = 32,
            charset = gbk
        )
        val tags = FlacTagReader.read(bytes)
        assertNotNull(tags)
        tags!!
        assertEquals("彩虹相遇", tags.title)
        assertEquals(listOf("未知流派"), tags.genres)
    }

    @Test
    fun handlesOverflowingVendorLengthWithoutCrashing() {
        for (badVendorLength in intArrayOf(Int.MAX_VALUE, -1)) {
            val comment = ByteArrayOutputStream()
            writeIntLE(comment, badVendorLength)
            comment.write("vendor".toByteArray(Charsets.UTF_8))
            writeIntLE(comment, 1)
            val bytes = buildFlacWithVorbisPayload(comment.toByteArray())

            val tags = FlacTagReader.read(bytes)
            assertNotNull(tags)
            tags!!
            assertEquals(44100, tags.sampleRate)
            assertNull(tags.title)
            assertTrue(tags.artists.isEmpty())
            assertTrue(tags.hasArtwork)
        }
    }

    @Test
    fun stopsAtOverflowingCommentLengthAndKeepsEarlierTags() {
        for (badLength in intArrayOf(Int.MAX_VALUE, -1)) {
            val comment = ByteArrayOutputStream()
            writeIntLE(comment, 4)
            comment.write("test".toByteArray(Charsets.UTF_8))
            writeIntLE(comment, 2)
            val first = "TITLE=Keep Me".toByteArray(Charsets.UTF_8)
            writeIntLE(comment, first.size)
            comment.write(first)
            writeIntLE(comment, badLength)
            comment.write(byteArrayOf(1, 2, 3, 4))
            val bytes = buildFlacWithVorbisPayload(comment.toByteArray())

            val tags = FlacTagReader.read(bytes)
            assertNotNull(tags)
            tags!!
            assertEquals("Keep Me", tags.title)
            assertEquals(44100, tags.sampleRate)
            assertTrue(tags.hasArtwork)
        }
    }

    @Test
    fun capsStreamInfoReadAndSkipsDeclaredExcessBytes() {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        val oversizedInfo = ByteArray(40)
        val packed = (44100L shl 44) or (1L shl 41) or (15L shl 36) or 132300L
        for (index in 0 until 8) {
            oversizedInfo[10 + index] = (packed ushr (56 - index * 8)).toByte()
        }
        writeBlock(out, 0, oversizedInfo, last = false)
        val comment = ByteArrayOutputStream()
        writeIntLE(comment, 4)
        comment.write("test".toByteArray(Charsets.UTF_8))
        writeIntLE(comment, 1)
        val entry = "TITLE=After Excess".toByteArray(Charsets.UTF_8)
        writeIntLE(comment, entry.size)
        comment.write(entry)
        writeBlock(out, 4, comment.toByteArray(), last = true)

        val tags = FlacTagReader.read(out.toByteArray())
        assertNotNull(tags)
        assertEquals(44100, tags!!.sampleRate)
        assertEquals("After Excess", tags.title)
    }

    @Test
    fun excludesMetadataBytesFromBitRate() {
        val small = buildFlacWithPictureSize(16)
        val large = buildFlacWithPictureSize(16_384)
        val smallTags = FlacTagReader.read(small)
        val largeTags = FlacTagReader.read(large)
        assertNotNull(smallTags)
        assertNotNull(largeTags)
        assertEquals(smallTags!!.bitRate, largeTags!!.bitRate)
    }

    @Test
    fun rejectsExcessiveMetadataBlockCount() {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        val info = ByteArray(34)
        val packed = (44100L shl 44) or (1L shl 41) or (15L shl 36) or 132300L
        for (index in 0 until 8) {
            info[10 + index] = (packed ushr (56 - index * 8)).toByte()
        }
        writeBlock(out, 0, info, last = false)
        repeat(1025) {
            writeBlock(out, 1, ByteArray(0), last = false)
        }
        assertNull(FlacTagReader.read(out.toByteArray()))
    }

    private fun buildFlacWithPictureSize(pictureSize: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        val info = ByteArray(34)
        val packed = (44100L shl 44) or (1L shl 41) or (15L shl 36) or 132300L
        for (index in 0 until 8) {
            info[10 + index] = (packed ushr (56 - index * 8)).toByte()
        }
        writeBlock(out, 0, info, last = false)
        writeBlock(out, 6, ByteArray(pictureSize) { 7 }, last = true)
        repeat(1024) { out.write(0xAA) }
        return out.toByteArray()
    }

    private fun buildFlacWithVorbisPayload(vorbisPayload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        val info = ByteArray(34)
        info[0] = 0x10
        info[1] = 0x00
        info[2] = 0x10
        info[3] = 0x00
        val packed = (44100L shl 44) or (1L shl 41) or (15L shl 36) or 132300L
        for (index in 0 until 8) {
            info[10 + index] = (packed ushr (56 - index * 8)).toByte()
        }
        writeBlock(out, 0, info, last = false)
        writeBlock(out, 4, vorbisPayload, last = false)
        writeBlock(out, 6, ByteArray(10) { 7 }, last = true)
        return out.toByteArray()
    }

    private fun buildFlac(
        comments: List<String>,
        md5: ByteArray,
        audioBytes: Int,
        charset: java.nio.charset.Charset = Charsets.UTF_8
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        val info = ByteArray(34)
        info[0] = 0x10
        info[1] = 0x00
        info[2] = 0x10
        info[3] = 0x00
        val sampleRate = 44100
        val channels = 2
        val bitDepth = 16
        val totalSamples = 132300L
        val packed = (sampleRate.toLong() shl 44) or
            ((channels - 1).toLong() shl 41) or
            ((bitDepth - 1).toLong() shl 36) or
            totalSamples
        for (index in 0 until 8) {
            info[10 + index] = (packed ushr (56 - index * 8)).toByte()
        }
        System.arraycopy(md5, 0, info, 18, 16)
        writeBlock(out, 0, info, last = false)
        val comment = ByteArrayOutputStream()
        writeIntLE(comment, 4)
        comment.write("test".toByteArray(Charsets.UTF_8))
        writeIntLE(comment, comments.size)
        for (entry in comments) {
            val encoded = entry.toByteArray(charset)
            writeIntLE(comment, encoded.size)
            comment.write(encoded)
        }
        writeBlock(out, 4, comment.toByteArray(), last = false)
        writeBlock(out, 6, ByteArray(10) { 7 }, last = true)
        repeat(audioBytes) { out.write(0xAB) }
        return out.toByteArray()
    }

    private fun writeBlock(
        out: ByteArrayOutputStream,
        type: Int,
        payload: ByteArray,
        last: Boolean
    ) {
        out.write((if (last) 0x80 else 0x00) or type)
        val length = payload.size
        out.write((length ushr 16) and 0xFF)
        out.write((length ushr 8) and 0xFF)
        out.write(length and 0xFF)
        out.write(payload)
    }

    private fun writeIntLE(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }
}
