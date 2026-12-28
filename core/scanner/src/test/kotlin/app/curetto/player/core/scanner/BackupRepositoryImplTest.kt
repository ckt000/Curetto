package app.curetto.player.core.scanner

import app.curetto.player.core.database.entity.PlayEventEntity
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringWriter
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupRepositoryImplTest {
    private val json = backupJson()

    @Test
    fun streamedWriterMatchesWholeDocumentSerialization() = runTest {
        val events = listOf(
            event(uuid = "event-1", title = "First \"quoted\" title"),
            event(uuid = "event-2", title = "Second")
        )
        val backup = BackupFileDto(
            meta = BackupMetaDto(
                format = BACKUP_FORMAT,
                schemaVersion = BACKUP_SCHEMA_VERSION,
                appVersion = "1.2.3",
                exportedAtMs = 42L
            ),
            playEvents = events,
            playlists = listOf(
                BackupPlaylistDto(
                    playlistUuid = "playlist-1",
                    name = "Favorites",
                    updatedAtMs = 7L,
                    entries = listOf(
                        BackupPlaylistEntryDto(
                            position = 0,
                            trackFingerprint = "fingerprint",
                            semanticKey = "semantic",
                            titleSnapshot = "First",
                            artistSnapshot = "Artist"
                        )
                    )
                )
            ),
            filterRules = listOf(
                BackupFilterRuleDto(
                    name = "Off Vocal",
                    pattern = "off vocal",
                    matchType = "CONTAINS_IGNORE_CASE",
                    targetField = "TITLE_OR_FILENAME",
                    isEnabled = true,
                    isPreset = true
                )
            ),
            trackOverrides = listOf(
                BackupTrackOverrideDto(trackFingerprint = "fingerprint", isForceIncluded = true)
            ),
            trackSortKeys = listOf(
                BackupTrackSortKeyDto(
                    trackFingerprint = "fingerprint",
                    semanticKey = "semantic",
                    titleSortKey = "title",
                    artistSortKey = "artist",
                    updatedAtMs = 9L
                )
            ),
            userPreferences = BackupUserPreferencesDto(
                whitelistPaths = listOf("Music/sync/"),
                trackSortField = "ARTIST"
            )
        )
        val expected = json.encodeToString(BackupFileDto.serializer(), backup)

        val output = StringWriter()
        writeBackupJson(
            writer = output,
            json = json,
            meta = backup.meta,
            playlists = backup.playlists,
            filterRules = backup.filterRules,
            trackOverrides = backup.trackOverrides,
            trackSortKeys = backup.trackSortKeys,
            userPreferences = backup.userPreferences,
            writePlayEvents = { emit ->
                for (event in backup.playEvents) emit(event)
            }
        )

        assertEquals(expected, output.toString())
    }

    @Test
    fun streamedImportRoundTripsMoreThanOneBatchAndSkipsDuplicates() = runTest {
        val original = (0 until 1_250).map { index ->
            event(
                uuid = "event-$index",
                title = "Title $index",
                startedAtMs = index.toLong(),
                hourOfDay = index % 24,
                listenedMs = index.toLong() * 10
            )
        }
        val document = StringWriter()
        writeBackupJson(
            writer = document,
            json = json,
            meta = BackupMetaDto(),
            playlists = emptyList(),
            filterRules = emptyList(),
            trackOverrides = emptyList(),
            trackSortKeys = emptyList(),
            userPreferences = null,
            writePlayEvents = { emit ->
                for (event in original) emit(event)
            }
        )

        val store = FakePlayEventStore()
        val firstImport = importDocument(document.toString(), store)
        assertEquals(1_250, firstImport.inserted)
        assertEquals(0, firstImport.skipped)
        assertEquals(listOf(500, 500, 250), store.batchSizes)
        assertEquals(1_250, store.byUuid.size)
        assertEquals("Title 1249", store.byUuid.getValue("event-1249").titleSnapshot)
        assertEquals(12_490L, store.byUuid.getValue("event-1249").listenedMs)
        assertEquals(1_249 % 24, store.byUuid.getValue("event-1249").hourOfDay)

        val secondImport = importDocument(document.toString(), store)
        assertEquals(0, secondImport.inserted)
        assertEquals(1_250, secondImport.skipped)
        assertEquals(1_250, store.byUuid.size)
    }

    @Test
    fun importAcceptsKeyOrderUnknownFieldsBlankUuidAndEmptyEvents() = runTest {
        val handWritten = """
            {
              "unknownTopLevel": {"nested": [1, 2, {"text": "}"}]},
              "playEvents": [
                {"eventUuid": "first", "titleSnapshot": "First", "futureField": "ignored"},
                {"eventUuid": "   ", "titleSnapshot": "Blank uuid"},
                {"eventUuid": "second", "titleSnapshot": "Second"}
              ],
              "userPreferences": null,
              "meta": {
                "format": "curetto-backup-v1.json",
                "schemaVersion": 1,
                "appVersion": "9.9.9",
                "exportedAtMs": 123
              },
              "playlists": [],
              "unknownTail": null
            }
        """.trimIndent()

        val store = FakePlayEventStore()
        val result = importDocument(handWritten, store)
        assertEquals(2, result.inserted)
        assertEquals(1, result.skipped)
        assertEquals(setOf("first", "second"), store.byUuid.keys)
        assertEquals(BACKUP_SCHEMA_VERSION, result.meta.schemaVersion)
        assertEquals("9.9.9", result.meta.appVersion)

        val emptyEvents = """
            {"meta":{"schemaVersion":1},"playEvents":[],"playlists":[]}
        """.trimIndent()
        val emptyStore = FakePlayEventStore()
        val emptyResult = importDocument(emptyEvents, emptyStore)
        assertEquals(0, emptyResult.inserted)
        assertEquals(0, emptyResult.skipped)
        assertTrue(emptyStore.byUuid.isEmpty())
        assertEquals(BACKUP_SCHEMA_VERSION, emptyResult.meta.schemaVersion)
    }

    @Test
    fun importTreatsExplicitNullCollectionsAsEmpty() = runTest {
        // Fields are deliberately out of order, include unknown members, and end with a null
        // collection so the decoder must recover correctly whether null is followed by ',' or '}'.
        val handWritten = """
            {
              "playEvents": null,
              "meta": {"format": "curetto-backup-v1.json", "schemaVersion": 1},
              "unknownTopLevel": {"nested": [1, 2, {"text": "}"}]},
              "playlists": null,
              "filterRules": null,
              "trackOverrides": null,
              "userPreferences": null,
              "trackSortKeys": null
            }
        """.trimIndent()

        val imported = readBackupDocument(stream(handWritten), json)

        assertTrue(imported.playEvents.isEmpty())
        assertTrue(imported.playlists.isEmpty())
        assertTrue(imported.filterRules.isEmpty())
        assertTrue(imported.trackOverrides.isEmpty())
        assertTrue(imported.trackSortKeys.isEmpty())
        assertNull(imported.userPreferences)
        assertEquals(BACKUP_SCHEMA_VERSION, imported.meta.schemaVersion)
    }

    @Test
    fun importContinuesWithNonNullValuesAfterNullCollections() = runTest {
        val handWritten = """
            {
              "trackSortKeys": null,
              "filterRules": [{"name": "rule", "pattern": "value"}],
              "playEvents": null,
              "playlists": [{"playlistUuid": "playlist-1", "name": "List"}],
              "trackOverrides": [],
              "userPreferences": {"whitelistPaths": ["Music/sync/"]}
            }
        """.trimIndent()

        val imported = readBackupDocument(stream(handWritten), json)

        assertTrue(imported.playEvents.isEmpty())
        assertEquals(listOf("rule"), imported.filterRules.map { it.name })
        assertEquals(listOf("playlist-1"), imported.playlists.map { it.playlistUuid })
        assertTrue(imported.trackSortKeys.isEmpty())
        assertTrue(imported.trackOverrides.isEmpty())
        assertNotNull(imported.userPreferences)
        assertEquals(listOf("Music/sync/"), imported.userPreferences?.whitelistPaths)
        // A document without a meta member defaults to schema version 1.
        assertEquals(BackupMetaDto(), imported.meta)
    }

    @Test
    fun importTreatsExplicitNullMetaAsDefault() = runTest {
        val handWritten = """
            {"meta": null, "playEvents": []}
        """.trimIndent()

        val imported = readBackupDocument(stream(handWritten), json)

        assertTrue(imported.playEvents.isEmpty())
        assertEquals(BackupMetaDto(), imported.meta)
    }

    @Test
    fun legacyDocumentWithoutMetaIsAccepted() = runTest {
        // Real exports from the first release carry no meta member at all.
        val legacy = """
            {"playEvents":[{"eventUuid":"legacy-1"}],"playlists":[],"trackSortKeys":[]}
        """.trimIndent()

        val store = FakePlayEventStore()
        val result = importDocument(legacy, store)
        assertEquals(1, result.inserted)
        assertEquals(0, result.skipped)
        assertEquals(BackupMetaDto(), result.meta)
    }

    @Test
    fun documentWithoutMembersIsRejected() {
        for (document in listOf("{}", "  {  }  ", "\n{\n}\n")) {
            val failure = readFailure(document)
            assertNotNull("An empty document must not restore: $document", failure)
            assertTrue(failure is IOException)
            assertEquals("Backup document has no members", failure?.message)
        }
    }

    @Test
    fun documentWithOnlyUnknownMembersIsAccepted() = runTest {
        val imported = readBackupDocument(stream("""{"unknown":1}"""), json)
        assertEquals(BackupMetaDto(), imported.meta)
    }

    @Test
    fun trailingDataAfterTheDocumentIsRejected() {
        val failure = readFailure("""{"meta":{}} {"meta":{}}""")
        assertNotNull("Trailing data must be rejected", failure)
    }

    @Test
    fun truncatedDocumentIsRejected() {
        assertNotNull(readFailure("""{"meta":{}"""))
        assertNotNull(readFailure("""{"playEvents":[{"eventUuid":"a"}"""))
        assertNotNull(readFailure("""{"playlists":[{"playlistUuid":"a"}"""))
    }

    @Test
    fun mismatchedBracketIsRejected() {
        assertNotNull(readFailure("""{"meta":{}}]"""))
        assertNotNull(readFailure("""{"playlists":[{"playlistUuid":"a"}}"""))
    }

    @Test
    fun malformedPlayEventIsRejected() {
        val handWritten = """
            {
              "meta": {"schemaVersion": 1},
              "playEvents": [
                {"eventUuid": "first"},
                {"eventUuid": "second", "titleSnapshot":}
              ],
              "playlists": []
            }
        """.trimIndent()

        assertNotNull("Malformed playEvents must fail", readFailure(handWritten))
    }

    @Test
    fun overCapPlayEventCountIsRejected() {
        val document = json.encodeToString(
            BackupFileDto.serializer(),
            BackupFileDto(playEvents = (0 until 3).map { event(uuid = "event-$it") })
        )
        val failure = readFailure(document, maxPlayEvents = 2)
        assertTrue(failure is IOException)
        assertEquals("Backup exceeds the supported maximum of 2 play events", failure?.message)
    }

    @Test
    fun overCapPlaylistCountIsRejected() {
        val playlists = (0 until 10_001).map { BackupPlaylistDto(playlistUuid = "playlist-$it") }
        val document = """{"playlists":${
            json.encodeToString(ListSerializer(BackupPlaylistDto.serializer()), playlists)
        }}"""

        val failure = readFailure(document)
        assertTrue(failure is IOException)
        assertEquals(
            "Backup playlists exceed the supported maximum of 10000",
            failure?.message
        )
    }

    @Test
    fun overCapPlaylistEntryCountIsRejected() {
        val entries = (0 until 100_001).map { BackupPlaylistEntryDto(position = it) }
        val playlist = BackupPlaylistDto(playlistUuid = "playlist-1", entries = entries)
        val document = """{"playlists":${
            json.encodeToString(ListSerializer(BackupPlaylistDto.serializer()), listOf(playlist))
        }}"""

        val failure = readFailure(document)
        assertTrue(failure is IOException)
        assertEquals(
            "Backup playlist entries exceed the supported maximum of 100000",
            failure?.message
        )
    }

    @Test
    fun overCapPlayEventValueIsRejected() {
        val oversized = "x".repeat((1 shl 20) + 1)
        val document = """{"playEvents":[{"eventUuid":"a","titleSnapshot":"$oversized"}]}"""

        val failure = readFailure(document)
        assertTrue(failure is IOException)
        assertEquals("Backup value exceeds the supported maximum size", failure?.message)
    }

    @Test
    fun validateMetaRejectsUnsupportedSchemaVersion() {
        val handWritten = """
            {
              "meta": {"schemaVersion": 2, "appVersion": "future"},
              "playEvents": [{"eventUuid": "should-not-be-imported"}]
            }
        """.trimIndent()

        val failure = runCatching {
            readBackupDocument(
                stream = stream(handWritten),
                json = json,
                validateMeta = { meta ->
                    require(meta.schemaVersion in 1..BACKUP_SCHEMA_VERSION) {
                        "Unsupported backup schema version: ${meta.schemaVersion}"
                    }
                }
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals("Unsupported backup schema version: 2", failure?.message)
    }

    @Test
    fun validateMetaRejectsUnsupportedFormat() {
        val handWritten = """{"meta": {"format": "some-other-app.json", "schemaVersion": 1}}"""

        val failure = runCatching {
            readBackupDocument(
                stream = stream(handWritten),
                json = json,
                validateMeta = { meta ->
                    require(meta.format == BACKUP_FORMAT) {
                        "Unsupported backup format: ${meta.format}"
                    }
                }
            )
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertEquals("Unsupported backup format: some-other-app.json", failure?.message)
    }

    private fun stream(document: String): InputStream =
        ByteArrayInputStream(document.toByteArray(Charsets.UTF_8))

    private fun readFailure(
        document: String,
        maxPlayEvents: Int = MAX_IMPORT_PLAY_EVENTS
    ): Throwable? = runCatching {
        readBackupDocument(stream(document), json, maxPlayEvents = maxPlayEvents)
    }.exceptionOrNull()

    private suspend fun importDocument(
        document: String,
        store: FakePlayEventStore,
        maxPlayEvents: Int = MAX_IMPORT_PLAY_EVENTS
    ): ImportCounts {
        val backup = readBackupDocument(stream(document), json, maxPlayEvents = maxPlayEvents)
        val accumulator = PlayEventImportAccumulator(
            batchSize = 500,
            entityFor = { dto -> dto.toEntity() },
            insertBatch = { events -> store.insertAll(events) }
        )
        for (event in backup.playEvents) accumulator.add(event)
        val (inserted, skipped) = accumulator.finish()
        return ImportCounts(inserted = inserted, skipped = skipped, meta = backup.meta)
    }

    private fun BackupPlayEventDto.toEntity(): PlayEventEntity = PlayEventEntity(
        eventUuid = eventUuid,
        trackFingerprint = trackFingerprint,
        semanticKey = semanticKey,
        titleSnapshot = titleSnapshot,
        albumKeySnapshot = albumKeySnapshot,
        albumNameSnapshot = albumNameSnapshot,
        artistsSnapshotJson = "[]",
        startedAtMs = startedAtMs,
        hourOfDay = hourOfDay,
        listenedMs = listenedMs,
        trackDurationMs = trackDurationMs,
        isValidPlay = isValidPlay,
        isHiRes = isHiRes,
        isManualSelection = isManualSelection,
        endReason = endReason
    )

    private fun event(
        uuid: String,
        title: String = "Title",
        startedAtMs: Long = 1L,
        hourOfDay: Int = 0,
        listenedMs: Long = 0L
    ): BackupPlayEventDto = BackupPlayEventDto(
        eventUuid = uuid,
        trackFingerprint = "fingerprint-$uuid",
        semanticKey = "semantic-$uuid",
        titleSnapshot = title,
        startedAtMs = startedAtMs,
        hourOfDay = hourOfDay,
        listenedMs = listenedMs
    )

    private data class ImportCounts(val inserted: Int, val skipped: Int, val meta: BackupMetaDto)

    /** Simulates the play_events unique UUID index and the IGNORE insert conflict strategy. */
    private class FakePlayEventStore {
        val byUuid = LinkedHashMap<String, PlayEventEntity>()
        val batchSizes = mutableListOf<Int>()

        suspend fun insertAll(events: List<PlayEventEntity>): List<Long> {
            batchSizes += events.size
            return events.map { event ->
                if (byUuid.containsKey(event.eventUuid)) {
                    -1L
                } else {
                    byUuid[event.eventUuid] = event
                    1L
                }
            }
        }
    }
}
