package com.magnity.desktop

import java.awt.image.BufferedImage
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReportTest {
    private val w = 20; private val h = 10
    /** 20 °C, 0.1 warmer each column, a hot pixel at (7, 4); [up] warmer all over. */
    private fun field(up: Float = 0f) = FloatArray(w * h) { 20f + up + (it % w) * 0.1f + if (it == 4 * w + 7) 30f else 0f }
    private val marks = Overlay(listOf(7 to 4, 0 to 0), listOf(Roi(0, 0, 9, 9)), Line(0.5f, 8.5f, 19.5f, 8.5f))

    @Test fun boxStatistics() {
        val s = Analysis.stats(field(), w, h, Roi(0, 0, w - 1, h - 1))
        assertEquals(7 to 4, s.maxAt); assertEquals(0 to 0, s.minAt)
        assertEquals(20.95f + 30f / 200, s.mean, 1e-3f)
        val f = field(); val m = f.average()
        assertEquals(Math.sqrt(f.sumOf { (it - m) * (it - m) } / f.size).toFloat(), s.std, 1e-3f)
        assertEquals(s.std, Analysis.std(f, s.mean), 1e-3f)
    }

    @Test fun straightLine() {
        val x = DoubleArray(50) { it * 0.5 }
        val f = Analysis.fit(x, FloatArray(50) { (3.0 - 0.2 * x[it]).toFloat() })
        assertEquals(-0.2, f.slope, 1e-6); assertEquals(3.0, f.at, 1e-5); assertEquals(1.0, f.r2, 1e-6)
        assertEquals(0.0, Analysis.fit(x, FloatArray(50) { 5f }).slope, 1e-9)
    }

    @Test fun csvHasEverySpot() {
        val head = Analysis.seriesHeader(marks.spots, marks.rois).split(',')
        val row = Analysis.seriesRow(0, 0, field(), w, h, marks.spots, marks.rois).split(',')
        assertEquals(head.size, row.size)
        assertEquals("50.70", row[head.indexOf("S1_7_4_C")]); assertEquals("20.00", row[head.indexOf("S2_0_0_C")])
    }

    @Test fun historyThinsOut() {
        val k = History(w, h, 1f)
        for (i in 0 until 2000) k.add(i * 100L, field(i * 0.001f))
        val f = k.frames()
        assertTrue(f.size in History.MAX / 2..History.MAX, "${f.size}")
        assertEquals(0L, f.first().first); assertTrue(f.last().first > 190_000)
        assertTrue(f.zipWithNext().map { (a, b) -> b.first - a.first }.toSet().size <= 2)
        assertEquals(20f, History.decode(f[0].second)[0], 0.011f)
    }

    @Test fun trendsFollowTheRecording() {
        val file = File.createTempFile("rep", "." + MgtFile.EXT)
        try {
            MgtWriter(file, w, h, 1f).use { m -> repeat(5) { m.add(field(it.toFloat())); Thread.sleep(5) } }
            val look = Look(rotation = 90)       // the marks are on the turned picture
            val t = assertNotNull(Report.trends(file, look, Overlay(listOf(5 to 7), emptyList(), null)))
            assertEquals(listOf("max", "avg", "min", "S1"), t.names)
            assertEquals(5, t.sec.size)
            assertEquals(50.7f, t.values[3][0], 0.02f); assertEquals(54.7f, t.values[3][4], 0.02f)
        } finally { file.delete() }
        assertNull(Report.trends(History(w, h, 1f), Look(), marks))
        // a camera's, and read at another emissivity
        val k = History(w, h, 1f).also { for (i in 0..4) it.add(i * 1000L, field(i.toFloat())) }
        val t = assertNotNull(Report.trends(k, Look(), marks))
        assertEquals(4.0, t.sec.last(), 1e-9); assertEquals(54.7f, t.values[t.names.indexOf("S1")][4], 0.02f)
        assertTrue(assertNotNull(Report.trends(k, Look(emisCustom = true, emissivity = 0.9f, reflected = 20f), marks)).values[3][4] > 54.8f)
    }

    @Test fun pageCarriesTheMarks() {
        val f = field()
        val r = Rendered(3, 1500, f, w, h, IntArray(w * h), w, h, 20f, 50f, 20f, 50.7f, 0, 4 * w + 7)
        val t = Trends(DoubleArray(10) { it.toDouble() }, listOf("max", "avg", "min", "S1", "S2", "R1", "A→B"), List(7) { k -> FloatArray(10) { 20f + k + it } })
        val p = Report.html(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), r, Look(), marks, "a <b> & \"c\".mgt", 1500L, t)
        assertTrue("a &lt;b&gt; &amp;" in p && "<b>" !in p)
        for (s in listOf("(7, 4)", "50.70", "(0, 0) – (9, 9)", "S2", "R1", "data:image/png;base64,")) assertTrue(s in p, s)
        assertEquals(5, Regex("<svg ").findAll(p).count())      // the profile and four trends
        assertTrue("NaN" !in p && "Infinity" !in p)
    }

    @Test fun roundTicks() {
        assertEquals(listOf(20.0, 25.0, 30.0, 35.0, 40.0), Report.ticks(19.0, 41.0, 5))
        assertTrue(Report.ticks(24.1, 24.9, 5).size in 3..9)
    }
}
