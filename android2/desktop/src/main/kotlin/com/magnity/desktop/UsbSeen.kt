package com.magnity.desktop

import java.io.File

/**
 * What this computer sees on USB, for the camera list when no thermal camera is in it: a cable
 * that only charges shows nothing here, a camera we don't read yet shows its ids. From the
 * descriptors alone — nothing is opened, no driver is needed, no serial number is read.
 */
object UsbSeen {
    /** [name]: the system's own (Linux) or a camera's; [kind]: from its interfaces' classes. */
    class Item(val vid: Int, val pid: Int, val name: String?, val kind: String?) {
        val ids get() = "%04X:%04X".format(vid, pid)
        /** The thermal camera these ids belong to, if we know them. */
        val thermal: String? get() = KNOWN[vid to pid] ?: MAKERS[vid]
        override fun toString() = ids + (thermal ?: name ?: kind)?.let { " $it" }.orEmpty()
    }

    /** Ids the phone app knows (app/src/main/res/xml), and vendors that only make thermal cameras. */
    private val KNOWN = mapOf(
        (0x833C to 0x0001) to "MAG160", (0x833C to 0x0002) to "MAG160",
        (0x3474 to 0x4321) to "Tiny2C", (0x0A0A to 0x2602) to "AC020",
        (0x0BDA to 0x5830) to "Tiny1C / TC001", (0x0BDA to 0x5840) to "Tiny1C / TC001",
        (0x2BDF to 0x0101) to "HIK 4117", (0x2BDF to 0x0102) to "HIK 256×192",
        (0x3474 to 0x45A2) to "Thermal Master P3", (0x3474 to 0x45C2) to "Thermal Master P1",
    )
    private val MAKERS = mapOf(0x3474 to "InfiRay / Thermal Master", 0x289D to "Seek Thermal")

    /** Everything on USB but the hubs; [cameras] lend their names. */
    fun items(cameras: List<UvcRaw.Device> = emptyList()): List<Item> {
        val names = cameras.mapNotNull { c -> c.usbId?.let { it.uppercase() to c.name } }.toMap()
        return LibUsb.list().mapNotNull { d ->
            val desc = runCatching { LibUsb.descriptorsAt(d.bus, d.address) }.getOrNull() ?: ByteArray(0)
            if (isHub(desc)) return@mapNotNull null
            Item(d.vid, d.pid, names["%04X:%04X".format(d.vid, d.pid)] ?: product(d), kind(desc))
        }.sortedBy { it.thermal == null }
    }

    /** Why the search came up without a thermal camera, and what to try. [problem]: USB itself could not be read. */
    fun hint(items: List<Item>, problem: String?): String {
        if (problem != null) return S.usbUnreadable(problem)
        val known = items.filter { it.thermal != null }
        return listOfNotNull(
            if (known.isEmpty()) S.noThermal else S.thermalNotReady(known.joinToString { "${it.thermal} (${it.ids})" }),
            if (known.isEmpty()) S.checkCable else null,
            if (items.isEmpty()) S.usbNothing else S.usbSeen(items.joinToString("\n") { "• $it" }),
        ).joinToString("\n")
    }

    internal fun isHub(desc: ByteArray) = desc.size > 4 && desc[4].toInt() == 9

    /** A word for the device from its interfaces' classes ([LibUsb.descriptorsAt]'s bytes). */
    internal fun kind(desc: ByteArray): String? {
        val classes = mutableSetOf<Int>()
        var i = 0
        while (i + 1 < desc.size) {
            val len = desc[i].toInt() and 0xff
            if (len < 2) break
            if (desc[i + 1].toInt() == 4 && i + 5 < desc.size) classes += desc[i + 5].toInt() and 0xff
            i += len
        }
        return when {
            0x0E in classes -> S.usbCamera
            0x01 in classes -> S.usbAudio
            0x08 in classes -> S.usbStorage
            0xE0 in classes -> S.usbWireless
            0x07 in classes -> S.usbPrinter
            0x03 in classes -> S.usbInput
            else -> null
        }
    }

    /** The product name Linux has read already; on Windows there is none without opening the device. */
    private fun product(d: LibUsb.Dev): String? = if (NativeFiles.windows) null else runCatching {
        File("/sys/bus/usb/devices").listFiles().orEmpty().firstOrNull { f ->
            fun num(n: String) = File(f, n).takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
            num("busnum") == d.bus && num("devnum") == d.address
        }?.let { File(it, "product") }?.takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null }
    }.getOrNull()
}
