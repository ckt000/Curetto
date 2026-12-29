package app.curetto.player.feature.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DonutChartGeometryTest {
    @Test
    fun `computeDonutArcs handles empty and all-zero inputs`() {
        assertTrue(computeDonutArcs(emptyList()).isEmpty())
        assertTrue(computeDonutArcs(listOf(0f, -5f, Float.NaN)).isEmpty())
    }

    @Test
    fun `computeDonutArcs allocates full circle with no gap for single positive slice`() {
        val arcs = computeDonutArcs(listOf(0f, 10f, 0f), gapDegrees = 2f)

        assertEquals(1, arcs.size)
        val arc = arcs.single()
        assertEquals(1, arc.index)
        assertEquals(-90f, arc.startAngleDeg, 1e-4f)
        assertEquals(360f, arc.sweepAngleDeg, 1e-4f)
    }

    @Test
    fun `computeDonutArcs sums sweeps plus gaps to full circle and keeps tiny slice visible`() {
        val gap = 1.8f
        val values = listOf(1000f, 1f, 200f)
        val arcs = computeDonutArcs(values, gapDegrees = gap)

        assertEquals(3, arcs.size)
        val totalSweepAndGaps = arcs.sumOf { it.sweepAngleDeg.toDouble() } + gap * arcs.size
        assertEquals(360.0, totalSweepAndGaps, 0.05)
        assertTrue("Tiny slice should be visible", arcs[1].sweepAngleDeg >= 2.0f - 1e-3f)
        assertTrue(arcs[0].sweepAngleDeg > arcs[2].sweepAngleDeg)
    }

    @Test
    fun `hitTestDonutSlice distinguishes hole, outside, and cardinal sectors`() {
        val arcs = computeDonutArcs(listOf(1f, 1f, 1f, 1f), gapDegrees = 0f)
        val cx = 100f
        val cy = 100f
        val inner = 40f
        val outer = 80f

        assertNull(hitTestDonutSlice(cx, cy, cx, cy, inner, outer, arcs))
        assertNull(hitTestDonutSlice(cx + 20f, cy, cx, cy, inner, outer, arcs))
        assertNull(hitTestDonutSlice(cx + 95f, cy, cx, cy, inner, outer, arcs))

        // Starting at -90 deg (12 o'clock) clockwise:
        // [0] top-right, [1] bottom-right, [2] bottom-left, [3] top-left.
        assertEquals(0, hitTestDonutSlice(cx + 42f, cy - 42f, cx, cy, inner, outer, arcs))
        assertEquals(1, hitTestDonutSlice(cx + 42f, cy + 42f, cx, cy, inner, outer, arcs))
        assertEquals(2, hitTestDonutSlice(cx - 42f, cy + 42f, cx, cy, inner, outer, arcs))
        assertEquals(3, hitTestDonutSlice(cx - 42f, cy - 42f, cx, cy, inner, outer, arcs))
    }

    @Test
    fun `layoutCalloutLabels caps count, splits sides, and avoids collisions`() {
        assertTrue(
            layoutCalloutLabels(
                arcs = emptyList(),
                centerX = 100f,
                centerY = 100f,
                outerRadius = 60f,
                labelMinY = 10f,
                labelMaxY = 190f,
                minSpacing = 18f
            ).isEmpty()
        )

        val values = listOf(30f, 25f, 15f, 10f, 8f, 7f, 3f, 2f)
        val arcs = computeDonutArcs(values, gapDegrees = 1f)
        val layouts = layoutCalloutLabels(
            arcs = arcs,
            centerX = 200f,
            centerY = 110f,
            outerRadius = 60f,
            labelMinY = 14f,
            labelMaxY = 206f,
            minSpacing = 20f,
            maxCallouts = 6
        )

        assertEquals(6, layouts.size)
        val pickedIndices = layouts.map { it.sliceIndex }.toSet()
        assertEquals(setOf(0, 1, 2, 3, 4, 5), pickedIndices)

        val right = layouts.filter { it.isRightSide }.sortedBy { it.labelY }
        val left = layouts.filter { !it.isRightSide }.sortedBy { it.labelY }
        assertTrue(right.isNotEmpty())
        assertTrue(left.isNotEmpty())

        listOf(left, right).forEach { column ->
            column.forEach { item ->
                assertTrue(item.labelY >= 14f - 1e-3f)
                assertTrue(item.labelY <= 206f + 1e-3f)
            }
            for (i in 1 until column.size) {
                assertTrue(
                    "Expected spacing >= 20f, got ${column[i].labelY - column[i - 1].labelY}",
                    column[i].labelY - column[i - 1].labelY >= 20f - 1e-3f
                )
            }
        }
    }
}
