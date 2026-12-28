package app.curetto.player.core.designsystem.image

import androidx.compose.runtime.Immutable

/**
 * Coil model for artwork that is embedded inside (or stored next to) an audio file.
 *
 * [contentUri] is the audio file's content URI. [albumKey] only contributes to the memory cache
 * key so that every track of the same album shares one thumbnail. [fallbackContentUri] is an
 * optional image URI used when the audio file has no embedded picture and no sibling cover can be
 * found.
 *
 * [trackScoped] makes the memory cache key include the URIs, so a surface that shows one specific
 * track (mini player, Now Playing) never reuses a cover another album-mate loaded first.
 */
@Immutable
data class AudioArtwork(
    val contentUri: String? = null,
    val albumKey: String = "",
    val fallbackContentUri: String? = null,
    val trackScoped: Boolean = false
) {
    val isUsable: Boolean
        get() = !contentUri.isNullOrBlank() || !fallbackContentUri.isNullOrBlank()
}
