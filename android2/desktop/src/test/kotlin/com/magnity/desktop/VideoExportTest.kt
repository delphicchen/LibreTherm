package com.magnity.desktop

import java.io.File
import java.nio.ByteBuffer
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.exp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "Export as MP4": the open recording as a video of what the window shows ([Export.video]). */
class VideoExportTest {
    private val w = 64; private val h = 48
    private val look = Look(sr = false, denoise = false)
    private val marks = Overlay(emptyList(), emptyList(), null)
    private fun temp(ext: String) = File.createTempFile("ltvideo", ext).apply { deleteOnExit() }

    /** A warm spot drifting to the right. */
    private fun recording(n: Int): File = temp(".mgt").also { f ->
        MgtWriter(f, w, h).use { m ->
            repeat(n) { i ->
                m.add(FloatArray(w * h) { p -> val x = p % w - 20f - i; val y = p / w - 24f; 22f + 12f * exp(-(x * x + y * y) / 60f) })
                Thread.sleep(40)
            }
        }
    }

    /** Pictures in the MP4: the count of its sample size table. */
    private fun pictures(f: File): Int {
        val b = f.readBytes(); val at = String(b, Charsets.ISO_8859_1).indexOf("stsz")
        assertTrue(at > 0, "no stsz in ${b.size} B")
        return ByteBuffer.wrap(b, at + 12, 4).int
    }

    @Test fun everyFrameAndTheInBetweenOnes() {
        val src = recording(8); var seen = 0f
        val plain = temp(".mp4")
        assertEquals(8, Export.video(plain, src, look, marks, null, { seen = it }, { false }))
        assertEquals(8, pictures(plain)); assertEquals(1f, seen)
        val twice = temp(".mp4")
        assertEquals(15, Export.video(twice, src, look.copy(interp = true), marks, null, {}, { false }))
        assertEquals(15, pictures(twice))
    }

    @Test fun cancelledLeavesNoFile() {
        val to = temp(".mp4"); var k = 0
        assertFailsWith<CancellationException> { Export.video(to, recording(6), look, marks, null, {}, { ++k > 3 }) }
        assertFalse(to.exists())
    }

    @Test fun anInBetweenPictureKeepsTheNewerFramesReadouts() {
        MgtFile(recording(2)).use { m ->
            val rn = Renderer(); val a = rn.render(m, 0, look); val b = rn.render(m, 1, look)
            val mid = Interp().between(a, b)!!
            assertEquals((a.tMs + b.tMs) / 2, mid.tMs); assertEquals(b.max, mid.max); assertEquals(b.maxPos, mid.maxPos)
            assertFalse(mid.argb.contentEquals(b.argb)); assertFalse(mid.argb.contentEquals(a.argb))
            assertEquals(null, Interp().between(b, a))
        }
    }
}
