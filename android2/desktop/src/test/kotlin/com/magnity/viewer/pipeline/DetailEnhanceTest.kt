package com.magnity.viewer.pipeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.tanh

class DetailEnhanceTest {
    private val w = 120
    private val h = 90

    private fun field(at: (Int, Int) -> Float) = FloatArray(w * h) { at(it % w, it / w) }

    /** A band beside an edge is what made edges look thick in 2.30. */
    @Test fun nothingIsAddedBesideAStep() {
        for (turned in listOf(false, true)) {
            val f = field { x, y -> if ((if (turned) y else x) < 40) 22f else 27f }
            val out = DetailEnhance().apply(f, f, w, h, 20f, 30f)
            assertEquals(0f, f.indices.maxOf { abs(out[it] - f[it]) }, 0.02f)
        }
    }

    /** Out of focus: 2.31 drew jagged lines along such edges. */
    @Test fun nothingIsAddedOnASoftEdge() {
        for ((a, b) in listOf(1f to 0f, 0.9f to 0.4f, 0.4f to 0.9f)) {
            val f = field { x, y -> 25f + 3.5f * tanh((a * (x - 60) + b * (y - 45) + 0.003f * (y - 45) * (y - 45)) / 5f) }
            val out = DetailEnhance().apply(f, f, w, h, 20f, 30f)
            val most = (10 until h - 10).maxOf { y -> (10 until w - 10).maxOf { abs(out[y * w + it] - f[y * w + it]) } }
            assertEquals(0f, most, 0.05f)
        }
    }

    @Test fun faintTextureGetsStrongerEverywhereAlike() {
        val f = field { x, y -> 25f + 0.15f * sin(1.3f * x) * sin(1.1f * y) }
        val out = DetailEnhance().apply(f, f, w, h, 20f, 30f)
        fun spread(a: FloatArray, xs: IntRange, ys: IntRange) = ys.maxOf { y -> xs.maxOf { a[y * w + it] } - xs.minOf { a[y * w + it] } }
        val parts = listOf(8..50 to 8..40, 60..110 to 8..40, 8..50 to 48..80, 60..110 to 48..80).map { (x, y) -> spread(out, x, y) / spread(f, x, y) }
        assertTrue(parts.min() > 1.3f && parts.max() < 3.2f, "texture x$parts")
        assertTrue(parts.max() / parts.min() < 1.15f, "uneven: $parts")
    }

    /** The darkest and brightest parts keep their order and stay inside the range. */
    @Test fun theEndsOfTheRangeAreNotCrushed() {
        val f = field { x, y -> (if (x < 60) 20.3f else 29.7f) + 0.2f * sin(1.3f * x) * sin(1.1f * y) }
        val out = DetailEnhance().apply(f, f, w, h, 20f, 30f)
        assertTrue(out.all { it > 20f && it < 30f }, "${out.min()} … ${out.max()}")
    }
}
