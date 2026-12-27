package com.magnity.desktop

import com.magnity.desktop.UvcRaw.Format
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The UVC cameras: which format is read, how it becomes temperatures, and [RawFrames]. */
class UvcCameraTest {
    private val x3 = listOf(Format("YUYV", 384, 290), Format("YUYV", 384, 578))   // the order Windows lists them in

    /** A frame of [size] bytes with u16 [scale]ths of a kelvin from byte [at]. */
    private fun frame(size: Int, at: Int, count: Int, scale: Int, c: (Int) -> Float): ByteArray {
        val b = ByteArray(size) { 0x7f }
        for (i in 0 until count) {
            val v = ((c(i) + 273.15f) * scale).toInt()
            b[at + 2 * i] = v.toByte(); b[at + 2 * i + 1] = (v shr 8).toByte()
        }
        return b
    }
    private fun x3Frame(scale: Int, c: (Int) -> Float) = frame(X3_BYTES, 0, 384 * 288, scale, c)
    /** The Tiny2C's: picture, 2 info rows, then temperatures. */
    private fun tinyFrame(c: (Int) -> Float) = frame(256 * 386 * 2, 256 * 194 * 2, 256 * 192, 64, c)

    @Test fun picksTheThermalLayout() {
        assertEquals(Format("YUYV", 384, 290), CameraKind.pick(x3))
        assertEquals(Format("YUYV", 384, 290), CameraKind.pick(x3.reversed()), "384x578 blocks the camera")
        assertEquals(CameraKind.X3, CameraKind.of(CameraKind.pick(x3)!!))
        assertEquals(CameraKind.TINY2C, CameraKind.of(Format("YUYV", 256, 386)))
        assertEquals(Format("YUYV", 320, 240), CameraKind.pick(listOf(Format("MJPG", 160, 120), Format("YUYV", 640, 480), Format("YUYV", 320, 240))))
    }

    @Test fun readsX3Temperatures() {
        val truth = { i: Int -> 15f + i % 384 * 0.05f + i / 384 * 0.02f }
        for (scale in listOf(64, 16)) {
            val out = FloatArray(384 * 288); val b = x3Frame(scale, truth)
            assertTrue(CameraKind.X3.decode(b, b.size, 384, 288, out))
            for (i in out.indices) assertTrue(abs(out[i] - truth(i)) <= 1f / scale + 1e-3f, "1/$scale K, pixel $i: ${out[i]} for ${truth(i)}")
            assertFalse(CameraKind.X3.decode(b, 384 * 288 * 2 - 2, 384, 288, out))
        }
    }

    /** [y], and colour: [u] and [v] by turns, as YUYV has them. */
    private fun picture(u: Int, v: Int, y: (Int) -> Int) = ByteArray(X3_BYTES) { k ->
        if (k % 2 == 0) y(k / 2).toByte() else (if (k % 4 == 1) u else v).toByte()
    }

    @Test fun tellsX3PictureFromTemperatures() {
        val n = 384 * 288
        assertTrue(CameraKind.isPicture(picture(128, 128) { it % 251 }, n), "grey")
        assertTrue(CameraKind.isPicture(picture(90, 170) { it % 251 }, n), "coloured")
        val noise = java.util.Random(1)
        assertFalse(CameraKind.isPicture(x3Frame(64) { 25f + 0.1f * noise.nextGaussian().toFloat() }, n), "a wall")
        assertFalse(CameraKind.isPicture(x3Frame(64) { if (it % 384 / 48 % 2 == 0) -15f else 180f }, n), "hard hot and cold edges")
        assertFalse(CameraKind.isPicture(x3Frame(64) { 25f }, n), "the shutter")

        val s = source(object : UvcRaw.Reader {
            override fun read(buf: ByteArray, timeoutMs: Int): Int { val p = picture(128, 128) { it % 251 }; p.copyInto(buf); return p.size }
            override fun close() {}
        })
        val t = s.next(50)!!
        repeat(60) { assertEquals(S.pictureOnly, s.warning, "frame $it"); s.next(50) }
        assertEquals(10f + 5 / 8f, t[5])
    }

    private class Fake(val len: Int, val fps: Int, val hang: Boolean = false) : UvcRaw.Reader {
        var closed = false; private var k = 0
        override fun read(buf: ByteArray, timeoutMs: Int): Int {
            if (hang) { Thread.sleep(60_000); return 0 }
            Thread.sleep(1000L / fps)
            buf.fill((k++).toByte(), 0, len); return len
        }
        override fun close() { closed = true }
    }

    private val x3Dev = UvcRaw.Device("x", "Camera", x3)
    private fun source(r: UvcRaw.Reader, startMs: Long = 8000) = UvcSource(x3Dev, Format("YUYV", 384, 290), { r }, startMs)
    private fun failure(s: UvcSource): String { while (true) try { s.next(50) } catch (e: java.io.IOException) { return e.message!! } }

    /** Issue #99: a black picture must come with its reason. */
    @Test fun saysWhyThereIsNoPicture() {
        val silent = object : UvcRaw.Reader {
            override fun read(buf: ByteArray, timeoutMs: Int): Int { Thread.sleep(timeoutMs.toLong()); return 0 }
            override fun close() {}
        }
        assertEquals(S.noFrames(1), failure(source(silent, 1000)))
        assertEquals(S.wrongFrames(384 * 145 * 2, X3_BYTES), failure(source(Fake(384 * 145 * 2, 100), 300)))
        // unplugged after 3 frames
        val gone = object : UvcRaw.Reader {
            val f = Fake(X3_BYTES, 200); var k = 0
            override fun read(buf: ByteArray, timeoutMs: Int) = if (k++ < 3) f.read(buf, timeoutMs) else throw java.io.IOException("ReadSample 0xC00D3EA2")
            override fun close() {}
        }
        assertEquals("ReadSample 0xC00D3EA2 · " + S.afterFrames(3), failure(source(gone)))
    }

    @Test fun saysWhenTheTemperatureRowsAreEmpty() {
        val empty = tinyFrame { -273.15f }
        val real = tinyFrame { i -> 20f + i % 256 * 0.05f }
        var now = empty
        val s = UvcSource(x3Dev, Format("YUYV", 256, 386), { object : UvcRaw.Reader {
            override fun read(buf: ByteArray, timeoutMs: Int): Int { now.copyInto(buf); return now.size }
            override fun close() {}
        } })
        repeat(24) { s.next(50) }
        assertEquals(null, s.warning)
        s.next(50)
        assertEquals(S.flatFrames(0), s.warning)
        assertTrue("u16 0…0, picture 32639…32639" in s.diag(), s.diag())
        now = real; s.next(50)
        assertEquals(null, s.warning)
    }

    @Test fun listsACameraThatDoesNotAnswer() {
        val dead = UvcRaw.Device("y", "Camera", emptyList(), "opening it 0x8007001F")
        val stale = UvcRaw.Device("z", "Camera", x3, "opening it 0x8007001F")
        val l = UvcSource.choices(listOf(dead, x3Dev, stale))
        assertEquals(listOf("Thermal Master X3", "Thermal Master X3", "Camera"), l.map { it.title })
        assertFalse("0x8007001F" in l[0].detail); assertTrue("0x8007001F" in l[1].detail); assertTrue("0x8007001F" in l[2].detail)
        assertEquals(null, l[2].uvc)
        assertEquals(S.cameraNoAnswer(dead.problem!!), runCatching { l[2].open() }.exceptionOrNull()?.message)
    }

    @Test fun savesRawFramesOfEveryFormat() {
        val f = File.createTempFile("raw", ".zip").apply { deleteOnExit() }
        val dev = UvcRaw.Device("\\\\?\\usb#vid_3474&pid_0020&mi_00#7&SERIAL#{x}", "Camera",
                                x3 + listOf(Format("MJPG", 1280, 720), Format("YUYV", 640, 480), Format("NV12", 800, 600), Format("YUYV", 320, 240)))
        assertEquals("3474:0020", dev.usbId)
        val ok = Fake(X3_BYTES, 100); val hang = Fake(0, 1, hang = true)
        val t0 = System.nanoTime()
        RawFrames.write(f, dev, { m -> when (m.h) { 578 -> error("must not be opened"); 290 -> ok; 240 -> hang; 480 -> throw java.io.IOException("busy"); else -> Fake(m.w * m.h * 3 / 2, 100) } },
                        warmMs = 50, gapMs = 30, limitMs = 1500)
        assertTrue(System.nanoTime() - t0 < 6_000_000_000L, "a camera that sends nothing must not block")
        assertTrue(ok.closed)
        ZipFile(f).use { z ->
            val names = z.entries().toList().map { it.name }
            assertEquals(listOf("info.txt") + List(RawFrames.FRAMES) { "384x290_YUYV_$it.raw" } + List(RawFrames.FRAMES) { "800x600_NV12_$it.raw" }, names)
            assertEquals(X3_BYTES.toLong(), z.getEntry("384x290_YUYV_0.raw").size)
            val info = z.getInputStream(z.getEntry("info.txt")).reader().readText()
            println(info)
            assertTrue("USB 3474:0020" in info && "Not read: YUYV 384x578" in info && "YUYV 320x240: 0 frames kept of 0 read" in info && "stopped after" in info && "(busy)" in info)
            assertFalse("SERIAL" in info, "the device path must stay out")
        }
    }

    private companion object { const val X3_BYTES = 384 * 290 * 2 }
}
