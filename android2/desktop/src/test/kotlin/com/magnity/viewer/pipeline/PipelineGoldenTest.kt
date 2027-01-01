package com.magnity.viewer.pipeline

import java.util.Random
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Characterisation: fixed inputs through the shared display stages, outputs hashed. A refactor
 * (or a speed-up) must leave every hash as it is; a deliberate change of output updates them —
 * say why in the commit. Hashes are of the exact float bits / ARGB values.
 */
class PipelineGoldenTest {
    private val w = 160
    private val h = 120

    private fun field(seed: Long): FloatArray {
        val rng = Random(seed)
        return FloatArray(w * h) {
            val x = it % w; val y = it / w
            22f + 6f * kotlin.math.exp(-((x - 60f) * (x - 60f) + (y - 50f) * (y - 50f)) / 300f) +
                0.01f * x + 0.08f * rng.nextGaussian().toFloat()
        }
    }

    private fun crc(a: FloatArray) = CRC32().apply { for (v in a) { val b = v.toRawBits(); update(b); update(b ushr 8); update(b ushr 16); update(b ushr 24) } }.value
    private fun crc(a: IntArray) = CRC32().apply { for (v in a) { update(v); update(v ushr 8); update(v ushr 16); update(v ushr 24) } }.value

    private fun hashes(): Map<String, Long> {
        val f = field(42)
        val td = TemporalDenoise()
        var t = FloatArray(0)
        for (k in 0 until 6) t = td.apply(field(42 + k.toLong()), 1)
        val (lo, hi) = ImageOps.autoRange(f, 1f)
        return linkedMapOf(
            "temporal" to crc(t.copyOf()),
            "median3x3" to crc(ImageOps.median3x3(f, w, h)),
            "bilateral" to crc(ImageOps.bilateral(f, w, h, 5, 0.3f, 2f)),
            "bicubic" to crc(ImageOps.resizeBicubic(f, w, h, w * 2, h * 2)),
            "dde" to crc(DetailEnhance().apply(t, field(47), w, h, lo, hi)),
            "ironbow" to crc(Palettes.lut("ironbow")),
            "ironbow_g0.7" to crc(Palettes.lut("ironbow", 0.7f)),
            "autorange" to crc(floatArrayOf(lo, hi)),
        )
    }

    @Test
    fun outputsAreUnchanged() {
        val got = hashes()
        val bad = GOLDEN.filter { (k, v) -> got[k] != v }
        assertEquals(emptyMap(), bad.mapValues { got[it.key] }, "changed outputs (new hashes): $got")
        assertEquals(GOLDEN.keys, got.keys, "hashes: " + got.entries.joinToString(",\n") { "\"${it.key}\" to ${it.value}L" })
    }

    private companion object {
        /** 2026-12-13, android 2.17.9 / desktop 0.3.6; dde 2027-01-01. */
        val GOLDEN: Map<String, Long> = mapOf(
            "temporal" to 353980270L,
            "median3x3" to 3146064803L,
            "bilateral" to 2770291552L,
            "bicubic" to 3891778452L,
            "dde" to 1237427150L,
            "ironbow" to 3193641058L,
            "ironbow_g0.7" to 987676939L,
            "autorange" to 3716293778L,
        )
    }
}
