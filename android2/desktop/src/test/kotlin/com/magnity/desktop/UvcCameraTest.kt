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

    /** A frame as the AC020 cameras send it: picture, 2 info rows, then u16 [scale]ths of a kelvin. */
    private fun frame(w: Int, h: Int, scale: Int, c: (Int) -> Float): ByteArray {
        val b = ByteArray(w * (2 * h + 2) * 2) { 0x7f }
        for (i in 0 until w * h) {
            val v = ((c(i) + 273.15f) * scale).toInt()
            b[w * (h + 2) * 2 + 2 * i] = v.toByte(); b[w * (h + 2) * 2 + 2 * i + 1] = (v shr 8).toByte()
        }
        return b
    }

    @Test fun picksTheThermalLayout() {
        assertEquals(Format("YUYV", 384, 578), CameraKind.pick(x3))
        assertEquals(CameraKind.X3, CameraKind.of(CameraKind.pick(x3)!!))
        assertEquals(CameraKind.TINY2C, CameraKind.of(Format("YUYV", 256, 386)))
        assertEquals(Format("YUYV", 320, 240), CameraKind.pick(listOf(Format("MJPG", 160, 120), Format("YUYV", 640, 480), Format("YUYV", 320, 240))))
    }

    @Test fun readsX3Temperatures() {
        val truth = { i: Int -> 15f + i % 384 * 0.05f + i / 384 * 0.02f }
        for (scale in listOf(64, 16)) {
            val out = FloatArray(384 * 288); val b = frame(384, 288, scale, truth)
            assertTrue(CameraKind.X3.decode(b, b.size, 384, 288, out))
            for (i in out.indices) assertTrue(abs(out[i] - truth(i)) <= 1f / scale + 1e-3f, "1/$scale K, pixel $i: ${out[i]} for ${truth(i)}")
            assertFalse(CameraKind.X3.decode(b, b.size - 2, 384, 288, out))
        }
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

    @Test fun savesRawFramesOfEveryFormat() {
        val f = File.createTempFile("raw", ".zip").apply { deleteOnExit() }
        val dev = UvcRaw.Device("\\\\?\\usb#vid_3474&pid_0020&mi_00#7&SERIAL#{x}", "Camera",
                                x3 + listOf(Format("MJPG", 1280, 720), Format("YUYV", 640, 480), Format("NV12", 800, 600)))
        assertEquals("3474:0020", dev.usbId)
        val ok = Fake(384 * 578 * 2, 100); val hang = Fake(0, 1, hang = true)
        val t0 = System.nanoTime()
        RawFrames.write(f, dev, { m -> when (m.h) { 578 -> ok; 290 -> hang; 480 -> throw java.io.IOException("busy"); else -> Fake(m.w * m.h * 3 / 2, 100) } },
                        warmMs = 50, gapMs = 30, limitMs = 1500)
        assertTrue(System.nanoTime() - t0 < 6_000_000_000L, "a camera that sends nothing must not block")
        assertTrue(ok.closed)
        ZipFile(f).use { z ->
            val names = z.entries().toList().map { it.name }
            assertEquals(listOf("info.txt") + List(RawFrames.FRAMES) { "384x578_YUYV_$it.raw" } + List(RawFrames.FRAMES) { "800x600_NV12_$it.raw" }, names)
            assertEquals(384L * 578 * 2, z.getEntry("384x578_YUYV_0.raw").size)
            val info = z.getInputStream(z.getEntry("info.txt")).reader().readText()
            println(info)
            assertTrue("USB 3474:0020" in info && "YUYV 384x290: 0 frames kept" in info && "stopped after" in info && "(busy)" in info)
            assertFalse("SERIAL" in info, "the device path must stay out")
        }
    }
}
