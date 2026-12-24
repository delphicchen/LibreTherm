package com.magnity.viewer.pipeline

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Alignment net (fusion_train/guided/align_net.py) — estimates a residual (ddx, ddy) on top
 * of the FusionCalibration, so the existing render() + Thermal SR pipeline runs unchanged.
 *
 * Input: the thermal frame (30×40) and a visible search window around its calibrated
 * footprint (100×136: the footprint at 60×80, grown by [MARGIN_X] / [MARGIN_Y] of it on
 * each side), both landscape (a portrait frame goes in transposed), any range — the net
 * standardises each. Output: [ddx, ddy], where thermal content sits from the footprint,
 * as a fraction of the footprint's width / height (at most ±MARGIN); the caller divides
 * by zoom for dx/dy.
 *
 * Assets: `assets/align/align_30x40.{param,bin}`  (or external files dir).
 * Runs on its own thread (ViewerViewModel's align thread), two ncnn threads.
 */
class NcnnAlignNet private constructor() : AutoCloseable {

    private var handle = 0L
    private var timeMs = 0f

    /** [ddx, ddy, confidence] of the last [run] call: footprint fractions, softmax peak. */
    val lastOut = FloatArray(3)

    fun lastMs(): Float = timeMs

    companion object {
        private const val TAG = "MagViewer"
        const val DIR = "align"
        const val PARAM = "align_30x40.param"
        const val BIN   = "align_30x40.bin"

        /** Input sizes the network expects (SearchAlignNet rx=7, ry=5). */
        const val T_W = 40; const val T_H = 30
        const val V_W = 136; const val V_H = 100
        /** How far the visible window reaches past the footprint on each side, in
         *  footprint fractions, along the net's x / y: 7/20, 5/15 feature cells. */
        const val MARGIN_X = 0.35f; const val MARGIN_Y = 1f / 3
        /** The wide look, while nothing is locked: the same net on a bigger window, 14/20 and
         *  10/15 cells past the footprint (the encoders are convolutions — any size runs). */
        const val WIDE_W = 192; const val WIDE_H = 140
        const val WIDE_MARGIN_X = 0.7f; const val WIDE_MARGIN_Y = 2f / 3
        /** SearchAlignNet's softmax temperature (search32d; `temp` in assets/npu/align_30x40_fp32.json). */
        private const val TEMP = 39.03965f

        init { System.loadLibrary("magviewer_ncnn") }

        fun modelDir(ctx: Context): File = File(ctx.getExternalFilesDir(null), DIR)

        fun isAvailable(ctx: Context): Boolean {
            val dir = modelDir(ctx)
            if (File(dir, PARAM).isFile && File(dir, BIN).isFile) return true
            return runCatching { ctx.assets.open("$DIR/$PARAM").close() }.isSuccess
        }

        /** Null when no model is available or it fails to load. */
        fun open(ctx: Context): NcnnAlignNet? {
            val a = NcnnAlignNet()
            val dir = modelDir(ctx)
            // an imported net of another kind (no pair of feature maps) does not load
            val fromFiles = File(dir, PARAM).isFile && File(dir, BIN).isFile &&
                a.nativeInitFile(File(dir, PARAM).absolutePath, File(dir, BIN).absolutePath)
            if (!fromFiles && !a.nativeInitAsset(ctx.assets, "$DIR/$PARAM", "$DIR/$BIN")) {
                a.close(); Log.w(TAG, "NcnnAlignNet: failed to load"); return null
            }
            Log.i(TAG, "NcnnAlignNet: loaded (${if (fromFiles) "files" else "assets"})")
            return a
        }
    }

    /**
     * Run the network.
     * @param tField  thermal, [T_H × T_W] floats
     * @param vLuma   visible crop luma, [V_H × V_W] floats; [wide]: [WIDE_H × WIDE_W]
     * @return [ddx, ddy, confidence] (footprint fractions, softmax peak), or null on failure
     */
    fun run(tField: FloatArray, vLuma: FloatArray, wide: Boolean = false): FloatArray? {
        val t0 = System.nanoTime()
        val ok = nativeRun(tField, T_W, T_H, vLuma, if (wide) WIDE_W else V_W, if (wide) WIDE_H else V_H, TEMP, lastOut)
        timeMs = (System.nanoTime() - t0) / 1e6f
        return if (ok) lastOut else null
    }

    override fun close() { if (handle != 0L) { nativeClose(); handle = 0L } }

    // ── JNI ──────────────────────────────────────────────────────────────────
    private external fun nativeInitFile(paramPath: String, binPath: String): Boolean
    private external fun nativeInitAsset(mgr: android.content.res.AssetManager,
                                         paramName: String, binName: String): Boolean
    private external fun nativeRun(tField: FloatArray, tW: Int, tH: Int,
                                   vLuma: FloatArray, vW: Int, vH: Int,
                                   temp: Float, out: FloatArray): Boolean
    private external fun nativeClose()
}
