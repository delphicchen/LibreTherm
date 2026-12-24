package com.magnity.viewer.pipeline

/** Which fixed-shape NPU model a frame runs on, and how a smaller frame is laid on a bigger
 *  one ([LiteRtSr]). */
internal object NpuCanvas {
    /** Frame shapes with NPU models of their own; the rest share the canvas. */
    val EXACT = setOf(160 to 120, 120 to 160, 256 to 192, 192 to 256)
    private const val CANVAS_LONG = 320
    private const val CANVAS_SHORT = 240
    /** The deepest network off its own shape (v8c light: 12 convs of 3×3) reaches 12 px. */
    const val MIRROR = 16

    /** The network shape a [w] × [h] frame runs on: its own, or the canvas it fits (else
     *  its own, for which there is no file: ncnn). */
    fun net(w: Int, h: Int): Pair<Int, Int> = when {
        (w to h) in EXACT -> w to h
        minOf(w, h) < MIRROR -> w to h
        w >= h && w <= CANVAS_LONG && h <= CANVAS_SHORT -> CANVAS_LONG to CANVAS_SHORT
        w <= CANVAS_SHORT && h <= CANVAS_LONG -> CANVAS_SHORT to CANVAS_LONG
        else -> w to h
    }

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
