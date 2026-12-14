package io.github.raibowsky.audiobookkit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatPositionTest {
    private val portrait = FloatBounds(
        width = 360f, height = 720f, pillWidth = 96f, pillHeight = 52f,
        edge = 12f, top = 24f, bottom = 20f, dockTop = 600f, dockThreshold = 24f, snapDistance = 40f,
    )

    @Test fun dragCanCrossToolbarButStopsAtSafeEdges() {
        assertEquals(FloatPoint(12f, 24f), portrait.clamp(-20f, -30f))
        assertEquals(FloatPoint(252f, 648f), portrait.clamp(500f, 900f))
        assertEquals(FloatPoint(100f, 615f), portrait.clamp(100f, 615f))
        assertEquals(FloatPoint(252f, 548f), portrait.place(FloatPosition()))
    }

    @Test fun diagonalDropInMiddlePreservesBothAxes() {
        val point = portrait.drop(102f, 180f)
        assertEquals(FloatPosition(0.375f, 0.25f, false), point)
        assertEquals(FloatPoint(102f, 180f), portrait.place(point))
    }

    @Test fun edgeSnapKeepsHeightAndStopsAtQuarterWidthOnNarrowScreens() {
        assertEquals(FloatPosition(0f, 0.25f, false), portrait.drop(52f, 180f))
        assertEquals(FloatPosition(1f, 0.75f, false), portrait.drop(212f, 492f))
        assertTrue(portrait.drop(53f, 180f).x > 0f)
        assertTrue(portrait.drop(211f, 180f).x < 1f)
        val narrow = portrait.copy(width = 160f)
        assertEquals(0f, narrow.drop(22f, 180f).x, 0f)
        assertEquals(0.5f, narrow.drop(32f, 180f).x, 0f)
        assertEquals(1f, narrow.drop(42f, 180f).x, 0f)
    }

    @Test fun onlyBottomStripParksOnNearestSide() {
        assertFalse(portrait.drop(131f, 623f).docked)
        val left = portrait.drop(131f, 624f)
        assertEquals(FloatPosition(x = 0f), left)
        assertEquals(FloatPosition(), portrait.drop(132f, 624f))
        assertEquals(FloatPoint(12f, 548f), portrait.place(left))
        assertEquals(FloatPoint(12f, 648f), portrait.copy(dockTop = 700f).place(left))
    }

    @Test fun rotationAndToolbarChangesDoNotRewriteFreePosition() {
        val point = portrait.drop(102f, 492f)
        val landscape = portrait.copy(width = 720f, height = 360f, dockTop = 250f)
        assertEquals(FloatPoint(237f, 198f), landscape.place(point))
        assertEquals(FloatPoint(237f, 222f), landscape.copy(dockTop = 340f).place(point))
        assertEquals(FloatPoint(102f, 492f), portrait.place(point))
    }

    @Test fun collapsedDimensionsHaveNoDivisionByZeroOrInvertedBounds() {
        val tight = portrait.copy(width = 100f)
        assertEquals(FloatPoint(2f, 180f), tight.place(tight.drop(30f, 180f)))
        for (size in listOf(-1f, 0f, 1f, 40f)) {
            val tiny = portrait.copy(width = size, height = size, dockTop = size)
            val position = tiny.drop(100f, 200f)
            assertTrue(position.x in 0f..1f && position.y in 0f..1f)
            assertEquals(FloatPoint(0f, 0f), tiny.clamp(-50f, 20f))
            assertEquals(FloatPoint(0f, 0f), tiny.place(position))
        }
    }
}
