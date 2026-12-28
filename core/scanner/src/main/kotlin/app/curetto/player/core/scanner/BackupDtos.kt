package app.curetto.player.core.scanner

import app.curetto.player.core.database.entity.PlayEventEntity
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.io.Writer
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream

internal const val BACKUP_FORMAT = "curetto-backup-v1.json"
internal const val BACKUP_SCHEMA_VERSION = 1

private const val MAX_META_VALUE_CHARS = 1 shl 16
private const val MAX_PLAY_EVENT_VALUE_CHARS = 1 shl 20
private const val MAX_COLLECTION_VALUE_CHARS = 1 shl 25
private const val MAX_PLAYLISTS = 10_000
private const val MAX_PLAYLIST_ENTRIES = 100_000
private const val MAX_FILTER_RULES = 10_000
private const val MAX_TRACK_OVERRIDES = 500_000
private const val MAX_TRACK_SORT_KEYS = 500_000
private const val VALUE_TOO_LARGE = "Backup value exceeds the supported maximum size"

/** Hard ceiling on the play events one restore may accept. */
internal const val MAX_IMPORT_PLAY_EVENTS = 2_000_000

/**
 * The one JSON configuration used for both export and import.
 *
 * `ignoreUnknownKeys` keeps forward compatibility with documents written by a newer app, and
 * `coerceInputValues` makes an explicit `null` for a member that has a default fall back to that
 * default, which is what legacy documents carrying `"meta": null` or null collections rely on.
 */
internal fun backupJson(): Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
}

private fun requireCollectionSize(size: Int, max: Int, name: String) {
    if (size > max) throw IOException("Backup $name exceed the supported maximum of $max")
}

@Serializable
internal data class BackupFileDto(
    val meta: BackupMetaDto = BackupMetaDto(),
    val playEvents: List<BackupPlayEventDto> = emptyList(),
    val playlists: List<BackupPlaylistDto> = emptyList(),
    val filterRules: List<BackupFilterRuleDto> = emptyList(),
    val trackOverrides: List<BackupTrackOverrideDto> = emptyList(),
    val trackSortKeys: List<BackupTrackSortKeyDto> = emptyList(),
    val userPreferences: BackupUserPreferencesDto? = null
)

@Serializable
internal data class BackupMetaDto(
    val format: String = BACKUP_FORMAT,
    val schemaVersion: Int = BACKUP_SCHEMA_VERSION,
    val appVersion: String = "",
    val exportedAtMs: Long = 0L
)

@Serializable
internal data class BackupPlayEventDto(
    val eventUuid: String,
    val trackFingerprint: String = "",
    val semanticKey: String = "",
    val titleSnapshot: String = "",
    val albumKeySnapshot: String = "",
    val albumNameSnapshot: String = "",
    val artistsSnapshot: List<String> = emptyList(),
    val startedAtMs: Long = 0L,
    val hourOfDay: Int = 0,
    val listenedMs: Long = 0L,
    val trackDurationMs: Long = 0L,
    val isValidPlay: Boolean = true,
    val isHiRes: Boolean = false,
    val isManualSelection: Boolean = false,
    val endReason: String = "UNKNOWN"
)

@Serializable
internal data class BackupPlaylistDto(
    val playlistUuid: String,
    val name: String = "",
    val updatedAtMs: Long = 0L,
    val entries: List<BackupPlaylistEntryDto> = emptyList()
)

@Serializable
internal data class BackupPlaylistEntryDto(
    val position: Int = 0,
    val trackFingerprint: String = "",
    val semanticKey: String = "",
    val titleSnapshot: String = "",
    val artistSnapshot: String = ""
)

@Serializable
internal data class BackupFilterRuleDto(
    val name: String = "",
    val pattern: String = "",
    val matchType: String = "CONTAINS_IGNORE_CASE",
    val targetField: String = "TITLE_OR_FILENAME",
    val maxDurationSec: Int? = null,
    val isEnabled: Boolean = true,
    val isPreset: Boolean = false
)

@Serializable
internal data class BackupTrackOverrideDto(
    val trackFingerprint: String,
    val isForceIncluded: Boolean
)

@Serializable
internal data class BackupTrackSortKeyDto(
    val trackFingerprint: String,
    val semanticKey: String = "",
    val titleSortKey: String? = null,
    val artistSortKey: String? = null,
    val updatedAtMs: Long = 0L
)

@Serializable
internal data class BackupUserPreferencesDto(
    val whitelistPaths: List<String> = listOf("Music/sync/"),
    val audioOffloading: Boolean = true,
    val artworkColorMode: String = "VIBRANT_FIRST",
    val gridDensity: String = "STANDARD",
    val pinyinFallbackForHan: Boolean = false,
    val trackSortField: String = "TITLE",
    val trackSortDirection: String = "ASCENDING",
    val albumSortField: String = "TITLE",
    val albumSortDirection: String = "ASCENDING",
    val artistSortField: String = "NAME",
    val artistSortDirection: String = "ASCENDING",
    val playlistSortField: String = "NAME",
    val playlistSortDirection: String = "ASCENDING"
)

/**
 * Export-time header of a backup file: everything except the streamed play events.
 *
 * Keeping the play-event list out of this type avoids constructing a whole-document
 * [BackupFileDto] with a placeholder empty event list on every export.
 */
internal data class BackupExportHeader(
    val meta: BackupMetaDto,
    val playlists: List<BackupPlaylistDto>,
    val filterRules: List<BackupFilterRuleDto>,
    val trackOverrides: List<BackupTrackOverrideDto>,
    val trackSortKeys: List<BackupTrackSortKeyDto>,
    val userPreferences: BackupUserPreferencesDto?
)

internal typealias BackupPlayEventEmitter = suspend (BackupPlayEventDto) -> Unit

/**
 * Writes the backup document field by field so only one play event is ever encoded at a time.
 *
 * The field order and the per-item encoding match [BackupFileDto]'s kotlinx.serialization output,
 * so files stay interchangeable with the previous whole-document serializer.
 */
internal suspend fun writeBackupJson(
    writer: Writer,
    json: Json,
    meta: BackupMetaDto,
    playlists: List<BackupPlaylistDto>,
    filterRules: List<BackupFilterRuleDto>,
    trackOverrides: List<BackupTrackOverrideDto>,
    trackSortKeys: List<BackupTrackSortKeyDto>,
    userPreferences: BackupUserPreferencesDto?,
    writePlayEvents: suspend (emit: BackupPlayEventEmitter) -> Unit
) {
    writer.write("{\"meta\":")
    writer.write(json.encodeToString(BackupMetaDto.serializer(), meta))
    writer.write(",\"playEvents\":[")
    var first = true
    writePlayEvents { event ->
        if (!first) writer.write(",")
        first = false
        writer.write(json.encodeToString(BackupPlayEventDto.serializer(), event))
    }
    writer.write("],\"playlists\":")
    writer.write(json.encodeToString(ListSerializer(BackupPlaylistDto.serializer()), playlists))
    writer.write(",\"filterRules\":")
    writer.write(json.encodeToString(ListSerializer(BackupFilterRuleDto.serializer()), filterRules))
    writer.write(",\"trackOverrides\":")
    writer.write(
        json.encodeToString(ListSerializer(BackupTrackOverrideDto.serializer()), trackOverrides)
    )
    writer.write(",\"trackSortKeys\":")
    writer.write(
        json.encodeToString(ListSerializer(BackupTrackSortKeyDto.serializer()), trackSortKeys)
    )
    writer.write(",\"userPreferences\":")
    writer.write(
        userPreferences?.let {
            json.encodeToString(BackupUserPreferencesDto.serializer(), it)
        } ?: "null"
    )
    writer.write("}")
    writer.flush()
}

/**
 * Reads and validates a whole backup document.
 *
 * The document is decoded by kotlinx.serialization in a single pass, so malformed input,
 * mismatched brackets and anything after the closing brace are rejected by the library lexer
 * before this function returns. Nothing is written by the caller until the returned document has
 * passed [validateMeta] and the size limits.
 *
 * A document without `meta` still decodes, because every member of [BackupMetaDto] has a default;
 * [validateMeta] therefore runs on the default meta and accepts legacy v1 documents that carry no
 * `meta` at all.
 */
@OptIn(ExperimentalSerializationApi::class)
internal fun readBackupDocument(
    stream: InputStream,
    json: Json,
    validateMeta: (BackupMetaDto) -> Unit = {},
    maxPlayEvents: Int = MAX_IMPORT_PLAY_EVENTS
): BackupFileDto {
    val document = json.decodeFromStream(
        BackupFileDto.serializer(),
        guardAgainstDocumentWithoutMembers(stream)
    )
    validateMeta(document.meta)
    document.requireWithinLimits(maxPlayEvents)
    return document
}

/**
 * Rejects a document that carries no member at all.
 *
 * Every top-level member of [BackupFileDto] has a default, so a whole-document decode cannot tell
 * `{}` from a real backup and would otherwise "restore successfully" with an all-default document.
 * Only the opening brace and the insignificant whitespace around it are inspected - no value is
 * tokenized - and the bytes the decoder needs are pushed back unchanged. Whitespace that is
 * dropped here is insignificant outside a value, so the decoder sees an equivalent document.
 */
private fun guardAgainstDocumentWithoutMembers(stream: InputStream): InputStream {
    val input = PushbackInputStream(stream, GUARD_PUSHBACK_BYTES)
    val opening = input.readSignificantByte()
    if (opening != OPENING_BRACE) {
        if (opening >= 0) input.unread(opening)
        return input
    }
    val next = input.readSignificantByte()
    if (next == CLOSING_BRACE) throw IOException("Backup document has no members")
    if (next >= 0) input.unread(next)
    input.unread(opening)
    return input
}

private fun PushbackInputStream.readSignificantByte(): Int {
    while (true) {
        val value = read()
        if (value < 0) return value
        if (value != SPACE && value != TAB && value != LINE_FEED && value != CARRIAGE_RETURN) {
            return value
        }
    }
}

private const val GUARD_PUSHBACK_BYTES = 2
private const val OPENING_BRACE = '{'.code
private const val CLOSING_BRACE = '}'.code
private const val SPACE = ' '.code
private const val TAB = '\t'.code
private const val LINE_FEED = '\n'.code
private const val CARRIAGE_RETURN = '\r'.code

/**
 * Running character budget for one decoded value.
 *
 * The whole-document decoder never materializes raw JSON text, so the per-value caps now apply to
 * the decoded characters of the same value. Decoded text is never longer than the raw text it came
 * from, so every document the previous raw-text cap rejected is still rejected.
 */
private class ValueBudget(private val maxChars: Int) {
    private var used = 0L

    fun add(value: String) {
        used += value.length
        if (used > maxChars) throw IOException(VALUE_TOO_LARGE)
    }

    fun addAll(values: List<String>) {
        for (value in values) add(value)
    }
}

/** Applies the collection-count caps and the per-value character caps to a decoded document. */
private fun BackupFileDto.requireWithinLimits(maxPlayEvents: Int) {
    if (playEvents.size > maxPlayEvents) {
        throw IOException("Backup exceeds the supported maximum of $maxPlayEvents play events")
    }
    val metaBudget = ValueBudget(MAX_META_VALUE_CHARS)
    metaBudget.add(meta.format)
    metaBudget.add(meta.appVersion)

    for (event in playEvents) {
        val budget = ValueBudget(MAX_PLAY_EVENT_VALUE_CHARS)
        budget.add(event.eventUuid)
        budget.add(event.trackFingerprint)
        budget.add(event.semanticKey)
        budget.add(event.titleSnapshot)
        budget.add(event.albumKeySnapshot)
        budget.add(event.albumNameSnapshot)
        budget.addAll(event.artistsSnapshot)
        budget.add(event.endReason)
    }

    requireCollectionSize(playlists.size, MAX_PLAYLISTS, "playlists")
    val playlistBudget = ValueBudget(MAX_COLLECTION_VALUE_CHARS)
    for (playlist in playlists) {
        requireCollectionSize(playlist.entries.size, MAX_PLAYLIST_ENTRIES, "playlist entries")
        playlistBudget.add(playlist.playlistUuid)
        playlistBudget.add(playlist.name)
        for (entry in playlist.entries) {
            playlistBudget.add(entry.trackFingerprint)
            playlistBudget.add(entry.semanticKey)
            playlistBudget.add(entry.titleSnapshot)
            playlistBudget.add(entry.artistSnapshot)
        }
    }

    requireCollectionSize(filterRules.size, MAX_FILTER_RULES, "filter rules")
    val ruleBudget = ValueBudget(MAX_COLLECTION_VALUE_CHARS)
    for (rule in filterRules) {
        ruleBudget.add(rule.name)
        ruleBudget.add(rule.pattern)
        ruleBudget.add(rule.matchType)
        ruleBudget.add(rule.targetField)
    }

    requireCollectionSize(trackOverrides.size, MAX_TRACK_OVERRIDES, "track overrides")
    val overrideBudget = ValueBudget(MAX_COLLECTION_VALUE_CHARS)
    for (override in trackOverrides) overrideBudget.add(override.trackFingerprint)

    requireCollectionSize(trackSortKeys.size, MAX_TRACK_SORT_KEYS, "track sort keys")
    val sortKeyBudget = ValueBudget(MAX_COLLECTION_VALUE_CHARS)
    for (sortKey in trackSortKeys) {
        sortKeyBudget.add(sortKey.trackFingerprint)
        sortKeyBudget.add(sortKey.semanticKey)
        sortKeyBudget.add(sortKey.titleSortKey.orEmpty())
        sortKeyBudget.add(sortKey.artistSortKey.orEmpty())
    }

    userPreferences?.let { preferences ->
        val budget = ValueBudget(MAX_COLLECTION_VALUE_CHARS)
        budget.addAll(preferences.whitelistPaths)
        budget.add(preferences.artworkColorMode)
        budget.add(preferences.gridDensity)
        budget.add(preferences.trackSortField)
        budget.add(preferences.trackSortDirection)
        budget.add(preferences.albumSortField)
        budget.add(preferences.albumSortDirection)
        budget.add(preferences.artistSortField)
        budget.add(preferences.artistSortDirection)
        budget.add(preferences.playlistSortField)
        budget.add(preferences.playlistSortDirection)
    }
}

/**
 * Insert batching for streamed play events.
 *
 * Duplicate UUIDs inside one batch are filtered before hitting Room; duplicates already in the
 * database are counted from the `-1` row ids returned by the `IGNORE` insert conflict strategy.
 * The full UUID table is never loaded into memory.
 */
internal class PlayEventImportAccumulator(
    private val batchSize: Int,
    private val entityFor: (BackupPlayEventDto) -> PlayEventEntity,
    private val insertBatch: suspend (List<PlayEventEntity>) -> List<Long>
) {
    private val pending = ArrayList<PlayEventEntity>(batchSize)
    private val seenInBatch = HashSet<String>(batchSize)
    private var inserted = 0
    private var skipped = 0

    suspend fun add(event: BackupPlayEventDto) {
        if (event.eventUuid.isBlank() || !seenInBatch.add(event.eventUuid)) {
            skipped++
            return
        }
        pending.add(entityFor(event))
        if (pending.size >= batchSize) flush()
    }

    suspend fun finish(): Pair<Int, Int> {
        flush()
        return inserted to skipped
    }

    private suspend fun flush() {
        if (pending.isEmpty()) return
        val rowIds = insertBatch(pending.toList())
        for (rowId in rowIds) {
            if (rowId == -1L) skipped++ else inserted++
        }
        pending.clear()
        seenInBatch.clear()
    }
}
