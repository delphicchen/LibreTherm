package com.magnity.viewer.usb

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The user's own temperature points for the X3. */
class X3CalibrationTest {
    private fun near(a: Float, b: Float, by: Float = 0.05f) = assertTrue(abs(a - b) < by, "$a, not $b")

    @Test
    fun withoutPointsItIsTheEstimate() {
        for (r in listOf(100f, 212.8f, 413.3f)) near(X3Calibration().celsius(r), X3Frames.rough(r), 1e-3f)
    }

    @Test
    fun onePointMovesTheLine() {
        val c = assertNotNull(X3Calibration().plus(212.8f, 22f))
        near(c.celsius(212.8f), 22f)
        near(c.celsius(312.8f) - c.celsius(212.8f), 100 * X3Frames.ROUGH_SLOPE)
        // two points too close for a slope: their mean
        val d = assertNotNull(c.plus(222.8f, 24f))
        near(d.celsius(217.8f), 23f)
    }

    @Test
    fun twoPointsGiveTheirOwnSlope() {
        val c = assertNotNull(X3Calibration().plus(130f, 0f)?.plus(330f, 50f))
        near(c.celsius(130f), 0f); near(c.celsius(330f), 50f); near(c.celsius(230f), 25f)
    }

    @Test
    fun measuredAgainReplaces() {
        val c = assertNotNull(X3Calibration().plus(130f, 0f)?.plus(330f, 50f)?.plus(332f, 60f))
        assertEquals(2, c.points.size)
        near(c.celsius(332f), 60f)
    }

    @Test
    fun aMistypedTemperatureIsTurnedAway() {
        val c = assertNotNull(X3Calibration().plus(130f, 0f))
        assertNull(c.plus(330f, 500f))
        assertNull(c.plus(330f, -20f))
    }

    @Test
    fun savedAndReadBack() {
        val c = assertNotNull(X3Calibration().plus(130.5f, 0f)?.plus(330f, 50.25f))
        assertEquals(c.points, X3Calibration.parse(c.text()).points)
        assertTrue(X3Calibration.parse("").points.isEmpty())
        assertTrue(X3Calibration.parse("x:1;NaN:3;5").points.isEmpty())
    }

    @Test
    fun onlySteadyAnswersCount() {
        assertNull(X3Calibration.steady(listOf(200f, 201f)))
        assertNull(X3Calibration.steady(listOf(200f, 220f, 201f)))
        near(assertNotNull(X3Calibration.steady(listOf(90f, 200f, 201f, 202f))), 201f)
    }
}
