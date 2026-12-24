package com.magnity.viewer.pipeline

/** The int16 NPU models' value conversions in native code (npu_io.cpp, vectorised): the whole
 *  picture passes through both every frame. */
internal object NpuIo {
    init { System.loadLibrary("magviewer_ncnn") }

    /** x / [scale], rounded and held to int16, into [out] (as long as [x]). */
    external fun toInt16(x: FloatArray, scale: Float, out: ShortArray)

    /** The top left [w] × [h] of [src] (rows [stride] long) times [scale], into [out]. */
    external fun fromInt16(src: ShortArray, scale: Float, w: Int, h: Int, stride: Int, out: FloatArray)

    /** AI 對齊's inputs: [nw] × [nh] cells, each the mean of 4 × 4 samples src[xs[i] + ys[j]]
     *  ([xs] 4·nw, [ys] 4·nh long). Luma bytes → 0…1. */
    external fun boxLuma(src: ByteArray, xs: IntArray, ys: IntArray, nw: Int, nh: Int, out: FloatArray)

    /** As [boxLuma] for a field, each sample mapped [lo] … [lo] + [range] → 0…1 and held there. */
    external fun boxField(src: FloatArray, lo: Float, range: Float, xs: IntArray, ys: IntArray, nw: Int, nh: Int,
                          out: FloatArray)

    /** (x − mean) / sqrt(var + 1e-4) of all of [x] into [out]. */
    external fun standardise(x: FloatArray, out: FloatArray)
}
