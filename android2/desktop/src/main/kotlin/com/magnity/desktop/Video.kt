package com.magnity.desktop

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** What a recording is: the temperatures (.mgt), a video of the pictures (.mp4), or both. */
const val REC_BOTH = "both"
const val REC_VIDEO = "mp4"
const val REC_DATA = "mgt"

/** An H.264 MP4 being written (native/video). One thread at a time. */
internal class Mp4(file: File, private val w: Int, private val h: Int) : AutoCloseable {
    private var v = 0L
    init {
        loaded.getOrThrow()
        v = nativeOpen(file.path.toByteArray(), w, h)
        if (v == 0L) throw java.io.IOException(nativeLastError())
    }

    /** A picture, 0xRRGGBB a pixel, on screen from [ms] until the next one's time. */
    fun add(rgb: IntArray, ms: Long) {
        require(rgb.size >= w * h) { "picture size" }
        if (!nativeAdd(v, rgb, ms)) throw java.io.IOException("cannot write the video")
    }

    override fun close() {
        val p = v; v = 0L
        if (p != 0L && !nativeClose(p)) throw java.io.IOException("cannot write the video")
    }

    private external fun nativeOpen(path: ByteArray, w: Int, h: Int): Long
    private external fun nativeLastError(): String
    private external fun nativeAdd(v: Long, rgb: IntArray, ms: Long): Boolean
    private external fun nativeClose(v: Long): Boolean

    private companion object {
        val loaded: Result<Unit> by lazy {
            runCatching { System.load(NativeFiles.extract(if (NativeFiles.windows) "ltvideo.dll" else "libltvideo.so").absolutePath) }
        }
    }
}

/** An MP4 of pictures as a snapshot has them ([Export.picture]): each with its marks and colour
 *  bar. Its size is the first picture's; [live]: marks may still be added, the strip of values
 *  has room for them. One thread at a time. */
internal class VideoFile(private val file: File, private val live: Boolean = false) : AutoCloseable {
    private var out: Mp4? = null
    private var canvas: BufferedImage? = null
    private var last = Long.MIN_VALUE
    private var strip = 0

    /** False: no later than the one before, left out. */
    fun add(r: Rendered, look: Look, o: Overlay): Boolean {
        if (r.tMs <= last) return false
        last = r.tMs
        val scale = VideoWriter.scaleFor(r)
        if (canvas == null) strip = Export.videoStrip(r, o, scale, live)
        // the values switched on only later: the picture makes room for them (fit)
        val pic = Export.picture(r, look, o, scale, if (strip == 0 && o.values) null else strip)
        val c = canvas ?: BufferedImage(pic.width + 1 and -2, pic.height + 1 and -2, BufferedImage.TYPE_INT_RGB).also { canvas = it }
        val v = out ?: Mp4(file, c.width, c.height).also { out = it }
        VideoWriter.fit(pic, c)
        v.add((c.raster.dataBuffer as DataBufferInt).data, r.tMs)
        return true
    }

    override fun close() { val v = out; out = null; v?.close() }
}

/**
 * The pictures shown, as a video any player opens: each with its marks and colour bar, as a
 * snapshot has them ([Export.picture]). Drawn and encoded on a thread of its own; where that
 * does not keep up, pictures are left out ([dropped]) and the ones before stay longer, so the
 * video keeps the time. Its size is the first picture's.
 */
class VideoWriter(val file: File, private val onFail: (Throwable) -> Unit = {}) : AutoCloseable {
    private class Item(val r: Rendered, val look: Look, val o: Overlay)
    private val queue = ArrayBlockingQueue<Item>(4)
    @Volatile private var ending = false
    /** The file could not be written to its end. */
    @Volatile var failed = false; private set
    private val written = AtomicInteger()
    /** Pictures in the file so far, and those there was no time for. */
    val frames: Int get() = written.get()
    @Volatile var dropped = 0; private set
    private val worker = thread(name = "video", isDaemon = true) { work() }

    /** Never waits. */
    fun add(r: Rendered, look: Look, o: Overlay) {
        if (ending || failed) return
        if (!queue.offer(Item(r, look, o))) dropped++
    }

    /** No more pictures: the file is ready once [join] returns. */
    fun finish() { ending = true }
    fun join(ms: Long = 0) = worker.join(ms)
    override fun close() { finish(); join() }

    private fun work() {
        val out = VideoFile(file, live = true)
        try {
            while (true) {
                val it = queue.poll(100, TimeUnit.MILLISECONDS) ?: if (ending) break else continue
                if (!out.add(it.r, it.look, it.o)) continue
                written.incrementAndGet()
            }
            out.close()
        } catch (e: Throwable) {
            failed = true; queue.clear()
            runCatching { out.close() }
            onFail(e)
        }
        if (written.get() == 0) file.delete()
    }

    companion object {
        /** A picture without upscaling is the sensor's few pixels: enlarged to at least 480 lines. */
        fun scaleFor(r: Rendered): Int = maxOf(1, (minOf(480, r.h * 4) + r.ph - 1) / r.ph)

        /** [pic] on [c]: as it is where it fits, else (Thermal SR switched meanwhile) scaled into it. */
        internal fun fit(pic: BufferedImage, c: BufferedImage) {
            val g = c.createGraphics()
            if (pic.width !in c.width - 1..c.width || pic.height !in c.height - 1..c.height) {
                g.color = Color.BLACK; g.fillRect(0, 0, c.width, c.height)
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                val k = minOf(c.width.toFloat() / pic.width, c.height.toFloat() / pic.height)
                val w = (pic.width * k).toInt(); val h = (pic.height * k).toInt()
                g.drawImage(pic, (c.width - w) / 2, (c.height - h) / 2, w, h, null)
            } else g.drawImage(pic, 0, 0, null)
            g.dispose()
        }
    }
}
