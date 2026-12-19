package com.magnity.viewer.pipeline

/**
 * [TemporalDenoise.MotionEstimator] in native code (tnr_motion.cpp): v8_align's global shift of
 * the history against the current frame, in whole pixels. Without the library (or on an error)
 * it answers "no estimate" and the denoiser works as before, uncompensated.
 */
internal object TnrMotion : TemporalDenoise.MotionEstimator {
    @Volatile private var ok = runCatching { System.loadLibrary("magviewer_ncnn"); true }.getOrDefault(false)

    override fun shift(cur: FloatArray, hist: FloatArray, w: Int, h: Int, out: IntArray): Boolean {
        if (!ok) return false
        return try {
            nativeShift(cur, hist, w, h, out)
        } catch (e: UnsatisfiedLinkError) {
            ok = false
            false
        }
    }

    @JvmStatic private external fun nativeShift(cur: FloatArray, hist: FloatArray, w: Int, h: Int, out: IntArray): Boolean
}
