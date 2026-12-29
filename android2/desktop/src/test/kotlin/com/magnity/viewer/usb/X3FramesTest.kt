package com.magnity.viewer.usb

import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the Thermal Master X3's 384×290 frame is taken for (issue #99), and the 0102's range byte. */
class X3FramesTest {
    private val n = X3Frames.W * X3Frames.STREAM_H * 2

    private fun frame(f: (Int) -> Int): ByteArray {
        val b = ByteArray(n) { 0xff.toByte() }                  // info rows: not zero
        for (i in 0 until X3Frames.W * X3Frames.H) { val v = f(i); b[2 * i] = v.toByte(); b[2 * i + 1] = (v shr 8).toByte() }
        return b
    }
    private fun scene(i: Int) = 25.0 + 10 * sin(i / 5000.0)     // °C

    @Test
    fun greyPictureIsNotTemperatures() {
        val b = frame { (it * 7 % 180) or ((if (it % 2 == 0) 127 else 130) shl 8) }
        assertEquals(X3Frames.Kind.PICTURE, X3Frames.look(b, n).kind)
    }

    @Test
    fun colouredPictureIsNotTemperatures() {
        val b = frame { 90 or ((if (it % 2 == 0) 60 else 200) shl 8) }
        assertEquals(X3Frames.Kind.PICTURE, X3Frames.look(b, n).kind)
    }

    @Test
    fun bothScalesReadTheSameScene() {
        for (div in listOf(64, 16)) {
            val b = frame { ((scene(it) + 273.15) * div).toInt() }
            val l = X3Frames.look(b, n)
            assertEquals(X3Frames.Kind.TEMPS, l.kind)
            assertEquals(div, l.div)
            val t = X3Frames.temps(b, div)
            for (i in t.indices step 911) assertTrue(abs(t[i] / 1000.0 - scene(i)) < 1.1 / div, "$div $i")
        }
    }

    @Test
    fun emptyFlatAndShortFramesAreNeither() {
        assertEquals(X3Frames.Kind.OTHER, X3Frames.look(frame { 0 }, n).kind)
        assertEquals(X3Frames.Kind.OTHER, X3Frames.look(frame { 19000 }, n).kind)       // one value everywhere
        assertEquals(X3Frames.Kind.OTHER, X3Frames.look(ByteArray(n), 1000).kind)
        assertEquals(X3Frames.Kind.OTHER, X3Frames.look(frame { 2000 + it % 500 }, n).kind)   // raw detector counts
    }

    @Test
    fun darkPictureIsStretched() {
        val g = X3Frames.grey(frame { (2 + it % 12) or (128 shl 8) })
        assertEquals(0, g.minOf { it and 0xff })
        assertEquals(255, g.maxOf { it and 0xff })
        assertTrue(g.all { it ushr 24 == 0xff && (it and 0xff) == (it shr 8 and 0xff) })
    }

    @Test
    fun roughDegreesMeetTheMakersApp() {
        for ((answer, app) in listOf(165.8f to 9.3f, 212.8f to 24.9f, 267.0f to 42f, 338.1f to 63.5f, 413.3f to 84f))
            assertEquals(app, X3Frames.rough(answer), 1.3f)
        assertTrue(X3Frames.rough(74.5f) < X3Frames.ROUGH_FROM)          // the ice pack: said to be less sure
    }

    @Test
    fun onlyTheRangeByteChanges() {
        val b = ByteArray(60) { (it + 3).toByte() }.also { it[0] = 0 }
        val w = Hik4117Source.withRange(b, 2)
        assertEquals(1, w[0]); assertEquals(2, w[6])
        assertEquals(listOf(0, 6), b.indices.filter { b[it] != w[it] })
        assertEquals(9, b[6])                                    // the one read is untouched
    }

    /** The 夜猫 JS's own answers (#105): 112 bytes, only the bits say which ranges there are. */
    @Test
    fun rangesOfTheOlderFirmware() {
        val b = ("03 00 00 00 d0 07 00 00 20 03 00 00 f8 2a 00 00 00 00 00 00 f8 2a 00 00 e8 03 00 00 64 00 00 00 01 00 00 00 " +
            "ac 26 00 00 1e 00 00 00 01 01 01 01 07 01 b8 0b 00 00 00 00 00 00 08 07 00 00 58 02 00 00 07 01 03 01 64 19 00 00 " +
            "20 03 00 00 64 19 00 00 20 03 00 00 01 00 00 00 01 00 01 dd 05 20 00 01 02 00 00 00 b0 04 a5 a5 a5 a5 30 21 0a 20")
            .split(" ").map { it.toInt(16).toByte() }.toByteArray()
        val r = Hik4117Source.parseRanges(b)
        assertEquals(listOf(Triple(2, -20, 150), Triple(3, 0, 550)), r.map { Triple(it.id, it.lowC, it.highC) })
        assertEquals(0, Hik4117Source.parseRanges(b.copyOf().also { it[0] = 32 }).size)   // °F only: not one we know
        assertEquals(listOf(1, 2), Hik4117Source.parseRanges(b, now = 1).map { it.id })   // a camera that is at 1
        // #106: at 3 by its own app's hot range, its °C fields empty
        val hot = basic(code = 3, lo = -100, hi = -100)
        val (hi, lo) = Hik4117Source.gainRanges(Hik4117Source.byCurrent(Hik4117Source.parseRanges(b, now = 3), hot))!!
        assertEquals(2 to 3, hi.id to lo.id)
        // what 2030 says of the range in use settles which code is which
        val basic = basic(code = 2, lo = 0, hi = 550)
        assertEquals(listOf(3, 2), Hik4117Source.byCurrent(r, basic).map { it.id })
        assertEquals(listOf(2, 3), Hik4117Source.byCurrent(r, basic(code = 2, lo = -20, hi = 150)).map { it.id })
        assertEquals(listOf(2, 3), Hik4117Source.byCurrent(r, basic(code = 2, lo = 0, hi = 400)).map { it.id })   // unknown: as listed
        assertEquals("code 2 · 0.0…550.0 °C · switches by itself: 1", Hik4117Source.rangeState(basic))
        // written with the camera's own switching off, and nothing else changed
        val w = Hik4117Source.withRange(basic, 1)
        assertEquals(listOf(6, 0x44), basic.indices.filter { basic[it] != w[it] })
        assertEquals(0, w[0x44]); assertEquals(1, Hik4117Source.withRange(basic, 1, 1)[0x44])
    }

    /** A 2030 answer, 69 bytes. */
    private fun basic(code: Int, lo: Int, hi: Int) = ByteArray(69).also { b ->
        b[0] = 1; b[6] = code.toByte(); b[0x44] = 1
        for (k in 0..3) { b[0x34 + k] = ((hi + 100) * 10 shr 8 * k).toByte(); b[0x38 + k] = ((lo + 100) * 10 shr 8 * k).toByte() }
    }

    /** An answer to 2077 listing [r] as {code, low, high}. */
    private fun caps(vararg r: IntArray, change: Int = 2) = ByteArray(0x1fc).also { b ->
        b[0x5d] = r.size.toByte(); b[0xb8] = change.toByte()
        r.forEachIndexed { i, (id, lo, hi) ->
            val o = 0x5e + 9 * i
            b[o] = id.toByte()
            for (k in 0..3) { b[o + 1 + k] = (hi shr 8 * k).toByte(); b[o + 5 + k] = (lo shr 8 * k).toByte() }
        }
    }

    @Test
    fun rangesComeFromTheCamera() {
        val r = Hik4117Source.parseRanges(caps(intArrayOf(3, 0, 400), intArrayOf(2, -20, 150)))
        val (hi, lo) = Hik4117Source.gainRanges(r)!!
        assertEquals(listOf(2, -20, 150), listOf(hi.id, hi.lowC, hi.highC))
        assertEquals(listOf(3, 0, 400), listOf(lo.id, lo.lowC, lo.highC))
    }

    @Test
    fun noSwitchWithoutTwoSaneRanges() {
        val two = arrayOf(intArrayOf(1, -20, 150), intArrayOf(2, 0, 400))
        assertEquals(0, Hik4117Source.parseRanges(caps(*two, change = 1)).size)       // cannot be changed
        assertEquals(0, Hik4117Source.parseRanges(ByteArray(40)).size)                // short
        assertEquals(0, Hik4117Source.parseRanges(ByteArray(0x1fc)).size)             // zeros
        assertEquals(0, Hik4117Source.parseRanges(caps(two[0], intArrayOf(1, 0, 400))).size)
        assertEquals(0, Hik4117Source.parseRanges(caps(intArrayOf(1, 800, 2500))).size)   // not °C
        assertEquals(null, Hik4117Source.gainRanges(Hik4117Source.parseRanges(caps(two[0]))))
    }

    @Test
    fun serialNumberStaysOutOfReports() {
        assertEquals("APP  20012 BUILD 20250207 | FPGA 444404 BUILD 20250207 | 2.0 | FSYAB*** | *** | HM-TM32-3RG/T20240904AACHAB***",
            Hik4117Source.maskSerial("APP  20012 BUILD 20250207 | FPGA 444404 BUILD 20250207 | 2.0 | FSYAB1234567 | 0123456789 | HM-TM32-3RG/T20240904AACHAB1234567"))
    }

    /** The picture's brightness reaches the palette as it is, whatever the colour bytes say. */
    @Test
    fun brightnessIsTheGreyLevelsInTenths() {
        val b = frame { (it * 7 % 256) or ((if (it % 2 == 0) 127 else 130) shl 8) }
        val f = X3Frames.brightness(b)
        assertEquals(X3Frames.W * X3Frames.H, f.size)
        for (i in f.indices step 97) assertEquals((i * 7 % 256) / 10f, f[i], 1e-4f)
    }
}
