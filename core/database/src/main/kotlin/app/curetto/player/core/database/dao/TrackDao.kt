package app.curetto.player.core.database.dao

import androidx.paging.PagingSource
import androidx.room3.ColumnTypeConverters
import androidx.room3.Dao
import androidx.room3.DaoReturnTypeConverters
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import androidx.room3.paging.PagingSourceDaoReturnTypeConverter
import app.curetto.player.core.database.StringListConverter
import app.curetto.player.core.database.entity.TrackEntity
import app.curetto.player.core.database.model.TrackScanState
import app.curetto.player.core.database.model.TrackSummaryProjection
import kotlinx.coroutines.flow.Flow

/** Keeps each bulk `IN (:fileIds)` query or delete well inside SQLite's bound-variable limit. */
private const val ID_CHUNK_SIZE = 500

private const val TRACK_SUMMARY_COLUMNS =
    "fileId, trackFingerprint, semanticKey, contentUri, relativePath, fileName, " +
        "title, sortKey, artistSortKey, albumKey, albumName, albumArtists, artists, " +
        "genres, year, " +
        "trackNumber, discNumber, durationMs, format, sampleRate, bitRate, bitDepth, " +
        "hasArtwork, isHiRes, dateAddedMs, isExcluded, isForceIncluded"

private const val TRACK_BRIDGE_COLUMNS =
    "trackFingerprint, semanticKey, title, artists, albumName, sortKey, fileName, " +
        "artistSortKey, isExcluded"

private const val CANONICAL_SORT_COLUMNS =
    "titleSortCategory, titleOrderKey, titleSectionKey, " +
        "artistSortCategory, artistOrderKey, artistSectionKey"

private const val VISIBLE_TRACK_FILTER = "(isExcluded = 0 OR isForceIncluded = 1)"

private const val ARTISTS_SEARCH_TEXT_SQL =
    "(CASE WHEN artists LIKE '[\"%\"]' THEN " +
        "replace(replace(replace(" +
        "substr(artists, 3, length(artists) - 4), '\",\"', char(31)), " +
        "'\\\"', '\"'), '\\\\', '\\') " +
        "ELSE '' END)"

private const val ALBUM_ARTISTS_SEARCH_TEXT_SQL =
    "(CASE WHEN albumArtists LIKE '[\"%\"]' THEN " +
        "replace(replace(replace(" +
        "substr(albumArtists, 3, length(albumArtists) - 4), '\",\"', char(31)), " +
        "'\\\"', '\"'), '\\\\', '\\') " +
        "ELSE '' END)"

private const val TRACK_LIKE_SEARCH_FILTER =
    "(:escapedQuery = '' " +
        "OR title COLLATE NOCASE LIKE '%' || :escapedQuery || '%' ESCAPE '\\' " +
        "OR albumName COLLATE NOCASE LIKE '%' || :escapedQuery || '%' ESCAPE '\\' " +
        "OR fileName COLLATE NOCASE LIKE '%' || :escapedQuery || '%' ESCAPE '\\' " +
        "OR " + ARTISTS_SEARCH_TEXT_SQL +
        " COLLATE NOCASE LIKE '%' || :escapedQuery || '%' ESCAPE '\\' " +
        "OR " + ALBUM_ARTISTS_SEARCH_TEXT_SQL +
        " COLLATE NOCASE LIKE '%' || :escapedQuery || '%' ESCAPE '\\')"

private const val SHORT_LIKE_FILTER_1 =
    "(:shortQuery1 = '' " +
        "OR title COLLATE NOCASE LIKE '%' || :shortQuery1 || '%' ESCAPE '\\' " +
        "OR albumName COLLATE NOCASE LIKE '%' || :shortQuery1 || '%' ESCAPE '\\' " +
        "OR fileName COLLATE NOCASE LIKE '%' || :shortQuery1 || '%' ESCAPE '\\' " +
        "OR " + ARTISTS_SEARCH_TEXT_SQL +
        " COLLATE NOCASE LIKE '%' || :shortQuery1 || '%' ESCAPE '\\' " +
        "OR " + ALBUM_ARTISTS_SEARCH_TEXT_SQL +
        " COLLATE NOCASE LIKE '%' || :shortQuery1 || '%' ESCAPE '\\' " +
        "OR COALESCE(sortKey, '') COLLATE NOCASE " +
        "LIKE '%' || :shortQuery1 || '%' ESCAPE '\\' " +
        "OR COALESCE(artistSortKey, '') COLLATE NOCASE " +
        "LIKE '%' || :shortQuery1 || '%' ESCAPE '\\')"

private const val SHORT_LIKE_FILTER_2 =
    "(:shortQuery2 = '' " +
        "OR title COLLATE NOCASE LIKE '%' || :shortQuery2 || '%' ESCAPE '\\' " +
        "OR albumName COLLATE NOCASE LIKE '%' || :shortQuery2 || '%' ESCAPE '\\' " +
        "OR fileName COLLATE NOCASE LIKE '%' || :shortQuery2 || '%' ESCAPE '\\' " +
        "OR " + ARTISTS_SEARCH_TEXT_SQL +
        " COLLATE NOCASE LIKE '%' || :shortQuery2 || '%' ESCAPE '\\' " +
        "OR " + ALBUM_ARTISTS_SEARCH_TEXT_SQL +
        " COLLATE NOCASE LIKE '%' || :shortQuery2 || '%' ESCAPE '\\' " +
        "OR COALESCE(sortKey, '') COLLATE NOCASE " +
        "LIKE '%' || :shortQuery2 || '%' ESCAPE '\\' " +
        "OR COALESCE(artistSortKey, '') COLLATE NOCASE " +
        "LIKE '%' || :shortQuery2 || '%' ESCAPE '\\')"

private const val TRACK_SEARCH_FILTER =
    "(:ftsQuery = '' OR fileId IN (" +
        "SELECT rowid FROM tracks_fts WHERE tracks_fts MATCH :ftsQuery" +
        ")) AND " + SHORT_LIKE_FILTER_1 + " AND " + SHORT_LIKE_FILTER_2

private const val DEFAULT_TITLE_ORDER_BY =
    " ORDER BY titleSortCategory ASC, titleOrderKey ASC, fileId ASC"

/**
 * Single canonical ORDER BY shared by the paged songs list, its playback queue, locate queries,
 * and section-start queries. Uses precomputed [app.curetto.player.core.model.JapaneseSortText]
 * canonical columns so SQLite ordering always agrees with `songsSectionKeyFor`.
 */
private const val TRACK_SORT_ORDER_BY =
    " ORDER BY " +
        "CASE " +
        "WHEN :sortField = 'TITLE' AND :ascending = 1 THEN titleSortCategory " +
        "WHEN :sortField = 'ARTIST' AND :ascending = 1 THEN artistSortCategory " +
        "ELSE 0 END ASC, " +
        "CASE " +
        "WHEN :sortField = 'TITLE' AND :ascending = 0 THEN titleSortCategory " +
        "WHEN :sortField = 'ARTIST' AND :ascending = 0 THEN artistSortCategory " +
        "ELSE 0 END DESC, " +
        "CASE WHEN :sortField = 'TITLE' AND :ascending = 1 THEN titleOrderKey END ASC, " +
        "CASE WHEN :sortField = 'TITLE' AND :ascending = 0 THEN titleOrderKey END DESC, " +
        "CASE WHEN :sortField = 'ARTIST' AND :ascending = 1 THEN artistOrderKey END ASC, " +
        "CASE WHEN :sortField = 'ARTIST' AND :ascending = 0 THEN artistOrderKey END DESC, " +
        "CASE WHEN :sortField = 'ALBUM' AND :ascending = 1 " +
        "THEN lower(trim(albumName)) END ASC, " +
        "CASE WHEN :sortField = 'ALBUM' AND :ascending = 0 " +
        "THEN lower(trim(albumName)) END DESC, " +
        "CASE WHEN :sortField = 'ALBUM' AND :ascending = 1 THEN albumName END ASC, " +
        "CASE WHEN :sortField = 'ALBUM' AND :ascending = 0 THEN albumName END DESC, " +
        "CASE WHEN :sortField = 'DATE_ADDED' AND :ascending = 1 THEN dateAddedMs END ASC, " +
        "CASE WHEN :sortField = 'DATE_ADDED' AND :ascending = 0 THEN dateAddedMs END DESC, " +
        "CASE WHEN :sortField = 'DURATION' AND :ascending = 1 THEN durationMs END ASC, " +
        "CASE WHEN :sortField = 'DURATION' AND :ascending = 0 THEN durationMs END DESC, " +
        "CASE WHEN :sortField = 'ARTIST' THEN lower(trim(albumName)) END ASC, " +
        "CASE WHEN :sortField = 'ARTIST' THEN albumName END ASC, " +
        "CASE WHEN :sortField = 'ARTIST' OR :sortField = 'ALBUM' " +
        "THEN COALESCE(discNumber, 2147483647) END ASC, " +
        "CASE WHEN :sortField = 'ARTIST' OR :sortField = 'ALBUM' " +
        "THEN COALESCE(trackNumber, 2147483647) END ASC, " +
        "titleOrderKey ASC, " +
        "fileId ASC"

private const val SECTION_GROUP_SQL =
    "CASE " +
        "WHEN :sortField = 'TITLE' THEN titleSectionKey " +
        "WHEN :sortField = 'ARTIST' THEN artistSectionKey " +
        "WHEN :sortField = 'ALBUM' THEN lower(trim(albumName)) " +
        "ELSE NULL END"

private const val SECTION_LABEL_SQL =
    "CASE " +
        "WHEN :sortField = 'TITLE' THEN titleSectionKey " +
        "WHEN :sortField = 'ARTIST' THEN artistSectionKey " +
        "WHEN :sortField = 'ALBUM' THEN trim(albumName) " +
        "ELSE NULL END"

/** Paged track row carrying the inline section header computed over the full sorted query. */
@ColumnTypeConverters(StringListConverter::class)
data class TrackPagedRow(
    val fileId: Long,
    val trackFingerprint: String,
    val semanticKey: String,
    val contentUri: String,
    val relativePath: String,
    val fileName: String,
    val title: String,
    val sortKey: String?,
    val artistSortKey: String?,
    val albumKey: String,
    val albumName: String,
    val albumArtists: List<String>,
    val artists: List<String>,
    val genres: List<String>,
    val year: Int?,
    val trackNumber: Int?,
    val discNumber: Int?,
    val durationMs: Long,
    val format: String,
    val sampleRate: Int,
    val bitRate: Int,
    val bitDepth: Int,
    val hasArtwork: Boolean,
    val isHiRes: Boolean,
    val dateAddedMs: Long,
    val isExcluded: Boolean,
    val isForceIncluded: Boolean,
    val sectionHeader: String?
)

/** Minimal row needed to derive 1:1 track indices and section starts. */
data class TrackSectionRow(
    val fileId: Long,
    val trackFingerprint: String,
    val titleSectionKey: String,
    val artistSectionKey: String
)

/** Only the genres column, so the genre list never loads a full track projection. */
@ColumnTypeConverters(StringListConverter::class)
data class TrackGenresRow(val genres: List<String>)

/** Minimal row needed by a scan to skip unchanged files without loading full entities. */
@ColumnTypeConverters(StringListConverter::class)
data class TrackScanRow(
    val fileId: Long,
    val trackFingerprint: String,
    val semanticKey: String,
    val relativePath: String,
    val fileName: String,
    val title: String,
    val sortKey: String?,
    val needsSortKey: Boolean,
    val artistSortKey: String?,
    val titleSortCategory: Int,
    val titleOrderKey: String,
    val titleSectionKey: String,
    val artistSortCategory: Int,
    val artistOrderKey: String,
    val artistSectionKey: String,
    val artists: List<String>,
    val durationMs: Long,
    val isExcluded: Boolean,
    val isForceIncluded: Boolean,
    val externalLrcUri: String?,
    val excludedByRuleId: Long?,
    val dateModifiedSec: Long,
    val sizeBytes: Long
)

/** Minimal row needed to re-apply filter rules without loading full entities. */
@ColumnTypeConverters(StringListConverter::class)
data class TrackFilterRow(
    val fileId: Long,
    val trackFingerprint: String,
    val title: String,
    val fileName: String,
    val relativePath: String,
    val artists: List<String>,
    val durationMs: Long,
    val isExcluded: Boolean,
    val excludedByRuleId: Long?,
    val isForceIncluded: Boolean
)

/** Minimal row served over the sort-key bridge IPC surface; never selects embeddedLyrics. */
@ColumnTypeConverters(StringListConverter::class)
data class TrackSortKeyBridgeRow(
    val trackFingerprint: String,
    val semanticKey: String,
    val title: String,
    val artists: List<String>,
    val albumName: String,
    val sortKey: String?,
    val fileName: String,
    val artistSortKey: String?,
    val isExcluded: Boolean
)

/** Minimal row for library storage, format, and quality statistics. */
data class TrackStorageRow(
    val format: String,
    val sampleRate: Int,
    val bitRate: Int,
    val bitDepth: Int,
    val isHiRes: Boolean,
    val sizeBytes: Long,
    val durationMs: Long,
    val isExcluded: Boolean,
    val isForceIncluded: Boolean
)

/** Minimal columns needed to resolve lyrics reactively for the active track. */
data class TrackLyricsSourceRow(val externalLrcUri: String?, val embeddedLyrics: String?)

@Dao
@DaoReturnTypeConverters(PagingSourceDaoReturnTypeConverter::class)
interface TrackDao {
    @Query("SELECT * FROM tracks" + DEFAULT_TITLE_ORDER_BY)
    suspend fun getAllEntities(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE fileId = :fileId LIMIT 1")
    suspend fun getEntity(fileId: Long): TrackEntity?

    @Query("SELECT externalLrcUri, embeddedLyrics FROM tracks WHERE fileId = :fileId LIMIT 1")
    fun observeLyricsSource(fileId: Long): Flow<TrackLyricsSourceRow?>

    @Query("SELECT fileId, dateModifiedSec, sizeBytes FROM tracks")
    suspend fun getScanStates(): List<TrackScanState>

    @Query(
        "SELECT fileId, trackFingerprint, semanticKey, relativePath, fileName, title, " +
            "sortKey, needsSortKey, artistSortKey, " + CANONICAL_SORT_COLUMNS + ", " +
            "artists, durationMs, isExcluded, isForceIncluded, externalLrcUri, " +
            "excludedByRuleId, dateModifiedSec, sizeBytes FROM tracks"
    )
    suspend fun getScanRows(): List<TrackScanRow>

    @Query(
        "SELECT fileId, trackFingerprint, title, fileName, relativePath, artists, " +
            "durationMs, isExcluded, excludedByRuleId, isForceIncluded FROM tracks"
    )
    suspend fun getFilterRows(): List<TrackFilterRow>

    @Query("SELECT * FROM tracks WHERE trackFingerprint = :fingerprint LIMIT 1")
    suspend fun findByFingerprint(fingerprint: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE semanticKey = :semanticKey")
    suspend fun findBySemanticKey(semanticKey: String): List<TrackEntity>

    @Query(
        "SELECT COUNT(*) FROM tracks " +
            "WHERE needsSortKey = 1 OR sortKey IS NULL OR sortKey = ''"
    )
    suspend fun countMissingSortKeys(): Int

    @Query(
        "SELECT COUNT(*) FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            " AND (needsSortKey = 1 OR sortKey IS NULL OR sortKey = '')"
    )
    suspend fun countMissingVisibleSortKeys(): Int

    @Query(
        "SELECT " + TRACK_BRIDGE_COLUMNS + " FROM tracks " +
            "WHERE needsSortKey = 1 OR sortKey IS NULL OR sortKey = '' " +
            "ORDER BY title COLLATE NOCASE, fileId LIMIT :limit OFFSET :offset"
    )
    suspend fun getMissingSortKeyTracks(limit: Int, offset: Int): List<TrackSortKeyBridgeRow>

    @Query(
        "SELECT " + TRACK_BRIDGE_COLUMNS + " FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            " AND (needsSortKey = 1 OR sortKey IS NULL OR sortKey = '') " +
            "ORDER BY title COLLATE NOCASE, fileId LIMIT :limit OFFSET :offset"
    )
    suspend fun getMissingVisibleSortKeyTracks(limit: Int, offset: Int): List<TrackSortKeyBridgeRow>

    @Query("SELECT COUNT(*) FROM tracks")
    suspend fun countAllTracks(): Int

    @Query(
        "SELECT " + TRACK_BRIDGE_COLUMNS + " FROM tracks " +
            "ORDER BY title COLLATE NOCASE, fileId LIMIT :limit OFFSET :offset"
    )
    suspend fun getAllTracksPaged(limit: Int, offset: Int): List<TrackSortKeyBridgeRow>

    @Query("SELECT COUNT(*) FROM tracks WHERE " + VISIBLE_TRACK_FILTER)
    suspend fun countVisibleTracks(): Int

    @Query(
        "SELECT " + TRACK_BRIDGE_COLUMNS + " FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            " ORDER BY title COLLATE NOCASE, fileId LIMIT :limit OFFSET :offset"
    )
    suspend fun getVisibleTracksPaged(limit: Int, offset: Int): List<TrackSortKeyBridgeRow>

    @Query(
        "SELECT " + TRACK_BRIDGE_COLUMNS + " FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            " AND " + TRACK_LIKE_SEARCH_FILTER +
            " ORDER BY title COLLATE NOCASE, fileId ASC LIMIT :limit"
    )
    suspend fun searchTracks(escapedQuery: String, limit: Int): List<TrackSortKeyBridgeRow>

    @Upsert
    suspend fun upsert(entity: TrackEntity)

    @Upsert
    suspend fun upsertAll(entities: List<TrackEntity>)

    /**
     * Deletes the given tracks in chunks inside one transaction so large lists never overflow
     * SQLite's bound-variable limit.
     */
    @Transaction
    suspend fun deleteByIds(fileIds: List<Long>) {
        if (fileIds.isEmpty()) return
        for (chunk in fileIds.chunked(ID_CHUNK_SIZE)) {
            deleteByIdsChunk(chunk)
        }
    }

    @Query("DELETE FROM tracks WHERE fileId IN (:fileIds)")
    suspend fun deleteByIdsChunk(fileIds: List<Long>)

    @Query("DELETE FROM tracks")
    suspend fun deleteAll()

    @Query(
        "UPDATE tracks SET isExcluded = :isExcluded, excludedByRuleId = :ruleId " +
            "WHERE fileId = :fileId"
    )
    suspend fun updateExclusionState(fileId: Long, isExcluded: Boolean, ruleId: Long?)

    @Query(
        "UPDATE tracks SET isExcluded = :isExcluded, excludedByRuleId = :ruleId, " +
            "isForceIncluded = :isForceIncluded WHERE fileId = :fileId"
    )
    suspend fun updateFilterState(
        fileId: Long,
        isExcluded: Boolean,
        ruleId: Long?,
        isForceIncluded: Boolean
    )

    @Query(
        "UPDATE tracks SET externalLrcUri = :externalLrcUri, sortKey = :sortKey, " +
            "artistSortKey = :artistSortKey, needsSortKey = :needsSortKey, " +
            "titleSortCategory = :titleSortCategory, titleOrderKey = :titleOrderKey, " +
            "titleSectionKey = :titleSectionKey, artistSortCategory = :artistSortCategory, " +
            "artistOrderKey = :artistOrderKey, artistSectionKey = :artistSectionKey, " +
            "isExcluded = :isExcluded, excludedByRuleId = :excludedByRuleId, " +
            "isForceIncluded = :isForceIncluded WHERE fileId = :fileId"
    )
    suspend fun updateUnchangedTrackState(
        fileId: Long,
        externalLrcUri: String?,
        sortKey: String?,
        artistSortKey: String?,
        needsSortKey: Boolean,
        titleSortCategory: Int,
        titleOrderKey: String,
        titleSectionKey: String,
        artistSortCategory: Int,
        artistOrderKey: String,
        artistSectionKey: String,
        isExcluded: Boolean,
        excludedByRuleId: Long?,
        isForceIncluded: Boolean
    )

    @Query(
        "UPDATE tracks SET isForceIncluded = :forceIncluded " +
            "WHERE trackFingerprint = :fingerprint"
    )
    suspend fun setForceIncludedByFingerprint(fingerprint: String, forceIncluded: Boolean)

    @Query("UPDATE tracks SET externalLrcUri = :uri WHERE fileId = :fileId")
    suspend fun setExternalLrcUri(fileId: Long, uri: String?)

    @Query(
        "SELECT " + TRACK_SUMMARY_COLUMNS + " FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            " AND " + TRACK_SEARCH_FILTER + DEFAULT_TITLE_ORDER_BY
    )
    fun observeVisibleTracks(
        ftsQuery: String,
        shortQuery1: String,
        shortQuery2: String
    ): Flow<List<TrackSummaryProjection>>

    @Query(
        "SELECT " + TRACK_SUMMARY_COLUMNS + " FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            DEFAULT_TITLE_ORDER_BY
    )
    fun observeVisibleTrackProjections(): Flow<List<TrackSummaryProjection>>

    @Query("SELECT " + TRACK_SUMMARY_COLUMNS + " FROM tracks" + DEFAULT_TITLE_ORDER_BY)
    fun observeAllTrackProjections(): Flow<List<TrackSummaryProjection>>

    @Query(
        "SELECT " + TRACK_SUMMARY_COLUMNS + " FROM tracks " +
            "WHERE isExcluded = 1 AND isForceIncluded = 0" + DEFAULT_TITLE_ORDER_BY
    )
    fun observeExcludedTrackProjections(): Flow<List<TrackSummaryProjection>>

    @Query(
        "SELECT " + TRACK_SUMMARY_COLUMNS + " FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            DEFAULT_TITLE_ORDER_BY
    )
    suspend fun getVisibleTracks(): List<TrackSummaryProjection>

    /** Loads visible projections for [fileIds] in chunks to respect SQLite variable limits. */
    @Transaction
    suspend fun getVisibleTrackProjectionsByIds(fileIds: List<Long>): List<TrackSummaryProjection> {
        if (fileIds.isEmpty()) return emptyList()
        val distinctIds = fileIds.distinct()
        val result = ArrayList<TrackSummaryProjection>(distinctIds.size)
        for (chunk in distinctIds.chunked(ID_CHUNK_SIZE)) {
            result.addAll(getVisibleTrackProjectionsByIdsChunk(chunk))
        }
        return result
    }

    @Query(
        "SELECT " + TRACK_SUMMARY_COLUMNS + " FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            " AND fileId IN (:fileIds)"
    )
    suspend fun getVisibleTrackProjectionsByIdsChunk(
        fileIds: List<Long>
    ): List<TrackSummaryProjection>

    @Query(
        "WITH filtered AS (" +
            "SELECT " + TRACK_SUMMARY_COLUMNS + ", " + CANONICAL_SORT_COLUMNS + ", " +
            SECTION_GROUP_SQL + " AS sectionGroup, " +
            SECTION_LABEL_SQL + " AS sectionLabel " +
            "FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            " AND " + TRACK_SEARCH_FILTER +
            "), windowed AS (" +
            "SELECT " + TRACK_SUMMARY_COLUMNS + ", " + CANONICAL_SORT_COLUMNS + ", " +
            "sectionGroup, sectionLabel, " +
            "LAG(sectionGroup) OVER (" + TRACK_SORT_ORDER_BY + ") AS prevSectionGroup " +
            "FROM filtered" +
            ") " +
            "SELECT " + TRACK_SUMMARY_COLUMNS + ", " +
            "CASE " +
            "WHEN sectionGroup IS NULL THEN NULL " +
            "WHEN prevSectionGroup IS NULL OR sectionGroup != prevSectionGroup THEN sectionLabel " +
            "ELSE NULL END AS sectionHeader " +
            "FROM windowed" + TRACK_SORT_ORDER_BY
    )
    fun pagingVisibleTracks(
        ftsQuery: String,
        shortQuery1: String,
        shortQuery2: String,
        sortField: String,
        ascending: Int
    ): PagingSource<Int, TrackPagedRow>

    @Query(
        "SELECT " + TRACK_SUMMARY_COLUMNS + " FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            " AND " + TRACK_SEARCH_FILTER + TRACK_SORT_ORDER_BY
    )
    suspend fun getVisibleTracksFiltered(
        ftsQuery: String,
        shortQuery1: String,
        shortQuery2: String,
        sortField: String,
        ascending: Int
    ): List<TrackSummaryProjection>

    @Query(
        "SELECT fileId FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            " AND " + TRACK_SEARCH_FILTER + TRACK_SORT_ORDER_BY
    )
    suspend fun getVisibleTrackIdsFiltered(
        ftsQuery: String,
        shortQuery1: String,
        shortQuery2: String,
        sortField: String,
        ascending: Int
    ): List<Long>

    @Query(
        "SELECT fileId, trackFingerprint, titleSectionKey, artistSectionKey " +
            "FROM tracks WHERE " + VISIBLE_TRACK_FILTER +
            " AND " + TRACK_SEARCH_FILTER + TRACK_SORT_ORDER_BY
    )
    suspend fun getVisibleSectionRows(
        ftsQuery: String,
        shortQuery1: String,
        shortQuery2: String,
        sortField: String,
        ascending: Int
    ): List<TrackSectionRow>

    @Query("SELECT COUNT(*) FROM tracks WHERE " + VISIBLE_TRACK_FILTER)
    fun observeVisibleTrackCount(): Flow<Int>

    @Query("SELECT genres FROM tracks WHERE " + VISIBLE_TRACK_FILTER)
    fun observeVisibleGenres(): Flow<List<TrackGenresRow>>

    @Query(
        "SELECT format, sampleRate, bitRate, bitDepth, isHiRes, sizeBytes, durationMs, " +
            "isExcluded, isForceIncluded FROM tracks"
    )
    fun observeStorageRows(): Flow<List<TrackStorageRow>>

    @Query("SELECT " + TRACK_SUMMARY_COLUMNS + " FROM tracks" + DEFAULT_TITLE_ORDER_BY)
    suspend fun getAllTrackProjections(): List<TrackSummaryProjection>
}
