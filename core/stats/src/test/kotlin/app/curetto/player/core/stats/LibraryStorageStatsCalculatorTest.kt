package app.curetto.player.core.stats

import app.curetto.player.core.database.dao.TrackStorageRow
import app.curetto.player.core.model.AudioQualityTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryStorageStatsCalculatorTest {
    @Test
    fun `empty list produces zeroed empty report`() {
        val report = LibraryStorageStatsCalculator.calculate(emptyList())

        assertEquals(0, report.totalTrackCount)
        assertEquals(0, report.excludedTrackCount)
        assertEquals(0L, report.totalSizeBytes)
        assertEquals(0L, report.totalDurationMs)
        assertTrue(report.formatBuckets.isEmpty())
        assertTrue(report.qualityBuckets.isEmpty())
    }

    @Test
    fun `excluded tracks are counted separately while force included tracks remain visible`() {
        val rows = listOf(
            storageRow(format = "flac", sizeBytes = 100L, durationMs = 1_000L),
            storageRow(
                format = "mp3",
                bitRate = 320_000,
                sizeBytes = 50L,
                durationMs = 2_000L,
                isExcluded = true,
                isForceIncluded = false
            ),
            storageRow(
                format = "wav",
                sizeBytes = 200L,
                durationMs = 3_000L,
                isExcluded = true,
                isForceIncluded = true
            )
        )

        val report = LibraryStorageStatsCalculator.calculate(rows)

        assertEquals(2, report.totalTrackCount)
        assertEquals(1, report.excludedTrackCount)
        assertEquals(300L, report.totalSizeBytes)
        assertEquals(4_000L, report.totalDurationMs)
        assertEquals(listOf("WAV", "FLAC"), report.formatBuckets.map { it.format })
    }

    @Test
    fun `formats are normalized and sorted by count then size then name`() {
        val rows = listOf(
            storageRow(format = "  mp3 ", bitRate = 320_000, sizeBytes = 10L),
            storageRow(format = "MP3", bitRate = 192_000, sizeBytes = 20L),
            storageRow(format = "aac", bitRate = 256_000, sizeBytes = 50L),
            storageRow(format = "   ", bitRate = 128_000, sizeBytes = 50L),
            storageRow(format = "flac", sizeBytes = 40L)
        )

        val report = LibraryStorageStatsCalculator.calculate(rows)

        assertEquals(
            listOf("MP3", "AAC", "UNKNOWN", "FLAC"),
            report.formatBuckets.map { it.format }
        )
        val mp3Bucket = report.formatBuckets.first()
        assertEquals(2, mp3Bucket.trackCount)
        assertEquals(30L, mp3Bucket.totalSizeBytes)
    }

    @Test
    fun `classifies every audio quality tier branch`() {
        assertEquals(
            AudioQualityTier.HI_RES,
            LibraryStorageStatsCalculator.classifyQualityTier(
                row = storageRow(format = "FLAC", isHiRes = true, sampleRate = 96_000),
                normalizedFormat = "FLAC"
            )
        )
        assertEquals(
            AudioQualityTier.HI_RES,
            LibraryStorageStatsCalculator.classifyQualityTier(
                row = storageRow(format = "DSF", isHiRes = false),
                normalizedFormat = "DSF"
            )
        )

        listOf("FLAC", "WAV", "AIFF", "APE", "WV", "ALAC").forEach { fmt ->
            assertEquals(
                "Expected LOSSLESS for $fmt",
                AudioQualityTier.LOSSLESS,
                LibraryStorageStatsCalculator.classifyQualityTier(
                    row = storageRow(format = fmt, isHiRes = false),
                    normalizedFormat = fmt
                )
            )
        }
        assertEquals(
            AudioQualityTier.LOSSLESS,
            LibraryStorageStatsCalculator.classifyQualityTier(
                row = storageRow(format = "M4A", bitDepth = 16, bitRate = 256_000),
                normalizedFormat = "M4A"
            )
        )
        assertEquals(
            AudioQualityTier.LOSSLESS,
            LibraryStorageStatsCalculator.classifyQualityTier(
                row = storageRow(format = "M4A", bitDepth = 0, bitRate = 500_000),
                normalizedFormat = "M4A"
            )
        )

        assertEquals(
            AudioQualityTier.HIGH_QUALITY,
            LibraryStorageStatsCalculator.classifyQualityTier(
                row = storageRow(format = "M4A", bitDepth = 0, bitRate = 256_000),
                normalizedFormat = "M4A"
            )
        )
        assertEquals(
            AudioQualityTier.HIGH_QUALITY,
            LibraryStorageStatsCalculator.classifyQualityTier(
                row = storageRow(format = "OPUS", bitRate = 128_000),
                normalizedFormat = "OPUS"
            )
        )
        assertEquals(
            AudioQualityTier.HIGH_QUALITY,
            LibraryStorageStatsCalculator.classifyQualityTier(
                row = storageRow(format = "MP3", bitRate = 320_000),
                normalizedFormat = "MP3"
            )
        )

        assertEquals(
            AudioQualityTier.STANDARD,
            LibraryStorageStatsCalculator.classifyQualityTier(
                row = storageRow(format = "M4A", bitDepth = 0, bitRate = 128_000),
                normalizedFormat = "M4A"
            )
        )
        assertEquals(
            AudioQualityTier.STANDARD,
            LibraryStorageStatsCalculator.classifyQualityTier(
                row = storageRow(format = "OPUS", bitRate = 96_000),
                normalizedFormat = "OPUS"
            )
        )
        assertEquals(
            AudioQualityTier.STANDARD,
            LibraryStorageStatsCalculator.classifyQualityTier(
                row = storageRow(format = "MP3", bitRate = 192_000),
                normalizedFormat = "MP3"
            )
        )

        assertEquals(
            AudioQualityTier.UNKNOWN,
            LibraryStorageStatsCalculator.classifyQualityTier(
                row = storageRow(format = "MP3", bitRate = 0, bitDepth = 0),
                normalizedFormat = "MP3"
            )
        )
    }

    @Test
    fun `quality buckets follow canonical order and omit empty tiers`() {
        val rows = listOf(
            storageRow(format = "MP3", bitRate = 0, bitDepth = 0, sizeBytes = 10L),
            storageRow(format = "FLAC", isHiRes = true, sizeBytes = 40L),
            storageRow(format = "MP3", bitRate = 192_000, sizeBytes = 20L),
            storageRow(format = "FLAC", isHiRes = false, sizeBytes = 30L)
        )

        val report = LibraryStorageStatsCalculator.calculate(rows)

        assertEquals(
            listOf(
                AudioQualityTier.HI_RES,
                AudioQualityTier.LOSSLESS,
                AudioQualityTier.STANDARD,
                AudioQualityTier.UNKNOWN
            ),
            report.qualityBuckets.map { it.tier }
        )
        assertEquals(1f, report.qualityBuckets.sumOf { it.countShare.toDouble() }.toFloat(), 1e-5f)
        assertEquals(1f, report.qualityBuckets.sumOf { it.sizeShare.toDouble() }.toFloat(), 1e-5f)
    }

    @Test
    fun `negative size and duration clamp to zero and zero total size produces zero sizeShare`() {
        val rows = listOf(
            storageRow(format = "FLAC", sizeBytes = -500L, durationMs = -1_000L),
            storageRow(format = "MP3", bitRate = 320_000, sizeBytes = 0L, durationMs = 0L)
        )

        val report = LibraryStorageStatsCalculator.calculate(rows)

        assertEquals(2, report.totalTrackCount)
        assertEquals(0L, report.totalSizeBytes)
        assertEquals(0L, report.totalDurationMs)
        assertEquals(0.5f, report.formatBuckets[0].countShare, 1e-5f)
        assertEquals(0f, report.formatBuckets[0].sizeShare, 1e-5f)
        assertEquals(0.5f, report.qualityBuckets[0].countShare, 1e-5f)
        assertEquals(0f, report.qualityBuckets[0].sizeShare, 1e-5f)
    }

    @Test
    fun `saturating addition prevents overflow on huge sizes and durations`() {
        val rows = listOf(
            storageRow(
                format = "FLAC",
                sizeBytes = Long.MAX_VALUE - 10L,
                durationMs = Long.MAX_VALUE
            ),
            storageRow(format = "FLAC", sizeBytes = 100L, durationMs = 100L)
        )

        val report = LibraryStorageStatsCalculator.calculate(rows)

        assertEquals(Long.MAX_VALUE, report.totalSizeBytes)
        assertEquals(Long.MAX_VALUE, report.totalDurationMs)
        assertEquals(Long.MAX_VALUE, report.formatBuckets.single().totalSizeBytes)
        assertEquals(Long.MAX_VALUE, report.qualityBuckets.single().totalSizeBytes)
    }

    private fun storageRow(
        format: String,
        sampleRate: Int = 44_100,
        bitRate: Int = 0,
        bitDepth: Int = 0,
        isHiRes: Boolean = false,
        sizeBytes: Long = 100L,
        durationMs: Long = 180_000L,
        isExcluded: Boolean = false,
        isForceIncluded: Boolean = false
    ): TrackStorageRow = TrackStorageRow(
        format = format,
        sampleRate = sampleRate,
        bitRate = bitRate,
        bitDepth = bitDepth,
        isHiRes = isHiRes,
        sizeBytes = sizeBytes,
        durationMs = durationMs,
        isExcluded = isExcluded,
        isForceIncluded = isForceIncluded
    )
}
