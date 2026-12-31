package com.magnity.desktop

import java.awt.Color
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics2D
import java.awt.image.BufferedImage

/** Sizes of the marks' and values' text, as the user picks them (Settings.textSize). */
val TEXT_SIZES = floatArrayOf(0.8f, 1f, 1.3f)

/**
 * The values under a saved picture, where they hide nothing of it (issue #96): maximum,
 * minimum, centre and the spots side by side, name over value; under a line the boxes and the
 * profile line, each with its mean, maximum and minimum.
 */
internal object Strip {
    private const val PAD = 10
    private const val GAP = 18
    private const val SMALLEST = 8
    private val scratch = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics()

    private fun font(size: Int) = Font(Font.MONOSPACED, Font.BOLD, size)
    private fun metrics(size: Int): FontMetrics = scratch.getFontMetrics(font(size))

    /** Whether this computer's font has them (Java shows a box otherwise). */
    private val arrows by lazy { font(12).canDisplayUpTo("↑↓→") < 0 }

    /** [Analysis.areas], in words where there are no [arrows]. */
    internal fun areas(r: Rendered, o: Overlay, arrows: Boolean): List<Analysis.Value> = Analysis.areas(r, o).map {
        if (arrows) it
        else Analysis.Value(it.name.replace("→", "-"), it.text, it.rgb, it.more.replace("↑", S.max + " ").replace("↓", S.min + " "))
    }

    private fun rows(n: Int, cols: Int) = (n + cols - 1) / cols
    /** Of [points] rows and [areas] rows, two text lines each. */
    private fun height(m: FontMetrics, points: Int, areas: Int): Int {
        val row = 2 * m.height + m.height / 3
        return 2 * PAD - m.height / 3 + points * row + (if (areas > 0) areas * row + m.height / 2 else 0)
    }

    private class Layout(val m: FontMetrics, width: Int, points: List<Analysis.Value>, areas: List<Analysis.Value>) {
        val cell = points.maxOf { maxOf(m.stringWidth(it.name), m.stringWidth(it.text)) } + GAP
        val nameW = (areas.maxOfOrNull { m.stringWidth(it.name) } ?: 0) + m.stringWidth(" ")
        /** Between two areas: their values hold spaces, so the next name needs clearly more than one. */
        private val areaGap = maxOf(GAP, m.stringWidth("   "))
        val areaCell = nameW + (areas.maxOfOrNull { maxOf(m.stringWidth(it.text), m.stringWidth(it.more)) } ?: 0) + areaGap
        val cols = ((width - 2 * PAD + GAP) / cell).coerceAtLeast(1)
        val areaCols = ((width - 2 * PAD + areaGap) / areaCell).coerceAtLeast(1)
        val pointRows = rows(points.size, cols)
        val height = height(m, pointRows, rows(areas.size, areaCols))
    }

    /** The height the values of [r] need under a picture [width] wide, in text of [size]. */
    fun height(r: Rendered, o: Overlay, width: Int, size: Int): Int =
        Layout(metrics(size), width, Analysis.points(r, o), areas(r, o, arrows)).height

    /** The same for a camera being recorded, where marks may still be added: with room for a few. */
    fun liveHeight(r: Rendered, o: Overlay, width: Int, size: Int): Int =
        maxOf(height(r, o, width, size), height(metrics(size), 2, 1))

    /** The values from [top] down, in text of [size], smaller where they need more than [room]. */
    fun draw(g: Graphics2D, r: Rendered, o: Overlay, top: Int, width: Int, room: Int, size: Int) {
        val points = Analysis.points(r, o); val areas = areas(r, o, arrows)
        var s = size
        var l = Layout(metrics(s), width, points, areas)
        while (l.height > room && s > SMALLEST) { s--; l = Layout(metrics(s), width, points, areas) }
        val m = l.m; val row = 2 * m.height + m.height / 3
        g.font = font(s)
        // spread over the width once a row is full, else packed from the left
        fun step(cell: Int, cols: Int, n: Int) = if (n >= cols) maxOf(cell, (width - 2 * PAD + GAP) / cols) else cell
        val dx = step(l.cell, l.cols, points.size); val ax = step(l.areaCell, l.areaCols, areas.size)
        points.forEachIndexed { i, v ->
            val x = PAD + i % l.cols * dx; val y = top + PAD + i / l.cols * row + m.ascent
            g.color = Color(v.rgb); g.drawString(v.name, x, y)
            g.color = Color.WHITE; g.drawString(v.text, x, y + m.height)
        }
        if (areas.isEmpty()) return
        val y0 = top + PAD + l.pointRows * row
        g.color = Color(0x505050); g.fillRect(PAD, y0, width - 2 * PAD, 1)
        areas.forEachIndexed { i, v ->
            val x = PAD + i % l.areaCols * ax; val y = y0 + m.height / 2 + i / l.areaCols * row + m.ascent
            g.color = Color(v.rgb); g.drawString(v.name, x, y)
            g.color = Color.WHITE; g.drawString(v.text, x + l.nameW, y)
            g.color = Color(0xC0C0C0); g.drawString(v.more, x + l.nameW, y + m.height)
        }
    }
}
