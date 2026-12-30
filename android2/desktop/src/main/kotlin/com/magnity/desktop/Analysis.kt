package com.magnity.desktop

import com.magnity.viewer.pipeline.TempUnit
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.sqrt

/** A box on the sensor grid, corners inclusive. */
data class Roi(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
    val w get() = x1 - x0 + 1
    val h get() = y1 - y0 + 1

    companion object {
        fun of(a: Pair<Int, Int>, b: Pair<Int, Int>) =
            Roi(minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))
    }
}

/** Mean / max / min and spread of some pixels, °C, and where the extremes are. */
class Stats(val mean: Float, val max: Float, val min: Float, val std: Float, val maxAt: Pair<Int, Int>, val minAt: Pair<Int, Int>)

/** A profile line between two sensor points, pixel units (a pixel's centre is at +0.5). */
data class Line(val ax: Float, val ay: Float, val bx: Float, val by: Float) {
    val length get() = hypot(bx - ax, by - ay)
}

/** What the picture's pointer does: pin a spot, draw a box, draw the profile line. */
enum class Tool { SPOT, ROI, LINE }

/** Readouts over a frame's temperatures (always the raw field, never the picture). */
object Analysis {
    /** Spots at most, all in one colour (S1, S2 … tell them apart). */
    const val MAX_SPOTS = 8
    const val SPOT_COLOUR = 0xFFE040
    /** Boxes at most; their colours. */
    const val MAX_ROIS = 8
    val ROI_COLOURS = intArrayOf(0x40E0D0, 0xFF80C0, 0xA0FF60, 0xFFB040, 0x80A0FF, 0xFFFF80, 0xC080FF, 0xFF6060)

    fun stats(raw: FloatArray, w: Int, h: Int, r: Roi): Stats {
        val x0 = r.x0.coerceIn(0, w - 1); val x1 = r.x1.coerceIn(0, w - 1)
        val y0 = r.y0.coerceIn(0, h - 1); val y1 = r.y1.coerceIn(0, h - 1)
        var s = 0.0; var sq = 0.0; var mx = -Float.MAX_VALUE; var mn = Float.MAX_VALUE; var n = 0
        var mxAt = x0 to y0; var mnAt = x0 to y0
        val base = raw[y0 * w + x0].toDouble()          // the squares of small numbers: no loss in the sum
        for (y in y0..y1) for (x in x0..x1) {
            val v = raw[y * w + x]; val e = v - base; s += e; sq += e * e; n++
            if (v > mx) { mx = v; mxAt = x to y }
            if (v < mn) { mn = v; mnAt = x to y }
        }
        val m = s / n
        return Stats((base + m).toFloat(), mx, mn, sqrt((sq / n - m * m).coerceAtLeast(0.0)).toFloat(), mxAt, mnAt)
    }

    /** The spread of [v] about its [mean]. */
    fun std(v: FloatArray, mean: Float): Float = sqrt(v.sumOf { ((it - mean) * (it - mean)).toDouble() } / v.size).toFloat()

    /** The straight line [at] + [slope] · x through some points, and how well it holds ([r2] 0…1). */
    class Fit(val slope: Double, val at: Double, val r2: Double)

    /** Least squares; a flat line when all points share one x. */
    fun fit(x: DoubleArray, y: FloatArray): Fit {
        val mx = x.average(); val my = y.average()
        var xx = 0.0; var xy = 0.0; var yy = 0.0
        for (i in x.indices) { val a = x[i] - mx; val b = y[i] - my; xx += a * a; xy += a * b; yy += b * b }
        if (xx <= 0.0) return Fit(0.0, my, 0.0)
        val k = xy / xx
        return Fit(k, my - k * mx, if (yy <= 1e-12) 0.0 else (xy * xy / (xx * yy)).coerceIn(0.0, 1.0))
    }

    /** One readout beside or under the picture: [name], [text], the mark's colour; [more]: a second line. */
    class Value(val name: String, val text: String, val rgb: Int, val more: String = "")

    /** What the values box says of frame [r] with the marks [o]: [points] and each box's mean. */
    fun values(r: Rendered, o: Overlay): List<Value> = points(r, o) + o.rois.mapIndexed { i, b ->
        Value("R${i + 1} ${S.mean}", TempUnit.fmt(stats(r.raw, r.w, r.h, b).mean, 1, space = true), ROI_COLOURS[i % ROI_COLOURS.size])
    }

    /** The boxes and the profile line: mean, and maximum and minimum as the second line. */
    fun areas(r: Rendered, o: Overlay): List<Value> = buildList {
        fun put(name: String, mean: Float, max: Float, min: Float, rgb: Int) =
            add(Value(name, "${S.mean} ${TempUnit.fmt(mean, 1, space = true)}", rgb, "↑${TempUnit.num(max)} ↓${TempUnit.num(min)}"))
        o.rois.forEachIndexed { i, b -> val s = stats(r.raw, r.w, r.h, b); put("R${i + 1}", s.mean, s.max, s.min, ROI_COLOURS[i % ROI_COLOURS.size]) }
        o.line?.let { l -> val v = profile(r.raw, r.w, r.h, l); put("A→B", v.average().toFloat(), v.max(), v.min(), 0xFFFFFF) }
    }

    /** The whole picture's maximum and minimum, its centre and the spots. */
    fun points(r: Rendered, o: Overlay): List<Value> = buildList {
        add(Value(S.max, TempUnit.fmt(r.max, 1, space = true), 0xFF5040))
        add(Value(S.min, TempUnit.fmt(r.min, 1, space = true), 0x40A0FF))
        add(Value(S.center, TempUnit.fmt(r.center(), 1, space = true), 0xFFFFFF))
        o.spots.forEachIndexed { i, (x, y) -> r.at(x, y)?.let { add(Value("S${i + 1}", TempUnit.fmt(it, 1, space = true), SPOT_COLOUR)) } }
    }

    /** Temperatures along [l], every half pixel, bilinear between pixel centres. */
    fun profile(raw: FloatArray, w: Int, h: Int, l: Line): FloatArray {
        val n = maxOf(2, ceil(l.length * 2).toInt() + 1)
        return FloatArray(n) { i ->
            val t = i / (n - 1f)
            sample(raw, w, h, l.ax + (l.bx - l.ax) * t - 0.5f, l.ay + (l.by - l.ay) * t - 0.5f)
        }
    }

    private fun sample(raw: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, w - 1f); val cy = y.coerceIn(0f, h - 1f)
        val x0 = cx.toInt().coerceAtMost(w - 2).coerceAtLeast(0); val y0 = cy.toInt().coerceAtMost(h - 2).coerceAtLeast(0)
        val fx = (cx - x0).coerceIn(0f, 1f); val fy = (cy - y0).coerceIn(0f, 1f)
        val x1 = minOf(x0 + 1, w - 1); val y1 = minOf(y0 + 1, h - 1)
        val a = raw[y0 * w + x0] * (1 - fx) + raw[y0 * w + x1] * fx
        val b = raw[y1 * w + x0] * (1 - fx) + raw[y1 * w + x1] * fx
        return a * (1 - fy) + b * fy
    }

    /** Pixel counts in [bins] equal steps over [lo, hi] (values outside go to the end bins). */
    fun histogram(raw: FloatArray, bins: Int, lo: Float, hi: Float): IntArray {
        val out = IntArray(bins)
        val k = bins / maxOf(hi - lo, 1e-3f)
        for (v in raw) out[((v - lo) * k).toInt().coerceIn(0, bins - 1)]++
        return out
    }

    private fun f2(v: Float) = String.format(Locale.ROOT, "%.2f", v)

    /** One frame as CSV: [h] rows of [w] °C, the sensor's own layout. */
    fun frameCsv(raw: FloatArray, w: Int, h: Int): String = buildString(w * h * 7) {
        for (y in 0 until h) {
            for (x in 0 until w) { if (x > 0) append(','); append(f2(raw[y * w + x])) }
            append('\n')
        }
    }

    /** The header of a recording's per-frame table ([series]). */
    fun seriesHeader(spots: List<Pair<Int, Int>>, rois: List<Roi>): String = buildString {
        append("frame,time_s,max_C,min_C,centre_C")
        spots.forEachIndexed { i, (x, y) -> append(",S${i + 1}_${x}_${y}_C") }
        rois.forEachIndexed { i, r ->
            val tag = "R${i + 1}_${r.x0}_${r.y0}_${r.x1}_${r.y1}"
            append(",${tag}_mean_C,${tag}_max_C,${tag}_min_C")
        }
    }

    /** One row of it: frame [i]'s readouts. */
    fun seriesRow(i: Int, tMs: Long, raw: FloatArray, w: Int, h: Int, spots: List<Pair<Int, Int>>, rois: List<Roi>): String = buildString {
        var mx = -Float.MAX_VALUE; var mn = Float.MAX_VALUE
        for (v in raw) { if (v > mx) mx = v; if (v < mn) mn = v }
        val x0 = (w - 1) / 2; val x1 = w / 2; val y0 = (h - 1) / 2; val y1 = h / 2
        val c = (raw[y0 * w + x0] + raw[y0 * w + x1] + raw[y1 * w + x0] + raw[y1 * w + x1]) / 4f
        append(i).append(',').append(String.format(Locale.ROOT, "%.3f", tMs / 1000.0))
        append(',').append(f2(mx)).append(',').append(f2(mn)).append(',').append(f2(c))
        for ((x, y) in spots) append(',').append(f2(raw[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]))
        for (r in rois) { val s = stats(raw, w, h, r); append(',').append(f2(s.mean)).append(',').append(f2(s.max)).append(',').append(f2(s.min)) }
    }
}
