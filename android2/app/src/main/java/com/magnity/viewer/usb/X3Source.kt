package com.magnity.viewer.usb

import android.content.Context
import android.graphics.Bitmap
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.Log
import com.energy.ac020library.IrcamEngine
import com.energy.ac020library.IrcmdEngine
import com.energy.ac020library.bean.CommonParams
import com.energy.ac020library.bean.ErrorCode
import com.energy.ac020library.bean.HandleInitCallback
import com.energy.ac020library.bean.IIrFrameCallback
import com.energy.ac020library.bean.IrcmdError
import com.energy.ac020library.bean.UvcHandleParam
import com.energy.iruvccamera.usb.USBMonitor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thermal Master X3 (3474:0020, InfiRay AC020, 384×288) — **experiment** (issue #99), through the
 * same vendor SDK as the Tiny2C ([Tiny2cSource]).
 *
 * Its 384×290 stream works but carries only a picture; 384×578, the size that should hold picture
 * and temperatures, sends nothing and blocks the camera until it is plugged in again, so it is
 * never opened here. The SDK can switch what the stream is taken from (`advStreamSourceModeSet`,
 * TPD = temperature data). [start] opens 384×290, tries that, and looks at what arrives
 * ([X3Frames.look]). Without temperatures the camera's own picture is shown ([videoFrame]).
 *
 * Only those two stream settings are written, never saved in the camera (no `basicSaveData`),
 * and put back on [stop]. Everything tried goes into [report]; no serial number is read.
 */
class X3Source(val device: UsbDevice) : ThermalSource {

    companion object {
        private const val TAG = "X3Source"
        private const val FPS = 60
        private const val INIT_TIMEOUT_S = 10L
        private const val FIRST_FRAME_MS = 4000L
        /** After a switch: frames already under way are skipped, then this long for the new kind. */
        private const val SETTLE_MS = 400L
        private const val SWITCH_MS = 2000L

        fun isKnown(device: UsbDevice): Boolean = device.vendorId == 0x3474 && device.productId == 0x0020
    }

    override val kind = "tm-x3"
    /** Not measured: a guess at a 40° lens across 384 px. The fusion zoom is set by hand. */
    override val focalPx = 527f
    override val width = X3Frames.W
    override val height = X3Frames.H
    /** Every second frame of the camera's 60: the rest would only cost power. */
    override val fps = FPS / 2
    @Volatile override var frameCount = 0L; private set
    override val frameSignal = FrameSignal()

    private var monitor: USBMonitor? = null
    private var ctrl: USBMonitor.UsbControlBlock? = null
    @Volatile private var engine: IrcamEngine? = null
    @Volatile private var cmd: IrcmdEngine? = null
    private val running = AtomicBoolean(false)

    @Volatile private var latest: IntArray? = null
    @Volatile private var picture: ByteArray? = null
    @Volatile private var pictures = 0L
    @Volatile private var callbacks = 0L
    @Volatile private var lastLength = 0
    @Volatile private var look: X3Frames.Look? = null
    /** 0 = temperatures are not taken yet, else the units per kelvin of the stream. */
    @Volatile private var live = 0

    private val log = StringBuilder()
    private fun say(line: String) {
        Log.i(TAG, line)
        synchronized(log) { log.append(line).append('\n') }
    }
    override fun report(): String = synchronized(log) { log.toString() }

    override fun open(context: Context, onCaliProgress: (Int) -> Unit) {
        val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
        check(usb.hasPermission(device)) { "no USB permission for ${ThermalSources.idText(device)}" }
        synchronized(log) { log.setLength(0) }
        frameCount = 0; pictures = 0; callbacks = 0; live = 0; look = null; latest = null; picture = null
        restore.clear()
        say("Thermal Master X3 test · ${ThermalSources.idText(device)}")

        val mon = USBMonitor(context.applicationContext, NoopListener)
        monitor = mon
        val block = mon.openDevice(device)
        ctrl = block
        val param = UvcHandleParam().apply {
            setCtrlBlock(block)
            fps = FPS
            bandwidth = 1.0f
        }
        val eng = IrcamEngine.Builder()
            .setLogLevel(CommonParams.LogLevel.SDK_LOG_ERROR)
            .setStreamWidth(X3Frames.W)
            .setStreamHeight(X3Frames.STREAM_H)
            .setDriverType(CommonParams.DriverType.USB)
            .setFrameOutputFormat(CommonParams.FrameOutputFormat.YUYV_IMAGE_OUTPUT)
            .setUvcHandleParam(param)
            .build()
        engine = eng
        val done = CountDownLatch(1)
        var fail: ErrorCode? = null
        eng.initHandle(object : HandleInitCallback {
            override fun onSuccess(ircmd: IrcmdEngine) { cmd = ircmd; done.countDown() }
            override fun onFail(code: ErrorCode) { fail = code; done.countDown() }
        })
        val answered = done.await(INIT_TIMEOUT_S, TimeUnit.SECONDS)
        if (cmd == null) {
            val why = if (answered) "failed: $fail" else "timed out"
            say("SDK init $why")
            close()
            throw RuntimeException("X3: AC020 init $why")
        }
        say("SDK ${eng.ircamVersion()} ready")
    }

    override fun start() {
        val eng = engine ?: throw IllegalStateException("camera not open")
        running.set(true)
        eng.setIrFrameCallback(frameCallback)
        val r = eng.startVideoStream()
        if (r != 0) {
            running.set(false)
            eng.setIrFrameCallback(null)
            say("startVideoStream: $r")
            throw RuntimeException("AC020 startVideoStream failed: $r")
        }
        val t0 = System.currentTimeMillis()
        while (callbacks == 0L && System.currentTimeMillis() - t0 < FIRST_FRAME_MS) Thread.sleep(20)
        say("384×290: " + if (callbacks > 0) "first frame after ${System.currentTimeMillis() - t0} ms, $lastLength B"
                          else "no frame in $FIRST_FRAME_MS ms")
        Thread.sleep(SETTLE_MS)
        say("as it starts: ${lookText()}")
        readInfo()
        if (!take()) findTemps()
        if (live == 0) say("no temperatures found: showing the camera's own picture")
    }

    /** Commands that only read; the device's serial number is left out on purpose. */
    private fun readInfo() {
        for (t in listOf(CommonParams.DeviceInfoType.TYPE_DEVICE_NAME, CommonParams.DeviceInfoType.TYPE_FIRMWARE_VERSION,
                         CommonParams.DeviceInfoType.TYPE_ISP_VERSION, CommonParams.DeviceInfoType.TYPE_SENSOR_TYPE)) {
            val b = ByteArray(256)
            val rc = ask { it.basicDeviceInfoGet(t, b) }
            say("$t: " + if (rc == OK) String(b, Charsets.ISO_8859_1).filter { it in ' '..'~' }.trim().take(60) else rc)
        }
        val v = IntArray(4)
        var rc = ask { it.basicDeviceCurrentStatusGet(v) }
        say("status: " + if (rc == OK) "${v[0]}" else rc)
        rc = ask { it.basicGainGet(v) }
        say("gain: " + if (rc == OK) "${v[0]}" else rc)
    }

    /** What [stop] puts back, newest first. */
    private val restore = ArrayDeque<() -> Unit>()

    private fun findTemps() {
        val was = IntArray(4)
        val src = CommonParams.AdvStreamSourceMode.values()
        val got = ask { it.advStreamSourceModeGet(was) }
        say("stream source: " + if (got == OK) "${was[0]} ${src.getOrNull(was[0])}" else got)
        // without the old value there is nothing to put back: a replug does (the setting is not saved)
        val old = if (got == OK) src.getOrNull(was[0]) else null
        val set = ask { it.advStreamSourceModeSet(CommonParams.AdvStreamSourceMode.ADV_TPD_SOURCE_MODE) }
        if (tryOut("stream source → TPD", set)) {
            old?.let { o -> restore.addFirst { say("stream source back: " + ask { it.advStreamSourceModeSet(o) }) } }
            return
        }
        old?.let { o -> say("stream source back: " + ask { it.advStreamSourceModeSet(o) }) }

        val mids = CommonParams.AdvStreamMidMode.values()
        val mgot = ask { it.advStreamMidModeGet(was) }
        say("stream mid mode: " + if (mgot == OK) "${was[0]} ${mids.getOrNull(was[0])}" else mgot)
        val mold = if (mgot == OK) mids.getOrNull(was[0]) else null
        val mset = ask { it.advStreamMidModeSet(CommonParams.AdvStreamMidMode.ADV_TPD_MID_MODE) }
        if (tryOut("stream mid mode → TPD", mset)) {
            mold?.let { o -> restore.addFirst { say("stream mid mode back: " + ask { it.advStreamMidModeSet(o) }) } }
            return
        }
        mold?.let { o -> say("stream mid mode back: " + ask { it.advStreamMidModeSet(o) }) }
    }

    /** After a switch: true once temperatures arrive. A refused command is not waited for. */
    private fun tryOut(what: String, rc: String): Boolean {
        val before = callbacks
        if (rc == OK) {
            Thread.sleep(SETTLE_MS)
            val until = System.currentTimeMillis() + SWITCH_MS
            while (System.currentTimeMillis() < until && look?.kind != X3Frames.Kind.TEMPS) Thread.sleep(50)
        }
        say("$what: $rc · ${callbacks - before} frames · ${lookText()}")
        return rc == OK && take()
    }

    /** From here on the frames are read as temperatures, if the newest one looks like it. */
    private fun take(): Boolean {
        val l = look ?: return false
        if (l.kind != X3Frames.Kind.TEMPS) return false
        live = l.div
        say("temperatures: 1/${l.div} K")
        return true
    }

    private fun lookText(): String = look?.let { l ->
        "${l.kind} raw ${l.lo}..${l.hi}, mean ${l.mean}" +
            if (l.div > 0) " (1/${l.div} K: %.1f..%.1f °C)".format(X3Frames.celsius(l.lo, l.div), X3Frames.celsius(l.hi, l.div)) else ""
    } ?: "nothing"

    private val OK = "ok"
    private fun ask(f: (IrcmdEngine) -> IrcmdError?): String = try {
        val c = cmd
        if (c == null) "no command channel"
        else f(c).let { if (it == IrcmdError.IRCMD_SUCCESS) OK else it.toString() }
    } catch (t: Throwable) { t.javaClass.simpleName + (t.message?.let { ": $it" } ?: "") }

    private val frameCallback = IIrFrameCallback { frame, length ->
        val k = callbacks++
        lastLength = length
        if (!running.get() || length < X3Frames.BYTES || k % 2 != 0L) return@IIrFrameCallback
        val l = X3Frames.look(frame, length)
        look = l
        if (live != 0) {
            // a picture between two switches must not be shown as degrees
            if (l.kind == X3Frames.Kind.PICTURE) return@IIrFrameCallback
            latest = X3Frames.temps(frame, live)
            frameCount++
        } else if (l.kind == X3Frames.Kind.PICTURE) {
            picture = frame.copyOf(X3Frames.BYTES)
            pictures++
        }
        frameSignal.post()
    }

    override fun getTemperatureData(): IntArray? = latest

    override val videoSeq: Long get() = if (live == 0 && frameCount == 0L) pictures else 0L

    override fun videoFrame(): Bitmap? =
        picture?.let { Bitmap.createBitmap(X3Frames.grey(it), X3Frames.W, X3Frames.H, Bitmap.Config.ARGB_8888) }

    override fun diag(): String = "X3 cb=$callbacks len=$lastLength · ${lookText()}"

    override fun sensorTemp(): Int? = null
    /** Not sent: nothing beyond the stream settings is written in this test. */
    override fun setEmissivity(e: Float): Boolean = false

    override fun triggerFfc(): Boolean {
        val rc = ask { it.basicFFCUpdate() }
        say("FFC: $rc")
        return rc == OK
    }

    override fun stop() {
        while (restore.isNotEmpty()) runCatching { restore.removeFirst()() }   // while it still streams
        running.set(false)
        engine?.let { eng ->
            runCatching {
                eng.setIrFrameCallback(null)
                eng.stopVideoStream()
            }.onFailure { Log.e(TAG, "stopVideoStream failed", it) }
        }
    }

    override fun close() {
        stop()
        val eng = engine.also { engine = null }
        cmd = null
        runCatching {
            eng?.closeVideoStream()
            eng?.releaseVideoStream()
            eng?.destroyHandle()
        }.onFailure { Log.e(TAG, "AC020 release failed", it) }
        runCatching { ctrl?.close() }
        ctrl = null
        runCatching { monitor?.destroy() }
        monitor = null
        latest = null; picture = null
    }

    /** The viewer handles attach/permission itself; the monitor only opens the device. */
    private object NoopListener : USBMonitor.OnDeviceConnectListener {
        override fun onAttach(device: UsbDevice?) {}
        override fun onGranted(device: UsbDevice?, granted: Boolean) {}
        override fun onConnect(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?, createNew: Boolean) {}
        override fun onDisconnect(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?) {}
        override fun onDetach(device: UsbDevice?) {}
        override fun onCancel(device: UsbDevice?) {}
        override fun onException(e: Exception?) {}
    }
}
