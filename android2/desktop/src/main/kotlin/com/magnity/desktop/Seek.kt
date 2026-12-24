package com.magnity.desktop

import android.content.Context
import android.hardware.usb.UsbDevice
import com.magnity.viewer.usb.SeekModel
import com.magnity.viewer.usb.SeekSource
import kotlin.concurrent.thread

/**
 * Seek Thermal Compact / Compact XR (0x289D:0x0010) and Compact PRO (0x289D:0x0011) on the PC:
 * the phone's own [SeekSource] running on the Android USB stand-ins over libusb ([LibUsb]).
 * Linux needs a udev rule (or permission on /dev/bus/usb); Windows needs WinUSB (Zadig).
 */
class SeekDesktopSource(pid: Int) : LiveSource {
    private val src: SeekSource
    private var lastCount = -1L
    override val label: String
    override val width: Int
    override val height: Int
    override val baseEmissivity = 1f
    override val canFfc = true

    init {
        val dev = UsbDevice.open(SeekSource.VID, pid)
        src = SeekSource(dev)
        try {
            src.open(Context()) {}
            src.start()
        } catch (e: Throwable) {
            runCatching { src.close() }
            throw e
        }
        width = src.width
        height = src.height
        label = "${src.model.displayName} · ${width}×$height"
    }

    override fun next(timeoutMs: Int): FloatArray? {
        val until = System.currentTimeMillis() + timeoutMs
        while (true) {
            src.streamError?.let { throw IllegalStateException(it) }
            val n = src.frameCount
            if (n != lastCount && n > 0) {
                val t = src.getTemperatureData()
                if (t != null && t.size >= width * height) {
                    lastCount = n
                    return FloatArray(width * height) { t[it] / 1000f }
                }
            }
            if (System.currentTimeMillis() >= until) return null
            Thread.sleep(10)
        }
    }

    override fun diag(): String = src.diag()

    override fun ffc() {
        thread(isDaemon = true) { runCatching { src.triggerFfc() } }
    }

    override fun close() = src.close()

    companion object {
        /** Any Seek Compact / Compact PRO attached on USB. */
        fun present(): List<SeekModel> = LibUsb.list()
            .filter { it.vid == SeekSource.VID }
            .mapNotNull { SeekModel.fromPid(it.pid) }
            .distinct()
    }
}
