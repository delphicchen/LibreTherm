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

    /** Issue #96: the values are under the picture and leave it alone. */
    @Test fun valuesAreUnderThePicture() {
        val r = shown(16)
        val spots = List(8) { 3 + it * 4 to 5 }; val boxes = listOf(Roi(2, 2, 9, 9), Roi(20, 12, 30, 20))
        fun o(n: Int, values: Boolean, text: Float = 1f) = Overlay(spots.take(n), boxes, Line(2f, 20f, 30f, 25f), values, text = text)
        fun top(o: Overlay) = Export.picture(r, Look(), o).getRGB(0, 0, r.pw, r.ph, null, 0, r.pw)
        assertTrue(top(o(8, false)).contentEquals(top(o(8, true))))
        val few = Export.picture(r, Look(), o(1, true)); val many = Export.picture(r, Look(), o(8, true)); val large = Export.picture(r, Look(), o(8, true, 1.3f))
        assertEquals(r.ph, Export.picture(r, Look(), o(8, false)).height)
        assertTrue(r.ph < few.height && few.height <= many.height && many.height < large.height, "${few.height} ${many.height} ${large.height}")
        // something is written, and nothing runs out of the strip
        fun lit(img: BufferedImage, y: Int) = (0 until img.width).count { x -> img.getRGB(x, y) and 0xFFFFFF != 0 }
        for (img in listOf(few, many, large)) {
            assertTrue((r.ph until img.height).sumOf { lit(img, it) } > 500)
            assertEquals(0, lit(img, img.height - 1)); assertEquals(0, (r.ph until img.height).count { y -> img.getRGB(img.width - 1, y) and 0xFFFFFF != 0 })
        }
    }

    /** Issue #96: the boxes' values stay apart in larger text too. */
    @Test fun areasStandApartAtEverySize() {
        val r = shown(4); val o = Overlay(emptyList(), List(3) { Roi(2 + it, 2, 9 + it, 9) }, null, true)
        for (size in listOf(10, 14, 20, 28)) {
            val width = 3000; val tall = Strip.height(r, o, width, size)
            val img = BufferedImage(width, tall, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics()
            Strip.draw(g, r, o, 0, width, tall, size)
            val char = g.getFontMetrics(java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.BOLD, size)).charWidth('0')
            val from = tall - 10 - 2 * g.fontMetrics.height             // the areas' two lines, below the rule
            val lit = (0 until width).filter { x -> (from until tall).any { y -> img.getRGB(x, y) and 0xFFFFFF != 0 } }
            assertEquals(2, lit.zipWithNext().count { (a, b) -> b - a > char * 5 / 2 }, "size $size")
        }
    }

    @Test fun wordsWhereTheFontHasNoArrows() {
        val o = Overlay(emptyList(), listOf(Roi(2, 2, 9, 9)), Line(2f, 20f, 30f, 25f), true)
        assertTrue(Strip.areas(shown(1), o, true).all { "↑" in it.more && "↓" in it.more })
        val words = Strip.areas(shown(1), o, false)
        assertEquals(2, words.size); assertTrue(words.none { v -> "↑↓→".any { it in v.name + v.text + v.more } })
        assertTrue(words.all { S.max in it.more && S.min in it.more })
    }

    /** A video keeps its size when marks are added: the strip's text shrinks instead. */
    @Test fun aVideosStripKeepsItsHeight() {
        val r = shown(16)
        val h = Export.videoStrip(r, Overlay(emptyList(), emptyList(), null, true), 1, live = true)
        assertTrue(h > 0); assertEquals(0, Export.videoStrip(r, Overlay(emptyList(), emptyList(), null), 1, live = true))
        // exporting a recording: only what its marks need
        assertTrue(Export.videoStrip(r, Overlay(emptyList(), emptyList(), null, true), 1, live = false) < h)
        val all = Overlay(List(8) { 3 + it * 4 to 5 }, List(8) { Roi(it, it, it + 9, it + 9) }, Line(2f, 20f, 30f, 25f), true)
        val img = Export.picture(r, Look(), all, 1, h)
        assertEquals(r.ph + h, img.height)
        assertEquals(0, (0 until img.width).count { x -> img.getRGB(x, img.height - 1) and 0xFFFFFF != 0 })
        assertEquals(r.ph + h, Export.picture(r, Look(), Overlay(emptyList(), emptyList(), null), 1, h).height)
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
