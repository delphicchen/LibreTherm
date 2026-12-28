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
    fun onlyTheRangeByteChanges() {
        val b = ByteArray(60) { (it + 3).toByte() }.also { it[0] = 0 }
        val w = Hik4117Source.withRange(b, 2)
        assertEquals(1, w[0]); assertEquals(2, w[6])
        assertEquals(listOf(0, 6), b.indices.filter { b[it] != w[it] })
        assertEquals(9, b[6])                                    // the one read is untouched
    }
}
