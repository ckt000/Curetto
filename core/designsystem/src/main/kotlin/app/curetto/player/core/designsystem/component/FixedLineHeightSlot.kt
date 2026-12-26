package app.curetto.player.core.designsystem.component

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import kotlin.math.roundToInt

/**
 * Reserves a vertical slot exactly as tall as [style]'s line height without forcing a
 * `@Composable` modifier factory.
 *
 * Fallback fonts can have taller vertical metrics than the style's line height (for example CJK
 * fallback fonts on Android). Measuring the content without a height cap keeps those glyphs
 * unclipped and vertically centered inside the slot instead of letting them expand the
 * surrounding layout. Non-`sp` line heights (unspecified or `em`) safely pass through unchanged.
 */
fun Modifier.fixedLineHeightSlot(style: TextStyle): Modifier {
    val lineHeight = style.lineHeight
    if (lineHeight == TextUnit.Unspecified || lineHeight.type != TextUnitType.Sp) return this
    return layout { measurable, constraints ->
        val slotHeightPx = lineHeight.toPx().roundToInt().coerceAtLeast(0)
        val placeable = measurable.measure(
            constraints.copy(minHeight = 0, maxHeight = Int.MAX_VALUE)
        )
        val width = placeable.width.coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = slotHeightPx.coerceIn(constraints.minHeight, constraints.maxHeight)
        val offsetY = (height - placeable.height) / 2
        layout(width, height) {
            placeable.placeRelative(x = 0, y = offsetY)
        }
    }
}
