package com.magnity.viewer.pipeline

/** The int16 NPU models' value conversions in native code (npu_io.cpp, vectorised): the whole
 *  picture passes through both every frame. */
internal object NpuIo {
    init { System.loadLibrary("magviewer_ncnn") }

    /** x / [scale], rounded and held to int16, into [out] (as long as [x]). */
    external fun toInt16(x: FloatArray, scale: Float, out: ShortArray)

    /** The top left [w] × [h] of [src] (rows [stride] long) times [scale], into [out]. */
    external fun fromInt16(src: ShortArray, scale: Float, w: Int, h: Int, stride: Int, out: FloatArray)
}
