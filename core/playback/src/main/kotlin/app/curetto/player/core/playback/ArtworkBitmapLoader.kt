package app.curetto.player.core.playback

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.annotation.OptIn
import androidx.core.graphics.scale
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Asynchronous [BitmapLoader] for media notifications. It decodes embedded artwork from the
 * audio file first, falls back to decoding the URI as a plain image, and always returns a
 * bitmap whose longest edge is at most [MAX_ARTWORK_SIZE] pixels.
 *
 * Decoding executes on a dedicated background thread so Media3 notification updates never
 * block the main thread. Superseded requests cancel cleanly, and a small LRU cache speeds up
 * repeated lookups.
 */
@OptIn(UnstableApi::class)
internal class ArtworkBitmapLoader(context: Context) : BitmapLoader {
    private val appContext: Context = context.applicationContext
    private val resolver: ContentResolver = appContext.contentResolver
    private val requestGeneration = AtomicLong(0L)
    private val bitmapCache = LruCache<String, Bitmap>(MAX_CACHE_ENTRIES)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "curetto-notification-artwork").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    override fun supportsMimeType(mimeType: String): Boolean = mimeType.startsWith("image/")

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = submitRequest(
        cacheKey = null
    ) {
        decodeImage(ImageDecoder.createSource(ByteBuffer.wrap(data)))
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = submitRequest(
        cacheKey = uri.toString()
    ) {
        decodeEmbeddedArtwork(uri)?.let { return@submitRequest it }
        val mimeType = resolver.getType(uri)
        if (mimeType != null && supportsMimeType(mimeType)) {
            decodeImage(ImageDecoder.createSource(resolver, uri))
        } else {
            throw IOException("No embedded artwork for non-image URI: $uri")
        }
    }

    fun release() {
        requestGeneration.incrementAndGet()
        executor.shutdownNow()
        synchronized(bitmapCache) {
            bitmapCache.evictAll()
        }
    }

    private fun submitRequest(
        cacheKey: String?,
        loader: () -> Bitmap
    ): ListenableFuture<Bitmap> {
        if (cacheKey != null) {
            val cached = synchronized(bitmapCache) { bitmapCache.get(cacheKey) }
            if (cached != null && !cached.isRecycled) {
                return Futures.immediateFuture(cached)
            }
        }
        if (executor.isShutdown) {
            return Futures.immediateCancelledFuture()
        }
        val generation = requestGeneration.incrementAndGet()
        val resultFuture = SettableFuture.create<Bitmap>()
        try {
            executor.execute {
                if (generation != requestGeneration.get() || resultFuture.isCancelled) {
                    resultFuture.cancel(false)
                    return@execute
                }
                try {
                    val bitmap = loader()
                    if (cacheKey != null && !bitmap.isRecycled) {
                        synchronized(bitmapCache) {
                            bitmapCache.put(cacheKey, bitmap)
                        }
                    }
                    if (generation != requestGeneration.get()) {
                        resultFuture.cancel(false)
                    } else {
                        resultFuture.set(bitmap)
                    }
                } catch (error: Throwable) {
                    resultFuture.setException(error)
                }
            }
        } catch (_: RejectedExecutionException) {
            resultFuture.cancel(false)
        }
        return resultFuture
    }

    private fun decodeEmbeddedArtwork(uri: Uri): Bitmap? {
        val scheme = uri.scheme
        if (scheme != ContentResolver.SCHEME_CONTENT && scheme != ContentResolver.SCHEME_FILE) {
            return null
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            retriever.embeddedPicture?.let { picture ->
                decodeImage(ImageDecoder.createSource(ByteBuffer.wrap(picture)))
            }
        } catch (error: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun decodeImage(source: ImageDecoder.Source): Bitmap {
        val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            val height = info.size.height
            val longestEdge = maxOf(width, height)
            if (longestEdge > MAX_ARTWORK_SIZE) {
                val scale = MAX_ARTWORK_SIZE.toFloat() / longestEdge
                val targetWidth = (width * scale).roundToInt().coerceIn(1, MAX_ARTWORK_SIZE)
                val targetHeight = (height * scale).roundToInt().coerceIn(1, MAX_ARTWORK_SIZE)
                decoder.setTargetSize(targetWidth, targetHeight)
            }
        }
        return scaleDownIfNeeded(decoded)
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap): Bitmap {
        val longestEdge = maxOf(bitmap.width, bitmap.height)
        if (longestEdge <= MAX_ARTWORK_SIZE) return bitmap
        val scale = MAX_ARTWORK_SIZE.toFloat() / longestEdge
        val targetWidth = (bitmap.width * scale).roundToInt().coerceIn(1, MAX_ARTWORK_SIZE)
        val targetHeight = (bitmap.height * scale).roundToInt().coerceIn(1, MAX_ARTWORK_SIZE)
        val scaled = bitmap.scale(targetWidth, targetHeight)
        if (scaled !== bitmap) {
            bitmap.recycle()
        }
        return scaled
    }

    companion object {
        const val MAX_ARTWORK_SIZE = 256
        private const val MAX_CACHE_ENTRIES = 12
    }
}
