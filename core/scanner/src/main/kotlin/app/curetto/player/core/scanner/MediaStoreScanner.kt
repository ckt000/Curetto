package app.curetto.player.core.scanner

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import app.curetto.player.core.datastore.LocalDeviceStateStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One audio row read from MediaStore; optional columns are null on API 29. */
data class MediaStoreTrack(
    val fileId: Long,
    val displayName: String,
    val title: String?,
    val artist: String?,
    val album: String?,
    val albumArtist: String?,
    val genre: String?,
    val year: Int?,
    val trackNumber: Int?,
    val discNumber: Int?,
    val durationMs: Long,
    val bitRate: Int?,
    val relativePath: String,
    val dateAddedSec: Long,
    val dateModifiedSec: Long,
    val sizeBytes: Long,
    val mimeType: String?,
    val contentUri: String
)

/**
 * Splits MediaStore's `track` encoding (`disc * 1000 + track`, e.g. `2001` -> disc 2,
 * track 1) while preferring an explicit `disc_number` column when present (API 30+).
 */
internal fun parseMediaStoreTrackAndDisc(rawTrack: Int?, rawDisc: Int?): Pair<Int?, Int?> {
    val positiveTrack = rawTrack?.takeIf { it > 0 }
    val explicitDisc = rawDisc?.takeIf { it > 0 }
    val discFromTrack = positiveTrack?.takeIf { it >= 1000 }?.div(1000)?.takeIf { it > 0 }
    val trackNumber = positiveTrack
        ?.let { if (it >= 1000) it % 1000 else it }
        ?.takeIf { it > 0 }
    return trackNumber to (explicitDisc ?: discFromTrack)
}

/**
 * Queries MediaStore for the whitelisted audio files.
 *
 * The mandatory projection only uses columns available on API 29 (`_id`, `_display_name`,
 * `title`, `artist`, `album`, `year`, `track`, `duration`, `relative_path`, `date_added`,
 * `date_modified`, `_size`, `mime_type`). `genre`, `album_artist`, `disc_number` and `bitrate`
 * are added only on API 30+ where they exist (and remain optional/tag-derived on API 29).
 */
@Singleton
class MediaStoreScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val localDeviceStateStore: LocalDeviceStateStore
) {
    fun queryTracks(whitelistPaths: List<String>): List<MediaStoreTrack> {
        val prefixes = whitelistPaths
            .mapNotNull { LibraryPathMatcher.normalizeDirectoryPrefix(it) }
            .distinct()
        if (prefixes.isEmpty()) return emptyList()
        val projection = buildProjection()
        val selection = buildSelection(prefixes)
        val rows = ArrayList<MediaStoreTrack>()
        val cursor = context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection.first,
            selection.second,
            null
        ) ?: throw IOException("MediaStore query returned null cursor")
        cursor.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow("_id")
            val displayIndex = cursor.getColumnIndexOrThrow("_display_name")
            val titleIndex = cursor.getColumnIndexOrThrow("title")
            val artistIndex = cursor.getColumnIndexOrThrow("artist")
            val albumIndex = cursor.getColumnIndexOrThrow("album")
            val yearIndex = cursor.getColumnIndexOrThrow("year")
            val trackIndex = cursor.getColumnIndexOrThrow("track")
            val durationIndex = cursor.getColumnIndexOrThrow("duration")
            val relativeIndex = cursor.getColumnIndexOrThrow("relative_path")
            val dateAddedIndex = cursor.getColumnIndexOrThrow("date_added")
            val dateModifiedIndex = cursor.getColumnIndexOrThrow("date_modified")
            val sizeIndex = cursor.getColumnIndexOrThrow("_size")
            val mimeIndex = cursor.getColumnIndexOrThrow("mime_type")
            val genreIndex = cursor.getColumnIndex("genre")
            val albumArtistIndex = cursor.getColumnIndex("album_artist")
            val discIndex = cursor.getColumnIndex("disc_number")
            val bitrateIndex = cursor.getColumnIndex("bitrate")
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                val displayName = cursor.getStringOrNull(displayIndex) ?: "track_$id"
                val (trackNumber, discNumber) = parseMediaStoreTrackAndDisc(
                    rawTrack = cursor.getIntOrNull(trackIndex),
                    rawDisc = cursor.getIntOrNull(discIndex)
                )
                rows.add(
                    MediaStoreTrack(
                        fileId = id,
                        displayName = displayName,
                        title = cursor.getStringOrNull(titleIndex),
                        artist = cursor.getStringOrNull(artistIndex),
                        album = cursor.getStringOrNull(albumIndex),
                        albumArtist = cursor.getStringOrNull(albumArtistIndex),
                        genre = cursor.getStringOrNull(genreIndex),
                        year = cursor.getIntOrNull(yearIndex)?.takeIf { it > 0 },
                        trackNumber = trackNumber,
                        discNumber = discNumber,
                        durationMs = cursor.getLongOrNull(durationIndex) ?: 0L,
                        bitRate = cursor.getIntOrNull(bitrateIndex)?.takeIf { it > 0 },
                        relativePath = cursor.getStringOrNull(relativeIndex) ?: "",
                        dateAddedSec = cursor.getLongOrNull(dateAddedIndex) ?: 0L,
                        dateModifiedSec = cursor.getLongOrNull(dateModifiedIndex) ?: 0L,
                        sizeBytes = cursor.getLongOrNull(sizeIndex) ?: 0L,
                        mimeType = cursor.getStringOrNull(mimeIndex),
                        contentUri = ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            id
                        ).toString()
                    )
                )
            }
        }
        return rows
    }

    /**
     * Finds `.lrc` and `.ttml` files under the whitelist folders via `MediaStore.Files` and any
     * persisted SAF `treeUri` grants. Returns an [ExternalLyricsScanResult] whose map holds
     * `directory|basename` (lowercase directory and basename without extension) to content URI,
     * along with completeness flags for MediaStore and SAF discovery so callers keep old bindings
     * only for the source that did not finish cleanly. When a song has both formats, the highest
     * priority entry wins: published `.ttml`, published `.lrc`, pending `.ttml`, then pending
     * `.lrc`.
     */
    internal suspend fun queryLrcFiles(whitelistPaths: List<String>): ExternalLyricsScanResult {
        val prefixes = whitelistPaths
            .mapNotNull { LibraryPathMatcher.normalizeDirectoryPrefix(it) }
            .distinct()
        if (prefixes.isEmpty()) {
            return ExternalLyricsScanResult(
                files = emptyMap(),
                mediaStoreComplete = true,
                safComplete = true
            )
        }
        val result = HashMap<String, String>()
        val priorities = HashMap<String, Int>()
        val mediaStoreFailed = queryMediaStoreLrcFiles(prefixes, result, priorities)
        val safComplete = querySafLrcFiles(prefixes, result, priorities)
        return ExternalLyricsScanResult(
            files = result,
            mediaStoreComplete = !mediaStoreFailed,
            safComplete = safComplete
        )
    }

    private fun queryMediaStoreLrcFiles(
        prefixes: List<String>,
        result: MutableMap<String, String>,
        priorities: MutableMap<String, Int>
    ): Boolean = try {
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            "_id",
            "_display_name",
            "relative_path",
            MediaStore.MediaColumns.IS_PENDING,
            MediaStore.MediaColumns.DATE_EXPIRES
        )
        val allMatch = prefixes.any { it.isEmpty() }
        val pathClause: String
        val args: Array<String>
        if (allMatch) {
            pathClause = "1=1"
            args = emptyArray()
        } else {
            pathClause = prefixes.joinToString(" OR ") {
                "relative_path LIKE ? ESCAPE '\\'"
            }
            args = prefixes.map { LibraryPathMatcher.likePattern(it) }.toTypedArray()
        }
        val extensionClause =
            "(LOWER(_display_name) LIKE '%.lrc' OR LOWER(_display_name) LIKE '%.ttml')"
        val selection = "$extensionClause AND ($pathClause)"
        val cursor = queryLrcCursor(collection, projection, selection, args) ?: return true
        cursor.use { activeCursor ->
            val idIndex = activeCursor.getColumnIndexOrThrow("_id")
            val nameIndex = activeCursor.getColumnIndexOrThrow("_display_name")
            val pathIndex = activeCursor.getColumnIndexOrThrow("relative_path")
            val pendingIndex = activeCursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
            val expiresIndex = activeCursor.getColumnIndex(MediaStore.MediaColumns.DATE_EXPIRES)
            while (activeCursor.moveToNext()) {
                val id = activeCursor.getLong(idIndex)
                val name = activeCursor.getStringOrNull(nameIndex) ?: continue
                val path = activeCursor.getStringOrNull(pathIndex) ?: continue
                val isPending = (activeCursor.getIntOrNull(pendingIndex) ?: 0) != 0
                val expiresSec = activeCursor.getLongOrNull(expiresIndex)
                // Skip in-progress MediaStore-API pending rows (which carry DATE_EXPIRES)
                // while keeping FUSE-created pending rows (whose DATE_EXPIRES is null).
                if (shouldSkipPendingLrc(isPending, expiresSec)) {
                    continue
                }
                val isTtml = name.lowercase(Locale.ROOT).endsWith(".ttml")
                val priority = externalLyricsPriority(isTtml = isTtml, isPending = isPending)
                val key = lrcKey(path, name)
                val uri = ContentUris.withAppendedId(collection, id).toString()
                recordExternalLyrics(result, priorities, key, uri, priority)
            }
        }
        false
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        true
    }

    private suspend fun querySafLrcFiles(
        prefixes: List<String>,
        result: MutableMap<String, String>,
        priorities: MutableMap<String, Int>
    ): Boolean {
        val safTrees = try {
            localDeviceStateStore.getSafTreeUris()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        if (safTrees.isEmpty()) return true
        val visitedDocs = HashSet<String>()
        val state = SafTraversalState()
        for ((rawRoot, rawTreeUri) in safTrees) {
            currentCoroutineContext().ensureActive()
            val rootPrefix = LibraryPathMatcher.normalizeDirectoryPrefix(rawRoot) ?: continue
            val overlapsWhitelist = prefixes.any { prefix ->
                prefix.isEmpty() ||
                    rootPrefix.startsWith(prefix, ignoreCase = true) ||
                    prefix.startsWith(rootPrefix, ignoreCase = true)
            }
            if (!overlapsWhitelist) continue
            if (state.remainingVisitedBudget <= 0 || state.remainingLyricsBudget <= 0) {
                state.incomplete = true
                break
            }
            val treeUri = try {
                rawTreeUri.toUri()
            } catch (_: RuntimeException) {
                state.incomplete = true
                continue
            }
            val rootDocId = try {
                DocumentsContract.getTreeDocumentId(treeUri)
            } catch (_: RuntimeException) {
                state.incomplete = true
                continue
            }
            traverseSafTree(
                treeUri = treeUri,
                parentDocId = rootDocId,
                relativeDir = rootPrefix,
                depth = 0,
                prefixes = prefixes,
                visitedDocs = visitedDocs,
                state = state,
                result = result,
                priorities = priorities
            )
        }
        return !state.incomplete
    }

    private suspend fun traverseSafTree(
        treeUri: Uri,
        parentDocId: String,
        relativeDir: String,
        depth: Int,
        prefixes: List<String>,
        visitedDocs: MutableSet<String>,
        state: SafTraversalState,
        result: MutableMap<String, String>,
        priorities: MutableMap<String, Int>
    ) {
        if (depth > MAX_SAF_DEPTH) {
            state.incomplete = true
            return
        }
        if (state.remainingVisitedBudget <= 0 || state.remainingLyricsBudget <= 0) {
            state.incomplete = true
            return
        }
        if (!visitedDocs.add("$treeUri|$parentDocId")) return
        val childrenUri = try {
            DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        } catch (_: RuntimeException) {
            state.incomplete = true
            return
        }
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val sortOrder = "${DocumentsContract.Document.COLUMN_DISPLAY_NAME} ASC"
        val subDirs = ArrayList<Pair<String, String>>()
        try {
            val cursor = context.contentResolver.query(
                childrenUri,
                projection,
                null,
                null,
                sortOrder
            )
            if (cursor == null) {
                state.incomplete = true
                return
            }
            cursor.use { activeCursor ->
                val idIndex = activeCursor.getColumnIndex(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID
                )
                val nameIndex = activeCursor.getColumnIndex(
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME
                )
                val mimeIndex = activeCursor.getColumnIndex(
                    DocumentsContract.Document.COLUMN_MIME_TYPE
                )
                while (activeCursor.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    if (state.remainingVisitedBudget <= 0) {
                        state.incomplete = true
                        return
                    }
                    state.remainingVisitedBudget--
                    val docId = activeCursor.getStringOrNull(idIndex) ?: continue
                    val name = activeCursor.getStringOrNull(nameIndex) ?: continue
                    if (name.isBlank() || name == "." || name == ".." ||
                        name.contains('/') || name.contains('\\')
                    ) {
                        continue
                    }
                    val mime = activeCursor.getStringOrNull(mimeIndex)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth >= MAX_SAF_DEPTH) {
                            state.incomplete = true
                        } else {
                            subDirs.add(docId to "$relativeDir$name/")
                        }
                        continue
                    }
                    val lower = name.lowercase(Locale.ROOT)
                    val isTtml = lower.endsWith(".ttml")
                    val isLrc = lower.endsWith(".lrc")
                    if (!isTtml && !isLrc) continue
                    val inWhitelist = prefixes.any { prefix ->
                        prefix.isEmpty() || relativeDir.startsWith(prefix, ignoreCase = true)
                    }
                    if (!inWhitelist) continue
                    if (state.remainingLyricsBudget <= 0) {
                        state.incomplete = true
                        return
                    }
                    state.remainingLyricsBudget--
                    val docUri = try {
                        DocumentsContract.buildDocumentUriUsingTree(treeUri, docId).toString()
                    } catch (_: RuntimeException) {
                        state.incomplete = true
                        continue
                    }
                    val priority = externalLyricsPriority(isTtml = isTtml, isPending = false)
                    recordExternalLyrics(
                        result = result,
                        priorities = priorities,
                        key = lrcKey(relativeDir, name),
                        uri = docUri,
                        priority = priority
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            state.incomplete = true
            return
        }
        subDirs.sortBy { it.second }
        for ((docId, childDir) in subDirs) {
            if (state.remainingVisitedBudget <= 0 || state.remainingLyricsBudget <= 0) {
                state.incomplete = true
                return
            }
            traverseSafTree(
                treeUri = treeUri,
                parentDocId = docId,
                relativeDir = childDir,
                depth = depth + 1,
                prefixes = prefixes,
                visitedDocs = visitedDocs,
                state = state,
                result = result,
                priorities = priorities
            )
        }
    }

    private fun recordExternalLyrics(
        result: MutableMap<String, String>,
        priorities: MutableMap<String, Int>,
        key: String,
        uri: String,
        priority: Int
    ) {
        val existingPriority = priorities[key]
        if (existingPriority == null || priority > existingPriority) {
            result[key] = uri
            priorities[key] = priority
        }
    }

    private fun queryLrcCursor(
        collection: Uri,
        projection: Array<String>,
        selection: String,
        args: Array<String>
    ): Cursor? {
        val queryArgs = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
            if (args.isNotEmpty()) {
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
            }
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        return context.contentResolver.query(collection, projection, queryArgs, null)
    }

    fun lrcKey(relativePath: String, displayName: String): String {
        val directory = LibraryPathMatcher.normalizeRelativePath(relativePath)
            .lowercase(Locale.ROOT)
        val baseName = displayName.substringBeforeLast('.').lowercase(Locale.ROOT)
        return "$directory|$baseName"
    }

    private fun buildProjection(): Array<String> {
        val columns = mutableListOf(
            "_id",
            "_display_name",
            "title",
            "artist",
            "album",
            "year",
            "track",
            "duration",
            "relative_path",
            "date_added",
            "date_modified",
            "_size",
            "mime_type"
        )
        columns.add("genre")
        columns.add("album_artist")
        columns.add("disc_number")
        columns.add("bitrate")
        return columns.toTypedArray()
    }

    private fun buildSelection(prefixes: List<String>): Pair<String, Array<String>> {
        val musicClause = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        if (prefixes.any { it.isEmpty() }) {
            return musicClause to emptyArray()
        }
        val pathClause = prefixes.joinToString(" OR ") {
            "relative_path LIKE ? ESCAPE '\\'"
        }
        val selection = "$musicClause AND relative_path IS NOT NULL AND ($pathClause)"
        val args = prefixes.map { LibraryPathMatcher.likePattern(it) }.toTypedArray()
        return selection to args
    }

    private fun Cursor.getStringOrNull(index: Int): String? =
        if (index < 0 || isNull(index)) null else getString(index)

    private fun Cursor.getLongOrNull(index: Int): Long? =
        if (index < 0 || isNull(index)) null else getLong(index)

    private fun Cursor.getIntOrNull(index: Int): Int? =
        if (index < 0 || isNull(index)) null else getInt(index)

    private class SafTraversalState(
        var remainingVisitedBudget: Int = MAX_SAF_VISITED_DOCUMENTS,
        var remainingLyricsBudget: Int = MAX_SAF_LYRICS_FILES,
        var incomplete: Boolean = false
    )

    companion object {
        private const val MAX_SAF_DEPTH = 8
        private const val MAX_SAF_VISITED_DOCUMENTS = 100_000
        private const val MAX_SAF_LYRICS_FILES = 25_000
    }
}

internal fun isSafLyricsUri(uri: String): Boolean =
    uri.startsWith("content://", ignoreCase = true) && uri.contains("/tree/", ignoreCase = true)

internal data class ExternalLyricsScanResult(
    val files: Map<String, String>,
    val mediaStoreComplete: Boolean,
    val safComplete: Boolean
) {
    fun resolveUri(key: String, existingUri: String?): String? {
        files[key]?.let { return it }
        if (existingUri == null) return null
        val keepExisting = if (isSafLyricsUri(existingUri)) !safComplete else !mediaStoreComplete
        return if (keepExisting) existingUri else null
    }
}

/**
 * MediaProvider sets `DATE_EXPIRES` on pending rows created through the MediaStore API, while
 * FUSE-created pending rows (files written directly on disk) keep it null.
 */
internal fun shouldSkipPendingLrc(isPending: Boolean, dateExpiresSec: Long?): Boolean =
    isPending && dateExpiresSec != null

/** Ranks bound external lyrics files: published `.ttml`, published `.lrc`, then pending ones. */
internal fun externalLyricsPriority(isTtml: Boolean, isPending: Boolean): Int = when {
    isTtml && !isPending -> 3
    !isTtml && !isPending -> 2
    isTtml && isPending -> 1
    else -> 0
}
