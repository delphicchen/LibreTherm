package com.magnity.viewer.pipeline

import android.util.Log

/**
 * [Fusion.composeWide]'s per-pixel loop in native code (cpp/fusion_wide.cpp), on 4 threads,
 * rounding as the Kotlin loop does. [Fusion] checks the first frame against the Kotlin loop
 * and keeps to Kotlin from then on if they differ, or if the native side is missing.
 */
internal object FusionNative {

    private const val TAG = "FusionNative"

    /** 0 not checked yet, 1 checked and in use, −1 Kotlin only. */
    @Volatile var state: Int = runCatching { System.loadLibrary("magviewer_ncnn"); 0 }.getOrDefault(-1)
        private set

    /** The first frame's check: native output equal to the Kotlin loop's, or Kotlin from now on. */
    fun verdict(same: Boolean) {
        state = if (same) 1 else -1
        if (same) Log.i(TAG, "wide search on the native loop (checked against Kotlin)")
        else Log.w(TAG, "native wide loop differs from Kotlin's: Kotlin from now on")
    }

    /** False (and Kotlin from now on) when the native side is missing or refused the call. */
    fun wideRows(thermal: IntArray, tw: Int, luma: ByteArray, out: IntArray, uw: Int, uh: Int,
                 col0: IntArray, col1: IntArray, colF: FloatArray, tCol: IntArray,
                 rowR0: IntArray, rowR1: IntArray, rowFy: FloatArray, rowT: IntArray,
                 s: Float, alpha: ByteArray?): Boolean = try {
        nativeWideRows(thermal, tw, luma, out, uw, uh, col0, col1, colF, tCol,
                       rowR0, rowR1, rowFy, rowT, s, alpha).also { if (!it) state = -1 }
    } catch (e: UnsatisfiedLinkError) {
        state = -1
        false
    }

    @JvmStatic private external fun nativeWideRows(
        thermal: IntArray, tw: Int, luma: ByteArray, out: IntArray, uw: Int, uh: Int,
        col0: IntArray, col1: IntArray, colF: FloatArray, tCol: IntArray,
        rowR0: IntArray, rowR1: IntArray, rowFy: FloatArray, rowT: IntArray,
        s: Float, alpha: ByteArray?): Boolean
}
