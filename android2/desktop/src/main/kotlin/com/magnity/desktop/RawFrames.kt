package com.magnity.desktop

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * "Save raw frames": what a UVC camera really sends, undecoded, to add a new camera or to check
 * a layout we only guessed ([CameraKind]). A few frames of each of its uncompressed formats, one
 * file each, and an info.txt (the formats, the rates, what the rows hold), in one .zip.
 */
object RawFrames {
    const val FRAMES = 6
    private const val MODES = 4
    private val COMPRESSED = setOf("MJPG", "JPEG", "H264", "H265", "HEVC")

    /** Formats never read: the Thermal Master X3's sends nothing and blocks the camera until it is
     *  plugged in again (issue #99). */
    private val BLOCKING = setOf(UvcRaw.Format("YUYV", 384, 578))

    /** The formats read: the layout we know first, then the smallest. */
    fun modes(all: List<UvcRaw.Format>): List<UvcRaw.Format> = all.filter { it.fourcc !in COMPRESSED && it !in BLOCKING }.distinct()
        .sortedWith(compareBy({ CameraKind.of(it) == CameraKind.GENERIC }, { it.w * it.h })).take(MODES)

    private class Mode(val format: UvcRaw.Format, val frames: List<ByteArray>, val read: Int, val fps: Float, val note: String?)

    fun save(dev: UvcRaw.Device, dir: File): File {
        dir.mkdirs()
        val to = File(dir, "LibreTherm_raw_" + SimpleDateFormat("yyyyMMdd_HHmmss").format(Date()) + ".zip")
        write(to, dev, { UvcRaw.open(dev.id, it) })
        return to
    }

    /** [warmMs] before the first frame kept, [gapMs] between them, [limitMs] for one format. */
    internal fun write(to: File, dev: UvcRaw.Device, open: (UvcRaw.Format) -> UvcRaw.Reader,
                       warmMs: Long = 1000, gapMs: Long = 400, limitMs: Long = 9000) {
        val got = modes(dev.formats).map { read(it, open, warmMs, gapMs, limitMs) }
        ZipOutputStream(to.outputStream().buffered()).use { z ->
            fun entry(name: String, b: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(b); z.closeEntry() }
            entry("info.txt", info(dev, got).toByteArray())
            for (m in got) m.frames.forEachIndexed { i, b -> entry("${name(m.format)}_$i.raw", b) }
        }
    }

    /** One format on a thread of its own, so that a camera whose driver hangs is left there and
     *  the next format is tried. */
    private fun read(f: UvcRaw.Format, open: (UvcRaw.Format) -> UvcRaw.Reader, warmMs: Long, gapMs: Long, limitMs: Long): Mode {
        val kept = ArrayList<ByteArray>()
        var n = 0; var t0 = 0L; var t1 = 0L; var note: String? = null
        val late = AtomicBoolean(false)
        val t = thread(isDaemon = true, name = "raw-frames") {
            try {
                open(f).use { s ->
                    val buf = ByteArray(f.w * f.h * 2 + 4096)
                    while (!late.get()) {
                        val len = s.read(buf, 500)
                        if (len <= 0) continue
                        val now = System.nanoTime()
                        synchronized(kept) {
                            if (late.get()) return@use
                            if (n++ == 0) t0 = now
                            t1 = now
                            if (now - t0 >= TimeUnit.MILLISECONDS.toNanos(warmMs + gapMs * kept.size)) kept += buf.copyOf(len)
                        }
                        if (kept.size >= FRAMES) break
                    }
                }
            } catch (e: Throwable) { synchronized(kept) { note = e.message ?: e.javaClass.simpleName } }
        }
        t.join(limitMs)
        if (t.isAlive) {
            late.set(true)
            t.join(1500)                                    // its last read ends and the camera is closed, for the next format
            synchronized(kept) { if (note == null) note = "stopped after $limitMs ms" }
        }
        return synchronized(kept) {
            Mode(f, kept.toList(), n, if (n > 1) (n - 1) * 1e9f / (t1 - t0) else 0f, note)
        }
    }

    private fun name(f: UvcRaw.Format) = "${f.w}x${f.h}_" + f.fourcc.filter { it.isLetterOrDigit() }

    /** No serial number or path: the USB ids only ([UvcRaw.Device.usbId]). */
    private fun info(dev: UvcRaw.Device, got: List<Mode>) = buildString {
        appendLine("LibreTherm Desktop ${AppInfo.version}, ${System.getProperty("os.name")} ${System.getProperty("os.version")}")
        appendLine("Camera: ${dev.name}, USB ${dev.usbId ?: "?"}")
        appendLine("Formats: ${dev.formats.joinToString()}${dev.problem?.let { " ($it)" } ?: ""}")
        dev.formats.filter { it in BLOCKING }.distinct().forEach { appendLine("Not read: $it (blocks the camera)") }
        for (m in got) {
            appendLine()
            appendLine("${m.format}: ${m.frames.size} frames kept of ${m.read} read, %.1f fps, ${m.frames.firstOrNull()?.size ?: 0} bytes each${m.note?.let { " ($it)" } ?: ""}".format(m.fps))
            val b = m.frames.lastOrNull() ?: continue
            appendLine("rows        u16 min    mean     max   low byte  high byte (means)")
            val stride = m.format.w * 2
            val rows = b.size / stride
            val step = maxOf(1, rows / 16)
            for (y in 0 until rows step step) {
                val end = minOf(rows, y + step)
                var lo = 0L; var hi = 0L; var min = 65535; var max = 0; val count = (end - y) * m.format.w
                for (i in y * stride until end * stride step 2) {
                    val l = b[i].toInt() and 0xff; val h = b[i + 1].toInt() and 0xff; val v = l or (h shl 8)
                    lo += l; hi += h; if (v < min) min = v; if (v > max) max = v
                }
                appendLine("%4d…%-4d  %7d %7d %7d   %8.1f  %9.1f".format(y, end - 1, min, (lo + hi * 256) / count, max, lo.toFloat() / count, hi.toFloat() / count))
            }
        }
    }
}
