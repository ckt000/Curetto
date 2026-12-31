package app.curetto.player.core.stats

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import app.curetto.player.core.database.dao.PlayEventDao
import app.curetto.player.core.database.dao.TrackDao
import app.curetto.player.core.database.toEntity
import app.curetto.player.core.database.toRecord
import app.curetto.player.core.database.toSummary
import app.curetto.player.core.model.LibraryStorageReport
import app.curetto.player.core.model.PlayEventRecord
import app.curetto.player.core.model.RecapReport
import app.curetto.player.core.model.StatsPeriod
import app.curetto.player.core.model.StatsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Coalesces bursts of play-event table invalidations after the immediate initial emission. */
private const val PLAY_EVENT_DEBOUNCE_MS = 300L

/**
 * Lower-bound margin subtracted from calendar-period SQL queries so westward timezone shifts or
 * clock adjustments never drop boundary events before the live filter runs.
 */
private const val TIMEZONE_QUERY_BUFFER_MS = 26L * 60L * 60L * 1000L

/**
 * Room-backed statistics repository. Play-event writes are idempotent on `eventUuid` because
 * [PlayEventDao.upsertByUuid] updates an existing row when the UUID already exists.
 */
@Singleton
class StatsRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playEventDao: PlayEventDao,
    private val trackDao: TrackDao
) : StatsRepository {
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeRecapReport(period: StatsPeriod): Flow<RecapReport> {
        val tracks = trackDao.observeAllTrackProjections()
            .map { projections -> projections.map { projection -> projection.toSummary() } }
            .distinctUntilChanged()
        return observeTimeChanges()
            .flatMapLatest {
                val nowMs = System.currentTimeMillis()
                val zoneId = ZoneId.systemDefault()
                val rawEvents = when (period) {
                    StatsPeriod.AllTime -> playEventDao.observeAllValidStats()
                    StatsPeriod.Last7Days,
                    StatsPeriod.ThisMonth,
                    StatsPeriod.ThisYear -> {
                        val initialRange = StatsPeriodRangeCalculator.rangeFor(
                            period = period,
                            nowMs = nowMs,
                            zoneId = zoneId
                        )
                        val bufferedStartMs = saturatedSubtract(
                            initialRange.startMs,
                            TIMEZONE_QUERY_BUFFER_MS
                        )
                        playEventDao.observeValidStatsFrom(bufferedStartMs)
                    }
                    is StatsPeriod.Custom -> {
                        val range = StatsPeriodRangeCalculator.rangeFor(
                            period = period,
                            nowMs = nowMs,
                            zoneId = zoneId
                        )
                        playEventDao.observeValidStatsBetween(range.startMs, range.endMs)
                    }
                }
                val events = rawEvents
                    .debounceAfterFirst(PLAY_EVENT_DEBOUNCE_MS)
                    .map { projections ->
                        val artistsCache = HashMap<String, List<String>>()
                        projections.map { projection -> projection.toRecord(artistsCache) }
                    }
                    .distinctUntilChanged()
                StatsCalculator.observe(
                    events = events,
                    currentTracks = tracks,
                    period = period,
                    nowMs = { System.currentTimeMillis() },
                    zoneIdProvider = { ZoneId.systemDefault() }
                )
            }
            .flowOn(Dispatchers.Default)
    }

    override fun observeLibraryStorageReport(): Flow<LibraryStorageReport> =
        trackDao.observeStorageRows()
            .map { rows -> LibraryStorageStatsCalculator.calculate(rows) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    override suspend fun recordPlayEvent(event: PlayEventRecord) {
        playEventDao.upsertByUuid(event.toEntity())
    }

    private fun observeTimeChanges(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }
        context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        trySend(Unit)
        awaitClose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
                // Receiver may already be unregistered.
            }
        }
    }

    @OptIn(FlowPreview::class)
    private fun <T> Flow<T>.debounceAfterFirst(timeoutMs: Long): Flow<T> = flow {
        var isFirst = true
        emitAll(
            this@debounceAfterFirst.debounce {
                if (isFirst) {
                    isFirst = false
                    0L
                } else {
                    timeoutMs
                }
            }
        )
    }

    private fun saturatedSubtract(value: Long, delta: Long): Long {
        val result = value - delta
        return if (delta > 0L && result > value) Long.MIN_VALUE else result
    }
}
