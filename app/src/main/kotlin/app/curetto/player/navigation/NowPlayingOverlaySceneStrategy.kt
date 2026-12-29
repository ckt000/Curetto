package app.curetto.player.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import kotlin.math.roundToInt

private const val NOW_PLAYING_ENTER_DURATION_MS = 320
private const val NOW_PLAYING_EXIT_DURATION_MS = 280
private const val PREDICTIVE_BACK_TRANSLATION_FRACTION = 0.2f

/**
 * Renders the [NowPlayingKey] entry as an [OverlayScene] above the shell scene.
 *
 * [OverlayScene] content is emitted by [androidx.navigation3.ui.NavDisplay] next to (not inside)
 * the shell scene, so the sheet covers the navigation rail as well as the content.
 * [androidx.navigation3.ui.NavDisplay] does not animate overlay scenes, which is why the slide in /
 * slide out is owned by the scene: the enter animation runs when the content is first composed and
 * [OverlayScene.onRemove] runs the exit animation before the scene leaves composition.
 */
internal class NowPlayingOverlaySceneStrategy(
    private val predictiveBackProgress: MutableFloatState,
    private val skipNextEnter: MutableState<Boolean>
) : SceneStrategy<NavKey> {

    override fun SceneStrategyScope<NavKey>.calculateScene(
        entries: List<NavEntry<NavKey>>
    ): Scene<NavKey>? {
        val lastEntry = entries.lastOrNull() ?: return null
        if (lastEntry.contentKey != NOW_PLAYING_CONTENT_KEY) return null
        // An OverlayScene must always expose a non-empty overlaidEntries list.
        if (entries.size < 2) return null
        return NowPlayingOverlayScene(
            key = lastEntry.contentKey,
            entry = lastEntry,
            previousEntries = entries.dropLast(1),
            overlaidEntries = entries.dropLast(1),
            predictiveBackProgress = predictiveBackProgress,
            skipNextEnter = skipNextEnter
        )
    }
}

/**
 * Full-screen Now Playing sheet.
 *
 * The scene owns the two offsets that used to be hand-wired in the shell: [slideFraction] (1f is
 * fully below the window, 0f is in place) and the predictive back translation, which is read at
 * draw time from [predictiveBackProgress] so a gesture never recomposes the player subtree.
 */
private class NowPlayingOverlayScene(
    override val key: Any,
    private val entry: NavEntry<NavKey>,
    override val previousEntries: List<NavEntry<NavKey>>,
    override val overlaidEntries: List<NavEntry<NavKey>>,
    private val predictiveBackProgress: MutableFloatState,
    private val skipNextEnter: MutableState<Boolean>
) : OverlayScene<NavKey> {

    override val entries: List<NavEntry<NavKey>> = listOf(entry)

    private val slideFraction = Animatable(if (skipNextEnter.value) 0f else 1f)

    override val content: @Composable () -> Unit = {
        LaunchedEffect(Unit) {
            if (skipNextEnter.value) {
                skipNextEnter.value = false
                slideFraction.snapTo(0f)
            } else {
                slideFraction.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(
                        durationMillis = NOW_PLAYING_ENTER_DURATION_MS,
                        easing = FastOutSlowInEasing
                    )
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = slideFraction.value * size.height +
                        predictiveBackProgress.floatValue *
                        size.height *
                        PREDICTIVE_BACK_TRANSLATION_FRACTION
                }
        ) {
            // The shell stays composed underneath an overlay, so keep swallowing every pointer
            // event that does not reach the sheet itself.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    }
            )
            entry.Content()
        }
    }

    override suspend fun onRemove() {
        slideFraction.stop()
        val startFraction = (
            slideFraction.value +
                predictiveBackProgress.floatValue * PREDICTIVE_BACK_TRANSLATION_FRACTION
            ).coerceIn(0f, 1f)
        slideFraction.snapTo(startFraction)
        predictiveBackProgress.floatValue = 0f
        val remainingFraction = (1f - startFraction).coerceIn(0f, 1f)
        if (remainingFraction <= 0f) return
        val durationMs = (NOW_PLAYING_EXIT_DURATION_MS * remainingFraction)
            .roundToInt()
            .coerceAtLeast(1)
        slideFraction.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = durationMs,
                easing = FastOutSlowInEasing
            )
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false

        other as NowPlayingOverlayScene

        return key == other.key &&
            entry == other.entry &&
            previousEntries == other.previousEntries &&
            overlaidEntries == other.overlaidEntries
    }

    override fun hashCode(): Int {
        var result = key.hashCode()
        result = 31 * result + entry.hashCode()
        result = 31 * result + previousEntries.hashCode()
        result = 31 * result + overlaidEntries.hashCode()
        return result
    }

    override fun toString(): String = "NowPlayingOverlayScene(key=$key, entry=$entry, " +
        "previousEntries=$previousEntries, overlaidEntries=$overlaidEntries)"
}
