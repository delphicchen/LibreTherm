package com.magnity.viewer.pipeline

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Frame interpolation's warp on the GPU (Android 13+, AGSL), so the in-between frame is
 * never made as a bitmap. [FrameInterp.flowHalf] writes the flow and the blend weight on the
 * small field into [buffer]; [frame] turns that into an RGBA_F16 bitmap; the screen then
 * draws the two real display frames through [shader], each sampled half-way along the flow
 * straight onto the screen — the CPU warp (frame_interp.cpp) builds the frame into a bitmap
 * the screen then scales again. Same arithmetic otherwise: the flow and the weight bilinear
 * between field pixels (here the texture unit's filtering), the frames sampled bilinearly
 * and clamped at their edges, the newer one weighted where the two disagree.
 *
 * Two threads: the present thread makes frames ([buffer], [frame], [render]); the UI thread
 * draws them ([shader]).
 */
@RequiresApi(33)
class GpuWarp {
    /** One in-between frame: the two real display frames and the flow between them. Wide
     *  search: [prev] / [cur] are the thermal pictures, drawn into [inset] (normalised to
     *  [base], the visible frame of the moment in between) at opacity [alpha]; [vivid]: mixed
     *  as FusionHd does, the thermal colours kept ([wideShader]). */
    class Frame(val prev: Bitmap, val cur: Bitmap, val flow: Bitmap,
                val base: Bitmap? = null, val inset: android.graphics.RectF? = null, val alpha: Float = 1f,
                val vivid: Boolean = false)

    private val uiShader = RuntimeShader(SHADER)        // compiles here: throws if it cannot
    private val flows = arrayOfNulls<Bitmap>(3)          // in turn: never the one on screen
    private var nextFlow = 0
    private var buf: ByteBuffer? = null

    /** Where [FrameInterp.flowHalf] writes a w×h field's flow (present thread). */
    fun buffer(w: Int, h: Int): ByteBuffer {
        val b = buf?.takeIf { it.capacity() == w * h * 8 }
            ?: ByteBuffer.allocateDirect(w * h * 8).order(ByteOrder.nativeOrder()).also { buf = it }
        b.rewind()
        return b
    }

    /** [buffer]'s flow as the in-between frame of [prev] and [cur] (present thread). */
    fun frame(prev: Bitmap, cur: Bitmap, w: Int, h: Int): Frame {
        val i = nextFlow
        nextFlow = (i + 1) % flows.size
        val flow = flows[i]?.takeIf { it.width == w && it.height == h }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.RGBA_F16).also { flows[i] = it }
        val b = buffer(w, h)
        flow.copyPixelsFromBuffer(b)
        return Frame(prev, cur, flow)
    }

    /** The shader drawing [f] with its display frames' top-left at ([ox], [oy]) and scaled
     *  to [dw]×[dh] — the rect drawImage would put the frame in (UI thread). */
    fun shader(f: Frame, ox: Float, oy: Float, dw: Float, dh: Float): Shader =
        configure(uiShader, f, ox, oy, dw, dh)

    private var wideUi: RuntimeShader? = null

    /** [shader] for a [Frame.vivid] frame, mixed with its base, which is drawn at ([bx], [by])
     *  and [bw]×[bh]: opaque, no paint alpha (UI thread). Null = this phone will not compile it. */
    fun wideShader(f: Frame, ox: Float, oy: Float, dw: Float, dh: Float,
                   bx: Float, by: Float, bw: Float, bh: Float): Shader? {
        val base = f.base ?: return null
        val s = wideUi ?: runCatching { RuntimeShader(WIDE_SHADER) }.getOrNull()?.also { wideUi = it } ?: return null
        s.setInputShader("base", linear(base))
        val kx = base.width / bw; val ky = base.height / bh
        s.setFloatUniform("baseMap", kx, ky, -bx * kx, -by * ky)
        s.setFloatUniform("weight", f.alpha)
        return configure(s, f, ox, oy, dw, dh)
    }

    /** [f] drawn at its display frames' own size, off screen (present thread): the one-off
     *  check against the CPU warp. Its own shader object — the UI thread's is not shared. */
    fun render(f: Frame): Bitmap {
        val w = f.cur.width; val h = f.cur.height
        val paint = android.graphics.Paint()
        paint.shader = configure(RuntimeShader(SHADER), f, 0f, 0f, w.toFloat(), h.toFloat())
        val pic = android.graphics.Picture()
        pic.beginRecording(w, h).drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        pic.endRecording()
        val hw = Bitmap.createBitmap(pic, w, h, Bitmap.Config.HARDWARE)
        return hw.copy(Bitmap.Config.ARGB_8888, false).also { hw.recycle() }
    }

    private fun configure(s: RuntimeShader, f: Frame, ox: Float, oy: Float, dw: Float, dh: Float): Shader {
        val w = f.cur.width.toFloat(); val h = f.cur.height.toFloat()
        s.setInputShader("prev", linear(f.prev))
        s.setInputShader("cur", linear(f.cur))
        s.setInputBuffer("flow", linear(f.flow))          // data: no colour conversion
        s.setFloatUniform("origin", ox, oy)
        s.setFloatUniform("scale", dw / w, dh / h)
        s.setFloatUniform("fieldScale", w / f.flow.width, h / f.flow.height)
        s.setFloatUniform("size", w, h)
        return s
    }

    private fun linear(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        .apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }

    companion object {
        /** Coordinates with pixel centres at +0.5, as AGSL's; frame_interp.cpp's warp has them
         *  at whole numbers, hence its "− 0.5"s, which cancel out here. */
        private const val WARP = """
            uniform shader prev;        // the two real display frames
            uniform shader cur;
            uniform shader flow;        // per field pixel: flow (field px), the newer frame's weight
            uniform float2 origin;      // the display frames' top-left, in draw coordinates
            uniform float2 scale;       // draw units per display-frame pixel
            uniform float2 fieldScale;  // display-frame pixels per field pixel
            uniform float2 size;        // display frame width, height

            half3 between(float2 p) {
                float2 q = (p - origin) / scale;
                float4 f = float4(flow.eval(q / fieldScale));
                float2 d = 0.5 * fieldScale * f.rg;
                half4 a = prev.eval(clamp(q - d, float2(0.5), size - 0.5));
                half4 b = cur.eval(clamp(q + d, float2(0.5), size - 0.5));
                return mix(a.rgb, b.rgb, half(f.b));
            }
        """
        private const val SHADER = WARP + """
            half4 main(float2 p) { return half4(between(p), 1.0); }
        """
        /** Into the visible frame as fusion_hd.h's wide() mixes: 1.6 is its CHROMA. */
        private const val WIDE_SHADER = WARP + """
            uniform shader base;
            uniform float4 baseMap;     // draw coordinates to base pixels: scale, offset
            uniform float weight;

            half4 main(float2 p) {
                half3 t = between(p);
                half grey = base.eval(p * baseMap.xy + baseMap.zw).r;
                half y = dot(t, half3(0.299, 0.587, 0.114));
                half s = half(weight);
                return half4(clamp((1.0 - s) * grey + s * y + min(1.6 * s, 1.0) * (t - y), 0.0, 1.0), 1.0);
            }
        """
    }
}
