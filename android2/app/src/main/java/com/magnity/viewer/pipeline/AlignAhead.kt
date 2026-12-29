package com.magnity.viewer.pipeline

/**
 * The first part of a multi-frame model's input ([NcnnUpscaler.aligned]), made on the processing loop while the
 * NPU still draws the frame before: a camera with many pixels leaves the render thread no time for it at 30 fps.
 * One instance, one thread.
 */
class AlignAhead {
    private var stack = FloatArray(0)
    /** One being written, one in the render thread's mailbox, one being read there, one to spare. */
    private val ring = arrayOfNulls<FloatArray>(4)
    private var next = 0

    /** [field] and the ones before it (newest first, same size) for a model of [frames] frames, as
     *  [NcnnUpscaler.render] would align them itself; null when that failed. Good for the next three calls. */
    fun of(field: FloatArray, before: List<FloatArray>, frames: Int, w: Int, h: Int, lo: Float, hi: Float): FloatArray? {
        val n = w * h
        if (field.size != n || frames < 2) return null
        val all = listOf(field) + before.filter { it.size == n }.take(frames - 1)
        if (stack.size != frames * n) stack = FloatArray(frames * n)
        all.forEachIndexed { i, f -> f.copyInto(stack, i * n) }
        val size = frames * n + 2 * (frames - 1)
        val dst = ring[next]?.takeIf { it.size == size } ?: FloatArray(size).also { ring[next] = it }
        next = (next + 1) % ring.size
        return dst.takeIf { nativeAlignAhead(stack, all.size, frames, w, h, lo, hi, it) }
    }

    private external fun nativeAlignAhead(field: FloatArray, planes: Int, frames: Int, w: Int, h: Int,
                                          lo: Float, hi: Float, dst: FloatArray): Boolean

    companion object { init { System.loadLibrary("magviewer_ncnn") } }
}
