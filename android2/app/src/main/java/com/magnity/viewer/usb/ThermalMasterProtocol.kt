package com.magnity.viewer.usb

import kotlin.math.pow
import kotlin.math.roundToInt

/*
 * Thermal Master P3 / P1 USB protocol, platform-free (the desktop tests run it).
 *
 * Ported from thermal-master-viewer by ferrolho (web/js/usb.js), which builds on p3-ir-camera
 * by jvdillon (P3_PROTOCOL.md); both Apache License 2.0 — see android2/THIRD_PARTY_NOTICES.md.
 * First Kotlin port by user-42 (github.com/user-42/LibreTherm_tm_p3_vibecode); changed here:
 * split out of the driver, device info, frame-drop count.
 */

/** One 18-byte command: [type], [param], [register], and the [respLen] bytes it answers with. */
internal class TmCommand(val type: Int, val param: Int, val register: Int, val respLen: Int) {
    /** Type big-endian, the rest little-endian, CRC16-CCITT of the first 16 bytes at 16. */
    fun bytes(): ByteArray {
        val b = ByteArray(18)
        fun le(at: Int, v: Int) { b[at] = v.toByte(); b[at + 1] = (v shr 8).toByte() }
        b[0] = (type shr 8).toByte(); b[1] = type.toByte()
        le(2, param); le(4, register); le(12, respLen)
        le(16, ThermalMasterProtocol.crc16(b, 16))
        return b
    }
}

internal object ThermalMasterProtocol {
    /** Frame start / end marker length. */
    const val MARKER = 12

    val READ_NAME = TmCommand(0x0101, 0x0081, 0x0001, 30)
    val READ_VERSION = TmCommand(0x0101, 0x0081, 0x0002, 12)
    /** Answers 0x01 (was idle) or 0x35 (was streaming). */
    val START_STREAM = TmCommand(0x012F, 0x0081, 0x0000, 1)
    val GAIN_HIGH = TmCommand(0x012F, 0x0041, 0x0001, 0)
    val SHUTTER = TmCommand(0x0136, 0x0043, 0x0000, 0)

    /** CRC16-CCITT (0x1021, initial 0) of the first [n] bytes of [b]. */
    fun crc16(b: ByteArray, n: Int): Int {
        var crc = 0
        for (i in 0 until n) {
            crc = crc xor ((b[i].toInt() and 0xff) shl 8)
            repeat(8) { crc = (if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1) and 0xffff }
        }
        return crc
    }

    /** A register's text: up to the first NUL, trimmed. */
    fun text(b: ByteArray): String =
        String(b, Charsets.ISO_8859_1).substringBefore('\u0000').trim()

    /**
     * raw (1/64 K, as the camera sends it) → milli-°C at [emissivity], corrected on the phone
     * (Stefan–Boltzmann, the surroundings at [reflectedK]); nothing is written to the camera.
     */
    fun lut(emissivity: Float, reflectedK: Double = 296.15): IntArray {
        val e = emissivity.coerceIn(0.1f, 1f)
        val reflected = (1.0 - e) * reflectedK.pow(4)
        return IntArray(65536) { raw ->
            var k = raw / 64.0
            if (e < 0.999f) k = ((k.pow(4) - reflected) / e).coerceAtLeast(0.0).pow(0.25)
            ((k - 273.15) * 1000).roundToInt()
        }
    }
}

/**
 * Puts a P3 / P1 frame together from bulk reads: a 12-byte marker, (2h+2)×w little-endian u16
 * words, a 12-byte marker that arrives as a read of its own. Rows 0..h−1 are the camera's 8-bit
 * picture, then two metadata rows, then h rows of temperatures in 1/64 K.
 */
internal class TmFrameAssembler(val width: Int, val height: Int) {
    private val marker = ThermalMasterProtocol.MARKER
    /** Bytes in one frame, both markers included (P3: 197 656). */
    val total = 2 * (2 * height + 2) * width + 2 * marker
    private val frame = ByteArray(total)
    private var pos = 0
    private var lastCnt3 = 0

    @Volatile var frames = 0L; private set
    /** Reads thrown away to find the next frame start. */
    var resyncs = 0L; private set
    /** Frames the camera sent that never arrived, from the end marker's counter. */
    var dropped = 0L; private set

    /** One bulk read of [n] bytes (≤ 0: none / timed out). True when it completed a frame,
     *  which [temps] then reads — before the next [add]. */
    fun add(chunk: ByteArray, n: Int): Boolean {
        if (n <= 0) { pos = 0; return false }
        val end = pos + n
        // a frame ends with a lone marker-sized read; anything else is out of step
        if ((n == marker && end < total) || (end >= total && n != marker) || end > total) {
            pos = 0; resyncs++; return false
        }
        System.arraycopy(chunk, 0, frame, pos, n)
        pos = end
        if (pos < total) return false
        pos = 0
        // counter 1 (bytes 2..5) is the same in a frame's start and end marker
        if ((2 until 6).any { frame[it] != frame[total - marker + it] }) { resyncs++; return false }
        // counter 3 advances ~40 a frame and wraps at 2048; a bigger step = frames lost
        val o = total - marker + 10
        val cnt3 = (frame[o].toInt() and 0xff) or ((frame[o + 1].toInt() and 0xff) shl 8)
        if (frames > 0) {
            val gap = (cnt3 - (lastCnt3 + 40) % 2048 + 2048) % 2048
            if (gap > 20 && gap < 2048 - 40) dropped += gap / 40
        }
        lastCnt3 = cnt3
        frames++
        return true
    }

    /** The last completed frame's temperatures, row-major w×h, through [lut] into [out]. */
    fun temps(lut: IntArray, out: IntArray) {
        var o = marker + 2 * (height + 2) * width
        for (i in 0 until width * height) {
            out[i] = lut[(frame[o].toInt() and 0xff) or ((frame[o + 1].toInt() and 0xff) shl 8)]
            o += 2
        }
    }
}
