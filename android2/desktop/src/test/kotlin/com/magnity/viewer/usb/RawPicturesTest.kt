package com.magnity.viewer.usb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RawPicturesTest {
    private fun read(b: ByteArray): Map<String, ByteArray> = ZipInputStream(ByteArrayInputStream(b)).use { z ->
        generateSequence { z.nextEntry }.associate { it.name to z.readBytes() }
    }

    @Test
    fun framesComeBackAsTheyWere() {
        val out = ByteArrayOutputStream()
        val frames = List(5) { k -> ByteArray(X3Frames.W * X3Frames.H) { (it * 7 + k * 31).toByte() } }
        RawPictures(out, X3Frames.W, X3Frames.H).apply {
            frames.forEachIndexed { k, f -> assertTrue(add(f, 33L * k)) }
            finish("a test")
        }
        val z = read(out.toByteArray())
        assertEquals(setOf("frames.y8", "times.txt", "info.txt"), z.keys)
        assertContentEquals(frames.reduce { a, b -> a + b }, z["frames.y8"])
        assertEquals("0\n33\n66\n99\n132\n", String(z.getValue("times.txt")))
        assertTrue(String(z.getValue("info.txt")).startsWith("384 x 288, 5 frames"))
    }

    @Test
    fun staysUnderTheLimitAndReadable() {
        val out = ByteArrayOutputStream()
        val r = Random(1)
        val w = RawPictures(out, 100, 100, maxBytes = 300_000)
        while (w.add(ByteArray(10_000).also { r.nextBytes(it) }, 0)) assertFalse(w.frames > 100)     // noise: nothing to gain by packing
        w.finish("")
        assertTrue(out.size() in 150_000..300_000)
        assertEquals(w.frames * 10_000, read(out.toByteArray()).getValue("frames.y8").size)
    }

    @Test
    fun lumaIsEveryOtherByte() {
        val b = ByteArray(X3Frames.BYTES) { if (it % 2 == 0) (it / 2).toByte() else 127 }
        assertContentEquals(ByteArray(X3Frames.W * X3Frames.H) { it.toByte() }, X3Frames.luma(b))
    }
}
