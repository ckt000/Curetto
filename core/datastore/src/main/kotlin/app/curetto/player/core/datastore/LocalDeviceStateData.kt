package app.curetto.player.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Serializable representation of the persisted playback queue inside `local_device_state.json`. */
@Serializable
data class SavedPlaybackQueueData(
    val fileIds: List<Long> = emptyList(),
    val currentFileId: Long? = null,
    val playOrderMode: String = "",
    val repeatMode: String = "",
    val currentIndex: Int = -1,
    val originalFileIds: List<Long> = emptyList(),
    val positionMs: Long = 0L,
    val manualQueueCounts: Map<Long, Int> = emptyMap()
)

/**
 * Typed JSON schema persisted in `local_device_state.json`.
 *
 * This file is deliberately excluded from cloud backup and device transfer.
 * [repairedFromCorruption] is written only by the store's `ReplaceFileCorruptionHandler` so
 * `DeviceIdentityManager` never mistakes a repaired file for a restored foreign database.
 */
@Serializable
data class LocalDeviceStateData(
    val deviceInstanceId: String? = null,
    val repairedFromCorruption: Boolean = false,
    val lastScanMs: Long = 0L,
    val savedQueue: SavedPlaybackQueueData? = null,
    val safTreeUris: Map<String, String> = emptyMap()
)

internal object LocalDeviceStateDataSerializer : Serializer<LocalDeviceStateData> {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override val defaultValue: LocalDeviceStateData = LocalDeviceStateData()

    override suspend fun readFrom(input: InputStream): LocalDeviceStateData {
        val text = input.readBytes().toString(Charsets.UTF_8)
        return try {
            json.decodeFromString(LocalDeviceStateData.serializer(), text)
        } catch (exception: SerializationException) {
            throw CorruptionException("Unable to read local device state JSON", exception)
        } catch (exception: IllegalArgumentException) {
            throw CorruptionException("Unable to read local device state JSON", exception)
        }
    }

    override suspend fun writeTo(t: LocalDeviceStateData, output: OutputStream) {
        val encoded = json.encodeToString(LocalDeviceStateData.serializer(), t)
        output.write(encoded.toByteArray(Charsets.UTF_8))
    }
}
