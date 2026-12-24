package com.magnity.desktop

import android.content.Context
import android.hardware.usb.UsbDevice
import com.magnity.viewer.usb.ThermalMasterSource
import kotlin.concurrent.thread

/**
 * Thermal Master P3 / P1 on the PC: the phone's own ThermalMasterSource.kt running on the
 * Android USB stand-ins over libusb (LibUsb). Windows: the vendor's software already installs
 * the WinUSB driver this needs. High gain only (−20…150 °C), as on the phone.
 */
class TmSource(pid: Int) : LiveSource {
    private val src: ThermalMasterSource
    private var lastCount = 0L
    private var lastFrameAt = System.currentTimeMillis()
    override val label: String
    override val width: Int
    override val height: Int
    override val canFfc = true

    init {
        val dev = UsbDevice.open(VID, pid)
        src = ThermalMasterSource(dev)
        try {
            src.open(Context()) {}
            src.start()          // about 3 s: the camera needs the pauses
        } catch (e: Throwable) {
            val usb = LibUsb.lastError()
            runCatching { src.close() }
            throw IllegalStateException("${e.message} ($usb)", e)
        }
        width = src.width; height = src.height
        label = "Thermal Master ${name(pid)} · ${width}×$height"
        lastFrameAt = System.currentTimeMillis()
    }

    override fun next(timeoutMs: Int): FloatArray? {
        val until = System.currentTimeMillis() + timeoutMs
        while (true) {
            val n = src.frameCount
            val now = System.currentTimeMillis()
            if (n != lastCount) {
                val t = src.getTemperatureData()
                if (t != null) {
                    lastCount = n; lastFrameAt = now
                    return FloatArray(width * height) { t[it] / 1000f }
                }
            }
            if (now - lastFrameAt > STALL_MS) throw IllegalStateException("no frames for ${STALL_MS / 1000} s — replug the camera")
            if (now >= until) return null
            Thread.sleep(4)
        }
    }

    override fun diag(): String = src.diag()
    override fun ffc() { thread(isDaemon = true) { runCatching { src.triggerFfc() } } }
    override fun close() = src.close()

    companion object {
        const val VID = 0x3474
        private const val STALL_MS = 8000
        private val PIDS = listOf(0x45A2, 0x45C2)
        fun name(pid: Int) = if (pid == 0x45C2) "P1" else "P3"

        /** The P3 / P1 on USB, by product id. */
        fun present(): List<Int> = LibUsb.list().filter { it.vid == VID && it.pid in PIDS }.map { it.pid }.distinct()
    }
}
