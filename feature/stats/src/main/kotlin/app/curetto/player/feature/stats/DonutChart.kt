package app.curetto.player.feature.stats

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

internal data class DonutSlice(
    val key: String,
    val label: String,
    val value: Float,
    val shareText: String,
    val centerPrimary: String,
    val centerSecondary: String,
    val color: Color
)

internal data class DonutArc(
    val index: Int,
    val startAngleDeg: Float,
    val sweepAngleDeg: Float,
    val midAngleDeg: Float
)

internal data class CalloutLabelLayout(
    val sliceIndex: Int,
    val isRightSide: Boolean,
    val anchorX: Float,
    val anchorY: Float,
    val elbowX: Float,
    val elbowY: Float,
    val labelY: Float
)

internal fun computeDonutArcs(values: List<Float>, gapDegrees: Float = 1.8f): List<DonutArc> {
    val positive = values.mapIndexedNotNull { index, value ->
        if (value.isFinite() && value > 0f) index to value else null
    }
    if (positive.isEmpty()) return emptyList()
    if (positive.size == 1) {
        val (onlyIndex, _) = positive.single()
        return listOf(
            DonutArc(
                index = onlyIndex,
                startAngleDeg = -90f,
                sweepAngleDeg = 360f,
                midAngleDeg = 90f
            )
        )
    }

    val count = positive.size
    val safeGap = gapDegrees.coerceAtLeast(0f).coerceAtMost((360f / count) * 0.45f)
    val availableSweep = 360f - safeGap * count
    val minSweepDeg = min(2.0f, availableSweep / count)
    val totalWeight = positive.sumOf { it.second.toDouble() }.toFloat()

    val fixed = BooleanArray(count)
    val sweeps = FloatArray(count)
    var remainingSweep = availableSweep
    var remainingWeight = totalWeight

    while (true) {
        var newlyFixed = false
        for (i in 0 until count) {
            if (fixed[i]) continue
            val raw = if (remainingWeight > 0f) {
                (positive[i].second / remainingWeight) * remainingSweep
            } else {
                0f
            }
            if (raw < minSweepDeg) {
                fixed[i] = true
                sweeps[i] = minSweepDeg
                remainingSweep -= minSweepDeg
                remainingWeight -= positive[i].second
                newlyFixed = true
            }
        }
        if (!newlyFixed) break
    }

    for (i in 0 until count) {
        if (!fixed[i]) {
            sweeps[i] = if (remainingWeight > 0f) {
                (positive[i].second / remainingWeight) * remainingSweep
            } else {
                0f
            }
        }
    }

    var cursor = -90f
    return positive.indices.map { i ->
        val sweep = sweeps[i]
        val start = cursor
        val mid = start + sweep / 2f
        cursor += sweep + safeGap
        DonutArc(
            index = positive[i].first,
            startAngleDeg = start,
            sweepAngleDeg = sweep,
            midAngleDeg = mid
        )
    }
}

internal fun hitTestDonutSlice(
    tapX: Float,
    tapY: Float,
    centerX: Float,
    centerY: Float,
    innerRadius: Float,
    outerRadius: Float,
    arcs: List<DonutArc>
): Int? {
    if (arcs.isEmpty()) return null
    val dx = tapX - centerX
    val dy = tapY - centerY
    val distance = hypot(dx, dy)
    if (distance < innerRadius || distance > outerRadius) return null

    val tapAngle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
    for (arc in arcs) {
        val delta = ((tapAngle - arc.startAngleDeg) % 360f + 360f) % 360f
        if (delta < arc.sweepAngleDeg) return arc.index
    }
    return null
}

internal fun layoutCalloutLabels(
    arcs: List<DonutArc>,
    centerX: Float,
    centerY: Float,
    outerRadius: Float,
    labelMinY: Float,
    labelMaxY: Float,
    minSpacing: Float,
    maxCallouts: Int = 6
): List<CalloutLabelLayout> {
    if (arcs.isEmpty() || maxCallouts <= 0) return emptyList()

    val selected = arcs
        .sortedWith(compareByDescending<DonutArc> { it.sweepAngleDeg }.thenBy { it.index })
        .take(maxCallouts)

    val elbowRadius = outerRadius + (outerRadius * 0.16f).coerceAtLeast(1f)
    val left = ArrayList<RawCallout>()
    val right = ArrayList<RawCallout>()

    for (arc in selected) {
        val rad = Math.toRadians(arc.midAngleDeg.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        val raw = RawCallout(
            index = arc.index,
            isRightSide = cosA >= 0f,
            anchorX = centerX + outerRadius * cosA,
            anchorY = centerY + outerRadius * sinA,
            elbowX = centerX + elbowRadius * cosA,
            elbowY = centerY + elbowRadius * sinA
        )
        if (raw.isRightSide) right.add(raw) else left.add(raw)
    }

    val relaxedLeft = relaxCalloutColumn(left, labelMinY, labelMaxY, minSpacing)
    val relaxedRight = relaxCalloutColumn(right, labelMinY, labelMaxY, minSpacing)
    return (relaxedLeft + relaxedRight).sortedBy { it.sliceIndex }
}

private data class RawCallout(
    val index: Int,
    val isRightSide: Boolean,
    val anchorX: Float,
    val anchorY: Float,
    val elbowX: Float,
    val elbowY: Float
)

private fun relaxCalloutColumn(
    items: List<RawCallout>,
    labelMinY: Float,
    labelMaxY: Float,
    minSpacing: Float
): List<CalloutLabelLayout> {
    if (items.isEmpty()) return emptyList()
    val sorted = items.sortedWith(compareBy<RawCallout> { it.anchorY }.thenBy { it.index })
    val lo = minOf(labelMinY, labelMaxY)
    val hi = maxOf(labelMinY, labelMaxY)
    val safeSpacing = if (sorted.size > 1) {
        minOf(minSpacing.coerceAtLeast(0f), (hi - lo) / (sorted.size - 1))
    } else {
        0f
    }

    val ys = FloatArray(sorted.size) { sorted[it].elbowY.coerceIn(lo, hi) }
    for (i in 1 until ys.size) {
        val minAllowed = ys[i - 1] + safeSpacing
        if (ys[i] < minAllowed) ys[i] = minAllowed
    }
    if (ys.last() > hi) ys[ys.lastIndex] = hi
    for (i in ys.lastIndex - 1 downTo 0) {
        val maxAllowed = ys[i + 1] - safeSpacing
        if (ys[i] > maxAllowed) ys[i] = maxAllowed
    }
    for (i in ys.indices) {
        ys[i] = ys[i].coerceIn(lo, hi)
    }

    return sorted.mapIndexed { idx, raw ->
        CalloutLabelLayout(
            sliceIndex = raw.index,
            isRightSide = raw.isRightSide,
            anchorX = raw.anchorX,
            anchorY = raw.anchorY,
            elbowX = raw.elbowX,
            elbowY = raw.elbowY,
            labelY = ys[idx]
        )
    }
}

private data class DonutBounds(
    val centerX: Float,
    val centerY: Float,
    val ringRadius: Float,
    val strokeWidth: Float,
    val innerRadius: Float,
    val outerRadius: Float
)

private data class CachedCallout(
    val sliceIndex: Int,
    val sliceColor: Color,
    val anchor: Offset,
    val elbow: Offset,
    val tickEnd: Offset,
    val textTopLeft: Offset,
    val measured: TextLayoutResult
)

private fun computeDonutBounds(
    widthPx: Float,
    heightPx: Float,
    minStrokePx: Float,
    maxStrokePx: Float
): DonutBounds {
    val maxRingRadius = min(heightPx * 0.36f, widthPx * 0.20f).coerceAtLeast(1f)
    val strokeWidth = (maxRingRadius * 0.34f).coerceIn(minStrokePx, maxStrokePx)
    val ringRadius = (maxRingRadius - strokeWidth / 2f).coerceAtLeast(1f)
    val innerRadius = (ringRadius - strokeWidth / 2f).coerceAtLeast(0f)
    val outerRadius = ringRadius + strokeWidth / 2f
    return DonutBounds(
        centerX = widthPx / 2f,
        centerY = heightPx / 2f,
        ringRadius = ringRadius,
        strokeWidth = strokeWidth,
        innerRadius = innerRadius,
        outerRadius = outerRadius
    )
}

@Composable
internal fun InteractiveDonutChart(
    slices: List<DonutSlice>,
    selectedIndex: Int?,
    onSelectIndex: (Int?) -> Unit,
    centerDefaultPrimary: String,
    centerDefaultSecondary: String,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val arcs = remember(slices) { computeDonutArcs(slices.map { it.value }) }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

    val minStrokePx = with(density) { 16.dp.toPx() }
    val maxStrokePx = with(density) { 26.dp.toPx() }
    val selectedExtraStrokePx = with(density) { 4.dp.toPx() }
    val touchPaddingInnerPx = with(density) { 6.dp.toPx() }
    val touchPaddingOuterPx = with(density) { 10.dp.toPx() }
    val calloutMinYPaddingPx = with(density) { 14.dp.toPx() }
    val calloutMinSpacingPx = with(density) { 18.dp.toPx() }
    val sideMarginPx = with(density) { 4.dp.toPx() }
    val tickLenPx = with(density) { 8.dp.toPx() }
    val labelGapPx = with(density) { 4.dp.toPx() }
    val lineStrokePx = with(density) { 1.dp.toPx() }

    val baseLabelStyle = MaterialTheme.typography.labelSmall
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val outlineColor = MaterialTheme.colorScheme.outlineVariant

    val validSelectedIndex = selectedIndex?.takeIf { it in slices.indices }
    val selectedSlice = validSelectedIndex?.let { slices[it] }
    var visualSelectedIndex by remember { mutableStateOf(validSelectedIndex) }
    val selectionProgress = remember {
        Animatable(if (validSelectedIndex != null) 1f else 0f)
    }
    LaunchedEffect(validSelectedIndex) {
        if (validSelectedIndex != null) {
            if (visualSelectedIndex != validSelectedIndex) {
                visualSelectedIndex = validSelectedIndex
                selectionProgress.snapTo(0f)
            }
            selectionProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 180)
            )
        } else {
            selectionProgress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 160)
            )
            visualSelectedIndex = null
        }
    }
    val currentOnSelectIndex by rememberUpdatedState(onSelectIndex)
    val centerPrimary = selectedSlice?.centerPrimary ?: centerDefaultPrimary
    val centerSecondary = selectedSlice?.centerSecondary ?: centerDefaultSecondary

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(220.dp)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(arcs, validSelectedIndex) {
                    detectTapGestures { offset ->
                        val bounds = computeDonutBounds(
                            widthPx = size.width.toFloat(),
                            heightPx = size.height.toFloat(),
                            minStrokePx = minStrokePx,
                            maxStrokePx = maxStrokePx
                        )
                        val hit = hitTestDonutSlice(
                            tapX = offset.x,
                            tapY = offset.y,
                            centerX = bounds.centerX,
                            centerY = bounds.centerY,
                            innerRadius = (bounds.innerRadius - touchPaddingInnerPx)
                                .coerceAtLeast(0f),
                            outerRadius = bounds.outerRadius + touchPaddingOuterPx,
                            arcs = arcs
                        )
                        if (hit == null || hit == validSelectedIndex) {
                            currentOnSelectIndex(null)
                        } else {
                            currentOnSelectIndex(hit)
                        }
                    }
                }
                .drawWithCache {
                    val bounds = computeDonutBounds(
                        widthPx = size.width,
                        heightPx = size.height,
                        minStrokePx = minStrokePx,
                        maxStrokePx = maxStrokePx
                    )
                    val callouts = layoutCalloutLabels(
                        arcs = arcs,
                        centerX = bounds.centerX,
                        centerY = bounds.centerY,
                        outerRadius = bounds.outerRadius + selectedExtraStrokePx / 2f,
                        labelMinY = calloutMinYPaddingPx,
                        labelMaxY = (size.height - calloutMinYPaddingPx)
                            .coerceAtLeast(calloutMinYPaddingPx),
                        minSpacing = calloutMinSpacingPx
                    )
                    val cachedCallouts = callouts.mapNotNull { callout ->
                        val slice = slices.getOrNull(callout.sliceIndex) ?: return@mapNotNull null
                        val elbowEdgeX = if (callout.isRightSide) {
                            maxOf(
                                callout.elbowX,
                                bounds.centerX + bounds.outerRadius + tickLenPx
                            )
                        } else {
                            minOf(
                                callout.elbowX,
                                bounds.centerX - bounds.outerRadius - tickLenPx
                            )
                        }
                        val tickEndX = if (callout.isRightSide) {
                            elbowEdgeX + tickLenPx
                        } else {
                            elbowEdgeX - tickLenPx
                        }
                        val availableWidth = if (callout.isRightSide) {
                            (size.width - (tickEndX + labelGapPx) - sideMarginPx)
                                .toInt()
                                .coerceAtLeast(1)
                        } else {
                            ((tickEndX - labelGapPx) - sideMarginPx)
                                .toInt()
                                .coerceAtLeast(1)
                        }
                        val measured = textMeasurer.measure(
                            text = "${slice.label} (${slice.shareText})",
                            style = baseLabelStyle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(maxWidth = availableWidth)
                        )
                        val textX = if (callout.isRightSide) {
                            tickEndX + labelGapPx
                        } else {
                            (tickEndX - labelGapPx - measured.size.width)
                                .coerceAtLeast(sideMarginPx)
                        }
                        val textY = (callout.labelY - measured.size.height / 2f)
                            .coerceIn(0f, (size.height - measured.size.height).coerceAtLeast(0f))
                        CachedCallout(
                            sliceIndex = callout.sliceIndex,
                            sliceColor = slice.color,
                            anchor = Offset(callout.anchorX, callout.anchorY),
                            elbow = Offset(elbowEdgeX, callout.labelY),
                            tickEnd = Offset(tickEndX, callout.labelY),
                            textTopLeft = Offset(textX, textY),
                            measured = measured
                        )
                    }
                    val baseLineColor = outlineColor.copy(alpha = 0.9f)
                    val dimmedLineColor = outlineColor.copy(alpha = 0.45f)
                    val dimmedTextColor = onSurfaceVariant.copy(alpha = 0.5f)
                    onDrawBehind {
                        val activeVisualIndex = visualSelectedIndex?.takeIf { it in slices.indices }
                        val progress = selectionProgress.value
                        val hasSelection = activeVisualIndex != null && progress > 0f

                        arcs.forEach { arc ->
                            val slice = slices.getOrNull(arc.index) ?: return@forEach
                            val isSelected = activeVisualIndex == arc.index
                            val alpha = when {
                                !hasSelection -> 1f
                                isSelected -> 1f
                                else -> 1f - 0.58f * progress
                            }
                            val extraStroke = if (isSelected) {
                                selectedExtraStrokePx * progress
                            } else {
                                0f
                            }
                            val arcStrokeWidth = bounds.strokeWidth + extraStroke
                            val radius = bounds.ringRadius + extraStroke / 2f
                            drawArc(
                                color = slice.color.copy(alpha = alpha),
                                startAngle = arc.startAngleDeg,
                                sweepAngle = arc.sweepAngleDeg,
                                useCenter = false,
                                topLeft = Offset(bounds.centerX - radius, bounds.centerY - radius),
                                size = Size(radius * 2f, radius * 2f),
                                style = Stroke(width = arcStrokeWidth, cap = StrokeCap.Butt)
                            )
                        }

                        cachedCallouts.forEach { callout ->
                            val isSelected = activeVisualIndex == callout.sliceIndex
                            val isDimmed = hasSelection && !isSelected
                            val lineColor = when {
                                isSelected -> lerp(baseLineColor, callout.sliceColor, progress)
                                isDimmed -> lerp(baseLineColor, dimmedLineColor, progress)
                                else -> baseLineColor
                            }
                            val textColor = when {
                                isSelected -> lerp(onSurfaceVariant, onSurface, progress)
                                isDimmed -> lerp(onSurfaceVariant, dimmedTextColor, progress)
                                else -> onSurfaceVariant
                            }
                            drawLine(
                                color = lineColor,
                                start = callout.anchor,
                                end = callout.elbow,
                                strokeWidth = lineStrokePx
                            )
                            drawLine(
                                color = lineColor,
                                start = callout.elbow,
                                end = callout.tickEnd,
                                strokeWidth = lineStrokePx
                            )
                            drawText(
                                textLayoutResult = callout.measured,
                                color = textColor,
                                topLeft = callout.textTopLeft
                            )
                        }
                    }
                }
        )

        Column(
            modifier = Modifier.widthIn(max = 88.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = centerPrimary,
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = centerSecondary,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}
