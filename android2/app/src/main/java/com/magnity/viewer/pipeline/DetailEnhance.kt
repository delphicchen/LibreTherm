package com.magnity.viewer.pipeline

import kotlin.math.abs

/**
 * Digital detail enhancement (DDE) for a picture drawn without Thermal SR; with it the same is done
 * on the finished picture (cpp/sr_detail.h, which says how it works and why). Two edge-keeping
 * smoothings split the field into fine detail, coarser detail and the rest; each detail layer is
 * enlarged by a limited amount and by its share of what is stronger there than the noise — what
 * the denoiser took out of the frame, not a guess from the picture.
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
    fun apply(src: FloatArray, raw: FloatArray, w: Int, h: Int, lo: Float, hi: Float): FloatArray {
        val n = src.size
        val range = (hi - lo).coerceAtLeast(1e-3f)
        val fine = smooth(src, w, h, FINE, range, buf(0, n))
        val coarse = smooth(src, w, h, COARSE, range, buf(1, n))
        val noise = maxOf(NOISE * noise(src, raw, w, h), NOISE_MIN * range)
        val n2 = noise * noise
        val d1 = buf(2, n); val d2 = buf(3, n)
        for (i in 0 until n) { d1[i] = src[i] - fine[i]; d2[i] = fine[i] - coarse[i] }
        val out = FloatArray(n)
        add(d1, w, h, 1, LIMIT_FINE * range, n2, out)
        add(d2, w, h, 3, LIMIT_COARSE * range, n2, out)
        for (i in 0 until n) out[i] = (src[i] + out[i]).coerceIn(minOf(src[i], lo), maxOf(src[i], hi))
        return out
    }

    /** Self-guided filter: flat areas averaged over (2[r] + 1)², an edge left alone. */
    private fun smooth(src: FloatArray, w: Int, h: Int, r: Int, range: Float, dst: FloatArray): FloatArray {
        val n = src.size
        val eps = (EDGE * range) * (EDGE * range)
        val tmp = buf(4, n); val a = buf(5, n); val b = buf(6, n); val sq = buf(7, n)
        ImageOps.boxFilter(src, w, h, r, a, tmp)
        for (i in 0 until n) { val d = src[i] - a[i]; sq[i] = d * d }     // about the local mean: °C squared loses digits
        ImageOps.boxFilter(sq, w, h, r, b, tmp)
        for (i in 0 until n) { val k = b[i] / (b[i] + eps); sq[i] = k; b[i] = a[i] * (1f - k) }
        ImageOps.boxFilter(sq, w, h, r, a, tmp)
        ImageOps.boxFilter(b, w, h, r, dst, tmp)
        for (i in 0 until n) dst[i] += a[i] * src[i]
        return dst
    }

    private fun add(d: FloatArray, w: Int, h: Int, r: Int, limit: Float, n2: Float, out: FloatArray) {
        val n = d.size
        val sq = buf(7, n)
        for (i in 0 until n) sq[i] = d[i] * d[i]
        val q = ImageOps.boxFilter(sq, w, h, r, buf(5, n), buf(4, n))
        for (i in 0 until n) {
            val x = (d[i] / limit).coerceIn(-3f, 3f)                      // limit · tanh, nearly
            out[i] += GAIN * limit * x * (27f + x * x) / (27f + 9f * x * x) * q[i] / (q[i] + n2)
        }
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
        const val EDGE = 0.06f            // a spread of this much of the display range is half an edge
        const val LIMIT_FINE = 0.04f      // the most that is added, of the display range
        const val LIMIT_COARSE = 0.07f
        const val NOISE = 2f              // nothing here averages what is added: twice the sensor's noise counts as noise
        const val NOISE_MIN = 0.002f
        const val FINE = 2                // the smoothings' radii, sensor pixels
        const val COARSE = 7
        const val STRIDE = 7              // noise from every 7th pixel (odd: no row aliasing)
    }
}
