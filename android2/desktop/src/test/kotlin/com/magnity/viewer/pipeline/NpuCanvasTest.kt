package com.magnity.viewer.pipeline

import kotlin.test.Test
import kotlin.test.assertEquals

/** NpuCanvas: cameras with their own NPU models keep them, the rest up to 384×288 share a
 *  canvas; a frame lies on it unchanged and mirrored past its edges. */
class NpuCanvasTest {
    @Test
    fun picksTheNetworkShape() {
        for (s in listOf(160 to 120, 120 to 160, 256 to 192, 192 to 256)) assertEquals(s, NpuCanvas.net(s.first, s.second))
        assertEquals(320 to 240, NpuCanvas.net(206, 154))
        for ((s, large) in listOf((384 to 288) to true, (288 to 384) to true, (321 to 240) to true, (320 to 240) to false, (256 to 192) to false, (385 to 288) to false))
            assertEquals(large, NpuCanvas.isLarge(s.first, s.second), "$s")
        assertEquals(240 to 320, NpuCanvas.net(154, 206))
        assertEquals(320 to 240, NpuCanvas.net(320, 240))
        assertEquals(240 to 320, NpuCanvas.net(240, 320))
        assertEquals(384 to 288, NpuCanvas.net(384, 288))      // the Thermal Master X3's own
        assertEquals(288 to 384, NpuCanvas.net(288, 384))
        assertEquals(384 to 288, NpuCanvas.net(330, 200))
        assertEquals(240 to 320, NpuCanvas.net(200, 300))
        assertEquals(640 to 512, NpuCanvas.net(640, 512))      // too big: no file, so ncnn
        assertEquals(8 to 8, NpuCanvas.net(8, 8))
    }

    @Test
    fun laysAFrameMirrored() {
        for ((w, h) in listOf(206 to 154, 154 to 206, 320 to 240, 310 to 100, 288 to 384, 300 to 280)) {
            val (nw, nh) = NpuCanvas.net(w, h)
            val c = 3
            val src = FloatArray(w * h * c) { it.toFloat() }
            val dst = FloatArray(nw * nh * c)
            repeat(2) { NpuCanvas.lay(src, w, h, c, dst, nw, nh) }
            for (y in 0 until nh) for (x in 0 until nw) for (k in 0 until c) {
                val sx = if (x < w) x else 2 * w - 1 - x
                val sy = if (y < h) y else 2 * h - 1 - y
                val inside = x < w + NpuCanvas.MIRROR && y < h + NpuCanvas.MIRROR
                assertEquals(if (inside) src[(sy * w + sx) * c + k] else 0f, dst[(y * nw + x) * c + k], "$w×$h at $x,$y")
            }
        }
    }
}
