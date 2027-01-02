package com.magnity.viewer.ui

import com.magnity.viewer.ui.ViewerViewModel.Companion.ACTION_USB_PERMISSION
import com.magnity.viewer.ui.ViewerViewModel.Companion.AF_GAP_MS
import com.magnity.viewer.ui.ViewerViewModel.Companion.AF_GRID
import com.magnity.viewer.ui.ViewerViewModel.Companion.AF_MIN_SPAN_C
import com.magnity.viewer.ui.ViewerViewModel.Companion.AF_SCENE
import com.magnity.viewer.ui.ViewerViewModel.Companion.AF_SETTLE_MS
import com.magnity.viewer.ui.ViewerViewModel.Companion.AF_STILL
import com.magnity.viewer.ui.ViewerViewModel.Companion.AF_STILL_MS
import com.magnity.viewer.ui.ViewerViewModel.Companion.DEFAULT_FUSION_ZOOM
import com.magnity.viewer.ui.ViewerViewModel.Companion.FOCUS_STEP_MS
import com.magnity.viewer.ui.ViewerViewModel.Companion.GAIN_DOWN_SHARE
import com.magnity.viewer.ui.ViewerViewModel.Companion.GAIN_HOLD_MS
import com.magnity.viewer.ui.ViewerViewModel.Companion.GAIN_TRIGGER_MS
import com.magnity.viewer.ui.ViewerViewModel.Companion.GAIN_UP_SHARE
import com.magnity.viewer.ui.ViewerViewModel.Companion.TAG
import android.app.Application
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.magnity.viewer.R
import com.magnity.viewer.pipeline.FusionCalibration
import com.magnity.viewer.pipeline.TempUnit
import com.magnity.viewer.usb.Gain
import com.magnity.viewer.usb.Hik4117Source
import com.magnity.viewer.usb.MagDeviceWrapper
import com.magnity.viewer.usb.ThermalSources
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/* ViewerViewModel, part: connecting to a camera, its profile (USB ids, Tiny2C learning),
 * FFC / focus, recovery, and the gain modes (Tiny1C/1B, Tiny2C, MobIR). The state lives in
 * ViewerViewModel. */

fun ViewerViewModel.connect(device: UsbDevice, permissionGranted: Boolean) {
    if (!ThermalSources.isCandidate(device)) return
    if (!connecting.compareAndSet(false, true)) {
        Log.i(TAG, "connect already in progress — skipping")
        return
    }
    val ctx = getApplication<Application>()
    viewModelScope.launch(Dispatchers.IO) {
        try {
            status = str(R.string.st_opening)
            sdk = ThermalSources.forDevice(device, sdk)
            switchCameraProfile(sdk.kind)
            sdk.open(ctx) { p -> status = str(R.string.st_cali_download, p) }
            sdk.start()
            if (!sdk.setEmissivity(emissivity)) Log.w(TAG, "emissivity not applied on connect")
            if (sdk.hasFfcSchedule && ffcInterval >= 0 && !sdk.setFfcInterval(ffcInterval)) {
                Log.w(TAG, "auto FFC schedule not applied on connect")
            }
            initGain()
            tierForCamera()
            // after the gain: a Tiny1C in low gain on "default" gets it off (issue #66)
            val tnr = moduleTnrLevel()
            if (sdk.hasModuleTnr && tnr >= 0 && !sdk.setModuleTnr(tnr)) {
                Log.w(TAG, "module TNR not applied on connect")
            }
            loadFlatField()
            afAt = 0L
            canFocus = sdk.canFocus
            connected = true
            lastDevId = devKey(device)
            currentDevice = device
            connectedUsb = ThermalSources.idText(device) + " · " + when (sdk) {
                is MagDeviceWrapper -> "MAG160"
                is Hik4117Source, is com.magnity.viewer.usb.X3Source -> ThermalSources.label(device)
                is com.magnity.viewer.usb.MobirSource -> "MobIR"
                is com.magnity.viewer.usb.Tiny1Source -> if (sdk.kind == "tiny1b") "Tiny1B" else "Tiny1C"
                is com.magnity.viewer.usb.ThermalMasterSource ->
                    if (sdk.kind == "tm-p1") "Thermal Master P1" else "Thermal Master P3"
                is com.magnity.viewer.usb.SeekSource -> {
                    notice = str(R.string.n_seek_approx)
                    if (sdk.kind == "seek-pro") "Seek Compact PRO" else "Seek Compact"
                }
                else -> "Tiny2C"
            }
            sdk.report()?.let { sdkLog = it }
            status = str(R.string.st_connected, sdk.width, sdk.height)
            startSdkLoop()
            // test builds: the stream test runs by itself, the tester only sends the report
            if ((sdk as? Hik4117Source)?.autoTest == true) runHik4117Test()
        } catch (e: Throwable) {
            Log.e(TAG, "connect failed", e)
            status = str(R.string.st_connect_failed,
                         "${ThermalSources.idText(device)}: ${e.message ?: ""}")
            sdk.report()?.let { sdkLog = it }    // what it found before failing
            runCatching { sdk.close() }
            connected = false
            if (!ThermalSources.isKnown(device)) rejectedCandidate = devKey(device)
            // let the firmware settle before the next auto-attempt
            retryNotBefore = System.currentTimeMillis() + 5000
        } finally {
            connecting.set(false)
        }
        // the app went to the background while this was opening: close it as onAppVisible would
        if (connected && !appVisible && !recording) pauseForBackground()
    }
}

/**
 * The app went to the background. A MAG160 must have its data drained all the time or its
 * watchdog resets it (PROTOCOL.md), and the system freezes a background app a few seconds
 * later (HyperOS ~6 s, Android's cached-app freezer ~10 s): the camera dropped off USB and
 * came back, and that USB_DEVICE_ATTACHED made Android bring the app to the front by itself.
 * Its stream is stopped here (StopTransferImg: nothing left to drain) and started again on
 * return ([resumeFromBackground]); the link stays, so that is quick — a full re-link takes a
 * MAG160 ~4 s. The UVC cameras don't reset like this and stream on as before. Not while
 * recording: that goes on in the background (README) — until the system freezes the app.
 */
internal fun ViewerViewModel.pauseForBackground() {
    val s = sdk as? MagDeviceWrapper ?: return
    if (!connected || streamPaused) return
    Log.i(TAG, "background: stopping the MAG160 stream")
    streamPaused = true
    loop?.cancel()
    streamGen++                          // the render thread drops what it still holds
    viewModelScope.launch(camSerial) {
        loop?.cancel()                   // one that a quick return started meanwhile
        runCatching { s.stop() }
    }
    lastRealFrame = null                 // no in-between frame across the gap
    fps = 0f; fpsWindowStart = 0L; fpsWindowFrames = 0
    displayFps = 0f
    status = str(R.string.st_paused_background)
}

/** Back on screen: start the stream [pauseForBackground] stopped; if that fails, reconnect. */
internal fun ViewerViewModel.resumeFromBackground() {
    val s = sdk as? MagDeviceWrapper ?: return
    if (!streamPaused) return
    streamPaused = false
    viewModelScope.launch(camSerial) {   // after the stop: one thread, in order
        if (streamPaused || !connected || s !== sdk) return@launch    // left again, or gone
        if (runCatching { s.start() }.onFailure { Log.w(TAG, "stream restart failed — reconnecting", it) }
                .isFailure) { disconnect(); return@launch }            // the poll reconnects
        Log.i(TAG, "foreground: MAG160 stream restarted")
        status = str(R.string.st_connected, s.width, s.height)
        startSdkLoop()
    }
}

fun ViewerViewModel.disconnect() {
    loop?.cancel()
    streamPaused = false
    streamGen++                          // the render thread drops what it still holds
    stopRecording()
    // Hold the connect gate until close() finishes, or the 2 s poll can start a new
    // open() while the old link is still being torn down.
    val gated = connecting.compareAndSet(false, true)
    viewModelScope.launch(Dispatchers.IO) {
        try { runCatching { sdk.close() } } finally { if (gated) connecting.set(false) }
    }
    connected = false
    connectedUsb = null
    resetView()
    flatCapture = null
    flatCapturing = false
    gainSpans = emptyMap()
    fixedSpan = null
    ownEmissivity = null
    canFocus = false
    lastFrame = null
    lastRealFrame = null
    readFrame = null
    fps = 0f; fpsWindowStart = 0L; fpsWindowFrames = 0
    displayFps = 0f
    status = str(R.string.st_disconnected)
}

/** Drop the dead camera and let the 2 s poll reconnect (same devId retains USB
 *  permission, so no re-prompt). Used when the stream stalls without a clean
 *  re-enumeration — otherwise the loop would freeze on the last frame forever. */
internal fun ViewerViewModel.recover() {
    Log.w(TAG, "stream recover: close SDK, poll will reconnect")
    runCatching { sdk.close() }
    connected = false
    connectedUsb = null
    gainSpans = emptyMap()
    fixedSpan = null
    ownEmissivity = null
    canFocus = false
    // an unknown UVC device that never streamed is not a Tiny2C — don't loop on it
    currentDevice?.takeIf { !ThermalSources.isKnown(it) }?.let {
        rejectedCandidate = devKey(it)
        status = str(R.string.st_connect_failed, "${ThermalSources.idText(it)}: no frames")
    }
    retryNotBefore = System.currentTimeMillis() + 2000
}

/** A USB permission step that ended before [connect] (shown on the waiting screen). */
fun ViewerViewModel.reportUsb(message: String) {
    if (!connected) status = message
}

/** Manual connect: scan for the camera, reuse remembered permission or ask. */
fun ViewerViewModel.requestConnect() {
    val ctx = getApplication<Application>()
    val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
    // a UVC device under an unknown id may still be a Tiny2C — tried only from here
    val dev = usb.deviceList.values.firstOrNull { ThermalSources.isKnown(it) }
        ?: usb.deviceList.values.firstOrNull { ThermalSources.isCandidate(it) } ?: run {
        status = str(R.string.st_not_found)
        return
    }
    if (usb.hasPermission(dev)) {
        connect(dev, true)
    } else {
        status = str(R.string.st_requesting_usb)
        usb.requestPermission(
            dev,
            android.app.PendingIntent.getBroadcast(
                ctx, 0,
                Intent(ACTION_USB_PERMISSION).setPackage(ctx.packageName),
                android.app.PendingIntent.FLAG_MUTABLE,
            )
        )
    }
}

/** The SDK owns the shutter and its own NUC reference. */
fun ViewerViewModel.doFfc() {
    if (!connected || ffcBusy) return
    viewModelScope.launch(Dispatchers.IO) {
        ffcBusy = true
        try {
            val ok = sdk.triggerFfc()
            temporalFilter.requestReset()   // don't blend pre-FFC frames into the new NUC
            srHistoryReset = true           // nor feed them to a multi-frame upscaler
            status = str(if (ok) R.string.st_ffc_done else R.string.st_ffc_failed)
        } finally {
            ffcBusy = false
        }
    }
}

/** Open or close the module's shutter by hand (MobIR debug test, 2.15.8). */
fun ViewerViewModel.moduleShutter(open: Boolean) {
    if (!connected) return
    viewModelScope.launch(Dispatchers.IO) {
        val ok = sdk.shutter(open)
        status = str(R.string.st_shutter, (if (open) "open" else "close") + if (ok) " OK" else " failed")
    }
}

/** One autofocus pass on a camera with a focus motor ([canFocus]). */
fun ViewerViewModel.doAutoFocus() {
    if (!connected || !canFocus || afBusy) return
    afAt = android.os.SystemClock.elapsedRealtime()   // auto AF waits for the lens
    viewModelScope.launch(Dispatchers.IO) {
        afBusy = true
        try {
            val ok = sdk.autoFocus()
            temporalFilter.requestReset()   // don't blend the blurred frames into the sharp ones
            srHistoryReset = true
            status = str(if (ok) R.string.st_af_done else R.string.st_af_failed)
        } finally {
            afBusy = false
        }
    }
}

/** One manual focus step (volume keys): the coarse one — the fine one does not move a
 *  2S. At most one per [FOCUS_STEP_MS], so holding a key steps at a pace one can stop
 *  on instead of the key repeat's ~20/s, which ran past the focus. */
fun ViewerViewModel.focusStep(near: Boolean) {
    val now = android.os.SystemClock.elapsedRealtime()
    if (!volumeFocus || now - focusStepAt < FOCUS_STEP_MS) return
    if (!focusBusy.compareAndSet(false, true)) return
    focusStepAt = now
    // counts as a focus: auto AF leaves the hand-set one alone until the scene changes
    afAt = now
    viewModelScope.launch(Dispatchers.IO) {
        try {
            val ok = sdk.focusStep(near, fine = false)
            notice = str(if (!ok) R.string.n_focus_failed
                         else if (near) R.string.n_focus_near else R.string.n_focus_far)
        } finally {
            focusBusy.set(false)
        }
    }
}

/**
 * Auto AF, per frame on the stage A thread ([t]: the frame in °C, [w]×[h]). Focus once
 * the picture holds still for [AF_STILL_MS] after connecting, and again when it holds
 * still on a scene that differs from the one last focused on by [AF_SCENE] of its span
 * (the camera was pointed elsewhere) — not within [AF_GAP_MS] of the last AF. Each AF
 * gets [AF_SETTLE_MS] for the lens before the picture counts again.
 */
internal fun ViewerViewModel.autoFocusStep(t: FloatArray, w: Int, h: Int) {
    val now = android.os.SystemClock.elapsedRealtime()
    val b = afBlocks(t, w, h)
    val at = afAt
    if (afBusy || (at != 0L && now - at < AF_SETTLE_MS)) { afAnchor = null; return }
    if (at != 0L && afRefOf != at) { afRef = b; afRefOf = at; afAnchor = null; return }
    val ref = if (at == 0L) null else afRef
    val scale = maxOf(spreadOf(ref ?: b), AF_MIN_SPAN_C)
    val anchor = afAnchor
    if (anchor == null || meanAbsDiff(b, anchor) > AF_STILL * scale) {
        afAnchor = b; afStillSince = now; return
    }
    if (now - afStillSince < AF_STILL_MS) return
    val due = if (at == 0L) true
              else ref != null && now - at >= AF_GAP_MS && meanAbsDiff(b, ref) > AF_SCENE * scale
    if (due) { afAnchor = null; doAutoFocus() }
}

/** [t] ([w]×[h]) as [AF_GRID]×[AF_GRID] block means. */
internal fun ViewerViewModel.afBlocks(t: FloatArray, w: Int, h: Int): FloatArray {
    val g = AF_GRID
    val sum = FloatArray(g * g); val cnt = IntArray(g * g)
    for (y in 0 until h) {
        val row = y * w; val by = y * g / h * g
        for (x in 0 until w) { val k = by + x * g / w; sum[k] += t[row + x]; cnt[k]++ }
    }
    for (k in sum.indices) if (cnt[k] > 0) sum[k] /= cnt[k]
    return sum
}

private fun ViewerViewModel.spreadOf(a: FloatArray): Float = (a.maxOrNull() ?: 0f) - (a.minOrNull() ?: 0f)

private fun ViewerViewModel.meanAbsDiff(a: FloatArray, b: FloatArray): Float {
    var s = 0f
    for (i in a.indices) s += abs(a[i] - b[i])
    return s / a.size
}

/** Connect (IO thread): the Thermal SR size kept for this camera's frame size ([ViewerViewModel.largeFrame]). */
private fun ViewerViewModel.tierForCamera() {
    val large = sdk.width * sdk.height > ViewerViewModel.LARGE_FRAME
    if (large == largeFrame) return
    largeFrame = large
    hdSteps = 0                         // the speed guard starts over with the other size's work
    srTier = savedTier()
}

// ---- gain (Tiny1C/1B, Tiny2C, MobIR) ------------------------------------------

/** Connect (IO thread): the camera's spans, this kind's saved mode, and the module set
 *  to match — it may still be in the gain a previous session left it in. */
private fun ViewerViewModel.initGain() {
    val spans = Gain.entries.mapNotNull { g -> sdk.gainSpan(g)?.let { g to it } }.toMap()
    gainSpans = spans
    fixedSpan = sdk.fixedSpan
    ownEmissivity = sdk.ownEmissivity
    if (spans.isEmpty()) return
    gainMode = runCatching {
        GainMode.valueOf(prefs.getString("gain_mode@${sdk.kind}", null) ?: "HIGH")
    }.getOrDefault(GainMode.HIGH)
    val g = if (gainMode == GainMode.LOW) Gain.LOW else Gain.HIGH   // AUTO starts high
    val ok = sdk.setGain(g)
    if (!ok) Log.w(TAG, "gain $g not applied on connect")
    gainNow = if (ok) g else sdk.gainActual ?: g      // the label tells what the camera is in
    if (!ok) tickActualGain()
    gainSwitchedAt = android.os.SystemClock.elapsedRealtime()
    gainCondSince = 0L
}

/** The gain chip's menu. */
fun ViewerViewModel.chooseGain(m: GainMode) {
    if (gainSpans.isEmpty()) return
    gainMode = m
    prefs.edit().putString("gain_mode@${sdk.kind}", m.name).apply()
    gainCondSince = 0L
    when (m) {
        GainMode.HIGH -> applyGain(Gain.HIGH)
        GainMode.LOW -> applyGain(Gain.LOW)
        GainMode.AUTO -> {}          // from the current gain; the scene decides
    }
}

/** After a refused switch: the menu's tick back on the gain the camera is in; the saved choice stays. */
private fun ViewerViewModel.tickActualGain() {
    if (gainMode != GainMode.AUTO && !gainQueue.waiting) gainMode = if (gainNow == Gain.LOW) GainMode.LOW else GainMode.HIGH
}

/** To gain [to], after the switch still running and the camera's own pause ([ThermalSource.gainWaitMs]):
 *  only the newest choice is sent, and none when it is the gain in use again. */
private fun ViewerViewModel.applyGain(to: Gain) {
    if (!connected || (to == gainNow && !gainQueue.busy)) return
    if (!gainQueue.offer(to)) { gainWaitNotice(to); return }
    viewModelScope.launch(Dispatchers.IO) {
        try {
            while (true) {
                while (connected && sdk.gainWaitMs() > 0) {
                    val next = gainQueue.peek()?.takeIf { it != gainNow } ?: break
                    gainWaitNotice(next)
                    kotlinx.coroutines.delay(100)
                }
                val g = gainQueue.take() ?: break
                if (connected && g != gainNow) switchGain(g)
            }
        } catch (t: Throwable) {
            gainQueue.clear()                 // not after a normal end: a new worker may run already
            throw t
        }
    }
}

/** "Switching to…", or the seconds left while the camera needs its pause: 12 s without a number
 *  looked stuck (issue #110). */
private fun ViewerViewModel.gainWaitNotice(to: Gain) {
    val s = ((sdk.gainWaitMs() + 999) / 1000).toInt()
    notice = if (s > 0) str(R.string.n_gain_countdown, str(gainLabel(to)), s) else str(R.string.n_gain_wait, str(gainLabel(to)))
}

private fun ViewerViewModel.switchGain(g: Gain) {
    notice = str(R.string.n_gain_wait, str(gainLabel(g)))
    if (sdk.setGain(g)) {
        gainNow = g
        gainSwitchedAt = android.os.SystemClock.elapsedRealtime()
        // the new gain's frames are a different picture: start clean
        temporalFilter.requestReset()
        srHistoryReset = true
        rangeGlide.snap()
        reapplyModuleTnr()
        loadFlatField()               // the ring is calibrated per gain
        notice = str(R.string.n_gain_set, str(gainLabel(g)), gainSpanText(g))
    } else {
        notice = str(R.string.n_gain_failed)
        sdk.gainActual?.let { gainNow = it }
        tickActualGain()
    }
}

/** "−20…150 °C" for [g] on the connected camera, "" when it has no such gain. */
fun ViewerViewModel.gainSpanText(g: Gain): String = gainSpans[g]?.let(::spanText) ?: ""

/** "−20…150 °C". */
internal fun spanText(s: ClosedFloatingPointRange<Float>): String =
    TempUnit.num(s.start, 0) + "…" + TempUnit.fmt(s.endInclusive, 0, space = true)

/**
 * AUTO, per frame on the stage A thread, with InfiRay's own `autoGainSwitch`
 * parameters (IRUVC sample): high → low once ≥ 10 % of the pixels stay above 130 °C for
 * 5 s; low → high once ≥ 95 % stay below 110 °C for 5 s; nothing within 7 s of a switch.
 * [above] / [below] count the frame's pixels over [GAIN_UP_C] / under [GAIN_DOWN_C].
 */
internal fun ViewerViewModel.autoGainStep(above: Int, below: Int, n: Int) {
    val now = android.os.SystemClock.elapsedRealtime()
    if (now - gainSwitchedAt < GAIN_HOLD_MS || gainQueue.busy) { gainCondSince = 0L; return }
    val want = when (gainNow) {
        Gain.HIGH -> above >= n * GAIN_UP_SHARE
        Gain.LOW -> below >= n * GAIN_DOWN_SHARE
    }
    if (!want) { gainCondSince = 0L; return }
    if (gainCondSince == 0L) gainCondSince = now
    if (now - gainCondSince >= GAIN_TRIGGER_MS) {
        gainCondSince = 0L
        applyGain(if (gainNow == Gain.HIGH) Gain.LOW else Gain.HIGH)
    }
}

/** Slider drags fire on every step — push only the value it settles on. */
internal fun ViewerViewModel.applyEmissivity() {
    emissivityJob?.cancel()
    emissivityJob = viewModelScope.launch(Dispatchers.IO) {
        delay(150)
        if (connected && sdk.ownEmissivity == null && !sdk.setEmissivity(emissivity)) notice = str(R.string.n_emis_not_applied)
    }
}

// ---- camera profile (USB ids, Tiny2C) ----------------------------------------

internal fun ViewerViewModel.parseUsbIds(s: String): Set<Pair<Int, Int>> = s.split(',').mapNotNull { e ->
    val (v, p) = e.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
    (v.toIntOrNull(16) ?: return@mapNotNull null) to (p.toIntOrNull(16) ?: return@mapNotNull null)
}.toSet()

/** First frame from a Tiny2C under an id not in the list: remember it, so the next
 *  plug-in connects on its own. */
internal fun ViewerViewModel.learnTiny2c() {
    val d = currentDevice ?: return
    if (sdk !is com.magnity.viewer.usb.Tiny2cSource || ThermalSources.isKnown(d)) return
    val learned = ThermalSources.learned + (d.vendorId to d.productId)
    ThermalSources.learned = learned
    tiny2cIds = learned.joinToString(",") { "%04x:%04x".format(it.first, it.second) }
    Log.i(TAG, "learned Tiny2C id ${ThermalSources.idText(d)}")
}

/**
 * Another kind of camera than last time: each lens sits elsewhere on the phone and has
 * its own field of view, so park this camera's mirror and registration under `<key>@<kind>` and
 * bring back the new camera's (the defaults on its first connect).
 */
internal fun ViewerViewModel.switchCameraProfile(kind: String) {
    val old = cameraKind
    if (kind == old) {
        // first connect since mirror became per camera: the HIK 4117's own picture
        // is the right way round already (issue #4), the others keep what they had
        if (!prefs.contains("mirror@$kind")) {
            if (kind.startsWith("hik") || kind.startsWith("seek-")) mirror = false
            prefs.edit().putBoolean("mirror@$kind", mirror).apply()
        }
        return
    }
    prefs.edit()
        .putBoolean("mirror@$old", mirror)
        .putFloat("fusion_zoom@$old", fusionZoom)
        .putFloat("fusion_dx@$old", fusionDx)
        .putFloat("fusion_dy@$old", fusionDy)
        .putFloat("fusion_baseline_cm@$old", fusionBaselineCm)
        .putString("fusion_calib@$old", fusionCalibJson)
        .apply()
    mirror = prefs.getBoolean("mirror@$kind", !kind.startsWith("hik") && !kind.startsWith("seek-"))
    fusionZoom = prefs.getFloat("fusion_zoom@$kind", DEFAULT_FUSION_ZOOM)
    fusionDx = prefs.getFloat("fusion_dx@$kind", 0f)
    fusionDy = prefs.getFloat("fusion_dy@$kind", 0f)
    fusionBaselineCm = prefs.getFloat("fusion_baseline_cm@$kind", 0f)
    fusionCalibJson = prefs.getString("fusion_calib@$kind", "") ?: ""
    calibSamples = FusionCalibration.decodeSamples(fusionCalibJson)
    cameraKind = kind
    Log.i(TAG, "camera profile $old → $kind (${calibSamples.size} calibration samples)")
}
