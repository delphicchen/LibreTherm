package com.magnity.desktop

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A [WinMl] session in a process of its own, `--accel-worker <device> <model> <w> <h>`: on Linux
 * ONNX Runtime can hang beside the window's drawing library (Skiko), and there a driver's crash
 * then costs one frame instead of the app. Fields and pictures go through the pipes.
 */
class SrWorker(model: ThermalSr.Model, device: Int, private val w: Int, private val h: Int) : AutoCloseable {
    private val p = process("--accel-worker", "$device", model.name, "$w", "$h")
        .redirectError(ProcessBuilder.Redirect.INHERIT).start()
    private val out = p.outputStream
    private val inp = DataInputStream(p.inputStream.buffered(1 shl 16))
    private val stop = Thread { p.destroyForcibly() }
    private var head = ByteBuffer.allocate(HEAD).order(ByteOrder.LITTLE_ENDIAN)
    private var back = ByteArray(0)
    @Volatile private var deadline = Long.MAX_VALUE

    init {
        Runtime.getRuntime().addShutdownHook(stop)
        thread(name = "sr-worker-watch", isDaemon = true) {
            while (!p.waitFor(1, TimeUnit.SECONDS)) if (System.nanoTime() > deadline) p.destroyForcibly()
        }
        try { answer(START_S) } catch (e: Exception) { close(); throw e }
    }

    private fun answer(seconds: Long) {
        deadline = System.nanoTime() + seconds * 1_000_000_000
        val ok = try { inp.readInt() } catch (e: java.io.IOException) { error("the engine's process ended") }
        if (ok != 0) error(inp.readUTF())
        deadline = Long.MAX_VALUE
    }

    /** As ThermalSr.nativeRun; [times]: its three. */
    fun run(input: FloatArray, count: Int, lo: Float, hi: Float, lut: IntArray, argb: IntArray, times: FloatArray,
            next: ThermalSr.Next, detail: Boolean) {
        val n = count * w * h
        if (head.capacity() != HEAD + n * 4) head = ByteBuffer.allocate(HEAD + n * 4).order(ByteOrder.LITTLE_ENDIAN)
        head.clear()
        head.putInt(count).putFloat(lo).putFloat(hi).putInt(next.ordinal).putInt(if (detail) 1 else 0)
        for (i in 0 until 256) head.putInt(lut[i])
        head.asFloatBuffer().put(input, 0, n)
        try { out.write(head.array()); out.flush() } catch (e: java.io.IOException) { error("the engine's process ended") }
        answer(RUN_S)
        for (i in 0 until 3) times[i] = inp.readFloat()
        if (back.size != argb.size * 4) back = ByteArray(argb.size * 4)
        inp.readFully(back)
        ByteBuffer.wrap(back).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(argb)
    }

    override fun close() {
        runCatching { out.close() }              // the worker ends at the end of its input
        if (!p.waitFor(300, TimeUnit.MILLISECONDS)) p.destroyForcibly()
        runCatching { Runtime.getRuntime().removeShutdownHook(stop) }
    }

    companion object {
        private const val HEAD = 20 + 256 * 4
        private const val START_S = 60L
        private const val RUN_S = 20L

        /** This app again with [args]: its launcher (jpackage's Linux runtime has no java), else java. */
        fun process(vararg args: String): ProcessBuilder = ProcessBuilder(command(args)).apply {
            // the launcher's notes to itself: with them a second one takes itself for the first
            environment().keys.removeIf { it.startsWith("_JPACKAGE") }
        }

        private fun command(args: Array<out String>): List<String> {
            System.getProperty("jpackage.app-path")?.let { return listOf(it) + args }
            val home = File(System.getProperty("java.home"), "bin")
            val java = listOf("java.exe", "javaw.exe", "java").map { File(home, it) }.firstOrNull { it.isFile } ?: error("no java in $home")
            return listOf(java.path, "-cp", System.getProperty("java.class.path"), "com.magnity.desktop.MainKt") + args
        }

        /** The worker's side. */
        fun serve(args: List<String>) {
            val out = DataOutputStream(FileOutputStream(FileDescriptor.out).buffered(1 shl 16))
            System.setOut(System.err)            // nothing else into the pipe
            val inp = DataInputStream(FileInputStream(FileDescriptor.`in`).buffered(1 shl 16))
            fun fail(e: Throwable) { out.writeInt(1); out.writeUTF((e.message ?: e.javaClass.simpleName).take(2000)); out.flush() }
            val w = args[2].toInt(); val h = args[3].toInt()
            val model = ThermalSr.model(args[1]).getOrElse { fail(it); return }
            val s = runCatching {
                // compiled and warm before the first frame counts
                ThermalSr.Session(model, args[0].toInt(), opener = { WinMl.open(model, args[0].toInt(), w, h) })
                    .also { it.run(FloatArray(w * h) { i -> 20f + i % 7 }, emptyList(), w, h, 20f, 30f, IntArray(256)) }
            }.getOrElse { fail(it); return }
            out.writeInt(0); out.flush()
            val lut = IntArray(256); val argb = IntArray(w * h * 16)
            val head = ByteArray(HEAD); val back = ByteBuffer.allocate(argb.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            var body = ByteArray(0); var input = FloatArray(0)
            while (true) {
                try { inp.readFully(head) } catch (e: java.io.EOFException) { return }
                val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
                val count = b.getInt(); val lo = b.getFloat(); val hi = b.getFloat(); val next = ThermalSr.Next.entries[b.getInt()]
                val detail = b.getInt() != 0
                b.asIntBuffer().get(lut)
                if (input.size != count * w * h) { input = FloatArray(count * w * h); body = ByteArray(input.size * 4) }
                inp.readFully(body)
                ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(input)
                val r = runCatching { s.runRaw(input, count, w, h, lo, hi, lut, argb, next, detail) }
                if (r.isFailure) { fail(r.exceptionOrNull()!!); return }
                out.writeInt(0)
                s.timings().forEach(out::writeFloat)
                back.clear(); back.asIntBuffer().put(argb)
                out.write(back.array()); out.flush()
            }
        }
    }
}
