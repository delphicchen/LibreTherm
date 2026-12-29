package com.magnity.desktop

/**
 * The phone's display frame interpolation ×2 (app/src/main/cpp/frame_interp.cpp, built into
 * the ltsr library; native/sr/ltsr_jni.cpp forwards to it): the frame half-way between two
 * display frames, the motion estimated on their small thermal fields, the newer frame winning
 * where they disagree. Display only — it carries no measurement. One instance per thread.
 */
class Interp {
    init { ThermalSr.loaded.getOrThrow() }

    /** The last call's {flow ms, warp ms, share of occluded pixels, mean |flow| in field px}. */
    val stats = FloatArray(4)
    private var out = IntArray(0)

    /** [prevField] / [curField]: the two frames' w×h display fields; [lo]..[hi] the newer one's
     *  range; [prevPx] / [curPx] their outW×outH pictures. The in-between picture (this
     *  object's buffer, valid until the next call), or null when the frames are too different
     *  (a scene cut, the shutter, a pan too fast to follow). */
    fun interpolate(
        prevField: FloatArray, curField: FloatArray, w: Int, h: Int, lo: Float, hi: Float,
        prevPx: IntArray, curPx: IntArray, outW: Int, outH: Int,
    ): IntArray? {
        if (out.size != outW * outH) out = IntArray(outW * outH)
        stats.fill(0f)
        return if (nativeInterpolate(prevField, curField, w, h, lo, hi, prevPx, curPx, outW, outH, out, stats)) out else null
    }

    /** The picture half-way from [a] to [b] with [b]'s readouts, its pixels its own; null where
     *  there is none: another size, more than [MAX_GAP] ms apart, or too different. */
    fun between(a: Rendered, b: Rendered): Rendered? {
        if (a.pw != b.pw || a.ph != b.ph || a.w != b.w || a.h != b.h || b.tMs - a.tMs !in 1L..MAX_GAP) return null
        return interpolate(a.field, b.field, b.w, b.h, b.lo, b.hi, a.argb, b.argb, b.pw, b.ph)
            ?.let { b.picture(it.copyOf(), (a.tMs + b.tMs) / 2) }
    }

    companion object { const val MAX_GAP = 400L }

    private external fun nativeInterpolate(
        prevField: FloatArray, curField: FloatArray, w: Int, h: Int, lo: Float, hi: Float,
        prevPx: IntArray, curPx: IntArray, outW: Int, outH: Int, out: IntArray, stats: FloatArray,
    ): Boolean
}
