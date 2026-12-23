package com.magnity.viewer.usb

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log

/**
 * Seek Thermal Compact / Compact XR (206×154, 0x289D:0x0010) and Compact PRO
 * (320×240, 0x289D:0x0011): vendor-class USB, no vendor SDK.
 *
 * Uses Android's [UsbManager] / [UsbDeviceConnection] directly so the same source runs
 * on Android phones and on LibreTherm Desktop (via the desktop libusb stand-ins).
 */
class SeekSource(val device: UsbDevice) : ThermalSource {

    companion object {
        private const val TAG = "SeekSource"
        const val VID = SeekModel.VID
        private const val TIMEOUT_MS = 1000
        private const val DRAIN_TIMEOUT_MS = 50
        private const val INIT_RETRIES = 3
        private const val MAX_CONSECUTIVE_ERRORS = 10
        private const val MAX_UNKNOWN_ID_RUN = 40

        fun isKnown(device: UsbDevice): Boolean =
            device.vendorId == VID && SeekModel.fromPid(device.productId) != null

        fun modelOf(device: UsbDevice): SeekModel? =
            if (device.vendorId == VID) SeekModel.fromPid(device.productId) else null
    }

    val model: SeekModel = SeekModel.fromPid(device.productId) ?: SeekModel.COMPACT
    override val kind: String = model.kind
    override val width: Int = model.width
    override val height: Int = model.height
    override val fps: Int = model.fps
    override val focalPx: Float = model.focalPx
    @Volatile override var frameCount: Long = 0L; private set
    override val frameSignal = FrameSignal()

    /** Non-null once the reader thread has exited due to an unrecoverable USB error. */
    @Volatile var streamError: String? = null; private set

    private val processor = SeekFrameProcessor(model)
    private var conn: UsbDeviceConnection? = null
    private var intf0: UsbInterface? = null
    private var epIn: UsbEndpoint? = null
    private val usbLock = Any()

    @Volatile private var running = false
    private var reader: Thread? = null
    @Volatile private var latest: IntArray? = null
    @Volatile private var emissivity: Float = 1.0f
    @Volatile private var deviceInfo: String = ""
    @Volatile private var lastError: String? = null

    override fun open(context: Context, onCaliProgress: (Int) -> Unit) {
        val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
        check(usb.hasPermission(device)) { "no USB permission" }
        // Open first so desktop's already-opened libusb handle is always closed if lookup fails.
        val c = usb.openDevice(device) ?: throw RuntimeException("openDevice failed")
        synchronized(usbLock) { conn = c }
        try {
            val all = (0 until device.interfaceCount).map { device.getInterface(it) }
            val iface = all.firstOrNull { it.id == 0 } ?: throw RuntimeException("no USB interface 0")
            val ep = (0 until iface.endpointCount).map { iface.getEndpoint(it) }.firstOrNull {
                it.direction == UsbConstants.USB_DIR_IN && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK
            } ?: throw RuntimeException("no bulk IN endpoint")
            if (!c.claimInterface(iface, true)) {
                throw RuntimeException("claimInterface failed (check USB permissions / driver)")
            }
            synchronized(usbLock) {
                intf0 = iface
                epIn = ep
            }
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    // ---- USB transfers -------------------------------------------------------

    private fun controlSet(cmd: Int, data: ByteArray): Boolean {
        val c = conn ?: return false
        val reqType = UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_VENDOR or 0x01 /* interface */
        val r = c.controlTransfer(reqType, cmd, 0, 0, data, data.size, TIMEOUT_MS)
        return r == data.size
    }

    private fun controlGet(cmd: Int, data: ByteArray): Boolean {
        val c = conn ?: return false
        val reqType = UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_VENDOR or 0x01 /* interface */
        val r = c.controlTransfer(reqType, cmd, 0, 0, data, data.size, TIMEOUT_MS)
        return r == data.size
    }

    private fun sendSleep() {
        val payload = SeekProtocol.sleepPayload()
        // Stop at the first failure so closing a disconnected camera does not block for 3 s.
        for (i in 0 until 3) {
            if (!controlSet(SeekCmd.SET_OPERATION_MODE, payload)) break
        }
    }

    /** Drain any leftover bytes on the bulk IN endpoint after a partial frame or timeout. */
    private fun drainBulk(scratch: ByteArray) {
        val c = conn ?: return
        val ep = epIn ?: return
        val ask = minOf(model.requestSize, scratch.size)
        for (i in 0 until 8) {
            val n = c.bulkTransfer(ep, scratch, 0, ask, DRAIN_TIMEOUT_MS)
            if (n <= 0) break
        }
    }

    private fun initCamera(): Boolean {
        val target = byteArrayOf(0x01)
        if (!controlSet(SeekCmd.TARGET_PLATFORM, target)) {
            // Deinit and retry if camera was left streaming by a previous session
            sendSleep()
            if (!controlSet(SeekCmd.TARGET_PLATFORM, target)) return false
        }
        var fwInfo: ByteArray? = null
        var chipId: ByteArray? = null
        for (step in SeekProtocol.initSteps(model)) {
            val buf = step.payload.copyOf()
            val ok = if (step.isGet) controlGet(step.cmd, buf) else controlSet(step.cmd, buf)
            if (!ok) {
                Log.w(TAG, "init step cmd=0x%02x get=%s failed".format(step.cmd, step.isGet))
                return false
            }
            if (step.isGet && step.cmd == SeekCmd.GET_FIRMWARE_INFO && buf.size == 4) fwInfo = buf
            if (step.isGet && step.cmd == SeekCmd.READ_CHIP_ID) chipId = buf
        }
        deviceInfo = SeekProtocol.formatInfo(fwInfo, chipId)
        return true
    }

    private fun fetchRawFrame(rawBytes: ByteArray, rawWords: IntArray, checkRunning: Boolean): Boolean {
        val c = conn ?: return false
        val ep = epIn ?: return false
        val reqPayload = SeekProtocol.frameRequestPayload(model.rawWords)
        if (!controlSet(SeekCmd.START_GET_IMAGE_TRANSFER, reqPayload)) return false

        val total = model.rawBytes
        var done = 0
        var timeouts = 0
        while (done < total) {
            if (checkRunning && !running) return false
            val ask = minOf(model.requestSize, total - done)
            val n = c.bulkTransfer(ep, rawBytes, done, ask, TIMEOUT_MS)
            if (n > 0) {
                done += n
                timeouts = 0
            } else {
                timeouts++
                if (timeouts >= 3 || (checkRunning && !running)) return false
            }
        }
        SeekProtocol.decodeRawWords(rawBytes, rawWords, model.rawWords)
        return true
    }

    // ---- streaming -----------------------------------------------------------

    override fun start() {
        check(conn != null && epIn != null) { "camera not open" }
        // Reset session state so a reconnect never reuses stale FFC/gain data.
        processor.reset()
        latest = null
        frameCount = 0L
        lastError = null
        streamError = null

        val rawBytes = ByteArray(model.rawBytes)
        val rawWords = IntArray(model.rawWords)

        // Init retry loop: sometimes the camera drops the first 512 B of frame 4 on cold start
        var initialized = false
        synchronized(usbLock) {
            for (attempt in 1..INIT_RETRIES) {
                if (!initCamera()) {
                    Log.w(TAG, "initCamera failed (attempt $attempt/$INIT_RETRIES)")
                    sendSleep()
                    continue
                }
                if (!fetchRawFrame(rawBytes, rawWords, checkRunning = false)) {
                    Log.w(TAG, "first frame fetch failed (attempt $attempt/$INIT_RETRIES)")
                    drainBulk(rawBytes)
                    sendSleep()
                    continue
                }
                val id = rawWords[model.frameIdIndex]
                if (id == SeekCmd.FRAME_GAIN) {
                    processor.process(rawWords, emissivity)
                    initialized = true
                    break
                }
                Log.w(TAG, "expected frame ID 4 on init, got $id (attempt $attempt/$INIT_RETRIES)")
                drainBulk(rawBytes)
                sendSleep()
            }
        }
        if (!initialized) throw RuntimeException("Seek camera init failed after $INIT_RETRIES attempts")

        running = true
        reader = Thread({ readLoop(rawBytes, rawWords) }, "seek-reader").also { it.start() }
    }

    private fun readLoop(rawBytes: ByteArray, rawWords: IntArray) {
        var consecutiveErrors = 0
        var unknownIdRun = 0
        while (running) {
            val ok = synchronized(usbLock) {
                if (!running) false else fetchRawFrame(rawBytes, rawWords, checkRunning = true)
            }
            if (!ok) {
                if (!running) break
                synchronized(usbLock) { if (running) drainBulk(rawBytes) }
                consecutiveErrors++
                lastError = "frame read failed ($consecutiveErrors)"
                if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
                    val msg = "Seek camera disconnected ($consecutiveErrors consecutive read failures)"
                    Log.e(TAG, msg)
                    streamError = msg
                    frameSignal.post()
                    break
                }
                Thread.sleep(20)
                continue
            }
            val id = rawWords[model.frameIdIndex]
            if (id == SeekCmd.FRAME_THERMAL || id == SeekCmd.FRAME_FFC || id == SeekCmd.FRAME_GAIN) {
                consecutiveErrors = 0
                unknownIdRun = 0
            } else {
                unknownIdRun++
                if (unknownIdRun >= MAX_UNKNOWN_ID_RUN) {
                    synchronized(usbLock) { if (running) drainBulk(rawBytes) }
                    unknownIdRun = 0
                    consecutiveErrors++
                    lastError = "lost frame sync ($consecutiveErrors)"
                    if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
                        val msg = "Seek camera lost frame sync"
                        Log.e(TAG, msg)
                        streamError = msg
                        frameSignal.post()
                        break
                    }
                    continue
                }
            }
            val temps = processor.process(rawWords, emissivity)
            if (temps != null) {
                latest = temps
                frameCount++
                frameSignal.post()
            }
        }
    }

    override fun stop() {
        running = false
        reader?.join(2L * TIMEOUT_MS)
        reader = null
        synchronized(usbLock) {
            if (conn != null) {
                runCatching { sendSleep() }.onFailure { Log.w(TAG, "sleep failed", it) }
            }
        }
    }

    override fun close() {
        runCatching { stop() }.onFailure { Log.w(TAG, "stop failed", it) }
        synchronized(usbLock) {
            conn?.let { c ->
                intf0?.let { runCatching { c.releaseInterface(it) } }
                runCatching { c.close() }
            }
            conn = null
            intf0 = null
            epIn = null
        }
        latest = null
    }

    // ---- ThermalSource controls & diagnostics --------------------------------

    override fun getTemperatureData(): IntArray? = latest

    override fun sensorTemp(): Int? = null

    override fun setEmissivity(e: Float): Boolean {
        emissivity = e.coerceIn(0.1f, 1.0f)
        return true
    }

    override fun triggerFfc(): Boolean = synchronized(usbLock) {
        if (conn == null) return false
        runCatching { controlSet(SeekCmd.TOGGLE_SHUTTER, byteArrayOf(0x00, 0x00)) }
            .getOrDefault(false)
    }

    override fun diag(): String = buildString {
        append(kind)
        if (deviceInfo.isNotEmpty()) append(" · ").append(deviceInfo)
        append(" · frames=").append(frameCount)
        append(" ffc=").append(processor.ffcFrames)
        append(" dead=").append(processor.deadPixelCount)
        append(" skip=").append(processor.skippedFrames)
        append(" (approx °C)")
        lastError?.let { append(" · err=").append(it) }
    }
}
