package app.curetto.player.core.designsystem.image

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import app.curetto.player.core.designsystem.R
import coil3.compose.AsyncImage

/**
 * Album artwork backed by [AudioArtworkFetcher] (embedded PICTURE/APIC blocks).
 *
 * Give it a bounded [modifier] (e.g. `Modifier.size(56.dp)` or
 * `Modifier.fillMaxWidth().aspectRatio(1f)`); Coil uses those layout constraints as the request
 * size in pixels, so artwork is always downsampled to the control that displays it.
 */
@Composable
fun CurettoArtwork(
    contentUri: String?,
    albumKey: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    placeholder: Painter? = null,
    error: Painter? = null,
    clipToBounds: Boolean = true,
    trackScoped: Boolean = false
) {
    CurettoArtwork(
        model = AudioArtwork(
            contentUri = contentUri,
            albumKey = albumKey,
            trackScoped = trackScoped
        ),
        contentDescription = contentDescription,
        modifier = modifier,
        shape = shape,
        contentScale = contentScale,
        alignment = alignment,
        placeholder = placeholder,
        error = error,
        clipToBounds = clipToBounds
    )
}

@Composable
fun CurettoArtwork(
    model: AudioArtwork,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    placeholder: Painter? = null,
    error: Painter? = null,
    clipToBounds: Boolean = true
) {
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
    val notePainter = painterResource(R.drawable.ic_music_note)
    val iconTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    if (!model.isUsable) {
        Box(
            modifier = modifier
                .clip(shape)
                .background(surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = notePainter,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(0.35f),
                tint = iconTint
            )
        }
        return
    }
    val fallbackPainter = if (placeholder == null || error == null) {
        remember(notePainter, iconTint) {
            CenteredTintedIconPainter(delegate = notePainter, tint = iconTint)
        }
    } else {
        null
    }
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        modifier = modifier
            .clip(shape)
            .background(surfaceVariant),
        placeholder = placeholder ?: fallbackPainter,
        error = error ?: fallbackPainter,
        alignment = alignment,
        contentScale = contentScale,
        clipToBounds = clipToBounds
    )
}

private class CenteredTintedIconPainter(
    private val delegate: Painter,
    private val tint: Color,
    private val sizeFraction: Float = 0.35f
) : Painter() {
    override val intrinsicSize: Size = Size.Unspecified

    private val colorFilter = ColorFilter.tint(tint)

    override fun DrawScope.onDraw() {
        val side = minOf(size.width, size.height) * sizeFraction
        if (side <= 0f) return
        val left = (size.width - side) / 2f
        val top = (size.height - side) / 2f
        translate(left = left, top = top) {
            with(delegate) {
                draw(size = Size(side, side), colorFilter = colorFilter)
            }
        }
    }
}
