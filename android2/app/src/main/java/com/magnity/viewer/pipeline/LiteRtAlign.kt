package com.magnity.viewer.pipeline

import android.content.Context
import android.util.Log
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * AI 對齊's net (search32d, [NcnnAlignNet]) with its two encoders on the NPU through LiteRT.
 *
 * The encoders are 277 M MACs of plain convolutions — the NPU's work. What follows them
 * (normalise every feature cell, correlate the thermal map with the visible window at the
 * 11 × 15 shifts, softmax, soft-argmax: 3 M MACs) is no NPU's kind of op and runs on the
 * CPU in [nativeMatch] (ncnn_align_net.cpp). Same inputs and answer as [NcnnAlignNet.run].
 *
 * Model: fusion_train/scripts/export_align_litert.py → `assets/npu/align_30x40_fp32.tflite`
 * (BN folded: CONV_2D, DEPTHWISE_CONV_2D, ADD, PAD) and its constants in the `.json`;
 * Snapdragon: compiled ahead of time per SoC by tools/qnn_prepare.py,
 * `npu/qnn/align_30x40_fp32_<SOC>.qnn`. The NPU may run it in fp16: 6e-4 of the shift at
 * most on the phone dumps (fp16 emulated), well inside [MAX_SHIFT_DIFF].
 *
 * The wide look (a window twice as far out) has its own model of the same weights,
 * `align_wide_*` (export_align_wide.py); on Snapdragon not compiled yet: the CPU there.
 *
 * Align thread only (ViewerViewModel), which checks it against ncnn with [compare] before use.
 */
class LiteRtAlign private constructor(
    private val model: CompiledModel,
    private val k: Consts,
    /** The int16 / int8 model's steps: thermal in, visible in, their features out; null = fp32. */
    private val scales: FloatArray?,
    /** For the wide look's window ([NcnnAlignNet.WIDE_W] × [NcnnAlignNet.WIDE_H]), else the usual one. */
    val wide: Boolean,
) : AutoCloseable {
    val int8: Boolean get() = scales != null


    private class Consts(j: JSONObject) {
        val fh = j.getInt("fh"); val fw = j.getInt("fw")
        val ry = j.getInt("ry"); val rx = j.getInt("rx")
        val c = j.getInt("c"); val temp = j.getDouble("temp").toFloat()
        val sig: String = j.getString("signature")
        val tIn: String = j.getString("t_input"); val vIn: String = j.getString("v_input")
        val ftOut: String = j.getString("ft_output"); val fvOut: String = j.getString("fv_output")
    }

    private val tBuf = model.createInputBuffer(k.tIn, k.sig)
    private val vBuf = model.createInputBuffer(k.vIn, k.sig)
    private val ftBuf = model.createOutputBuffer(k.ftOut, k.sig)
    private val fvBuf = model.createOutputBuffer(k.fvOut, k.sig)
    private val ins = mapOf(k.tIn to tBuf, k.vIn to vBuf)
    private val outs = mapOf(k.ftOut to ftBuf, k.fvOut to fvBuf)
    private val ts = FloatArray(NcnnAlignNet.T_W * NcnnAlignNet.T_H)
    private val vs = FloatArray(if (wide) NcnnAlignNet.WIDE_W * NcnnAlignNet.WIDE_H else NcnnAlignNet.V_W * NcnnAlignNet.V_H)
    private var timeMs = 0f
    private var npuMs = 0f

    /** [ddx, ddy, confidence] of the last [run]. */
    val lastOut = FloatArray(3)

    /** The whole run (standardise, NPU, read back, match); the NPU's part of it. */
    fun lastMs(): Float = timeMs
    fun lastNpuMs(): Float = npuMs

    /** As [NcnnAlignNet.run]: [ddx, ddy, confidence], or null on failure. */
    fun run(tField: FloatArray, vLuma: FloatArray): FloatArray? {
        val t0 = System.nanoTime()
        NpuIo.standardise(tField, ts)
        NpuIo.standardise(vLuma, vs)
        write(tBuf, ts, 0)
        write(vBuf, vs, 1)
        val t1 = System.nanoTime()
        model.run(ins, outs, k.sig)
        val t2 = System.nanoTime()
        NpuClock.add(t2 - t1)
        val ft = read(ftBuf, 2)
        val fv = read(fvBuf, 3)
        if (ft.size != k.fh * k.fw * k.c || fv.size != (k.fh + 2 * k.ry) * (k.fw + 2 * k.rx) * k.c) {
            Log.w(TAG, "align NPU: features ${ft.size} / ${fv.size}, not the model's")
            return null
        }
        val ok = nativeMatch(ft, fv, k.fh, k.fw, k.ry, k.rx, k.c, k.temp, lastOut)
        npuMs = (t2 - t1) / 1e6f
        timeMs = (System.nanoTime() - t0) / 1e6f
        return if (ok && lastOut.all { it.isFinite() }) lastOut else null
    }

    private fun write(b: TensorBuffer, x: FloatArray, i: Int) {
        if (scales == null) b.writeFloat(x)
        else b.writeInt16(ShortArray(x.size).also { NpuIo.toInt16(x, scales[i], it) })
    }

    private fun read(b: TensorBuffer, i: Int): FloatArray =
        if (scales == null) b.readFloat()
        else b.readInt16().let { a -> FloatArray(a.size).also { NpuIo.fromInt16(a, scales[i], a.size, 1, a.size, it) } }

    override fun close() {
        listOf(tBuf, vBuf, ftBuf, fvBuf).forEach { runCatching { it.close() } }
        runCatching { model.close() }
    }

    /** align_match.h: L2-normalise, correlate, softmax, the shift around its peak → [out] (3). */
    private external fun nativeMatch(ft: FloatArray, fv: FloatArray, fh: Int, fw: Int, ry: Int, rx: Int,
                                     c: Int, temp: Float, out: FloatArray): Boolean

    companion object {
        private const val TAG = "MagViewer"
        private fun stem(wide: Boolean) = if (wide) "align_wide" else "align_30x40"
        /** The check against ncnn: shift (footprint fractions) and confidence. fp16 on the NPU
         *  costs 6e-4 / 5e-4 at most; a broken run is off by tenths. */
        private const val MAX_SHIFT_DIFF = 0.005f
        private const val MAX_CONF_DIFF = 0.02f

        init { System.loadLibrary("magviewer_ncnn") }

        /** What the app's AI 對齊 made of the NPU, for the AI speed test. */
        @Volatile var verdict = ""

        private fun asset(int8: Boolean, wide: Boolean) = if (int8) "npu/${stem(wide)}_a16w8.tflite"
            else if (LiteRtSr.vendor == LiteRtSr.Vendor.QUALCOMM) LiteRtSr.qnnAsset("${stem(wide)}_fp32")
            else "npu/${stem(wide)}_fp32.tflite"

        /** The encoders compiled for this phone's NPU, or null (no NPU, no model, compile failed:
         *  the reason in [why]). Most of a second the first time. */
        fun open(ctx: Context, int8: Boolean = false, wide: Boolean = false, why: (String) -> Unit = {}): LiteRtAlign? {
            if (int8 && LiteRtSr.vendor == LiteRtSr.Vendor.QUALCOMM) { why("no int8 model for Snapdragon"); return null }
            if (!LiteRtSr.has(ctx, asset(int8, wide))) {
                why("no model for this phone (${asset(int8, wide)})"); return null
            }
            if (!LiteRtSr.npuAvailable(ctx)) { why("no NPU runtime"); return null }
            var model: CompiledModel? = null
            return try {
                val k = Consts(JSONObject(ctx.assets.open("npu/${stem(wide)}_fp32.json").bufferedReader().use { it.readText() }))
                val sc = if (!int8) null else checkNotNull(LiteRtSr.int8Scales(ctx, stem(wide))) { "no int8 scales" }
                    .let { j -> FloatArray(4) { i -> j.getDouble(listOf(k.tIn, k.vIn, k.ftOut, k.fvOut)[i]).toFloat() } }
                val t0 = System.nanoTime()
                model = LiteRtSr.load(ctx, asset(int8, wide), LiteRtSr.options(), LiteRtSr.environment(ctx))
                LiteRtAlign(model, k, sc, wide).also {
                    Log.i(TAG, "align encoders${if (wide) " (wide)" else ""} compiled for the NPU in %.0f ms".format((System.nanoTime() - t0) / 1e6))
                }
            } catch (e: Throwable) {
                runCatching { model?.close() }
                why("compile failed: ${e.message}")
                null
            }
        }

        /** A fixed test pair: a smooth pattern in the thermal crop and the same pattern in the
         *  visible window, at its density (2×) and inside its margins — something to match. */
        private fun testPair(wide: Boolean): Pair<FloatArray, FloatArray> {
            fun f(x: Float, y: Float) = sin(0.7f * x + 0.3f * y) + cos(0.4f * x - 0.9f * y) + 0.5f * sin(0.23f * x * y / 7f)
            val t = FloatArray(NcnnAlignNet.T_W * NcnnAlignNet.T_H) { i ->
                f((i % NcnnAlignNet.T_W).toFloat(), (i / NcnnAlignNet.T_W).toFloat())
            }
            val w = if (wide) NcnnAlignNet.WIDE_W else NcnnAlignNet.V_W
            val h = if (wide) NcnnAlignNet.WIDE_H else NcnnAlignNet.V_H
            val v = FloatArray(w * h) { i ->
                // window pixel centre → thermal pixel: the footprint is 80 × 60 in the window's
                // middle (28 / 20 px margins, wide 56 / 40), two per thermal pixel
                f(((i % w) - (w - 80) / 2 - 0.5f) / 2f, ((i / w) - (h - 60) / 2 - 0.5f) / 2f)
            }
            return t to v
        }

        /** [npu] against [ncnn] on the test pair: null when it may be used, else why not;
         *  [note] gets the figures either way. Three runs each, the best time of the last two. */
        fun compare(npu: LiteRtAlign, ncnn: NcnnAlignNet, note: (String) -> Unit): String? {
            val (t, v) = testPair(npu.wide)
            var a: FloatArray? = null; var b: FloatArray? = null
            var npuMs = Float.MAX_VALUE; var npuNet = 0f; var cpuMs = Float.MAX_VALUE
            for (i in 0 until 3) {
                a = npu.run(t, v)?.copyOf()
                if (i > 0 && a != null && npu.lastMs() < npuMs) { npuMs = npu.lastMs(); npuNet = npu.lastNpuMs() }
                b = ncnn.run(t, v, npu.wide)?.copyOf()
                if (i > 0 && b != null) cpuMs = minOf(cpuMs, ncnn.lastMs())
            }
            if (a == null) return "no answer from the NPU"
            if (b == null) return "no answer from ncnn"
            val ds = maxOf(abs(a[0] - b[0]), abs(a[1] - b[1]))
            val dc = abs(a[2] - b[2])
            note("%.1f ms (NPU %.1f) vs ncnn CPU %.1f ms; off by %.4f shift, %.3f confidence (match %.3f, %.3f @ %.2f)"
                .format(npuMs, npuNet, cpuMs, ds, dc, b[0], b[1], b[2]))
            return when {
                ds > MAX_SHIFT_DIFF || dc > MAX_CONF_DIFF -> "off ncnn by %.4f shift / %.3f confidence".format(ds, dc)
                npuMs >= cpuMs -> "slower than ncnn (%.1f vs %.1f ms)".format(npuMs, cpuMs)
                else -> null
            }
        }

    }
}

/** Time this app's NPU models spend running (Thermal SR and AI 對齊), for the Debug
 *  overlay's NPU share ([com.magnity.viewer.ui.SystemLoad]). */
object NpuClock {
    private val busy = java.util.concurrent.atomic.AtomicLong()
    fun add(ns: Long) { busy.addAndGet(ns) }
    fun total(): Long = busy.get()
}
