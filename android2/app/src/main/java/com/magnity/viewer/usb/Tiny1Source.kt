package com.magnity.viewer.usb

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.Log
import com.energy.iruvc.ircmd.ConcreteIRCMDBuilder
import com.energy.iruvc.ircmd.IRCMD
import com.energy.iruvc.ircmd.IRCMDType
import com.energy.iruvc.usb.USBMonitor
import com.energy.iruvc.utils.CommonParams
import com.energy.iruvc.utils.IFrameCallback
import com.energy.iruvc.uvc.ConcreateUVCBuilder
import com.energy.iruvc.uvc.UVCCamera
import com.energy.iruvc.uvc.UVCType
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * InfiRay Tiny1C / Tiny1B (256×192 VOx) over UVC, through the vendor's IRUVC SDK 1.4.2
 * (`app/libs/iruvc/`, from `Tiny1C-SDK.zip` → `SDK/Android/ANDROID_IRUVC_SDK_…_1.4.2`;
 * reference: the SDK sample's `camera/IRUVC.java`). The same SDK drives the older Tiny1B
 * (the sample special-cases its PID 0x3901 as `TC_B`).
 *
 * The module's default output is `IMAGE_AND_TEMP_OUTPUT`: a 256×384 UVC frame = its own
 * YUYV picture (256×192, unused here), then 256×192 temperatures as little-endian u16,
 * plus one trailing flag byte (1 = the SDK asks for a USB restart). Tiny1C: raw / 64 K
 * (the sample's `(T + 273.15) * 16 * 4`); the Tiny1B demo of 2020 divides by 16 instead —
 * the scale is picked per frame from the values ([scaleShift]), since the two ranges don't
 * overlap for any real scene. The Tiny1B demo lays its frame out 192 wide × 256 tall, but
 * a Tiny1B on hardware (2.9-alpha5, rowΔ 256:1 192:24) has 256-pixel rows like the Tiny1C;
 * read as 192 wide it showed stripes. [diag] keeps the row-length check.
 *
 * Gain: TPD_PROP_GAIN_SEL, as the SDK sample's calibration popup; the temperatures stay in
 * 1/64 K either way. Spans from the sample's over-exposure limits (high 150, low 550 °C).
 *
 * Module TNR: IMAGE_PROP_LEVEL_TNR 0..3 (the sample's image popup), not saved to the module
 * unless saveSpiConfig — never called here. Testers saw trails on a Tiny1C in low gain only,
 * with the app's own temporal filter off; [diag] logs the level read at start and after
 * each gain switch / set, to learn the default and whether a gain switch changes it.
 *
 * Auto FFC: the module's own schedule (setPropAutoShutterParameter: switch, min / max
 * interval 5–655 s), also not saved without saveSpiConfig. A fixed interval sets min = max;
 * the app runs no FFC timer of its own on a Tiny1C, which would shutter on top of the
 * module's. A Tiny1B ignores that schedule (reads back all zero, issue #62): its own
 * shutter commands (the Tiny1B SDK's tiny1bcmd.h) are not in this SDK, which has only its
 * manual shutter — so there a chosen interval runs as an app timer of manual shutters.
 *
 * Not done (yet): the SDK's NUC-table temperature correction, and [sensorTemp].
 */
class Tiny1Source(val device: UsbDevice) : ThermalSource {

    companion object {
        private const val TAG = "Tiny1Source"
        private const val SENSOR_W = 256
        private const val SENSOR_H = 192
        private const val STREAM_H = SENSOR_H * 2
        private const val FPS = 25
        private const val PLANE = SENSOR_W * SENSOR_H * 2
        /** TPD_PROP_EMS: emissivity in 1/128, 1..128. */
        private const val EMS_ONE = 128
        /** Realtek's VID — the USB bridge InfiRay's Tiny1 modules enumerate under. */
        private const val VID_REALTEK = 0x0BDA
        /** Tiny1B, from its 2020 Android demo (and the IRUVC sample's `TC_B`). */
        const val PID_TINY1B = 0x3901

        fun isKnown(device: UsbDevice): Boolean =
            device.vendorId == VID_REALTEK && Tiny2cSource.isUvc(device)

        fun isTiny1b(device: UsbDevice): Boolean =
            device.vendorId == VID_REALTEK && device.productId == PID_TINY1B
    }

    private val tiny1b = isTiny1b(device)
    override val kind = if (tiny1b) "tiny1b" else "tiny1c"
    /** Datasheet lens 3.2 mm ≈ 56° across 256 px: 128 / tan(28°). */
    override val focalPx = 240.7f
    override val width = SENSOR_W
    override val height = SENSOR_H
    override val fps = FPS
    @Volatile override var frameCount = 0L; private set
    override val frameSignal = FrameSignal()

    private var monitor: USBMonitor? = null
    private var ctrl: USBMonitor.UsbControlBlock? = null
    @Volatile private var uvc: UVCCamera? = null
    @Volatile private var cmd: IRCMD? = null
    private val running = AtomicBoolean(false)

    private val lock = ReentrantLock()
    private var latestTemp: IntArray? = null

    override fun open(context: Context, onCaliProgress: (Int) -> Unit) {
        val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
        check(usb.hasPermission(device)) { "no USB permission for %04x:%04x"
            .format(device.vendorId, device.productId) }

        val mon = USBMonitor(context.applicationContext, NoopListener)
        monitor = mon
        val block = mon.openDevice(device)
        ctrl = block
        val cam = ConcreateUVCBuilder().setUVCType(UVCType.USB_UVC).build()
        cam.setDefaultBandwidth(1.0f)
        val r = cam.openUVCCamera(block)
        if (r != 0) {
            close()
            throw RuntimeException("IRUVC openUVCCamera failed: $r")
        }
        uvc = cam
        sizes = runCatching {
            cam.supportedSizeList.joinToString(" ") { "${it.width}x${it.height}" }
        }.getOrDefault("?")
        cmd = ConcreteIRCMDBuilder()
            .setIrcmdType(IRCMDType.USB_IR_256_384)
            .setIdCamera(cam.nativePtr)
            .build()
        if (cmd == null) Log.w(TAG, "IRCMD not created — no FFC / emissivity")
        val setSize = cam.setUSBPreviewSize(SENSOR_W, STREAM_H)
        Log.i(TAG, "open: %04x:%04x %s sizes=[%s] setSize=%d".format(device.vendorId,
            device.productId, kind, sizes, setSize))
    }

    override fun start() {
        val cam = uvc ?: throw IllegalStateException("camera not open")
        running.set(true)
        cam.setOpenStatus(true)
        cam.setFrameCallback(frameCallback)
        val r = cam.onStartPreview()
        if (r != 0) {
            running.set(false)
            cam.setFrameCallback(null)
            throw RuntimeException("IRUVC onStartPreview failed: $r")
        }
        Log.i(TAG, "stream started")
        factoryTnr = readTnr()
        noteTnr("start")
        ffcAtStart = readFfc()
        ffcReads = "start " + ffcText(ffcAtStart) +
                   if (tiny1b) "" else setAnyInterval().let { " · $it · " + shutterGuards() }
        if (tiny1b) {
            lastFfcNs = System.nanoTime()
            ffcTimer = thread(name = "tiny1b-ffc", isDaemon = true) {
                while (running.get()) {
                    try { Thread.sleep(1000) } catch (e: InterruptedException) { break }
                    val every = appFfcEvery
                    if (every > 0 && running.get() &&
                        System.nanoTime() - lastFfcNs >= every * 1_000_000_000L) triggerFfc()
                }
            }
        }
        // Never lets the stream start fail: a module that lacks a field, answers garbage or
        // refuses the command only costs its line.
        val t0 = System.nanoTime()
        moduleInfo = try { readModuleInfo() } catch (t: Throwable) {
            "err ${t.message}".also { moduleBrief = it }
        }
        Log.i(TAG, "module info (%d ms): $moduleInfo".format((System.nanoTime() - t0) / 1_000_000))
    }

    /** The module's own identity (part number, serial, firmware, …), read once at stream
     *  start for the log: the USB id alone cannot tell a Topdon TC001 from an InfiRay P2 Pro
     *  (both 0x0BDA:0x5830; Topdon's own app treats 0x5840 as a TC001 too). Read only —
     *  nothing is written to the module. [moduleBrief] is the part [diag] shows: part number,
     *  serial, and firmware with PROJECT_INFO's version numbers. */
    @Volatile private var moduleInfo = ""
    @Volatile private var moduleBrief = ""

    private fun readModuleInfo(): String {
        val c = cmd ?: return "no IRCMD".also { moduleBrief = it }
        var fails = 0
        val raw = HashMap<CommonParams.DeviceInfoType, ByteArray>()
        // One pass, each field read once. SENSOR_ID is left out: over USB the SDK rejects it
        // ("Invalid parameter") — it is an I2C/SPI field.
        val lines = CommonParams.DeviceInfoType.values()
            .filter { it != CommonParams.DeviceInfoType.DEV_INFO_GET_SENSOR_ID }
            .map { t ->
                // a module that does not answer the info command at all: two failures and
                // the rest are skipped, so each field does not wait out its own USB timeout
                val v = if (fails >= 2) "skipped" else try {
                    infoField(c, t).also { raw[t] = it }.let(::infoText)
                } catch (e: Throwable) { fails++; "err ${e.message}" }
                "  ${t.name.removePrefix("DEV_INFO_")}=$v"
            }
        fun field(t: CommonParams.DeviceInfoType, show: (ByteArray) -> String) =
            raw[t]?.takeIf { infoLen(it) > 0 }?.let(show) ?: "?"
        val pn = field(CommonParams.DeviceInfoType.DEV_INFO_GET_PN, ::printable)
        val decoded = if (pn == "?") null else InfiRayPn.describe(pn)
        moduleBrief = "PN $pn (${decoded ?: "?"})\n" +
            "SN ${field(CommonParams.DeviceInfoType.DEV_INFO_GET_SN, ::printable)} · " +
            "fw ${field(CommonParams.DeviceInfoType.DEV_INFO_FW_BUILD_VERSION_INFO, ::printable)}" +
            (raw[CommonParams.DeviceInfoType.DEV_INFO_PROJECT_INFO]?.let(::projectVersion)
                ?.let { " ($it)" } ?: "")
        return (lines + "  PN decoded: ${decoded ?: "?"}").joinToString("\n")
    }

    /** One info field. The SDK caps each field's buffer at its own size (4…50 bytes) and
     *  throws above it, so the caps are tried from the largest down: the first one accepted
     *  is the field's own. */
    private fun infoField(c: IRCMD, t: CommonParams.DeviceInfoType): ByteArray {
        for (n in intArrayOf(50, 48, 26, 16, 8, 4)) {
            val b = ByteArray(n)
            val rc = try { c.getDeviceInfo(t, b) } catch (e: RuntimeException) {
                if (e.message?.contains("maximum threshold") == true) continue else throw e
            }
            if (rc != 0) throw RuntimeException("rc $rc")
            return b
        }
        throw RuntimeException("no buffer size accepted")
    }

    /** Bytes up to the last non-zero one: the fields are zero-padded. */
    private fun infoLen(b: ByteArray): Int = b.indexOfLast { it.toInt() != 0 } + 1

    /** Printable ASCII as is, anything else as '.': a module's garbage never reaches the
     *  overlay as control characters. */
    private fun printable(b: ByteArray): String {
        val n = infoLen(b)
        return String(CharArray(n) { i -> (b[i].toInt() and 0xff).let { if (it in 0x20..0x7e) it.toChar() else '.' } })
    }

    /** PROJECT_INFO as a version: byte 1 is the major and byte 0 the minor, as the SDK reads
     *  it (P2 firmware ≥ 3.06 → TNR in the temperature data; ≥ 3.03 → brightness 0…127).
     *  Bytes 2 and 3 are not read by the SDK; shown after it in the order they come
     *  (TC001: 03 03 07 01 → "3.03.07.01", text "P2_V3.03"). */
    private fun projectVersion(b: ByteArray): String? =
        if (b.size < 4 || infoLen(b) == 0) null
        else "%d.%02d.%02d.%02d".format(b[1].toInt() and 0xff, b[0].toInt() and 0xff,
            b[2].toInt() and 0xff, b[3].toInt() and 0xff)

    private fun hex(b: ByteArray): String = (0 until infoLen(b)).joinToString("") { "%02x".format(b[it]) }

    /** Text where it is text, with the bytes in hex alongside. */
    private fun infoText(b: ByteArray): String =
        if (infoLen(b) == 0) "(zeros)" else "\"${printable(b)}\" ${hex(b)}"

    /** The auto-FFC schedule at stream start (switch, min s, max s): −1 restores it. */
    @Volatile private var ffcAtStart: IntArray? = null
    @Volatile private var ffcReads = ""
    /** Tiny1B: the chosen interval in s, run by [ffcTimer] as manual shutters; 0 = none. */
    @Volatile private var appFfcEvery = 0
    /** The last shutter (button or timer), so the timer counts from it. */
    @Volatile private var lastFfcNs = 0L
    private var ffcTimer: Thread? = null

    override val hasFfcSchedule: Boolean get() = cmd != null

    private fun readFfc(): IntArray? = try {
        val c = cmd
        val v = IntArray(1)
        val out = IntArray(3)
        val ok = c != null && listOf(
            CommonParams.PropAutoShutterParameter.SHUTTER_PROP_SWITCH,
            CommonParams.PropAutoShutterParameter.SHUTTER_PROP_MIN_INTERVAL,
            CommonParams.PropAutoShutterParameter.SHUTTER_PROP_MAX_INTERVAL,
        ).withIndex().all { (k, p) -> (c.getPropAutoShutterParameter(p, v) == 0).also { out[k] = v[0] } }
        if (ok) out else null
    } catch (t: Throwable) { null }

    /** Tiny1C: the "any shutter interval" (s) and the fall-protection switch, read only — issue
     *  #68: a manual shutter is refused until the module's own one; the any-interval may be the
     *  gap it keeps between any two shutters. */
    private fun shutterGuards(): String = try {
        val c = cmd
        val v = IntArray(1)
        fun get(p: CommonParams.PropAutoShutterParameter) =
            if (c != null && c.getPropAutoShutterParameter(p, v) == 0) v[0].toString() else "?"
        "any ${get(CommonParams.PropAutoShutterParameter.SHUTTER_PROP_ANY_INTERVAL)} s · protect " +
            get(CommonParams.PropAutoShutterParameter.SHUTTER_PROP_PROTECT_SWITCH)
    } catch (t: Throwable) { "guards ?" }

    /** Tiny1C: the module refuses any shutter — the FFC button too — within ANY_INTERVAL of
     *  the last one (4 s as shipped, #70); 1 s lets the button work back to back. A run-time
     *  property like the auto intervals: not saved to the module's flash. 2.17.24 still read
     *  4 s after it (#74), so the SDK's answer goes into the Debug line, and it is written again
     *  after the auto intervals in case those put it back. */
    private fun setAnyInterval(): String = try {
        val rc = cmd?.setPropAutoShutterParameter(CommonParams.PropAutoShutterParameter.SHUTTER_PROP_ANY_INTERVAL,
            CommonParams.PropAutoShutterParameterValue.NumberType("1"))
        "any←1 rc ${rc ?: "?"}"
    } catch (t: Throwable) {
        Log.w(TAG, "shutter any-interval", t); "any←1 ${t.javaClass.simpleName}"
    }

    private fun ffcText(f: IntArray?) =
        f?.let { "auto ${if (it[0] != 0) "on" else "off"} ${it[1]}–${it[2]} s" } ?: "?"

    override fun setFfcInterval(seconds: Int): Boolean {
        val c = cmd ?: return false
        if (tiny1b) {
            // −1 (as it starts) and 0 (off): no timer, the module does what it does itself
            appFfcEvery = if (seconds > 0) seconds.coerceIn(5, 655) else 0
            lastFfcNs = System.nanoTime()
            ffcReads = "start ${ffcText(ffcAtStart)} · app timer " +
                       (if (appFfcEvery > 0) "$appFfcEvery s" else "off")
            return true
        }
        fun num(p: CommonParams.PropAutoShutterParameter, n: Int) = c.setPropAutoShutterParameter(p,
            CommonParams.PropAutoShutterParameterValue.NumberType(n.toString())) == 0
        // min never above max at any step: min to the floor first, then max, then min
        fun span(min: Int, max: Int) =
            num(CommonParams.PropAutoShutterParameter.SHUTTER_PROP_MIN_INTERVAL, 5) &&
            num(CommonParams.PropAutoShutterParameter.SHUTTER_PROP_MAX_INTERVAL, max) &&
            num(CommonParams.PropAutoShutterParameter.SHUTTER_PROP_MIN_INTERVAL, min)
        fun switch(on: Boolean) = c.setPropAutoShutterParameter(
            CommonParams.PropAutoShutterParameter.SHUTTER_PROP_SWITCH,
            if (on) CommonParams.PropAutoShutterParameterValue.StatusSwith.ON
            else CommonParams.PropAutoShutterParameterValue.StatusSwith.OFF) == 0
        return try {
            val ok = when {
                seconds < 0 -> ffcAtStart?.let { s -> span(s[1], s[2]) && switch(s[0] != 0) } ?: false
                seconds == 0 -> switch(false)
                else -> seconds.coerceIn(5, 655).let { n -> span(n, n) && switch(true) }
            }
            val any = setAnyInterval()
            ffcReads = "start ${ffcText(ffcAtStart)} · set $seconds → ${ffcText(readFfc())} · $any · " +
                       shutterGuards()
            ok
        } catch (t: Throwable) {
            Log.e(TAG, "setFfcInterval $seconds failed", t); false
        }
    }

    /** IMAGE_PROP_LEVEL_TNR at stream start, before the app set anything: level −1 restores it. */
    @Volatile private var factoryTnr: Int? = null
    /** The last few TNR reads with the gain they were read at, for [diag]. */
    @Volatile private var tnrReads = ""

    override val hasModuleTnr: Boolean get() = cmd != null

    private fun readTnr(): Int? = try {
        val v = IntArray(1)
        if (cmd?.getPropImageParams(CommonParams.PropImageParams.IMAGE_PROP_LEVEL_TNR, v) == 0) v[0]
        else null
    } catch (t: Throwable) { null }

    private fun noteTnr(why: String) {
        val t = readTnr()
        val g = try {
            val v = IntArray(1)
            if (cmd?.getPropTPDParams(CommonParams.PropTPDParams.TPD_PROP_GAIN_SEL, v) == 0) v[0]
            else null
        } catch (e: Throwable) { null }
        tnrReads = (tnrReads.split(" · ").filter { it.isNotEmpty() }.takeLast(4) +
                    "$why g${g ?: "?"} TNR ${t ?: "?"}").joinToString(" · ")
    }

    override fun setModuleTnr(level: Int): Boolean {
        val c = cmd ?: return false
        val lv = if (level < 0) factoryTnr ?: return false else level.coerceIn(0, 3)
        val type = when (lv) {
            0 -> CommonParams.PropImageParamsValue.TNRType.TNR_0
            1 -> CommonParams.PropImageParamsValue.TNRType.TNR_1
            2 -> CommonParams.PropImageParamsValue.TNRType.TNR_2
            else -> CommonParams.PropImageParamsValue.TNRType.TNR_3
        }
        return try {
            (c.setPropImageParams(CommonParams.PropImageParams.IMAGE_PROP_LEVEL_TNR, type) == 0)
                .also { noteTnr("set $lv") }
        } catch (t: Throwable) {
            Log.e(TAG, "setModuleTnr $lv failed", t); false
        }
    }

    // what the SDK actually hands over, for [diag]
    @Volatile private var sizes = "?"
    @Volatile private var callbacks = 0L
    @Volatile private var shortFrames = 0L
    @Volatile private var restartFlags = 0L
    @Volatile private var lastLength = 0
    @Volatile private var rawLo = 0
    @Volatile private var rawHi = 0
    @Volatile private var shift = 6
    /** Mean |Δ| between vertically adjacent pixels for row lengths 256 and 192: the true
     *  row length gives the smaller one. */
    @Volatile private var rowDelta256 = 0
    @Volatile private var rowDelta192 = 0

    /** raw → K shift: 6 (÷64, Tiny1C) or 4 (÷16, Tiny1B demo). ÷64 puts any real scene
     *  (−40…600 °C) at raw ≥ 14 700; ÷16 below 14 000. */
    private fun scaleShift(mean: Int) = if (mean >= 14_000) 6 else 4

    private val frameCallback = IFrameCallback { frame ->
        callbacks++
        lastLength = frame.size
        if (!running.get()) return@IFrameCallback
        if (frame.size < PLANE * 2) { shortFrames++; return@IFrameCallback }
        if (frame.size > PLANE * 2 && frame[frame.size - 1].toInt() == 1) {
            restartFlags++; return@IFrameCallback
        }
        val n = SENSOR_W * SENSOR_H
        val raw = IntArray(n)
        var o = PLANE
        var lo = 0xffff; var hi = 0; var sum = 0L
        for (i in 0 until n) {
            val v = (frame[o].toInt() and 0xff) or ((frame[o + 1].toInt() and 0xff) shl 8)
            raw[i] = v
            sum += v
            if (v < lo) lo = v
            if (v > hi) hi = v
            o += 2
        }
        val s = scaleShift((sum / n).toInt())
        val buf = IntArray(n)
        // raw / 2^s K → milli-°C
        for (i in 0 until n) buf[i] = ((raw[i] * 1000) shr s) - 273150
        if (frameCount % 25 == 0L) {
            rowDelta256 = rowDelta(raw, 256)
            rowDelta192 = rowDelta(raw, 192)
        }
        rawLo = lo; rawHi = hi; shift = s
        lock.withLock { latestTemp = buf }
        frameCount++
        frameSignal.post()
    }

    private fun rowDelta(a: IntArray, w: Int): Int {
        var d = 0L
        for (i in 0 until a.size - w) d += kotlin.math.abs(a[i] - a[i + w])
        return (d / (a.size - w)).toInt()
    }

    override fun getTemperatureData(): IntArray? = lock.withLock { latestTemp }

    override fun diag(): String {
        val div = 1 shl shift
        return "IRUVC $kind cb=$callbacks short=$shortFrames restart=$restartFlags len=$lastLength " +
            "(want ${PLANE * 2}+1)\nsizes $sizes · raw $rawLo..$rawHi ÷$div " +
            "(%.1f..%.1f °C) · rowΔ 256:$rowDelta256 192:$rowDelta192"
                .format(rawLo.toFloat() / div - 273.15f, rawHi.toFloat() / div - 273.15f) +
            "\nmodule TNR at start ${factoryTnr ?: "?"} · $tnrReads\nFFC $ffcReads" +
            "\nmodule $moduleBrief"
    }

    override fun sensorTemp(): Int? = null

    /** TPD_PROP_EMS = [e] × 128 (the module's own temperature correction). */
    override fun setEmissivity(e: Float): Boolean {
        val c = cmd ?: return false
        return try {
            val ems = (e.coerceIn(0.01f, 1f) * EMS_ONE).toInt().coerceIn(1, EMS_ONE)
            c.setPropTPDParams(CommonParams.PropTPDParams.TPD_PROP_EMS,
                CommonParams.PropTPDParamsValue.NumberType(ems.toString())) == 0
        } catch (t: Throwable) {
            Log.e(TAG, "setEmissivity failed", t); false
        }
    }

    override fun gainSpan(g: Gain): ClosedFloatingPointRange<Float> = when (g) {
        Gain.HIGH -> -20f..150f
        Gain.LOW -> 0f..550f
    }

    override fun setGain(g: Gain): Boolean {
        val c = cmd ?: return false
        return try {
            (c.setPropTPDParams(CommonParams.PropTPDParams.TPD_PROP_GAIN_SEL,
                if (g == Gain.HIGH) CommonParams.PropTPDParamsValue.GAINSELStatus.GAIN_SEL_HIGH
                else CommonParams.PropTPDParamsValue.GAINSELStatus.GAIN_SEL_LOW) == 0)
                .also { if (it) noteTnr("gain $g") }
        } catch (t: Throwable) {
            Log.e(TAG, "setGain $g failed", t); false
        }
    }

    /** Shutter: the Tiny1B has its own command, the others an OOC/B update (as the sample).
     *  Synchronized: the Tiny1B timer and the button can fire together. */
    @Synchronized
    override fun triggerFfc(): Boolean = try {
        val c = cmd
        lastFfcNs = System.nanoTime()
        when {
            c == null -> false
            tiny1b -> c.tc1bShutterManual() == 0
            else -> c.updateOOCOrB(CommonParams.UpdateOOCOrBType.B_UPDATE) == 0
        }
    } catch (e: Throwable) {
        Log.e(TAG, "FFC failed", e); false
    }

    override fun stop() {
        running.set(false)
        ffcTimer?.interrupt()
        ffcTimer = null
        uvc?.let { cam ->
            runCatching {
                cam.setFrameCallback(null)
                if (cam.openStatus) cam.onStopPreview()
                cam.setOpenStatus(false)
            }.onFailure { Log.e(TAG, "onStopPreview failed", it) }
        }
    }

    override fun close() {
        stop()
        runCatching { cmd?.onDestroy() }
        cmd = null
        val cam = uvc.also { uvc = null }
        runCatching {
            cam?.onDestroyPreview()
            cam?.closeUVCCamera()
        }.onFailure { Log.e(TAG, "IRUVC release failed", it) }
        runCatching { ctrl?.close() }
        ctrl = null
        runCatching { monitor?.destroy() }
        monitor = null
        lock.withLock { latestTemp = null }
    }

    /** The viewer handles attach/permission itself; the monitor only opens the device. */
    private object NoopListener : USBMonitor.OnDeviceConnectListener {
        override fun onAttach(device: UsbDevice?) {}
        override fun onGranted(device: UsbDevice?, granted: Boolean) {}
        override fun onConnect(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?,
                               createNew: Boolean) {}
        override fun onDisconnect(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?) {}
        override fun onDettach(device: UsbDevice?) {}
        override fun onCancel(device: UsbDevice?) {}
    }
}
