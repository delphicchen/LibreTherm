package com.magnity.viewer.pipeline

import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

class EdgeGateTest {
    private val w = 120
    private val h = 160

    /** 3 °C on the display, 50 mK noise, a 1 °C step down the middle. */
    private fun scene(seed: Long, step: Float) = Random(seed).let { r ->
        FloatArray(w * h) { i -> 20f + (if (i % w >= w / 2) step else 0f) + 0.05f * r.nextGaussian().toFloat() }
    }

    @Test fun noiseLeavesTheLinesWhole() {
        val g = EdgeGate().of(scene(1, 0f), w, h, 3f)
        assertTrue(g.average() > 0.8, "share left ${g.average()}")
        assertTrue(g.count { it < 0.35f } < g.size / 200, "holes: ${g.count { it < 0.35f }}")
        var rough = 0.0
        for (y in 0 until h) for (x in 1 until w) rough += abs(g[y * w + x] - g[y * w + x - 1])
        assertTrue(rough / g.size < 0.08, "roughness ${rough / g.size}")
    }

    @Test fun noLineWhereTheThermalPictureHasTheEdge() {
        val g = EdgeGate().of(scene(2, 1f), w, h, 3f)
        for (y in 0 until h) {
            assertTrue(g[y * w + w / 2] < 0.05f && g[y * w + w / 2 - 1] < 0.05f, "row $y: ${g[y * w + w / 2]}")
        }
        val away = (0 until h).map { g[it * w + w / 2 + 6] }.average()
        assertTrue(away > 0.7, "6 pixels beside the edge: $away")
    }

    @Test fun anotherSizeWorks() {
        val e = EdgeGate()
        e.of(scene(3, 0f), w, h, 3f)
        val g = e.of(FloatArray(256 * 192) { 20f }, 256, 192, 3f)
        assertTrue(g.size == 256 * 192 && g.all { it == 1f })
    }
}
