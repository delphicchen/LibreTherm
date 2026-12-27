package com.magnity.viewer.pipeline

import kotlin.math.abs

/**
 * How much of the visible edge lines (fusion's EDGES) is drawn, per thermal pixel: all where the
 * thermal picture is flat, none where it shows the structure itself, so an edge is not drawn
 * twice. Render thread only: the result and the work buffers are used again for the next frame.
 *
 * The gradients come from the field smoothed 3×3, less what most of the picture has — the
 * sensor's noise, a wall's texture. Taken pixel by pixel, the noise alone switched the lines off
 * here and there: on phone recordings 3 to 17 % of them were left, as dots and dashes.
 */
class EdgeGate {
    private var soft = FloatArray(0)
    private var tmp = FloatArray(0)
    private var sample = FloatArray(0)
    private var out = FloatArray(0)

    /** [field] w × h in °C, [range] the display range, °C. */
    fun of(field: FloatArray, w: Int, h: Int, range: Float): FloatArray {
        val n = w * h
        if (out.size != n) { soft = FloatArray(n); tmp = FloatArray(n); out = FloatArray(n); sample = FloatArray((n + SKIP - 1) / SKIP) }
        box3(field, w, h, soft)
        for (y in 0 until h) {
            val up = (if (y > 0) y - 1 else 0) * w
            val down = (if (y < h - 1) y + 1 else y) * w
            val row = y * w
            for (x in 0 until w) {
                val l = if (x > 0) x - 1 else 0
                val r = if (x < w - 1) x + 1 else x
                tmp[row + x] = abs(soft[row + r] - soft[row + l]) + abs(soft[down + x] - soft[up + x])
            }
        }
        for (i in sample.indices) sample[i] = tmp[i * SKIP]
        sample.sort()
        val limit = range.coerceAtLeast(0.1f) * GRAD_REL
        val usual = (USUAL * sample[sample.size / 2]).coerceAtMost(USUAL_MAX * limit)
        val inv = 1f / limit
        for (i in 0 until n) {
            val t = (tmp[i] - usual) * inv
            soft[i] = if (t <= 0f) 1f else if (t >= 1f) 0f else 1f - t
        }
        box3(soft, w, h, out)
        return out
    }

    /** 3×3 mean, edge pixels repeated. */
    private fun box3(s: FloatArray, w: Int, h: Int, d: FloatArray) {
        for (y in 0 until h) {
            val a = (if (y > 0) y - 1 else 0) * w
            val b = y * w
            val c = (if (y < h - 1) y + 1 else y) * w
            // the columns' sums slide along the row
            var l = s[a] + s[b] + s[c]
            var m = l
            for (x in 0 until w) {
                val i = if (x < w - 1) x + 1 else x
                val r = s[a + i] + s[b + i] + s[c + i]
                d[b + x] = (l + m + r) * (1f / 9f)
                l = m; m = r
            }
        }
    }

    private companion object {
        /** Gradient of the smoothed field (over 2 pixels), as a share of the display range, that ends the lines. */
        const val GRAD_REL = 0.022f
        /** This much of the median gradient is taken for noise, up to this share of the limit. */
        const val USUAL = 1.5f
        const val USUAL_MAX = 0.35f
        /** Every so many-th pixel is enough for the median. */
        const val SKIP = 7
    }
}
