package com.magnity.viewer.pipeline

import java.util.Random
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/** TemporalDenoise: still noise goes down, a pan leaves little of the last frame behind
 *  (the ghosting reports of 2.17.6), a new key starts over. */
class TemporalDenoiseTest {
    private val w = 160
    private val h = 120

    /** An indoor-like texture, °C: ~1 °C of detail at 6–20 px periods (books, shelf edges)
     *  over a slow gradient — about the contrast of the real MAG160 frames of the 2.17.6
     *  ghosting study. */
    private fun scene(x: Float, y: Float) =
        24f + 0.35f * sin(x * 0.55f + 0.3f * y) + 0.25f * sin(y * 0.8f) * cos(x * 0.31f) +
            0.3f * sin((x - y) * 0.37f) + 0.5f * sin(x * 0.05f) * cos(y * 0.04f)

    private fun clean(shift: Float) = FloatArray(w * h) { scene(it % w + shift, (it / w).toFloat()) }
    private fun noisy(shift: Float, sigma: Float, rng: Random) =
        clean(shift).also { a -> for (i in a.indices) a[i] += sigma * rng.nextGaussian().toFloat() }

    @Test
    fun stillNoiseIsReduced() {
        val rng = Random(1)
        val td = TemporalDenoise()
        var out = FloatArray(0)
        repeat(40) { out = td.apply(noisy(0f, 0.1f, rng), 1) }
        val ref = clean(0f)
        val rms = sqrt(out.indices.sumOf { val d = (out[it] - ref[it]).toDouble(); d * d } / out.size)
        assertTrue(rms < 0.1 * MAX_STILL_NOISE, "noise left %.4f °C of 0.1".format(rms))
    }

    @Test
    fun panLeavesLittleOfThePreviousFrame() {
        for ((speed, limit) in PAN_LIMITS) {
            val rng = Random(2)
            val td = TemporalDenoise()
            var num = 0.0
            var den = 0.0
            // held still for 16 frames (the noise estimate settles), then a steady pan
            val pos = { t: Int -> speed * maxOf(0, t - 16) }
            for (t in 0 until 56) {
                val out = td.apply(noisy(pos(t), 0.1f, rng), 1)
                if (t < 26) continue
                val cur = clean(pos(t))
                val prev = clean(pos(t - 1))
                for (i in out.indices) {
                    val d = (prev[i] - cur[i]).toDouble()
                    num += (out[i] - cur[i]) * d
                    den += d * d
                }
            }
            val share = num / den
            assertTrue(share < limit, "pan $speed px/frame: %.3f of the previous frame left (limit $limit)".format(share))
        }
    }

    @Test
    fun panAfterALongStillStretchDoesNotGhost() {
        // held still long enough for k to reach K_STILL, then a pan: the first frame that
        // moves must put k back, so the pan's first frames ghost no more than usual
        val rng = Random(4)
        val td = TemporalDenoise()
        var num = 0.0
        var den = 0.0
        val pos = { t: Int -> maxOf(0, t - 40).toFloat() }
        for (t in 0 until 50) {
            val out = td.apply(noisy(pos(t), 0.1f, rng), 1)
            if (t <= 40) continue
            val cur = clean(pos(t))
            val prev = clean(pos(t - 1))
            for (i in out.indices) {
                val d = (prev[i] - cur[i]).toDouble()
                num += (out[i] - cur[i]) * d
                den += d * d
            }
        }
        val share = num / den
        assertTrue(share < PAN_LIMITS[0].second, "pan after stillness: %.3f of the previous frame left".format(share))
    }

    @Test
    fun newKeyStartsOver() {
        val rng = Random(3)
        val td = TemporalDenoise()
        repeat(10) { td.apply(noisy(0f, 0.1f, rng), 1) }
        val f = noisy(5f, 0.1f, rng)
        assertContentEquals(f, td.apply(f.copyOf(), 2))
    }

    private companion object {
        /** Share of the still noise left after 40 frames (2.17.6: ~62 % at k = 2; 2.17.26:
         *  ~45 % with k rising to 3 once the frame is still). */
        const val MAX_STILL_NOISE = 0.55
        /** Pan speed (px/frame) → most of the previous frame allowed in the output. Measured
         *  2026-12-13 on this scene: k = 2 (2.17.6) 0.30 / 0.11 / 0.03; k = 3 (before) 0.54 /
         *  0.24 / 0.09 — the limits sit between, so a return to the old ghosting fails. */
        val PAN_LIMITS = listOf(1f to 0.40, 2f to 0.16, 4f to 0.05)
    }
}
