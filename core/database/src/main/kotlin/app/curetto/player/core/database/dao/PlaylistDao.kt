package app.curetto.player.core.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Update
import androidx.room3.Upsert
import app.curetto.player.core.database.entity.PlaylistEntity
import app.curetto.player.core.database.entity.PlaylistTrackEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY name COLLATE NOCASE")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists")
    suspend fun getAllPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlists WHERE id = :id LIMIT 1")
    suspend fun getPlaylist(id: Long): PlaylistEntity?

    @Query("SELECT * FROM playlists WHERE playlistUuid = :uuid LIMIT 1")
    suspend fun findByUuid(uuid: String): PlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Update
    suspend fun updatePlaylist(playlist: PlaylistEntity)

    @Query("UPDATE playlists SET name = :name, updatedAtMs = :updatedAtMs WHERE id = :id")
    suspend fun renamePlaylist(id: Long, name: String, updatedAtMs: Long): Int

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: Long)

    @Query(
        "SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY position ASC"
    )
    fun observeEntries(playlistId: Long): Flow<List<PlaylistTrackEntity>>

    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId ASC, position ASC")
    fun observeAllEntries(): Flow<List<PlaylistTrackEntity>>

    @Query(
        "SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY position ASC"
    )
    suspend fun getEntries(playlistId: Long): List<PlaylistTrackEntity>

    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId ASC, position ASC")
    suspend fun getAllEntries(): List<PlaylistTrackEntity>

    /**
     * Upserts on the `(playlistId, position)` primary key instead of replacing: `REPLACE` resolves
     * a conflict by deleting the row before inserting, and SQLite runs foreign key actions on rows
     * deleted that way, so an entry insert would silently drop any future table that depends on
     * `playlist_tracks`. `@Upsert` updates the conflicting row in place and never deletes.
     */
    @Upsert
    suspend fun insertEntry(entry: PlaylistTrackEntity)

    @Upsert
    suspend fun insertEntries(entries: List<PlaylistTrackEntity>)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun deleteEntries(playlistId: Long)

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun maxPosition(playlistId: Long): Int
}
