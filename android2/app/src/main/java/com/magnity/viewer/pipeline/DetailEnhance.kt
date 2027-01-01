package com.magnity.viewer.pipeline

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Digital detail enhancement (DDE) for a picture drawn without Thermal SR; with it the same is done
 * on the finished picture (cpp/sr_detail.h, which says how it works and why). Two one-sided
 * smoothings, which never reach across an edge, split the field into fine detail, coarser detail
 * and the rest; each detail layer is enlarged by a limited amount and by its share of what is
 * stronger there than the noise — what the denoiser took out of the frame, not a guess from the
 * picture. Near the ends of the range less is added.
 *
 * Display only: the palette no longer maps exactly to °C. The readouts come from the raw field.
 */
class DetailEnhance {
    /** The working fields, kept between frames: on the phone each one a frame would be a
     *  large-object allocation. */
    private var bufs = Array(8) { FloatArray(0) }
    private fun buf(i: Int, n: Int): FloatArray =
        bufs[i].takeIf { it.size == n } ?: FloatArray(n).also { bufs[i] = it }
    private var sample = FloatArray(0)

    /** [src], denoised from [raw] ([src] again: not denoised), with its detail brought out: a new array. */
    fun apply(src: FloatArray, raw: FloatArray, w: Int, h: Int, lo: Float, hi: Float, strength: Float = 1f): FloatArray {
        val n = src.size
        val range = (hi - lo).coerceAtLeast(1e-3f)
        val fine = smooth(src, w, h, FINE, buf(0, n))
        val coarse = smooth(src, w, h, COARSE, buf(1, n))
        val noise = maxOf(NOISE * noise(src, raw, w, h), NOISE_MIN * range)
        val n2 = noise * noise
        val d1 = buf(2, n); val d2 = buf(3, n)
        for (i in 0 until n) { d1[i] = src[i] - fine[i]; d2[i] = fine[i] - coarse[i] }
        val out = FloatArray(n)
        add(d1, w, h, 1, LIMIT_FINE * range, n2, out)
        add(d2, w, h, 3, LIMIT_COARSE * range, n2, out)
        for (i in 0 until n) {
            val room = ROOM * (if (out[i] < 0) src[i] - lo else hi - src[i])
            if (room > 0) out[i] = src[i] + strength * limited(out[i], room) else out[i] = src[i]
        }
        return out
    }

    /** Side window filter, twice: of eight means beside a pixel, the one nearest to it; the pixel
     *  itself where it is neither lighter nor darker than all eight (a slope). */
    private fun smooth(src: FloatArray, w: Int, h: Int, r: Int, dst: FloatArray): FloatArray {
        val half = 1f / ((r + 1) * (2 * r + 1)); val corner = 1f / ((r + 1) * (r + 1))
        val a = buf(4, src.size); val b = buf(5, src.size)              // along the row: x − r … x, and x … x + r
        var from = src
        repeat(2) { pass ->
            if (pass == 1) from = dst.copyInto(buf(6, src.size))
            for (y in 0 until h) {
                val o = y * w
                var sa = (r + 1) * from[o]; var sb = from[o]
                for (i in 1..r) sb += from[o + minOf(i, w - 1)]
                for (x in 0 until w) {
                    a[o + x] = sa; b[o + x] = sb
                    sa += from[o + minOf(x + 1, w - 1)] - from[o + maxOf(x - r, 0)]
                    sb += from[o + minOf(x + r + 1, w - 1)] - from[o + x]
                }
            }
            val s = sums.takeIf { it.size == 4 * w } ?: FloatArray(4 * w).also { sums = it }
            val lu = 0; val ld = w; val ru = 2 * w; val rd = 3 * w       // down the column, above and below
            s.fill(0f)
            for (i in 0..r) for (x in 0 until w) {
                val d = minOf(i, h - 1) * w + x
                s[lu + x] += a[x]; s[ru + x] += b[x]; s[ld + x] += a[d]; s[rd + x] += b[d]
            }
            val cu = columns(0, w); val cd = columns(1, w)
            for (x in 0 until w) { cu[x] = (r + 1) * from[x]; cd[x] = 0f; for (i in 0..r) cd[x] += from[minOf(i, h - 1) * w + x] }
            for (y in 0 until h) {
                val o = y * w
                val inU = minOf(y + 1, h - 1) * w; val outU = maxOf(y - r, 0) * w
                val inD = minOf(y + r + 1, h - 1) * w
                for (x in 0 until w) {
                    val i = o + x; val c = from[i]
                    val l1 = s[lu + x]; val l2 = s[ld + x]; val r1 = s[ru + x]; val r2 = s[rd + x]
                    var e = (l1 + l2 - a[i]) * half - c; var least = e; var most = e
                    e = (r1 + r2 - b[i]) * half - c; least = min(least, e); most = max(most, e)
                    e = (l1 + r1 - cu[x]) * half - c; least = min(least, e); most = max(most, e)
                    e = (l2 + r2 - cd[x]) * half - c; least = min(least, e); most = max(most, e)
                    e = l1 * corner - c; least = min(least, e); most = max(most, e)
                    e = r1 * corner - c; least = min(least, e); most = max(most, e)
                    e = l2 * corner - c; least = min(least, e); most = max(most, e)
                    e = r2 * corner - c; least = min(least, e); most = max(most, e)
                    dst[i] = c + max(least, 0f) + min(most, 0f)
                    s[lu + x] = l1 + a[inU + x] - a[outU + x]; s[ru + x] = r1 + b[inU + x] - b[outU + x]
                    s[ld + x] = l2 + a[inD + x] - a[i]; s[rd + x] = r2 + b[inD + x] - b[i]
                    cu[x] += from[inU + x] - from[outU + x]; cd[x] += from[inD + x] - c
                }
            }
        }
        return dst
    }
    private var sums = FloatArray(0)
    private val column = Array(2) { FloatArray(0) }
    private fun columns(i: Int, w: Int) = column[i].takeIf { it.size == w } ?: FloatArray(w).also { column[i] = it }

    /** limit · tanh(d / limit), nearly. */
    private fun limited(d: Float, limit: Float): Float {
        val x = (d / limit).coerceIn(-3f, 3f)
        return limit * x * (27f + x * x) / (27f + 9f * x * x)
    }

    private fun add(d: FloatArray, w: Int, h: Int, r: Int, limit: Float, n2: Float, out: FloatArray) {
        val n = d.size
        val sq = buf(7, n)
        for (i in 0 until n) sq[i] = d[i] * d[i]
        val q = ImageOps.boxFilter(sq, w, h, r, buf(5, n), buf(4, n))
        for (i in 0 until n) out[i] += GAIN * limited(d[i], limit) * q[i] / (q[i] + n2)
    }

    /** The sensor's noise: the usual |raw − src|, or without a denoiser that of the field's second
     *  difference both ways, which no smooth surface has. */
    private fun noise(src: FloatArray, raw: FloatArray, w: Int, h: Int): Float {
        if (raw !== src) {
            val m = (src.size + STRIDE - 1) / STRIDE
            val s = median(m) { abs(raw[it * STRIDE] - src[it * STRIDE]) }
            if (s > 1e-4f) return s
        }
        val cw = (w - 1) / 2; val ch = (h - 1) / 2
        if (cw < 4 || ch < 4) return 0f
        return median(cw * ch) {
            val i = (2 * (it / cw) + 1) * w + 2 * (it % cw) + 1
            abs(4 * raw[i] - 2 * (raw[i - 1] + raw[i + 1] + raw[i - w] + raw[i + w]) +
                raw[i - w - 1] + raw[i - w + 1] + raw[i + w - 1] + raw[i + w + 1])
        } / 6f
    }

    private inline fun median(m: Int, at: (Int) -> Float): Float {
        if (sample.size != m) sample = FloatArray(m)
        for (k in 0 until m) sample[k] = at(k)
        sample.sort()
        return 1.4826f * sample[m / 2]
    }

    private companion object {
        const val GAIN = 2f               // of either layer, on top of what the picture has
        const val ROOM = 0.8f             // of the way to the range's ends, the most that is used up
        const val LIMIT_FINE = 0.04f      // the most that is added, of the display range
        const val LIMIT_COARSE = 0.07f
        const val NOISE = 2f              // nothing here averages what is added: twice the sensor's noise counts as noise
        const val NOISE_MIN = 0.002f
        const val FINE = 1                // the smoothings' radii, sensor pixels
        const val COARSE = 4
        const val STRIDE = 7              // noise from every 7th pixel (odd: no row aliasing)
    }
}
