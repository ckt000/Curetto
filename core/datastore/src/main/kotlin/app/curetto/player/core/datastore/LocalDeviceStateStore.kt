package app.curetto.player.core.datastore

data class SavedPlaybackQueue(
    val fileIds: List<Long>,
    val currentFileId: Long,
    val playOrderMode: String,
    val repeatMode: String
)

/**
 * Device-local state stored in local_device_state.preferences_pb. This file is deliberately
 * excluded from cloud backup for device transfer (see data_extraction_rules.xml).
 */
interface LocalDeviceStateStore {
    suspend fun getDeviceInstanceId(): String?

    /**
     * True when the file was unreadable and has been replaced by its corruption handler, so the
     * stored device instance id is gone but the tracks table still belongs to this device. The
     * marker is written only by that handler, and the file is excluded from cloud backup and
     * device transfer, so it can never arrive from another device.
     */
    suspend fun wasRepairedFromCorruption(): Boolean

    suspend fun setDeviceInstanceId(deviceInstanceId: String)

    suspend fun getLastScanMs(): Long

    suspend fun setLastScanMs(timestampMs: Long)

    suspend fun getLastPlaybackQueue(): SavedPlaybackQueue?

    suspend fun saveLastPlaybackQueue(queue: SavedPlaybackQueue?)

    suspend fun updateLastQueueCurrentFileId(fileId: Long)

    suspend fun updateLastQueueModes(playOrderMode: String, repeatMode: String)
}
