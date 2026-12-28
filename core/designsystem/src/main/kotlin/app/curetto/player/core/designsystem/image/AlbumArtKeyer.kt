package app.curetto.player.core.designsystem.image

import coil3.key.Keyer
import coil3.request.Options

/**
 * Reuses one memory-cache entry per album when [AudioArtwork.trackScoped] is false. Without
 * transformations Coil does not append the requested size (`coil#size`) to this key, so requests
 * at different sizes share the key and rely on Coil's cached-image size validation to accept the
 * entry or refetch a suitable size.
 *
 * Track-level surfaces set [AudioArtwork.trackScoped]; their key then also carries the audio and
 * fallback URIs, so album-mates with different embedded art (or embedded vs fallback art) cannot
 * collide and hand the first-loaded cover to every following track. When not trackScoped and
 * [AudioArtwork.albumKey] is blank, the entry falls back to a `curetto_uri:` key.
 */
class AlbumArtKeyer : Keyer<AudioArtwork> {
    override fun key(data: AudioArtwork, options: Options): String? = albumArtCacheKey(data)
}

internal fun albumArtCacheKey(data: AudioArtwork): String? {
    val albumKey = data.albumKey.trim()
    val contentUri = data.contentUri?.trim().orEmpty()
    val fallbackUri = data.fallbackContentUri?.trim().orEmpty()
    if (data.trackScoped) {
        if (albumKey.isEmpty() && contentUri.isEmpty() && fallbackUri.isEmpty()) return null
        return "curetto_track:${escapeKeyPart(albumKey)}|${escapeKeyPart(contentUri)}|" +
            escapeKeyPart(fallbackUri)
    }
    if (albumKey.isNotEmpty()) return "curetto_album:$albumKey"
    if (contentUri.isEmpty() && fallbackUri.isEmpty()) return null
    return "curetto_uri:${escapeKeyPart(contentUri)}|${escapeKeyPart(fallbackUri)}"
}

private fun escapeKeyPart(value: String): String =
    value.replace("\\", "\\\\").replace("|", "\\|")

/**
 * Explicit Coil memory-cache key for 112x112 seed-color sampling. Lives in its own namespace and
 * always carries the exact track URIs (regardless of [AudioArtwork.trackScoped]) so it never
 * overwrites list thumbnails or reuses another album-mate's cached cover.
 */
internal fun artworkSeedCacheKey(artwork: AudioArtwork): String {
    val albumKey = artwork.albumKey.trim()
    val contentUri = artwork.contentUri?.trim().orEmpty()
    val fallbackUri = artwork.fallbackContentUri?.trim().orEmpty()
    return "curetto_seed:112|$albumKey|$contentUri|$fallbackUri"
}
