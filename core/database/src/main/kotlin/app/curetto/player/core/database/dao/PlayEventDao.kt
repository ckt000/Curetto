package app.curetto.player.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import app.curetto.player.core.database.entity.PlayEventEntity
import kotlinx.coroutines.flow.Flow

data class PlaySignalProjection(
    val trackFingerprint: String,
    val semanticKey: String,
    val startedAtMs: Long,
    val isValidPlay: Boolean,
    val isManualSelection: Boolean,
    val endReason: String,
    val listenedMs: Long = 0L
)

data class PlayEventStatsProjection(
    val trackFingerprint: String,
    val semanticKey: String,
    val titleSnapshot: String,
    val albumKeySnapshot: String,
    val albumNameSnapshot: String,
    val artistsSnapshotJson: String,
    val startedAtMs: Long,
    val hourOfDay: Int,
    val listenedMs: Long,
    val isHiRes: Boolean
)

@Dao
interface PlayEventDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(event: PlayEventEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(events: List<PlayEventEntity>): List<Long>

    @Query(
        "UPDATE play_events SET " +
            "trackFingerprint = :trackFingerprint, " +
            "semanticKey = :semanticKey, " +
            "titleSnapshot = :titleSnapshot, " +
            "albumKeySnapshot = :albumKeySnapshot, " +
            "albumNameSnapshot = :albumNameSnapshot, " +
            "artistsSnapshotJson = :artistsSnapshotJson, " +
            "startedAtMs = :startedAtMs, " +
            "hourOfDay = :hourOfDay, " +
            "listenedMs = :listenedMs, " +
            "trackDurationMs = :trackDurationMs, " +
            "isValidPlay = :isValidPlay, " +
            "isHiRes = :isHiRes, " +
            "isManualSelection = :isManualSelection, " +
            "endReason = :endReason " +
            "WHERE eventUuid = :eventUuid"
    )
    suspend fun updateByUuid(
        eventUuid: String,
        trackFingerprint: String,
        semanticKey: String,
        titleSnapshot: String,
        albumKeySnapshot: String,
        albumNameSnapshot: String,
        artistsSnapshotJson: String,
        startedAtMs: Long,
        hourOfDay: Int,
        listenedMs: Long,
        trackDurationMs: Long,
        isValidPlay: Boolean,
        isHiRes: Boolean,
        isManualSelection: Boolean,
        endReason: String
    ): Int

    @Transaction
    suspend fun upsertByUuid(event: PlayEventEntity) {
        if (insert(event) == -1L) {
            updateByUuid(
                eventUuid = event.eventUuid,
                trackFingerprint = event.trackFingerprint,
                semanticKey = event.semanticKey,
                titleSnapshot = event.titleSnapshot,
                albumKeySnapshot = event.albumKeySnapshot,
                albumNameSnapshot = event.albumNameSnapshot,
                artistsSnapshotJson = event.artistsSnapshotJson,
                startedAtMs = event.startedAtMs,
                hourOfDay = event.hourOfDay,
                listenedMs = event.listenedMs,
                trackDurationMs = event.trackDurationMs,
                isValidPlay = event.isValidPlay,
                isHiRes = event.isHiRes,
                isManualSelection = event.isManualSelection,
                endReason = event.endReason
            )
        }
    }

    @Query("SELECT * FROM play_events ORDER BY startedAtMs ASC, id ASC")
    fun observeAll(): Flow<List<PlayEventEntity>>

    @Query("SELECT * FROM play_events WHERE isValidPlay = 1 ORDER BY startedAtMs ASC, id ASC")
    fun observeAllValid(): Flow<List<PlayEventEntity>>

    @Query(
        "SELECT * FROM play_events WHERE startedAtMs >= :startMs AND startedAtMs < :endMs " +
            "ORDER BY startedAtMs ASC, id ASC"
    )
    fun observeBetween(startMs: Long, endMs: Long): Flow<List<PlayEventEntity>>

    @Query(
        "SELECT * FROM play_events WHERE isValidPlay = 1 AND startedAtMs >= :startMs " +
            "ORDER BY startedAtMs ASC, id ASC"
    )
    fun observeValidFrom(startMs: Long): Flow<List<PlayEventEntity>>

    @Query(
        "SELECT * FROM play_events WHERE isValidPlay = 1 AND startedAtMs >= :startMs " +
            "AND startedAtMs < :endMs ORDER BY startedAtMs ASC, id ASC"
    )
    fun observeValidBetween(startMs: Long, endMs: Long): Flow<List<PlayEventEntity>>

    @Query(
        "SELECT trackFingerprint, semanticKey, titleSnapshot, albumKeySnapshot, " +
            "albumNameSnapshot, artistsSnapshotJson, startedAtMs, hourOfDay, listenedMs, isHiRes " +
            "FROM play_events WHERE isValidPlay = 1 ORDER BY startedAtMs ASC, id ASC"
    )
    fun observeAllValidStats(): Flow<List<PlayEventStatsProjection>>

    @Query(
        "SELECT trackFingerprint, semanticKey, titleSnapshot, albumKeySnapshot, " +
            "albumNameSnapshot, artistsSnapshotJson, startedAtMs, hourOfDay, listenedMs, isHiRes " +
            "FROM play_events WHERE isValidPlay = 1 AND startedAtMs >= :startMs " +
            "ORDER BY startedAtMs ASC, id ASC"
    )
    fun observeValidStatsFrom(startMs: Long): Flow<List<PlayEventStatsProjection>>

    @Query(
        "SELECT trackFingerprint, semanticKey, titleSnapshot, albumKeySnapshot, " +
            "albumNameSnapshot, artistsSnapshotJson, startedAtMs, hourOfDay, listenedMs, isHiRes " +
            "FROM play_events WHERE isValidPlay = 1 AND startedAtMs >= :startMs " +
            "AND startedAtMs < :endMs ORDER BY startedAtMs ASC, id ASC"
    )
    fun observeValidStatsBetween(startMs: Long, endMs: Long): Flow<List<PlayEventStatsProjection>>

    @Query(
        "SELECT trackFingerprint, semanticKey, titleSnapshot, albumKeySnapshot, " +
            "albumNameSnapshot, artistsSnapshotJson, startedAtMs, hourOfDay, listenedMs, isHiRes " +
            "FROM play_events WHERE isValidPlay = 1 AND startedAtMs >= :startMs " +
            "AND startedAtMs < :endMs ORDER BY startedAtMs ASC, id ASC"
    )
    suspend fun getValidStatsBetween(startMs: Long, endMs: Long): List<PlayEventStatsProjection>

    @Query("SELECT * FROM play_events ORDER BY startedAtMs ASC, id ASC")
    suspend fun getAll(): List<PlayEventEntity>

    @Query("SELECT * FROM play_events WHERE id > :afterId ORDER BY id ASC LIMIT :limit")
    suspend fun getAfterId(afterId: Long, limit: Int): List<PlayEventEntity>

    @Query("SELECT * FROM play_events WHERE eventUuid = :eventUuid LIMIT 1")
    suspend fun getByUuid(eventUuid: String): PlayEventEntity?

    @Query(
        "SELECT trackFingerprint, semanticKey, startedAtMs, isValidPlay, isManualSelection, " +
            "endReason, listenedMs " +
            "FROM play_events WHERE startedAtMs >= :sinceMs"
    )
    suspend fun getSmartPickSignals(sinceMs: Long): List<PlaySignalProjection>

    @Query(
        "DELETE FROM play_events WHERE isValidPlay = 0 AND isManualSelection = 0 " +
            "AND startedAtMs < :cutoffMs"
    )
    suspend fun pruneExpiredTransientEvents(cutoffMs: Long): Int
}
