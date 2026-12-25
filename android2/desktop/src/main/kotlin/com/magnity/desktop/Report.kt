package com.magnity.desktop

import com.magnity.viewer.pipeline.TempUnit
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * A camera's frames now and then since it was opened, for the report's trends: every
 * [stepMs], twice as far apart each time [MAX] are kept, so a long session stays small. Values are
 * held in 0.02 °C steps.
 */
class History(val w: Int, val h: Int, val emissivity: Float) {
    private val at = ArrayList<Long>(); private val fields = ArrayList<ShortArray>()
    private var stepMs = 500L

    @Synchronized fun add(tMs: Long, t: FloatArray) {
        if (at.isNotEmpty() && tMs - at.last() < stepMs) return
        if (at.size >= MAX) {
            for (i in at.indices.reversed()) if (i % 2 == 1) { at.removeAt(i); fields.removeAt(i) }
            stepMs *= 2
        }
        at += tMs
        fields += ShortArray(t.size) { (t[it] * 50f).roundToInt().coerceIn(-32768, 32767).toShort() }
    }

    @Synchronized fun frames(): List<Pair<Long, ShortArray>> = at.zip(fields)

    companion object {
        const val MAX = 240
        fun decode(s: ShortArray) = FloatArray(s.size) { s[it] / 50f }
    }
}

/** What the marks read over time, °C: one row of [values] for each of [names]. */
class Trends(val sec: DoubleArray, val names: List<String>, val values: List<FloatArray>)

/**
 * "Save report": one HTML file with the picture and its marks, the spots, boxes and profile line
 * (where and what they read), how they compare, and their trends over a recording or since the
 * camera was opened. Self-contained: any browser shows it, or prints it to PDF.
 */
object Report {
    /** Frames read for the trends of a recording at most. */
    private const val SAMPLES = 600
    // the categorical order checked for colour-blind readers; the lines carry their names too
    private val COLOURS = listOf("#257de0", "#f47230", "#00b894", "#f2a600", "#ee7fac", "#008a17", "#6a4ce2", "#ec4647")

    // ---- trends ----

    private class Collector(val o: Overlay) {
        val names = listOf("max", "avg", "min") + o.spots.indices.map { "S${it + 1}" } + o.rois.indices.map { "R${it + 1}" } +
            (if (o.line != null) listOf("A→B") else emptyList())
        val sec = ArrayList<Double>(); val rows = ArrayList<FloatArray>()
        fun add(tMs: Long, t: FloatArray, w: Int, h: Int) {
            val all = Analysis.stats(t, w, h, Roi(0, 0, w - 1, h - 1))
            val v = ArrayList<Float>(names.size)
            v += all.max; v += all.mean; v += all.min
            for ((x, y) in o.spots) v += t[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
            for (r in o.rois) v += Analysis.stats(t, w, h, r).mean
            o.line?.let { v += Analysis.profile(t, w, h, it).average().toFloat() }
            sec += tMs / 1000.0; rows += v.toFloatArray()
        }
        fun done(): Trends? = if (sec.size < 3 || sec.last() <= sec.first()) null else
            Trends(DoubleArray(sec.size) { sec[it] - sec[0] }, names, names.indices.map { k -> FloatArray(rows.size) { rows[it][k] } })
    }

    fun trends(src: File, look: Look, o: Overlay, progress: (Float) -> Unit = {}): Trends? = MgtFile(src).use { m ->
        val c = Collector(o)
        val n = minOf(m.frameCount, SAMPLES)
        val (ow, oh) = Renderer.orientedSize(m.width, m.height, look)
        for (k in 0 until n) {
            val i = if (n < 2) 0 else (k.toLong() * (m.frameCount - 1) / (n - 1)).toInt()
            val f = m.frame(i)
            c.add(f.tMs, Renderer.orient(Renderer.withEmissivity(f.temps, m.emissivity, look), m.width, m.height, look), ow, oh)
            if (k % 20 == 0) progress(k / n.toFloat())
        }
        c.done()
    }

    fun trends(hist: History, look: Look, o: Overlay): Trends? {
        val c = Collector(o)
        val (ow, oh) = Renderer.orientedSize(hist.w, hist.h, look)
        for ((t, s) in hist.frames())
            c.add(t, Renderer.orient(Renderer.withEmissivity(History.decode(s), hist.emissivity, look), hist.w, hist.h, look), ow, oh)
        return c.done()
    }

    // ---- the page ----

    /** Writes [to] (.html) and the picture beside it (.png). [source]: the recording's or the
     *  camera's name; [frameMs]: the frame's time in the recording, null: from a camera. */
    fun write(to: File, r: Rendered, look: Look, o: Overlay, source: String, frameMs: Long?, trends: Trends?) {
        val img = Export.picture(r, look, o)
        to.absoluteFile.parentFile.mkdirs()
        ImageIO.write(img, "png", File(to.absoluteFile.parentFile, to.nameWithoutExtension + ".png"))
        to.writeText(html(img, r, look, o, source, frameMs, trends))
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun n(v: Float) = String.format(Locale.ROOT, "%.2f", TempUnit.value(v))
    private fun d(v: Float, digits: Int = 2) = String.format(Locale.ROOT, "%+.${digits}f", TempUnit.delta(v)).let { if (it.drop(1).all { c -> c == '0' || c == '.' }) it.drop(1) else it }
    private fun s(v: Float) = String.format(Locale.ROOT, "%.2f", TempUnit.delta(v))
    private fun at(p: Pair<Int, Int>) = "(${p.first}, ${p.second})"
    private fun f1(v: Double) = String.format(Locale.ROOT, "%.1f", v)

    private fun table(head: List<String>, rows: List<List<String>>) = buildString {
        append("<div class=\"scroll\"><table><thead><tr>")
        head.forEach { append("<th>").append(esc(it)).append("</th>") }
        append("</tr></thead><tbody>")
        rows.forEach { row -> append("<tr>"); row.forEach { append("<td>").append(esc(it)).append("</td>") }; append("</tr>") }
        append("</tbody></table></div>\n")
    }

    internal fun html(img: BufferedImage, r: Rendered, look: Look, o: Overlay, source: String, frameMs: Long?, tr: Trends?): String {
        val live = frameMs == null
        val u = TempUnit.symbol
        val all = Analysis.stats(r.raw, r.w, r.h, Roi(0, 0, r.w - 1, r.h - 1))
        val spots = o.spots.map { (x, y) -> r.at(x, y) ?: Float.NaN }
        val boxes = o.rois.map { Analysis.stats(r.raw, r.w, r.h, it) }
        val prof = o.line?.let { Analysis.profile(r.raw, r.w, r.h, it) }
        val png = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
        return buildString {
            append("<!DOCTYPE html>\n<html lang=\"").append(S.htmlLang).append("\"><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><title>").append(esc("${S.report} — $source"))
            append("</title><style>").append(CSS).append("</style></head><body><main>\n<h1>").append(esc(S.reportTitle)).append("</h1>\n<p class=\"sub\">")
            append(esc(source)).append(" · ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(Date())).append("</p>\n")
            append("<img alt=\"\" src=\"data:image/png;base64,").append(Base64.getEncoder().encodeToString(png)).append("\">\n")

            append("<h2>").append(esc(S.repPicture)).append("</h2>\n")
            append(table(listOf(S.repItem, S.repValue), listOfNotNull(
                listOf(S.max, "${n(all.max)} $u ${at(all.maxAt)}"),
                listOf(S.min, "${n(all.min)} $u ${at(all.minAt)}"),
                listOf(S.repAverage, "${n(all.mean)} $u"),
                listOf(S.repStd, "${s(all.std)} $u"),
                listOf(S.center, "${n(r.center())} $u"),
                listOf(S.emissivity, String.format(Locale.ROOT, "%.2f", r.emissivity)),
                listOf(S.range, "${n(r.lo)} – ${n(r.hi)} $u"),
                listOf(S.size, "${r.w} × ${r.h}"),
                frameMs?.let { ms -> listOf(S.repFrame, "#${r.index} · ${String.format(Locale.ROOT, "%.2f", ms / 1000f)} s") })))
            append("<p class=\"note\">").append(esc(S.repCoords)).append("</p>\n")

            if (spots.isNotEmpty()) {
                append("<h2>").append(esc(S.repSpots)).append("</h2>\n")
                append(table(listOf("", S.repPosition, "$u"), o.spots.indices.map { listOf("S${it + 1}", at(o.spots[it]), n(spots[it])) }))
            }
            if (boxes.isNotEmpty()) {
                append("<h2>").append(esc(S.repBoxes)).append("</h2>\n")
                append(table(listOf("", S.repArea, S.repPixels, "${S.repAverage} $u", "${S.max} $u", "${S.min} $u", "${S.repStd} $u"),
                    o.rois.mapIndexed { i, b -> val q = boxes[i]
                        listOf("R${i + 1}", "${at(b.x0 to b.y0)} – ${at(b.x1 to b.y1)}", "${b.w} × ${b.h}", n(q.mean),
                               "${n(q.max)} ${at(q.maxAt)}", "${n(q.min)} ${at(q.minAt)}", s(q.std)) }))
            }
            if (prof != null) {
                val l = o.line
                val px = DoubleArray(prof.size) { it * l.length.toDouble() / (prof.size - 1) }
                val fit = Analysis.fit(px, prof)
                fun where(i: Int) = "A + ${f1(px[i])} px"
                val iMax = prof.indices.maxByOrNull { prof[it] }!!; val iMin = prof.indices.minByOrNull { prof[it] }!!
                val mean = prof.average().toFloat()
                append("<h2>").append(esc(S.repLine)).append("</h2>\n")
                append(chart(px, listOf(Series("A→B", prof, COLOURS[0], fit)), S.repAlong, false))
                append(table(listOf(S.repItem, S.repValue), listOf(
                    listOf("A", "(${f1(l.ax.toDouble())}, ${f1(l.ay.toDouble())})  ${n(prof.first())} $u"),
                    listOf("B", "(${f1(l.bx.toDouble())}, ${f1(l.by.toDouble())})  ${n(prof.last())} $u"),
                    listOf(S.repLength, "${f1(l.length.toDouble())} px"),
                    listOf(S.max, "${n(prof[iMax])} $u, ${where(iMax)}"),
                    listOf(S.min, "${n(prof[iMin])} $u, ${where(iMin)}"),
                    listOf(S.repAverage, "${n(mean)} $u"),
                    listOf(S.repStd, "${s(Analysis.std(prof, mean))} $u"),
                    listOf(S.repTrendLine, "${d(fit.slope.toFloat(), 3)} $u/px, R² ${String.format(Locale.ROOT, "%.2f", fit.r2)}"))))
            }

            // every mark against the picture's average and against the first mark
            val marks = spots.mapIndexed { i, v -> "S${i + 1}" to v } + boxes.mapIndexed { i, q -> "R${i + 1}" to q.mean } +
                listOfNotNull(prof?.let { "A→B" to it.average().toFloat() })
            if (marks.isNotEmpty()) {
                val (refName, ref) = marks[0]
                append("<h2>").append(esc(S.repRelative)).append("</h2>\n")
                append(table(listOfNotNull("", "$u", S.repVsMean, if (marks.size > 1) S.repVs(refName) else null, S.repCooler),
                    marks.map { (name, v) -> listOfNotNull(name, n(v), d(v - all.mean), if (marks.size > 1) d(v - ref) else null,
                        "${(100.0 * r.raw.count { it < v } / r.raw.size).roundToInt()} %") }))
                append("<p class=\"note\">").append(esc(S.repRelativeNote)).append("</p>\n")
            }

            append("<h2>").append(esc(S.repTrends)).append("</h2>\n")
            if (tr == null) append("<p class=\"note\">").append(esc(S.repNoTrend)).append("</p>\n") else {
                val long = tr.sec.last() >= 60
                val xs = if (long) DoubleArray(tr.sec.size) { tr.sec[it] / 60 } else tr.sec
                val fits = tr.values.map { Analysis.fit(xs, it) }
                append("<p class=\"note\">").append(esc(if (live) S.repSinceOpen else S.repWhole)).append("</p>\n")
                fun group(title: String, pick: (String) -> Boolean) {
                    val idx = tr.names.indices.filter { pick(tr.names[it]) }
                    if (idx.isEmpty()) return
                    append("<h3>").append(esc(title)).append("</h3>\n")
                    append(chart(xs, idx.mapIndexed { k, i -> Series(label(tr.names[i]), tr.values[i], COLOURS[k % COLOURS.size], fits[i]) },
                                 if (long) S.repMinutes else S.repSeconds, true))
                }
                group(S.repPicture) { it == "max" || it == "avg" || it == "min" }
                group(S.repSpots) { it.startsWith("S") }
                group(S.repBoxes + " (${S.repAverage})") { it.startsWith("R") }
                group(S.repLine + " (${S.repAverage})") { it == "A→B" }
                append(table(listOf("", "${S.repStart} $u", "${S.repEnd} $u", S.repChange, "${S.max} $u", "${S.min} $u", S.repStd,
                                    "${S.repTrendLine} $u/${if (long) "min" else "s"}", "R²"),
                    tr.names.indices.map { i -> val v = tr.values[i]; val m = v.average().toFloat()
                        listOf(label(tr.names[i]), n(v.first()), n(v.last()), d(v.last() - v.first()), n(v.max()), n(v.min()), s(Analysis.std(v, m)),
                               d(fits[i].slope.toFloat(), 3), String.format(Locale.ROOT, "%.2f", fits[i].r2)) }))
                append("<p class=\"note\">").append(esc(S.repTrendNote)).append("</p>\n")
            }
            append("<footer>LibreTherm Desktop</footer></main><script>").append(JS).append("</script></body></html>\n")
        }
    }

    private fun label(name: String) = when (name) { "max" -> S.max; "min" -> S.min; "avg" -> S.repAverage; else -> name }

    // ---- charts: SVG, light (a page to print) ----

    /** [fit]: of [v] in °C over the chart's x. */
    private class Series(val name: String, val v: FloatArray, val colour: String, val fit: Analysis.Fit)

    /** Round steps, some [want] of them, over lo…hi. */
    internal fun ticks(lo: Double, hi: Double, want: Int): List<Double> {
        val raw = (hi - lo).coerceAtLeast(1e-6) / want
        val p = 10.0.pow(floor(log10(raw)))
        val step = listOf(1.0, 2.0, 5.0, 10.0).first { it * p >= raw * 0.999 } * p
        val first = kotlin.math.ceil(lo / step - 1e-6).toLong(); val last = floor(hi / step + 1e-6).toLong()
        return (first..last).map { it * step }
    }

    private fun tick(v: Double, all: List<Double>): String {
        val step = if (all.size > 1) all[1] - all[0] else 1.0
        return String.format(Locale.ROOT, "%.${if (step >= 0.999) 0 else if (step >= 0.0999) 1 else if (step >= 0.00999) 2 else 3}f", if (abs(v) < 1e-9) 0.0 else v)
    }

    private fun chart(xs: DoubleArray, series: List<Series>, xName: String, endLabels: Boolean): String = buildString {
        val w = 760.0; val h = 250.0; val left = 52.0; val right = w - (if (endLabels) 64 else 14); val top = 12.0; val bottom = h - 38
        val ys = series.map { q -> FloatArray(q.v.size) { TempUnit.value(q.v[it]) } }
        var lo = ys.minOf { it.min() }.toDouble(); var hi = ys.maxOf { it.max() }.toDouble()
        // a still scene's noise is not blown up to fill the chart
        if (hi - lo < 1.0) { val m = (lo + hi) / 2; lo = m - 0.5; hi = m + 0.5 }
        val pad = (hi - lo) * 0.06; lo -= pad; hi += pad
        val x0 = xs.first(); val x1 = xs.last()
        fun x(v: Double) = left + (v - x0) / (x1 - x0) * (right - left)
        fun y(v: Double) = bottom - (v - lo) / (hi - lo) * (bottom - top)
        fun c(v: Double) = String.format(Locale.ROOT, "%.1f", v)
        if (series.size > 1) {
            append("<div class=\"legend\">")
            series.forEach { append("<span><i style=\"background:${it.colour}\"></i>").append(esc(it.name)).append("</span>") }
            append("</div>")
        }
        val step = maxOf(1, xs.size / 700)
        val keep = xs.indices.filter { it % step == 0 || it == xs.size - 1 }
        fun nums(a: List<Double>, digits: Int) = a.joinToString(",", "[", "]") { String.format(Locale.ROOT, "%.${digits}f", it) }
        append("<svg class=\"chart\" viewBox=\"0 0 760 250\" role=\"img\" data-x=\"").append(nums(keep.map { xs[it] }, 2))
        append("\" data-y=\"").append(ys.joinToString(",", "[", "]") { a -> nums(keep.map { a[it].toDouble() }, 2) })
        append("\" data-n=\"").append(esc(series.joinToString("|") { it.name })).append("\" data-c=\"").append(series.joinToString("|") { it.colour })
        append("\" data-p=\"[").append(listOf(left, right, top, bottom, x0, x1, lo, hi).joinToString(",") { String.format(Locale.ROOT, "%.4f", it) })
        append("]\" data-u=\"").append(TempUnit.symbol).append("\">")
        val yt = ticks(lo, hi, 5); val xt = ticks(x0, x1, 8)
        for (v in yt) append("<line class=\"grid\" x1=\"${c(left)}\" x2=\"${c(right)}\" y1=\"${c(y(v))}\" y2=\"${c(y(v))}\"/><text x=\"${c(left - 6)}\" y=\"${c(y(v) + 4)}\" text-anchor=\"end\">${tick(v, yt)}</text>")
        for (v in xt) append("<text x=\"${c(x(v))}\" y=\"${c(bottom + 16)}\" text-anchor=\"middle\">${tick(v, xt)}</text>")
        append("<line class=\"axis\" x1=\"${c(left)}\" x2=\"${c(right)}\" y1=\"${c(bottom)}\" y2=\"${c(bottom)}\"/>")
        append("<text x=\"${c((left + right) / 2)}\" y=\"${c(h - 5)}\" text-anchor=\"middle\">").append(esc(xName)).append("</text>")
        append("<text x=\"${c(left - 6)}\" y=\"${c(h - 5)}\" text-anchor=\"end\">").append(TempUnit.symbol).append("</text>")
        series.forEachIndexed { k, q ->
            append("<path d=\"").append(keep.withIndex().joinToString("") { (j, i) -> (if (j == 0) "M" else "L") + c(x(xs[i])) + " " + c(y(ys[k][i].toDouble())) })
            append("\" fill=\"none\" stroke=\"${q.colour}\" stroke-width=\"2\" stroke-linejoin=\"round\" stroke-linecap=\"round\"/>")
        }
        // the trend lines, while they can be told apart
        if (series.size <= 4) for (q in series) {
            fun v(t: Double) = TempUnit.value((q.fit.at + q.fit.slope * t).toFloat()).toDouble().coerceIn(lo, hi)
            append("<line class=\"trend\" x1=\"${c(x(x0))}\" y1=\"${c(y(v(x0)))}\" x2=\"${c(x(x1))}\" y2=\"${c(y(v(x1)))}\"/>")
        }
        if (endLabels) {
            // names at the lines' ends, moved apart where they would cover each other
            val order = series.indices.sortedBy { y(ys[it].last().toDouble()) }
            val at = DoubleArray(order.size) { y(ys[order[it]].last().toDouble()) + 4 }
            for (i in 1 until at.size) at[i] = maxOf(at[i], at[i - 1] + 13)
            val over = at.last() - (bottom + 2)
            if (over > 0) { at[at.size - 1] -= over; for (i in at.size - 2 downTo 0) at[i] = minOf(at[i], at[i + 1] - 13) }
            order.forEachIndexed { i, k ->
                append("<circle cx=\"${c(right)}\" cy=\"${c(y(ys[k].last().toDouble()))}\" r=\"4\" fill=\"${series[k].colour}\" stroke=\"#fff\" stroke-width=\"2\"/>")
                append("<text class=\"end\" x=\"${c(right + 9)}\" y=\"${c(at[i])}\">").append(esc(series[k].name)).append("</text>")
            }
        }
        append("<line class=\"cross\" y1=\"${c(top)}\" y2=\"${c(bottom)}\" x1=\"0\" x2=\"0\" visibility=\"hidden\"/></svg>\n")
        if (series.size <= 4) append("<p class=\"key\">").append(esc(S.repDashed)).append("</p>\n")
    }

    private const val CSS = """
:root{color-scheme:light}*{box-sizing:border-box}
body{margin:0;background:#f4f5f7;color:#191919;font:15px/1.5 system-ui,"Segoe UI","Noto Sans TC","Noto Sans SC","Microsoft JhengHei","Microsoft YaHei",sans-serif}
main{max-width:860px;margin:0 auto;padding:32px 40px 24px;background:#fff}
h1{font-size:26px;line-height:1.25;margin:0}h2{font-size:18px;margin:32px 0 10px}h3{font-size:15px;margin:20px 0 4px}
.sub,.note,.key,footer{color:#666}.sub{margin:4px 0 20px}.note,.key{font-size:13px;margin:6px 0}
img{display:block;width:100%;height:auto;border-radius:6px;background:#000}
.scroll{overflow-x:auto}table{border-collapse:collapse;width:100%;font-size:14px;font-variant-numeric:tabular-nums}
th,td{text-align:left;padding:6px 14px 6px 0;border-bottom:1px solid #e6e6e6;vertical-align:top}
th{color:#666;font-weight:600;font-size:13px}td:first-child{font-weight:600}td{white-space:nowrap}
.chart{display:block;width:100%;height:auto;margin:4px 0}.chart text{font-size:12px;fill:#666}.chart .end{fill:#191919}
.grid{stroke:#e6e6e6}.axis{stroke:#b5b5b5}.trend{stroke:#666;stroke-width:1.5;stroke-dasharray:6 4}.cross{stroke:#8a8a8a}
.legend{display:flex;flex-wrap:wrap;gap:4px 16px;font-size:13px}.legend i{display:inline-block;width:14px;height:3px;border-radius:2px;margin-right:6px;vertical-align:middle}
.tip{position:absolute;pointer-events:none;background:#fff;border:1px solid #d5d5d5;border-radius:6px;padding:6px 10px;font-size:13px;box-shadow:0 2px 8px #0002;font-variant-numeric:tabular-nums}
.tip i{display:inline-block;width:10px;height:3px;margin-right:6px;vertical-align:middle}
footer{margin-top:32px;font-size:13px}
@media (max-width:600px){main{padding:20px 16px}}
@media print{body{background:#fff}main{max-width:none;padding:0}h2,h3,.legend,h2+.note{break-after:avoid}.key{break-before:avoid}.chart,tr,img{break-inside:avoid}img{max-height:150mm;width:auto;max-width:100%}.tip,.cross{display:none}}
"""

    /** The value under the pointer, on every chart. */
    private const val JS = """
document.querySelectorAll('svg.chart').forEach(function(s){
 var X=JSON.parse(s.dataset.x),Y=JSON.parse(s.dataset.y),P=JSON.parse(s.dataset.p),N=s.dataset.n.split('|'),C=s.dataset.c.split('|'),tip=null,line=s.querySelector('.cross');
 function off(){if(tip){tip.remove();tip=null}line.setAttribute('visibility','hidden')}
 s.addEventListener('pointerleave',off);
 s.addEventListener('pointermove',function(e){
  var b=s.getBoundingClientRect(),k=760/b.width,v=P[4]+((e.clientX-b.left)*k-P[0])/(P[1]-P[0])*(P[5]-P[4]),i=0;
  for(var j=1;j<X.length;j++)if(Math.abs(X[j]-v)<Math.abs(X[i]-v))i=j;
  var px=P[0]+(X[i]-P[4])/(P[5]-P[4])*(P[1]-P[0]);
  line.setAttribute('x1',px);line.setAttribute('x2',px);line.setAttribute('visibility','visible');
  if(!tip){tip=document.createElement('div');tip.className='tip';document.body.appendChild(tip)}
  tip.textContent=String(X[i]);
  Y.forEach(function(y,n){var r=document.createElement('div'),c=document.createElement('i');c.style.background=C[n];r.appendChild(c);r.appendChild(document.createTextNode(N[n]+'  '+y[i].toFixed(2)+' '+s.dataset.u));tip.appendChild(r)});
  var left=window.scrollX+b.left+px/k+12;if(left+tip.offsetWidth>window.scrollX+document.documentElement.clientWidth-8)left-=tip.offsetWidth+24;
  tip.style.left=left+'px';tip.style.top=(window.scrollY+b.top+12)+'px'})});
"""
}
