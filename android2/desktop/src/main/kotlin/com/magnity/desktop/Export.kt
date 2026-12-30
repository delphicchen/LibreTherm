package com.magnity.desktop

import com.magnity.viewer.pipeline.Palettes
import com.magnity.viewer.pipeline.TempUnit
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import javax.imageio.ImageIO

/** What the window shows on top of the picture, for a snapshot; [marks]: which of the maximum,
 *  minimum and centre are marked; [values]: all readouts in a strip under the picture; [text]:
 *  the size of the labels and values, 1 = normal. */
class Overlay(val spots: List<Pair<Int, Int>>, val rois: List<Roi>, val line: Line?, val values: Boolean = false, val marks: Int = MARKS,
              val text: Float = 1f)

internal const val MARK_MAX = 1
internal const val MARK_MIN = 2
internal const val MARK_CENTRE = 4
internal const val MARKS = 7

/** Snapshots (PNG + a one-frame .mgt) and CSV files. */
object Export {
    private const val BAR = 86          // the colour bar's column right of the picture, px

    /** The labels' and values' text on a picture [ph] px high. */
    private fun textSize(ph: Int, o: Overlay) = maxOf(9, (maxOf(12, ph / 36) * o.text).toInt())

    /** The strip a video keeps under its pictures, 0 = none; [live]: with room for more marks. */
    internal fun videoStrip(r: Rendered, o: Overlay, scale: Int, live: Boolean): Int {
        val w = r.pw * scale + BAR; val size = textSize(r.ph * scale, o)
        return if (!o.values) 0 else if (live) Strip.liveHeight(r, o, w, size) else Strip.height(r, o, w, size)
    }

    /** The picture as shown: markers, spot, boxes, profile line and the colour bar; each of its
     *  pixels [scale] × [scale]. With [Overlay.values] the readouts under it, as high as they
     *  need or [stripH]. */
    fun picture(r: Rendered, look: Look, o: Overlay, scale: Int = 1, stripH: Int? = null): BufferedImage {
        val pw = r.pw * scale; val ph = r.ph * scale
        val size = textSize(ph, o)
        val strip = stripH ?: if (o.values) Strip.height(r, o, pw + BAR, size) else 0
        val img = BufferedImage(pw + BAR, ph + strip, BufferedImage.TYPE_INT_RGB)
        val d = (img.raster.dataBuffer as java.awt.image.DataBufferInt).data
        for (y in 0 until ph) {
            val to = y * img.width
            if (scale == 1) System.arraycopy(r.argb, y * pw, d, to, pw)
            else if (y % scale != 0) System.arraycopy(d, to - img.width, d, to, pw)
            else for (x in 0 until pw) d[to + x] = r.argb[y / scale * r.pw + x / scale]
        }
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = Font(Font.MONOSPACED, Font.BOLD, size)
        val sx = pw.toFloat() / r.w; val sy = ph.toFloat() / r.h
        fun px(x: Float) = (x * sx).toInt()
        fun py(y: Float) = (y * sy).toInt()
        fun centre(p: Int) = Pair(px(p % r.w + 0.5f), py(p / r.w + 0.5f))

        fun extreme(p: Int, v: Float, c: Int) { val (x, y) = centre(p); ring(g, x, y, Color(c)); label(g, x, y, TempUnit.num(v), pw) }
        if (o.marks and MARK_MAX != 0) extreme(r.maxPos, r.max, 0xFF5040)
        if (o.marks and MARK_MIN != 0) extreme(r.minPos, r.min, 0x40A0FF)
        if (o.marks and MARK_CENTRE != 0) cross(g, pw / 2, ph / 2, Color.WHITE, 10)
        o.spots.forEachIndexed { i, (x, y) -> r.at(x, y)?.let { v ->
            val c = Color(Analysis.SPOT_COLOUR)
            cross(g, px(x + 0.5f), py(y + 0.5f), c, 8); label(g, px(x + 0.5f), py(y + 0.5f), "S${i + 1} " + TempUnit.num(v), pw, c)
        } }
        o.rois.forEachIndexed { i, roi ->
            val c = Color(Analysis.ROI_COLOURS[i % Analysis.ROI_COLOURS.size])
            val x = px(roi.x0.toFloat()); val y = py(roi.y0.toFloat())
            val w = px(roi.x1 + 1f) - x; val h = py(roi.y1 + 1f) - y
            g.stroke = BasicStroke(3f); g.color = Color.BLACK; g.drawRect(x, y, w, h)
            g.stroke = BasicStroke(1.5f); g.color = c; g.drawRect(x, y, w, h)
            val s = Analysis.stats(r.raw, r.w, r.h, roi)
            label(g, x, y + 4, "R${i + 1} " + TempUnit.num(s.mean), pw, c)
        }
        o.line?.let { l ->
            g.stroke = BasicStroke(3f); g.color = Color.BLACK
            g.drawLine(px(l.ax), py(l.ay), px(l.bx), py(l.by))
            g.stroke = BasicStroke(1.5f); g.color = Color.WHITE
            g.drawLine(px(l.ax), py(l.ay), px(l.bx), py(l.by))
            label(g, px(l.ax), py(l.ay), "A", pw); label(g, px(l.bx), py(l.by), "B", pw)
        }
        if (o.values && strip > 0) Strip.draw(g, r, o, ph, img.width, strip, size)
        // the colour bar
        val lut = Palettes.lut(look.palette, r.gamma)
        val bx = pw + 10; val top = 6; val bh = ph - 12
        for (yy in 0 until bh) { g.color = Color(lut[255 - yy * 255 / maxOf(bh - 1, 1)]); g.drawLine(bx, top + yy, bx + 14, top + yy) }
        g.color = Color.GRAY; g.stroke = BasicStroke(1f); g.drawRect(bx, top, 14, bh)
        g.color = Color.WHITE
        g.font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        g.drawString(TempUnit.fmt(r.hi, 1, space = true), bx + 18, top + 12)
        g.drawString(TempUnit.num(r.lo), bx + 18, top + bh)
        g.drawString("ε %.2f".format(r.emissivity), bx + 18, top + bh / 2)
        g.dispose()
        return img
    }

    private fun ring(g: Graphics2D, x: Int, y: Int, c: Color) {
        g.stroke = BasicStroke(3.5f); g.color = Color.BLACK; g.drawOval(x - 7, y - 7, 14, 14)
        g.stroke = BasicStroke(2f); g.color = c; g.drawOval(x - 7, y - 7, 14, 14)
    }

    private fun cross(g: Graphics2D, x: Int, y: Int, c: Color, r: Int) {
        for ((w, cc) in listOf(3f to Color.BLACK, 1.5f to c)) {
            g.stroke = BasicStroke(w); g.color = cc
            g.drawLine(x - r, y, x + r, y); g.drawLine(x, y - r, x, y + r)
        }
    }

    private fun label(g: Graphics2D, x: Int, y: Int, text: String, right: Int, c: Color = Color.WHITE) {
        val m = g.fontMetrics
        var tx = x + 10; var ty = y - 6
        if (tx + m.stringWidth(text) > right) tx = x - 10 - m.stringWidth(text)
        if (ty - m.ascent < 0) ty = y + m.ascent + 8
        g.color = Color(0, 0, 0, 170); g.fillRect(tx - 3, ty - m.ascent - 1, m.stringWidth(text) + 6, m.height + 2)
        g.color = c; g.drawString(text, tx, ty)
    }

    /** A snapshot in [dir]: the picture as PNG and the frame's temperatures, as shown (after
     *  the emissivity), as a one-frame .mgt carrying that emissivity. Returns the PNG. */
    fun snapshot(dir: File, r: Rendered, look: Look, o: Overlay): File {
        dir.mkdirs()
        val base = "LibreTherm_" + SimpleDateFormat("yyyyMMdd_HHmmss").format(Date())
        val png = File(dir, "$base.png")
        ImageIO.write(picture(r, look, o), "png", png)
        MgtWriter(File(dir, "$base.${MgtFile.EXT}"), r.w, r.h, r.emissivity).use { it.add(r.raw) }
        return png
    }

    fun frameCsv(file: File, r: Rendered) = file.writeText(Analysis.frameCsv(r.raw, r.w, r.h))

    /**
     * The recording [src] as an MP4, each picture as the window shows it: palette, Thermal SR,
     * denoise and DDE, the marks and the colour bar, and with frame interpolation on the
     * in-between pictures too. Every frame, however long it takes, at the recording's own
     * speed. [sr]: the model and device the window draws with, kept for the whole video. A video
     * not finished is deleted. Returns its pictures.
     */
    fun video(to: File, src: File, look: Look, o: Overlay, sr: Pair<String, Int>?, progress: (Float) -> Unit, cancelled: () -> Boolean): Int {
        val l = if (look.sr && sr != null) look.copy(srModel = sr.first, srGpu = sr.second) else look
        val rn = Renderer(); var n = 0; var done = false
        try {
            MgtFile(src).use { m ->
                VideoFile(to).use { v ->
                    val interp = if (l.interp) Interp() else null
                    var prev: Rendered? = null
                    for (i in 0 until m.frameCount) {
                        if (cancelled()) throw kotlin.coroutines.cancellation.CancellationException()
                        val r = rn.render(m, i, l)
                        // never a video that quietly goes on without what the window shows
                        if (l.sr && sr != null && !r.srNote.startsWith("SR ")) throw java.io.IOException(r.srNote)
                        prev?.let { p -> interp?.between(p, r) }?.let { if (v.add(it, l, o)) n++ }
                        if (v.add(r, l, o)) n++
                        prev = r
                        progress((i + 1f) / m.frameCount)
                    }
                }
            }
            done = true
        } finally {
            rn.close()
            if (!done) to.delete()
        }
        return n
    }

    /**
     * Every frame of [src] as a CSV row (Analysis.seriesRow): max, min, centre, the spots and
     * the boxes, after [look]'s emissivity. Opens its own reader, so the window plays on.
     */
    fun seriesCsv(file: File, src: File, look: Look, spots: List<Pair<Int, Int>>, rois: List<Roi>, progress: (Float) -> Unit) {
        MgtFile(src).use { m ->
            file.bufferedWriter().use { out ->
                out.write(Analysis.seriesHeader(spots, rois)); out.write("\n")
                for (i in 0 until m.frameCount) {
                    val fr = m.frame(i)
                    // the marks are on the picture as shown: the frames turned the same way
                    val t = Renderer.orient(Renderer.withEmissivity(fr.temps, m.emissivity, look), m.width, m.height, look)
                    val (ow, oh) = Renderer.orientedSize(m.width, m.height, look)
                    out.write(Analysis.seriesRow(i, fr.tMs, t, ow, oh, spots, rois)); out.write("\n")
                    if (i % 50 == 0) progress(i / m.frameCount.toFloat())
                }
            }
        }
        progress(1f)
    }
}
