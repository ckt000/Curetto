package app.curetto.player.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import app.curetto.player.core.datastore.di.LocalDeviceStateDataStore
import app.curetto.player.core.model.PlayOrderMode
import app.curetto.player.core.model.RepeatMode
import app.curetto.player.core.model.WhitelistPathPolicy
import java.io.IOException
import java.util.Base64
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first

/** Local device state backed by the `local_device_state` DataStore file. */
class LocalDeviceStateStoreImpl @Inject constructor(
    @LocalDeviceStateDataStore private val dataStore: DataStore<Preferences>
) : LocalDeviceStateStore {
    private val safeData: Flow<Preferences> = dataStore.data.catch { exception ->
        // CorruptionException extends IOException, so it must be rethrown before the IOException
        // branch. The store's corruption handler normally repairs an unreadable file and writes the
        // repair marker, so a corruption that still surfaces means the handler could not run and
        // the file is still broken; it must never be papered over with an empty preference set.
        if (exception is CorruptionException) {
            throw exception
        }
        if (exception is IOException) {
            emit(emptyPreferences())
        } else {
            throw exception
        }
    }

    // Deliberately not routed through safeData: an unreadable store must not look like a fresh
    // install, because the device migration guard clears the tracks table when the id is absent.
    override suspend fun readIdentityState(): DeviceIdentityState {
        val preferences = dataStore.data.first()
        return DeviceIdentityState(
            deviceInstanceId = preferences[DEVICE_INSTANCE_ID],
            repairedFromCorruption = preferences[LOCAL_DEVICE_STATE_REPAIRED] == true
        )
    }

    override suspend fun getDeviceInstanceId(): String? = dataStore.data.first()[DEVICE_INSTANCE_ID]

    override suspend fun wasRepairedFromCorruption(): Boolean =
        dataStore.data.first()[LOCAL_DEVICE_STATE_REPAIRED] == true

    override suspend fun setDeviceInstanceId(deviceInstanceId: String) {
        dataStore.edit { preferences ->
            preferences[DEVICE_INSTANCE_ID] = deviceInstanceId
            if (deviceInstanceId.isNotBlank()) {
                preferences.remove(LOCAL_DEVICE_STATE_REPAIRED)
            }
        }
    }

    override suspend fun getLastScanMs(): Long = safeData.first()[LAST_SCAN_MS] ?: 0L

    override suspend fun setLastScanMs(timestampMs: Long) {
        dataStore.edit { preferences ->
            preferences[LAST_SCAN_MS] = timestampMs
        }
    }

    override suspend fun getLastPlaybackQueue(): SavedPlaybackQueue? {
        val preferences = safeData.first()
        val fileIds = decodeQueueFileIds(preferences[LAST_QUEUE_FILE_IDS])
        if (fileIds.isEmpty()) return null
        return SavedPlaybackQueue(
            fileIds = fileIds,
            currentFileId = preferences[LAST_QUEUE_CURRENT_FILE_ID] ?: fileIds.first(),
            playOrderMode = preferences[LAST_QUEUE_PLAY_ORDER_MODE] ?: "",
            repeatMode = preferences[LAST_QUEUE_REPEAT_MODE] ?: "",
            currentIndex = preferences[LAST_QUEUE_CURRENT_INDEX] ?: -1
        )
    }

    override suspend fun saveLastPlaybackQueue(queue: SavedPlaybackQueue?) {
        dataStore.edit { preferences ->
            if (queue == null || queue.fileIds.isEmpty()) {
                preferences.remove(LAST_QUEUE_FILE_IDS)
                preferences.remove(LAST_QUEUE_CURRENT_FILE_ID)
                preferences.remove(LAST_QUEUE_CURRENT_INDEX)
                preferences.remove(LAST_QUEUE_PLAY_ORDER_MODE)
                preferences.remove(LAST_QUEUE_REPEAT_MODE)
            } else {
                preferences[LAST_QUEUE_FILE_IDS] = encodeQueueFileIds(queue.fileIds)
                preferences[LAST_QUEUE_CURRENT_FILE_ID] = queue.currentFileId
                if (queue.currentIndex >= 0) {
                    preferences[LAST_QUEUE_CURRENT_INDEX] = queue.currentIndex
                } else {
                    preferences.remove(LAST_QUEUE_CURRENT_INDEX)
                }
                preferences[LAST_QUEUE_PLAY_ORDER_MODE] = queue.playOrderMode
                preferences[LAST_QUEUE_REPEAT_MODE] = queue.repeatMode
            }
        }
    }

    override suspend fun updateLastQueueState(
        currentFileId: Long,
        currentIndex: Int,
        playOrderMode: PlayOrderMode,
        repeatMode: RepeatMode
    ) {
        dataStore.edit { preferences ->
            if (preferences[LAST_QUEUE_FILE_IDS].isNullOrEmpty()) return@edit
            preferences[LAST_QUEUE_CURRENT_FILE_ID] = currentFileId
            if (currentIndex >= 0) {
                preferences[LAST_QUEUE_CURRENT_INDEX] = currentIndex
            } else {
                preferences.remove(LAST_QUEUE_CURRENT_INDEX)
            }
            preferences[LAST_QUEUE_PLAY_ORDER_MODE] = playOrderMode.name
            preferences[LAST_QUEUE_REPEAT_MODE] = repeatMode.name
        }
    }

    override suspend fun updateLastQueueCurrentFileId(fileId: Long) {
        dataStore.edit { preferences ->
            preferences[LAST_QUEUE_CURRENT_FILE_ID] = fileId
        }
    }

    override suspend fun updateLastQueueModes(playOrderMode: String, repeatMode: String) {
        dataStore.edit { preferences ->
            preferences[LAST_QUEUE_PLAY_ORDER_MODE] = playOrderMode
            preferences[LAST_QUEUE_REPEAT_MODE] = repeatMode
        }
    }

    override suspend fun getSafTreeUris(): Map<String, String> =
        decodeSafTreeUris(safeData.first()[SAF_TREE_URIS])

    override suspend fun putSafTreeUri(whitelistPath: String, treeUri: String) {
        val normalized = WhitelistPathPolicy.normalize(whitelistPath) ?: return
        if (treeUri.isBlank()) return
        dataStore.edit { preferences ->
            val updated = decodeSafTreeUris(preferences[SAF_TREE_URIS]).toMutableMap()
            updated[normalized] = treeUri
            preferences[SAF_TREE_URIS] = encodeSafTreeUris(updated)
        }
    }

    override suspend fun removeSafTreeUri(whitelistPath: String) {
        val normalized = WhitelistPathPolicy.normalize(whitelistPath) ?: return
        dataStore.edit { preferences ->
            val updated = decodeSafTreeUris(preferences[SAF_TREE_URIS]).toMutableMap()
            if (updated.remove(normalized) == null) return@edit
            if (updated.isEmpty()) {
                preferences.remove(SAF_TREE_URIS)
            } else {
                preferences[SAF_TREE_URIS] = encodeSafTreeUris(updated)
            }
        }
    }

    override suspend fun pruneSafTreeUris(allowedPaths: Set<String>) {
        val allowedNormalized = allowedPaths
            .mapNotNullTo(HashSet()) { path -> WhitelistPathPolicy.normalize(path) }
        dataStore.edit { preferences ->
            val current = decodeSafTreeUris(preferences[SAF_TREE_URIS])
            val pruned = current.filterKeys { key -> key in allowedNormalized }
            if (pruned.size == current.size) return@edit
            if (pruned.isEmpty()) {
                preferences.remove(SAF_TREE_URIS)
            } else {
                preferences[SAF_TREE_URIS] = encodeSafTreeUris(pruned)
            }
        }
    }

    private companion object {
        val DEVICE_INSTANCE_ID = stringPreferencesKey("device_instance_id")
        val LAST_SCAN_MS = longPreferencesKey("last_scan_ms")
        val LAST_QUEUE_FILE_IDS = stringPreferencesKey("last_queue_file_ids")
        val LAST_QUEUE_CURRENT_FILE_ID = longPreferencesKey("last_queue_current_file_id")
        val LAST_QUEUE_CURRENT_INDEX = intPreferencesKey("last_queue_current_index")
        val LAST_QUEUE_PLAY_ORDER_MODE = stringPreferencesKey("last_queue_play_order_mode")
        val LAST_QUEUE_REPEAT_MODE = stringPreferencesKey("last_queue_repeat_mode")
        val SAF_TREE_URIS = stringPreferencesKey("saf_tree_uris")
    }
}

internal fun encodeQueueFileIds(fileIds: List<Long>): String = fileIds.joinToString(",")

internal fun decodeQueueFileIds(encoded: String?): List<Long> =
    encoded?.split(',')?.mapNotNull { it.trim().toLongOrNull() } ?: emptyList()

internal fun encodeSafTreeUris(entries: Map<String, String>): String {
    if (entries.isEmpty()) return ""
    val encoder = Base64.getEncoder()
    return entries.entries
        .sortedBy { (path, _) -> path }
        .joinToString("\n") { (path, uri) ->
            val encodedPath = encoder.encodeToString(path.toByteArray(Charsets.UTF_8))
            val encodedUri = encoder.encodeToString(uri.toByteArray(Charsets.UTF_8))
            "$encodedPath:$encodedUri"
        }
}

internal fun decodeSafTreeUris(encoded: String?): Map<String, String> {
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
