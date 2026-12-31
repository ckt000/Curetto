package app.curetto.player.core.datastore

import app.curetto.player.core.model.PlayOrderMode
import app.curetto.player.core.model.RepeatMode
import app.curetto.player.core.model.SafTreeUriStore

data class DeviceIdentityState(val deviceInstanceId: String?, val repairedFromCorruption: Boolean)

data class SavedPlaybackQueue(
    val fileIds: List<Long>,
    val currentFileId: Long,
    val playOrderMode: String,
    val repeatMode: String,
    val currentIndex: Int = -1,
    val originalFileIds: List<Long> = emptyList(),
    val positionMs: Long = 0L,
    val manualQueueCounts: Map<Long, Int> = emptyMap()
)

/**
 * Device-local state stored in local_device_state.json. This file is deliberately
 * excluded from cloud backup for device transfer (see data_extraction_rules.xml).
 */
interface LocalDeviceStateStore : SafTreeUriStore {
    /** Reads the device identity and corruption-repair marker from a single snapshot. */
    suspend fun readIdentityState(): DeviceIdentityState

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

    suspend fun updateLastQueueState(
        currentFileId: Long,
        currentIndex: Int,
        playOrderMode: PlayOrderMode,
        repeatMode: RepeatMode,
        positionMs: Long = 0L,
        manualQueueCounts: Map<Long, Int>? = null
    )

    suspend fun updateLastQueueServiceState(
        currentFileId: Long,
        currentIndex: Int,
        repeatMode: RepeatMode,
        positionMs: Long
    )

    suspend fun updateLastQueueCurrentFileId(fileId: Long)

    suspend fun updateLastQueueModes(playOrderMode: String, repeatMode: String)

    /** Returns persisted SAF directory tree URIs keyed by normalized whitelist path. */
    override suspend fun getSafTreeUris(): Map<String, String>

    /** Persists a SAF directory tree URI bound to [whitelistPath]. */
    override suspend fun putSafTreeUri(whitelistPath: String, treeUri: String)

    /** Removes the persisted SAF directory tree URI bound to [whitelistPath]. */
    override suspend fun removeSafTreeUri(whitelistPath: String)

    /** Removes any persisted SAF tree URIs whose whitelist paths are not in [allowedPaths]. */
    override suspend fun pruneSafTreeUris(allowedPaths: Set<String>)
}
