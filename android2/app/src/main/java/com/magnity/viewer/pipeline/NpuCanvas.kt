package com.magnity.viewer.pipeline

/** Which fixed-shape NPU model a frame runs on, and how a smaller frame is laid on a bigger
 *  one ([LiteRtSr]). */
internal object NpuCanvas {
    /** Frame shapes with NPU models of their own; the rest share the canvas. */
    val EXACT = setOf(160 to 120, 120 to 160, 256 to 192, 192 to 256)
    /** The canvases, long × short side, smallest first; the larger one is the Thermal Master X3's. */
    private val CANVASES = listOf(320 to 240, 384 to 288)
    /** The deepest network off its own shape (v9 light: 12 convs of 3×3) reaches 12 px. */
    const val MIRROR = 16

    /** The network shape a [w] × [h] frame runs on: its own, or the smallest canvas it fits (else
     *  its own, for which there is no file: ncnn). */
    fun net(w: Int, h: Int): Pair<Int, Int> {
        if ((w to h) in EXACT || minOf(w, h) < MIRROR) return w to h
        for ((long, short) in CANVASES) {
            if (w >= h && w <= long && h <= short) return long to short
            if (w <= short && h <= long) return short to long
        }
        return w to h
    }

    /** The frame runs on the largest canvas. */
    fun isLarge(w: Int, h: Int): Boolean = net(w, h).let { maxOf(it.first, it.second) == CANVASES.last().first && (w to h) !in EXACT }

    /** [src] (w × h × c) into the top left of [dst] (netW × netH × c), mirrored up to
     *  [MIRROR] px to the right and below; the rest of [dst] is left alone. */
    fun lay(src: FloatArray, w: Int, h: Int, c: Int, dst: FloatArray, netW: Int, netH: Int) {
        val mx = minOf(MIRROR, netW - w)
        val my = minOf(MIRROR, netH - h)
        val row = netW * c
        for (y in 0 until h) {
            val d = y * row
            src.copyInto(dst, d, y * w * c, (y + 1) * w * c)
            for (x in 0 until mx) {
                val from = d + (w - 1 - x) * c
                dst.copyInto(dst, d + (w + x) * c, from, from + c)
            }
        }
        for (y in 0 until my) {
            val from = (h - 1 - y) * row
            dst.copyInto(dst, (h + y) * row, from, from + (w + mx) * c)
        }
    }
}
