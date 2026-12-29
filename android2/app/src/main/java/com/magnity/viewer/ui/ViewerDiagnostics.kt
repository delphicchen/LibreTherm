package com.magnity.viewer.ui

import com.magnity.viewer.ui.ViewerViewModel.Companion.STAGES
import com.magnity.viewer.ui.ViewerViewModel.Companion.ST_UP
import com.magnity.viewer.ui.ViewerViewModel.Companion.TAG
import android.app.Application
import android.content.Context
import android.hardware.usb.UsbManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.magnity.viewer.R
import com.magnity.viewer.usb.Hik4117Source
import com.magnity.viewer.usb.MagDeviceWrapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/* ViewerViewModel, part: diagnostics — the Debug overlay text, the HIK 4117 stream test and
 * the factory SDK smoke test. The state lives in ViewerViewModel. */

/** Debug overlay: the per-stage split in ms (in: convert+orient+stats · dn: denoise ·
 *  rng: display range + DDE · up: upscale+palette · fuse: visible fusion · bmp: the frame's
 *  Bitmap · rec: video/.mgt while recording), plus the Thermal SR breakdown when it
 *  produced this frame. */
internal fun ViewerViewModel.debugText(): String {
    val sb = StringBuilder()
    sb.append("%.1f fps · %.1f ms/frame · dropped %d\n".format(fps, totalMs, renderDropped))
    // what the bottom line no longer shows: camera, loop status, FPA
    sb.append("USB ${connectedUsb ?: "—"} · FPA ${lastFrame?.fpa}\n$status\n")
    STAGES.indices.forEach { i ->
        sb.append("%s %.1f".format(STAGES[i], stageMs[i]))
        // wide search's pixel loop: native once its first frame matched Kotlin's (FusionNative)
        if (i == 4 && fusionOn && fusionMode == com.magnity.viewer.pipeline.Fusion.Mode.SEARCH)
            sb.append(when (com.magnity.viewer.pipeline.FusionNative.state) { 1 -> " native"; -1 -> " Kotlin"; else -> "" })
        sb.append(if (i == 3) "\n" else if (i < STAGES.size - 1) " · " else "")
    }
    if (srFrame) {
        sb.append("\n").append(srLabel)
            .append("\nnet %.1f · pre %.1f · post %.1f ms".format(srMs[1], srMs[0], srMs[2]))
        if (hdPicture) lastFrame?.let { f ->
            sb.append("\nHD ${f.bitmap.width}×${f.bitmap.height}" + (if (hdSteps > 0) " −$hdSteps" else "") +
                (f.fused?.visible?.let { v -> " · visible " + v.withFull { p -> if (p != null) "${p.w}×${p.h}" else "${v.width}×${v.height}" } } ?: ""))
        }
        // engines that failed their check on this phone, and why (issue #93)
        com.magnity.viewer.pipeline.LiteRtSr.notUsed().forEach { sb.append("\n").append(it.take(90)) }
    }
    interpNote.takeIf { it.isNotEmpty() }?.let { sb.append("\n").append(it) }
    // AI 對齊: where its net runs, its time per answer, how sure the last one was
    if (wideAiAlign) alignLast?.let { j ->
        sb.append("\nalign ${if (j.wide) "wide " else ""}${if (j.npu) "NPU" else "CPU"} %.1f ms · +${j.frames} frame · conf %.2f${if (alignLock) " · lock" else ""}"
            .format(j.ms, alignConf))
    }
    sb.append("\n").append(systemLoad.text())
    perf.refreshHz = systemLoad.refreshHz            // "late" is against the rate shown now
    sb.append("\n").append(perf.text())
    // this app's GPU share, from its own GPU stage time × frame rate: there whatever the
    // phone lets an app read (Vulkan SR: the net time; Anime4K: the upscale stage)
    val gpuMs = when {
        srFrame && srVulkan -> srMs[1]
        renderPath.startsWith("Anime4K") -> stageMs[ST_UP]
        else -> null
    }
    gpuMs?.let { sb.append(" · app GPU ≈%.0f%%".format(minOf(100f, it * fps / 10f))) }
    srFrame = false
    // what the frame is made of: enough to tell a frozen or flat stream from a
    // display problem in a user's screenshot
    sb.append("\n$paletteName γ%.2f${if (autoGamma) " AUTO" else ""} · ${upscaler.name}".format(shownGamma) + " ×$upscale → $renderPath")
    lastFrame?.let {
        sb.append("\nT %.2f..%.2f °C · scale %.2f..%.2f · Δ %.3f °C"
            .format(it.tempMin, it.tempMax, it.scaleLoC, it.scaleHiC, frameDiffC))
    }
    sb.append("\nsrc frames=${sdk.frameCount}")
    sdk.diag()?.let { sb.append("\n").append(it) }
    return sb.toString()
}

/**
 * The 4117 diagnostic build's stream experiment ([Hik4117Source.runStreamTest], ~1 min).
 * The camera stays connected; its temperature snapshots pause meanwhile, and the
 * report in [sdkLog] fills in as the test goes.
 */
fun ViewerViewModel.runHik4117Test() {
    val src = sdk as? Hik4117Source ?: return
    if (sdkBusy || !connected) return
    sdkBusy = true
    viewModelScope.launch(Dispatchers.IO) {
        val ticker = launch { while (isActive) { sdkLog = src.report(); delay(500) } }
        try {
            src.runStreamTest()
        } catch (e: Throwable) {
            Log.e(TAG, "4117 stream test failed", e)
        } finally {
            ticker.cancel()
            sdkLog = src.report()
            sdkBusy = false
        }
    }
}

/** Thermal Master X3: ten seconds of its own pictures into Download/LibreTherm, first held still, then moved. */
fun ViewerViewModel.saveX3Pictures() {
    val src = sdk as? com.magnity.viewer.usb.X3Source ?: return
    if (sdkBusy || !connected) return
    sdkBusy = true
    viewModelScope.launch(Dispatchers.IO) {
        val cr = getApplication<Application>().contentResolver
        val name = "LibreTherm_X3_raw_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date()) + ".zip"
        val about = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/LibreTherm")
            put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
        }
        var uri: android.net.Uri? = null
        val hint = launch {
            notice = str(R.string.n_x3_raw_still)
            delay(X3_RAW_MS / 2)
            notice = str(R.string.n_x3_raw_move)
        }
        val frames = try {
            uri = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, about) ?: error("MediaStore insert failed")
            src.record(cr.openOutputStream(uri) ?: error("cannot write $name"), X3_RAW_MS)
        } catch (e: Throwable) {
            Log.e(TAG, "raw pictures failed", e)
            0
        }
        hint.cancel()
        uri?.let { u ->
            runCatching {
                if (frames > 0) cr.update(u, android.content.ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                else cr.delete(u, null, null)
            }
        }
        sdkLog = src.report()
        notice = if (frames > 0) str(R.string.n_x3_raw_saved, name) else str(R.string.n_rec_failed)
        sdkBusy = false
    }
}
private const val X3_RAW_MS = 10_000L

/** [sdkLog] plus the camera's live diagnostics — what the Copy report button copies. */
fun ViewerViewModel.reportText(): String =
    listOfNotNull(sdkLog, sdk.diagDump()?.takeIf { connected }).joinToString("\n")

// ---- factory SDK smoke test -----------------------------------------------

/**
 * One-shot check of the SDK path (`lib/arm64-v8a/libcoresdk.so`), kept deliberately
 * separate from the live stream: it tears the stream down, runs init → link →
 * prepare → stream → read, writes a transcript to [sdkLog], then closes its own
 * MagDevice so the normal 2 s poll can reconnect.
 */
fun ViewerViewModel.runSdkSmokeTest() {
    if (sdkBusy) return
    val ctx = getApplication<Application>()
    viewModelScope.launch(Dispatchers.IO) {
        sdkBusy = true
        val log = StringBuilder()
        fun say(line: String) {
            Log.i(TAG, "[sdk] $line")
            log.append(line).append('\n')
            sdkLog = log.toString()
        }

        val wrapper = MagDeviceWrapper()
        try {
            // The live path holds the device through `sdk`, and USB is exclusive.
            if (connected) {
                say("… disconnecting live stream first")
                disconnect()
                delay(1200)
            }
            val loadErr = MagDeviceWrapper.probeNativeLib()
            if (loadErr != null) {
                say("FAIL dlopen libcoresdk.so: ${loadErr.message}")
                return@launch
            }
            say("OK  libcoresdk.so loaded")

            val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
            val dev = usb.deviceList.values.firstOrNull { MagDeviceWrapper.isMagnity(it) }
            if (dev == null) { say("FAIL camera not present"); return@launch }
            if (!usb.hasPermission(dev)) {
                say("FAIL no USB permission — grant it once via Connect, then retry")
                return@launch
            }
            loop?.cancel()
            connected = false
            retryNotBefore = System.currentTimeMillis() + 60_000   // keep the poll off USB
            status = str(R.string.st_sdk_test)
            delay(750)

            wrapper.open(ctx) { p -> status = str(R.string.st_cali_download, p) }
            say("OK  link + prepare" +
                if (wrapper.caliDownloaded) " (calibration downloaded from the camera)" else "")
            say("    fpa=${wrapper.width}x${wrapper.height} " +
                "bmp=${wrapper.bmpWidth}x${wrapper.bmpHeight} fps=${wrapper.fps}")
            say("    name='${wrapper.cameraName}' type='${wrapper.cameraType}'")

            wrapper.start()
            val temp = wrapper.awaitTemperatureData(8000)
            if (temp == null) {
                say("FAIL no getTemperatureData within 8 s (frames=${wrapper.frameCount})")
                return@launch
            }
            say("OK  ${wrapper.frameCount} frames, ${temp.size} px")

            val cx = wrapper.width / 2
            val cy = wrapper.height / 2
            val centre = temp[cy * wrapper.width + cx]
            say("    centre[$cx,$cy] = $centre = %.2f°C".format(MagDeviceWrapper.degC(centre)))
            say("    frame min/max = ${temp.min()} / ${temp.max()} = %.2f / %.2f°C".format(
                MagDeviceWrapper.degC(temp.min()), MagDeviceWrapper.degC(temp.max())))
            wrapper.probe(cx, cy)?.let {
                say("    probe = $it = %.2f°C".format(MagDeviceWrapper.degC(it)))
            }
            wrapper.getFrameStats()?.let {
                say("    stats min/ave/max = %.2f / %.2f / %.2f°C  netd=${it.aveNETDt}".format(
                    MagDeviceWrapper.degC(it.minTemperature),
                    MagDeviceWrapper.degC(it.aveTemperature),
                    MagDeviceWrapper.degC(it.maxTemperature)))
            }
            wrapper.sensorTemp()?.let {
                say("    innerTemp = $it = %.2f°C".format(MagDeviceWrapper.degC(it)))
            }
            say("DONE — SDK path works")
        } catch (e: Throwable) {
            say("FAIL ${e.javaClass.simpleName}: ${e.message}")
            Log.e(TAG, "sdk smoke test failed", e)
        } finally {
            runCatching { wrapper.close() }
            retryNotBefore = System.currentTimeMillis() + 2000   // let the poll take over
            status = str(R.string.st_sdk_test_done)
            sdkBusy = false
        }
    }
}
