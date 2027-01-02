package com.magnity.viewer.usb

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Temperatures from the raw frames of a HIKMICRO Mini2 V2 (2BDF:0102, issue #111), which sends raw
 * sensor values whatever stream it is asked for. Its 256x344 frame ([LEN] bytes) is 256×192 u16 raw
 * values, 4 rows of state, an NV12 picture and 4 rows that start with the camera's own readings:
 *
 *     FFFF EEEE | max code, x, y | min code, x, y | mean | centre | … | word 15 raw at max, 16 raw at min
 *
 * (code / 64 − 50 = °C; x and y 0…1000 of the landscape picture). Up to word 9 this is what
 * Krastanov's notes give for the HT-203U (github.com/Krastanov/ht-203u-linux, CC0); words 15 and 16
 * come from laurian79's two frames in #111. So each frame names two raw values with their °C.
 *
 * Raw values follow the infrared power that arrives, so a [power] curve through those two points
 * gives every pixel; the emissivity and the rest of what the camera corrects for is in them. On the
 * two frames the centre comes out 0.06 and 0.10 °C from the one the camera names.
 *
 * Not thread-safe: the stream's reader owns it. [report] may be read from any thread.
 */
internal class HikRawScale {
    /** Raw values per unit of [power], and the raw value of no power: raw = [zero] + [gain] × power. */
    private var gain = START_GAIN
    private var zero = 0f
    private var ready = false
    private val last = IntArray(WORDS)

    /** The readings in use, and how far the centre was off when they came. */
    @Volatile var report = "no readings yet"; private set
    @Volatile var readings = 0; private set

    /** The frame as 192×256 (portrait) milli-°C, or null while the camera has named no readings. */
    fun temps(b: ByteArray, n: Int): IntArray? {
        if (!isRaw(b, n)) return null
        learn(b)
        if (!ready) return null
        var lo = 0xffff; var hi = 0
        for (i in 0 until PX) { val v = u16(b, i * 2); if (v < lo) lo = v; if (v > hi) hi = v }
        val lut = IntArray(hi - lo + 1) { (celsius((lo + it - zero) / gain) * 1000f).roundToInt() }
        return IntArray(PX) { i ->                       // landscape, turned clockwise
            lut[u16(b, ((ROWS - 1 - i % ROWS) * COLS + i / ROWS) * 2) - lo]
        }
    }

    /** Take the readings in [b] if they are new and make sense; the camera renews them ~2.5 times a second. */
    private fun learn(b: ByteArray) {
        val w = IntArray(WORDS) { u16(b, INFO + it * 2) }
        if (w.contentEquals(last)) return
        val rawHi = w[15]; val rawLo = w[16]
        if (w[2] == 0 || w[5] == 0 || w[2] < w[5] || rawLo == 0 || rawHi < rawLo) return   // the first ones may be empty
        w.copyInto(last)
        val pHi = power(code(w[2])); val pLo = power(code(w[5]))
        val span = rawHi - rawLo
        // the closer the two points, the less their distance says: then the gain they gave before
        val own = if (pHi > pLo) span / (pHi - pLo) else 0f
        if (own > 0f && span >= SPAN_SURE) gain = own
        else if (own > 0f && span > SPAN_MIN) {
            val t = (span - SPAN_MIN) / (SPAN_SURE - SPAN_MIN).toFloat()
            gain += (own - gain) * t
        }
        zero = (rawHi + rawLo) / 2f - gain * (pHi + pLo) / 2f
        ready = true
        readings++
        val mid = celsius((u16(b, (ROWS / 2 - 1) * COLS * 2 + (COLS / 2 - 1) * 2) - zero) / gain)
        report = "%.1f…%.1f °C at raw %d…%d · centre %.2f, camera %.2f · gain %.0f · #%d"
            .format(java.util.Locale.US, code(w[5]), code(w[2]), rawLo, rawHi, mid, code(w[9]), gain, readings)
    }

    companion object {
        const val COLS = 256
        const val ROWS = 192
        private const val PX = COLS * ROWS
        /** 256x344 YUY2. */
        const val LEN = COLS * 344 * 2
        private const val STATE = (ROWS + 1) * COLS * 2
        private const val INFO = 340 * COLS * 2
        private const val WORDS = 17
        /** Planck's curve at one wavelength, 14388 / 1430 = 10.1 µm: within 0.3 % of the span of the
         *  whole 8–14 µm band between two known points, −20…550 °C. */
        private const val B = 1430f
        /** [gain] until two points far enough apart come: the mean of the two frames in #111. */
        private const val START_GAIN = 197_400f
        /** Raw values between the two points (25 are about 1 °C at room temperature): from
         *  [SPAN_SURE] on they set the gain alone, at [SPAN_MIN] and below not at all. */
        private const val SPAN_SURE = 100
        private const val SPAN_MIN = 30

        /** Infrared power at [c] °C, and back. */
        internal fun power(c: Float): Float = 1f / (exp(B / (c + 273.15f)) - 1f)
        internal fun celsius(p: Float): Float =
            if (p <= 1e-4f) -100f else (B / ln(1f / p + 1f) - 273.15f).coerceIn(-100f, 1000f)

        private fun code(v: Int): Float = v / 64f - 50f
        private fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)

        /** Is [b] such a frame? By its size, the two marks, and the picture's size behind the first. */
        fun isRaw(b: ByteArray, n: Int): Boolean =
            n == LEN && u16(b, STATE) == 0xCCDD && u16(b, STATE + 2) == 0xAABB &&
                u16(b, STATE + 4) == ROWS && u16(b, STATE + 8) == COLS &&
                u16(b, INFO) == 0xFFFF && u16(b, INFO + 2) == 0xEEEE
    }
}
