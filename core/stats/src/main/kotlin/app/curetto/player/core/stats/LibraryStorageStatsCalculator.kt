package app.curetto.player.core.stats

import app.curetto.player.core.database.dao.TrackStorageRow
import app.curetto.player.core.model.AudioQualityTier
import app.curetto.player.core.model.FormatStatBucket
import app.curetto.player.core.model.LibraryStorageReport
import app.curetto.player.core.model.QualityStatBucket
import java.util.Locale

/** Pure aggregation of track storage rows into a [LibraryStorageReport]. */
object LibraryStorageStatsCalculator {
    private val LOSSLESS_FORMATS = setOf("FLAC", "WAV", "AIFF", "APE", "WV", "ALAC")
    private const val UNKNOWN_FORMAT = "UNKNOWN"
    private const val M4A_LOSSLESS_MIN_BIT_DEPTH = 16
    private const val M4A_LOSSLESS_MIN_BIT_RATE = 500_000
    private const val OPUS_HIGH_QUALITY_MIN_BIT_RATE = 128_000
    private const val HIGH_QUALITY_MIN_BIT_RATE = 256_000

    fun calculate(rows: List<TrackStorageRow>): LibraryStorageReport {
        var totalTrackCount = 0
        var excludedTrackCount = 0
        var totalSizeBytes = 0L
        var totalDurationMs = 0L

        val formatAggregates = LinkedHashMap<String, BucketAccumulator>()
        val qualityAggregates = LinkedHashMap<AudioQualityTier, BucketAccumulator>()

        for (row in rows) {
            if (row.isExcluded && !row.isForceIncluded) {
                excludedTrackCount += 1
                continue
            }

            val sizeBytes = row.sizeBytes.coerceAtLeast(0L)
            val durationMs = row.durationMs.coerceAtLeast(0L)
            val normalizedFormat = row.format.trim().uppercase(Locale.ROOT).ifBlank {
                UNKNOWN_FORMAT
            }
            val tier = classifyQualityTier(row, normalizedFormat)

            totalTrackCount += 1
            totalSizeBytes = saturatingAdd(totalSizeBytes, sizeBytes)
            totalDurationMs = saturatingAdd(totalDurationMs, durationMs)

            val formatBucket = formatAggregates.getOrPut(normalizedFormat) { BucketAccumulator() }
            formatBucket.trackCount += 1
            formatBucket.totalSizeBytes = saturatingAdd(formatBucket.totalSizeBytes, sizeBytes)

            val qualityBucket = qualityAggregates.getOrPut(tier) { BucketAccumulator() }
            qualityBucket.trackCount += 1
            qualityBucket.totalSizeBytes = saturatingAdd(qualityBucket.totalSizeBytes, sizeBytes)
        }

        val formatBuckets = formatAggregates.map { (format, acc) ->
            FormatStatBucket(
                format = format,
                trackCount = acc.trackCount,
                totalSizeBytes = acc.totalSizeBytes,
                countShare = computeShare(acc.trackCount, totalTrackCount),
                sizeShare = computeSizeShare(acc.totalSizeBytes, totalSizeBytes)
            )
        }.sortedWith(
            compareByDescending<FormatStatBucket> { it.trackCount }
                .thenByDescending { it.totalSizeBytes }
                .thenBy { it.format }
        )

        val qualityBuckets = AudioQualityTier.entries.mapNotNull { tier ->
            val acc = qualityAggregates[tier] ?: return@mapNotNull null
            if (acc.trackCount <= 0) return@mapNotNull null
            QualityStatBucket(
                tier = tier,
                trackCount = acc.trackCount,
                totalSizeBytes = acc.totalSizeBytes,
                countShare = computeShare(acc.trackCount, totalTrackCount),
                sizeShare = computeSizeShare(acc.totalSizeBytes, totalSizeBytes)
            )
        }

        return LibraryStorageReport(
            totalTrackCount = totalTrackCount,
            excludedTrackCount = excludedTrackCount,
            totalSizeBytes = totalSizeBytes,
            totalDurationMs = totalDurationMs,
            formatBuckets = formatBuckets,
            qualityBuckets = qualityBuckets
        )
    }

    internal fun classifyQualityTier(
        row: TrackStorageRow,
        normalizedFormat: String
    ): AudioQualityTier = when {
        row.isHiRes || normalizedFormat == "DSF" -> AudioQualityTier.HI_RES
        normalizedFormat in LOSSLESS_FORMATS -> AudioQualityTier.LOSSLESS
        normalizedFormat == "M4A" &&
            (
                row.bitDepth >= M4A_LOSSLESS_MIN_BIT_DEPTH ||
                    row.bitRate >= M4A_LOSSLESS_MIN_BIT_RATE
                ) -> AudioQualityTier.LOSSLESS
        (normalizedFormat == "OPUS" && row.bitRate >= OPUS_HIGH_QUALITY_MIN_BIT_RATE) ||
            row.bitRate >= HIGH_QUALITY_MIN_BIT_RATE -> AudioQualityTier.HIGH_QUALITY
        row.bitRate > 0 -> AudioQualityTier.STANDARD
        else -> AudioQualityTier.UNKNOWN
    }

    private fun computeShare(count: Int, total: Int): Float =
        if (total <= 0) 0f else count.toFloat() / total

    private fun computeSizeShare(bytes: Long, totalBytes: Long): Float =
        if (totalBytes <= 0L) 0f else bytes.toFloat() / totalBytes

    private fun saturatingAdd(a: Long, b: Long): Long {
        val sum = a + b
        return if (b > 0L && sum < a) Long.MAX_VALUE else sum
    }

    private class BucketAccumulator(var trackCount: Int = 0, var totalSizeBytes: Long = 0L)
}
