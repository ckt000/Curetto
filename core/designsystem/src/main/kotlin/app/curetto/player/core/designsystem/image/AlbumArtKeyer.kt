package app.curetto.player.core.designsystem.image

import coil3.key.Keyer
import coil3.request.Options

/**
 * Reuses one memory-cache entry per album. Coil appends the requested size to this key, so
 * thumbnails of different sizes never collide.
 *
 * Track-level surfaces set [AudioArtwork.trackScoped]; their key then also carries the audio and
 * fallback URIs, so album-mates with different embedded art (or embedded vs fallback art) cannot
 * collide and hand the first-loaded cover to every following track.
 */
class AlbumArtKeyer : Keyer<AudioArtwork> {
    override fun key(data: AudioArtwork, options: Options): String? {
        val albumKey = data.albumKey.trim()
        val contentUri = data.contentUri?.trim().orEmpty()
        val fallbackUri = data.fallbackContentUri?.trim().orEmpty()
        if (data.trackScoped) {
            if (albumKey.isEmpty() && contentUri.isEmpty() && fallbackUri.isEmpty()) return null
            return "curetto_track:$albumKey|$contentUri|$fallbackUri"
        }
        if (albumKey.isNotEmpty()) return "curetto_album:$albumKey"
        val uri = contentUri.ifEmpty { fallbackUri }
        return uri.takeIf { it.isNotEmpty() }?.let { "curetto_uri:$it" }
    }
}
