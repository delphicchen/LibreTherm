package com.magnity.viewer.usb

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ThermalMasterProtocol / TmFrameAssembler on synthetic frames (P3_PROTOCOL.md layout). */
class ThermalMasterProtocolTest {
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test fun commandsMatchTheCapturedBytes() {
        // jvdillon/p3-ir-camera, P3_PROTOCOL.md "Pre-computed Commands (with CRC)"
        assertContentEquals(hex("012f81000000000000000000010000004930"), ThermalMasterProtocol.START_STREAM.bytes())
        assertContentEquals(hex("012f41000100000000000000000000004939"), ThermalMasterProtocol.GAIN_HIGH.bytes())
        assertContentEquals(hex("01364300000000000000000000000000cd0b"), ThermalMasterProtocol.SHUTTER.bytes())
        assertContentEquals(hex("0101810001000000000000001e0000004f90"), ThermalMasterProtocol.READ_NAME.bytes())
        assertContentEquals(hex("0101810002000000000000000c0000001f63"), ThermalMasterProtocol.READ_VERSION.bytes())
    }

    @Test fun rawIsSixtyFourthsOfAKelvin() {
        val lut = ThermalMasterProtocol.lut(1f)
        assertEquals(23725, lut[19000])                       // the README's example: 23.725 °C
        assertEquals(-273150, lut[0])
        // a surface warmer than the surroundings reads warmer at a lower emissivity
        assertTrue(ThermalMasterProtocol.lut(0.9f)[19200] > lut[19200])
        assertEquals("P3", ThermalMasterProtocol.text(byteArrayOf(0x50, 0x33, 0, 0x41)))
    }

    private val w = 8
    private val h = 6

    /** One frame: start marker, picture rows (all 0x11), 2 metadata rows, temperature rows
     *  (word = 100·row + column), end marker with counter 1 = [c1] and counter 3 = [cnt3]. */
    private fun frame(c1: Int, cnt3: Int): ByteArray {
        val m = ThermalMasterProtocol.MARKER
        val b = ByteArray(2 * (2 * h + 2) * w + 2 * m)
        fun marker(at: Int, sync: Int) {
            b[at] = 12; b[at + 1] = sync.toByte()
            for (i in 0 until 4) b[at + 2 + i] = (c1 shr (8 * i)).toByte()
            b[at + 10] = cnt3.toByte(); b[at + 11] = (cnt3 shr 8).toByte()
        }
        marker(0, 0x8c)
        var o = m
        repeat(h * w) { b[o] = 0x11; o += 2 }
        o += 2 * 2 * w
        for (r in 0 until h) for (c in 0 until w) {
            val v = 100 * r + c
            b[o] = v.toByte(); b[o + 1] = (v shr 8).toByte(); o += 2
        }
        marker(o, 0x8e)
        return b
    }

    /** Feeds [f] as the camera does: everything but the end marker in [chunk]-byte reads,
     *  then the end marker alone. Returns what the last read gave. */
    private fun feed(a: TmFrameAssembler, f: ByteArray, chunk: Int): Boolean {
        val body = f.size - ThermalMasterProtocol.MARKER
        var p = 0
        while (p < body) {
            val n = minOf(chunk, body - p)
            assertFalse(a.add(f.copyOfRange(p, p + n), n))
            p += n
        }
        return a.add(f.copyOfRange(body, f.size), ThermalMasterProtocol.MARKER)
    }

    @Test fun assemblesAFrameAndReadsTheTemperatureRows() {
        val a = TmFrameAssembler(w, h)
        assertTrue(feed(a, frame(1, 0), 64))
        val out = IntArray(w * h)
        a.temps(IntArray(65536) { it }, out)
        for (r in 0 until h) for (c in 0 until w) assertEquals(100 * r + c, out[r * w + c])
        assertEquals(1, a.frames)
        assertEquals(0, a.resyncs)
    }

    @Test fun findsTheNextFrameAfterJoiningMidway() {
        val a = TmFrameAssembler(w, h)
        val f = frame(7, 40)
        // the tail of a frame, then its end marker: thrown away
        assertFalse(a.add(f.copyOfRange(100, 164), 64))
        assertFalse(a.add(f.copyOfRange(f.size - 12, f.size), 12))
        assertTrue(a.resyncs > 0)
        assertTrue(feed(a, frame(8, 80), 1000))
        assertEquals(1, a.frames)
    }

    @Test fun rejectsMismatchedMarkersAndCountsDroppedFrames() {
        val a = TmFrameAssembler(w, h)
        val bad = frame(3, 0).also { it[it.size - 12 + 2] = 99 }
        assertFalse(feed(a, bad, 4096))
        assertEquals(0, a.frames)
        assertTrue(feed(a, frame(4, 0), 4096))
        assertTrue(feed(a, frame(5, 120), 4096))       // +120 = this frame and two lost ones
        assertEquals(2, a.dropped)
        val b = TmFrameAssembler(w, h)
        assertTrue(feed(b, frame(1, 2030), 4096))
        assertTrue(feed(b, frame(2, 22), 4096))        // wraps at 2048: +40, none lost
        assertEquals(0, b.dropped)
    }
}
