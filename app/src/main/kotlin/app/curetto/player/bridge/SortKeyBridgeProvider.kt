package app.curetto.player.bridge

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.util.Base64
import androidx.room3.withReadTransaction
import app.curetto.player.BuildConfig
import app.curetto.player.addon.AddonSignatureVerifier
import app.curetto.player.core.database.CurettoDatabase
import app.curetto.player.core.database.dao.PlayEventDao
import app.curetto.player.core.database.dao.TrackDao
import app.curetto.player.core.database.dao.TrackSortKeyBridgeRow
import app.curetto.player.core.database.dao.TrackSortKeyDao
import app.curetto.player.core.database.entity.TrackSortKeyEntity
import app.curetto.player.core.database.parseTrackSearchQuery
import app.curetto.player.core.database.toRecord
import app.curetto.player.core.database.toSummary
import app.curetto.player.core.model.JapaneseSortText
import app.curetto.player.core.model.PlayEventRecord
import app.curetto.player.core.model.StatsPeriod
import app.curetto.player.core.stats.StatsCalculator
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.nio.charset.StandardCharsets
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Signature-protected ContentProvider used by Curetto Bridge and trusted companion add-ons to
 * read tracks that still need an AI/manual sort key and to write sort keys back.
 *
 * Hilt entry points are resolved lazily inside [call] on purpose: a ContentProvider's
 * `onCreate()` runs before `Application.onCreate()`, so Hilt's SingletonComponent is not ready
 * yet at that point.
 *
 * `call()` must answer synchronously, so the Binder thread only validates the caller and then
 * parks on a latch. Every suspending query and write runs on [workScope]; the deadline bounds how
 * long the caller waits, never how long the database work may run.
 */
class SortKeyBridgeProvider : ContentProvider() {
    private val workScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val concurrencyPermits = Semaphore(MAX_CONCURRENT_CALLS)

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val appContext = context?.applicationContext ?: return null
        val callerUid = Binder.getCallingUid()
        if (!AddonSignatureVerifier(appContext).isTrustedCaller(callerUid)) {
            throw SecurityException("Caller is not signed with the Curetto host certificate")
        }
        val entryPoint = EntryPointAccessors.fromApplication(
            appContext,
            BridgeEntryPoint::class.java
        )
        return when (method) {
            METHOD_PING -> runBounded(
                timeoutMs = IPC_CALL_TIMEOUT_MS,
                cancelOnTimeout = true,
                fallback = { Bundle().apply { putBoolean(KEY_OK, false) } }
            ) {
                try {
                    Bundle().apply {
                        putBoolean(KEY_OK, true)
                        putString(KEY_APP_VERSION, BuildConfig.VERSION_NAME)
                        putInt(
                            KEY_MISSING_COUNT,
                            entryPoint.trackDao().countMissingVisibleSortKeys()
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Bundle().apply { putBoolean(KEY_OK, false) }
                }
            }
            METHOD_GET_MISSING_SORT_KEYS -> runBounded(
                timeoutMs = IPC_CALL_TIMEOUT_MS,
                cancelOnTimeout = true,
                fallback = { resultBundle(missingErrorJson("Request timed out")) }
            ) {
                resultBundle(getMissingSortKeys(entryPoint, extras))
            }
            METHOD_SEARCH_TRACKS -> runBounded(
                timeoutMs = IPC_CALL_TIMEOUT_MS,
                cancelOnTimeout = true,
                fallback = { resultBundle(errorJson("Request timed out")) }
            ) {
                resultBundle(searchTracks(entryPoint, extras))
            }
            METHOD_UPSERT_SORT_KEYS -> runBounded(
                timeoutMs = IPC_CALL_TIMEOUT_MS,
                cancelOnTimeout = false,
                fallback = { resultBundle(upsertErrorJson("Request timed out")) }
            ) {
                resultBundle(upsertSortKeys(entryPoint, arg))
            }
            METHOD_GET_PLAYBACK_STATS -> runBounded(
                timeoutMs = STATS_CALL_TIMEOUT_MS,
                cancelOnTimeout = true,
                fallback = { resultBundle(errorJson("Request timed out")) }
            ) {
                resultBundle(getPlaybackStats(entryPoint, extras))
            }
            else -> null
        }
    }

    private fun <T : Any> runBounded(
        timeoutMs: Long,
        cancelOnTimeout: Boolean,
        fallback: () -> T,
        block: suspend () -> T
    ): T {
        if (!concurrencyPermits.tryAcquire()) {
            return fallback()
        }
        val outcome = AtomicReference<BoundedOutcome<T>?>(null)
        val finished = CountDownLatch(1)
        val job = try {
            workScope.launch {
                try {
                    outcome.set(BoundedOutcome(value = block()))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    // Captured rather than rethrown: an unhandled exception would reach the scope's
                    // default handler. The caller rethrows it on the Binder thread instead.
                    outcome.set(BoundedOutcome(error = error))
                }
            }
        } catch (error: Throwable) {
            concurrencyPermits.release()
            throw error
        }
        job.invokeOnCompletion {
            concurrencyPermits.release()
            finished.countDown()
        }
        val completed = try {
            finished.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            if (cancelOnTimeout) job.cancel()
            return fallback()
        }
        if (!completed) {
            if (cancelOnTimeout) {
                job.cancel()
            }
            return fallback()
        }
        val result = outcome.get() ?: return fallback()
        val error = result.error
        if (error != null) throw error
        return result.value ?: fallback()
    }

    private class BoundedOutcome<T : Any>(val value: T? = null, val error: Throwable? = null)

    private suspend fun getMissingSortKeys(entryPoint: BridgeEntryPoint, extras: Bundle?): String =
        try {
            val requestedLimit = extras?.getInt(EXTRA_LIMIT, DEFAULT_LIMIT) ?: DEFAULT_LIMIT
            val limit = requestedLimit.coerceIn(1, MAX_LIMIT)
            val offset = (extras?.getInt(EXTRA_OFFSET, 0) ?: 0).coerceAtLeast(0)
            val rawCursor = extras?.getString(EXTRA_CURSOR)?.trim()?.takeIf { it.isNotEmpty() }
            if (rawCursor != null && offset > 0) {
                return missingErrorJson("Provide either cursor or offset, not both")
            }
            val cursor = if (rawCursor != null) {
                decodeCursor(rawCursor) ?: return missingErrorJson("Invalid pagination cursor")
            } else {
                null
            }
            val includeAlreadySorted =
                extras?.getBoolean(EXTRA_INCLUDE_ALREADY_SORTED, false) ?: false
            val includeExcluded =
                extras?.getBoolean(EXTRA_INCLUDE_EXCLUDED, false) ?: false
            val fetchLimit = limit + 1
            val trackDao = entryPoint.trackDao()
            val snapshot = entryPoint.database().withReadTransaction {
                val totalMissing = if (includeExcluded) {
                    trackDao.countMissingSortKeys()
                } else {
                    trackDao.countMissingVisibleSortKeys()
                }
                val fetched = if (cursor != null) {
                    when {
                        includeAlreadySorted && includeExcluded ->
                            trackDao.getAllTracksAfter(cursor.title, cursor.fileId, fetchLimit)
                        includeAlreadySorted ->
                            trackDao.getVisibleTracksAfter(cursor.title, cursor.fileId, fetchLimit)
                        includeExcluded ->
                            trackDao.getMissingSortKeyTracksAfter(
                                cursor.title,
                                cursor.fileId,
                                fetchLimit
                            )
                        else ->
                            trackDao.getMissingVisibleSortKeyTracksAfter(
                                cursor.title,
                                cursor.fileId,
                                fetchLimit
                            )
                    }
                } else {
                    when {
                        includeAlreadySorted && includeExcluded ->
                            trackDao.getAllTracksPaged(fetchLimit, offset)
                        includeAlreadySorted -> trackDao.getVisibleTracksPaged(fetchLimit, offset)
                        includeExcluded -> trackDao.getMissingSortKeyTracks(fetchLimit, offset)
                        else -> trackDao.getMissingVisibleSortKeyTracks(fetchLimit, offset)
                    }
                }
                val totalCount = when {
                    includeAlreadySorted && includeExcluded -> trackDao.countAllTracks()
                    includeAlreadySorted -> trackDao.countVisibleTracks()
                    else -> totalMissing
                }
                MissingSortKeysSnapshot(totalMissing, totalCount, fetched)
            }
            val hasMore = snapshot.tracks.size > limit
            val page = if (hasMore) snapshot.tracks.take(limit) else snapshot.tracks
            val nextCursor = if (hasMore) {
                page.lastOrNull()?.let { encodeCursor(it.title, it.fileId) }
            } else {
                null
            }
            buildJsonObject {
                put("totalMissing", snapshot.totalMissing)
                put("totalCount", snapshot.totalCount)
                put("hasMore", hasMore)
                put("nextCursor", nextCursor?.let { JsonPrimitive(it) } ?: JsonNull)
                put("items", JsonArray(page.map { trackItemJson(it) }))
            }.toString()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            missingErrorJson(e.message ?: "Failed to load sort keys")
        }

    private suspend fun searchTracks(entryPoint: BridgeEntryPoint, extras: Bundle?): String = try {
        val rawQuery = extras?.getString(EXTRA_QUERY).orEmpty()
        if (rawQuery.length > MAX_QUERY_LENGTH) {
            errorJson("Query exceeds maximum length of $MAX_QUERY_LENGTH characters")
        } else {
            val requestedLimit = extras?.getInt(EXTRA_LIMIT, SEARCH_LIMIT) ?: SEARCH_LIMIT
            val limit = requestedLimit.coerceIn(1, MAX_LIMIT)
            val includeExcluded = extras?.getBoolean(EXTRA_INCLUDE_EXCLUDED, false) ?: false
            val parsed = parseTrackSearchQuery(rawQuery)
            val tracks = entryPoint.trackDao().searchTracks(
                query = parsed,
                includeExcluded = includeExcluded,
                limit = limit
            )
            JsonArray(tracks.map { trackItemJson(it) }).toString()
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        errorJson(e.message ?: "Failed to search tracks")
    }

    private suspend fun upsertSortKeys(entryPoint: BridgeEntryPoint, arg: String?): String {
        if (arg != null && arg.length > MAX_UPSERT_PAYLOAD_CHARS) {
            return upsertErrorJson(
                "Payload exceeds maximum length of $MAX_UPSERT_PAYLOAD_CHARS characters"
            )
        }
        val parsed = if (arg.isNullOrBlank()) {
            JsonArray(emptyList())
        } else {
            try {
                Json.parseToJsonElement(arg) as? JsonArray
                    ?: return upsertErrorJson("Expected JSON array payload")
            } catch (e: SerializationException) {
                return upsertErrorJson("Malformed JSON payload")
            } catch (e: IllegalArgumentException) {
                return upsertErrorJson("Invalid JSON payload")
            }
        }
        if (parsed.size > MAX_LIMIT) {
            return upsertErrorJson("Payload exceeds maximum batch size of $MAX_LIMIT")
        }
        val now = System.currentTimeMillis()
        val entries = try {
            parsed.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val fingerprint = obj.optionalString("trackFingerprint", MAX_FIELD_LENGTH)
                    ?.trim()
                    .orEmpty()
                if (fingerprint.isEmpty()) return@mapNotNull null
                val semanticKey = obj.optionalString("semanticKey", MAX_FIELD_LENGTH)
                    ?.trim()
                    .orEmpty()
                val titleSortKey = obj.optionalString("titleSortKey", MAX_FIELD_LENGTH)
                val artistSortKey = obj.optionalString("artistSortKey", MAX_FIELD_LENGTH)
                TrackSortKeyEntity(
                    trackFingerprint = fingerprint,
                    semanticKey = semanticKey,
                    titleSortKey = JapaneseSortText.normalizeReadingKey(titleSortKey),
                    artistSortKey = JapaneseSortText.normalizeReadingKey(artistSortKey),
                    updatedAtMs = now
                )
            }
        } catch (e: IllegalArgumentException) {
            return upsertErrorJson(e.message ?: "Invalid sort key field")
        }
        return try {
            val result = entryPoint.trackSortKeyDao().upsertAndSyncTracks(entries)
            buildJsonObject {
                put("updatedCount", result.updatedCount)
                put("notFoundCount", result.notFoundCount)
            }.toString()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            upsertErrorJson(e.message ?: "Failed to update sort keys")
        }
    }

    private suspend fun getPlaybackStats(entryPoint: BridgeEntryPoint, extras: Bundle?): String {
        val zoneId = ZoneId.systemDefault()
        return try {
            val range = resolveStatsRange(extras, zoneId)
            val requestedTopLimit = extras?.getInt(EXTRA_TOP_LIMIT, DEFAULT_TOP_LIMIT)
                ?: DEFAULT_TOP_LIMIT
            val topLimit = requestedTopLimit.coerceIn(1, MAX_TOP_LIMIT)
            val includeDaily = extras?.getBoolean(EXTRA_INCLUDE_DAILY, false) ?: false
            if (includeDaily &&
                ChronoUnit.DAYS.between(range.startDate, range.endDate) > MAX_DAILY_SPAN_DAYS
            ) {
                return errorJson("Daily stats range exceeds maximum of 5 years")
            }
            val artistsCache = HashMap<String, List<String>>()
            val events: List<PlayEventRecord> = entryPoint.playEventDao()
                .getValidStatsBetween(range.startMs, range.endMsExclusive)
                .map { projection -> projection.toRecord(artistsCache) }
            val currentTracks = entryPoint.trackDao().getAllTrackProjections()
                .map { projection -> projection.toSummary() }
            val report = StatsCalculator.calculate(
                period = StatsPeriod.Custom(range.startMs, range.endMsInclusive),
                events = events,
                currentTracks = currentTracks,
                generatedAtMs = System.currentTimeMillis(),
                topTracksLimit = topLimit,
                topArtistsLimit = topLimit,
                topAlbumsLimit = topLimit
            )
            val topTracks = buildJsonArray {
                report.topTracks.forEach { stat ->
                    add(
                        buildJsonObject {
                            put("trackFingerprint", stat.trackFingerprint)
                            put("semanticKey", stat.semanticKey)
                            put("title", stat.title)
                            put("artistDisplay", stat.artistDisplay)
                            put("albumName", stat.albumName)
                            put("validPlayCount", stat.validPlayCount)
                            put("totalListenedMs", stat.totalListenedMs)
                        }
                    )
                }
            }
            val topArtists = buildJsonArray {
                report.topArtists.forEach { stat ->
                    add(
                        buildJsonObject {
                            put("artistName", stat.artistName)
                            put("validPlayCount", stat.validPlayCount)
                            put("totalListenedMs", stat.totalListenedMs)
                        }
                    )
                }
            }
            val topAlbums = buildJsonArray {
                report.topAlbums.forEach { stat ->
                    add(
                        buildJsonObject {
                            put("albumKey", stat.albumKey)
                            put("albumName", stat.albumName)
                            put("artistDisplay", stat.artistDisplay)
                            put("distinctTracksPlayed", stat.distinctTracksPlayed)
                            put("validPlayCount", stat.validPlayCount)
                            put("totalListenedMs", stat.totalListenedMs)
                        }
                    )
                }
            }
            buildJsonObject {
                put("startMs", range.startMs)
                put("endMs", range.endMsInclusive)
                put("startDate", range.startDate.toString())
                put("endDate", range.endDate.toString())
                put("timeZone", zoneId.id)
                put("generatedAtMs", report.generatedAtMs)
                put("totalListenedMs", report.totalListenedMs)
                put("totalValidPlays", report.totalValidPlays)
                put("distinctTracksPlayed", report.distinctTracksPlayed)
                put("hiResPlayRatio", report.hiResPlayRatio)
                put("peakHourRangeLabel", report.peakHourRangeLabel)
                put("topTracks", topTracks)
                put("topArtists", topArtists)
                put("topAlbums", topAlbums)
                if (includeDaily) {
                    put("daily", dailyStatsJson(events, zoneId))
                }
            }.toString()
        } catch (e: DateTimeParseException) {
            errorJson("Invalid date format: ${e.message ?: "expected YYYY-MM-DD"}")
        } catch (e: DateTimeException) {
            errorJson("Invalid date range: ${e.message ?: "out of range"}")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: IllegalArgumentException) {
            errorJson(e.message ?: "Invalid time range")
        } catch (e: Exception) {
            errorJson(e.message ?: "Failed to compute playback stats")
        }
    }

    private fun resolveStatsRange(extras: Bundle?, zoneId: ZoneId): PlaybackStatsRange {
        val startDateText = extras?.getString(EXTRA_START_DATE)
        val endDateText = extras?.getString(EXTRA_END_DATE)
        if (startDateText != null || endDateText != null) {
            if (startDateText == null || endDateText == null) {
                throw IllegalArgumentException("Both startDate and endDate are required")
            }
            val startDate = LocalDate.parse(startDateText)
            val endDate = LocalDate.parse(endDateText)
            if (startDate.isAfter(endDate)) {
                throw IllegalArgumentException("startDate must not be after endDate")
            }
            val startMs = startDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val endMsExclusive = endDate.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            return PlaybackStatsRange(
                startMs = startMs,
                endMsInclusive = endMsExclusive - 1L,
                endMsExclusive = endMsExclusive,
                startDate = startDate,
                endDate = endDate
            )
        }
        val hasStartMs = extras?.containsKey(EXTRA_START_MS) == true
        val hasEndMs = extras?.containsKey(EXTRA_END_MS) == true
        if (!hasStartMs && !hasEndMs) {
            throw IllegalArgumentException("Requires startDate/endDate or startMs/endMs")
        }
        if (!hasStartMs || !hasEndMs) {
            throw IllegalArgumentException("Both startMs and endMs are required")
        }
        val startMs = extras.requireLongExtra(EXTRA_START_MS)
        val endMs = extras.requireLongExtra(EXTRA_END_MS)
        if (startMs > endMs) {
            throw IllegalArgumentException("startMs must not be greater than endMs")
        }
        val endMsExclusive = if (endMs == Long.MAX_VALUE) Long.MAX_VALUE else endMs + 1L
        return PlaybackStatsRange(
            startMs = startMs,
            endMsInclusive = endMs,
            endMsExclusive = endMsExclusive,
            startDate = Instant.ofEpochMilli(startMs).atZone(zoneId).toLocalDate(),
            endDate = Instant.ofEpochMilli(endMs).atZone(zoneId).toLocalDate()
        )
    }

    private fun dailyStatsJson(events: List<PlayEventRecord>, zoneId: ZoneId): JsonArray {
        val daily = HashMap<LocalDate, DailyPlayAggregate>()
        for (event in events) {
            if (!event.isValidPlay) continue
            val date = Instant.ofEpochMilli(event.startedAtMs).atZone(zoneId).toLocalDate()
            val aggregate = daily.getOrPut(date) { DailyPlayAggregate() }
            aggregate.validPlayCount += 1
            aggregate.totalListenedMs += event.listenedMs
        }
        val sortedEntries = daily.entries.sortedBy { entry -> entry.key.toEpochDay() }
        return buildJsonArray {
            sortedEntries.forEach { (date, aggregate) ->
                add(
                    buildJsonObject {
                        put("date", date.toString())
                        put("validPlayCount", aggregate.validPlayCount)
                        put("totalListenedMs", aggregate.totalListenedMs)
                    }
                )
            }
        }
    }

    private fun errorJson(message: String): String = buildJsonObject {
        put("error", message)
    }.toString()

    private fun encodeCursor(title: String, fileId: Long): String {
        val payload = buildJsonObject {
            put("t", title)
            put("f", fileId)
        }.toString().toByteArray(StandardCharsets.UTF_8)
        return Base64.encodeToString(
            payload,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    private fun decodeCursor(raw: String): SortKeyCursor? {
        if (raw.length > MAX_CURSOR_LENGTH) return null
        return try {
            val decoded = Base64.decode(
                raw,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            val text = String(decoded, StandardCharsets.UTF_8)
            val obj = Json.parseToJsonElement(text) as? JsonObject ?: return null
            val titleElement = obj["t"] as? JsonPrimitive ?: return null
            if (!titleElement.isString) return null
            val fileIdElement = obj["f"] as? JsonPrimitive ?: return null
            if (fileIdElement.isString) return null
            val fileId = fileIdElement.longOrNull ?: return null
            if (fileId < 0L) return null
            SortKeyCursor(title = titleElement.content, fileId = fileId)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SerializationException) {
            null
        }
    }

    private fun missingErrorJson(message: String): String = buildJsonObject {
        put("totalMissing", 0)
        put("totalCount", 0)
        put("hasMore", false)
        put("nextCursor", JsonNull)
        put("items", JsonArray(emptyList()))
        put("error", message)
    }.toString()

    private fun upsertErrorJson(message: String): String = buildJsonObject {
        put("updatedCount", 0)
        put("notFoundCount", 0)
        put("error", message)
    }.toString()

    private fun trackItemJson(track: TrackSortKeyBridgeRow): JsonObject = buildJsonObject {
        put("trackFingerprint", track.trackFingerprint)
        put("semanticKey", track.semanticKey)
        put("title", track.title)
        put("artists", JsonArray(track.artists.map { JsonPrimitive(it) }))
        put("album", track.albumName)
        put("currentSortKey", track.sortKey?.let { JsonPrimitive(it) } ?: JsonNull)
        put("fileName", track.fileName)
        put("currentArtistSortKey", track.artistSortKey?.let { JsonPrimitive(it) } ?: JsonNull)
        put("isExcluded", track.isExcluded)
    }

    private fun resultBundle(json: String): Bundle = Bundle().apply {
        putString(RESULT_KEY, json)
    }

    private fun Bundle.requireLongExtra(key: String): Long {
        if (!containsKey(key)) {
            throw IllegalArgumentException("$key must be a Long epoch millisecond value")
        }
        val first = getLong(key, 0L)
        val second = getLong(key, 1L)
        if (first != second) {
            throw IllegalArgumentException("$key must be a Long epoch millisecond value")
        }
        return first
    }

    private fun JsonObject.optionalString(key: String, maxLength: Int): String? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        val primitive = element as? JsonPrimitive
            ?: throw IllegalArgumentException("$key must be a string")
        if (!primitive.isString) {
            throw IllegalArgumentException("$key must be a string")
        }
        val value = primitive.content
        if (value.length > maxLength) {
            throw IllegalArgumentException("$key exceeds maximum length of $maxLength characters")
        }
        return value
    }

    private data class SortKeyCursor(val title: String, val fileId: Long)

    private class MissingSortKeysSnapshot(
        val totalMissing: Int,
        val totalCount: Int,
        val tracks: List<TrackSortKeyBridgeRow>
    )

    private data class PlaybackStatsRange(
        val startMs: Long,
        val endMsInclusive: Long,
        val endMsExclusive: Long,
        val startDate: LocalDate,
        val endDate: LocalDate
    )

    private class DailyPlayAggregate(var validPlayCount: Int = 0, var totalListenedMs: Long = 0L)

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    companion object {
        const val AUTHORITY = "app.curetto.player.sortkey"
        const val RESULT_KEY = "result"
        const val METHOD_PING = "ping"
        const val METHOD_GET_MISSING_SORT_KEYS = "get_missing_sort_keys"
        const val METHOD_SEARCH_TRACKS = "search_tracks"
        const val METHOD_UPSERT_SORT_KEYS = "upsert_sort_keys"
        const val METHOD_GET_PLAYBACK_STATS = "get_playback_stats"
        const val EXTRA_LIMIT = "limit"
        const val EXTRA_OFFSET = "offset"
        const val EXTRA_CURSOR = "cursor"
        const val EXTRA_INCLUDE_ALREADY_SORTED = "includeAlreadySorted"
        const val EXTRA_INCLUDE_EXCLUDED = "includeExcluded"
        const val EXTRA_QUERY = "query"
        const val EXTRA_START_DATE = "startDate"
        const val EXTRA_END_DATE = "endDate"
        const val EXTRA_START_MS = "startMs"
        const val EXTRA_END_MS = "endMs"
        const val EXTRA_TOP_LIMIT = "topLimit"
        const val EXTRA_INCLUDE_DAILY = "includeDaily"
        private const val KEY_OK = "ok"
        private const val KEY_APP_VERSION = "appVersion"
        private const val KEY_MISSING_COUNT = "missingCount"
        private const val DEFAULT_LIMIT = 50
        private const val MAX_LIMIT = 200
        private const val SEARCH_LIMIT = 30
        private const val DEFAULT_TOP_LIMIT = 10
        private const val MAX_TOP_LIMIT = 50
        private const val IPC_CALL_TIMEOUT_MS = 10_000L
        private const val STATS_CALL_TIMEOUT_MS = 20_000L
        private const val MAX_CONCURRENT_CALLS = 4
        private const val MAX_UPSERT_PAYLOAD_CHARS = 256_000
        private const val MAX_FIELD_LENGTH = 512
        private const val MAX_QUERY_LENGTH = 200
        private const val MAX_CURSOR_LENGTH = 2048
        private const val MAX_DAILY_SPAN_DAYS = 365L * 5L + 2L
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BridgeEntryPoint {
    fun database(): CurettoDatabase

    fun trackDao(): TrackDao

    fun trackSortKeyDao(): TrackSortKeyDao

    fun playEventDao(): PlayEventDao
}
