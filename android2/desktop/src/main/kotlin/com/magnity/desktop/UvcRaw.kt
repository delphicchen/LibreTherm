package com.magnity.desktop

import java.io.File

/**
 * Raw UVC frames through the OS's camera stack (native/uvcraw*.cpp): V4L2 on Linux, Media
 * Foundation on Windows — no driver to install. The library rides in the jar
 * (`/native/<os>-x64/`) and is unpacked once to a per-user cache folder.
 */
object UvcRaw {
    data class Format(val fourcc: String, val w: Int, val h: Int) {
        override fun toString() = "$fourcc ${w}x$h"
    }

    /** [problem]: why the system could not ask it for its formats; [formats] are then those it
     *  gave earlier, or none. */
    class Device(val id: String, val name: String, val formats: List<Format>, val problem: String? = null) {
        /** Its USB ids, "vvvv:pppp"; null where the OS does not say. */
        val usbId: String? by lazy {
            Regex("vid_([0-9a-f]{4})&pid_([0-9a-f]{4})").find(id.lowercase())?.let { "${it.groupValues[1]}:${it.groupValues[2]}" }
                ?: runCatching {
                    val usb = File("/sys/class/video4linux/${File(id).name}/device").canonicalFile.parentFile
                    File(usb, "idVendor").readText().trim() + ":" + File(usb, "idProduct").readText().trim()
                }.getOrNull()
        }
    }

    /** An open stream's frames, from one thread: the bytes of the next one, 0 on timeout. */
    interface Reader : AutoCloseable { fun read(buf: ByteArray, timeoutMs: Int): Int }

    /** Loaded, or why not (the camera list then says so). */
    val loaded: Result<Unit> by lazy { runCatching { load() } }

    private fun load() {
        System.load(NativeFiles.extract(if (NativeFiles.windows) "uvcraw.dll" else "libuvcraw.so").absolutePath)
    }

    fun list(): List<Device> {
        loaded.getOrThrow()
        return nativeList().mapNotNull { s ->
            val p = s.split('\t')
            if (p.size < 3) return@mapNotNull null
            val formats = p[2].split(',').mapNotNull { f ->
                val (fc, size) = f.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
                val (w, h) = size.split('x').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return@mapNotNull null
                Format(fc, w, h)
            }
            Device(p[0], p[1], formats, p.getOrNull(3)?.ifEmpty { null })
        }
    }

    /** An open stream; [read] and [close] from one thread. */
    class Stream internal constructor(private var h: Long, val format: Format) : Reader {
        /** Bytes of the next frame in [buf], 0 on timeout; throws when the camera is gone. */
        override fun read(buf: ByteArray, timeoutMs: Int): Int {
            val n = nativeRead(h, buf, timeoutMs)
            if (n < 0) throw java.io.IOException(nativeLastError())
            return n
        }

        override fun close() { if (h != 0L) { nativeClose(h); h = 0L } }
    }

    fun open(id: String, f: Format): Stream {
        loaded.getOrThrow()
        val h = nativeOpen(id, f.w, f.h, fourcc(f.fourcc))
        if (h == 0L) throw java.io.IOException(nativeLastError())
        return Stream(h, f)
    }

    private fun fourcc(s: String): Int =
        s.padEnd(4).take(4).foldIndexed(0) { i, acc, c -> acc or ((c.code and 0xff) shl (8 * i)) }

    private external fun nativeList(): Array<String>
    private external fun nativeOpen(id: String, w: Int, h: Int, fourcc: Int): Long
    private external fun nativeLastError(): String
    private external fun nativeRead(h: Long, buf: ByteArray, timeoutMs: Int): Int
    private external fun nativeClose(h: Long)
}
