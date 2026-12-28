package app.curetto.player.core.stats

import app.curetto.player.core.model.PlayEventRecord
import app.curetto.player.core.model.RankedAlbumStat
import app.curetto.player.core.model.RankedArtistStat
import app.curetto.player.core.model.RankedTrackStat
import app.curetto.player.core.model.RecapReport
import app.curetto.player.core.model.SemanticKeys
import app.curetto.player.core.model.StatsPeriod
import app.curetto.player.core.model.TrackSummary
import app.curetto.player.core.model.UNKNOWN_ARTIST
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * Pure aggregation of play events into a [RecapReport].
 *
 * Only events flagged as valid plays contribute to any metric: totals, distinct tracks,
 * rankings, the Hi-Res ratio and peak listening hour. Events with `isValidPlay == false` are
 * counted nowhere in the report.
 *
 * Artist rankings credit each valid play once to the lead (first) credited artist. Splitting
 * a multi-artist credit across every name would let a single group or duet play count for the
 * group and each of its members at once, crowding the ranking with the same songs.
 */
object StatsCalculator {
    const val NO_PEAK_HOUR_LABEL: String = "—"

    private const val TOP_TRACKS_LIMIT = 10
    private const val TOP_ARTISTS_LIMIT = 10
    private const val TOP_ALBUMS_LIMIT = 10
    private const val PEAK_WINDOW_HOURS = 3
    private const val HOURS_PER_DAY = 24

    fun calculate(
        period: StatsPeriod,
        events: List<PlayEventRecord>,
        currentTracks: List<TrackSummary>,
        generatedAtMs: Long,
        topTracksLimit: Int = TOP_TRACKS_LIMIT,
        topArtistsLimit: Int = TOP_ARTISTS_LIMIT,
        topAlbumsLimit: Int = TOP_ALBUMS_LIMIT
    ): RecapReport {
        val validEvents = events.filter { it.isValidPlay }
        // Both whole-library indexes are built once per calculation and dropped with it. They used
        // to live in a process-wide single-entry memo, which pinned the latest List<TrackSummary>
        // for the lifetime of the process; a caller that emitted only new events kept re-deriving
        // the same indexes, which a per-calculation build also does, without the retained list.
        val resolution = TrackResolution(currentTracks)
        val libraryAlbumTrackCounts = libraryAlbumTrackCounts(currentTracks)
        val totalValidPlays = validEvents.size
        val hiResPlayRatio = if (totalValidPlays == 0) {
            0f
        } else {
            validEvents.count { it.isHiRes }.toFloat() / totalValidPlays
        }
        return RecapReport(
            period = period,
            generatedAtMs = generatedAtMs,
            totalListenedMs = validEvents.sumOf { it.listenedMs },
            totalValidPlays = totalValidPlays,
            distinctTracksPlayed = validEvents
                .mapTo(HashSet()) { event -> canonicalTrackKey(event, resolution.resolve(event)) }
                .size,
            hiResPlayRatio = hiResPlayRatio,
            peakHourRangeLabel = peakHourLabel(validEvents),
            topTracks = buildTopTracks(validEvents, resolution, topTracksLimit),
            topArtists = buildTopArtists(validEvents, resolution, topArtistsLimit),
            topAlbums = buildTopAlbums(
                validEvents,
                libraryAlbumTrackCounts,
                resolution,
                topAlbumsLimit
            )
        )
    }

    /**
     * Cold flow that recomputes the report whenever either query emits. [nowMs] supplies the
     * report timestamp; tests can inject a fixed clock.
     */
    internal fun observe(
        events: Flow<List<PlayEventRecord>>,
        currentTracks: Flow<List<TrackSummary>>,
        period: StatsPeriod,
        nowMs: () -> Long = { System.currentTimeMillis() },
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Flow<RecapReport> = combine(events, currentTracks) { eventList, trackList ->
        val now = nowMs()
        val scopedEvents = when (period) {
            StatsPeriod.Last7Days,
            StatsPeriod.ThisMonth,
            StatsPeriod.ThisYear -> {
                val liveRange = StatsPeriodRangeCalculator.rangeFor(period, now, zoneId)
                eventList.filter {
                    it.startedAtMs >= liveRange.startMs && it.startedAtMs < liveRange.endMs
                }
            }
            else -> eventList
        }
        calculate(period, scopedEvents, trackList, now)
    }

    private fun trackKey(event: PlayEventRecord): String =
        event.trackFingerprint.ifBlank { event.semanticKey }

    private fun canonicalTrackKey(event: PlayEventRecord, resolved: TrackSummary?): String =
        resolved?.trackFingerprint?.takeIf { it.isNotBlank() } ?: trackKey(event)

    private fun artistNames(artists: List<String>): List<String> = artists.map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .ifEmpty { listOf(UNKNOWN_ARTIST) }

    private fun artistDisplay(artists: List<String>): String =
        artistNames(artists).joinToString(", ")

    private fun artworkUriOf(track: TrackSummary?): String? =
        track?.takeIf { it.hasArtwork && it.contentUri.isNotBlank() }?.contentUri

    private fun buildTopTracks(
        validEvents: List<PlayEventRecord>,
        resolution: TrackResolution,
        limit: Int
    ): List<RankedTrackStat> {
        val aggregates = LinkedHashMap<String, TrackAggregate>()
        for (event in validEvents) {
            val key = canonicalTrackKey(event, resolution.resolve(event))
            val existing = aggregates[key]
            if (existing == null) {
                aggregates[key] = TrackAggregate(
                    latestEvent = event,
                    validPlayCount = 1,
                    totalListenedMs = event.listenedMs
                )
            } else {
                existing.validPlayCount += 1
                existing.totalListenedMs += event.listenedMs
                if (event.startedAtMs >= existing.latestEvent.startedAtMs) {
                    existing.latestEvent = event
                }
            }
        }
        return aggregates.values
            .map { aggregate ->
                val latest = aggregate.latestEvent
                val resolved = resolution.resolve(latest)
                RankedTrackStat(
                    trackFingerprint = latest.trackFingerprint,
                    semanticKey = latest.semanticKey,
                    title = resolved?.title ?: latest.titleSnapshot,
                    artistDisplay = artistDisplay(resolved?.artists ?: latest.artistsSnapshot),
                    albumName = resolved?.albumName ?: latest.albumNameSnapshot,
                    validPlayCount = aggregate.validPlayCount,
                    totalListenedMs = aggregate.totalListenedMs,
                    resolvedTrack = resolved
                )
            }
            .sortedWith(
                compareByDescending<RankedTrackStat> { it.validPlayCount }
                    .thenByDescending { it.totalListenedMs }
                    .thenBy { it.title }
                    .thenBy { it.trackFingerprint }
                    .thenBy { it.semanticKey }
            )
            .take(limit.coerceAtLeast(0))
    }

    private fun buildTopArtists(
        validEvents: List<PlayEventRecord>,
        resolution: TrackResolution,
        limit: Int
    ): List<RankedArtistStat> {
        val aggregates = LinkedHashMap<String, ArtistAggregate>()
        for (event in validEvents) {
            val resolved = resolution.resolve(event)
            val effectiveArtists = if (resolved != null && resolved.artists.isNotEmpty()) {
                resolved.artists
            } else {
                event.artistsSnapshot
            }
            val artist = artistNames(effectiveArtists).first()
            val aggregate = aggregates.getOrPut(artist) {
                ArtistAggregate(
                    latestEvent = event,
                    latestResolvedTrack = resolved
                )
            }
            aggregate.validPlayCount += 1
            aggregate.totalListenedMs += event.listenedMs
            if (event.startedAtMs >= aggregate.latestEvent.startedAtMs) {
                aggregate.latestEvent = event
                aggregate.latestResolvedTrack = resolved
            }
        }
        return aggregates.map { (artistName, aggregate) ->
            RankedArtistStat(
                artistName = artistName,
                validPlayCount = aggregate.validPlayCount,
                totalListenedMs = aggregate.totalListenedMs,
                artworkUri = artworkUriOf(aggregate.latestResolvedTrack)
            )
        }.sortedWith(
            compareByDescending<RankedArtistStat> { it.validPlayCount }
                .thenByDescending { it.totalListenedMs }
                .thenBy { it.artistName }
        ).take(limit.coerceAtLeast(0))
    }

    private fun buildTopAlbums(
        validEvents: List<PlayEventRecord>,
        libraryAlbumTrackCounts: Map<String, Int>,
        resolution: TrackResolution,
        limit: Int
    ): List<RankedAlbumStat> {
        val aggregates = LinkedHashMap<String, AlbumAggregate>()
        for (event in validEvents) {
            val resolved = resolution.resolve(event)
            val albumKey = resolved?.albumKey?.takeIf { it.isNotBlank() }
                ?: event.albumKeySnapshot
            val aggregate = aggregates.getOrPut(albumKey) {
                AlbumAggregate(
                    latestEvent = event,
                    latestResolvedTrack = resolved
                )
            }
            aggregate.validPlayCount += 1
            aggregate.totalListenedMs += event.listenedMs
            aggregate.trackKeys.add(canonicalTrackKey(event, resolved))
            if (event.startedAtMs >= aggregate.latestEvent.startedAtMs) {
                aggregate.latestEvent = event
                aggregate.latestResolvedTrack = resolved
            }
        }
        return aggregates.mapNotNull { (albumKey, aggregate) ->
            val distinctTracksPlayed = aggregate.trackKeys.size
            val libraryTrackCount = libraryAlbumTrackCounts[albumKey] ?: 0
            val singleTrackAlbumExempt = libraryTrackCount == 1
            if (distinctTracksPlayed < 2 && !singleTrackAlbumExempt) {
                return@mapNotNull null
            }
            val latest = aggregate.latestEvent
            val resolved = aggregate.latestResolvedTrack
            val albumArtists = if (resolved != null) {
                resolved.albumArtists.ifEmpty { resolved.artists }
            } else {
                latest.artistsSnapshot
            }
            RankedAlbumStat(
                albumKey = albumKey,
                albumName = resolved?.albumName ?: latest.albumNameSnapshot,
                artistDisplay = artistDisplay(albumArtists),
                distinctTracksPlayed = distinctTracksPlayed,
                validPlayCount = aggregate.validPlayCount,
                totalListenedMs = aggregate.totalListenedMs,
                artworkUri = artworkUriOf(resolved)
            )
        }.sortedWith(
            compareByDescending<RankedAlbumStat> { it.totalListenedMs }
                .thenByDescending { it.validPlayCount }
                .thenBy { it.albumName }
                .thenBy { it.albumKey }
        ).take(limit.coerceAtLeast(0))
    }

    private fun peakHourLabel(validEvents: List<PlayEventRecord>): String {
        val buckets = IntArray(HOURS_PER_DAY)
        var countedEvents = 0
        for (event in validEvents) {
            val hour = event.hourOfDay
            if (hour in 0 until HOURS_PER_DAY) {
                buckets[hour] += 1
                countedEvents += 1
            }
        }
        if (countedEvents == 0) return NO_PEAK_HOUR_LABEL
        var bestStartHour = 0
        var bestCount = 0
        for (startHour in 0 until HOURS_PER_DAY) {
            var windowCount = 0
            for (offset in 0 until PEAK_WINDOW_HOURS) {
                windowCount += buckets[(startHour + offset) % HOURS_PER_DAY]
            }
            if (windowCount > bestCount) {
                bestCount = windowCount
                bestStartHour = startHour
            }
        }
        val endHour = (bestStartHour + PEAK_WINDOW_HOURS) % HOURS_PER_DAY
        return String.format(Locale.ROOT, "%02d:00 - %02d:00", bestStartHour, endHour)
    }

    /**
     * Album grouping of the visible library: an album is exempt from the "at least two distinct
     * tracks played" rule only when the library holds exactly one visible track for it.
     */
    private fun libraryAlbumTrackCounts(tracks: List<TrackSummary>): Map<String, Int> = tracks
        .filterNot { track -> track.isExcluded && !track.isForceIncluded }
        .groupingBy { it.albumKey }
        .eachCount()

    private class TrackResolution(tracks: List<TrackSummary>) {
        private val byFingerprint: Map<String, TrackSummary>
        private val bySemanticKey: Map<String, List<TrackSummary>>
        private val bySemanticBase: Map<String, List<TrackSummary>>

        init {
            val fingerprints = HashMap<String, TrackSummary>()
            val semanticKeys = HashMap<String, MutableList<TrackSummary>>()
            val semanticBases = HashMap<String, MutableList<TrackSummary>>()
            tracks.forEach { track ->
                if (track.trackFingerprint.isNotEmpty()) {
                    fingerprints.putIfAbsent(track.trackFingerprint, track)
                }
                if (track.semanticKey.isNotEmpty()) {
                    semanticKeys.getOrPut(track.semanticKey) { ArrayList() }.add(track)
                    SemanticKeys.baseKey(track.semanticKey)?.let { base ->
                        semanticBases.getOrPut(base) { ArrayList() }.add(track)
                    }
                }
            }
            byFingerprint = fingerprints
            bySemanticKey = semanticKeys
            bySemanticBase = semanticBases
        }

        fun resolve(event: PlayEventRecord): TrackSummary? {
            if (event.trackFingerprint.isNotEmpty()) {
                byFingerprint[event.trackFingerprint]?.let { return it }
            }
            if (event.semanticKey.isEmpty()) return null
            val expectedDurationMs = SemanticKeys.durationMs(event.semanticKey)
            val exact = bySemanticKey[event.semanticKey]
            if (!exact.isNullOrEmpty()) {
                if (expectedDurationMs == null) return exact.first()
                return exact.minByOrNull { abs(it.durationMs - expectedDurationMs) }
            }
            val base = SemanticKeys.baseKey(event.semanticKey) ?: return null
            if (expectedDurationMs == null) return null
            return bySemanticBase[base].orEmpty()
                .filter {
                    abs(it.durationMs - expectedDurationMs) <= SemanticKeys.DURATION_TOLERANCE_MS
                }
                .minByOrNull { abs(it.durationMs - expectedDurationMs) }
        }
    }

    private class TrackAggregate(
        var latestEvent: PlayEventRecord,
        var validPlayCount: Int,
        var totalListenedMs: Long
    )

    private class ArtistAggregate(
        var latestEvent: PlayEventRecord,
        var latestResolvedTrack: TrackSummary?,
        var validPlayCount: Int = 0,
        var totalListenedMs: Long = 0L
    )

    private class AlbumAggregate(
        var latestEvent: PlayEventRecord,
        var latestResolvedTrack: TrackSummary?,
        var validPlayCount: Int = 0,
        var totalListenedMs: Long = 0L,
        val trackKeys: MutableSet<String> = LinkedHashSet()
    )
}
