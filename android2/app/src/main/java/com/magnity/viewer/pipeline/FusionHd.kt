package com.magnity.viewer.pipeline

import java.nio.ByteBuffer

/**
 * The fused picture drawn finer (cpp/fusion_hd.h): [Fusion]'s registration and mixes from the
 * visible camera's larger frames, with every sample interpolated and the edge lines thinned.
 * One object per thread that draws; it keeps the turned frame and the edge map between calls.
 * The luma comes as a direct buffer or an array, w × h in sensor orientation, turned upright
 * by the mounting rotation; the frame's id tells a new frame from the last one.
 */
internal class FusionHd : AutoCloseable {

    private var handle = nativeNew()

    /** EDGES ([lines]) or BLEND into [img] in place; [gate] as [Fusion.compose]'s. False = the
     *  native side refused, nothing drawn. */
    fun overlay(buf: ByteBuffer?, arr: ByteArray?, w: Int, h: Int, rotation: Int, id: Long, img: ArgbImage,
                lines: Boolean, strength: Float, zoom: Float, dx: Float, dy: Float,
                gate: FloatArray?, gw: Int, gh: Int): Boolean =
        nativeOverlay(handle, buf, arr, w, h, rotation, id, img.px, img.w, img.h, lines, strength,
                      zoom, dx, dy, gate, gw, gh)

    /** [Fusion.composeWide], into [reuse] when it has the frame's size; [thermal] null = the
     *  visible frame and the outline alone. Null = refused. */
    fun wide(thermal: IntArray?, tw: Int, th: Int, buf: ByteBuffer?, arr: ByteArray?, w: Int, h: Int, id: Long,
             strength: Float, zoom: Float, dx: Float, dy: Float, rotation: Int, view: Float,
             reuse: IntArray, cover: ByteArray?): Fusion.WideResult? {
        val out = reuse.takeIf { it.size == w * h } ?: IntArray(w * h)
        val win = Fusion.wideWindow(zoom, dx, dy, view)
        if (!nativeWide(handle, buf, arr, w, h, rotation, id, thermal, tw, th, cover, strength, zoom, dx, dy,
                        win[0], win[1], win[2], out)) return null
        val turned = rotation == 90 || rotation == 270
        val side = 1f / zoom.coerceAtLeast(0.05f)
        return Fusion.WideResult(out, if (turned) h else w, if (turned) w else h,
                                 (0.5f + dx - 0.5f * side - win[0]) / win[2],
                                 (0.5f + dy - 0.5f * side - win[1]) / win[2], side / win[2], side / win[2])
    }

    override fun close() { nativeFree(handle); handle = 0 }

    companion object {
        /** Whether the native side is there at all. */
        val available: Boolean by lazy { runCatching { System.loadLibrary("magviewer_ncnn") }.isSuccess }

        /**
         * A camera frame's planes (YUV_420_888, direct buffers: luma rows of [ys] bytes, chroma
         * strides [cs] / [cp]) tightly packed into [y] and, unless null, [uv] (U V pairs), and
         * its luma at half the size into [half], with that one's colour in [halfColor] ([w] / 4 ×
         * [h] / 4, needs [uv]). False = not laid out as expected.
         */
        fun take(sy: ByteBuffer, ys: Int, su: ByteBuffer, sv: ByteBuffer, cs: Int, cp: Int, w: Int, h: Int,
                 y: ByteBuffer, uv: ByteBuffer?, half: ByteArray, halfColor: Chroma?): Boolean =
            nativeTake(sy, ys, su, sv, cs, cp, w, h, y, uv, half, halfColor?.u, halfColor?.v)

        @JvmStatic private external fun nativeNew(): Long
        @JvmStatic private external fun nativeFree(handle: Long)
        @JvmStatic private external fun nativeOverlay(
            handle: Long, buf: ByteBuffer?, arr: ByteArray?, w: Int, h: Int, rotation: Int, id: Long,
            px: IntArray, pw: Int, ph: Int, lines: Boolean, strength: Float, zoom: Float, dx: Float, dy: Float,
            gate: FloatArray?, gw: Int, gh: Int): Boolean
        @JvmStatic private external fun nativeWide(
            handle: Long, buf: ByteBuffer?, arr: ByteArray?, w: Int, h: Int, rotation: Int, id: Long,
            thermal: IntArray?, tw: Int, th: Int, cover: ByteArray?, strength: Float, zoom: Float, dx: Float,
            dy: Float, left: Float, top: Float, side: Float, out: IntArray): Boolean
        @JvmStatic private external fun nativeTake(
            sy: ByteBuffer, ys: Int, su: ByteBuffer, sv: ByteBuffer, cs: Int, cp: Int, w: Int, h: Int,
            y: ByteBuffer, uv: ByteBuffer?, half: ByteArray, hu: ByteArray?, hv: ByteArray?): Boolean
    }
}
