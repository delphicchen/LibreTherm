package com.magnity.viewer.usb

/**
 * What a 384×290 frame of the Thermal Master X3 holds, platform-free (the desktop tests run
 * it). 288 rows of 2 bytes a pixel, then 2 info rows. As the camera starts it is a YUYV
 * picture; with the AC020's stream source switched to TPD ("temperature data") it should be
 * u16 temperatures, 1/64 K as from the Tiny2C — or 1/16 K, as some InfiRay modules send.
 */
internal object X3Frames {
    const val W = 384
    const val H = 288
    const val STREAM_H = 290
    const val BYTES = W * H * 2

    enum class Kind { PICTURE, TEMPS, OTHER }

    /** [lo]..[hi] and [mean] are the raw u16 values; [div] the units per kelvin for TEMPS. */
    class Look(val kind: Kind, val lo: Int, val hi: Int, val mean: Int, val div: Int)

    /** The room a real scene's mean must lie in, °C: anything else is not called temperatures. */
    private val SCENE = -40f..200f

    fun u16(b: ByteArray, i: Int): Int = (b[2 * i].toInt() and 0xff) or ((b[2 * i + 1].toInt() and 0xff) shl 8)

    fun celsius(raw: Int, div: Int): Float = raw.toFloat() / div - 273.15f

    fun look(b: ByteArray, n: Int): Look {
        val px = W * H
        if (n < BYTES) return Look(Kind.OTHER, 0, 0, 0, 0)
        var lo = 0xffff; var hi = 0; var sum = 0L; var grey = 0; var jumps = 0L; var last = b[1].toInt() and 0xff
        for (i in 0 until px) {
            val v = u16(b, i)
            if (v < lo) lo = v
            if (v > hi) hi = v
            sum += v
            val c = v shr 8                                // a YUYV picture's U / V: near 128 when grey
            if (c in 120..136) grey++
            jumps += kotlin.math.abs(c - last); last = c   // and jumping between the two when coloured
        }
        val mean = (sum / px).toInt()
        if (grey > px * 9L / 10 || jumps > 2L * px) return Look(Kind.PICTURE, lo, hi, mean, 0)
        // ÷64 puts any real scene at raw ≥ 14 700, ÷16 below 14 000 (Tiny1Source.scaleShift)
        val div = if (mean >= 14_000) 64 else 16
        val temps = lo != hi && celsius(mean, div) in SCENE
        return Look(if (temps) Kind.TEMPS else Kind.OTHER, lo, hi, mean, div)
    }

    /** Roughly the °C behind the camera's hottest / coldest [answer] (°C as its library reads them, which
     *  they are not): a line through one X3's printer bed against the maker's app (#104) — 165.8 ↔ 9.3,
     *  212.8 ↔ 24.9, 267.0 ↔ 42, 338.1 ↔ 63.5, 413.3 ↔ 84 — within 1.2 °C at all five. An ice pack (−9 °C)
     *  reads 7 to 10 °C too cold on it: less sure below [ROUGH_FROM]. An estimate until the way itself is known. */
    fun rough(answer: Float): Float = ROUGH_SLOPE * answer + ROUGH_OFFSET
    const val ROUGH_SLOPE = 0.302f
    const val ROUGH_OFFSET = -39.6f
    const val ROUGH_FROM = 5f

    /** milli-°C, row by row. */
    fun temps(b: ByteArray, div: Int): IntArray =
        IntArray(W * H) { (u16(b, it) * 1000L / div).toInt() - 273_150 }

    /** The picture's brightness as a field for the viewer's own drawing (palette, Thermal SR). A
     *  tenth per grey level puts its noise and contrast where temperatures have theirs, which
     *  is what the denoiser and the display range expect. */
    fun brightness(b: ByteArray): FloatArray = FloatArray(W * H) { (b[2 * it].toInt() and 0xff) * GREY_STEP }
    const val GREY_STEP = 0.1f

    /** The picture's brightness bytes alone. */
    fun luma(b: ByteArray): ByteArray = ByteArray(W * H) { b[2 * it] }

    /** The picture's brightness as grey ARGB pixels, its 1st..99th percentile over the full
     *  scale: the X3's own is very dark (mean 4 of 255 in issue #99's frames). */
    fun grey(b: ByteArray): IntArray {
        val n = W * H
        val hist = IntArray(256)
        for (i in 0 until n) hist[b[2 * i].toInt() and 0xff]++
        fun at(share: Float): Int {
            var k = 0
            for (v in 0..255) { k += hist[v]; if (k >= n * share) return v }
            return 255
        }
        val lo = at(0.01f); val hi = maxOf(at(0.99f), lo + 1)
        return IntArray(n) {
            val y = (((b[2 * it].toInt() and 0xff) - lo) * 255 / (hi - lo)).coerceIn(0, 255)
            (0xff shl 24) or (y shl 16) or (y shl 8) or y
        }
    }
}
