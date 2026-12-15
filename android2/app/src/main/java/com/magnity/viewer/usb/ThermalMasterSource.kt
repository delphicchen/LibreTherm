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
 * Thermal Master P3 (256×192) / P1 (160×120): vendor-class USB, not UVC, and no vendor SDK —
 * the protocol is [ThermalMasterProtocol] (ported from ferrolho's thermal-master-viewer and
 * jvdillon's p3-ir-camera, Apache-2.0; first Kotlin port by user-42). Only register reads,
 * the gain, stream start and the shutter are sent: nothing is stored in the camera.
 *
 * High gain only (−20…150 °C): on a P3 with firmware 00.00.02.18 jvdillon measured low gain
 * about 50 °C too cold, and a shutter did not fix it. Tested on a P3; the P1 differs only in
 * size and is untested.
 */
class ThermalMasterSource(val device: UsbDevice) : ThermalSource {

    companion object {
        private const val TAG = "ThermalMaster"
        private const val VID = 0x3474
        private const val PID_P3 = 0x45A2
        private const val PID_P1 = 0x45C2
        private const val CHUNK = 16384
        private const val TIMEOUT_MS = 1000

        fun isKnown(device: UsbDevice): Boolean =
            device.vendorId == VID && (device.productId == PID_P3 || device.productId == PID_P1)

        fun isP1(device: UsbDevice): Boolean = device.productId == PID_P1
    }

    private val p1 = isP1(device)
    override val kind = if (p1) "tm-p1" else "tm-p3"
    override val width = if (p1) 160 else 256
    override val height = if (p1) 120 else 192
    override val fps = 25
    /** P3: 40° across (4.3 mm lens, 12 µm pixels) = 128 / tan 20°; the P1 assumed the same. */
    override val focalPx = if (p1) 219.8f else 351.7f
    override val frameCount: Long get() = asm.frames
    override val frameSignal = FrameSignal()

    private val asm = TmFrameAssembler(width, height)
    private var conn: UsbDeviceConnection? = null
    private var ctrlIf: UsbInterface? = null
    private var streamIdle: UsbInterface? = null
    private var streamOn: UsbInterface? = null
    private var epIn: UsbEndpoint? = null
    private val cmdLock = Any()

    @Volatile private var running = false
    private var reader: Thread? = null
    @Volatile private var latest: IntArray? = null
    @Volatile private var lut = ThermalMasterProtocol.lut(1f)
    /** "P3 · fw 00.00.02.18", read at open. */
    private var info = ""

    override fun open(context: Context, onCaliProgress: (Int) -> Unit) {
        val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
        check(usb.hasPermission(device)) { "no USB permission" }
        // alternate settings show up as separate UsbInterface entries with the same id
        val all = (0 until device.interfaceCount).map { device.getInterface(it) }
        val ctrl = all.first { it.id == 0 }
        val idle = all.first { it.id == 1 && it.alternateSetting == 0 }
        val on = all.first { it.id == 1 && it.alternateSetting == 1 }
        epIn = (0 until on.endpointCount).map { on.getEndpoint(it) }.first {
            it.direction == UsbConstants.USB_DIR_IN && it.type == UsbConstants.USB_ENDPOINT_XFER_BULK
        }
        val c = usb.openDevice(device) ?: throw RuntimeException("openDevice failed")
        conn = c
        ctrlIf = ctrl; streamIdle = idle; streamOn = on
        if (!c.claimInterface(ctrl, true) || !c.claimInterface(idle, true)) {
            close()
            throw RuntimeException("claimInterface failed")
        }
        // the reference start sequence reads the name first; for the overlay, never fatal
        info = runCatching {
            val name = ThermalMasterProtocol.text(run(ThermalMasterProtocol.READ_NAME))
            val fw = ThermalMasterProtocol.text(run(ThermalMasterProtocol.READ_VERSION))
            "$name · fw $fw"
        }.onFailure { Log.w(TAG, "device info", it) }.getOrDefault("")
    }

    // ---- commands ------------------------------------------------------------

    private fun control(dir: Int, request: Int, data: ByteArray) {
        val c = conn ?: throw IllegalStateException("camera not open")
        val r = c.controlTransfer(dir or UsbConstants.USB_TYPE_VENDOR or 0x01 /* interface */,
            request, 0, 0, data, data.size, TIMEOUT_MS)
        if (r < 0) throw RuntimeException("control transfer 0x%02x failed".format(request))
    }

    /** Send, status; and when the command answers, response, status. Returns the response. */
    private fun run(cmd: TmCommand): ByteArray = synchronized(cmdLock) {
        control(UsbConstants.USB_DIR_OUT, 0x20, cmd.bytes())
        control(UsbConstants.USB_DIR_IN, 0x22, ByteArray(1))
        val resp = ByteArray(cmd.respLen)
        if (cmd.respLen > 0) {
            control(UsbConstants.USB_DIR_IN, 0x21, resp)
            control(UsbConstants.USB_DIR_IN, 0x22, ByteArray(1))
        }
        resp
    }

    // ---- streaming -----------------------------------------------------------

    /** The sleeps mirror the official app: without them the camera never sends a frame. */
    override fun start() {
        val c = conn ?: throw IllegalStateException("camera not open")
        val ep = epIn ?: throw IllegalStateException("no endpoint")
        run(ThermalMasterProtocol.GAIN_HIGH)
        run(ThermalMasterProtocol.START_STREAM)
        Thread.sleep(1000)
        check(c.setInterface(streamOn!!)) { "setInterface failed" }
        c.controlTransfer(UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_VENDOR,
            0xEE, 0, 1, null, 0, TIMEOUT_MS)
        Thread.sleep(2000)
        c.bulkTransfer(ep, ByteArray(CHUNK), CHUNK, TIMEOUT_MS)
        run(ThermalMasterProtocol.START_STREAM)
        running = true
        reader = Thread({ readLoop(c, ep) }, "tm-reader").also { it.start() }
    }

    private fun readLoop(c: UsbDeviceConnection, ep: UsbEndpoint) {
        val chunk = ByteArray(CHUNK)
        while (running) {
            val n = c.bulkTransfer(ep, chunk, CHUNK, TIMEOUT_MS)
            if (!asm.add(chunk, n)) { if (n <= 0) Thread.sleep(2); continue }
            val out = IntArray(width * height)
            asm.temps(lut, out)
            latest = out
            frameSignal.post()
        }
    }

    override fun stop() {
        running = false
        reader?.join(2L * TIMEOUT_MS)
        reader = null
        val c = conn ?: return
        streamIdle?.let { c.setInterface(it) }
    }

    override fun close() {
        runCatching { stop() }.onFailure { Log.w(TAG, "stop failed", it) }
        conn?.let { c ->
            streamIdle?.let { c.releaseInterface(it) }
            ctrlIf?.let { c.releaseInterface(it) }
            c.close()
        }
        conn = null
        latest = null
    }

    // ---- the rest of ThermalSource -------------------------------------------

    override fun getTemperatureData(): IntArray? = latest

    override fun sensorTemp(): Int? = null

    /** Applied on the phone ([ThermalMasterProtocol.lut]); nothing is sent to the camera. */
    override fun setEmissivity(e: Float): Boolean {
        lut = ThermalMasterProtocol.lut(e)
        return true
    }

    override fun triggerFfc(): Boolean =
        runCatching { run(ThermalMasterProtocol.SHUTTER) }.isSuccess

    override fun diag(): String =
        "$kind $info frames=${asm.frames} dropped=${asm.dropped} resyncs=${asm.resyncs}"
}
