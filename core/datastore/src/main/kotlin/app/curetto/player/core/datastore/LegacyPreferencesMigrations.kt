package app.curetto.player.core.datastore

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import app.curetto.player.core.model.AlbumSortField
import app.curetto.player.core.model.AppThemeMode
import app.curetto.player.core.model.ArtistSortField
import app.curetto.player.core.model.ArtworkColorMode
import app.curetto.player.core.model.GridDensity
import app.curetto.player.core.model.PlaylistSortField
import app.curetto.player.core.model.TrackSortField
import app.curetto.player.core.model.WhitelistPathPolicy
import java.io.File
import java.util.Base64
import kotlin.enums.enumEntries

/**
 * One-time [DataMigration] from legacy `user_preferences.preferences_pb` to
 * [UserPreferencesData].
 *
 * A corrupt legacy file yields `UserPreferencesData(repairedFromCorruption = true)` so the scan
 * reconciliation gate fails closed instead of pruning tracks against the default whitelist.
 * Transient I/O errors are allowed to propagate so DataStore retries instead of dropping settings.
 */
internal fun userPreferencesLegacyMigration(
    context: Context,
    legacyFileName: String
): DataMigration<UserPreferencesData> = UserPreferencesLegacyMigration(
    legacyFile = context.preferencesDataStoreFile(legacyFileName)
)

/**
 * One-time [DataMigration] from legacy `local_device_state.preferences_pb` to
 * [LocalDeviceStateData].
 *
 * Preserves `device_instance_id`, `local_device_state_corruption_repaired`, `last_scan_ms`, the
 * saved playback queue, and persisted SAF tree URIs so upgrading never triggers
 * `DeviceIdentityManager` to wipe the `tracks` table.
 */
internal fun localDeviceStateLegacyMigration(
    context: Context,
    legacyFileName: String
): DataMigration<LocalDeviceStateData> = LocalDeviceStateLegacyMigration(
    legacyFile = context.preferencesDataStoreFile(legacyFileName)
)

internal class UserPreferencesLegacyMigration(private val legacyFile: File) :
    DataMigration<UserPreferencesData> {
    override suspend fun shouldMigrate(currentData: UserPreferencesData): Boolean =
        legacyFile.exists()

    override suspend fun migrate(currentData: UserPreferencesData): UserPreferencesData {
        if (!legacyFile.exists()) return currentData
        // If a previous process committed the migrated JSON file and died before cleanUp() deleted
        // the legacy file, keep the newer JSON data instead of clobbering it with stale values.
        if (currentData != UserPreferencesData()) return currentData
        val legacy = try {
            legacyFile.inputStream().use { input -> PreferencesFileSerializer.readFrom(input) }
        } catch (_: CorruptionException) {
            return UserPreferencesData(repairedFromCorruption = true)
        }
        return mapLegacyUserPreferences(legacy)
    }

    override suspend fun cleanUp() {
        if (legacyFile.exists()) {
            legacyFile.delete()
        }
    }
}

internal class LocalDeviceStateLegacyMigration(private val legacyFile: File) :
    DataMigration<LocalDeviceStateData> {
    override suspend fun shouldMigrate(currentData: LocalDeviceStateData): Boolean =
        legacyFile.exists()

    override suspend fun migrate(currentData: LocalDeviceStateData): LocalDeviceStateData {
        if (!legacyFile.exists()) return currentData
        // If a previous process committed the migrated JSON file and died before cleanUp() deleted
        // the legacy file, keep the newer JSON data instead of clobbering device identity.
        if (currentData != LocalDeviceStateData()) return currentData
        val legacy = try {
            legacyFile.inputStream().use { input -> PreferencesFileSerializer.readFrom(input) }
        } catch (_: CorruptionException) {
            return LocalDeviceStateData(repairedFromCorruption = true)
        }
        return mapLegacyLocalDeviceState(legacy)
    }

    override suspend fun cleanUp() {
        if (legacyFile.exists()) {
            legacyFile.delete()
        }
    }
}

internal fun mapLegacyUserPreferences(legacy: Preferences): UserPreferencesData {
    val rawWhitelist = legacy[LegacyUserPrefKeys.WHITELIST_PATHS]
    val whitelistPaths = if (rawWhitelist != null) {
        WhitelistPathPolicy.normalizeList(rawWhitelist.toList())
    } else {
        listOf(WhitelistPathPolicy.DEFAULT_PATH)
    }
    val trackSortField = parseLegacyEnum(
        legacy[LegacyUserPrefKeys.TRACK_SORT_FIELD],
        TrackSortField.TITLE
    )
    val albumSortField = parseLegacyEnum(
        legacy[LegacyUserPrefKeys.ALBUM_SORT_FIELD],
        AlbumSortField.TITLE
    )
    val artistSortField = parseLegacyEnum(
        legacy[LegacyUserPrefKeys.ARTIST_SORT_FIELD],
        ArtistSortField.NAME
    )
    val playlistSortField = parseLegacyEnum(
        legacy[LegacyUserPrefKeys.PLAYLIST_SORT_FIELD],
        PlaylistSortField.NAME
    )
    return UserPreferencesData(
        whitelistPaths = whitelistPaths,
        audioOffloading = legacy[LegacyUserPrefKeys.AUDIO_OFFLOADING] ?: true,
        artworkColorMode = parseLegacyEnum(
            legacy[LegacyUserPrefKeys.ARTWORK_COLOR_MODE],
            ArtworkColorMode.VIBRANT_FIRST
        ),
        themeMode = parseLegacyEnum(legacy[LegacyUserPrefKeys.THEME_MODE], AppThemeMode.SYSTEM),
        gridDensity = parseLegacyEnum(
            legacy[LegacyUserPrefKeys.GRID_DENSITY],
            GridDensity.STANDARD
        ),
        pinyinFallbackForHan = legacy[LegacyUserPrefKeys.PINYIN_FALLBACK_FOR_HAN] ?: false,
        trackSortField = trackSortField,
        trackSortDirection = resolveSortDirection(
            legacy[LegacyUserPrefKeys.TRACK_SORT_DIRECTION],
            trackSortField.defaultDirection
        ).name,
        albumSortField = albumSortField,
        albumSortDirection = resolveSortDirection(
            legacy[LegacyUserPrefKeys.ALBUM_SORT_DIRECTION],
            albumSortField.defaultDirection
        ).name,
        artistSortField = artistSortField,
        artistSortDirection = resolveSortDirection(
            legacy[LegacyUserPrefKeys.ARTIST_SORT_DIRECTION],
            artistSortField.defaultDirection
        ).name,
        playlistSortField = playlistSortField,
        playlistSortDirection = resolveSortDirection(
            legacy[LegacyUserPrefKeys.PLAYLIST_SORT_DIRECTION],
            playlistSortField.defaultDirection
        ).name,
        repairedFromCorruption = legacy[LegacyUserPrefKeys.REPAIRED] == true
    )
}

internal fun mapLegacyLocalDeviceState(legacy: Preferences): LocalDeviceStateData {
    val fileIds = decodeLegacyQueueFileIds(legacy[LegacyLocalStateKeys.LAST_QUEUE_FILE_IDS])
    val savedQueue = if (fileIds.isEmpty()) {
        null
    } else {
        SavedPlaybackQueueData(
            fileIds = fileIds,
            currentFileId = legacy[LegacyLocalStateKeys.LAST_QUEUE_CURRENT_FILE_ID]
                ?: fileIds.first(),
            playOrderMode = legacy[LegacyLocalStateKeys.LAST_QUEUE_PLAY_ORDER_MODE] ?: "",
            repeatMode = legacy[LegacyLocalStateKeys.LAST_QUEUE_REPEAT_MODE] ?: "",
            currentIndex = legacy[LegacyLocalStateKeys.LAST_QUEUE_CURRENT_INDEX] ?: -1
        )
    }
    return LocalDeviceStateData(
        deviceInstanceId = legacy[LegacyLocalStateKeys.DEVICE_INSTANCE_ID],
        repairedFromCorruption = legacy[LegacyLocalStateKeys.REPAIRED] == true,
        lastScanMs = legacy[LegacyLocalStateKeys.LAST_SCAN_MS] ?: 0L,
        savedQueue = savedQueue,
        safTreeUris = decodeLegacySafTreeUris(legacy[LegacyLocalStateKeys.SAF_TREE_URIS])
    )
}

private inline fun <reified E : Enum<E>> parseLegacyEnum(value: String?, fallback: E): E =
    enumEntries<E>().firstOrNull { it.name == value } ?: fallback

private fun decodeLegacyQueueFileIds(encoded: String?): List<Long> =
    encoded?.split(',')?.mapNotNull { it.trim().toLongOrNull() } ?: emptyList()

private fun decodeLegacySafTreeUris(encoded: String?): Map<String, String> {
    if (encoded.isNullOrBlank()) return emptyMap()
    val decoder = Base64.getDecoder()
    val result = LinkedHashMap<String, String>()
    for (line in encoded.lineSequence()) {
        val separator = line.indexOf(':')
        if (separator <= 0 || separator >= line.lastIndex) continue
        val pathBytes = try {
            decoder.decode(line.substring(0, separator))
        } catch (_: IllegalArgumentException) {
            continue
        }
        val uriBytes = try {
            decoder.decode(line.substring(separator + 1))
        } catch (_: IllegalArgumentException) {
            continue
        }
        val path = WhitelistPathPolicy.normalize(String(pathBytes, Charsets.UTF_8)) ?: continue
        val uri = String(uriBytes, Charsets.UTF_8)
        if (uri.isNotBlank()) {
            result[path] = uri
        }
    }
    return result
}

internal object LegacyUserPrefKeys {
    val WHITELIST_PATHS = stringSetPreferencesKey("whitelist_paths")
    val AUDIO_OFFLOADING = booleanPreferencesKey("audio_offloading")
    val ARTWORK_COLOR_MODE = stringPreferencesKey("artwork_color_mode")
    val THEME_MODE = stringPreferencesKey("theme_mode")
    val GRID_DENSITY = stringPreferencesKey("grid_density")
    val PINYIN_FALLBACK_FOR_HAN = booleanPreferencesKey("pinyin_fallback_for_han")
    val TRACK_SORT_FIELD = stringPreferencesKey("track_sort_field")
    val TRACK_SORT_DIRECTION = stringPreferencesKey("track_sort_direction")
    val ALBUM_SORT_FIELD = stringPreferencesKey("album_sort_field")
    val ALBUM_SORT_DIRECTION = stringPreferencesKey("album_sort_direction")
    val ARTIST_SORT_FIELD = stringPreferencesKey("artist_sort_field")
    val ARTIST_SORT_DIRECTION = stringPreferencesKey("artist_sort_direction")
    val PLAYLIST_SORT_FIELD = stringPreferencesKey("playlist_sort_field")
    val PLAYLIST_SORT_DIRECTION = stringPreferencesKey("playlist_sort_direction")
    val REPAIRED = booleanPreferencesKey("user_preferences_corruption_repaired")
}

internal object LegacyLocalStateKeys {
    val DEVICE_INSTANCE_ID = stringPreferencesKey("device_instance_id")
    val REPAIRED = booleanPreferencesKey("local_device_state_corruption_repaired")
    val LAST_SCAN_MS = longPreferencesKey("last_scan_ms")
    val LAST_QUEUE_FILE_IDS = stringPreferencesKey("last_queue_file_ids")
    val LAST_QUEUE_CURRENT_FILE_ID = longPreferencesKey("last_queue_current_file_id")
    val LAST_QUEUE_CURRENT_INDEX = intPreferencesKey("last_queue_current_index")
    val LAST_QUEUE_PLAY_ORDER_MODE = stringPreferencesKey("last_queue_play_order_mode")
    val LAST_QUEUE_REPEAT_MODE = stringPreferencesKey("last_queue_repeat_mode")
    val SAF_TREE_URIS = stringPreferencesKey("saf_tree_uris")
}
