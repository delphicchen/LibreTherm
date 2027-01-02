package com.magnity.viewer.usb

import com.magnity.viewer.pipeline.LatestOnly
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Hik4117Source.frmiTemps on synthetic FRMI frames (HCUsbSDK.h layout, as the 4117 sends it). */
class HikFrmiTest {
    private val pw = Hik4117Source.W     // 120
    private val ph = Hik4117Source.H     // 160

    /** A USB_THERMAL_STREAM_TEMP_S frame at [pad]: head 132, then the matrix (+4 lead bytes
     *  when [lead], as on hardware). */
    private fun frame(w: Int, h: Int, mode: Int, scale: Int, off: Int, values: FloatArray,
                      pad: Int = 7, lead: Boolean = true): ByteArray {
        val bytes = w * h * (if (mode == 1) 2 else 4)
        val head = 132
        val b = ByteBuffer.allocate(pad + head + (if (lead) 4 else 0) + bytes).order(ByteOrder.LITTLE_ENDIAN)
        b.position(pad); b.put(byteArrayOf(0x46, 0x52, 0x4D, 0x49))
        b.putInt(pad + 4, head); b.putInt(pad + 8, 6); b.putInt(pad + 12, if (lead) bytes + 4 else bytes)
        val rt = pad + 16
        b.putInt(rt + 28, w); b.putInt(rt + 32, h); b.putInt(rt + 36, bytes)
        b.putInt(rt + 48, mode); b.putInt(rt + 52, scale); b.putInt(rt + 56, off)
        var d = pad + head + if (lead) 4 else 0
        for (v in values) if (mode == 1) { b.putShort(d, v.toInt().toShort()); d += 2 } else { b.putFloat(d, v); d += 4 }
        return b.array()
    }

    private fun parse(b: ByteArray, k: Int = 7) = Hik4117Source.frmiTemps(b, b.size, k)

    @Test
    fun floatMatrix() {
        val v = FloatArray(pw * ph) { 18f + it * 1e-4f }
        val m = assertNotNull(parse(frame(pw, ph, 0, 1, 0, v)))
        for (i in v.indices step 997) assertEquals(Math.round(v[i] * 1000), m[i])
    }

    @Test
    fun noLeadBytes() {
        val v = FloatArray(pw * ph) { 25f + (it % 7) }
        val m = assertNotNull(parse(frame(pw, ph, 0, 1, 0, v, lead = false)))
        assertEquals(25000, m[0]); assertEquals(26000, m[1])
    }

    @Test
    fun u16Kelvin() {
        // mode 1: u16 / scale + offset, read as kelvin when it averages above 150
        val v = FloatArray(pw * ph) { 3000f }                      // 300.0 K = 26.85 °C
        val m = assertNotNull(parse(frame(pw, ph, 1, 10, 0, v)))
        assertTrue(kotlin.math.abs(m[123] - 26850) <= 2, "read ${m[123]} m°C")
    }

    @Test
    fun landscapeIsTurnedClockwise() {
        // 160×120 from the camera: landscape (lx, ly) lands at portrait (119 − ly, lx)
        val v = FloatArray(160 * 120) { 20f }
        v[7 * 160 + 5] = 60f
        val m = assertNotNull(parse(frame(160, 120, 0, 1, 0, v)))
        assertEquals(60000, m[5 * pw + (119 - 7)])
        assertEquals(1, m.count { it == 60000 })
    }

    @Test
    fun zeroPixelsAreFilled() {
        // newer firmware: a few pixels arrive as exactly 0 — MIN pinned at 0.0 °C
        val v = FloatArray(pw * ph) { 22f }
        v[0] = 0f; v[500] = 0f; v[501] = 0f
        val m = assertNotNull(parse(frame(pw, ph, 0, 1, 0, v)))
        assertEquals(22000, m.min())
    }

    @Test
    fun largerModule() {
        // 2BDF:0102, 256×192: landscape turned clockwise to 192×256; not taken at the 4117's size
        val v = FloatArray(256 * 192) { 20f }
        v[7 * 256 + 5] = 60f
        val b = frame(256, 192, 0, 1, 0, v)
        val m = assertNotNull(Hik4117Source.frmiTemps(b, b.size, 7, 192, 256))
        assertEquals(192 * 256, m.size)
        assertEquals(60000, m[5 * 192 + (191 - 7)])
        assertNull(parse(b))
    }

    @Test
    fun calibratedFrame() {
        // 2BDF:0102, coding 8: 201,248 B — head 4636 + 4, u16 (°C + 50) × 64, then a YUY2 picture
        val px = 256 * 192
        val b = ByteBuffer.allocate(4640 + px * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 0x70827773); b.putInt(4, 4636); b.putInt(64, 256); b.putInt(68, 192)
        for (i in 0 until px) b.putShort(4640 + i * 2, ((20 + 50) * 64).toShort())
        b.putShort(4640 + (7 * 256 + 5) * 2, 5561)                     // 36.890625 °C
        val a = b.array()
        assertEquals(201_248, a.size)
        assertEquals(a.size, Hik4117Source.calibratedSize(a, 8, px))
        val m = assertNotNull(Hik4117Source.calibratedTemps(a, a.size, 192, 256))
        assertEquals(36_891, m[5 * 192 + (191 - 7)])
        assertEquals(px - 1, m.count { it == 20_000 })
        assertNull(Hik4117Source.calibratedTemps(a, 200_704, 192, 256))  // cut at the probe's size
        b.putInt(64, 0); b.putInt(68, 0)                               // the first one after the switch
        assertNull(Hik4117Source.calibratedTemps(a, a.size, 192, 256))
    }

    /** #111, a HIKMICRO Mini2 V2: 176,672 B, the same with an NV12 picture. */
    @Test
    fun nv12FrameOnlyWithTemperatures() {
        val px = 256 * 192
        val b = ByteBuffer.allocate(4640 + px * 2 + px * 3 / 2).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 0x70827773); b.putInt(4, 4636); b.putInt(20, 2); b.putInt(64, 256); b.putInt(68, 192)
        for (i in 0 until px) b.putShort(4640 + i * 2, ((20 + 50) * 64).toShort())
        b.putShort(4640 + (7 * 256 + 5) * 2, 5561)
        val a = b.array()
        assertEquals(176_672, a.size)
        assertTrue(Hik4117Source.isNv12Frame(a, a.size, px))
        assertTrue(Hik4117Source.isNv12Frame(a.copyOf(104), a.size, px))  // from the kept head alone
        assertEquals(36_891, assertNotNull(Hik4117Source.calibratedTemps(a, a.size, 192, 256, nv12 = true))[5 * 192 + (191 - 7)])
        assertNull(Hik4117Source.calibratedTemps(a, a.size, 192, 256))               // not confirmed
        assertNull(Hik4117Source.calibratedTemps(a, a.size - 2, 192, 256, nv12 = true))
        b.putInt(20, 1)                                                             // raw sensor values
        assertNull(Hik4117Source.calibratedTemps(a, a.size, 192, 256, nv12 = true))
        b.putInt(20, 0); b.putInt(64, 0); b.putInt(68, 0)
        assertNull(Hik4117Source.calibratedTemps(a, a.size, 192, 256, nv12 = true))  // no size
        b.putInt(88, 256); b.putInt(92, 192)
        assertNotNull(Hik4117Source.calibratedTemps(a, a.size, 192, 256, nv12 = true))
    }

    /** The temperatures alone, 98,440 B: the head's fields as a TC001 Mini really sends them
     *  (babs/tc001-mini-linux, MIT), with this camera's size. */
    @Test
    fun temperatureOnlyFrame() {
        val px = 256 * 192
        val b = ByteBuffer.allocate(136 + px * 2).order(ByteOrder.LITTLE_ENDIAN)
        for ((at, v) in listOf(0 to 0x70827773, 4 to 132, 8 to 6, 12 to px * 2 + 4, 16 to 2, 20 to 6642, 28 to 67558,
                               32 to 65542, 44 to 256, 48 to 192, 52 to px * 2 + 4, 56 to 25, 64 to 1, 68 to 1,
                               132 to 0xAABBCCDD.toInt())) b.putInt(at, v)
        for (i in 0 until px) b.putShort(136 + i * 2, ((20 + 50) * 64).toShort())
        b.putShort(136 + (7 * 256 + 5) * 2, 5561)
        val a = b.array()
        assertEquals(98_440, a.size)
        assertTrue(Hik4117Source.isTempOnlyVideo(4, 12305, px))
        for ((w, h) in listOf(256 to 344, 256 to 196, 256 to 360, 256 to 392, 256 to 192, 192 to 520))
            assertTrue(!Hik4117Source.isTempOnlyVideo(w, h, px))
        assertEquals(a.size, Hik4117Source.tempOnlySize(a, 8, px))
        val m = assertNotNull(Hik4117Source.tempOnlyTemps(a, a.size, 192, 256))
        assertEquals(36_891, m[5 * 192 + (191 - 7)])
        assertEquals(px - 1, m.count { it == 20_000 })
        assertNull(Hik4117Source.calibratedTemps(a, a.size, 192, 256))
        assertNull(Hik4117Source.tempOnlyTemps(a, a.size - 2, 192, 256))
        b.putInt(16, 1)                                                // raw sensor values
        assertNull(Hik4117Source.tempOnlyTemps(a, a.size, 192, 256))
        b.putInt(16, 2); b.putInt(132, 0)
        assertNull(Hik4117Source.tempOnlyTemps(a, a.size, 192, 256))
    }

    @Test
    fun notATemperatureFrame() {
        assertNull(parse(frame(100, 80, 0, 1, 0, FloatArray(100 * 80) { 20f })))           // wrong size
        assertNull(parse(frame(pw, ph, 0, 1, 0, FloatArray(pw * ph) { Float.NaN })))       // not °C-like
        val ok = frame(pw, ph, 0, 1, 0, FloatArray(pw * ph) { 20f })
        assertNull(Hik4117Source.frmiTemps(ok, ok.size - 10, 7))                         // cut short
    }

    /** A camera whose 2030 answers [reads] in turn (the last one for good), with 2031 answering [err]. */
    private fun switch(code: Int, err: Int, vararg reads: Int?): Hik4117Source.Companion.Switched {
        var n = 0
        var t = 0L
        return Hik4117Source.switchRange(code, { err }, { reads[minOf(n++, reads.size - 1)] }, clock = { t }, sleep = { t += it })
    }

    @Test
    fun rangeSwitchTakesTheCamerasWord() {
        assertEquals(Hik4117Source.Companion.Switched(0, 2, 1), switch(2, 0, 2))
        // #107: the range changed although 2031 answered with an error, or 2030 was silent for a while
        assertEquals(Hik4117Source.Companion.Switched(11, 2, 1), switch(2, 11, 3, 3, 2))
        assertEquals(Hik4117Source.Companion.Switched(-1, 2, 1), switch(2, -1, null, null, 2))
        // refused for good: at once when the code is not taken, else after two or three tries
        assertEquals(Hik4117Source.Companion.Switched(4, 3, 1), switch(1, 4, 3))
        assertEquals(Hik4117Source.Companion.Switched(11, 3, 2), switch(2, 11, 3))
        assertEquals(Hik4117Source.Companion.Switched(0, 3, 3), switch(2, 0, 3))
        // no answer is not a success
        assertEquals(-1, switch(2, 0, null).now)
    }

    /** #108: after "protocol exception" the camera is left alone for a while, then asked once more. */
    @Test
    fun refusedSwitchIsLeftAlone() {
        var t = 0L
        var range = 3
        val sentAt = ArrayList<Long>(); val askedAt = ArrayList<Long>()
        val r = Hik4117Source.switchRange(2,
            { sentAt += t; if (t < 6000) 11 else { range = 2; 1 } }, { askedAt += t; range },
            quietMs = 5000, clock = { t }, sleep = { t += it })
        assertEquals(Hik4117Source.Companion.Switched(1, 2, 2), r)
        assertTrue(sentAt[1] - askedAt.last { it < sentAt[1] } >= 5000, "$sentAt $askedAt")
    }

    /** #109: "busy" at first and refused when sent again: that one is left alone and retried too. */
    @Test
    fun refusedAtTheSecondSendIsRetried() {
        var t = 0L
        var range = 2
        val sentAt = ArrayList<Long>(); val askedAt = ArrayList<Long>()
        val r = Hik4117Source.switchRange(3,
            { sentAt += t; when (sentAt.size) { 1 -> 1; 2 -> 11; else -> { range = 3; 1 } } }, { askedAt += t; range },
            quietMs = 6000, clock = { t }, sleep = { t += it })
        assertEquals(Hik4117Source.Companion.Switched(1, 3, 3), r)
        assertTrue(sentAt[2] - askedAt.last { it < sentAt[2] } >= 6000, "$sentAt $askedAt")
        // #109: refused up to 7.8 s after the one before, never from 11 s on
        assertTrue(Hik4117Source.RANGE_GAP_MS >= 11_000)
    }

    @Test
    fun onlyTheNewestChoiceWaits() {
        val q = LatestOnly<String>()
        assertTrue(q.offer("low")); assertEquals("low", q.take())
        assertTrue(!q.offer("high") && !q.offer("low") && q.waiting)
        assertEquals("low", q.take()); assertTrue(q.busy && !q.waiting)
        assertNull(q.take()); assertTrue(!q.busy)
        assertTrue(q.offer("high")); q.clear(); assertTrue(!q.busy && !q.waiting)
    }

    @Test
    fun rangeLinesAreKept() {
        var log = ""
        for (i in 1..24) log = Hik4117Source.keepLine(log, "line $i")
        assertEquals((5..24).map { "line $it" }, log.lines())
    }
}
