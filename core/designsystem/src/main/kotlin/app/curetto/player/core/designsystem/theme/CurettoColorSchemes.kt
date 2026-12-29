package app.curetto.player.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.expressiveLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.materialkolor.dynamiccolor.DynamicColor
import com.materialkolor.dynamiccolor.MaterialDynamicColors
import com.materialkolor.hct.Hct
import com.materialkolor.scheme.SchemeVibrant

/** Fallback Curetto seed used before any artwork is loaded. */
val CurettoDefaultSeedArgb: Int = 0xFF6750A4.toInt()

/** Material 3 Expressive fallback scheme used when no artwork seed is available. */
fun defaultColorScheme(darkTheme: Boolean): ColorScheme =
    if (darkTheme) darkColorScheme() else expressiveLightColorScheme()

/**
 * Builds a full Material 3 [ColorScheme] from a single ARGB seed via material-color-utilities.
 * Vibrant palettes give cover art a saturated, readable theme in the VIBRANT_FIRST color mode.
 */
fun seedColorScheme(seedArgb: Int, darkTheme: Boolean, contrastLevel: Double = 0.0): ColorScheme {
    val dynamicScheme = SchemeVibrant(
        sourceColorHctList = listOf(Hct.fromInt(seedArgb)),
        isDark = darkTheme,
        contrastLevel = contrastLevel.coerceIn(-1.0, 1.0)
    )
    val colors = MaterialDynamicColors()
    fun DynamicColor.resolve(): Color = Color(getArgb(dynamicScheme))

    val base = if (darkTheme) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = colors.primary.resolve(),
        onPrimary = colors.onPrimary.resolve(),
        primaryContainer = colors.primaryContainer.resolve(),
        onPrimaryContainer = colors.onPrimaryContainer.resolve(),
        inversePrimary = colors.inversePrimary.resolve(),
        secondary = colors.secondary.resolve(),
        onSecondary = colors.onSecondary.resolve(),
        secondaryContainer = colors.secondaryContainer.resolve(),
        onSecondaryContainer = colors.onSecondaryContainer.resolve(),
        tertiary = colors.tertiary.resolve(),
        onTertiary = colors.onTertiary.resolve(),
        tertiaryContainer = colors.tertiaryContainer.resolve(),
        onTertiaryContainer = colors.onTertiaryContainer.resolve(),
        background = colors.background.resolve(),
        onBackground = colors.onBackground.resolve(),
        surface = colors.surface.resolve(),
        onSurface = colors.onSurface.resolve(),
        surfaceVariant = colors.surfaceVariant.resolve(),
        onSurfaceVariant = colors.onSurfaceVariant.resolve(),
        surfaceTint = colors.surfaceTint.resolve(),
        inverseSurface = colors.inverseSurface.resolve(),
        inverseOnSurface = colors.inverseOnSurface.resolve(),
        error = colors.error.resolve(),
        onError = colors.onError.resolve(),
        errorContainer = colors.errorContainer.resolve(),
        onErrorContainer = colors.onErrorContainer.resolve(),
        outline = colors.outline.resolve(),
        outlineVariant = colors.outlineVariant.resolve(),
        scrim = colors.scrim.resolve(),
        surfaceBright = colors.surfaceBright.resolve(),
        surfaceDim = colors.surfaceDim.resolve(),
        surfaceContainerLowest = colors.surfaceContainerLowest.resolve(),
        surfaceContainerLow = colors.surfaceContainerLow.resolve(),
        surfaceContainer = colors.surfaceContainer.resolve(),
        surfaceContainerHigh = colors.surfaceContainerHigh.resolve(),
        surfaceContainerHighest = colors.surfaceContainerHighest.resolve(),
        primaryFixed = colors.primaryFixed.resolve(),
        primaryFixedDim = colors.primaryFixedDim.resolve(),
        onPrimaryFixed = colors.onPrimaryFixed.resolve(),
        onPrimaryFixedVariant = colors.onPrimaryFixedVariant.resolve(),
        secondaryFixed = colors.secondaryFixed.resolve(),
        secondaryFixedDim = colors.secondaryFixedDim.resolve(),
        onSecondaryFixed = colors.onSecondaryFixed.resolve(),
        onSecondaryFixedVariant = colors.onSecondaryFixedVariant.resolve(),
        tertiaryFixed = colors.tertiaryFixed.resolve(),
        tertiaryFixedDim = colors.tertiaryFixedDim.resolve(),
        onTertiaryFixed = colors.onTertiaryFixed.resolve(),
        onTertiaryFixedVariant = colors.onTertiaryFixedVariant.resolve()
    )
}

private val CHART_HUE_OFFSETS = doubleArrayOf(0.0, 140.0, 220.0, 48.0, 290.0, 95.0, 180.0, 330.0)

/**
 * Derives [count] visually distinct, theme-harmonized chart slice colors anchored to
 * [ColorScheme.primary] in HCT space with light/dark-adaptive chroma and tone.
 */
fun chartSliceColors(colorScheme: ColorScheme, count: Int): List<Color> {
    if (count <= 0) return emptyList()
    val baseHue = Hct.fromInt(colorScheme.primary.toArgb()).hue
    val isDark = colorScheme.background.luminance() < 0.5f
    val baseTone = if (isDark) 64.0 else 48.0
    val chroma = if (isDark) 44.0 else 50.0
    return List(count) { index ->
        val cycle = index / CHART_HUE_OFFSETS.size
        val toneDelta = when {
            cycle == 0 -> 0.0
            cycle % 2 == 1 -> 12.0 * ((cycle + 1) / 2)
            else -> -12.0 * (cycle / 2)
        }
        val rawHue = (baseHue + CHART_HUE_OFFSETS[index % CHART_HUE_OFFSETS.size]) % 360.0
        val hue = if (rawHue < 0.0) rawHue + 360.0 else rawHue
        val tone = (baseTone + toneDelta).coerceIn(20.0, 85.0)
        Color(Hct.from(hue, chroma, tone).toInt())
    }
}
