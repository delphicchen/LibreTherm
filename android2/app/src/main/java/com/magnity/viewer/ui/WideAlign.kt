package com.magnity.viewer.ui

import com.magnity.viewer.ui.ViewerViewModel.Prepared
import com.magnity.viewer.ui.ViewerViewModel.AlignJob
import com.magnity.viewer.ui.ViewerViewModel.Guided
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_ACQ_CROSS
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_ACQ_STEP
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_C0_MAX
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_C1_MAX
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_CALM
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_CONF_ACQ
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_CONF_HI
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_CONF_LO
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_DECAY
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_ERR_HI
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_ERR_LO
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_GAIN
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_IDLE
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_IDLE_MS
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_LOST
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_OFF_GAIN
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_SCAN
import com.magnity.viewer.ui.ViewerViewModel.Companion.ALIGN_WIDE_INVZ
import com.magnity.viewer.ui.ViewerViewModel.Companion.IMG_MAX_INVZ
import com.magnity.viewer.ui.ViewerViewModel.Companion.STAGE_EMA
import com.magnity.viewer.ui.ViewerViewModel.Companion.TAG
import android.app.Application
import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.magnity.viewer.R
import com.magnity.viewer.pipeline.Fusion
import com.magnity.viewer.pipeline.FusionTurn
import com.magnity.viewer.pipeline.NcnnAlignNet
import com.magnity.viewer.pipeline.LiteRtAlign
import com.magnity.viewer.pipeline.NpuIo
import com.magnity.viewer.pipeline.LiteRtSrProbe
import com.magnity.viewer.pipeline.NcnnGuidedSr
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/* ViewerViewModel, part: wide search's AI 對齊 (alignment net, image ranging) and AI
 * colouring (guided SR), both on the render thread with their nets on their own threads
 * (PLAN_WIDE_COLORIZE.md, C3). The state lives in ViewerViewModel. */

/** The parallax line's unit normal, (−ky, kx)/|k|; zero without a line. */
private fun ViewerViewModel.alignNormal(): Pair<Float, Float> {
    val f = calibFit
    val kk = f.kx * f.kx + f.ky * f.ky
    if (!f.usable || kk <= 1e-6f) return 0f to 0f
    val l = kotlin.math.sqrt(kk)
    return -f.ky / l to f.kx / l
}

private fun ViewerViewModel.alignHasLine() =
    calibFit.usable && calibFit.kx * calibFit.kx + calibFit.ky * calibFit.ky > 1e-6f

/** The AI 對齊 correction added to the calibration's registration at [invZ]. */
internal fun ViewerViewModel.alignOffXAt(invZ: Float) = alignOffX + alignNormal().first * (alignC0 + alignC1 * invZ)

internal fun ViewerViewModel.alignOffYAt(invZ: Float) = alignOffY + alignNormal().second * (alignC0 + alignC1 * invZ)

/** Drawer → AI speed test: the render thread runs it before its next frame, so nothing
 *  else is on the GPU meanwhile (the picture stops for those seconds). */
fun ViewerViewModel.requestGuidedBench() {
    guidedBenchReq = true
    notice = str(R.string.n_guided_bench_running)
}

/** Render thread. Also saved into the fusion dump folder, so "share" sends it along. */
internal fun ViewerViewModel.runGuidedBench() {
    runCatching { guided?.close() }                 // its GPU memory; reopened next frame
    guided = null; guidedSize = 0 to 0
    val ctx = getApplication<Application>()
    val dir = java.io.File(ctx.getExternalFilesDir(null), "fusion_dump")
    val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US)
        .format(java.util.Date())
    val guidedText = try {
        NcnnGuidedSr.bench(ctx)
    } catch (e: Throwable) {
        Log.e(TAG, "AI speed test failed", e)
        "failed: ${e.message}"
    }
    // Thermal SR on the NPU (PLAN_NPU_SR.md stage 0): each line is written out at once —
    // should the vendor's NPU library take the app down, the file keeps the last step
    val npu = StringBuilder()
    val npuFile = runCatching { dir.mkdirs(); java.io.File(dir, "bench_npu_$stamp.txt") }.getOrNull()
    try {
        LiteRtSrProbe.run(ctx) { line ->
            Log.i(TAG, "NPU probe: $line")
            npu.append(line).append('\n')
            runCatching { npuFile?.appendText(line + "\n") }
        }
    } catch (e: Throwable) {
        Log.e(TAG, "NPU probe failed", e)
        npu.append("NPU probe failed: ${e.message}\n")
    }
    val text = guidedText + "\n" + npu.toString().trimEnd()
    guidedBenchText = text
    notice = str(R.string.n_guided_bench_done)
    viewModelScope.launch(Dispatchers.IO) {
        runCatching {
            dir.mkdirs()
            java.io.File(dir, "bench_$stamp.txt").writeText(text)
        }
    }
}

/**
 * AI 對齊 + image ranging (approach A): runs the net on the thermal frame and a visible
 * search window around where the overlay is drawn now, turns what is still off into
 * registration units and splits it: along the calibration's parallax line it moves
 * [imgInvZ] (the distance), across it [alignC0] + [alignC1]·(1/Z); gain by confidence.
 * Without a lock it takes two looks in turn: a wide one (the same net on a window twice as
 * far out, the whole parallax line at once) that points at a distance, and the usual one
 * there, which decides. The existing render() / Thermal SR / frame interp are unaffected.
 *
 * Render thread. The net runs on [alignExec], beside this frame's upscaler: [alignCollect]
 * takes its answer before the frame is composed, or the next frame does if it is not in yet.
 * Each crop is placed with the state the last answer left, so every answer is measured
 * against what the loop drew, as when it ran inline.
 */
internal fun ViewerViewModel.alignRender(p: Prepared) {
    if (alignFailed) return
    alignInFlight?.let { it.frames++ }
    if (!alignCollect()) return                              // still running
    // no line to search along (one calibrated distance), or the sliders in use: no wide looks
    val searching = !alignLock && !fusionAligning && alignHasLine()
    val now = System.nanoTime()
    if (searching && alignLow >= ALIGN_IDLE && now - alignLookNs < ALIGN_IDLE_MS * 1_000_000L) return
    val fr = rgbCamera.nearest(p.t0 - wideAiLagMs * 1_000_000L) ?: return
    alignLookNs = now
    val j = alignJobs[alignNextJob]
    j.wide = searching && alignProbe == null
    // closed loop: the crop sits where the overlay is drawn (image distance + off-line
    // offset), so the net measures what is still off — near zero, where it is sharpest.
    // Without a lock it sits where the wide look pointed; never nearer than IMG_MAX_INVZ —
    // a focus reading of ~10 cm put it off the frame (test9)
    val invZ = (if (j.wide) ALIGN_WIDE_INVZ else alignProbe.takeIf { searching } ?: currentInvZ())
        .coerceIn(0f, IMG_MAX_INVZ)
    val reg = registration(invZ).let { it.copy(dx = it.dx + alignOffXAt(invZ), dy = it.dy + alignOffYAt(invZ)) }
    val rot = fusionRotation
    val lw = fr.width; val lh = fr.height
    val uw = if (rot == 90 || rot == 270) lh else lw
    val uh = if (rot == 90 || rot == 270) lw else lh
    val z = reg.zoom.coerceAtLeast(0.05f)
    // the net is landscape: a portrait frame goes in transposed (net x = upright y)
    val tr = p.oh > p.ow
    // its visible input is a search window: the footprint grown by the net's margins
    val vw = if (j.wide) NcnnAlignNet.WIDE_W else NcnnAlignNet.V_W
    val vh = if (j.wide) NcnnAlignNet.WIDE_H else NcnnAlignNet.V_H
    val mnx = if (j.wide) NcnnAlignNet.WIDE_MARGIN_X else NcnnAlignNet.MARGIN_X
    val mny = if (j.wide) NcnnAlignNet.WIDE_MARGIN_Y else NcnnAlignNet.MARGIN_Y
    val mx = if (tr) mny else mnx; val my = if (tr) mnx else mny
    val cropW = uw / z * (1 + 2 * mx); val cropH = uh / z * (1 + 2 * my)
    val cropL = (0.5f + reg.dx) * uw - cropW / 2; val cropT = (0.5f + reg.dy) * uh - cropH / 2
    val range = (p.hi - p.lo).coerceAtLeast(0.01f)
    // each net axis's sub-samples → its part of the source index (transposed: net x
    // runs along upright y)
    val ow = p.ow; val oh = p.oh
    fun tCol(f: Float) = (f * ow).toInt().coerceIn(0, ow - 1)
    fun tRow(f: Float) = (f * oh).toInt().coerceIn(0, oh - 1) * ow
    val tXs = axisParts(NcnnAlignNet.T_W) { if (tr) tRow(it) else tCol(it) }
    val tYs = axisParts(NcnnAlignNet.T_H) { if (tr) tCol(it) else tRow(it) }
    NpuIo.boxField(p.shown, p.lo, range, tXs, tYs, NcnnAlignNet.T_W, NcnnAlignNet.T_H, j.t)
    // upright (ux, uy) → sensor index: rowPart(uy) + colPart(ux), as uprightLuma
    fun vCol(f: Float) = FusionTurn.colPart((cropL + f * cropW).toInt().coerceIn(0, uw - 1), rot, lw, lh)
    fun vRow(f: Float) = FusionTurn.rowPart((cropT + f * cropH).toInt().coerceIn(0, uh - 1), rot, lw, lh)
    val vXs = axisParts(vw) { if (tr) vRow(it) else vCol(it) }
    val vYs = axisParts(vh) { if (tr) vCol(it) else vRow(it) }
    NpuIo.boxLuma(fr.data, vXs, vYs, vw, vh, j.visible)
    j.invZ = invZ; j.z = z; j.tr = tr; j.gen = alignGen; j.frames = 0; j.ok = false
    alignNextJob = 1 - alignNextJob
    alignInFlight = j
    try {
        alignExec.execute { alignRun(j) }
    } catch (_: java.util.concurrent.RejectedExecutionException) {
        alignInFlight = null                                 // closing
    }
    alignWideOnNpu()
}

/** Render thread: take the answer of the run in flight, if it is in. False = still running. */
internal fun ViewerViewModel.alignCollect(): Boolean {
    val j = alignInFlight ?: return true
    if (!alignDone.compareAndSet(j, null)) return false
    alignInFlight = null
    if (j.gen == alignGen && j.ok) { alignLast = j; alignApply(j) }
    return true
}

/** Render thread: get the wide look onto the NPU too, once the usual window runs there and
 *  the loop has nothing to do (the picture sits still, or nothing matches). */
private fun ViewerViewModel.alignWideOnNpu() {
    if (alignWideTried || !alignOnNpu || (alignCalm < ALIGN_CALM && alignLow < ALIGN_IDLE)) return
    alignWideTried = true
    runCatching {
        alignExec.execute {
            val ctx = getApplication<Application>()
            val net = alignNet ?: return@execute
            alignNpuWide = (if (npuInt8) alignNpuCheck(ctx, net, true, wide = true) else null)
                ?: alignNpuCheck(ctx, net, false, wide = true)
        }
    }
}

/** Align thread: run the net on [j] and hand it back through [alignDone]. */
private fun ViewerViewModel.alignRun(j: AlignJob) {
    try {
        val ctx = getApplication<Application>()
        val net = alignNet ?: NcnnAlignNet.open(ctx)?.also { alignNet = it }
        if (net == null) { alignFailed = true; return }
        j.npu = false
        if (j.wide) {                    // another input size: a model of its own
            alignNpuWide?.let { npu ->
                val r = runCatching { npu.run(j.t, j.vWide) }.onFailure { Log.e(TAG, "align NPU (wide) failed", it) }.getOrNull()
                if (r != null) { r.copyInto(j.out); j.ok = true; j.npu = true; j.ms = npu.lastMs(); return }
                npu.close(); alignNpuWide = null
            }
            net.run(j.t, j.vWide, wide = true)?.let { it.copyInto(j.out); j.ok = true }
            j.ms = net.lastMs()
            return
        }
        if (!alignNpuTried) {
            alignNpuTried = true
            alignNpu = (if (npuInt8) alignNpuCheck(ctx, net, true) else null) ?: alignNpuCheck(ctx, net, false)
        }
        alignNpu?.let { npu ->
            val r = runCatching { npu.run(j.t, j.v) }.onFailure { Log.e(TAG, "align NPU failed", it) }.getOrNull()
            if (r != null) { r.copyInto(j.out); j.ok = true; j.npu = true; j.ms = npu.lastMs(); return }
            // a failure in use: ncnn from now on (this answer too)
            LiteRtAlign.verdict = "dropped — failed while in use; ncnn since"
            npu.close(); alignNpu = null; alignOnNpu = false
        }
        val r = net.run(j.t, j.v)
        if (r != null) { r.copyInto(j.out); j.ok = true }
        j.ms = net.lastMs()
    } catch (e: Throwable) {
        Log.e(TAG, "align net failed", e)
    } finally {
        alignDone.set(j)
    }
}

/** Align thread: the NPU encoders when this phone has them and they agree with ncnn
 *  ([LiteRtAlign.compare]: same answer, faster), else null; the verdict goes to the AI
 *  speed test. Compiling and the check take about a second, once per process. */
private fun ViewerViewModel.alignNpuCheck(ctx: Context, net: NcnnAlignNet, int8: Boolean, wide: Boolean = false): LiteRtAlign? {
    var why = ""
    val npu = LiteRtAlign.open(ctx, int8, wide) { why = it } ?: run {
        if (!wide) LiteRtAlign.verdict = "not used — $why"; return null
    }
    var note = ""
    val refused = runCatching { LiteRtAlign.compare(npu, net) { note = it } }.getOrElse { "check failed: ${it.message}" }
    if (refused != null) {
        npu.close()
        if (!wide) LiteRtAlign.verdict = "not used — $refused ($note)"
        Log.w(TAG, "align${if (wide) " (wide)" else ""} on the NPU: $refused ($note)")
        return null
    }
    if (wide) LiteRtAlign.verdict += "; wide look: $note"
    else LiteRtAlign.verdict = "in use${if (int8) " (int8)" else ""} — $note"
    Log.i(TAG, "align${if (wide) " (wide)" else ""} on the NPU${if (int8) " (int8)" else ""}: $note")
    if (!wide) alignOnNpu = true
    return npu
}

/** Render thread: one answer of the net into the image distance and the offset. */
private fun ViewerViewModel.alignApply(j: AlignJob) {
    val pred = j.out
    // a non-finite answer would stick in the EMA and blank the whole wide view: skip it
    if (!pred[0].isFinite() || !pred[1].isFinite()) { alignBad++; return }
    val invZ = j.invZ; val z = j.z; val tr = j.tr
    // net: where thermal content sits from the footprint, in footprint fractions of its
    // own axes; the footprint is 1/zoom of the visible frame → registration moves pred / zoom
    val lim = if (j.wide) 0.8f else 0.4f
    val px = (if (tr) pred[1] else pred[0]).coerceIn(-lim, lim) / z
    val py = (if (tr) pred[0] else pred[1]).coerceIn(-lim, lim) / z
    val c = pred[2]
    alignPred[0] = px; alignPred[1] = py; alignTransposed = tr; alignConf = c
    if (fusionAligning) return                     // the sliders rule while aligning
    // no lock yet: the wide look only points at a distance, the usual window there decides
    if (!alignLock && alignHasLine()) {
        val f = calibFit
        val (nx, ny) = alignNormal()
        val du = (px * f.kx + py * f.ky) / (f.kx * f.kx + f.ky * f.ky)
        val near = abs(px * nx + py * ny) <= ALIGN_ACQ_CROSS
        if (j.wide) {
            alignMissed()
            if (near) alignProbe = (invZ + du).coerceIn(0f, IMG_MAX_INVZ)
            return
        }
        alignProbe = null
        if (c < ALIGN_CONF_ACQ || !near || abs(du) > ALIGN_ACQ_STEP) { alignMissed(); return }
        alignLow = 0; alignLock = true
        imgInvZ = (invZ + du).coerceIn(0f, IMG_MAX_INVZ)
        return
    }
    // nothing matched: hold what is drawn; long enough → the distance source's again. A
    // lock is kept down to ALIGN_CONF_LO; while nothing matches the cross-line correction fades
    if (c < (if (alignLock) ALIGN_CONF_LO else ALIGN_CONF_ACQ)) {
        alignMissed()
        if (alignLow >= ALIGN_SCAN) alignLock = false
        return
    }
    alignLow = 0; alignProbe = null; alignLock = true
    val sure = ((c - ALIGN_CONF_LO) / (ALIGN_CONF_HI - ALIGN_CONF_LO)).coerceIn(0f, 1f)
    val f = calibFit
    val kk = f.kx * f.kx + f.ky * f.ky
    if (f.usable && kk > 1e-6f) {
        // parallax is linear in 1/Z along (kx, ky): that part of the residual is distance
        val du = (px * f.kx + py * f.ky) / kk
        alignCalm = if (abs(du) * kotlin.math.sqrt(kk) * z < ALIGN_ERR_LO) alignCalm + 1 else 0
        val g = sure * alignGain(abs(du) * kotlin.math.sqrt(kk) * z)
        imgInvZ = (invZ + g * du).coerceIn(0f, IMG_MAX_INVZ)
        // across it: calibration error, c0 + c1·(1/Z) along the normal — NLMS on [1, 1/Z],
        // so close up (large 1/Z) mostly the slope learns, far off the constant
        val (nx, ny) = alignNormal()
        val e = px * nx + py * ny
        val go = sure * ALIGN_OFF_GAIN
        val w = 1f + invZ * invZ
        alignC0 = (alignC0 + go * e / w).coerceIn(-ALIGN_C0_MAX, ALIGN_C0_MAX)
        alignC1 = (alignC1 + go * e * invZ / w).coerceIn(-ALIGN_C1_MAX, ALIGN_C1_MAX)
    } else {
        // a single calibrated distance: no parallax line, a plain 2-D correction
        val g = sure * alignGain(kotlin.math.sqrt(px * px + py * py) * z)
        alignOffX = (alignOffX + g * px).coerceIn(-lim / z, lim / z)
        alignOffY = (alignOffY + g * py).coerceIn(-lim / z, lim / z)
    }
}

/** Loop gain for an error of [err] (thermal-frame fraction): [ALIGN_GAIN] … 1. */
private fun alignGain(err: Float): Float {
    val t = ((err - ALIGN_ERR_LO) / (ALIGN_ERR_HI - ALIGN_ERR_LO)).coerceIn(0f, 1f)
    return ALIGN_GAIN + (1f - ALIGN_GAIN) * t * t * (3f - 2f * t)
}

/** Render thread: an answer that matched nothing (or a wide look, which does not decide). */
private fun ViewerViewModel.alignMissed() {
    if (++alignLow >= ALIGN_LOST) imgInvZ = null
    alignC0 *= ALIGN_DECAY; alignC1 *= ALIGN_DECAY
    alignOffX *= ALIGN_DECAY; alignOffY *= ALIGN_DECAY
}

/** AI 對齊 in wide search: the net's distance replaces the distance source once locked. */
internal fun ViewerViewModel.imageRanging() =
    fusionOn && wideAiAlign && !wideAi && fusionMode == Fusion.Mode.SEARCH

/** One net axis of n cells, 4 point samples each at (k + 0.5) / 4n: [part] of the
 *  source index there. */
private inline fun ViewerViewModel.axisParts(n: Int, part: (Float) -> Int) = IntArray(n * 4) { part((it + 0.5f) / (n * 4)) }

/**
 * AI colouring of this frame: the thermal field and the visible frame over the
 * footprint the registration predicts (the same rect [Fusion.composeWide] draws the
 * inset into) → the thermal image at 4× in that rect, lined up with the visible. Null
 * when it cannot run; the caller then draws the plain way.
 */
internal fun ViewerViewModel.guidedRender(p: Prepared): Guided? {
    val size = p.ow to p.oh
    if (guidedSkip == size) return null
    // the visible frame of the moment this thermal frame was taken: it reached prepare()
    // (p.t0) wideAiLagMs after that; the newest visible frame is later still
    val lagMs = wideAiLagMs
    val fr = rgbCamera.nearest(p.t0 - lagMs * 1_000_000L) ?: return null
    val invZ = currentInvZ()
    val reg = registration(invZ)
    val rot = fusionRotation
    val uw = if (rot == 90 || rot == 270) fr.height else fr.width
    val uh = if (rot == 90 || rot == 270) fr.width else fr.height
    val z = reg.zoom.coerceAtLeast(0.05f)
    // the thermal [0,1] square in upright visible pixels: centre (0.5+dx, 0.5+dy),
    // half-size 0.5/zoom of each axis — composeWide's rect
    val crop = floatArrayOf((0.5f + reg.dx - 0.5f / z) * uw, (0.5f + reg.dy - 0.5f / z) * uh,
                            uw / z, uh / z)
    // the network corrects parallax along its y (the cameras one above the other); the
    // calibration's parallax slope says when they sit side by side instead
    val f = calibFit
    val transpose = f.usable && abs(f.kx * uw) > abs(f.ky * uh)
    val nw = if (transpose) p.oh else p.ow
    val nh = if (transpose) p.ow else p.oh
    srRendered = false              // not Thermal SR: keep its speed guard out of this
    val wantGpu = wideAiGpu && !guidedCpu
    try {
        val g = guided?.takeIf { guidedSize == nw to nh && guidedGpu == wantGpu }
            ?: NcnnGuidedSr.open(getApplication<Application>(), nw, nh, wantGpu)?.also {
                runCatching { guided?.close() }
                guided = it; guidedSize = nw to nh; guidedGpu = wantGpu
                notice = str(R.string.n_guided_loaded, if (it.vulkan) "Vulkan" else if (it.int8) "CPU int8" else "CPU")
            }
        if (g == null) {
            guidedSkip = size
            notice = str(R.string.n_guided_missing, "${p.ow}×${p.oh}")
            return null
        }
        val keep = fusionDumpLeft > 0
        val r = g.render(p.shown, p.ow, p.oh, p.lo, p.hi, fr.data, fr.width, fr.height, rot,
                         crop, transpose, displayLut(), keep)
        noteGuidedTimings(g)
        renderPath = "AI colour ${r.img.w}×${r.img.h} · visible %+.0f ms".format((fr.tNs - p.t0) / 1e6)
        return Guided(r, fr, reg, invZ, crop, transpose, if (keep) g.kept(nw, nh) else null,
                      p.t0, lagMs)
    } catch (e: Throwable) {
        val gpu = guided?.vulkan == true
        runCatching { guided?.close() }
        guided = null; guidedSize = 0 to 0
        if (e is NcnnGuidedSr.NonFiniteException && gpu) {
            Log.w(TAG, "AI colouring: non-finite GPU output — CPU from now on")
            guidedCpu = true
            notice = str(R.string.n_guided_cpu)
        } else {
            Log.e(TAG, "AI colouring failed — plain wide view", e)
            guidedSkip = size
            notice = str(R.string.n_guided_failed, e.message ?: "")
        }
        return null
    }
}

private fun ViewerViewModel.noteGuidedTimings(g: NcnnGuidedSr) {
    val t = g.lastTimings()
    for (i in 0..2) srMs[i] += STAGE_EMA * (t[i] - srMs[i])
    srLabel = "AI colour ${if (g.vulkan) "Vulkan" else if (g.int8) "CPU int8" else "CPU"} · " +
        (if (g.fromFiles) "imported" else "built-in")
    srVulkan = g.vulkan
    srFrame = true
    showAccel(if (g.vulkan) "GPU" else "CPU")
}
