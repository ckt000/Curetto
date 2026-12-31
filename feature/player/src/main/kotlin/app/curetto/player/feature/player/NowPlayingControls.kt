package app.curetto.player.feature.player

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.curetto.player.core.designsystem.R as DesignR
import app.curetto.player.core.designsystem.component.fixedLineHeightSlot
import app.curetto.player.core.designsystem.format.formatDurationMs
import app.curetto.player.core.model.PlayOrderMode

/**
 * Playback position is polled every 500 ms. Interpolating the drawn fraction over the same window
 * turns those steps into continuous motion.
 */
internal const val POSITION_INTERPOLATION_MS = 500

/**
 * Content-box height below which the wide Now Playing layout and the lyrics page switch to their
 * compact form. No window-size-class breakpoint matches it: the nearest,
 * [androidx.window.core.layout.WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND], is 480dp, and the
 * content box is already reduced by the safe-drawing insets, so the two are not the same quantity.
 */
internal val COMPACT_LANDSCAPE_MAX_HEIGHT = 520.dp

/**
 * Smoothly interpolates forward playback ticks for the active track while snapping immediately on
 * track switches, backward jumps, paused seeks, and user drags so bars never rewind backwards.
 */
@Composable
internal fun rememberSmoothPlaybackFraction(
    trackFileId: Long?,
    fraction: Float,
    isPlaying: Boolean,
    allowAnimation: Boolean = true
): State<Float> {
    val target = fraction.coerceIn(0f, 1f)
    val lastTrackId = remember { mutableStateOf(trackFileId) }
    val lastTarget = remember { mutableFloatStateOf(target) }
    val shouldAnimate = allowAnimation &&
        isPlaying &&
        lastTrackId.value == trackFileId &&
        target >= lastTarget.floatValue
    SideEffect {
        lastTrackId.value = trackFileId
        lastTarget.floatValue = target
    }
    val interpolationSpec = remember {
        tween<Float>(durationMillis = POSITION_INTERPOLATION_MS, easing = LinearEasing)
    }
    val holdSpec = remember { snap<Float>() }
    return animateFloatAsState(
        targetValue = target,
        animationSpec = if (shouldAnimate) interpolationSpec else holdSpec,
        label = "playbackFraction"
    )
}

@Composable
internal fun PlaybackProgressSection(
    trackFileId: Long?,
    durationMs: Long,
    shownPositionMs: Long,
    shownFraction: Float,
    isPlaying: Boolean,
    onDragUpdate: (Float?) -> Unit,
    onSeekToFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
    animateFraction: Boolean = true
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxWidth()) {
        PlaybackScrubber(
            trackFileId = trackFileId,
            durationMs = durationMs,
            shownPositionMs = shownPositionMs,
            shownFraction = shownFraction,
            isPlaying = isPlaying,
            onDragUpdate = onDragUpdate,
            onSeekToFraction = onSeekToFraction,
            animateFraction = animateFraction
        )
        val labelStyle = MaterialTheme.typography.labelMedium
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatDurationMs(shownPositionMs),
                style = labelStyle,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.fixedLineHeightSlot(labelStyle)
            )
            Text(
                text = formatDurationMs(durationMs),
                style = labelStyle,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.fixedLineHeightSlot(labelStyle)
            )
        }
    }
}

@Composable
private fun PlaybackScrubber(
    trackFileId: Long?,
    durationMs: Long,
    shownPositionMs: Long,
    shownFraction: Float,
    isPlaying: Boolean,
    onDragUpdate: (Float?) -> Unit,
    onSeekToFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
    animateFraction: Boolean = true
) {
    val scheme = MaterialTheme.colorScheme
    var barWidthPx by remember { mutableIntStateOf(0) }
    val currentBarWidthPx by rememberUpdatedState(barWidthPx)
    val currentDurationMs by rememberUpdatedState(durationMs)
    val currentOnDragUpdate by rememberUpdatedState(onDragUpdate)
    val currentOnSeekToFraction by rememberUpdatedState(onSeekToFraction)
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val currentIsRtl by rememberUpdatedState(isRtl)
    val fractionAt: (Float) -> Float = { x ->
        val width = currentBarWidthPx
        if (width > 0) {
            val raw = (x / width.toFloat()).coerceIn(0f, 1f)
            if (currentIsRtl) 1f - raw else raw
        } else {
            0f
        }
    }
    DisposableEffect(Unit) {
        onDispose { currentOnDragUpdate(null) }
    }
    val drawnFractionState = rememberSmoothPlaybackFraction(
        trackFileId = trackFileId,
        fraction = shownFraction,
        isPlaying = isPlaying,
        allowAnimation = animateFraction
    )
    // Read in composition so the semantics node is rebuilt with the current position; the drawn
    // fraction is only used for the bar itself.
    val accessibleFraction = shownFraction.coerceIn(0f, 1f)
    val scrubberDescription = stringResource(R.string.scrubber_description)
    val scrubberState = stringResource(
        R.string.scrubber_state,
        formatDurationMs(shownPositionMs),
        formatDurationMs(durationMs)
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .onSizeChanged { barWidthPx = it.width }
            // The wavy indicator publishes its own progress node; clearing it leaves a single
            // slider node that TalkBack and D-pad users can read and move.
            .clearAndSetSemantics {
                contentDescription = scrubberDescription
                stateDescription = scrubberState
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = accessibleFraction,
                    range = 0f..1f,
                    steps = 0
                )
                // Goes through the same seek path as a tap so the bar holds the requested
                // fraction until the polled position converges.
                setProgress { value ->
                    if (currentDurationMs > 0L) {
                        currentOnSeekToFraction(value.coerceIn(0f, 1f))
                        true
                    } else {
                        false
                    }
                }
            }
            .pointerInput(trackFileId) {
                var currentFraction: Float? = null
                try {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (currentDurationMs <= 0L) return@detectHorizontalDragGestures
                            val fraction = fractionAt(offset.x)
                            currentFraction = fraction
                            currentOnDragUpdate(fraction)
                        },
                        onHorizontalDrag = { change, _ ->
                            if (currentDurationMs <= 0L) {
                                if (currentFraction != null) {
                                    currentFraction = null
                                    currentOnDragUpdate(null)
                                }
                                return@detectHorizontalDragGestures
                            }
                            val fraction = fractionAt(change.position.x)
                            currentFraction = fraction
                            currentOnDragUpdate(fraction)
                        },
                        onDragEnd = {
                            val fraction = currentFraction
                            currentFraction = null
                            // Seek first: the caller holds the fraction until the position
                            // converges, so releasing the drag afterwards cannot snap the bar back.
                            if (fraction != null && currentDurationMs > 0L) {
                                currentOnSeekToFraction(fraction)
                            }
                            currentOnDragUpdate(null)
                        },
                        onDragCancel = {
                            currentFraction = null
                            currentOnDragUpdate(null)
                        }
                    )
                } finally {
                    if (currentFraction != null) {
                        currentFraction = null
                        currentOnDragUpdate(null)
                    }
                }
            }
            .pointerInput(trackFileId) {
                detectTapGestures { offset ->
                    if (currentDurationMs > 0L) {
                        currentOnSeekToFraction(fractionAt(offset.x))
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        LinearWavyProgressIndicator(
            progress = { drawnFractionState.value },
            modifier = Modifier.fillMaxWidth(),
            color = scheme.primary,
            trackColor = scheme.surfaceVariant,
            amplitude = { if (isPlaying) 1f else 0f }
        )
    }
}

@Composable
internal fun PlayOrderButton(
    mode: PlayOrderMode,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val labelSmallStyle = MaterialTheme.typography.labelSmall
    val iconRes = when (mode) {
        PlayOrderMode.SEQUENTIAL -> DesignR.drawable.ic_shuffle
        PlayOrderMode.SHUFFLE -> DesignR.drawable.ic_shuffle_on
        PlayOrderMode.SMART_PICK -> DesignR.drawable.ic_auto_awesome
    }
    val modeLabel = stringResource(mode.displayLabelRes())
    val actionDescription = when (mode) {
        PlayOrderMode.SEQUENTIAL -> stringResource(R.string.order_desc_sequential)
        PlayOrderMode.SHUFFLE -> stringResource(R.string.order_desc_shuffle)
        PlayOrderMode.SMART_PICK -> stringResource(R.string.order_desc_smart)
    }
    val badge = when (mode) {
        PlayOrderMode.SEQUENTIAL -> null
        PlayOrderMode.SHUFFLE, PlayOrderMode.SMART_PICK -> modeLabel
    }
    val tint = if (mode == PlayOrderMode.SEQUENTIAL) {
        scheme.onSurfaceVariant
    } else {
        scheme.primary
    }
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                onClickLabel = actionDescription,
                onClick = onClick
            )
            .semantics {
                contentDescription = modeLabel
            }
            .testTag("player_order_button"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .clearAndSetSemantics {}
                .padding(horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(if (badge != null) 22.dp else 24.dp)
            )
            if (badge != null) {
                Text(
                    text = badge,
                    style = labelSmallStyle,
                    color = scheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fixedLineHeightSlot(labelSmallStyle)
                )
            }
        }
    }
}

@Composable
internal fun PlayPauseButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 72.dp,
    iconSize: Dp = 36.dp
) {
    FilledIconButton(
        onClick = onClick,
        modifier = modifier.size(size),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary
        )
    ) {
        Icon(
            painter = painterResource(
                if (isPlaying) {
                    DesignR.drawable.ic_pause
                } else {
                    DesignR.drawable.ic_play_arrow
                }
            ),
            contentDescription = if (isPlaying) {
                stringResource(R.string.action_pause)
            } else {
                stringResource(R.string.action_play)
            },
            modifier = Modifier.size(iconSize)
        )
    }
}
