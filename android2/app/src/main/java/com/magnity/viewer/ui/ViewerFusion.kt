package com.magnity.viewer.ui

import com.magnity.viewer.ui.ViewerViewModel.Registration
import com.magnity.viewer.ui.ViewerViewModel.Guided
import com.magnity.viewer.ui.ViewerViewModel.Companion.EDGE_IIR_KEEP
import com.magnity.viewer.ui.ViewerViewModel.Companion.EDGE_ROI_MARGIN
import com.magnity.viewer.ui.ViewerViewModel.Companion.FUSION_DUMP_FRAMES
import com.magnity.viewer.ui.ViewerViewModel.Companion.TAG
import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.magnity.viewer.R
import com.magnity.viewer.camera.RgbCamera
import com.magnity.viewer.pipeline.ArgbImage
import com.magnity.viewer.pipeline.Fusion
import com.magnity.viewer.pipeline.FusionCalibration
import com.magnity.viewer.pipeline.FusionHd
import com.magnity.viewer.pipeline.NcnnAlignNet
import com.magnity.viewer.usb.MagDeviceWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/* ViewerViewModel, part: the fused frame (fuse, edges, autofocus boxes) and the fusion
 * debug dump (PLAN_TRIANGULATION.md, B1). The state lives in ViewerViewModel. */

fun ViewerViewModel.requestFusionDump() {
    if (fusionDumpLeft == 0) fusionDumpLeft = FUSION_DUMP_FRAMES
    // MAG160: also the SDK's own .ddt of this frame + its temperatures (PLAN_MAG160_WRAPPER.md 1b)
    (sdk as? MagDeviceWrapper)?.let { mag ->
        val dir = java.io.File(getApplication<Application>().getExternalFilesDir(null), "fusion_dump")
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS", java.util.Locale.US).format(java.util.Date())
        viewModelScope.launch(Dispatchers.IO) {
            val ok = runCatching { mag.dumpDdt(dir, stamp) }.getOrDefault(false)
            withContext(Dispatchers.Main) { notice = if (ok) "MAG160 DDT: mag_$stamp" else "MAG160 DDT failed" }
        }
    }
}

/**
 * Processing thread: the raw oriented thermal field (°C), the same field after the
 * temporal/spatial denoisers, the visible frame of the same fuse() turned upright by
 * the mounting rotation, and the registration in effect, as
 * `<files>/fusion_dump/fd_<burst time>_<k>.{f32,dn.f32,u8,json}` for offline matching,
 * and the frame as shown ([shown], `.png`). With AI colouring ([gd]) also the network's
 * own inputs and outputs, in its geometry: `.ai_t.f32` (thermal, 0..1), `.ai_v.u8`
 * (visible crop), `.ai_out.u8` (field), `.ai_cov.u8` (coverage) — enough to rerun the
 * PyTorch model on exactly what the phone's ran on.
 */
internal fun ViewerViewModel.dumpFusion(raw: FloatArray, dn: FloatArray, ow: Int, oh: Int, lo: Float, hi: Float,
                       gd: Guided?, shown: ArgbImage?) {
    val (fr, reg, invZ) = lastFuse ?: return
    val k = FUSION_DUMP_FRAMES - fusionDumpLeft
    if (k == 0) fusionDumpStamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS", java.util.Locale.US).format(java.util.Date())
    val last = --fusionDumpLeft == 0
    val rot = fusionRotation
    val (vis, uw, uh) = uprightLuma(fr, rot)
    val therm = raw.copyOf()
    val thermDn = dn.copyOf()
    // the shown pixels live in a buffer the next frame reuses
    val png = shown?.let { Triple(it.px.copyOf(), it.w, it.h) }
    val kept = gd?.kept
    val ai = if (gd == null) "" else {
        val nw = if (gd.transpose) oh else ow
        val nh = if (gd.transpose) ow else oh
        val g = guided
        ",\"ai\":{\"net_w\":$nw,\"net_h\":$nh,\"transpose\":${gd.transpose}," +
            "\"crop\":[${gd.crop.joinToString(",")}],\"lo\":$lo,\"hi\":$hi," +
            "\"vulkan\":${g?.vulkan},\"int8\":${g?.int8},\"imported\":${g?.fromFiles},\"kept\":${kept != null}," +
            "\"ms\":[${g?.lastTimings()?.joinToString(",")}]," +
            "\"t_thermal_ns\":${gd.tThermal},\"t_visible_ns\":${gd.fr.tNs}," +
            "\"t_latest_ns\":${rgbCamera.latest()?.tNs},\"lag_ms\":${gd.lagMs}}"
    }
    // alignment-only mode: the net's own inputs (net geometry) and its correction
    // (the last answer's job: the one in flight is the other)
    val aj = if (gd == null && wideAiAlign) alignLast else null
    val alIn = aj?.let { it.t.copyOf() to it.visible.copyOf() }
    val al = if (aj == null) "" else
        ",\"align\":{\"pred\":[${alignPred[0]},${alignPred[1]}],\"off\":[${alignOffXAt(aj.invZ)},${alignOffYAt(aj.invZ)}]," +
            "\"c0\":$alignC0,\"c1\":$alignC1,\"lock\":$alignLock,\"npu\":$alignOnNpu," +
            "\"conf\":$alignConf,\"img_invz\":${imgInvZ},\"src_invz\":${sourceInvZ()},\"job_invz\":${aj.invZ}," +
            "\"transpose\":$alignTransposed,\"bad\":$alignBad,\"v_size\":[${if (aj.wide) NcnnAlignNet.WIDE_W else NcnnAlignNet.V_W},${if (aj.wide) NcnnAlignNet.WIDE_H else NcnnAlignNet.V_H}]," +
            "\"ms\":${aj.ms},\"frames\":${aj.frames}}"
    val meta = "{\"thermal_w\":$ow,\"thermal_h\":$oh,\"visible_w\":$uw,\"visible_h\":$uh," +
        "\"fusion_rotation\":$rot,\"thermal_rotation\":$rotation,\"thermal_mirror\":$mirror," +
        "\"zoom\":${reg.zoom},\"dx\":${reg.dx},\"dy\":${reg.dy},\"invZ\":$invZ," +
        "\"distance_source\":\"${effectiveDistanceSource()}\",\"focus_diopters\":${rgbCamera.focusDiopters}," +
        "\"af_state\":${rgbCamera.afState}," +
        "\"calib\":${FusionCalibration.encodeSamples(calibSamples)}$ai$al}\n"
    val dir = java.io.File(getApplication<Application>().getExternalFilesDir(null), "fusion_dump")
    val stamp = "${fusionDumpStamp}_$k"
    fun f32(a: FloatArray) = java.nio.ByteBuffer.allocate(a.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        .also { bb -> a.forEach { bb.putFloat(it) } }.array()
    viewModelScope.launch(Dispatchers.IO) {
        runCatching {
            dir.mkdirs()
            java.io.File(dir, "fd_$stamp.f32").writeBytes(f32(therm))
            java.io.File(dir, "fd_$stamp.dn.f32").writeBytes(f32(thermDn))
            java.io.File(dir, "fd_$stamp.u8").writeBytes(vis)
            java.io.File(dir, "fd_$stamp.json").writeText(meta)
            if (kept != null) {
                java.io.File(dir, "fd_$stamp.ai_t.f32").writeBytes(f32(kept.t))
                java.io.File(dir, "fd_$stamp.ai_v.u8").writeBytes(kept.v)
                java.io.File(dir, "fd_$stamp.ai_out.u8").writeBytes(kept.field)
                java.io.File(dir, "fd_$stamp.ai_cov.u8").writeBytes(kept.cover)
            }
            alIn?.let { (t, v) ->
                java.io.File(dir, "fd_$stamp.al_t.f32").writeBytes(f32(t))
                java.io.File(dir, "fd_$stamp.al_v.f32").writeBytes(f32(v))
            }
            png?.let { (px, w, h) ->
                val bmp = android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
                java.io.File(dir, "fd_$stamp.png").outputStream().use {
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                bmp.recycle()
            }
        }.onFailure { Log.e(TAG, "fusion dump failed", it) }
        if (last) {
            fusionDumpCount++
            notice = str(R.string.n_fusion_dumped, fusionDumpCount)
        }
    }
}

/** Pack `<files>/fusion_dump` into one zip in the cache (`share/`, the FileProvider's
 *  root) for the share sheet; null when there is nothing to pack. */
suspend fun ViewerViewModel.zipFusionDumps(): java.io.File? = withContext(Dispatchers.IO) {
    val ctx = getApplication<Application>()
    val dir = java.io.File(ctx.getExternalFilesDir(null), "fusion_dump")
    val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
    if (files.isEmpty()) return@withContext null
    val out = java.io.File(ctx.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
    val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
    val zip = java.io.File(out, "fusion_dump_$stamp.zip")
    java.util.zip.ZipOutputStream(zip.outputStream().buffered()).use { zs ->
        for (f in files) {
            zs.putNextEntry(java.util.zip.ZipEntry("fusion_dump/${f.name}"))
            f.inputStream().use { it.copyTo(zs) }
            zs.closeEntry()
        }
    }
    zip
}

/** Delete every saved fusion dump (after sharing them). */
fun ViewerViewModel.clearFusionDumps() {
    val dir = java.io.File(getApplication<Application>().getExternalFilesDir(null), "fusion_dump")
    viewModelScope.launch(Dispatchers.IO) {
        val n = dir.listFiles()?.count { it.isFile && it.delete() } ?: 0
        notice = str(R.string.n_fusion_dumps_cleared, n)
    }
}

/** Visible luma turned upright by the mounting rotation [rot]: (pixels, width, height). */
internal fun ViewerViewModel.uprightLuma(fr: RgbCamera.LumaFrame, rot: Int): Triple<ByteArray, Int, Int> {
    val lw = fr.width; val lh = fr.height
    val uw = if (rot == 90 || rot == 270) lh else lw
    val uh = if (rot == 90 || rot == 270) lw else lh
    val out = ByteArray(uw * uh)
    for (uy in 0 until uh) for (ux in 0 until uw) {
        // same sensor index as Fusion's rowPart + colPart
        val i = when (rot) {
            90 -> uy + (lh - 1 - ux) * lw
            180 -> (lh - 1 - uy) * lw + (lw - 1 - ux)
            270 -> (lw - 1 - uy) + ux * lw
            else -> uy * lw + ux
        }
        out[uy * uw + ux] = fr.data[i]
    }
    return Triple(out, uw, uh)
}

/**
 * The visible camera's AF window in normalized coordinates of the composed frame.
 * Overlay modes map display → visible with n_vis = (n_disp − 0.5)/zoom + 0.5 + d, so
 * the lens centre comes back at 0.5 − d·zoom and the window's side scales with zoom;
 * wide search shows the visible frame through [win] ([Fusion.wideWindow]; the whole
 * frame at view 1, where the AF window sits dead centre at its true size).
 */
internal fun ViewerViewModel.afBox(reg: Registration, win: FloatArray?): android.graphics.RectF? {
    if (!fusionCrosshair) return null
    val frac = RgbCamera.AF_CENTER_FRAC
    val cx = if (win != null) (0.5f - win[0]) / win[2] else 0.5f - reg.dx * reg.zoom
    val cy = if (win != null) (0.5f - win[1]) / win[2] else 0.5f - reg.dy * reg.zoom
    val half = if (win != null) frac / 2f / win[2] else frac * reg.zoom / 2f
    return android.graphics.RectF(cx - half, cy - half, cx + half, cy + half)
}

/**
 * The HAL-reported AF regions ([RgbCamera.halAfRegions], sensor-normalized) in the
 * composed frame's coordinates, for comparing with [afBox]. Sensor → upright by the
 * mounting rotation (the same mapping as Fusion's row/col parts), then the overlay
 * projection n_disp = (n_vis − 0.5 − d)·zoom + 0.5; wide search is the upright frame
 * seen through [win].
 */
internal fun ViewerViewModel.afHalBoxes(reg: Registration, win: FloatArray?): List<android.graphics.RectF>? {
    if (!fusionCrosshair) return null
    val regions = rgbCamera.halAfRegions ?: return null
    fun up(sx: Float, sy: Float): Pair<Float, Float> = when (fusionRotation) {
        90 -> (1f - sy) to sx
        180 -> (1f - sx) to (1f - sy)
        270 -> sy to (1f - sx)
        else -> sx to sy
    }
    fun disp(n: Float, d: Float, w0: Float) =
        if (win != null) (n - w0) / win[2] else (n - 0.5f - d) * reg.zoom + 0.5f
    val wl = win?.get(0) ?: 0f; val wt = win?.get(1) ?: 0f
    return regions.map { r ->
        val (ax, ay) = up(r.left, r.top)
        val (bx, by) = up(r.right, r.bottom)
        android.graphics.RectF(disp(minOf(ax, bx), reg.dx, wl), disp(minOf(ay, by), reg.dy, wt),
                               disp(maxOf(ax, bx), reg.dx, wl), disp(maxOf(ay, by), reg.dy, wt))
    }
}

/**
 * Blend the visible camera into the display pixels (render thread). Overlay modes
 * draw into [img] in place; wide search returns the whole visible frame with the
 * thermal image inset, plus that inset's rect. Null = no visible frame yet, draw
 * thermal only. [gate] is the thermal-gradient gating field for EDGES
 * (see [com.magnity.viewer.pipeline.EdgeGate]); [t0] is when the thermal frame reached the app.
 */
internal fun ViewerViewModel.fuse(img: ArgbImage, gate: FloatArray?, gw: Int, gh: Int, t0: Long, gd: Guided? = null)
        : Pair<ArgbImage, android.graphics.RectF?>? {
    afBoxOut = null
    afHalBoxesOut = null
    wideSrcOut = null
    // AI colouring lined the thermal image up with one visible frame: draw that one. Else the
    // one taken when the thermal frame was, not the newest: a tenth of a second apart is what
    // slides the two against each other while the phone moves
    val fr = gd?.fr ?: rgbCamera.nearest(t0 - wideAiLagMs * 1_000_000L) ?: rgbCamera.latest() ?: return null
    rgbCamera.drawing(fr.id)
    val invZ = gd?.invZ ?: currentInvZ()
    // AI 對齊: the image distance is already in invZ; add the off-line offset
    val baseReg = gd?.reg ?: registration(invZ)
    val ranging = gd == null && imageRanging()
    val reg = if (ranging) baseReg.copy(dx = baseReg.dx + alignOffXAt(invZ), dy = baseReg.dy + alignOffYAt(invZ))
    else baseReg
    lastFuse = Triple(fr, reg, invZ)
    val wide = fusionMode == Fusion.Mode.SEARCH
    val view = wideView
    val win = if (wide) Fusion.wideWindow(reg.zoom, reg.dx, reg.dy, view) else null
    fusedWide = win?.let { floatArrayOf(reg.zoom, reg.dx, reg.dy, it[0], it[1], it[2]) }
    afBoxOut = afBox(reg, win)
    afHalBoxesOut = afHalBoxes(reg, win)
    fusionDistanceLabel = (if (invZ <= 1e-4f) "∞" else "≈" + distanceText(invZ)) +
        if (ranging && imgInvZ != null) " AI" else ""
    val w = img.w; val h = img.h
    if (wide) {
        val zmax = reg.zoom.coerceAtLeast(1f)
        if (zmax != wideViewMax) wideViewMax = zmax
        val cover = gd?.res?.cover
        val r = composeWide(fusionHd(), img.px, w, h, fr, fusionStrength, reg.zoom, reg.dx, reg.dy,
                            fusionRotation, view, wideBuf, cover)
        wideBuf = r.pixels
        // the parts, for frame interpolation's in-between frames: copies, as the thermal
        // picture and AI colouring's cover live in buffers the next frame reuses
        wideSrcOut = if (!wideInterpWanted()) null else {
            val px = generateSequence { widePxPool.poll() }.firstOrNull { it.size == w * h } ?: IntArray(w * h)
            System.arraycopy(img.px, 0, px, 0, w * h)
            WideSrc(px, w, h, cover?.copyOf(), fr, fusionStrength, reg.zoom, reg.dx, reg.dy,
                    fusionRotation, view)
        }
        return ArgbImage(r.pixels, r.width, r.height) to
            android.graphics.RectF(r.rectL, r.rectT, r.rectL + r.rectW, r.rectT + r.rectH)
    }
    val drawn = fusionHd()?.let { hd ->
        fr.withFull { p ->
            hd.overlay(p?.y, fr.data.takeIf { p == null }, p?.w ?: fr.width, p?.h ?: fr.height, fusionRotation, fr.id,
                       img, fusionMode == Fusion.Mode.EDGES, fusionStrength, reg.zoom, reg.dx, reg.dy, gate, gw, gh)
        }
    }
    if (drawn == true) return img to null
    val edge = if (fusionMode == Fusion.Mode.EDGES) edgesFor(fr, reg, w, h) else null
    Fusion.compose(img.px, w, h, fr.data, fr.width, fr.height, edge, gate, gw, gh,
                   fusionMode, fusionStrength,
                   reg.zoom, reg.dx, reg.dy, fusionRotation)
    return img to null
}

/** Wide search's picture: from the visible frame at its full size with [hd], else
 *  [Fusion.composeWide] ([reuse]: a buffer to draw into if it has the size). */
internal fun composeWide(hd: FusionHd?, thermal: IntArray?, tw: Int, th: Int, fr: RgbCamera.LumaFrame,
                         strength: Float, zoom: Float, dx: Float, dy: Float, rotation: Int, view: Float,
                         reuse: IntArray, cover: ByteArray?): Fusion.WideResult =
    hd?.let {
        fr.withFull { p ->
            it.wide(thermal, tw, th, p?.y, fr.data.takeIf { p == null }, p?.w ?: fr.width, p?.h ?: fr.height, fr.id,
                    strength, zoom, dx, dy, rotation, view, reuse, cover)
        }
    } ?: Fusion.composeWide(thermal ?: IntArray(tw * th), tw, th, fr.data, fr.width, fr.height,
                            strength, zoom, dx, dy, rotation, view, reuse, cover)

/**
 * The smoothed EDGES map, brought up to date for visible frame [fr] over the patch
 * this registration samples (plus a margin). Sobel runs once per visible frame, not
 * per thermal frame, and only again for the same frame if the patch moved outside
 * what was computed. Temporal IIR on the magnitude: Sobel flickers frame-to-frame on
 * noisy luma, the smoothed map is what compose() samples.
 */
private fun ViewerViewModel.edgesFor(fr: RgbCamera.LumaFrame, reg: Registration, dispW: Int, dispH: Int)
        : FloatArray {
    val sm = edgeSmooth?.takeIf { it.size == fr.data.size }
        ?: FloatArray(fr.data.size).also { edgeSmooth = it; edgeRoi = null }
    val want = Fusion.sampledRect(dispW, dispH, fr.width, fr.height,
                                  reg.zoom, reg.dx, reg.dy, fusionRotation) ?: return sm
    val have = edgeRoi
    val covered = have != null && have[0] <= want[0] && have[1] <= want[1] &&
                  have[2] >= want[2] && have[3] >= want[3]
    if (edgeCacheId != fr.id || !covered) {
        val m = EDGE_ROI_MARGIN
        val roi = intArrayOf((want[0] - m).coerceAtLeast(0), (want[1] - m).coerceAtLeast(0),
                             (want[2] + m).coerceAtMost(fr.width),
                             (want[3] + m).coerceAtMost(fr.height))
        Fusion.smoothEdges(fr.data, fr.width, fr.height, roi, have, sm, EDGE_IIR_KEEP)
        edgeRoi = roi
        edgeCacheId = fr.id
    }
    return sm
}
