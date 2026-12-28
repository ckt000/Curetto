package app.curetto.player.feature.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal class CollapseDragState(
    val offset: Animatable<Float, AnimationVector1D>,
    val modifier: Modifier,
    val hostModifier: Modifier,
    val topBarModifier: Modifier,
    val artworkModifier: Modifier
)

/**
 * Resolves drag handles in the coordinate space of the fixed host. The stored [LayoutCoordinates]
 * are live, so `contains` measures the current position of the top bar and artwork even while the
 * page is translated by the collapse drag.
 */
private class CollapseDragBounds {
    private var hostCoordinates: LayoutCoordinates? = null
    private var topBarCoordinates: LayoutCoordinates? = null
    private var artworkCoordinates: LayoutCoordinates? = null

    val hostModifier: Modifier = Modifier.onGloballyPositioned { hostCoordinates = it }
    val topBarModifier: Modifier = Modifier.onGloballyPositioned { topBarCoordinates = it }
    val artworkModifier: Modifier = Modifier.onGloballyPositioned { artworkCoordinates = it }

    fun contains(position: Offset): Boolean {
        val host = hostCoordinates
        if (host == null || !host.isAttached) return false
        return host.containsTarget(topBarCoordinates, position) ||
            host.containsTarget(artworkCoordinates, position)
    }
}

private fun LayoutCoordinates.containsTarget(
    target: LayoutCoordinates?,
    position: Offset
): Boolean {
    if (target == null || !target.isAttached) return false
    val topLeft = localPositionOf(target, Offset.Zero)
    return Rect(topLeft, target.size.toSize()).contains(position)
}

/**
 * Tracks a downward drag on the artwork or top bar while the regular player page is showing.
 * The page follows the finger, then either collapses at [onCollapse] or springs back.
 */
@Composable
internal fun rememberCollapseDragState(
    enabled: Boolean,
    isPresented: Boolean,
    scrollState: ScrollState,
    onCollapse: () -> Unit
): CollapseDragState {
    val offset = remember { Animatable(0f) }
    val bounds = remember { CollapseDragBounds() }
    val isCollapsingState = remember { mutableStateOf(false) }
    var isCollapsing by isCollapsingState
    val currentOnCollapse by rememberUpdatedState(onCollapse)
    val currentIsPresented by rememberUpdatedState(isPresented)
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val collapseThreshold = with(density) { 120.dp.toPx() }
    val flingThreshold = with(density) { 600.dp.toPx() }

    LaunchedEffect(enabled) {
        if (!enabled) {
            offset.snapTo(0f)
            isCollapsing = false
        }
    }

    LaunchedEffect(isPresented, lifecycleState) {
        if (isPresented && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            offset.snapTo(0f)
            isCollapsing = false
        }
    }

    val modifier = if (!enabled) {
        Modifier
    } else {
        Modifier.pointerInput(scrollState, collapseThreshold, flingThreshold, touchSlop) {
            val velocityTracker = VelocityTracker()
            coroutineScope {
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial
                    )
                    if (!currentIsPresented || isCollapsing || !bounds.contains(down.position)) {
                        return@awaitEachGesture
                    }
                    velocityTracker.resetTracking()
                    velocityTracker.addPosition(down.uptimeMillis, down.position)
                    var dragging = false
                    var releasedNormally = false
                    var lastY = down.position.y
                    var dragOffset = 0f

                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            releasedNormally = !change.isConsumed
                            break
                        }
                        val dy = change.position.y - lastY
                        if (!dragging) {
                            if (change.isConsumed) break
                            val totalDy = change.position.y - down.position.y
                            val totalDx = change.position.x - down.position.x
                            if (totalDy < -touchSlop ||
                                (abs(totalDx) > touchSlop && abs(totalDx) >= totalDy)
                            ) {
                                break
                            }
                            if (totalDy > touchSlop && totalDy > abs(totalDx)) {
                                if (scrollState.value > 0) break
                                dragging = true
                                dragOffset = offset.value
                            }
                        }
                        if (dragging) {
                            change.consume()
                            dragOffset = (dragOffset + dy).coerceAtLeast(0f)
                            velocityTracker.addPosition(change.uptimeMillis, change.position)
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                offset.snapTo(dragOffset)
                            }
                        }
                        lastY = change.position.y
                    }

                    if (dragging) {
                        val velocityY = if (releasedNormally) {
                            velocityTracker.calculateVelocity().y
                        } else {
                            0f
                        }
                        if (releasedNormally &&
                            (dragOffset >= collapseThreshold || velocityY >= flingThreshold)
                        ) {
                            isCollapsing = true
                            currentOnCollapse()
                        } else {
                            launch {
                                offset.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    return CollapseDragState(
        offset = offset,
        modifier = modifier,
        hostModifier = bounds.hostModifier,
        topBarModifier = bounds.topBarModifier,
        artworkModifier = bounds.artworkModifier
    )
}
