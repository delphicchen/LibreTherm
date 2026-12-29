package com.magnity.viewer.usb

import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A camera's own picture, frame after frame as it came, in a .zip to send on (issue #104: what its
 * noise and its lens look like is needed to train Thermal SR for it): `frames.y8` = [w] × [h] brightness bytes per
 * frame, back to back; `times.txt` = ms of each; `info.txt`. Nothing about the phone, the place or the
 * camera's serial number goes in. Not thread-safe.
 */
internal class RawPictures(out: OutputStream, private val w: Int, private val h: Int, private val maxBytes: Long = MAX_BYTES) {
    private class Counted(private val o: OutputStream) : OutputStream() {
        var n = 0L; private set
        override fun write(b: Int) { o.write(b); n++ }
        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); n += len }
        override fun flush() = o.flush()
        override fun close() = o.close()
    }

    private val counted = Counted(out)
    private val zip = ZipOutputStream(counted).apply {
        setLevel(Deflater.BEST_SPEED)
        putNextEntry(ZipEntry("frames.y8"))
    }
    private val times = StringBuilder()
    var frames = 0; private set

    /** False when the file is full: the frame was not written. */
    fun add(y: ByteArray, ms: Long): Boolean {
        require(y.size == w * h) { "${y.size} bytes, not $w × $h" }
        if (counted.n + y.size + SPARE > maxBytes) return false
        zip.write(y)
        times.append(ms).append('\n')
        frames++
        return true
    }

    /** [about] = what the reader should know, plain lines. Closes the stream as well. */
    fun finish(about: String) {
        zip.closeEntry()
        text("times.txt", times.toString())
        text("info.txt", "$w x $h, $frames frames, 1 byte per pixel (brightness)\n$about\n")
        zip.close()
    }

    private fun text(name: String, s: String) {
        zip.putNextEntry(ZipEntry(name)); zip.write(s.toByteArray()); zip.closeEntry()
    }

    companion object {
        /** GitHub takes attachments up to 25 MB. */
        const val MAX_BYTES = 24_000_000L
        private const val SPARE = 100_000
    }
}
