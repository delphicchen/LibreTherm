package com.magnity.viewer.pipeline

import android.content.Context
import android.os.Build
import android.system.Os
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.Environment
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipFile
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * The bundled Thermal SR on the NPU through LiteRT (android2/PLAN_NPU_SR.md, stage 1).
 *
 * Only the network: [NcnnUpscaler] does the normalisation, range guard and palette around
 * it, and keeps ncnn loaded to fall back on. At the MAG160's 160×120 the model is v7
 * (sr_train/PLAN_V7.md: v6 grown to 64 × 24 convs, about 2.5× its work — NPU only, ncnn
 * keeps v6); at a Tiny's 256×192, 2.56× the pixels, it is v6 itself, or the NPU would not
 * keep up with the camera's 25 fps. Exported by sr_train/scripts/export_litert.py to
 * `assets/npu/thermal_sr_<w>x<h>_fp32.tflite`: fixed 1×h×w×frames (NHWC) → 1×4h×4w×1, one
 * file per frame shape, portrait and landscape; `thermal_sr_<w>x<h>.json`'s "model" names
 * it (v7 when missing). The NPU may run it in fp16 (test13: 0.2
 * levels at most from fp32); ops it cannot take go to the CPU rather than fail.
 *
 * Two NPU makers ([Vendor]). MediaTek: the phone's NeuroPilot compiles the plain model on
 * the phone. Snapdragon (stage 2): Qualcomm's libraries come with the app (only when it was
 * built with android2/tools/qnn_prepare.py) and the model was compiled ahead of time for the
 * phone's SoC, `npu/qnn/thermal_sr_<w>x<h>_<fp32|a16w8>_<SOC>.qnn`; a SoC without one gets ncnn.
 * These are packed in the APK ([ModelPack]) and unpacked once: in the background when the app
 * starts ([unpackAhead]), or when first used ([load]).
 *
 * An NPU file has one fixed input shape. The common cameras' shapes ([NpuCanvas.EXACT]) have their own;
 * every other frame up to 384×288 runs on the "canvas" files (sr_train/scripts/export_canvas.py,
 * `thermal_sr_320x240_*.npu` or `thermal_sr_384x288_*.npu`, deflated too): laid in the top left corner, mirrored [NpuCanvas.MIRROR] px
 * past its other two edges, and cut out of the result ([run]).
 *
 * No NPU, or not on it: LiteRT's GPU engine (OpenCL; 2.21) runs the same fp32 models, 1.4–2.5× faster
 * a frame than ncnn's Vulkan on a Mali-G720 ([obtain]'s `gpu`). Same rules: checked against ncnn first.
 *
 * Compiling for the NPU takes most of a second (test13: 768 ms), so a compiled model is kept
 * for the life of the process, one per frame shape: turning the picture does not compile it
 * again. Render thread only, like [NcnnUpscaler].
 */
internal class LiteRtSr private constructor(
    /** Its model size, frame shape, kind and engine: what a verdict is kept under. */
    val key: String,
    /** On LiteRT's GPU engine, not the NPU. */
    val gpu: Boolean,
    /** Which network this is (v6 / v7), for the overlay. */
    val modelName: String,
    private val model: CompiledModel,
    private val ins: List<TensorBuffer>,
    private val outs: List<TensorBuffer>,
    /** The int16 / int8 model's input and output steps; null = the fp32 model. */
    private val scales: Pair<Float, Float>?,
    /** The network's own frame shape: the camera's, or the canvas. */
    private val netW: Int,
    private val netH: Int,
    /** The file holds the network alone: 16 planes come out on the sensor's grid and the CPU lays them into
     *  the picture ([NpuIo.coreInt16]), which an NPU is slow at on a large frame (sr_train/scripts/export_core.py). */
    private val core: Boolean,
) {
    private var canvas = FloatArray(0)
    private var canvasW = 0
    private var canvasH = 0
    /** The int16-activation, int8-weight model (sr_train/scripts/export_qat.py). */
    val int8: Boolean get() = scales != null
    private var inQ = ShortArray(0)
    private var outF = FloatArray(0)

    /** One network run on a [w] × [h] frame: [frame] in (h × w × channels, 0..1), the 4h × 4w
     *  output out (valid until the next run). */
    fun run(frame: FloatArray, w: Int, h: Int): FloatArray {
        val nhwc = if (w == netW && h == netH) frame else onCanvas(frame, w, h)
        if (scales != null) {
            if (inQ.size != nhwc.size) inQ = ShortArray(nhwc.size)
            NpuIo.toInt16(nhwc, scales.first, inQ)
            ins[0].writeInt16(inQ)
        } else ins[0].writeFloat(nhwc)
        val t0 = System.nanoTime()
        model.run(ins, outs)
        if (!gpu) NpuClock.add(System.nanoTime() - t0)     // (the GPU's run() only queues the work)
        val ow = w * 4
        val stride = netW * 4
        if (core) {
            if (outF.size != ow * h * 4) outF = FloatArray(ow * h * 4)
            val ch = nhwc.size / (netW * netH)
            if (scales == null) NpuIo.coreFloat(outs[0].readFloat(), nhwc, ch, w, h, netW, outF)
            else NpuIo.coreInt16(outs[0].readInt16(), scales.second, nhwc, ch, w, h, netW, outF)
            return outF
        }
        if (scales == null) {
            val o = outs[0].readFloat()
            if (w == netW && h == netH) return o
            if (outF.size != ow * h * 4) outF = FloatArray(ow * h * 4)
            for (y in 0 until h * 4) o.copyInto(outF, y * ow, y * stride, y * stride + ow)
            return outF
        }
        val o = outs[0].readInt16()
        if (outF.size != ow * h * 4) outF = FloatArray(ow * h * 4)
        NpuIo.fromInt16(o, scales.second, ow, h * 4, stride, outF)
        return outF
    }

    /** [frame] on the canvas; [NpuCanvas.MIRROR] is past the network's reach, so what lies further out
     *  (zeros) does not matter. */
    private fun onCanvas(frame: FloatArray, w: Int, h: Int): FloatArray {
        val c = frame.size / (w * h)
        if (canvas.size != netW * netH * c || canvasW != w || canvasH != h) {
            canvas = FloatArray(netW * netH * c); canvasW = w; canvasH = h
        }
        NpuCanvas.lay(frame, w, h, c, canvas, netW, netH)
        return canvas
    }

    private fun close() {
        ins.forEach { runCatching { it.close() } }
        outs.forEach { runCatching { it.close() } }
        runCatching { model.close() }
    }

    /** An NPU's maker as LiteRT names its runtime. */
    enum class Vendor(val litert: String) { MEDIATEK("MediaTek"), QUALCOMM("Qualcomm") }

    companion object {
        private const val TAG = "MagViewer"
        private const val DIR = "npu"

        /** This phone's SoC (Build.SOC_MODEL, e.g. MT6989, SM8650) — Android 12+, else "". */
        val soc: String = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.uppercase() else ""

        val vendor: Vendor? = if (Build.VERSION.SDK_INT < 31) null else
            Build.SOC_MANUFACTURER.lowercase().let { m ->
                when {
                    "mediatek" in m -> Vendor.MEDIATEK
                    "qti" in m || "qualcomm" in m -> Vendor.QUALCOMM
                    else -> null
                }
            }

        /** LiteRT's Qualcomm dispatch library as packaged (qnn_prepare.py: not libLiteRtDispatch*,
         *  which LiteRT would find next to MediaTek's in the native lib dir). */
        private const val QC_DISPATCH = "libqc_litert_dispatch.so"

        /** The Snapdragons the Snapdragon APK has models for (tools/qnn_prepare.py's SOCS). */
        private val QNN_SOCS = setOf("SM8550", "SM8650", "SM8750", "SM8845", "SM8850")

        /** The general APK (no Qualcomm runtime) on a Snapdragon whose NPU the Snapdragon APK
         *  would run Thermal SR on. */
        fun wantsSnapdragonApk(ctx: Context): Boolean =
            vendor == Vendor.QUALCOMM && soc in QNN_SOCS &&
                !File(ctx.applicationInfo.nativeLibraryDir, QC_DISPATCH).isFile

        /** `thermal_sr_<w>x<h>` for the full model, `thermal_sr_<tier>_<w>x<h>` for the others
         *  (2.17.19: every size on the NPU, not only the full one). */
        private fun stem(tier: SrTier, w: Int, h: Int) =
            "thermal_sr_" + (if (tier == SrTier.FULL) (if (lightFor(tier, w, h)) "light_" else "")
                             else "${tier.name.lowercase()}_") + "${w}x$h"

        private fun asset(w: Int, h: Int, tier: SrTier, gpu: Boolean) =
            (if (!gpu && int8For(tier, w, h)) "a16w8" else "fp32").let { q ->
                val (nw, nh) = NpuCanvas.net(w, h)
                if (!gpu && vendor == Vendor.QUALCOMM) qnnAsset("${stem(tier, nw, nh)}_$q")
                else "$DIR/${stem(tier, nw, nh)}_$q" + if ((nw to nh) in NpuCanvas.EXACT) ".tflite" else ".npu"
            }

        /** The model [name] compiled for this Snapdragon (tools/qnn_prepare.py). */
        fun qnnAsset(name: String) = "$DIR/qnn/${name}_$soc.qnn"

        /** Whether the APK carries the model [asset] (a Snapdragon one: its pack, [ModelPack]). */
        fun has(ctx: Context, asset: String): Boolean = runCatching {
            ctx.assets.open(if (asset.endsWith(".qnn")) ModelPack.packOf(asset) else asset).close()
        }.isSuccess

        /** [asset] as a compiled model: mapped straight from the APK, or, for the Snapdragon
         *  and canvas ones (compressed there), from the app's copy of the file. */
        fun load(ctx: Context, asset: String, opts: CompiledModel.Options, env: Environment?): CompiledModel =
            if (!asset.endsWith(".tflite")) CompiledModel.create(unpacked(ctx, asset).path, opts, env)
            else CompiledModel.create(ctx.assets, asset, opts, env)

        /** Fair: a model wanted now goes before the rest of [unpackAhead]. */
        private val unpacking = ReentrantLock(true)

        /**
         * The app's copy of [asset], unpacked once: with the rest of its pack, into a directory
         * named after the pack's checksum, so an app update that brings the same models finds
         * them there (and one with new models replaces them).
         */
        private fun unpacked(ctx: Context, asset: String): File = unpacking.withLock {
            val packed = if (asset.endsWith(".qnn")) ModelPack.packOf(asset) else asset
            val name = packed.substringAfterLast('/')
            val root = File(ctx.noBackupFilesDir, "npu_models")
            val dir = File(root, "$name-${checksum(ctx, packed)}")
            val f = File(dir, asset.substringAfterLast('/'))
            if (dir.isDirectory) return@withLock f
            File(ctx.noBackupFilesDir, "npu_qnn").deleteRecursively()          // 2.19, 2.20
            root.listFiles()?.forEach { if (it.name.startsWith("$name-")) it.deleteRecursively() }
            // renamed when complete: a half-written copy is never taken for the models
            val part = File(root, "$name-part")
            check(part.mkdirs()) { "cannot create $part" }
            val t = System.nanoTime()
            ctx.assets.open(packed).use { i ->
                if (packed.endsWith(".xz")) ModelPack.extract(i, part)
                else File(part, f.name).outputStream().use { i.copyTo(it) }
            }
            check(part.renameTo(dir)) { "cannot unpack $name" }
            Log.i(TAG, "NPU models: $name unpacked in ${(System.nanoTime() - t) / 1_000_000} ms")
            f
        }

        /** [asset]'s CRC-32 and size, as the APK's own directory lists them. */
        private fun checksum(ctx: Context, asset: String): String =
            ZipFile(ctx.applicationInfo.sourceDir).use { z ->
                checkNotNull(z.getEntry("assets/$asset")) { "$asset is not in the APK" }
                    .let { "%08x-%d".format(it.crc, it.size) }
            }

        /**
         * On a Snapdragon, unpack in the background what the camera is about to need: the picked
         * size's models, the AI align ones, then the other sizes', all of the picked kind (int8 or
         * original; the other kind only when it is used). Nothing to do once they are there.
         */
        fun unpackAhead(ctx: Context, tier: SrTier, int8: Boolean) {
            if (vendor != Vendor.QUALCOMM || soc !in QNN_SOCS) return
            val q = if (int8) "a16w8" else "fp32"
            val sr = (listOf(tier) + SrTier.entries).distinct()
                .map { qnnAsset("${stem(it, 256, 192)}_$q") } + qnnAsset("thermal_sr_light_160x120_$q")
            thread(name = "npu-unpack", priority = Thread.MIN_PRIORITY) {
                for (a in listOf(sr[0], qnnAsset("align_30x40_fp32"), qnnAsset("align_wide_fp32")) + sr.drop(1)) {
                    if (has(ctx, a)) runCatching { unpacked(ctx, a) }
                        .onFailure { Log.w(TAG, "NPU models: $a not unpacked ahead", it) }
                }
            }
        }

        /** Use the int8-weight models where there are some. Render thread, before [obtain]. */
        @Volatile var int8 = false

        /** The full size at 160×120: the lighter v8c every other shape runs (t64), not the deep
         *  one (c3, 2.4× its work). Render thread, before [obtain]. */
        @Volatile var light = false
        private fun lightFor(tier: SrTier, w: Int, h: Int) =
            light && tier == SrTier.FULL && ((w to h) == (160 to 120) || (w to h) == (120 to 160))

        /** Input / output steps of the int8-weight models by file stem and tensor
         *  (sr_train/scripts/a16w8_scales.py), read once; empty when missing. */
        @Volatile private var scaleFile: org.json.JSONObject? = null
        @Synchronized
        fun int8Scales(ctx: Context, stem: String): org.json.JSONObject? = (scaleFile ?: runCatching {
            org.json.JSONObject(ctx.assets.open("$DIR/a16w8.json").bufferedReader().use { it.readText() })
        }.getOrDefault(org.json.JSONObject()).also { scaleFile = it }).optJSONObject(stem)

        /** Whether [int8] holds for this model: not once it failed here (fp32 then). */
        private fun int8For(tier: SrTier, w: Int, h: Int): Boolean {
            if (!int8) return false
            val k = baseKey(tier, w, h) + INT8
            return k !in refused && k !in slower
        }
        private const val INT8 = " int8"

        /** One compiled model, verdict and refusal per model size and frame shape. */
        private fun key(tier: SrTier, w: Int, h: Int, gpu: Boolean) =
            baseKey(tier, w, h) + (if (gpu) " GPU" else if (int8For(tier, w, h)) INT8 else "")
        private fun baseKey(tier: SrTier, w: Int, h: Int) =
            "${w}x$h" + (if (tier == SrTier.FULL) (if (lightFor(tier, w, h)) " light" else "")
                         else " ${tier.name.lowercase()}")

        /** Snapdragon: keep the NPU clocked for a live stream. */
        fun options(): CompiledModel.Options = CompiledModel.Options(Accelerator.NPU).also {
            if (vendor == Vendor.QUALCOMM) it.qualcommOptions = CompiledModel.QualcommOptions(
                htpPerformanceMode = CompiledModel.QualcommOptions.HtpPerformanceMode.SUSTAINED_HIGH_PERFORMANCE)
        }

        private var env: Environment? = null
        private var envTried = false
        private val models = HashMap<String, LiteRtSr>()
        /** Models (size × frame shape) that failed to compile or failed [NcnnUpscaler]'s check: not again. */
        private val refused = HashMap<String, String>()
        /** Models where the NPU draws right but is not faster than ncnn: only by hand. */
        private val slower = HashSet<String>()

        /** What happened with the NPU (and GPU engine) per frame shape, for the AI speed test. */
        val verdicts = LinkedHashMap<String, String>()

        @Synchronized
        fun notUsed(): List<String> = verdicts.filterValues { it.startsWith("not used") }.map { "${it.key}: ${it.value}" }

        @Synchronized
        fun note(key: String, verdict: String) { verdicts[key] = verdict }

        /** Where LiteRT looks for this phone's NPU runtime (for the speed test's log). */
        var runtimeDir: String? = null
            private set

        /**
         * The process's LiteRT environment with this phone's NPU runtime, or null when there
         * is no NPU to use. Shared with the speed test's probe, never closed.
         *
         * MediaTek: the native lib dir, as LiteRT expects (it lists it for the dispatch library
         * and compiler plugin). Snapdragon: a directory of the app's with links to Qualcomm's
         * dispatch and QNN libraries only, so LiteRT cannot pick MediaTek's from the native
         * lib dir; the DSP side finds its skeleton libraries through ADSP_LIBRARY_PATH.
         */
        @Synchronized
        fun environment(ctx: Context): Environment? {
            if (envTried) return env
            envTried = true
            if (Build.VERSION.SDK_INT < 31) return null       // LiteRT's NPU path: Android 12+
            val libDir = ctx.applicationInfo.nativeLibraryDir
            env = try {
                val dir = if (vendor == Vendor.QUALCOMM) qualcommDir(ctx, libDir) ?: return null else libDir
                runtimeDir = dir
                Environment.create(mapOf(Environment.Option.DispatchLibraryDir to dir,
                                         Environment.Option.CompilerPluginLibraryDir to dir))
            } catch (e: Throwable) {
                Log.w(TAG, "LiteRT environment failed: ${e.message}")
                null
            }
            return env
        }

        /** The Snapdragon runtime directory (links into [libDir]), or null when the app was
         *  built without Qualcomm's libraries. Made again every start: [libDir] moves on update. */
        private fun qualcommDir(ctx: Context, libDir: String): String? {
            val libs = File(libDir).listFiles().orEmpty()
            val dispatch = libs.firstOrNull { it.name == QC_DISPATCH } ?: return null
            val dir = File(ctx.noBackupFilesDir, "litert_qualcomm")
            dir.deleteRecursively()
            dir.mkdirs()
            Os.symlink(dispatch.path, File(dir, "libLiteRtDispatch_Qualcomm.so").path)
            for (f in libs) if (f.name.startsWith("libQnn")) Os.symlink(f.path, File(dir, f.name).path)
            // the DSP loads libQnnHtpV*Skel.so through the app: from here, then the system's
            Os.setenv("ADSP_LIBRARY_PATH",
                      "$libDir;/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp", true)
            return dir.path
        }

        @Synchronized
        fun npuAvailable(ctx: Context): Boolean = environment(ctx)?.let { e ->
            runCatching { Accelerator.NPU in e.getAvailableAccelerators() }.getOrDefault(false)
        } ?: false

        /** For the GPU engine: the plain environment, on any phone (the NPU's needs Android 12). */
        private val gpuEnv: Environment? by lazy {
            runCatching { Environment.create() }
                .onFailure { Log.w(TAG, "LiteRT GPU environment failed: ${it.message}") }.getOrNull()
        }

        /** Whether the APK has LiteRT's GPU engine (the general one does). */
        private fun gpuEngine(ctx: Context) =
            File(ctx.applicationInfo.nativeLibraryDir, "libLiteRtClGlAccelerator.so").isFile

        /** The compiled model of [tier] for this frame shape, or null (no NPU, no model, refused);
         *  [gpu]: for LiteRT's GPU engine instead of the NPU. */
        @Synchronized
        fun obtain(ctx: Context, w: Int, h: Int, tier: SrTier = SrTier.FULL,
                   evenIfSlower: Boolean = false, gpu: Boolean = false): LiteRtSr? {
            val key = key(tier, w, h, gpu)
            val quant = !gpu && int8For(tier, w, h)
            val (nw, nh) = NpuCanvas.net(w, h)
            if (key in refused || (key in slower && !evenIfSlower)) return null
            models[key]?.let { return it }
            if (if (gpu) !gpuEngine(ctx) || gpuEnv == null else !npuAvailable(ctx)) return null
            val asset = asset(w, h, tier, gpu)
            if (!has(ctx, asset)) {
                if (!quant) return null
                refuse(key, "no int8 model")
                return obtain(ctx, w, h, tier, evenIfSlower)            // the fp32 model
            }
            val t0 = System.nanoTime()
            var model: CompiledModel? = null
            return try {
                model = if (gpu) load(ctx, asset, CompiledModel.Options(Accelerator.GPU).apply { disableAutoFallbackToCpu() }, gpuEnv)
                        else load(ctx, asset, options(), environment(ctx))
                val about = runCatching {
                    ctx.assets.open("$DIR/${stem(tier, nw, nh)}.json").bufferedReader().use { r -> org.json.JSONObject(r.readText()) }
                }.getOrDefault(org.json.JSONObject())
                val name = about.optString("model", "v7")
                val sc = if (!quant) null else checkNotNull(int8Scales(ctx, stem(tier, nw, nh))) { "no int8 scales" }
                    .let { it.getDouble("args_0").toFloat() to it.getDouble("output_0").toFloat() }
                LiteRtSr(key, gpu, name, model, model.createInputBuffers(), model.createOutputBuffers(), sc, nw, nh, about.optBoolean("core")).also {
                    models[key] = it
                    Log.i(TAG, "Thermal SR $key ($name) compiled for the ${if (gpu) "GPU" else "NPU"} in %.0f ms".format((System.nanoTime() - t0) / 1e6))
                }
            } catch (e: Throwable) {
                runCatching { model?.close() }
                refuse(key, "compile failed: ${e.message}")
                if (quant) obtain(ctx, w, h, tier, evenIfSlower) else null      // the fp32 model
            }
        }

        /** Never use the model [key] again in this process (it failed a check). */
        @Synchronized
        fun refuse(key: String, why: String) {
            models.remove(key)?.close()
            if (key in refused) return                // keep the first reason
            refused[key] = why
            verdicts[key] = "not used — $why"
            Log.w(TAG, "Thermal SR $key on LiteRT: $why")
        }

        /** Right but not faster: not used unless picked by hand ([obtain]'s evenIfSlower). */
        @Synchronized
        fun slower(key: String, why: String) {
            models.remove(key)?.close()
            slower += key
            verdicts[key] = "not used — $why"
            Log.w(TAG, "Thermal SR $key on LiteRT: $why")
        }

        @Synchronized
        fun accept(key: String, note: String) {
            verdicts[key] = "in use — $note"
            Log.i(TAG, "Thermal SR $key on LiteRT: $note")
        }

        @Synchronized
        fun isAccepted(key: String): Boolean =
            verdicts[key]?.startsWith("in use") == true
    }
}
