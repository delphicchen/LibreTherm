package com.magnity.viewer.usb

import kotlin.math.abs

/**
 * The user's own line from the Thermal Master X3's answers to °C, as the first app's "Add cal point"
 * had for raw counts: one surface of known temperature moves [X3Frames.rough]'s line, two or more
 * far enough apart give it their own slope too. Platform-free (the desktop tests run it).
 */
internal class X3Calibration(val points: List<Point> = emptyList()) {
    /** The camera's [answer] at a surface of [celsius]. */
    data class Point(val answer: Float, val celsius: Float)

    private val slope: Float
    private val offset: Float

    init {
        val a = points.map { it.answer.toDouble() }
        val c = points.map { it.celsius.toDouble() }
        val ma = if (a.isEmpty()) 0.0 else a.average()
        val mc = if (c.isEmpty()) 0.0 else c.average()
        val own = if (points.isEmpty() || a.max() - a.min() < APART) null
                  else a.indices.sumOf { (a[it] - ma) * (c[it] - mc) } / a.sumOf { (it - ma) * (it - ma) }
        slope = own?.toFloat() ?: X3Frames.ROUGH_SLOPE
        offset = if (points.isEmpty()) X3Frames.ROUGH_OFFSET else (mc - slope * ma).toFloat()
    }

    /** The points give no usable line: a mistyped temperature, most likely. */
    private val sane get() = slope in SLOPES

    fun celsius(answer: Float): Float = slope * answer + offset

    /** With one more point; one at the same answer is replaced. Null: it does not fit the others. */
    fun plus(answer: Float, celsius: Float): X3Calibration? {
        val kept = points.filter { abs(it.answer - answer) > SAME } + Point(answer, celsius)
        return X3Calibration(kept.takeLast(MOST)).takeIf { it.sane }
    }

    fun text(): String = points.joinToString(";") { "${it.answer}:${it.celsius}" }

    companion object {
        /** Answers this far apart (about 9 °C) give a slope. */
        const val APART = 30f
        /** Answers this close (about 1.5 °C) are the same surface measured again. */
        const val SAME = 5f
        const val MOST = 8
        /** Half to twice [X3Frames.ROUGH_SLOPE]. */
        private val SLOPES = X3Frames.ROUGH_SLOPE / 2..X3Frames.ROUGH_SLOPE * 2

        /** What an X3 is read with now; set from the settings. */
        @Volatile var current = X3Calibration()

        fun parse(text: String): X3Calibration = X3Calibration(text.split(';').mapNotNull { p ->
            val v = p.split(':').mapNotNull { it.toFloatOrNull()?.takeIf(Float::isFinite) }
            if (v.size == 2) Point(v[0], v[1]) else null
        }).takeIf { it.sane } ?: X3Calibration()

        /** The mean of the last answers, null unless there are [n] and they hold still. */
        fun steady(last: List<Float>, n: Int = 3): Float? =
            last.takeLast(n).takeIf { it.size == n && it.max() - it.min() <= SAME }?.average()?.toFloat()
    }
}
