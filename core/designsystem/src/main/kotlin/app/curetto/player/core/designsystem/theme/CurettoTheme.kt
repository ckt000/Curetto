package app.curetto.player.core.designsystem.theme

import android.app.UiModeManager
import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.curetto.player.core.designsystem.image.AudioArtwork
import app.curetto.player.core.designsystem.image.artworkSeedCacheKey
import app.curetto.player.core.model.ArtworkColorMode
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.materialkolor.quantize.QuantizerCelebi
import com.materialkolor.score.Score
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Expressive motion scheme with a critically damped default spatial spec so large surfaces such
 * as bottom sheets settle without overshoot.
 */
private val CurettoMotionScheme: MotionScheme = object : MotionScheme {
    private val expressive = MotionScheme.expressive()

    override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> =
        spring(dampingRatio = 1f, stiffness = 380f)

    override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = expressive.fastSpatialSpec()

    override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = expressive.slowSpatialSpec()

    override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = expressive.defaultEffectsSpec()

    override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = expressive.fastEffectsSpec()

    override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = expressive.slowEffectsSpec()
}

/**
 * Exposes the un-animated target [ColorScheme] provided by [CurettoTheme], allowing consumers such
 * as system-bar / window background sync to react once per theme change instead of every frame.
 */
val LocalTargetColorScheme = staticCompositionLocalOf<ColorScheme?> { null }

private const val MAX_SEED_CACHE_ENTRIES = 128

private val seedColorCache = object : LruCache<String, Int>(MAX_SEED_CACHE_ENTRIES) {}

/**
 * Curetto Material 3 Expressive theme.
 *
 * @param artwork current cover artwork; in [ArtworkColorMode.VIBRANT_FIRST] its 112px thumbnail is
 * sampled and turned into a vibrant seed scheme. Pass null to use the fallback scheme.
 * @param artworkColorMode VIBRANT_FIRST derives colors from [artwork]; SYSTEM_DYNAMIC uses the
 * system's dynamic wallpaper colors.
 * @param seedColor optional explicit seed that overrides cover extraction in VIBRANT_FIRST mode.
 *
 * Global scheme switching is immediate to avoid per-frame `staticCompositionLocalOf`
 * recomposition across the entire Compose tree during track changes.
 */
@Composable
fun CurettoTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    artwork: AudioArtwork? = null,
    artworkColorMode: ArtworkColorMode = ArtworkColorMode.VIBRANT_FIRST,
    seedColor: Color? = null,
    content: @Composable () -> Unit
) {
    val contrastLevel = rememberSystemContrastLevel()
    val target = when {
        artworkColorMode == ArtworkColorMode.SYSTEM_DYNAMIC -> rememberSystemDynamicColorScheme(
            darkTheme
        )
        seedColor != null -> remember(seedColor, darkTheme, contrastLevel) {
            seedColorScheme(seedColor.toArgb(), darkTheme, contrastLevel)
        }
        else -> {
            val seed = rememberArtworkSeedColor(artwork)
            remember(seed, darkTheme, contrastLevel) {
                if (seed != null) {
                    seedColorScheme(seed.toArgb(), darkTheme, contrastLevel)
                } else {
                    defaultColorScheme(darkTheme)
                }
            }
        }
    }
    CompositionLocalProvider(LocalTargetColorScheme provides target) {
        MaterialExpressiveTheme(
            colorScheme = target,
            motionScheme = CurettoMotionScheme,
            content = content
        )
    }
}

/**
 * Cover-derived color scheme with optional animated transitions. Screens that are not wrapped in
 * [CurettoTheme] can use this to build a local gradient (e.g. the now-playing background). Pass
 * `animate = false` for non-interactive exports such as recap posters.
 */
@Composable
fun rememberArtworkColorScheme(
    artwork: AudioArtwork?,
    colorMode: ArtworkColorMode,
    darkTheme: Boolean = isSystemInDarkTheme(),
    animate: Boolean = true
): ColorScheme {
    val contrastLevel = rememberSystemContrastLevel()
    val target = when (colorMode) {
        ArtworkColorMode.SYSTEM_DYNAMIC -> rememberSystemDynamicColorScheme(darkTheme)
        ArtworkColorMode.VIBRANT_FIRST -> {
            val seed = rememberArtworkSeedColor(artwork)
            remember(seed, darkTheme, contrastLevel) {
                if (seed != null) {
                    seedColorScheme(seed.toArgb(), darkTheme, contrastLevel)
                } else {
                    defaultColorScheme(darkTheme)
                }
            }
        }
    }
    return if (animate) animateColorScheme(target) else target
}

/**
 * Loads a tiny 112x112 cover bitmap for [artwork] through the Curetto Coil loader and extracts a
 * vibrant seed color with Material color utilities. Runs off the main thread; cached results are
 * returned synchronously to avoid flashing [defaultColorScheme] when revisiting tracks or rotating.
 */
@Composable
fun rememberArtworkSeedColor(artwork: AudioArtwork?): Color? {
    val context = LocalPlatformContext.current
    val imageLoader = SingletonImageLoader.get(context)
    val key = artwork?.takeIf { it.isUsable }
    val cacheKey = key?.let { artworkSeedCacheKey(it) }
    val cachedSeed = remember(cacheKey) {
        cacheKey?.let { seedColorCache.get(it)?.let { argb -> Color(argb) } }
    }
    return produceState<Color?>(initialValue = cachedSeed, key1 = cacheKey) {
        if (key == null || cacheKey == null) {
            value = null
            return@produceState
        }
        val existing = seedColorCache.get(cacheKey)
        if (existing != null) {
            value = Color(existing)
            return@produceState
        }
        val request = ImageRequest.Builder(context)
            .data(key)
            .size(112, 112)
            .allowHardware(false)
            .memoryCacheKey(cacheKey)
            .build()
        val seedArgb = try {
            val image = imageLoader.execute(request).image
            if (image == null) {
                null
            } else {
                withContext(Dispatchers.Default) {
                    extractSeedArgb(image.toBitmap())
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (seedArgb != null) {
            seedColorCache.put(cacheKey, seedArgb)
        }
        value = seedArgb?.let { Color(it) }
    }.value
}

/**
 * Smoothly animates all color roles between theme targets using a single progress [Animatable]
 * rather than 48 independent color animations.
 */
@Composable
fun animateColorScheme(target: ColorScheme, durationMillis: Int = 600): ColorScheme {
    var fromScheme by remember { mutableStateOf(target) }
    var toScheme by remember { mutableStateOf(target) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(target, durationMillis) {
        if (target === toScheme) return@LaunchedEffect
        fromScheme = lerpColorScheme(fromScheme, toScheme, progress.value)
        toScheme = target
        progress.snapTo(0f)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = durationMillis)
        )
    }
    val fraction = progress.value
    return remember(fromScheme, toScheme, fraction) {
        when {
            fraction >= 1f -> toScheme
            fraction <= 0f -> fromScheme
            else -> lerpColorScheme(fromScheme, toScheme, fraction)
        }
    }
}

private fun lerpColorScheme(start: ColorScheme, stop: ColorScheme, fraction: Float): ColorScheme =
    stop.copy(
        primary = lerp(start.primary, stop.primary, fraction),
        onPrimary = lerp(start.onPrimary, stop.onPrimary, fraction),
        primaryContainer = lerp(start.primaryContainer, stop.primaryContainer, fraction),
        onPrimaryContainer = lerp(start.onPrimaryContainer, stop.onPrimaryContainer, fraction),
        inversePrimary = lerp(start.inversePrimary, stop.inversePrimary, fraction),
        secondary = lerp(start.secondary, stop.secondary, fraction),
        onSecondary = lerp(start.onSecondary, stop.onSecondary, fraction),
        secondaryContainer = lerp(start.secondaryContainer, stop.secondaryContainer, fraction),
        onSecondaryContainer = lerp(
            start.onSecondaryContainer,
            stop.onSecondaryContainer,
            fraction
        ),
        tertiary = lerp(start.tertiary, stop.tertiary, fraction),
        onTertiary = lerp(start.onTertiary, stop.onTertiary, fraction),
        tertiaryContainer = lerp(start.tertiaryContainer, stop.tertiaryContainer, fraction),
        onTertiaryContainer = lerp(start.onTertiaryContainer, stop.onTertiaryContainer, fraction),
        background = lerp(start.background, stop.background, fraction),
        onBackground = lerp(start.onBackground, stop.onBackground, fraction),
        surface = lerp(start.surface, stop.surface, fraction),
        onSurface = lerp(start.onSurface, stop.onSurface, fraction),
        surfaceVariant = lerp(start.surfaceVariant, stop.surfaceVariant, fraction),
        onSurfaceVariant = lerp(start.onSurfaceVariant, stop.onSurfaceVariant, fraction),
        surfaceTint = lerp(start.surfaceTint, stop.surfaceTint, fraction),
        inverseSurface = lerp(start.inverseSurface, stop.inverseSurface, fraction),
        inverseOnSurface = lerp(start.inverseOnSurface, stop.inverseOnSurface, fraction),
        error = lerp(start.error, stop.error, fraction),
        onError = lerp(start.onError, stop.onError, fraction),
        errorContainer = lerp(start.errorContainer, stop.errorContainer, fraction),
        onErrorContainer = lerp(start.onErrorContainer, stop.onErrorContainer, fraction),
        outline = lerp(start.outline, stop.outline, fraction),
        outlineVariant = lerp(start.outlineVariant, stop.outlineVariant, fraction),
        scrim = lerp(start.scrim, stop.scrim, fraction),
        surfaceBright = lerp(start.surfaceBright, stop.surfaceBright, fraction),
        surfaceDim = lerp(start.surfaceDim, stop.surfaceDim, fraction),
        surfaceContainerLowest = lerp(
            start.surfaceContainerLowest,
            stop.surfaceContainerLowest,
            fraction
        ),
        surfaceContainerLow = lerp(start.surfaceContainerLow, stop.surfaceContainerLow, fraction),
        surfaceContainer = lerp(start.surfaceContainer, stop.surfaceContainer, fraction),
        surfaceContainerHigh = lerp(
            start.surfaceContainerHigh,
            stop.surfaceContainerHigh,
            fraction
        ),
        surfaceContainerHighest = lerp(
            start.surfaceContainerHighest,
            stop.surfaceContainerHighest,
            fraction
        ),
        primaryFixed = lerp(start.primaryFixed, stop.primaryFixed, fraction),
        primaryFixedDim = lerp(start.primaryFixedDim, stop.primaryFixedDim, fraction),
        onPrimaryFixed = lerp(start.onPrimaryFixed, stop.onPrimaryFixed, fraction),
        onPrimaryFixedVariant = lerp(
            start.onPrimaryFixedVariant,
            stop.onPrimaryFixedVariant,
            fraction
        ),
        secondaryFixed = lerp(start.secondaryFixed, stop.secondaryFixed, fraction),
        secondaryFixedDim = lerp(start.secondaryFixedDim, stop.secondaryFixedDim, fraction),
        onSecondaryFixed = lerp(start.onSecondaryFixed, stop.onSecondaryFixed, fraction),
        onSecondaryFixedVariant = lerp(
            start.onSecondaryFixedVariant,
            stop.onSecondaryFixedVariant,
            fraction
        ),
        tertiaryFixed = lerp(start.tertiaryFixed, stop.tertiaryFixed, fraction),
        tertiaryFixedDim = lerp(start.tertiaryFixedDim, stop.tertiaryFixedDim, fraction),
        onTertiaryFixed = lerp(start.onTertiaryFixed, stop.onTertiaryFixed, fraction),
        onTertiaryFixedVariant = lerp(
            start.onTertiaryFixedVariant,
            stop.onTertiaryFixedVariant,
            fraction
        )
    )

@Composable
private fun rememberSystemContrastLevel(): Double {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) {
        context.getSystemService(UiModeManager::class.java)
            ?.contrast
            ?.toDouble()
            ?.coerceIn(-1.0, 1.0)
            ?: 0.0
    }
}

@Composable
private fun rememberSystemDynamicColorScheme(darkTheme: Boolean): ColorScheme {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration, darkTheme) {
        systemDynamicColorScheme(context, darkTheme)
    }
}

private fun systemDynamicColorScheme(context: Context, darkTheme: Boolean): ColorScheme =
    if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

internal fun extractSeedArgb(bitmap: Bitmap): Int? {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return null
    val readable = if (bitmap.config == Bitmap.Config.HARDWARE) {
        bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
    } else {
        bitmap
    }
    return try {
        val pixels = IntArray(width * height)
        readable.getPixels(pixels, 0, width, 0, 0, width, height)
        val quantized = QuantizerCelebi.quantize(pixels, 128)
        Score.score(quantized, 1, CurettoDefaultSeedArgb, true).firstOrNull()
    } finally {
        if (readable !== bitmap) readable.recycle()
    }
}
