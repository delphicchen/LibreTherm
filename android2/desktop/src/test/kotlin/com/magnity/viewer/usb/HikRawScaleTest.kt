package com.magnity.viewer.usb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** °C from the raw frames of a HIKMICRO Mini2 V2 (#111). */
class HikRawScaleTest {
    private val px = 256 * 192
    private val info = 340 * 512

    /** A 256x344 frame: [raw] per landscape pixel, and the camera's readings [words] after the marks. */
    private fun frame(words: IntArray, raw: (Int) -> Int): ByteArray {
        val b = ByteBuffer.allocate(HikRawScale.LEN).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until px) b.putShort(i * 2, raw(i).toShort())
        b.putInt(193 * 512, 0xAABBCCDD.toInt()); b.putInt(193 * 512 + 4, 192); b.putInt(193 * 512 + 8, 256)
        b.putShort(info, 0xFFFF.toShort()); b.putShort(info + 2, 0xEEEE.toShort())
        words.forEachIndexed { i, w -> b.putShort(info + 4 + i * 2, w.toShort()) }
        return b.array()
    }

    private fun code(c: Double) = ((c + 50) * 64).roundToInt()
    private fun words(hi: Double, lo: Double, rawHi: Int, rawLo: Int) =
        intArrayOf(code(hi), 0, 0, code(lo), 0, 0, code(lo), code(lo), 0, 255, 255, 0, 0, rawHi, rawLo)

    private val centre = 95 * 256 + 127
    private fun at(x: Int, y: Int) = x * 192 + (191 - y)           // landscape (x, y) in the turned picture

    /** The readings of laurian79's two frames, and the raw value at the centre of each. */
    @Test
    fun theCamerasOwnReadingsComeBack() {
        for ((w, mid) in listOf(
            intArrayOf(4902, 690, 937, 4170, 47, 251, 4515, 4458, 602, 255, 255, 245, 25, 5336, 5045) to 5157,
            intArrayOf(5038, 956, 1000, 4184, 400, 361, 4515, 4495, 417, 255, 255, 247, 23, 5464, 5116) to 5240)) {
            val b = frame(w) { if (it == 0) w[13] else if (it == 1) w[14] else mid }
            val m = assertNotNull(HikRawScale().temps(b, b.size))
            assertEquals(px, m.size)
            fun c(v: Int) = v * 1000.0 / 64 - 50_000
            assertTrue(abs(m[at(0, 0)] - c(w[0])) < 20, "max ${m[at(0, 0)]}")
            assertTrue(abs(m[at(1, 0)] - c(w[3])) < 20, "min ${m[at(1, 0)]}")
            assertTrue(abs(m[at(127, 95)] - c(w[7])) < 150, "centre ${m[at(127, 95)]} against ${c(w[7])}")
        }
    }

    @Test
    fun turnedClockwise() {
        val b = frame(words(40.0, 20.0, 5800, 5200)) { if (it == 7 * 256 + 5) 5800 else 5200 }
        val m = assertNotNull(HikRawScale().temps(b, b.size))
        assertTrue(abs(m[5 * 192 + (191 - 7)] - 40_000) < 20)
        assertEquals(1, m.count { it > 30_000 })
    }

    /** Raw values that follow the power, with something hot: right in between too, where a straight line is not. */
    @Test
    fun hotScene() {
        fun raw(c: Double) = (3650 + 197_400 * HikRawScale.power(c.toFloat())).roundToInt()
        val b = frame(words(300.0, 20.0, raw(300.0), raw(20.0))) {
            when (it) { 0 -> raw(300.0); 1 -> raw(100.0); 2 -> raw(37.0); else -> raw(20.0) } }
        val m = assertNotNull(HikRawScale().temps(b, b.size))
        for ((x, c) in listOf(0 to 300_000, 1 to 100_000, 2 to 37_000, 3 to 20_000))
            assertTrue(abs(m[at(x, 0)] - c) < 100, "${m[at(x, 0)]} for $c")
    }

    /** Two points nearly the same say nothing of the gain: the one learnt before stays, and the
     *  hand that comes in before the next readings is not hundreds of degrees. */
    @Test
    fun flatSceneKeepsTheGain() {
        val s = HikRawScale()
        frame(words(36.0, 20.0, 5630, 5170)) { 5170 }.let { assertNotNull(s.temps(it, it.size)) }
        val wall = frame(words(20.25, 20.0, 5173, 5171)) { if (it == 0) 5630 else 5172 }     // 2 counts, really 6
        val m = assertNotNull(s.temps(wall, wall.size))
        assertTrue(abs(m[at(9, 9)] - 20_125) < 60, "wall ${m[at(9, 9)]}")
        assertTrue(m[at(0, 0)] in 34_500..37_000, "hand ${m[at(0, 0)]}")
        // flat from the start: a plausible gain all the same
        val f = assertNotNull(HikRawScale().temps(wall, wall.size))
        assertTrue(f[at(0, 0)] in 33_000..39_000, "hand ${f[at(0, 0)]}")
        // one value everywhere
        val even = frame(words(20.0, 20.0, 5172, 5172)) { 5172 }
        assertTrue(abs(assertNotNull(s.temps(even, even.size))[0] - 20_000) < 20)
    }

    @Test
    fun onlyWithReadings() {
        val s = HikRawScale()
        val none = frame(IntArray(15)) { 5172 }
        assertNull(s.temps(none, none.size))                               // the first ones are empty
        val b = frame(words(36.0, 20.0, 5630, 5170)) { 5170 }
        assertNotNull(s.temps(b, b.size))
        assertNotNull(s.temps(none, none.size))                            // empty later: the last ones stay
        assertEquals(1, s.readings)
        assertNotNull(s.temps(b, b.size)); assertEquals(1, s.readings)     // the same ones again
        assertNull(HikRawScale().temps(b, b.size - 512))                   // cut
        assertNull(HikRawScale().temps(b.copyOf().also { it[info] = 0 }, b.size))
        assertNull(HikRawScale().temps(b.copyOf().also { it[193 * 512] = 0 }, b.size))
    }

    /** Its 2077 and 2030 answers: it lists −20…150 and 100…400, runs at −20…550 and refuses the first. */
    @Test
    fun aRangeThatIsNotListed() {
        val basic = ByteArray(80).also { b ->
            b[6] = 2
            for (k in 0..3) { b[0x34 + k] = (6500 shr 8 * k).toByte(); b[0x38 + k] = (800 shr 8 * k).toByte() }
        }
        assertEquals(-20f..550f, Hik4117Source.currentSpan(basic))
        // a JS-P20 leaves them empty: its switch stays
        assertNull(Hik4117Source.currentSpan(ByteArray(80)))
        assertNull(Hik4117Source.currentSpan(ByteArray(20)))
        assertNull(Hik4117Source.currentSpan(null))
    }

    @Test fun cameraKeepsItsOwnEmissivity() {
        assertEquals(0.97f, Hik4117Source.basicEmissivity(ByteArray(80).also { it[16] = 97 }))
        assertEquals(1f, Hik4117Source.basicEmissivity(ByteArray(80).also { it[16] = 100 }))
        // left empty, out of range, or cut short: the viewer's own is shown
        assertNull(Hik4117Source.basicEmissivity(ByteArray(80)))
        assertNull(Hik4117Source.basicEmissivity(ByteArray(80).also { it[17] = 1 }))
        assertNull(Hik4117Source.basicEmissivity(ByteArray(12)))
    }
}
