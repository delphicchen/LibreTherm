package com.magnity.viewer.pipeline

import android.content.Context
import android.util.Log
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Thermal super-resolution through ncnn + Vulkan (fp16).
 *
 * The model is trained by `sr_train/`. A model in the app's external files dir wins over
 * the one built into the APK (`assets/model/`), which is how you try a new model without
 * rebuilding: the drawer's "Load SR model" imports a package ([importPackage] — the zip
 * of `thermal_<w>x<h>_fp16.param/.bin` that sr_train's Colab export produces), or push
 * the files by hand:
 *
 *   adb push thermal_120x160_fp16.param /sdcard/Android/data/io.github.delphicchen.openthermal/files/model/
 *   adb push thermal_120x160_fp16.bin   /sdcard/Android/data/io.github.delphicchen.openthermal/files/model/
 *
 * Files are named per input size (the portrait default is 120×160, the unrotated frame
 * 160×120), but the exported SRVGG graph has no fixed shape (no input size, ×4 Interp), so
 * when nothing matches a frame size — a Tiny2C's 256×192 — the built-in model runs on it.
 *
 * Both model generations run: the first release is 3-channel (the grey field replicated
 * into R=G=B, the outputs averaged), the v2 recipe 1-channel. Which one is read from the
 * `.param` when the model loads ([ncnnParamInputChannels]).
 *
 * Models come in sizes ([SrTier]: full, medium 48/10, lite 32/10), each with its own files
 * dir; the user picks one, and a lighter one runs cooler on any phone. The bundled ones
 * are all v9 (sr_train/PLAN_V9.md): full is 64/24 for the MAG160's and HIK's 160×120 and 64/10
 * for larger frames; medium, lite and micro have one network for every camera, and medium and
 * lite a second one for the Thermal Master X3 (384×288), whose picture is sharpened already.
 *
 * v6 models (an imported one may be) take several frames ([frames] > 1): the current field and the ones before it
 * (sr_train/PLAN_V6.md). They are told apart by their input blob, `frames` instead of
 * `data` — the frame count alone would look like the first release's RGB input.
 *
 * Inference runs on whatever thread calls [render]; ncnn has no
 * per-thread context of its own, and the ViewModel's render thread is the only caller.
 *
 * With an NPU ([open]'s `useNpu`; android2/PLAN_NPU_SR.md) the bundled model runs there
 * instead, through [LiteRtSr] — every size since 2.17.19, not only the full one — when it
 * passes a check the first time for its size and frame shape: it
 * must draw what ncnn draws and be faster. The normalisation, range guard and palette stay
 * here, and ncnn stays loaded: should the NPU fail on a frame, ncnn takes over for good.
 * Without the NPU, [open]'s `useGpu` tries LiteRT's GPU engine in the same way, before ncnn's Vulkan.
 * ncnn's Vulkan is itself checked against ncnn on the CPU first ([checkVulkan]): on an Adreno 620
 * it drew the medium model as blocks, and as the reference it also ruled LiteRT out (issue #93).
 */
class NcnnUpscaler private constructor() : AutoCloseable {

    private var handle = 0L
    var vulkan = false; private set
    /** The network's input channels: 1, 3 (the first release's RGB), or the frame count. */
    var inChannels = 3; private set
    /** Fields the network takes, current first: 1, or N for a v6 multi-frame model. */
    var frames = 1; private set
    /** v8 (sr_train/PLAN_V8.md): raw frames in, aligned in native code, + 2(frames−1) shift
     *  planes ([inChannels] = 3·frames − 2). Its input blob is `aligned`. */
    var aligned = false; private set
    /** v8c: also the IIR-denoised current frame, in front of the raw ones and the network's
     *  skip ([inChannels] = 3·frames − 1). Its input blob is `aligned_iir`. */
    var iirLead = false; private set
    /** v9 (sr_train/PLAN_V9.md): v8c's input, then [STATE_PLANES] of the picture averaged so far
     *  ([HdOut]; 0 without one), which the native side fills. Its input blob is `aligned_iir_state`. */
    var state = false; private set
    /** The native input mode: 0 frames as they come, 1 v8, 2 v8c, 3 v9. */
    private val alignMode get() = if (state) 3 else if (iirLead) 2 else if (aligned) 1 else 0
    /** Loaded from the external files dir (an imported or pushed model), not the APK. */
    var fromFiles = false; private set
    /** The size of the loaded model, read from its `.param`. */
    var tier = SrTier.FULL; private set
    /** Deeper than v6's ten body convolutions: the bundled full model, v7 (64/24). */
    var deep = false; private set
    private val timings = FloatArray(3)
    private var out = IntArray(0)
    /** The NPU model, when this upscaler runs on it ([npu]); its frame shape. */
    private var npuSr: LiteRtSr? = null
    private var npuW = 0
    private var npuH = 0
    private var nhwc = FloatArray(0)
    private var npuNetMs = 0f
    private var lastOnNpu = false
    /** The network runs on the NPU (LiteRT), not ncnn. */
    val npu: Boolean get() = npuSr?.gpu == false
    /** The network runs on LiteRT's GPU engine, not ncnn. */
    val liteGpu: Boolean get() = npuSr?.gpu == true
    /** The network runs on the GPU, whichever engine. */
    val gpu: Boolean get() = liteGpu || (vulkan && !npu)
    /** The NPU's network (v6 / v7, see [LiteRtSr]); "" when on ncnn. */
    val npuModel: String get() = npuSr?.let { it.modelName + if (it.int8) " int8" else "" } ?: ""
    /** …with int8 weights. */
    val npuInt8: Boolean get() = npuSr?.int8 == true

    companion object {
        private const val TAG = "MagViewer"
        /** The NPU check: at most this far from ncnn, mean 8-bit levels, and at most this
         *  share of ncnn's time per frame. At 160×120 both run v7 since 2.17.10, unless the
         *  speed guard moved ncnn to v6 ([open]'s `v6Full`): the two then differ by the
         *  models too, 0.77 levels on the check's frames in PyTorch (v6 against v6 on the NPU
         *  was 0.03 in test14, as at a Tiny's 256×192). A broken NPU result is tens of levels
         *  off. */
        private const val NPU_MAX_DIFF = 2.5f
        private const val NPU_MAX_TIME_SHARE = 0.9f
        /** The same for the NPU on a large frame: about as fast will do, the GPU has the screen and
         *  the frame interpolation to draw. */
        private const val NPU_LARGE_TIME_SHARE = 1.15f

        /** Models (file × frame shape) and whether ncnn's Vulkan draws them right on this phone. */
        private val vulkanOk = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

        init {
            System.loadLibrary("magviewer_ncnn")
        }

        /** `<files>/model` for the full model (as before tiers), `<files>/model-lite` … */
        fun modelDir(ctx: Context, tier: SrTier = SrTier.FULL): File =
            File(ctx.getExternalFilesDir(null), tier.dir)

        /** Input sizes ("120x160", …) with a complete model of [tier] in the files dir. */
        fun importedSizes(ctx: Context, tier: SrTier): List<String> =
            SrModelFiles.importedSizes(modelDir(ctx, tier))

        /** Install a model package into its tier's dir; see [SrModelFiles.install]. */
        fun importPackage(ctx: Context, input: InputStream): SrModelFiles.Installed =
            SrModelFiles.install(input) { modelDir(ctx, it) }

        /** Drop every imported model; the APK's own takes over again. */
        fun removeImported(ctx: Context) {
            SrTier.entries.forEach { modelDir(ctx, it).deleteRecursively() }
        }

        /** `<files>/<tier dir>/thermal_<w>x<h>_fp16.{param,bin}` for this input size. */
        fun modelFiles(ctx: Context, w: Int, h: Int, tier: SrTier = SrTier.FULL): Pair<File, File> {
            val dir = modelDir(ctx, tier)
            return File(dir, "thermal_${w}x${h}_fp16.param") to
                File(dir, "thermal_${w}x${h}_fp16.bin")
        }

        private fun assetNames(tier: SrTier, w: Int, h: Int) =
            "${tier.dir}/thermal_${w}x${h}_fp16.param" to "${tier.dir}/thermal_${w}x${h}_fp16.bin"

        private fun inAssets(ctx: Context, names: Pair<String, String>): Boolean =
            runCatching { ctx.assets.open(names.first).close() }.isSuccess

        /** The bundled lighter full model (v8c t64; v6 before 2.17.24): the Tinys' size-specific
         *  file, which runs at any size. */
        private val V6_FULL = assetNames(SrTier.FULL, 256, 192)

        /** The APK carries v6 next to the full v7 (for [open]'s `v6Full`). */
        fun hasV6Full(ctx: Context): Boolean = inAssets(ctx, V6_FULL)

        /** The bundled model for this size in either orientation, else (they are size-agnostic)
         *  the 384×288 one (medium and lite: trained for the Thermal Master X3) for a frame on that canvas,
         *  the 256×192 one for a bigger frame than 160×120 — the lighter full model — or the 160×120
         *  one: each time the network the NPU's files hold ([LiteRtSr]). */
        private fun assetFor(ctx: Context, tier: SrTier, w: Int, h: Int): Pair<String, String>? =
            assetNames(tier, w, h).takeIf { inAssets(ctx, it) }
                ?: assetNames(tier, h, w).takeIf { inAssets(ctx, it) }
                ?: assetNames(tier, 384, 288).takeIf { NpuCanvas.isLarge(w, h) && inAssets(ctx, it) }
                ?: assetNames(tier, 256, 192).takeIf { w * h > 160 * 120 && inAssets(ctx, it) }
                ?: assetNames(tier, 160, 120).takeIf { inAssets(ctx, it) }

        /** An imported model of [tier] for another frame size — the graph has no fixed
         *  shape, so it runs on this one too. */
        private fun anyFiles(ctx: Context, tier: SrTier): Pair<File, File>? =
            importedSizes(ctx, tier).firstOrNull()?.let { sz ->
                val (w, h) = sz.split('x').map { it.toInt() }
                modelFiles(ctx, w, h, tier)
            }

        fun isInstalled(ctx: Context, w: Int, h: Int, tier: SrTier = SrTier.FULL): Boolean {
            val (p, b) = modelFiles(ctx, w, h, tier)
            return (p.isFile && b.isFile) || assetFor(ctx, tier, w, h) != null ||
                anyFiles(ctx, tier) != null
        }

        /** Sizes the user can pick: bundled or imported, for any frame size. */
        fun availableTiers(ctx: Context): Set<SrTier> = SrTier.entries.filter { t ->
            importedSizes(ctx, t).isNotEmpty() || assetFor(ctx, t, 160, 120) != null
        }.toSet()

        /**
         * Null when no model of [tier] is installed (not even a bundled one). A file pushed
         * into the external dir wins over a bundled asset, so a bundled model can be
         * overridden for testing without rebuilding; an imported model for another frame
         * size comes last. [useNpu]: run the bundled model on the NPU when there is
         * one and it passes the check (see the class doc). [v6Full]: the bundled full model
         * is the lighter one (the speed guard's step between the deep one and medium); [light]:
         * the same, picked by hand, on the NPU too. [useGpu]:
         * ncnn on the GPU when there is one, else on the CPU. [npuEvenIfSlower]: the NPU
         * picked by hand, kept when it is not faster than ncnn (it must still draw the same).
         */
        fun open(ctx: Context, w: Int, h: Int, tier: SrTier = SrTier.FULL,
                 useNpu: Boolean = false, v6Full: Boolean = false,
                 useGpu: Boolean = true, npuEvenIfSlower: Boolean = false,
                 light: Boolean = false): NcnnUpscaler? {
            LiteRtSr.light = light
            var (p, b) = modelFiles(ctx, w, h, tier)
            var fromFiles = p.isFile && b.isFile
            val asset = if (fromFiles) null
                        else if ((v6Full || light) && tier == SrTier.FULL && inAssets(ctx, V6_FULL)) V6_FULL
                        else assetFor(ctx, tier, w, h)
            if (!fromFiles && asset == null) {
                val any = anyFiles(ctx, tier)
                if (any == null) {
                    Log.i(TAG, "no ${tier.name} ncnn model for ${w}x$h in assets or ${modelDir(ctx, tier)}")
                    return null
                }
                p = any.first; b = any.second; fromFiles = true
            }
            val u = NcnnUpscaler()
            val vkKey = "${asset?.first ?: "${p.absolutePath}:${p.lastModified()}"} ${w}x$h"
            u.vulkan = useGpu && u.nativeGpuAvailable() && vulkanOk[vkKey] != false
            val load = { vk: Boolean ->
                if (asset == null) u.nativeInit(p.absolutePath, b.absolutePath, vk)
                else u.nativeInitAsset(ctx.assets, asset.first, asset.second, vk)
            }
            u.handle = load(u.vulkan)
            if (u.handle == 0L) {
                Log.e(TAG, "ncnn model failed to load")
                return null
            }
            val param = runCatching {
                if (asset == null) p.readText()
                else ctx.assets.open(asset.first).use { it.readBytes().decodeToString() }
            }.getOrDefault("")
            u.frames = ncnnParamFrames(param)
            u.aligned = ncnnParamAligned(param)
            u.iirLead = ncnnParamIirLead(param)
            u.state = ncnnParamState(param)
            u.inChannels = when {
                u.iirLead -> 3 * u.frames - 1 + (if (u.state) STATE_PLANES else 0)
                u.aligned -> 3 * u.frames - 2
                u.frames > 1 -> u.frames
                else -> ncnnParamInputChannels(param)
            }
            u.tier = SrTier.of(ncnnParamFeat(param))
            u.deep = ncnnParamConvolutions(param) > V6_CONVOLUTIONS
            u.fromFiles = fromFiles
            Log.i(TAG, "ncnn model ${w}x$h (${asset?.first ?: p.name}): " +
                (if (u.frames > 1) "${u.frames}-frame${if (u.state) " aligned+IIR+average" else if (u.iirLead) " aligned+IIR" else if (u.aligned) " aligned" else ""}" else "${u.inChannels}-channel") +
                " input, ${u.tier.name}")
            if (u.vulkan && !vulkanOk.containsKey(vkKey)) u.checkVulkan(vkKey, w, h, load)
            if (useNpu && asset != null && u.frames > 1)
                u.attachLiteRt(ctx, w, h, npuEvenIfSlower, gpu = false)
            if (useGpu && !u.npu && asset != null && u.frames > 1) {
                // the same network as ncnn's: the lighter full one when the speed guard went there
                LiteRtSr.light = light || (v6Full && !u.deep)
                u.attachLiteRt(ctx, w, h, evenIfSlower = false, gpu = true)
                LiteRtSr.light = light
            }
            return u
        }

        /** Whether ncnn finds a Vulkan GPU (for the processor menu; may take a moment). */
        fun gpuAvailable(): Boolean = runCatching { NcnnUpscaler().nativeGpuAvailable() }.getOrDefault(false)
    }

    private external fun nativeInit(param: String, bin: String, useVulkan: Boolean): Long
    private external fun nativeInitAsset(
        assets: android.content.res.AssetManager, param: String, bin: String,
        useVulkan: Boolean,
    ): Long
    private external fun nativeRelease(handle: Long)
    private external fun nativeTimings(handle: Long, out: FloatArray)
    private external fun nativeGpuAvailable(): Boolean
    private external fun nativeRun(
        handle: Long, field: FloatArray, planes: Int, w: Int, h: Int, lo: Float, hi: Float,
        lut: IntArray, inChannels: Int, aligned: Int, out: IntArray,
    ): Boolean
    private external fun nativePrepNhwc(
        handle: Long, field: FloatArray, planes: Int, w: Int, h: Int, lo: Float, hi: Float,
        inChannels: Int, aligned: Int, ready: FloatArray?, dst: FloatArray,
    ): Boolean
    private external fun nativeHd(handle: Long, scale: Int, stream: Int, fresh: Boolean, texture: Boolean, detail: Float)
    private external fun nativePost(
        handle: Long, net: FloatArray, w: Int, h: Int, lut: IntArray, out: IntArray,
    ): Boolean

    /**
     * Once per model and frame shape: ncnn's Vulkan must draw a made-up frame as ncnn's CPU
     * does (within [NPU_MAX_DIFF]), or this upscaler goes on with the CPU. One CPU frame's
     * time, plus loading the model again.
     */
    private fun checkVulkan(key: String, w: Int, h: Int, load: (Boolean) -> Long) {
        val vk = handle
        val cpu = load(false)
        if (cpu == 0L) return
        val planes = testFrames(w, h, frames)
        val lut = IntArray(256) { it }
        fun draw(on: Long): IntArray? {
            handle = on
            return runCatching { render(planes[0], w, h, 0f, 1f, lut, planes.drop(1)); out.copyOf() }.getOrNull()
        }
        val ref = draw(cpu)
        val got = draw(vk)
        val diff = if (ref == null || got == null) null else levelsApart(got, ref)
        val ok = ref == null || (diff != null && diff <= NPU_MAX_DIFF)      // no reference: as before
        vulkanOk[key] = ok
        val note = diff?.let { "%.2f levels from the CPU".format(it) } ?: "a run failed"
        Log.i(TAG, "ncnn Vulkan $key: ${if (ok) "ok" else "NOT used"}, $note")
        if (!ok) LiteRtSr.note("ncnn Vulkan ${tier.name.lowercase()} ${w}x$h", "not used — $note")
        handle = if (ok) vk else cpu
        vulkan = ok
        nativeRelease(if (ok) cpu else vk)
    }

    /** Mean difference of two grey pictures, 8-bit levels. */
    private fun levelsApart(a: IntArray, b: IntArray): Float {
        var sum = 0.0
        for (i in a.indices) sum += kotlin.math.abs((a[i] and 0xff) - (b[i] and 0xff))
        return (sum / a.size).toFloat()
    }

    /**
     * Run on the NPU ([gpu]: LiteRT's GPU engine) from now on if [LiteRtSr] has a model for this frame shape and, the
     * first time in this process, it passes on a made-up frame: within [NPU_MAX_DIFF] of
     * ncnn and at most [NPU_MAX_TIME_SHARE] of its time per frame ([evenIfSlower], picked by
     * hand: only the first). Costs the compile (most of a second) and a few frames' time,
     * once per shape.
     */
    private fun attachLiteRt(ctx: Context, w: Int, h: Int, evenIfSlower: Boolean, gpu: Boolean) {
        val sr = LiteRtSr.obtain(ctx, w, h, tier, evenIfSlower, gpu) ?: return
        // the NPU file must be the same kind of network: v8 takes aligned frames + shift planes,
        // v8c the IIR frame in front of them, v9 the averaged picture behind
        val kind = if (state) "v9" else if (iirLead) "v8c" else if (aligned) "v8" else null
        if ((sr.modelName in setOf("v8", "v8c", "v9") || kind != null) && sr.modelName != kind) {
            Log.i(TAG, "LiteRT model ${sr.modelName} does not match the ncnn one (aligned=$aligned): ncnn only")
            return
        }
        npuW = w; npuH = h
        if (LiteRtSr.isAccepted(sr.key)) { npuSr = sr; return }
        try {
            val planes = testFrames(w, h, frames)
            val lut = IntArray(256) { it }
            fun timed(): Float {
                val t = System.nanoTime()
                render(planes[0], w, h, 0f, 1f, lut, planes.drop(1))
                return (System.nanoTime() - t) / 1e6f
            }
            timed()                                   // ncnn's first run builds its pipelines
            val ncnnMs = FloatArray(3) { timed() }.sorted()[1]
            val ref = out.copyOf()
            npuSr = sr
            timed()
            check(lastOnNpu) { "the first run fell back to ncnn" }
            val npuMs = FloatArray(3) { timed() }.sorted()[1]
            check(lastOnNpu) { "a run fell back to ncnn" }
            val diff = levelsApart(out, ref)
            val note = "%.1f ms vs ncnn %s %.1f ms a frame, %.2f levels apart"
                .format(npuMs, if (vulkan) "Vulkan" else "CPU", ncnnMs, diff)
            val most = if (!gpu && NpuCanvas.isLarge(w, h)) NPU_LARGE_TIME_SHARE else NPU_MAX_TIME_SHARE
            when {
                diff > NPU_MAX_DIFF -> { npuSr = null; LiteRtSr.refuse(sr.key, "draws differently: $note") }
                npuMs > ncnnMs * most && !evenIfSlower ->
                    { npuSr = null; LiteRtSr.slower(sr.key, "not faster: $note") }
                npuMs > ncnnMs * most -> LiteRtSr.accept(sr.key, "picked by hand, not faster: $note")
                else -> LiteRtSr.accept(sr.key, note)
            }
        } catch (e: Throwable) {
            npuSr = null
            LiteRtSr.refuse(sr.key, "check failed: ${e.message}")
        }
        // the int8 model did not pass (it is not offered again): the fp32 one
        if (npuSr == null && sr.int8) attachLiteRt(ctx, w, h, evenIfSlower, gpu)
    }

    /** The current field and its history, packed for a multi-frame model (reused). */
    private var stack = FloatArray(0)

    /**
     * Scalar field in, palette-mapped 4× pixels out — this object's own buffer, valid
     * until the next call (see [ArgbImage]). Throws if inference fails. [history] is the
     * fields before this one, newest first (same size, °C); only a multi-frame model reads
     * it, and with fewer than it takes the current field stands in for the missing ones.
     * [lead]: a v8c model's IIR-denoised current field (default: [field]).
     * [hd]: finish the picture in HD ([HdOut]); null = the plain 4× one.
     * [ready]: [field] and [history] as [AlignAhead] has aligned them, when it has (same range).
     */
    fun render(
        field: FloatArray, w: Int, h: Int, lo: Float, hi: Float, lut: IntArray,
        history: List<FloatArray> = emptyList(), lead: FloatArray? = null, hd: HdOut? = null,
        ready: FloatArray? = null,
    ): ArgbImage {
        nativeHd(handle, hd?.scale ?: 0, hd?.stream ?: 0, hd?.fresh ?: false, hd?.texture ?: true, hd?.detail ?: 0f)
        val ow = w * 4 * (hd?.scale ?: 1)
        val oh = h * 4 * (hd?.scale ?: 1)
        if (out.size != ow * oh) out = IntArray(ow * oh)
        val n = w * h
        val past = history.filter { it.size == n }.take(frames - 1)
        val ld = if (iirLead) 1 else 0          // v8c: the IIR field goes first
        val input: FloatArray
        if (past.isEmpty() && ld == 0) {
            input = field
        } else {
            if (stack.size != (frames + ld) * n) stack = FloatArray((frames + ld) * n)
            if (ld == 1) (lead?.takeIf { it.size == n } ?: field).copyInto(stack, 0, 0, n)
            field.copyInto(stack, ld * n, 0, n)
            past.forEachIndexed { i, f -> f.copyInto(stack, (ld + i + 1) * n, 0, n) }
            input = stack
        }
        val planes = ld + 1 + past.size
        val sr = npuSr?.takeIf { w == npuW && h == npuH }
        if (sr != null) {
            try {
                val ic = inChannels
                if (nhwc.size != n * ic) nhwc = FloatArray(n * ic)
                check(nativePrepNhwc(handle, input, planes, w, h, lo, hi, ic, alignMode, ready, nhwc)) { "NPU input fill failed" }
                val t0 = System.nanoTime()
                val o = sr.run(nhwc, w, h)
                npuNetMs = (System.nanoTime() - t0) / 1e6f
                check(nativePost(handle, o, w, h, lut, out)) { "NPU output failed" }
                lastOnNpu = true
                return ArgbImage(out, ow, oh)
            } catch (e: Throwable) {
                Log.e(TAG, "Thermal SR on LiteRT failed — ncnn from here on", e)
                npuSr = null
                LiteRtSr.refuse(sr.key, "a run failed: ${e.message}")
            }
        }
        lastOnNpu = false
        check(nativeRun(handle, input, planes, w, h, lo, hi, lut, inChannels, alignMode, out)) {
            "ncnn inference failed"
        }
        return ArgbImage(out, ow, oh)
    }

    /** The last [render]'s split in ms: input fill, network, palette + copy-out. */
    fun lastTimings(): FloatArray {
        if (handle != 0L) nativeTimings(handle, timings)
        if (lastOnNpu) timings[1] = npuNetMs          // the native side only times ncnn's net
        return timings
    }

    override fun close() {
        npuSr = null                                  // LiteRtSr keeps the compiled model
        if (handle != 0L) nativeRelease(handle)
    }
}

/**
 * How [NcnnUpscaler.render] finishes its picture in HD (cpp/sr_finish.h): averaged with the
 * frames before it, each moved onto this one, and [scale] (1 or 2) times the 4× size. Whose
 * average: [LIVE] or [PLAYBACK], which this frame joins ([fresh]: starting it again), or [LOOK],
 * the live one without joining it — a frame drawn again for a photo. [texture]: the faint detail the
 * network smoothed away is averaged and added back; not for a camera's own 8-bit picture, where
 * what is left out is mostly the steps between its greys. [detail]: detail enhancement (cpp/sr_detail.h), 0 = none … 1;
 * with [ONCE] on a picture that is not averaged at all.
 */
class HdOut(val scale: Int, val stream: Int, val fresh: Boolean, val texture: Boolean = true,
            val detail: Float = 0f) {
    companion object { const val LIVE = 1; const val PLAYBACK = 2; const val LOOK = 3; const val ONCE = 0 }
}

/**
 * A made-up thermal-looking scene for the NPU check, values 0..1: smooth warm blobs, a hard
 * edge and a little fixed noise, [n] frames each shifted a pixel further (current first).
 */
private fun testFrames(w: Int, h: Int, n: Int): List<FloatArray> {
    var seed = 12345
    val noise = FloatArray(w * h) {
        seed = seed * 1103515245 + 12345
        ((seed ushr 16) and 0x7fff) / 32767f - 0.5f
    }
    return List(n) { f ->
        FloatArray(w * h) { i ->
            val x = i % w + f
            val y = i / w
            val v = 0.45f + 0.25f * kotlin.math.sin(x / 9f) * kotlin.math.cos(y / 13f) +
                (if (x > w / 2 && y < h * 2 / 3) 0.2f else 0f) + 0.03f * noise[i]
            v.coerceIn(0f, 1f)
        }
    }
}

/**
 * Input channel count of an ncnn model, from its `.param` text: the first Convolution's
 * weight count (`6=`) over its output channels (`0=`) and kernel area (`1=` × `11=`). For
 * SRVGGNetCompact that is 1728 / (64·3·3) = 3 for the first release and 576 → 1 for the
 * v2 recipe. Anything unreadable counts as 3, the original contract.
 */
internal fun ncnnParamInputChannels(param: String): Int {
    val kv = firstConvolution(param) ?: return 3
    val outCh = kv["0"]?.toIntOrNull()?.takeIf { it > 0 } ?: return 3
    val kw = kv["1"]?.toIntOrNull()?.takeIf { it > 0 } ?: 1
    val kh = kv["11"]?.toIntOrNull()?.takeIf { it > 0 } ?: kw
    val weights = kv["6"]?.toIntOrNull() ?: return 3
    val c = weights / (outCh * kw * kh)
    return if (c == 1 || c == 3) c else 3
}

/**
 * Frames a model takes: its first Convolution's input channels when the input blob is
 * `frames` (a v6 multi-frame model, sr_train/PLAN_V6.md), else 1. The name is what tells
 * a 3-frame model from the first release's 3-channel RGB one.
 */
internal fun ncnnParamFrames(param: String): Int {
    val input = param.lineSequence().firstOrNull { it.startsWith("Input") } ?: return 1
    val name = input.trim().split(Regex("\\s+")).lastOrNull()
    if (name != "frames" && name != "aligned" && name != "aligned_iir" && name != "aligned_iir_state") return 1
    val kv = firstConvolution(param) ?: return 1
    val outCh = kv["0"]?.toIntOrNull()?.takeIf { it > 0 } ?: return 1
    val kw = kv["1"]?.toIntOrNull()?.takeIf { it > 0 } ?: 1
    val kh = kv["11"]?.toIntOrNull()?.takeIf { it > 0 } ?: kw
    val weights = kv["6"]?.toIntOrNull() ?: return 1
    val c = weights / (outCh * kw * kh)
    // v8: F frames + 2(F−1) shift planes; v8c: + the IIR frame in front; v9: + the average's planes
    return when (name) {
        "aligned" -> (c + 2) / 3; "aligned_iir" -> (c + 1) / 3
        "aligned_iir_state" -> (c - STATE_PLANES + 1) / 3; else -> c
    }.coerceIn(1, 8)
}

/** A v8 model (sr_train/PLAN_V8.md): input blob `aligned` — F raw frames, aligned by the native
 *  code, then 2(F−1) shift planes. */
internal fun ncnnParamAligned(param: String): Boolean =
    inputBlob(param).let { it == "aligned" || it == "aligned_iir" || it == "aligned_iir_state" }

/** A v8c model: input blob `aligned_iir` — the IIR-denoised current frame, then v8's input; or a v9 one. */
internal fun ncnnParamIirLead(param: String): Boolean =
    inputBlob(param).let { it == "aligned_iir" || it == "aligned_iir_state" }

/** A v9 model: input blob `aligned_iir_state` — v8c's input, then the averaged picture's planes. */
internal fun ncnnParamState(param: String): Boolean = inputBlob(param) == "aligned_iir_state"

/** How many those are (cpp/sr_accum.h, sraccum::STATE). */
private const val STATE_PLANES = 17

private fun inputBlob(param: String): String? =
    param.lineSequence().firstOrNull { it.startsWith("Input") }
        ?.trim()?.split(Regex("\\s+"))?.lastOrNull()

/** SRVGGNetCompact's width (num_feat): the first Convolution's output channels; null if
 *  unreadable. */
internal fun ncnnParamFeat(param: String): Int? =
    firstConvolution(param)?.get("0")?.toIntOrNull()?.takeIf { it > 0 }

/** Convolution layers in an ncnn `.param`. */
internal fun ncnnParamConvolutions(param: String): Int =
    param.lineSequence().count { it.startsWith("Convolution") }

/** v6's: the first, ten in the body, the last (v7 has 26). */
private const val V6_CONVOLUTIONS = 12

/** `key=value` options of the first Convolution layer in an ncnn `.param`. */
private fun firstConvolution(param: String): Map<String, String>? {
    val line = param.lineSequence().firstOrNull { it.startsWith("Convolution") } ?: return null
    return line.split(Regex("\\s+"))
        .mapNotNull { t -> t.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] } }
        .toMap()
}

/**
 * Thermal SR model sizes, by SRVGGNetCompact width (num_feat; all three are 10 convs deep).
 * Compute per frame goes with the width squared: medium ≈ 57 %, lite ≈ 26 % of a full model
 * as deep (v6; the bundled 160×120 full model, v7, is 2.4 times deeper) — less
 * heat and battery on any phone, and the only way a weak one keeps up. A model's tier is
 * read from its own `.param`, so a package lands in the right [dir] whatever its name; the
 * full model keeps the original `model/` (imported files, and the APK's assets).
 */
/** Where Thermal SR runs: [AUTO] takes the NPU when it passes its check and is faster,
 *  else the GPU, else the CPU; the others are picked by hand (the processor tag's menu). */
enum class SrDevice { AUTO, NPU, GPU, CPU }

enum class SrTier(val feat: Int, val dir: String) {
    FULL(64, "model"), MEDIUM(48, "model-medium"), LITE(32, "model-lite"),
    /** 16/8 (2.17.19, sr_train/PLAN_MICRO.md): for phones too slow for lite at a Tiny's 256×192. */
    MICRO(16, "model-micro");

    companion object {
        /** The tier of a model [feat] channels wide; any other width counts as full. */
        fun of(feat: Int?): SrTier = entries.firstOrNull { it.feat == feat } ?: FULL
    }
}

/**
 * Model files in the app's external dir: which sizes are complete, and installing a model
 * package. Kept apart from [NcnnUpscaler] so it carries no native library.
 */
object SrModelFiles {
    private val MODEL_FILE = Regex("""thermal_(\d+)x(\d+)_fp16\.(param|bin)""")
    private const val PACKAGE_MAX_BYTES = 64L shl 20
    /** First line of every ncnn .param. */
    private const val NCNN_PARAM_MAGIC = "7767517"

    /** Input sizes ("120x160", …) with a complete model in [dir]. */
    fun importedSizes(dir: File): List<String> {
        val names = dir.list()?.toSet() ?: return emptyList()
        return names.mapNotNull { MODEL_FILE.matchEntire(it) }
            .map { "${it.groupValues[1]}x${it.groupValues[2]}" }.distinct()
            .filter { "thermal_${it}_fp16.param" in names && "thermal_${it}_fp16.bin" in names }
            .sorted()
    }

    /** What [install] put where: the package's model size, its dir and input sizes. */
    data class Installed(val tier: SrTier, val dir: File, val sizes: List<String>)

    /**
     * Install a model package — a zip of `thermal_<w>x<h>_fp16.param/.bin` pairs — into
     * the dir [dirFor] gives its [SrTier] (read from the models' width, all sizes in a
     * package alike), staged next to it, replacing whatever that tier had imported
     * before — or, with [merge], only the sizes the package carries (a downloaded model).
     * Folders inside the zip are ignored (entries are matched by file name only, so
     * nothing lands outside the dir), and nothing is replaced unless every size in the
     * package has both files and a real ncnn .param. Throws with a readable message.
     * Blocking I/O — call off the main thread.
     */
    fun install(input: InputStream, merge: Boolean = false, dirFor: (SrTier) -> File): Installed {
        val root = dirFor(SrTier.FULL).parentFile
        val staging = File(root, "model.import").apply { deleteRecursively(); mkdirs() }
        try {
            var total = 0L
            val buf = ByteArray(1 shl 16)
            ZipInputStream(input.buffered()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = e.name.substringAfterLast('/').substringAfterLast('\\')
                    if (e.isDirectory || !MODEL_FILE.matches(name)) continue
                    File(staging, name).outputStream().use { out ->
                        while (true) {
                            val n = zip.read(buf)
                            if (n < 0) break
                            total += n
                            require(total <= PACKAGE_MAX_BYTES) { "package is larger than 64 MB" }
                            out.write(buf, 0, n)
                        }
                    }
                }
            }
            val files = staging.list()?.toSet().orEmpty()
            val sizes = files.mapNotNull { MODEL_FILE.matchEntire(it) }
                .map { "${it.groupValues[1]}x${it.groupValues[2]}" }.distinct().sorted()
            require(sizes.isNotEmpty()) { "no thermal_<w>x<h>_fp16.param/.bin in the package" }
            val tiers = mutableSetOf<SrTier>()
            for (sz in sizes) {
                val p = File(staging, "thermal_${sz}_fp16.param")
                require(p.isFile && File(staging, "thermal_${sz}_fp16.bin").isFile) {
                    "thermal_$sz: the .param and the .bin must both be in the package"
                }
                require(p.bufferedReader().use { it.readLine()?.trim() } == NCNN_PARAM_MAGIC) {
                    "thermal_${sz}_fp16.param is not an ncnn model"
                }
                tiers += SrTier.of(ncnnParamFeat(p.readText()))
            }
            require(tiers.size == 1) { "the package mixes model sizes (${tiers.joinToString()})" }
            val tier = tiers.single()
            val dir = dirFor(tier)
            if (merge && dir.isDirectory) {
                for (f in staging.listFiles().orEmpty()) {
                    val dst = File(dir, f.name)
                    dst.delete()
                    check(f.renameTo(dst)) { "could not install into $dir" }
                }
            } else {
                dir.deleteRecursively()
                check(staging.renameTo(dir)) { "could not install into $dir" }
            }
            return Installed(tier, dir, sizes)
        } finally {
            staging.deleteRecursively()          // no-op after a successful rename
        }
    }
}
