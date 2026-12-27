package com.magnity.desktop

import java.io.File

/** A camera (or a stand-in for one) the window shows live. Read and closed on one thread. */
interface LiveSource : AutoCloseable {
    val label: String
    val width: Int
    val height: Int

    /** The next frame's temperatures, °C, row-major; null on a timeout. Throws when gone. */
    fun next(timeoutMs: Int): FloatArray?
    fun diag(): String = ""
    /** Something about its frames the user should know, shown over the picture; null: nothing. */
    val warning: String? get() = null
    /** The emissivity its temperatures assume (Emissivity converts them to the user's): the
     *  module's or SDK's own setting; the factory reading, 1.0, where nothing else is known. */
    val baseEmissivity: Float get() = 1f
    /** Has a shutter calibration (FFC) to trigger by hand; [ffc] may come from any thread. */
    val canFfc: Boolean get() = false
    fun ffc() {}
}

/** An entry of the camera list; [open] runs off the UI thread. [needsSdk]: the MAG160,
 *  whose vendor SDK the user points to once (Mag160). */
class CameraChoice(val title: String, val detail: String, val needsSdk: Boolean = false,
                   /** Set for a UVC camera: its raw frames can be saved ([RawFrames]). */
                   val uvc: UvcRaw.Device? = null,
                   /** False for an ordinary camera, and one that would not say what it is. */
                   val thermal: Boolean = true, val open: () -> LiveSource)

/**
 * Thermal modules that stream temperatures inside an ordinary UVC YUYV frame — the layouts
 * the phone app reads (usb/Tiny1Source.kt, usb/Tiny2cSource.kt). [Generic] is any other
 * camera, its brightness shown as if it were °C: a check of the path without a thermal camera.
 */
enum class CameraKind(val title: String, val fmt: UvcRaw.Format?, val w: Int, val h: Int) {
    /** 256×384: its own YUYV picture, then 256×192 temperatures, u16 in 1/64 K (Tiny1B's 2020
     *  firmware 1/16 K — told apart by the values, as the phone does). */
    TINY1("Tiny1C / Tiny1B", UvcRaw.Format("YUYV", 256, 384), 256, 192),
    /** 256×386: YUYV picture, 2 info rows, then 256×192 temperatures in 1/64 K. */
    TINY2C("Tiny2C", UvcRaw.Format("YUYV", 256, 386), 256, 192),
    /** 384×290: 288 rows of either the picture or the temperatures, then 2 more — which of them is
     *  not known yet, so each frame is looked at ([isPicture]). Its 384×578, the Tiny2C's layout,
     *  sends nothing on Windows and blocks the camera until it is plugged in again (issue #99): never opened. */
    X3("Thermal Master X3", UvcRaw.Format("YUYV", 384, 290), 384, 288),
    GENERIC("", null, 0, 0);

    /** Where the temperature rows begin, bytes: after the picture and, on AC020, 2 info rows. */
    val tempsAt: Int get() = when (this) { TINY1 -> w * h * 2; X3 -> 0; else -> w * (h + 2) * 2 }

    /** Temperatures from one frame's bytes into [out] (w × h). */
    fun decode(b: ByteArray, n: Int, w: Int, h: Int, out: FloatArray): Boolean = when (this) {
        TINY1 -> u16Kelvin(b, n, tempsAt, out, auto = true)
        TINY2C -> u16Kelvin(b, n, tempsAt, out, auto = false)
        X3 -> if (n >= w * h * 2 && isPicture(b, w * h)) brightness(b, n, w * h, out) else u16Kelvin(b, n, tempsAt, out, auto = true)
        GENERIC -> brightness(b, n, w * h, out)
    }

    companion object {
        fun of(f: UvcRaw.Format): CameraKind = entries.firstOrNull { it.fmt == f } ?: GENERIC

        /** The format to show a camera in: a thermal layout first, else the smallest YUYV (GENERIC). */
        fun pick(all: List<UvcRaw.Format>): UvcRaw.Format? = all.firstOrNull { of(it) != GENERIC }
            ?: all.filter { it.fourcc == "YUYV" }.minByOrNull { it.w * it.h }

        /** Whether [count] pixels are a YUYV picture, not u16 temperatures: every second byte is then
         *  colour — 128 throughout in a grey one (as a temperature: 239…243 °C everywhere), else
         *  jumping between U and V, where temperatures go on smoothly. */
        fun isPicture(b: ByteArray, count: Int): Boolean {
            var grey = true; var jumps = 0L; var last = b[1].toInt() and 0xff
            for (i in 1 until count) {
                val c = b[2 * i + 1].toInt() and 0xff
                if (c !in 126..130) grey = false
                jumps += kotlin.math.abs(c - last); last = c
            }
            return grey || jumps > 2L * count
        }

        private fun brightness(b: ByteArray, n: Int, count: Int, out: FloatArray): Boolean {
            if (n < count * 2) return false
            for (i in 0 until count) out[i] = (b[i * 2].toInt() and 0xff) / 8f + 10f
            return true
        }

        private fun u16Kelvin(b: ByteArray, n: Int, off: Int, out: FloatArray, auto: Boolean): Boolean {
            if (n < off + out.size * 2) return false
            var sum = 0L
            for (i in out.indices) {
                val v = (b[off + 2 * i].toInt() and 0xff) or ((b[off + 2 * i + 1].toInt() and 0xff) shl 8)
                out[i] = v.toFloat(); sum += v
            }
            // ÷64 puts any real scene at raw ≥ 14 700, ÷16 below 14 000 (Tiny1Source.scaleShift)
            val div = if (!auto || sum / out.size >= 14_000) 64f else 16f
            for (i in out.indices) out[i] = out[i] / div - 273.15f
            return true
        }
    }
}

/** A thermal camera on UVC (or any camera, for [CameraKind.GENERIC]). */
class UvcSource(val dev: UvcRaw.Device, private val fmt: UvcRaw.Format,
                open: () -> UvcRaw.Reader = { UvcRaw.open(dev.id, fmt) }, private val startMs: Long = 8000) : LiveSource {
    val kind = CameraKind.of(fmt)
    override val width = if (kind == CameraKind.GENERIC) fmt.w else kind.w
    override val height = if (kind == CameraKind.GENERIC) fmt.h else kind.h
    override val label = (kind.title.ifEmpty { null } ?: dev.name) + " · $fmt"
    private val stream = open()
    private val opened = System.nanoTime()
    private val buf = ByteArray(fmt.w * fmt.h * 2 + 4096)
    private var frames = 0L
    private var short = 0L
    private var lastLen = 0
    private var raws = ""
    /** Frames in a row whose temperatures are all one value: the camera leaves those rows empty. */
    private var flat = 0
    @Volatile override var warning: String? = null; private set

    override fun next(timeoutMs: Int): FloatArray? {
        val n = try { stream.read(buf, timeoutMs) }
                catch (e: java.io.IOException) { throw java.io.IOException("${e.message} · ${S.afterFrames(frames)}") }
        if (n > 0) {
            lastLen = n
            val out = FloatArray(width * height)
            if (kind.decode(buf, n, width, height, out)) {
                frames++
                if (kind != CameraKind.GENERIC) look(out)
                return out
            }
            short++
        }
        // nothing to show since it was opened: say so, instead of a black picture for ever
        if (frames == 0L && System.nanoTime() - opened > startMs * 1_000_000)
            throw java.io.IOException(if (short > 0) S.wrongFrames(lastLen, fmt.w * fmt.h * 2) else S.noFrames(startMs / 1000))
        return null
    }

    /** The raw values now and then, for the info card, and whether the temperature rows are empty. */
    private fun look(t: FloatArray) {
        val pictureOnly = kind == CameraKind.X3 && CameraKind.isPicture(buf, width * height)
        if (!pictureOnly && t.all { it == t[0] }) flat++ else { flat = 0; warning = S.pictureOnly.takeIf { pictureOnly } }
        if (flat < 25 && frames % 25 != 1L) return
        fun raw(from: Int): Pair<Int, Int> {
            var lo = 65535; var hi = 0
            for (i in from until from + width * height * 2 step 2) {
                val v = (buf[i].toInt() and 0xff) or ((buf[i + 1].toInt() and 0xff) shl 8)
                if (v < lo) lo = v; if (v > hi) hi = v
            }
            return lo to hi
        }
        val temps = raw(kind.tempsAt); val pic = raw(0)
        raws = " · u16 ${temps.first}…${temps.second}, picture ${pic.first}…${pic.second}"
        if (flat >= 25) warning = S.flatFrames(temps.first)
    }

    override fun diag() = "${dev.name} · $fmt · $frames frames · $short short · last $lastLen B$raws"
    override fun close() = stream.close()

    companion object {
        /** Every camera with the format to open it in ([CameraKind.pick]), the thermal ones first. */
        fun candidates(all: List<UvcRaw.Device> = UvcRaw.list()): List<Pair<UvcRaw.Device, UvcRaw.Format>> = all.mapNotNull { d ->
            CameraKind.pick(d.formats)?.let { d to it }
        }.sortedBy { (_, f) -> if (CameraKind.of(f) == CameraKind.GENERIC) 1 else 0 }

        /** The camera list's entries; a camera that would not say its formats is there too, with why. */
        fun choices(all: List<UvcRaw.Device> = UvcRaw.list()): List<CameraChoice> = candidates(all).map { (d, f) ->
            val kind = CameraKind.of(f)
            CameraChoice(kind.title.ifEmpty { d.name },
                         when (kind) {
                             CameraKind.GENERIC -> "$f — ${S.otherCamera}"
                             CameraKind.X3 -> "${d.name} · $f — ${S.cameraInTesting}"
                             else -> "${d.name} · $f"
                         } + (d.problem?.let { " · " + S.cameraNoAnswer(it) } ?: ""), uvc = d, thermal = kind != CameraKind.GENERIC) { UvcSource(d, f) }
        } + all.filter { it.formats.isEmpty() && it.problem != null }.map { d ->
            CameraChoice(d.name, S.cameraNoAnswer(d.problem!!), thermal = false) { throw java.io.IOException(S.cameraNoAnswer(d.problem)) }
        }
    }
}

/** A recording played as if it were a camera, in real time and looping — to try the live
 *  view and recording without one. */
class ReplaySource(file: File) : LiveSource {
    private val f = MgtFile(file)
    private val times = LongArray(f.frameCount) { f.timeOf(it) }
    override val label = "${file.name} (replay)"
    override val width = f.width
    override val height = f.height
    private var i = 0
    private var t0 = System.nanoTime()

    override fun next(timeoutMs: Int): FloatArray? {
        if (i >= f.frameCount) { i = 0; t0 = System.nanoTime() }
        val due = t0 + (times[i] - times[0]) * 1_000_000
        val wait = (due - System.nanoTime()) / 1_000_000
        if (wait > timeoutMs) { Thread.sleep(timeoutMs.toLong()); return null }
        if (wait > 0) Thread.sleep(wait)
        return f.frame(i++).temps
    }

    override fun close() = f.close()
}
