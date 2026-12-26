package com.magnity.desktop

import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The picture saved in snapshots, reports and videos ([Export.picture]). */
class PictureTest {
    private val w = 40; private val h = 30
    private fun shown(k: Int) = Rendered(0, 0L, FloatArray(w * h) { 20f + it % w * 0.1f }, w, h,
        IntArray(w * k * h * k) { 0xFF102030.toInt() + it % (w * k) }, w * k, h * k, 20f, 24f, 20f, 23.9f, 5 * w, 20 * w + 39)
    private fun marks(m: Int) = Overlay(emptyList(), emptyList(), null, marks = m)
    /** Pixels of the thermal picture itself that a mark covers. */
    private fun covered(r: Rendered, m: Int, scale: Int = 1): Int {
        val img = Export.picture(r, Look(), marks(m), scale)
        return (0 until r.ph * scale).sumOf { y -> (0 until r.pw * scale).count { x -> img.getRGB(x, y) != r.argb[y / scale * r.pw + x / scale] } }
    }

    @Test fun hiddenMarksLeaveThePictureAlone() {
        val r = shown(4)
        assertEquals(0, covered(r, 0))
        val each = listOf(MARK_MAX, MARK_MIN, MARK_CENTRE).map { covered(r, it) }
        assertTrue(each.all { it > 0 }, "$each")
        assertTrue(covered(r, MARKS) > each.max())
        assertEquals(MARKS, marks(MARKS).marks); assertEquals(MARKS, Overlay(emptyList(), emptyList(), null).marks)
    }

    @Test fun enlargedPixelForPixel() {
        val r = shown(1)
        assertEquals(4, VideoWriter.scaleFor(r)); assertEquals(1, VideoWriter.scaleFor(shown(4)))
        assertEquals(0, covered(r, 0, 4))
        val img = Export.picture(r, Look(), marks(0), 4)
        assertEquals(h * 4, img.height); assertTrue(img.width > w * 4)
    }

    @Test fun anotherSizeIsFittedIntoTheVideo() {
        fun plain(w: Int, h: Int, c: Int) = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).apply { for (y in 0 until h) for (x in 0 until w) setRGB(x, y, c) }
        val c = plain(200, 100, 0x00FF00)
        VideoWriter.fit(plain(50, 50, 0xFF0000), c)                 // 100 × 100 in the middle, black beside it
        assertEquals(0xFF000000.toInt(), c.getRGB(20, 50)); assertEquals(0xFFFF0000.toInt(), c.getRGB(100, 50)); assertEquals(0xFF000000.toInt(), c.getRGB(180, 50))
        VideoWriter.fit(plain(199, 100, 0x0000FF), c)               // an odd width: as it is
        assertEquals(0xFF0000FF.toInt(), c.getRGB(0, 0)); assertEquals(0xFF0000FF.toInt(), c.getRGB(198, 99))
    }
}
