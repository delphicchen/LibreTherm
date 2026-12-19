package com.magnity.viewer.pipeline

import kotlin.math.abs
import kotlin.math.exp

/**
 * Motion-adaptive temporal IIR — port of enhance.py `_temporal`, rebuilt to cost < 1 ms
 * on 160×120:
 *  - noise σ from a sparse (1/16) MAD sample, refreshed every 8 frames instead of a full
 *    sort per frame;
 *  - exp() replaced by a lookup table;
 *  - the history buffer is reused, nothing is allocated per frame.
 *
 * Per pixel: w = strength · exp(-(d / (k·σ))²), out = w·history + (1-w)·frame. Static
 * pixels average over several frames, moving ones follow the new frame.
 *
 * Ghosting (2.17.6, reports of trails in plain thermal view): low-contrast detail moves by
 * only a few σ per frame, so at k = 3 a pan or a slow object was partly taken for noise and
 * smeared — on a real MAG160 indoor frame 12–22 % of the previous frame stayed visible in a
 * pan. Now k = 2, and σ is not raised by motion: a jump in the |f − avg| sample is held as
 * motion unless it lasts [SIGMA_HOLD] estimates (a pan inflated σ ~1.6×, which widened
 * k·σ further). Together: 3–7 % left in a pan; static noise is cut to ~0.6 instead of ~0.5.
 *
 * Scene cuts (shutter / FFC, a fast pan): when most of the frame jumps at once the
 * history is dropped and σ is NOT updated from that frame. Otherwise the MAD sample taken
 * across the shutter inflates σ, k·σ then calls real motion "static", and the image
 * smears for a second or two after every FFC — the "blurry after shutter" report.
 *
 * Still camera (2.17.26, "sandy" low-contrast scenes held still): at k = 2 noise alone
 * passes the motion test now and then, and those pixels jump back to the raw value —
 * frame-to-frame flicker was only halved (76 → 37 mK on a real 1.6 °C scene). When under
 * [STILL_SHARE] of the sample moves by more than [STILL_GATE] σ for [STILL_WAIT] frames,
 * k ramps to [K_STILL] over [STILL_RAMP] frames (flicker 24 mK); the first frame that moves
 * puts it back to k at once, so a pan ghosts exactly as before.
 *
 * Moving camera (2.17.27, the sand came back as soon as the camera moved): with a [motion]
 * estimator (Android: TnrMotion, v8_align's global shift) the history is first moved by whole
 * pixels onto the current frame, so a pan is averaged like a still scene instead of followed
 * pixel by pixel. While the history moves, the still test allows [STILL_SHARE_MOVED] (the
 * sub-pixel remainder at edges) and k comes down over [STILL_EXIT] frames rather than at once;
 * a mover in an unmoved frame still drops k at once. On a real 1.6 °C scene panned 1 px/frame:
 * flicker 71 → ~50 mK and the last frame's ghost 19 → 1 %. No estimator (desktop, tests'
 * default): exactly the behaviour above.
 */
class TemporalDenoise {
    /** The whole-pixel shift m with hist(p + m) ≈ cur(p) — the camera's own motion — into
     *  out[0], out[1]; false = no trustworthy estimate (the history then stays where it is). */
    fun interface MotionEstimator {
        fun shift(cur: FloatArray, hist: FloatArray, w: Int, h: Int, out: IntArray): Boolean
    }

    /** Motion compensation, used when [apply] is given the frame's size. */
    var motion: MotionEstimator? = null
    var strength = 0.85f      // max history weight in fully static areas
    var k = 2f                // motion sensitivity, in σ

    private var avg: FloatArray? = null
    private var key = 0
    private var sigma = 0f
    private var frame = 0
    private var held = 0          // estimates in a row held back as motion
    private var stillRun = 0      // frames in a row that look still
    private var still = 0f        // 0 → k, 1 → K_STILL
    private val shiftOut = IntArray(2)
    private var moveBuf = FloatArray(0)
    private var sample = FloatArray(0)
    @Volatile private var resetPending = false

    /** The last [apply] dropped its history at a scene cut (shutter / auto-FFC, a fast
     *  pan): whatever else keeps past frames should drop them too. */
    var lastSceneCut = false; private set

    private companion object {
        const val Q_MAX = 6f          // exp(-6) ≈ 0.0025 → treat as full motion beyond
        const val LUT_N = 1024
        /** A new σ estimate above this × σ is taken for motion, not for the noise rising… */
        const val SIGMA_RISE_GATE = 1.25f
        /** …unless it lasts this many estimates (8 frames each): a real rise still gets in. */
        const val SIGMA_HOLD = 8
        const val CUT_SIGMA = 4f      // a sample pixel beyond this many σ counts as changed
        const val CUT_FRACTION = 0.5f // more than this share changed → scene cut
        const val STILL_GATE = 3f     // a sample pixel beyond this many σ counts as moving…
        const val STILL_SHARE = 0.02f // …and under this share of them is a still frame
        const val STILL_WAIT = 8      // still frames before k starts to rise…
        const val STILL_RAMP = 8      // …and frames to reach K_STILL
        const val K_STILL = 3f
        const val STILL_SHARE_MOVED = 0.06f // the still test's share while the history is moved
        const val STILL_EXIT = 6      // frames for k to come down while the history is moved
        val LUT = FloatArray(LUT_N) { exp(-(it.toFloat() / (LUT_N - 1)) * Q_MAX) }
    }

    fun reset() { avg = null }

    /** Thread-safe reset: the history is dropped at the start of the next [apply]. */
    fun requestReset() { resetPending = true }

    /**
     * Returns the filtered field. The array is the internal history buffer: read it before
     * the next call and never modify it.
     * @param key anything that invalidates history when it changes (orientation, source)
     */
    fun apply(f: FloatArray, key: Int, w: Int = 0, h: Int = 0): FloatArray {
        lastSceneCut = false
        if (resetPending) { resetPending = false; avg = null }
        val a = avg
        if (a == null || a.size != f.size || key != this.key) {
            this.key = key; sigma = 0f; frame = 0; held = 0; stillRun = 0; still = 0f
            return f.copyOf().also { avg = it }
        }

        val est = motion
        var moved = false
        if (est != null && w > 0 && w * h == f.size && est.shift(f, a, w, h, shiftOut) &&
            (shiftOut[0] != 0 || shiftOut[1] != 0)) {
            moveHistory(a, f, w, h, shiftOut[0], shiftOut[1])
            moved = true
        }
        // scene-cut check on the same sparse grid, every frame (~1/16 of the pixels)
        val n = f.size / 16
        if (sigma > 0f && n > 0) {
            val lim = CUT_SIGMA * sigma
            val limMove = STILL_GATE * sigma
            var changed = 0
            var moving = 0
            for (i in 0 until n) {
                val j = i * 16 + (i and 15)
                val d = abs(f[j] - a[j])
                if (d > limMove) { moving++; if (d > lim) changed++ }
            }
            if (changed > n * CUT_FRACTION) {
                f.copyInto(a)
                lastSceneCut = true
                stillRun = 0; still = 0f
                return a
            }
            stillRun = if (moving < n * (if (moved) STILL_SHARE_MOVED else STILL_SHARE)) stillRun + 1 else 0
        }
        still = when {
            stillRun == 0 -> if (moved) maxOf(still - 1f / STILL_EXIT, 0f) else 0f
            still == 0f -> ((stillRun - STILL_WAIT).toFloat() / STILL_RAMP).coerceIn(0f, 1f)
            else -> minOf(still + 1f / STILL_RAMP, 1f)
        }

        if (frame++ % 8 == 0) {
            if (sample.size != n) sample = FloatArray(n)
            for (i in 0 until n) {
                val j = i * 16 + (i and 15)          // stagger the stride so it isn't column-locked
                sample[i] = abs(f[j] - a[j])
            }
            sample.sort()
            val s = 1.4826f * sample[n / 2] + 1e-4f
            when {
                sigma <= 0f -> sigma = s
                s > sigma * SIGMA_RISE_GATE && held + 1 < SIGMA_HOLD -> held++
                else -> { held = 0; sigma = 0.8f * sigma + 0.2f * s }
            }
        }

        val inv = 1f / ((k + (maxOf(k, K_STILL) - k) * still) * sigma)
        val lutScale = (LUT_N - 1) / Q_MAX
        val st = strength
        for (i in f.indices) {
            val v = f[i]
            val d = (v - a[i]) * inv
            val q = d * d
            val w = if (q >= Q_MAX) 0f else st * LUT[(q * lutScale).toInt()]
            a[i] = v + w * (a[i] - v)
        }
        return a
    }

    /** a(p) ← a(p + m); what comes in from outside takes the current frame [f]. */
    private fun moveHistory(a: FloatArray, f: FloatArray, w: Int, h: Int, mx: Int, my: Int) {
        if (moveBuf.size != a.size) moveBuf = FloatArray(a.size)
        a.copyInto(moveBuf)
        val x0 = maxOf(0, -mx)
        val x1 = minOf(w, w - mx)
        for (y in 0 until h) {
            val row = y * w
            val ys = y + my
            if (ys < 0 || ys >= h || x0 >= x1) { f.copyInto(a, row, row, row + w); continue }
            if (x0 > 0) f.copyInto(a, row, row, row + x0)
            moveBuf.copyInto(a, row + x0, ys * w + x0 + mx, ys * w + x1 + mx)
            if (x1 < w) f.copyInto(a, row + x1, row + x1, row + w)
        }
    }
}
