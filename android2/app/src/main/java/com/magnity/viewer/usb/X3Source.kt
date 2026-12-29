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
 * never opened here. The SDK's own switches (`advStreamSourceModeSet`, `advStreamMidModeSet`) turn
 * the X3 away inside the library: it knows "Camera X3" and answers for it, nothing reaches the
 * camera. [X3Cmds] calls what the library does have for this type. [test], once the picture is
 * steady: the camera's own hottest / coldest spot in °C (only reads), the output at 30 fps instead
 * of 60, and the stream taken before the automatic contrast (TNR), next to the camera's °C there.
 * Without temperatures the camera's own black-and-white picture is shown, in the palette and
 * through Thermal SR like any other camera's ([videoField]).
 *
 * Stream settings are read before they are written, never saved in the camera (no
 * `basicSaveData`), and put back. Everything tried goes into [report]; no serial number is read.
 */
class X3Source(val device: UsbDevice) : ThermalSource {

    companion object {
        private const val TAG = "X3Source"
        private const val FPS = 60
        private const val INIT_TIMEOUT_S = 10L
        /** An X3 took more than 4 s to send its first picture (issue #99). */
        private const val FIRST_FRAME_MS = 12_000L
        /** The picture runs this long before the first command. */
        private const val STEADY_MS = 1500L
        /** After a switch: frames already under way are skipped, then this long for the new kind. */
        private const val SETTLE_MS = 400L
        private const val SWITCH_MS = 2000L
        private const val SPOT_MS = 2000L
        /** `stream_source_mode_*_for_wn2`: before the automatic contrast. */
        private const val SOURCE_TNR = 2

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
    /** A picture without temperatures is no dead camera: the viewer reconnected every 8 s over it. */
    override val stallRecovery: Boolean get() = live != 0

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
    /** The newest frame as it came, kept only while [keepRaw]. */
    @Volatile private var keepRaw = false
    @Volatile private var raw: ByteArray? = null
    @Volatile private var spot: String? = null
    private var spotThread: Thread? = null
    /** The camera's last answers for its coldest and hottest spot, newest last. */
    @Volatile private var answers = emptyList<Pair<Float, Float>>()
    override fun roughRange(): Pair<Float, Float>? = answers.lastOrNull()?.takeIf { live == 0 }
        ?.let { (cold, hot) -> X3Calibration.current.run { celsius(cold) to celsius(hot) } }

    /** The answer at the hottest / coldest spot, for a calibration point: null while it is not steady. */
    fun steadyAnswer(hottest: Boolean): Float? =
        X3Calibration.steady(answers.map { if (hottest) it.second else it.first })
    private var tested = false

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
        spot = null; tested = false
        restore.clear()
        say("Thermal Master X3 test 4 · ${ThermalSources.idText(device)}")
        X3Crash.last(context).trimEnd().takeIf { it.isNotEmpty() }?.let { say(it) }
        X3Crash.watch(context.applicationContext)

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
        if (callbacks == 0L) return                      // pictures may still come; nothing is sent blind
        Thread.sleep(STEADY_MS)
        if (tested && live == 0) { startSpot(); return } // back from the background: known already
        live = 0
        say("as it starts: ${lookText()}, $callbacks frames")
        readInfo()
        if (!take()) test()
        tested = true
        if (live == 0) say("no temperature stream found: showing the camera's own picture")
        startSpot()
    }

    /** Commands that only read; the device's serial number is left out on purpose. */
    private fun readInfo() {
        for (t in listOf(CommonParams.DeviceInfoType.TYPE_DEVICE_NAME, CommonParams.DeviceInfoType.TYPE_FIRMWARE_VERSION,
                         CommonParams.DeviceInfoType.TYPE_ISP_VERSION, CommonParams.DeviceInfoType.TYPE_SENSOR_TYPE)) {
            val b = ByteArray(256)
            val rc = ask { it.basicDeviceInfoGet(t, b) }
            say("$t: " + if (rc == OK) String(b, Charsets.ISO_8859_1).filter { it in ' '..'~' }.trim().take(60) else rc)
        }
        val v = IntArray(1)
        var rc = ask { it.basicDeviceCurrentStatusGet(v) }
        say("status: " + if (rc == OK) "${v[0]}" else rc)
        rc = ask { it.basicGainGet(v) }
        say("gain: " + if (rc == OK) "${v[0]}" else rc)
    }

    /** What [stop] puts back, newest first. */
    private val restore = ArrayDeque<() -> Unit>()

    private fun test() {
        val o = FloatArray(6)
        say("camera's own reading: " + (hotCold() ?: "refused ($lastRc)"))
        val out = x3(X3Cmds.OUTPUT_GET, o)
        val on = o[0].toInt(); val format = o[1].toInt(); val fps = o[2].toInt()
        say("output: " + if (out == OK) "on $on, format $format, $fps fps" else out)
        val src = x3(X3Cmds.SOURCE_GET, o)
        val source = o[0].toInt()
        say("stream source: " + if (src == OK) "$source" else src)

        // 384×578, the size with temperatures, is listed at 30 fps and the picture alone at 60
        if (out == OK && format == 0 && fps != FPS / 2) {      // 0 = USB; only the rate is changed
            val back = { say("output back: " + x3(X3Cmds.OUTPUT_SET, o, on, format, fps)) }
            val set = x3(X3Cmds.OUTPUT_SET, o, on, format, FPS / 2)
            val found = tryOut("output at ${FPS / 2} fps", set)
            if (set == OK) {
                val rc = x3(X3Cmds.OUTPUT_GET, o)
                say("output now: " + if (rc == OK) "on ${o[0].toInt()}, format ${o[1].toInt()}, ${o[2].toInt()} fps" else rc)
            }
            if (found) { restore.addFirst(back); return }
            if (set == OK) { back(); stillRunning("after it") }
        }

        // the values before the automatic contrast, beside the camera's °C at the same spots:
        // what a conversion on the phone would need. Never taken for temperatures as they are
        if (src == OK && source != SOURCE_TNR) {
            val set = x3(X3Cmds.SOURCE_SET, o, SOURCE_TNR)
            if (set == OK) { keepRaw = true; Thread.sleep(SWITCH_MS) }
            say("stream source → TNR: $set · ${lookText()}")
            if (set == OK) {
                repeat(2) { pairs(); Thread.sleep(500) }
                keepRaw = false; raw = null
                say("stream source back: " + x3(X3Cmds.SOURCE_SET, o, source))
                stillRunning("after it")
            }
        }
    }

    /** Raw values and the camera's own °C at five points and at its hottest / coldest. */
    private fun pairs() {
        val o = FloatArray(6)
        val line = StringBuilder("raw = °C:")
        fun at(x: Int, y: Int, c: Float) {
            val f = raw ?: return
            if (x in 0 until X3Frames.W && y in 0 until X3Frames.H)
                line.append(" ($x,$y) ${X3Frames.u16(f, y * X3Frames.W + x)}=%.1f".format(c))
        }
        if (x3(X3Cmds.HOT_COLD, o) == OK) { at(o[2].toInt(), o[3].toInt(), o[0]); at(o[4].toInt(), o[5].toInt(), o[1]) }
        for ((x, y) in listOf(192 to 144, 96 to 72, 288 to 72, 96 to 216, 288 to 216))
            if (x3(X3Cmds.POINT, o, x, y) == OK) at(x, y, o[0])
        say(line.toString())
    }

    /** Whether frames still come, a second later. */
    private fun stillRunning(what: String) {
        val before = callbacks
        Thread.sleep(1000)
        say("$what: ${callbacks - before} frames in 1 s · ${lookText()}")
    }

    private var lastRc = ""
    private fun hotCold(): String? {
        val o = FloatArray(6)
        lastRc = x3(X3Cmds.HOT_COLD, o)
        answers = if (lastRc == OK) (answers + (o[1] to o[0])).takeLast(3) else emptyList()
        return if (lastRc != OK) null
        else "hottest %.1f °C at %d,%d, coldest %.1f °C at %d,%d".format(o[0], o[2].toInt(), o[3].toInt(), o[1], o[4].toInt(), o[5].toInt())
    }

    /** Asks the camera for its hottest / coldest every [SPOT_MS] for [diag], if it answers. */
    private fun startSpot() {
        if (hotCold() == null || spotThread != null) return
        spotThread = Thread({
            try {
                while (running.get()) { spot = hotCold() ?: "refused ($lastRc)"; Thread.sleep(SPOT_MS) }
            } catch (_: InterruptedException) {}
        }, "x3-spot").apply { isDaemon = true; start() }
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
    /** One command at a time: the spot thread, the test and the shutter button share the camera. */
    private val asking = Any()
    private fun ask(f: (IrcmdEngine) -> IrcmdError?): String = guarded { c ->
        f(c).let { if (it == IrcmdError.IRCMD_SUCCESS) OK else it.toString() }
    }
    private fun x3(op: Int, out: FloatArray, a: Int = 0, b: Int = 0, d: Int = 0): String = guarded { c ->
        X3Cmds.call(c, op, out, a, b, d).let { if (it == 0) OK else "error $it" }
    }
    private fun guarded(f: (IrcmdEngine) -> String): String = try {
        synchronized(asking) { cmd?.let(f) ?: "no command channel" }
    } catch (t: Throwable) { t.javaClass.simpleName + (t.message?.let { ": $it" } ?: "") }

    private val frameCallback = IIrFrameCallback { frame, length ->
        val k = callbacks++
        lastLength = length
        if (!running.get() || length < X3Frames.BYTES || k % 2 != 0L) return@IIrFrameCallback
        val l = X3Frames.look(frame, length)
        look = l
        if (keepRaw) raw = frame.copyOf(X3Frames.BYTES)
        if (live != 0) {
            // a picture between two switches must not be shown as degrees
            if (l.kind == X3Frames.Kind.PICTURE) return@IIrFrameCallback
            latest = X3Frames.temps(frame, live)
            frameCount++
        } else if (l.kind == X3Frames.Kind.PICTURE) {
            picture = frame.copyOf(X3Frames.BYTES)
            pictures++
            wanted?.let { q -> if (!q.offer(System.currentTimeMillis() to X3Frames.luma(frame))) missed++ }
        }
        frameSignal.post()
    }

    override fun getTemperatureData(): IntArray? = latest

    override val videoSeq: Long get() = if (live == 0 && frameCount == 0L) pictures else 0L

    override fun videoField(): FloatArray? = picture?.let { X3Frames.brightness(it) }

    override fun videoFrame(): Bitmap? =
        picture?.let { Bitmap.createBitmap(X3Frames.grey(it), X3Frames.W, X3Frames.H, Bitmap.Config.ARGB_8888) }

    override fun diag(): String = "X3 cb=$callbacks len=$lastLength · ${lookText()}" +
        (spot?.let { "\ncamera: $it" } ?: "")

    /** Frames on their way into [record]'s file; null = none is being made. */
    @Volatile private var wanted: java.util.concurrent.ArrayBlockingQueue<Pair<Long, ByteArray>>? = null
    @Volatile private var missed = 0

    /** The camera's own pictures of the next [ms] as a .zip ([RawPictures]) into [out], which it closes. Blocking;
     *  the number of frames written. */
    fun record(out: java.io.OutputStream, ms: Long): Int {
        val file = RawPictures(out, X3Frames.W, X3Frames.H)
        val q = java.util.concurrent.ArrayBlockingQueue<Pair<Long, ByteArray>>(30)
        missed = 0
        val t0 = System.currentTimeMillis()
        wanted = q
        try {
            while (running.get()) {
                val left = t0 + ms - System.currentTimeMillis()
                if (left <= 0) break
                val (at, y) = q.poll(left, java.util.concurrent.TimeUnit.MILLISECONDS) ?: break
                if (!file.add(y, at - t0)) break
            }
        } finally {
            wanted = null
            file.finish("Thermal Master X3, every second frame of its 384x290 stream, $missed not kept\n" +
                        "camera: ${spot ?: "no answer"}")
        }
        say("raw pictures: ${file.frames} frames, $missed not kept")
        return file.frames
    }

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
        spotThread?.let { it.interrupt(); runCatching { it.join(1500) } }
        spotThread = null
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
        synchronized(asking) { cmd = null }      // no command under way when the handle goes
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
