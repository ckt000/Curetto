package app.curetto.player.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.preferencesOf
import app.curetto.player.core.model.AlbumSortField
import app.curetto.player.core.model.AppThemeMode
import app.curetto.player.core.model.ArtistSortField
import app.curetto.player.core.model.ArtworkColorMode
import app.curetto.player.core.model.GridDensity
import app.curetto.player.core.model.PlaylistSortField
import app.curetto.player.core.model.SortDirection
import app.curetto.player.core.model.TrackSortField
import app.curetto.player.core.model.WhitelistPathPolicy
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TypedDataStoreSerializerTest {
    @Test
    fun userPreferencesRoundTripsAllFields() = runTest {
        val original = UserPreferencesData(
            whitelistPaths = listOf("Music/sync/", "Music/lossless/"),
            audioOffloading = false,
            artworkColorMode = ArtworkColorMode.SYSTEM_DYNAMIC,
            themeMode = AppThemeMode.DARK,
            gridDensity = GridDensity.COMPACT,
            pinyinFallbackForHan = true,
            trackSortField = TrackSortField.DATE_ADDED,
            trackSortDirection = SortDirection.ASCENDING.name,
            albumSortField = AlbumSortField.YEAR,
            albumSortDirection = SortDirection.ASCENDING.name,
            artistSortField = ArtistSortField.ALBUM_COUNT,
            artistSortDirection = SortDirection.ASCENDING.name,
            playlistSortField = PlaylistSortField.UPDATED_AT,
            playlistSortDirection = SortDirection.ASCENDING.name,
            repairedFromCorruption = true
        )
        val output = ByteArrayOutputStream()
        UserPreferencesDataSerializer.writeTo(original, output)
        val decoded = UserPreferencesDataSerializer.readFrom(
            ByteArrayInputStream(output.toByteArray())
        )
        assertEquals(original, decoded)
    }

    @Test
    fun userPreferencesIgnoresUnknownKeysAndFallsBackUnknownEnums() = runTest {
        val json = """
            {
              "whitelistPaths": ["Music/custom/"],
              "audioOffloading": false,
              "artworkColorMode": "FUTURE_COLOR",
              "themeMode": "FUTURE_THEME",
              "gridDensity": "FUTURE_DENSITY",
              "trackSortField": "FUTURE_TRACK_SORT",
              "trackSortDirection": "FUTURE_DIR",
              "albumSortField": "YEAR",
              "albumSortDirection": "FUTURE_DIR",
              "artistSortField": "FUTURE_ARTIST_SORT",
              "artistSortDirection": null,
              "playlistSortField": "UPDATED_AT",
              "playlistSortDirection": "UNKNOWN",
              "unexpectedFutureKey": 123
            }
        """.trimIndent()

        val decoded = UserPreferencesDataSerializer.readFrom(
            ByteArrayInputStream(json.toByteArray(Charsets.UTF_8))
        )
        val domain = decoded.toUserPreferences()

        assertEquals(listOf("Music/custom/"), domain.whitelistPaths)
        assertFalse(domain.audioOffloading)
        assertEquals(ArtworkColorMode.VIBRANT_FIRST, domain.artworkColorMode)
        assertEquals(AppThemeMode.SYSTEM, domain.themeMode)
        assertEquals(GridDensity.STANDARD, domain.gridDensity)
        assertEquals(TrackSortField.TITLE, domain.trackSortField)
        assertEquals(SortDirection.ASCENDING, domain.trackSortDirection)
        assertEquals(AlbumSortField.YEAR, domain.albumSortField)
        assertEquals(SortDirection.DESCENDING, domain.albumSortDirection)
        assertEquals(ArtistSortField.NAME, domain.artistSortField)
        assertEquals(SortDirection.ASCENDING, domain.artistSortDirection)
        assertEquals(PlaylistSortField.UPDATED_AT, domain.playlistSortField)
        assertEquals(SortDirection.DESCENDING, domain.playlistSortDirection)
        assertFalse(decoded.repairedFromCorruption)
    }

    @Test
    fun userPreferencesThrowsCorruptionExceptionOnInvalidOrEmptyJson() = runTest {
        for (payload in listOf("", "   ", "{not-json")) {
            try {
                UserPreferencesDataSerializer.readFrom(
                    ByteArrayInputStream(payload.toByteArray(Charsets.UTF_8))
                )
                fail("Expected CorruptionException for payload: '$payload'")
            } catch (_: CorruptionException) {
                // Expected.
            }
        }
    }

    @Test
    fun localDeviceStateRoundTripsWithUnicodeSafUrisAndSavedQueue() = runTest {
        val original = LocalDeviceStateData(
            deviceInstanceId = "device-uuid-1234",
            repairedFromCorruption = true,
            lastScanMs = 1_700_000_000_000L,
            savedQueue = SavedPlaybackQueueData(
                fileIds = listOf(10L, 20L, 30L),
                currentFileId = 20L,
                playOrderMode = "SHUFFLE",
                repeatMode = "ALL",
                currentIndex = 1
            ),
            safTreeUris = mapOf(
                "Music/sync/" to "content://com.android.externalstorage/tree/primary%3AMusic",
                "Music/日本語=テスト/" to "content://provider/tree/abc:def\nline"
            )
        )
        val output = ByteArrayOutputStream()
        LocalDeviceStateDataSerializer.writeTo(original, output)
        val decoded = LocalDeviceStateDataSerializer.readFrom(
            ByteArrayInputStream(output.toByteArray())
        )
        assertEquals(original, decoded)
    }

    @Test
    fun localDeviceStateIgnoresUnknownKeys() = runTest {
        val json = """
            {
              "deviceInstanceId": "dev-42",
              "lastScanMs": 99,
              "futureField": "ignored"
            }
        """.trimIndent()
        val decoded = LocalDeviceStateDataSerializer.readFrom(
            ByteArrayInputStream(json.toByteArray(Charsets.UTF_8))
        )
        assertEquals("dev-42", decoded.deviceInstanceId)
        assertEquals(99L, decoded.lastScanMs)
        assertFalse(decoded.repairedFromCorruption)
        assertNull(decoded.savedQueue)
        assertEquals(emptyMap<String, String>(), decoded.safTreeUris)
    }

    @Test
    fun localDeviceStateThrowsCorruptionExceptionOnInvalidOrEmptyJson() = runTest {
        for (payload in listOf("", "[]", "{broken")) {
            try {
                LocalDeviceStateDataSerializer.readFrom(
                    ByteArrayInputStream(payload.toByteArray(Charsets.UTF_8))
                )
                fail("Expected CorruptionException for payload: '$payload'")
            } catch (_: CorruptionException) {
                // Expected.
            }
        }
    }

    @Test
    fun savedPlaybackQueueDefaultsCurrentIndexToUnset() {
        val dataQueue = SavedPlaybackQueueData(fileIds = listOf(1L, 2L))
        assertEquals(-1, dataQueue.currentIndex)
        assertNull(dataQueue.currentFileId)

        val queue = SavedPlaybackQueue(
            fileIds = listOf(1L, 2L),
            currentFileId = 2L,
            playOrderMode = "SEQUENTIAL",
            repeatMode = "OFF"
        )
        assertEquals(-1, queue.currentIndex)
    }

    @Test
    fun legacyUserPreferencesMigrationPreservesWhitelistAndRepairMarker() = runTest {
        val tempFile = File.createTempFile("legacy-user-prefs", ".preferences_pb")
        try {
            val legacy = preferencesOf(
                LegacyUserPrefKeys.WHITELIST_PATHS to setOf("Music/Custom"),
                LegacyUserPrefKeys.AUDIO_OFFLOADING to false,
                LegacyUserPrefKeys.ARTWORK_COLOR_MODE to ArtworkColorMode.SYSTEM_DYNAMIC.name,
                LegacyUserPrefKeys.THEME_MODE to AppThemeMode.DARK.name,
                LegacyUserPrefKeys.GRID_DENSITY to GridDensity.RELAXED.name,
                LegacyUserPrefKeys.PINYIN_FALLBACK_FOR_HAN to true,
                LegacyUserPrefKeys.TRACK_SORT_FIELD to TrackSortField.DATE_ADDED.name,
                LegacyUserPrefKeys.TRACK_SORT_DIRECTION to SortDirection.ASCENDING.name,
                LegacyUserPrefKeys.ALBUM_SORT_FIELD to "UNKNOWN",
                LegacyUserPrefKeys.ALBUM_SORT_DIRECTION to "UNKNOWN",
                LegacyUserPrefKeys.REPAIRED to true
            )
            tempFile.outputStream().use { out -> PreferencesFileSerializer.writeTo(legacy, out) }

            val migration = UserPreferencesLegacyMigration(tempFile)
            assertTrue(migration.shouldMigrate(UserPreferencesData()))
            val migrated = migration.migrate(UserPreferencesData())

            assertEquals(listOf("Music/Custom/"), migrated.whitelistPaths)
            assertFalse(migrated.audioOffloading)
            assertEquals(ArtworkColorMode.SYSTEM_DYNAMIC, migrated.artworkColorMode)
            assertEquals(AppThemeMode.DARK, migrated.themeMode)
            assertEquals(GridDensity.RELAXED, migrated.gridDensity)
            assertTrue(migrated.pinyinFallbackForHan)
            assertEquals(TrackSortField.DATE_ADDED, migrated.trackSortField)
            assertEquals(SortDirection.ASCENDING.name, migrated.trackSortDirection)
            assertEquals(AlbumSortField.TITLE, migrated.albumSortField)
            assertEquals(SortDirection.ASCENDING.name, migrated.albumSortDirection)
            assertTrue(migrated.repairedFromCorruption)

            val existing = UserPreferencesData(whitelistPaths = listOf("Music/New/"))
            assertEquals(existing, migration.migrate(existing))

            migration.cleanUp()
            assertFalse(tempFile.exists())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun legacyUserPreferencesPreservesAbsentDefaultVersusEmptyWhitelist() {
        val absent = mapLegacyUserPreferences(preferencesOf())
        assertEquals(listOf(WhitelistPathPolicy.DEFAULT_PATH), absent.whitelistPaths)

        val explicitEmpty = mapLegacyUserPreferences(
            preferencesOf(LegacyUserPrefKeys.WHITELIST_PATHS to emptySet<String>())
        )
        assertEquals(emptyList<String>(), explicitEmpty.whitelistPaths)
    }

    @Test
    fun corruptLegacyUserPreferencesSetsRepairMarker() = runTest {
        val tempFile = File.createTempFile("legacy-user-prefs-corrupt", ".preferences_pb")
        try {
            tempFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x7F.toByte(), 0xFF.toByte()))
            val migration = UserPreferencesLegacyMigration(tempFile)
            val migrated = migration.migrate(UserPreferencesData())
            assertTrue(migrated.repairedFromCorruption)
            assertEquals(listOf(WhitelistPathPolicy.DEFAULT_PATH), migrated.whitelistPaths)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun legacyLocalDeviceStateMigrationPreservesIdentityQueueAndSafUris() = runTest {
        val tempFile = File.createTempFile("legacy-local-state", ".preferences_pb")
        try {
            val encoder = Base64.getEncoder()
            val encodedPath = encoder.encodeToString("Music/日本語/".toByteArray(Charsets.UTF_8))
            val encodedUri = encoder.encodeToString(
                "content://provider/tree/abc:def".toByteArray(Charsets.UTF_8)
            )
            val encodedSaf = "bad-line\n:missing\n$encodedPath:$encodedUri"

            val legacy = preferencesOf(
                LegacyLocalStateKeys.DEVICE_INSTANCE_ID to "device-abc-999",
                LegacyLocalStateKeys.REPAIRED to true,
                LegacyLocalStateKeys.LAST_SCAN_MS to 42_000L,
                LegacyLocalStateKeys.LAST_QUEUE_FILE_IDS to " 1, ,abc, 2 ,,4",
                LegacyLocalStateKeys.LAST_QUEUE_CURRENT_FILE_ID to 2L,
                LegacyLocalStateKeys.LAST_QUEUE_CURRENT_INDEX to 1,
                LegacyLocalStateKeys.LAST_QUEUE_PLAY_ORDER_MODE to "SHUFFLE",
                LegacyLocalStateKeys.LAST_QUEUE_REPEAT_MODE to "ONE",
                LegacyLocalStateKeys.SAF_TREE_URIS to encodedSaf
            )
            tempFile.outputStream().use { out -> PreferencesFileSerializer.writeTo(legacy, out) }

            val migration = LocalDeviceStateLegacyMigration(tempFile)
            assertTrue(migration.shouldMigrate(LocalDeviceStateData()))
            val migrated = migration.migrate(LocalDeviceStateData())

            assertEquals("device-abc-999", migrated.deviceInstanceId)
            assertTrue(migrated.repairedFromCorruption)
            assertEquals(42_000L, migrated.lastScanMs)
            assertEquals(
                SavedPlaybackQueueData(
                    fileIds = listOf(1L, 2L, 4L),
                    currentFileId = 2L,
                    playOrderMode = "SHUFFLE",
                    repeatMode = "ONE",
                    currentIndex = 1
                ),
                migrated.savedQueue
            )
            assertEquals(
                mapOf("Music/日本語/" to "content://provider/tree/abc:def"),
                migrated.safTreeUris
            )

            val existing = LocalDeviceStateData(deviceInstanceId = "newer-id")
            assertEquals(existing, migration.migrate(existing))

            migration.cleanUp()
            assertFalse(tempFile.exists())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun corruptLegacyLocalDeviceStateSetsRepairMarker() = runTest {
        val tempFile = File.createTempFile("legacy-local-state-corrupt", ".preferences_pb")
        try {
            tempFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x7F.toByte(), 0xFF.toByte()))
            val migration = LocalDeviceStateLegacyMigration(tempFile)
            val migrated = migration.migrate(LocalDeviceStateData())
            assertTrue(migrated.repairedFromCorruption)
            assertNull(migrated.deviceInstanceId)
        } finally {
            tempFile.delete()
        }
    }
}
