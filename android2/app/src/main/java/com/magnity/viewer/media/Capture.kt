package com.magnity.viewer.media

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.location.Location
import android.media.ExifInterface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import com.magnity.viewer.ui.MarkerStyle
import com.magnity.viewer.ui.FrameResult
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Screenshot / video output. Everything here runs off the main thread: screenshots on
 * Dispatchers.IO, video frames on the processing loop right after a frame is built.
 */
object FrameComposer {
    /** Output image is the 4× grid (640×480 or 480×640), or twice that when the frame has the
     *  pixels for it ([finer]), so files are consistent whatever display upscale is selected. */
    const val SCALE = 4
    /** CTR marker colour (the live view's ACCENT). */
    private val CENTER = Color.rgb(0x58, 0xA6, 0xFF)
    private const val BAR_MIN = 72
    /** A wide-search picture with a longer side than this is an HD one. */
    private const val WIDE_HD_MIN = 1000

    /**
     * Composed size, padded so both edges are multiples of 16: hardware H.264/HEVC
     * encoders require that alignment, and an unaligned height made every encoder
     * refuse the format (480×712 / 640×552) — recording failed at configure().
     * The extra rows land in the colour-bar strip, which is drawn to fill whatever
     * height is left.
     */
    fun outSize(fr: FrameResult): Pair<Int, Int> {
        val (iw, ih) = imageSize(fr)
        return align16(iw) to align16(ih + BAR_MIN)
    }

    /** Image area: the 4× thermal grid, or in wide-search fusion the whole visible frame
     *  (about that size, or twice it in HD) with the thermal grid inset inside it. */
    private fun imageSize(fr: FrameResult): Pair<Int, Int> =
        if (fr.inset == null) fr.w * SCALE to fr.h * SCALE
        else fr.bitmap.width / finer(fr) to fr.bitmap.height / finer(fr)

    /** How many times finer than [imageSize] the frame's own pixels are (HD: 2). */
    fun finer(fr: FrameResult): Int =
        if (fr.inset == null) (fr.bitmap.width / (fr.w * SCALE)).coerceIn(1, 2)
        else if (maxOf(fr.bitmap.width, fr.bitmap.height) > WIDE_HD_MIN) 2 else 1

    private fun align16(v: Int) = (v + 15) / 16 * 16

    /** Thermal image + MAX / MIN markers + the user's points, boxes and lines (labelled as
     *  on screen) + colour bar with range and readouts, [scale] times [outSize]: [finer] is as
     *  fine as the frame's own pixels, the marks and the text along with them. */
    fun compose(
        fr: FrameResult, lut: IntArray,
        showMax: Boolean, showMin: Boolean,
        measures: List<com.magnity.viewer.pipeline.Measure>,
        centerC: Float? = null,
        scale: Int = 1,
    ): Bitmap {
        // paints are per call: screenshot (IO) and video (processing loop) can overlap
        val filter = Paint(Paint.FILTER_BITMAP_FLAG)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 22f; color = Color.WHITE
            setShadowLayer(3f, 0f, 0f, Color.BLACK)
        }
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3f
        }
        val (ow, oh) = outSize(fr)
        val (iw, ih) = imageSize(fr)
        val out = Bitmap.createBitmap(ow * scale, oh * scale, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.scale(scale.toFloat(), scale.toFloat())
        c.drawColor(Color.rgb(0x0D, 0x11, 0x17))
        c.drawBitmap(fr.bitmap, null, Rect(0, 0, iw, ih), filter)

        // thermal grid cell centre → output pixel, through the inset rect when present
        val r = fr.inset
        fun px(gx: Int) = ((r?.left ?: 0f) + (gx + 0.5f) / fr.w * (r?.width() ?: 1f)) * iw
        fun py(gy: Int) = ((r?.top ?: 0f) + (gy + 0.5f) / fr.h * (r?.height() ?: 1f)) * ih
        fun label(x: Float, y: Float, color: Int, v: Float, tag: String? = null) {
            val label = (tag?.let { "$it " } ?: "") + com.magnity.viewer.pipeline.TempUnit.fmt(v)
            val tw = text.measureText(label)
            val tx = (x + 14f).coerceAtMost(iw - tw - 2f)
            val ty = (y - 12f).coerceAtLeast(24f)
            text.color = color
            c.drawText(label, tx, ty, text)
        }
        // the marks in the picked style, as on screen (ui.drawMark)
        fun mark(x: Float, y: Float, color: Int, own: Int) {
            ring.color = color
            fun cross(a: Float, b: Float) {
                c.drawLine(x - b, y, x - a, y, ring); c.drawLine(x + a, y, x + b, y, ring)
                c.drawLine(x, y - b, x, y - a, ring); c.drawLine(x, y + a, x, y + b, ring)
            }
            when (MarkerStyle.of(own)) {
                MarkerStyle.CROSS -> cross(0f, 14f)
                MarkerStyle.DOT -> {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG)
                    p.color = Color.BLACK; c.drawCircle(x, y, 7f, p)
                    p.color = color; c.drawCircle(x, y, 5f, p)
                }
                MarkerStyle.RING -> c.drawCircle(x, y, 10f, ring)
                else -> cross(5f, 14f)
            }
        }
        fun marker(pos: Int, color: Int, v: Float) {
            val x = px(pos % fr.w); val y = py(pos / fr.w)
            mark(x, y, color, MarkerStyle.RING)
            label(x, y, color, v)
        }
        if (showMax && !fr.videoOnly) marker(fr.maxPos, Color.rgb(0xF8, 0x51, 0x49), fr.tempMax)
        if (showMin && !fr.videoOnly) marker(fr.minPos, Color.rgb(0x3F, 0xB9, 0x50), fr.tempMin)
        // the user's measurements: a box's / line's own max and min marked inside it
        val tags = com.magnity.viewer.pipeline.Measure.labels(measures)
        val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        fun extreme(pos: Int, color: Int, v: Float) {
            val x = px(pos % fr.w); val y = py(pos / fr.w)
            dot.color = color
            c.drawCircle(x, y, 5f, dot)
            label(x, y, color, v)
        }
        measures.forEachIndexed { k, m ->
            val rd = if (fr.videoOnly) null else m.read(fr.temps, fr.w, fr.h)
            ring.color = Color.WHITE
            when (m) {
                is com.magnity.viewer.pipeline.Measure.Point -> {
                    val x = px(m.x); val y = py(m.y)
                    mark(x, y, Color.WHITE, MarkerStyle.CROSS)
                    rd?.let { label(x, y, Color.WHITE, m.main(it), tags[k]) }
                }
                is com.magnity.viewer.pipeline.Measure.Box -> {
                    // cell edges: px() is a cell centre, so step back half a cell
                    val hw = (r?.width() ?: 1f) * iw / fr.w / 2f; val hh = (r?.height() ?: 1f) * ih / fr.h / 2f
                    val rl = px(m.left) - hw; val rt = py(m.top) - hh
                    val rr = px(m.right - 1) + hw; val rb = py(m.bottom - 1) + hh
                    c.drawRect(rl, rt, rr, rb, ring)
                    rd?.let {
                        extreme(it.maxPos, Color.rgb(0xF8, 0x51, 0x49), it.max)
                        extreme(it.minPos, Color.rgb(0x3F, 0xB9, 0x50), it.min)
                        label(rr - 14f, rt, Color.WHITE, m.main(it), tags[k])
                    }
                }
                is com.magnity.viewer.pipeline.Measure.Line -> {
                    c.drawLine(px(m.x0), py(m.y0), px(m.x1), py(m.y1), ring)
                    rd?.let {
                        // the line's maximum carries its tag
                        val x = px(it.maxPos % fr.w); val y = py(it.maxPos / fr.w)
                        dot.color = Color.rgb(0xF8, 0x51, 0x49)
                        c.drawCircle(x, y, 5f, dot)
                        label(x, y, Color.rgb(0xF8, 0x51, 0x49), it.max, tags[k])
                        extreme(it.minPos, Color.rgb(0x3F, 0xB9, 0x50), it.min)
                    }
                }
            }
        }
        // CTR: gapped crosshair on the grid's geometric centre
        centerC?.let { v ->
            val x = ((r?.left ?: 0f) + 0.5f * (r?.width() ?: 1f)) * iw
            val y = ((r?.top ?: 0f) + 0.5f * (r?.height() ?: 1f)) * ih
            mark(x, y, CENTER, MarkerStyle.DEFAULT)
            label(x, y, CENTER, v)
        }

        // colour bar, centred in whatever strip is left after alignment padding
        val barTop = ih + (oh - ih - 56f) / 2f
        if (fr.videoOnly) {                      // the camera's own picture: no scale
            text.color = Color.WHITE
            val note = "camera video · no temperature"
            c.drawText(note, (ow - text.measureText(note)) / 2f, barTop + 42f, text)
            return out
        }
        val lutBmp = Bitmap.createBitmap(lut, 256, 1, Bitmap.Config.ARGB_8888)
        c.drawBitmap(lutBmp, null, RectF(8f, barTop, ow - 8f, barTop + 16f), filter)
        text.color = Color.WHITE
        val y2 = barTop + 42f
        c.drawText(com.magnity.viewer.pipeline.TempUnit.num(fr.scaleLoC), 8f, y2, text)
        val hi = com.magnity.viewer.pipeline.TempUnit.fmt(fr.scaleHiC)
        c.drawText(hi, ow - 8f - text.measureText(hi), y2, text)
        val tu = com.magnity.viewer.pipeline.TempUnit
        val mid = "MAX ${tu.num(fr.tempMax)}  MIN ${tu.num(fr.tempMin)}" +
            "  ε%.2f".format(fr.emissivity)
        c.drawText(mid, (ow - text.measureText(mid)) / 2f, y2, text)
        return out
    }
}

object MediaSaver {
    internal fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /**
     * Save [bmp] as PNG. With a [location] the PNG gets EXIF GPS tags; the image is still
     * saved untagged if tagging fails. [name] follows "LibreTherm_" in the file's name.
     * Returns the Uri and whether the tag made it in.
     */
    fun savePng(ctx: Context, bmp: Bitmap, location: Location? = null,
                name: String = stamp()): Pair<Uri, Boolean>? {
        // Tag a temp file first: EXIF rewriting needs a seekable file, which a MediaStore
        // output stream is not.
        val tmp = File.createTempFile("snap", ".png", ctx.cacheDir)
        try {
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val tagged = location != null && runCatching {
                ExifInterface(tmp.path).apply { setGps(location) }.saveAttributes()
            }.onFailure { Log.e("MagViewer", "EXIF GPS failed", it) }.isSuccess

            val cr = ctx.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "LibreTherm_$name.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/LibreTherm")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return null
            return try {
                cr.openOutputStream(uri)?.use { out -> tmp.inputStream().use { it.copyTo(out) } }
                cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                          null, null)
                uri to tagged
            } catch (e: Throwable) {
                cr.delete(uri, null, null); throw e
            }
        } finally {
            tmp.delete()
        }
    }

    /** EXIF GPS block: degrees/minutes/seconds rationals, refs, altitude and UTC fix time. */
    private fun ExifInterface.setGps(loc: Location) {
        fun dms(v: Double): String {
            val a = abs(v)
            val d = a.toInt()
            val m = ((a - d) * 60).toInt()
            val s = ((a - d - m / 60.0) * 3600 * 10_000).roundToLong()
            return "$d/1,$m/1,$s/10000"
        }
        setAttribute(ExifInterface.TAG_GPS_LATITUDE, dms(loc.latitude))
        setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, if (loc.latitude >= 0) "N" else "S")
        setAttribute(ExifInterface.TAG_GPS_LONGITUDE, dms(loc.longitude))
        setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, if (loc.longitude >= 0) "E" else "W")
        if (loc.hasAltitude()) {
            setAttribute(ExifInterface.TAG_GPS_ALTITUDE, "${(abs(loc.altitude) * 100).roundToLong()}/100")
            setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, if (loc.altitude >= 0) "0" else "1")
        }
        val utc = TimeZone.getTimeZone("UTC")
        setAttribute(ExifInterface.TAG_GPS_DATESTAMP,
            SimpleDateFormat("yyyy:MM:dd", Locale.US).apply { timeZone = utc }.format(Date(loc.time)))
        setAttribute(ExifInterface.TAG_GPS_TIMESTAMP,
            SimpleDateFormat("H/1,m/1,s/1", Locale.US).apply { timeZone = utc }.format(Date(loc.time)))
    }

    fun newVideoUri(ctx: Context): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "LibreTherm_${stamp()}.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/LibreTherm")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)
    }
}

/**
 * HEVC (fallback H.264) MP4 writer fed with already-composed Bitmaps. Frames go through the encoder's
 * input Surface, so their timestamps are the post time — variable frame rate follows the
 * camera exactly, no pacing needed. The bit rate goes with the size: twice as wide, 2.8 times.
 */
class VideoRecorder(
    private val ctx: Context, val width: Int, val height: Int, location: Location? = null,
) {
    private val uri: Uri = MediaSaver.newVideoUri(ctx) ?: error("MediaStore insert failed")
    private val pfd: ParcelFileDescriptor
    private val muxer: MediaMuxer
    private val codec: MediaCodec
    private val surface: Surface
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var muxing = false
    val startedAt = System.currentTimeMillis()
    var frames = 0; private set

    /** "HEVC" or "H.264" — whichever encoder was picked. */
    val codecName: String
    /** True when the MP4 carries the capture location (set before the muxer starts). */
    val geoTagged: Boolean

    init {
        pfd = ctx.contentResolver.openFileDescriptor(uri, "rw") ?: error("open mp4 failed")
        muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        geoTagged = location != null && runCatching {
            muxer.setLocation(location.latitude.toFloat(), location.longitude.toFloat())
        }.onFailure { Log.e("MagViewer", "MP4 location failed", it) }.isSuccess
        fun format(mime: String, bitrate: Int) =
            MediaFormat.createVideoFormat(mime, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT,
                           MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
        // HEVC first (≈ half the size at the same quality), then H.264.
        // Try each candidate in turn and keep the first that actually configures —
        // a codec can pass findEncoderForFormat and still reject the format, and an
        // encoder left half-configured leaks, so each failure is released before the
        // next attempt.
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val more = Math.pow(width * height / BASE_PIXELS, 0.75).coerceAtLeast(1.0)
        val candidates = listOf(
            Triple("HEVC", MediaFormat.MIMETYPE_VIDEO_HEVC, (2_500_000 * more).toInt()),
            Triple("H.264", MediaFormat.MIMETYPE_VIDEO_AVC, (4_000_000 * more).toInt()),
        )
        var chosen: MediaCodec? = null
        var chosenName = ""
        val failures = StringBuilder()
        for ((label, mime, bitrate) in candidates) {
            val fmt = format(mime, bitrate)
            val name = list.findEncoderForFormat(fmt)
            if (name == null) { failures.append("$label: no encoder for ${width}x$height; "); continue }
            var c: MediaCodec? = null
            try {
                c = MediaCodec.createByCodecName(name)
                c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                chosen = c; chosenName = label
                break
            } catch (e: Throwable) {
                failures.append("$label ($name): ${e.message}; ")
                c?.let { runCatching { it.release() } }
            }
        }
        codec = chosen ?: run {
            runCatching { muxer.release() }; runCatching { pfd.close() }
            runCatching { ctx.contentResolver.delete(uri, null, null) }
            error("no usable video encoder — $failures")
        }
        codecName = chosenName
        Log.i("MagViewer", "video encoder: $codecName ${codec.name} ${width}x$height")
        surface = codec.createInputSurface()
        codec.start()
    }

    @Synchronized
    fun addFrame(bmp: Bitmap) {
        val c = surface.lockHardwareCanvas()
        try { c.drawBitmap(bmp, 0f, 0f, null) } finally { surface.unlockCanvasAndPost(c) }
        frames++
        drain(false)
    }

    private fun drain(eos: Boolean) {
        if (eos) codec.signalEndOfInputStream()
        var idle = 0
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, if (eos) 10_000 else 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!eos || ++idle > 100) return
                }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start(); muxing = true
                }
                idx >= 0 -> {
                    val buf = codec.getOutputBuffer(idx)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (buf != null && info.size > 0 && muxing) {
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buf, info)
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private companion object {
        /** The size the bit rates above are for: a MAG160's 4× picture and its colour bar. */
        const val BASE_PIXELS = 480 * 720.0
    }

    /** Finalise the file; returns its Uri, or null if nothing usable was written. */
    @Synchronized
    fun stop(): Uri? {
        var ok = false
        try {
            drain(true)
            if (muxing) { muxer.stop(); ok = true }
        } catch (e: Throwable) {
            Log.e("MagViewer", "video finalise failed", e)
        }
        runCatching { codec.stop() }; runCatching { codec.release() }
        runCatching { surface.release() }; runCatching { muxer.release() }
        runCatching { pfd.close() }
        val cr = ctx.contentResolver
        return if (ok && frames > 0) {
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                      null, null)
            uri
        } else {
            runCatching { cr.delete(uri, null, null) }
            null
        }
    }
}
