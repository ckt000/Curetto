package app.curetto.player.core.designsystem.image

import android.content.ContentUris
import android.content.Context
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.BaseColumns
import android.provider.MediaStore
import androidx.core.net.toUri
import coil3.Image
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.size.Dimension
import java.nio.ByteBuffer
import java.util.LinkedHashMap
import kotlin.math.roundToInt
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
    private val fallbackUri: String?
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
                val embedded = runCatching { readEmbeddedPicture(context, audioUri) }.getOrNull()
                currentCoroutineContext().ensureActive()
                val decoded = embedded?.let { decodeBytes(it, target) }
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
                val decoded = decodeUri(directFallback, target)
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
                val sibling = runCatching { findSiblingArtworkUri(context, audioUri) }.getOrNull()
                currentCoroutineContext().ensureActive()
                if (sibling != null) {
                    val decoded = decodeUri(sibling.toString(), target)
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

    private fun decodeBytes(bytes: ByteArray, target: TargetSize): DecodedArtwork? = runCatching {
        decodeSource(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), target)
    }.getOrNull()

    private fun decodeUri(uriString: String, target: TargetSize): DecodedArtwork? = runCatching {
        val uri = uriString.toUri()
        decodeSource(ImageDecoder.createSource(context.contentResolver, uri), target)
    }.getOrNull()

    private fun decodeSource(source: ImageDecoder.Source, target: TargetSize): DecodedArtwork? =
        runCatching {
            var sampled = false
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                // Software bitmaps keep memory accounting simple and can be sampled by Compose.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val size = fitWithin(info.size.width, info.size.height, target)
                if (size != null) {
                    decoder.setTargetSize(size.first, size.second)
                    sampled = true
                }
            }
            DecodedArtwork(bitmap.asImage(), sampled)
        }.getOrNull()

    private class DecodedArtwork(val image: Image, val isSampled: Boolean)

    class Factory(private val context: Context) : Fetcher.Factory<AudioArtwork> {
        override fun create(
            data: AudioArtwork,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher? {
            if (!data.isUsable) return null
            val fallback = data.fallbackContentUri?.trim()?.takeIf { it.isNotEmpty() }
            return AudioArtworkFetcher(context.applicationContext, data, options, fallback)
        }
    }

    private data class TargetSize(val width: Int?, val height: Int?) {
        companion object {
            fun from(options: Options): TargetSize = TargetSize(
                width = (options.size.width as? Dimension.Pixels)?.px?.takeIf { it > 0 },
                height = (options.size.height as? Dimension.Pixels)?.px?.takeIf { it > 0 }
            )
        }
    }

    private companion object {
        /** Hard cap used when the request does not pin a dimension; keeps memory bounded. */
        const val MAX_ARTWORK_SIZE = 1024

        /**
         * How many fetches may materialise an embedded picture at once. Each in-flight fetch
         * holds the full picture, so a fast fling must not be able to pile several up.
         */
        const val MAX_CONCURRENT_FETCHES = 3

        /** Upper bound for the negative artwork cache so missing lookups cannot grow unbounded. */
        const val MAX_NEGATIVE_CACHE_ENTRIES = 256

        /** How long a missing artwork lookup stays cached before it is retried. */
        const val NEGATIVE_CACHE_TTL_MS = 5 * 60_000L

        /** Access-order LRU map of audio URI to the elapsedRealtime() of the failed lookup. */
        private val negativeArtworkCache = LinkedHashMap<String, Long>(64, 0.75f, true)

        /** Bounds how many fetches hold a materialised embedded picture at the same time. */
        private val fetchGate = Semaphore(MAX_CONCURRENT_FETCHES)

        val SIBLING_ART_NAMES = listOf(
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

        /** Returns true only while a recorded miss for [uriString] is still within its TTL. */
        @Synchronized
        fun isNegativeCached(uriString: String): Boolean {
            val recordedAt = negativeArtworkCache[uriString] ?: return false
            if (SystemClock.elapsedRealtime() - recordedAt < NEGATIVE_CACHE_TTL_MS) return true
            negativeArtworkCache.remove(uriString)
            return false
        }

        /** Records [uriString] as missing artwork, evicting the least recently used entry. */
        @Synchronized
        fun cacheNegativeArtwork(uriString: String) {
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
        fun clearNegativeArtwork(uriString: String) {
            negativeArtworkCache.remove(uriString)
        }

        fun readEmbeddedPicture(context: Context, uriString: String): ByteArray? {
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(context, uriString.toUri())
                retriever.embeddedPicture
            } finally {
                try {
                    retriever.release()
                } catch (_: Throwable) {
                }
            }
        }

        /**
         * Returns a target size only when the source is larger than the request (never upscale).
         */
        fun fitWithin(sourceWidth: Int, sourceHeight: Int, target: TargetSize): Pair<Int, Int>? {
            if (sourceWidth <= 0 || sourceHeight <= 0) return null
            val maxWidth = target.width ?: MAX_ARTWORK_SIZE
            val maxHeight = target.height ?: MAX_ARTWORK_SIZE
            val scale = minOf(
                maxWidth.toFloat() / sourceWidth,
                maxHeight.toFloat() / sourceHeight,
                1f
            )
            if (scale >= 1f) return null
            val width = maxOf(1, (sourceWidth * scale).roundToInt())
            val height = maxOf(1, (sourceHeight * scale).roundToInt())
            return width to height
        }

        fun findSiblingArtworkUri(context: Context, audioUriString: String): Uri? {
            val resolver = context.contentResolver
            val audioUri = audioUriString.toUri()
            val audioId = runCatching { ContentUris.parseId(audioUri) }.getOrNull() ?: return null

            var relativePath: String? = null
            resolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
                "${BaseColumns._ID} = ?",
                arrayOf(audioId.toString()),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    relativePath = cursor.getString(0)
                }
            }
            val folder = relativePath?.takeIf { it.isNotBlank() } ?: return null

            val placeholders = SIBLING_ART_NAMES.joinToString(separator = ",") { "?" }
            val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND " +
                "LOWER(${MediaStore.MediaColumns.DISPLAY_NAME}) IN ($placeholders)"
            val selectionArgs = arrayOf(folder) + SIBLING_ART_NAMES
            val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
            resolver.query(
                collection,
                arrayOf(BaseColumns._ID),
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    return ContentUris.withAppendedId(collection, cursor.getLong(0))
                }
            }
            return null
        }
    }
}
