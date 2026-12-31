package app.curetto.player.core.database

import androidx.room3.RoomRawQuery

private const val TRACK_SUMMARY_COLUMNS =
    "fileId, trackFingerprint, semanticKey, contentUri, relativePath, fileName, " +
        "title, sortKey, artistSortKey, albumKey, albumName, albumArtists, artists, " +
        "genres, year, " +
        "trackNumber, discNumber, durationMs, format, sampleRate, bitRate, bitDepth, " +
        "hasArtwork, isHiRes, dateAddedMs, isExcluded, isForceIncluded"

private const val TRACK_BRIDGE_COLUMNS =
    "fileId, trackFingerprint, semanticKey, title, artists, albumName, sortKey, fileName, " +
        "artistSortKey, isExcluded"

private const val CANONICAL_SORT_COLUMNS =
    "titleSortCategory, titleOrderKey, titleSectionKey, " +
        "artistSortCategory, artistOrderKey, artistSectionKey"

private const val VISIBLE_TRACK_FILTER = "(isExcluded = 0 OR isForceIncluded = 1)"

private const val FLAT_AND_THRESHOLD = 16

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

internal sealed interface SearchSqlBinding {
    data class Text(val value: String) : SearchSqlBinding
    data class Integer(val value: Long) : SearchSqlBinding
}

internal data class BuiltSearchSql(val sql: String, val bindings: List<SearchSqlBinding>) {
    fun toRoomRawQuery(): RoomRawQuery = RoomRawQuery(
        sql = sql,
        onBindStatement = { statement ->
            bindings.forEachIndexed { index, binding ->
                val bindIndex = index + 1
                when (binding) {
                    is SearchSqlBinding.Text -> statement.bindText(bindIndex, binding.value)
                    is SearchSqlBinding.Integer -> statement.bindLong(bindIndex, binding.value)
                }
            }
        }
    )
}

fun pagingVisibleTracksQuery(
    parsed: ParsedTrackSearchQuery,
    sortField: String,
    ascending: Boolean
): RoomRawQuery = buildPagingVisibleTracksSql(parsed, sortField, ascending).toRoomRawQuery()

fun visibleTracksFilteredQuery(
    parsed: ParsedTrackSearchQuery,
    sortField: String,
    ascending: Boolean
): RoomRawQuery = buildVisibleTracksFilteredSql(parsed, sortField, ascending).toRoomRawQuery()

fun visibleSectionRowsQuery(
    parsed: ParsedTrackSearchQuery,
    sortField: String,
    ascending: Boolean
): RoomRawQuery = buildVisibleSectionRowsSql(parsed, sortField, ascending).toRoomRawQuery()

fun bridgeSearchTracksQuery(
    parsed: ParsedTrackSearchQuery,
    includeExcluded: Boolean,
    limit: Int
): RoomRawQuery = buildBridgeSearchTracksSql(parsed, includeExcluded, limit).toRoomRawQuery()

internal fun buildPagingVisibleTracksSql(
    parsed: ParsedTrackSearchQuery,
    sortField: String,
    ascending: Boolean
): BuiltSearchSql {
    val bindings = ArrayList<SearchSqlBinding>()
    val searchClause = buildSearchClause(parsed, bindings)
    val orderBy = orderBySql(sortField, ascending)
    val sectionGroup = sectionGroupSql(sortField)
    val sectionLabel = sectionLabelSql(sortField)
    val sql = "WITH filtered AS (" +
        "SELECT $TRACK_SUMMARY_COLUMNS, $CANONICAL_SORT_COLUMNS, " +
        "$sectionGroup AS sectionGroup, $sectionLabel AS sectionLabel " +
        "FROM tracks WHERE $VISIBLE_TRACK_FILTER$searchClause" +
        "), windowed AS (" +
        "SELECT $TRACK_SUMMARY_COLUMNS, $CANONICAL_SORT_COLUMNS, " +
        "sectionGroup, sectionLabel, " +
        "LAG(sectionGroup) OVER ($orderBy) AS prevSectionGroup " +
        "FROM filtered" +
        ") " +
        "SELECT $TRACK_SUMMARY_COLUMNS, " +
        "CASE " +
        "WHEN sectionGroup IS NULL THEN NULL " +
        "WHEN prevSectionGroup IS NULL OR sectionGroup != prevSectionGroup THEN sectionLabel " +
        "ELSE NULL END AS sectionHeader " +
        "FROM windowed$orderBy"
    return BuiltSearchSql(sql = sql, bindings = bindings)
}

internal fun buildVisibleTracksFilteredSql(
    parsed: ParsedTrackSearchQuery,
    sortField: String,
    ascending: Boolean
): BuiltSearchSql {
    val bindings = ArrayList<SearchSqlBinding>()
    val searchClause = buildSearchClause(parsed, bindings)
    val orderBy = orderBySql(sortField, ascending)
    val sql = "SELECT $TRACK_SUMMARY_COLUMNS FROM tracks " +
        "WHERE $VISIBLE_TRACK_FILTER$searchClause$orderBy"
    return BuiltSearchSql(sql = sql, bindings = bindings)
}

internal fun buildVisibleSectionRowsSql(
    parsed: ParsedTrackSearchQuery,
    sortField: String,
    ascending: Boolean
): BuiltSearchSql {
    val bindings = ArrayList<SearchSqlBinding>()
    val searchClause = buildSearchClause(parsed, bindings)
    val orderBy = orderBySql(sortField, ascending)
    val sql = "SELECT fileId, trackFingerprint, titleSectionKey, artistSectionKey " +
        "FROM tracks WHERE $VISIBLE_TRACK_FILTER$searchClause$orderBy"
    return BuiltSearchSql(sql = sql, bindings = bindings)
}

internal fun buildBridgeSearchTracksSql(
    parsed: ParsedTrackSearchQuery,
    includeExcluded: Boolean,
    limit: Int
): BuiltSearchSql {
    val bindings = ArrayList<SearchSqlBinding>()
    val conditions = ArrayList<String>()
    if (!includeExcluded) {
        conditions.add(VISIBLE_TRACK_FILTER)
    }
    appendSearchPredicates(parsed, bindings, conditions)
    val whereClause = if (conditions.isEmpty()) {
        ""
    } else {
        " WHERE ${joinBalancedAnd(conditions)}"
    }
    val limitPlaceholder = "?${bindings.size + 1}"
    bindings.add(SearchSqlBinding.Integer(limit.toLong()))
    val sql = "SELECT $TRACK_BRIDGE_COLUMNS FROM tracks$whereClause " +
        "ORDER BY title COLLATE NOCASE, fileId ASC LIMIT $limitPlaceholder"
    return BuiltSearchSql(sql = sql, bindings = bindings)
}

private fun buildSearchClause(
    parsed: ParsedTrackSearchQuery,
    bindings: MutableList<SearchSqlBinding>
): String {
    val predicates = ArrayList<String>()
    appendSearchPredicates(parsed, bindings, predicates)
    return when {
        predicates.isEmpty() -> ""
        predicates.size <= FLAT_AND_THRESHOLD -> " AND ${joinBalancedAnd(predicates)}"
        else -> " AND (${joinBalancedAnd(predicates)})"
    }
}

private fun joinBalancedAnd(predicates: List<String>): String = when {
    predicates.isEmpty() -> ""
    predicates.size == 1 -> predicates[0]
    predicates.size <= FLAT_AND_THRESHOLD -> predicates.joinToString(separator = " AND ")
    else -> {
        val mid = predicates.size / 2
        val left = joinBalancedAnd(predicates.subList(0, mid))
        val right = joinBalancedAnd(predicates.subList(mid, predicates.size))
        "($left) AND ($right)"
    }
}

private fun appendSearchPredicates(
    parsed: ParsedTrackSearchQuery,
    bindings: MutableList<SearchSqlBinding>,
    predicates: MutableList<String>
) {
    if (parsed.ftsMatchQuery.isNotEmpty()) {
        val placeholder = "?${bindings.size + 1}"
        bindings.add(SearchSqlBinding.Text(parsed.ftsMatchQuery))
        predicates.add(
            "fileId IN (SELECT rowid FROM tracks_fts WHERE tracks_fts MATCH $placeholder)"
        )
    }
    for (group in parsed.shortTokenGroups) {
        if (group.isEmpty()) continue
        val variantClauses = ArrayList<String>(group.size)
        for (escapedVariant in group) {
            val placeholder = "?${bindings.size + 1}"
            bindings.add(SearchSqlBinding.Text("%$escapedVariant%"))
            variantClauses.add(
                "(" +
                    "title COLLATE NOCASE LIKE $placeholder ESCAPE '\\' " +
                    "OR albumName COLLATE NOCASE LIKE $placeholder ESCAPE '\\' " +
                    "OR fileName COLLATE NOCASE LIKE $placeholder ESCAPE '\\' " +
                    "OR $ARTISTS_SEARCH_TEXT_SQL COLLATE NOCASE LIKE $placeholder ESCAPE '\\' " +
                    "OR $ALBUM_ARTISTS_SEARCH_TEXT_SQL COLLATE NOCASE " +
                    "LIKE $placeholder ESCAPE '\\' " +
                    "OR COALESCE(sortKey, '') COLLATE NOCASE LIKE $placeholder ESCAPE '\\' " +
                    "OR COALESCE(artistSortKey, '') COLLATE NOCASE LIKE $placeholder ESCAPE '\\'" +
                    ")"
            )
        }
        predicates.add(
            if (variantClauses.size == 1) {
                variantClauses[0]
            } else {
                "(${variantClauses.joinToString(separator = " OR ")})"
            }
        )
    }
}

private fun orderBySql(sortField: String, ascending: Boolean): String {
    val direction = if (ascending) "ASC" else "DESC"
    return when (sortField) {
        "TITLE" ->
            " ORDER BY titleSortCategory $direction, titleOrderKey $direction, fileId ASC"
        "ARTIST" ->
            " ORDER BY artistSortCategory $direction, artistOrderKey $direction, " +
                "lower(trim(albumName)) ASC, albumName ASC, " +
                "COALESCE(discNumber, 2147483647) ASC, " +
                "COALESCE(trackNumber, 2147483647) ASC, " +
                "titleOrderKey ASC, fileId ASC"
        "ALBUM" ->
            " ORDER BY lower(trim(albumName)) $direction, albumName $direction, " +
                "COALESCE(discNumber, 2147483647) ASC, " +
                "COALESCE(trackNumber, 2147483647) ASC, " +
                "titleOrderKey ASC, fileId ASC"
        "DATE_ADDED" ->
            " ORDER BY dateAddedMs $direction, titleOrderKey ASC, fileId ASC"
        "DURATION" ->
            " ORDER BY durationMs $direction, titleOrderKey ASC, fileId ASC"
        else ->
            " ORDER BY titleOrderKey ASC, fileId ASC"
    }
}

private fun sectionGroupSql(sortField: String): String = when (sortField) {
    "TITLE" -> "titleSectionKey"
    "ARTIST" -> "artistSectionKey"
    "ALBUM" -> "lower(trim(albumName))"
    else -> "NULL"
}

private fun sectionLabelSql(sortField: String): String = when (sortField) {
    "TITLE" -> "titleSectionKey"
    "ARTIST" -> "artistSectionKey"
    "ALBUM" -> "trim(albumName)"
    else -> "NULL"
}
