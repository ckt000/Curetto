package app.curetto.player.core.designsystem.image

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.BaseColumns
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import app.curetto.player.core.model.SafTreeUriProvider
import app.curetto.player.core.model.WhitelistPathPolicy
import coil3.Image
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.request.allowHardware
import coil3.size.Dimension
import coil3.size.Scale
import java.nio.ByteBuffer
import java.util.LinkedHashMap
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Decodes cover art from an audio file without holding the original image in memory longer than
 * necessary. The embedded PICTURE/APIC block is read with [MediaMetadataRetriever], decoded with
 * platform [ImageDecoder] and downsampled straight to the requested target size.
 *
 * When the audio file has no embedded picture, an optional [AudioArtwork.fallbackContentUri] is
 * tried and finally a sibling image file (cover.jpg, folder.png, ...) in the same folder.
 */
class AudioArtworkFetcher private constructor(
    private val context: Context,
    private val data: AudioArtwork,
    private val options: Options,
    private val fallbackUri: String?,
    private val safTreeUriProvider: SafTreeUriProvider?
) : Fetcher {

    override suspend fun fetch(): FetchResult? = withContext(Dispatchers.IO) {
        fetchGate.withPermit {
            val target = TargetSize.from(options)
            val audioUri = data.contentUri?.trim()?.takeIf { it.isNotEmpty() }
            val directFallback = fallbackUri?.takeIf { it.isNotBlank() }
            val useNegativeCache = audioUri != null && directFallback == null

            if (audioUri != null && useNegativeCache && isNegativeCached(audioUri)) {
                return@withPermit null
            }

            if (audioUri != null) {
                val embedded = try {
                    readEmbeddedPicture(context, audioUri)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                currentCoroutineContext().ensureActive()
                val decoded = embedded?.let {
                    decodeBytes(it, target, options.scale, options.allowHardware)
                }
                currentCoroutineContext().ensureActive()
                if (decoded != null) {
                    if (useNegativeCache) clearNegativeArtwork(audioUri)
                    return@withPermit ImageFetchResult(
                        decoded.image,
                        isSampled = decoded.isSampled,
                        dataSource = DataSource.DISK
                    )
                }
            }

            if (directFallback != null) {
                val decoded = decodeUri(
                    directFallback,
                    target,
                    options.scale,
                    options.allowHardware
                )
                currentCoroutineContext().ensureActive()
                if (decoded != null) {
                    return@withPermit ImageFetchResult(
                        decoded.image,
                        isSampled = decoded.isSampled,
                        dataSource = DataSource.DISK
                    )
                }
            }

            if (audioUri != null) {
                val sibling = try {
                    findSiblingArtworkUri(context, audioUri, safTreeUriProvider)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                currentCoroutineContext().ensureActive()
                if (sibling != null) {
                    val decoded = decodeUri(
                        sibling.toString(),
                        target,
                        options.scale,
                        options.allowHardware
                    )
                    currentCoroutineContext().ensureActive()
                    if (decoded != null) {
                        if (useNegativeCache) clearNegativeArtwork(audioUri)
                        return@withPermit ImageFetchResult(
                            decoded.image,
                            isSampled = decoded.isSampled,
                            dataSource = DataSource.DISK
                        )
                    }
                }
            }

            if (audioUri != null && useNegativeCache) {
                cacheNegativeArtwork(audioUri)
            }

            null
        }
    }

    private fun decodeBytes(
        bytes: ByteArray,
        target: TargetSize,
        scaleMode: Scale,
        allowHardware: Boolean
    ): DecodedArtwork? = try {
        decodeSource(
            ImageDecoder.createSource(ByteBuffer.wrap(bytes)),
            target,
            scaleMode,
            allowHardware
        )
    } catch (_: Exception) {
        null
    }

    private fun decodeUri(
        uriString: String,
        target: TargetSize,
        scaleMode: Scale,
        allowHardware: Boolean
    ): DecodedArtwork? = try {
        val uri = uriString.toUri()
        decodeSource(
            ImageDecoder.createSource(context.contentResolver, uri),
            target,
            scaleMode,
            allowHardware
        )
    } catch (_: Exception) {
        null
    }

    private fun decodeSource(
        source: ImageDecoder.Source,
        target: TargetSize,
        scaleMode: Scale,
        allowHardware: Boolean
    ): DecodedArtwork? = try {
        var sampled = false
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = if (allowHardware) {
                ImageDecoder.ALLOCATOR_HARDWARE
            } else {
                ImageDecoder.ALLOCATOR_SOFTWARE
            }
            val size = fitWithin(info.size.width, info.size.height, target, scaleMode)
            if (size != null) {
                decoder.setTargetSize(size.first, size.second)
                sampled = true
            }
        }
        DecodedArtwork(bitmap.asImage(), sampled)
    } catch (_: Exception) {
        null
    }

    private class DecodedArtwork(val image: Image, val isSampled: Boolean)

    class Factory(
        private val context: Context,
        private val safTreeUriProvider: SafTreeUriProvider? = null
    ) : Fetcher.Factory<AudioArtwork> {
        override fun create(
            data: AudioArtwork,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher? {
            if (!data.isUsable) return null
            val fallback = data.fallbackContentUri?.trim()?.takeIf { it.isNotEmpty() }
            return AudioArtworkFetcher(
                context = context.applicationContext,
                data = data,
                options = options,
                fallbackUri = fallback,
                safTreeUriProvider = safTreeUriProvider
            )
        }
    }

    internal data class TargetSize(val width: Int?, val height: Int?) {
        companion object {
            fun from(options: Options): TargetSize = TargetSize(
                width = (options.size.width as? Dimension.Pixels)?.px?.takeIf { it > 0 },
                height = (options.size.height as? Dimension.Pixels)?.px?.takeIf { it > 0 }
            )
        }
    }

    companion object {
        /** Hard cap used when the request does not pin a dimension; keeps memory bounded. */
        const val MAX_ARTWORK_SIZE = 1024

        /** Sanity upper bound for embedded picture blobs before decoding into a Bitmap. */
        internal const val MAX_EMBEDDED_PICTURE_BYTES = 24 * 1024 * 1024

        /**
         * How many fetches may materialise an embedded picture at once. Each in-flight fetch
         * holds the full picture, so a fast fling must not be able to pile several up.
         */
        private const val MAX_CONCURRENT_FETCHES = 3

        /** Upper bound for the negative artwork cache so missing lookups cannot grow unbounded. */
        private const val MAX_NEGATIVE_CACHE_ENTRIES = 256

        /** How long a missing artwork lookup stays cached before it is retried. */
        private const val NEGATIVE_CACHE_TTL_MS = 5 * 60_000L

        /** Access-order LRU map of audio URI to the elapsedRealtime() of the failed lookup. */
        private val negativeArtworkCache = LinkedHashMap<String, Long>(64, 0.75f, true)

        /** Bounds how many fetches hold a materialised embedded picture at the same time. */
        private val fetchGate = Semaphore(MAX_CONCURRENT_FETCHES)

        private val SIBLING_ART_NAMES = listOf(
            "cover.jpg",
            "cover.jpeg",
            "cover.png",
            "cover.webp",
            "folder.jpg",
            "folder.jpeg",
            "folder.png",
            "folder.webp",
            "front.jpg",
            "front.jpeg",
            "front.png",
            "album.jpg",
            "album.jpeg",
            "album.png"
        )

        private val SIBLING_ART_PRIORITY: Map<String, Int> =
            SIBLING_ART_NAMES.withIndex().associate { (index, name) -> name to index }

        /** Clears all recorded negative artwork misses so newly added covers are retried. */
        @Synchronized
        fun clearNegativeCache() {
            negativeArtworkCache.clear()
        }

        /** Returns true only while a recorded miss for [uriString] is still within its TTL. */
        @Synchronized
        private fun isNegativeCached(uriString: String): Boolean {
            val recordedAt = negativeArtworkCache[uriString] ?: return false
            if (SystemClock.elapsedRealtime() - recordedAt < NEGATIVE_CACHE_TTL_MS) return true
            negativeArtworkCache.remove(uriString)
            return false
        }

        /** Records [uriString] as missing artwork, evicting the least recently used entry. */
        @Synchronized
        private fun cacheNegativeArtwork(uriString: String) {
            if (uriString !in negativeArtworkCache &&
                negativeArtworkCache.size >= MAX_NEGATIVE_CACHE_ENTRIES
            ) {
                val eldest = negativeArtworkCache.keys.firstOrNull() ?: return
                negativeArtworkCache.remove(eldest)
            }
            negativeArtworkCache[uriString] = SystemClock.elapsedRealtime()
        }

        /** Drops [uriString] from the negative cache so real artwork is not shadowed by a miss. */
        @Synchronized
        private fun clearNegativeArtwork(uriString: String) {
            negativeArtworkCache.remove(uriString)
        }

        private fun readEmbeddedPicture(context: Context, uriString: String): ByteArray? {
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(context, uriString.toUri())
                val bytes = retriever.embeddedPicture ?: return null
                if (bytes.isEmpty() || bytes.size > MAX_EMBEDDED_PICTURE_BYTES) null else bytes
            } finally {
                try {
                    retriever.release()
                } catch (_: Throwable) {
                }
            }
        }

        /**
         * Computes a downsampled target size respecting [scaleMode] without upscaling.
         * [Scale.FILL] targets covering both bounds while capping the longest edge to
         * [MAX_ARTWORK_SIZE]; [Scale.FIT] fits inside both bounds.
         */
        internal fun fitWithin(
            sourceWidth: Int,
            sourceHeight: Int,
            target: TargetSize,
            scaleMode: Scale = Scale.FIT
        ): Pair<Int, Int>? {
            if (sourceWidth <= 0 || sourceHeight <= 0) return null
            val maxWidth = target.width ?: MAX_ARTWORK_SIZE
            val maxHeight = target.height ?: MAX_ARTWORK_SIZE
            val widthRatio = maxWidth.toFloat() / sourceWidth
            val heightRatio = maxHeight.toFloat() / sourceHeight
            val rawScale = if (
                scaleMode == Scale.FILL &&
                target.width != null &&
                target.height != null
            ) {
                maxOf(widthRatio, heightRatio)
            } else {
                minOf(widthRatio, heightRatio)
            }
            val capScale = minOf(
                MAX_ARTWORK_SIZE.toFloat() / sourceWidth,
                MAX_ARTWORK_SIZE.toFloat() / sourceHeight
            )
            val scale = minOf(rawScale, capScale, 1f)
            if (scale >= 1f) return null
            val width = maxOf(1, (sourceWidth * scale).roundToInt())
            val height = maxOf(1, (sourceHeight * scale).roundToInt())
            return width to height
        }

        private suspend fun findSiblingArtworkUri(
            context: Context,
            audioUriString: String,
            safTreeUriProvider: SafTreeUriProvider?
        ): Uri? {
            val resolver = context.contentResolver
            val audioUri = audioUriString.toUri()
            if (audioUri.scheme != ContentResolver.SCHEME_CONTENT ||
                audioUri.authority != MediaStore.AUTHORITY
            ) {
                return null
            }

            var relativePath: String? = null
            var volumeName: String? = null
            try {
                resolver.query(
                    audioUri,
                    arrayOf(
                        MediaStore.MediaColumns.RELATIVE_PATH,
                        MediaStore.MediaColumns.VOLUME_NAME
                    ),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        relativePath = cursor.getString(0)
                        volumeName = cursor.getString(1)
                    }
                }
            } catch (_: RuntimeException) {
                return null
            }
            val folder = relativePath?.takeIf { it.isNotBlank() } ?: return null

            val mediaStoreUri = findSiblingArtworkInMediaStore(resolver, folder, volumeName)
            if (mediaStoreUri != null) return mediaStoreUri

            val normalizedFolder = WhitelistPathPolicy.normalize(folder) ?: return null
            return if (safTreeUriProvider != null) {
                findSiblingArtworkViaSaf(resolver, normalizedFolder, safTreeUriProvider)
            } else {
                null
            }
        }

        private fun findSiblingArtworkInMediaStore(
            resolver: ContentResolver,
            folder: String,
            volumeName: String?
        ): Uri? {
            val placeholders = SIBLING_ART_NAMES.joinToString(separator = ",") { "?" }
            val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND " +
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ? AND " +
                "LOWER(${MediaStore.MediaColumns.DISPLAY_NAME}) IN ($placeholders)"
            val selectionArgs = arrayOf(
                folder,
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString()
            ) + SIBLING_ART_NAMES
            val collection = if (!volumeName.isNullOrBlank()) {
                MediaStore.Files.getContentUri(volumeName)
            } else {
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            }
            return try {
                var bestId = -1L
                var bestPriority = Int.MAX_VALUE
                resolver.query(
                    collection,
                    arrayOf(BaseColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                    selection,
                    selectionArgs,
                    null
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(0)
                        val name = cursor.getString(1)?.lowercase(Locale.ROOT) ?: continue
                        val priority = SIBLING_ART_PRIORITY[name] ?: continue
                        if (priority < bestPriority) {
                            bestPriority = priority
                            bestId = id
                        }
                    }
                }
                if (bestId >= 0L) ContentUris.withAppendedId(collection, bestId) else null
            } catch (_: RuntimeException) {
                null
            }
        }

        private suspend fun findSiblingArtworkViaSaf(
            resolver: ContentResolver,
            normalizedFolder: String,
            safTreeUriProvider: SafTreeUriProvider
        ): Uri? {
            val safTrees = try {
                safTreeUriProvider.getSafTreeUris()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return null
            }
            if (safTrees.isEmpty()) return null

            val matchingTrees = safTrees.entries.mapNotNull { (rawRoot, rawTreeUri) ->
                val rootPrefix = WhitelistPathPolicy.normalize(rawRoot) ?: return@mapNotNull null
                if (!normalizedFolder.startsWith(rootPrefix, ignoreCase = true)) {
                    return@mapNotNull null
                }
                Triple(rootPrefix, rawTreeUri, rootPrefix.length)
            }.sortedByDescending { it.third }

            for ((rootPrefix, rawTreeUri, _) in matchingTrees) {
                currentCoroutineContext().ensureActive()
                val treeUri = try {
                    rawTreeUri.toUri()
                } catch (_: RuntimeException) {
                    continue
                }
                val rootDocId = try {
                    DocumentsContract.getTreeDocumentId(treeUri)
                } catch (_: RuntimeException) {
                    continue
                }
                val relativeSubPath = normalizedFolder.substring(rootPrefix.length).trim('/')
                val targetDocId = if (relativeSubPath.isEmpty()) {
                    rootDocId
                } else {
                    resolveSafSubdirectory(
                        resolver = resolver,
                        treeUri = treeUri,
                        rootDocId = rootDocId,
                        segments = relativeSubPath.split('/')
                    ) ?: continue
                }
                val match = findBestSiblingInSafDirectory(resolver, treeUri, targetDocId)
                if (match != null) return match
            }
            return null
        }

        private suspend fun resolveSafSubdirectory(
            resolver: ContentResolver,
            treeUri: Uri,
            rootDocId: String,
            segments: List<String>
        ): String? {
            var currentDocId = rootDocId
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            for (segment in segments) {
                if (segment.isEmpty()) continue
                currentCoroutineContext().ensureActive()
                val childrenUri = try {
                    DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, currentDocId)
                } catch (_: RuntimeException) {
                    return null
                }
                var nextDocId: String? = null
                try {
                    resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                        val idIndex = cursor.getColumnIndex(
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID
                        )
                        val nameIndex = cursor.getColumnIndex(
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME
                        )
                        val mimeIndex = cursor.getColumnIndex(
                            DocumentsContract.Document.COLUMN_MIME_TYPE
                        )
                        while (cursor.moveToNext()) {
                            val mime = if (mimeIndex >= 0) cursor.getString(mimeIndex) else null
                            if (mime != DocumentsContract.Document.MIME_TYPE_DIR) continue
                            val name = if (nameIndex >= 0) cursor.getString(nameIndex) else null
                            if (name != null && name.equals(segment, ignoreCase = true)) {
                                nextDocId = if (idIndex >= 0) cursor.getString(idIndex) else null
                                break
                            }
                        }
                    }
                } catch (_: RuntimeException) {
                    return null
                }
                currentDocId = nextDocId ?: return null
            }
            return currentDocId
        }

        private fun findBestSiblingInSafDirectory(
            resolver: ContentResolver,
            treeUri: Uri,
            dirDocId: String
        ): Uri? {
            val childrenUri = try {
                DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
            } catch (_: RuntimeException) {
                return null
            }
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            var bestDocId: String? = null
            var bestPriority = Int.MAX_VALUE
            try {
                resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIndex = cursor.getColumnIndex(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID
                    )
                    val nameIndex = cursor.getColumnIndex(
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME
                    )
                    val mimeIndex = cursor.getColumnIndex(
                        DocumentsContract.Document.COLUMN_MIME_TYPE
                    )
                    while (cursor.moveToNext()) {
                        val docId = if (idIndex >= 0) cursor.getString(idIndex) else null
                        val name = if (nameIndex >= 0) cursor.getString(nameIndex) else null
                        if (docId.isNullOrBlank() || name.isNullOrBlank()) continue
                        val mime = if (mimeIndex >= 0) cursor.getString(mimeIndex) else null
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) continue
                        if (mime != null && !mime.startsWith("image/", ignoreCase = true) &&
                            !mime.equals("application/octet-stream", ignoreCase = true)
                        ) {
                            continue
                        }
                        val priority = SIBLING_ART_PRIORITY[name.lowercase(Locale.ROOT)] ?: continue
                        if (priority < bestPriority) {
                            bestPriority = priority
                            bestDocId = docId
                        }
                    }
                }
            } catch (_: RuntimeException) {
                return null
            }
            val winner = bestDocId ?: return null
            return try {
                DocumentsContract.buildDocumentUriUsingTree(treeUri, winner)
            } catch (_: RuntimeException) {
                null
            }
        }
    }
}
