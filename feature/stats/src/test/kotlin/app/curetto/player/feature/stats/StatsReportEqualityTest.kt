package app.curetto.player.feature.stats

import app.curetto.player.core.model.RecapReport
import app.curetto.player.core.model.StatsPeriod
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsReportEqualityTest {
    private val baseTimeMs = Instant.parse("2026-12-30T02:00:00Z").toEpochMilli()
    private val sameDayLaterMs = Instant.parse("2026-12-30T23:59:00Z").toEpochMilli()
    private val nextDayMs = Instant.parse("2026-12-31T00:01:00Z").toEpochMilli()

    private fun sampleReport(
        period: StatsPeriod = StatsPeriod.Last7Days,
        generatedAtMs: Long = baseTimeMs,
        totalValidPlays: Int = 10
    ) = RecapReport(
        period = period,
        generatedAtMs = generatedAtMs,
        totalListenedMs = 3_600_000L,
        totalValidPlays = totalValidPlays,
        distinctTracksPlayed = 4,
        hiResPlayRatio = 0.5f,
        peakHourRangeLabel = "18:00 - 21:00",
        topTracks = emptyList(),
        topArtists = emptyList(),
        topAlbums = emptyList()
    )

    @Test
    fun `same metrics on same calendar day ignore generatedAtMs`() {
        val first = sampleReport(period = StatsPeriod.Last7Days, generatedAtMs = baseTimeMs)
        val second = sampleReport(period = StatsPeriod.Last7Days, generatedAtMs = sameDayLaterMs)

        assertTrue(first.hasSameDisplayContent(second, ZoneOffset.UTC))
    }

    @Test
    fun `different calendar day invalidates rolling periods but not fixed periods`() {
        val rollingPeriods = listOf(
            StatsPeriod.Last7Days,
            StatsPeriod.ThisMonth,
            StatsPeriod.ThisYear
        )
        rollingPeriods.forEach { period ->
            val dayOne = sampleReport(period = period, generatedAtMs = baseTimeMs)
            val dayTwo = sampleReport(period = period, generatedAtMs = nextDayMs)
            assertFalse(
                "Expected $period to detect calendar day change",
                dayOne.hasSameDisplayContent(dayTwo, ZoneOffset.UTC)
            )
        }

        val allTimeOne = sampleReport(period = StatsPeriod.AllTime, generatedAtMs = baseTimeMs)
        val allTimeTwo = sampleReport(period = StatsPeriod.AllTime, generatedAtMs = nextDayMs)
        assertTrue(allTimeOne.hasSameDisplayContent(allTimeTwo, ZoneOffset.UTC))

        val custom = StatsPeriod.Custom(startMs = 0L, endMs = 1_000L)
        val customOne = sampleReport(period = custom, generatedAtMs = baseTimeMs)
        val customTwo = sampleReport(period = custom, generatedAtMs = nextDayMs)
        assertTrue(customOne.hasSameDisplayContent(customTwo, ZoneOffset.UTC))
    }

    @Test
    fun `changed metric or period is not considered equal`() {
        val base = sampleReport(totalValidPlays = 10)
        val morePlays = sampleReport(totalValidPlays = 11)
        val otherPeriod = sampleReport(period = StatsPeriod.ThisMonth)

        assertFalse(base.hasSameDisplayContent(morePlays, ZoneOffset.UTC))
        assertFalse(base.hasSameDisplayContent(otherPeriod, ZoneOffset.UTC))
    }
}
