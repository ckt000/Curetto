package app.curetto.player.core.database.entity

import androidx.room3.Entity
import androidx.room3.Fts5
import androidx.room3.FtsOptions

@Entity(tableName = "tracks_fts")
@Fts5(
    contentEntity = TrackEntity::class,
    contentRowId = "fileId",
    tokenizer = FtsOptions.TOKENIZER_TRIGRAM
)
data class TrackFtsEntity(
    val title: String,
    val albumName: String,
    val fileName: String,
    val artists: List<String>,
    val albumArtists: List<String>,
    val sortKey: String?,
    val artistSortKey: String?
)
