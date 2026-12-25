package com.magnity.desktop

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * AMD's Ryzen AI NPUs and NVIDIA's RTX GPUs for Thermal SR through Windows ML
 * (native/sr/wml_net.h), Windows 11 24H2 and later. Intel's NPUs and GPUs have [OpenVino], every
 * other GPU Vulkan.
 *
 * The maker's engine is a download of Windows' own, and compiles each model for the device,
 * which can take minutes; a driver may also crash. On Linux the engine is NVIDIA's CUDA, our own
 * download ([Cuda]), and always runs in its own process ([SrWorker]). So nothing of it is touched until the user
 * asks ([Setup]), and then first in a process of its own: it installs the engine, compiles each
 * model for the camera's size, compares the picture with the CPU's and times it. Only what
 * passed there runs in the app. A crash in the app all the same is noticed at the next start
 * ([trust]), and the engine left alone until it is set up again.
 */
object WinMl {
    /** [ThermalSr.Gpu.index] of the first Windows ML device ([ENGINES]' order). */
    const val FIRST = 200

    class Engine(val ep: String, val kind: String, val label: String)

    /** The engines taken, each on one kind of device. AMD's NPU: Ryzen AI 300 and later run the
     *  float models used here; the first ones (7040 / 8040) only int8 ones, and are refused. */
    val ENGINES = listOf(
        Engine("VitisAIExecutionProvider", "npu", "AMD Ryzen AI NPU"),
        Engine("NvTensorRtRtxExecutionProvider", "gpu", "NVIDIA RTX · TensorRT"),
        Engine("CUDAExecutionProvider", "gpu", "NVIDIA · CUDA"),
    ) + if (testLib != null) listOf(Engine("CPUExecutionProvider", "cpu", "ONNX Runtime CPU (test)")) else emptyList()

    /** LIBRETHERM_ORT: an ONNX Runtime library to test all this with, on its CPU. */
    private val testLib: File? get() = System.getenv("LIBRETHERM_ORT")?.let(::File)?.takeIf { it.isFile }

    /** The package's winml folder, beside the jars; null on Linux. */
    private val dir: File? by lazy {
        if (!NativeFiles.windows) return@lazy null
        runCatching { File(WinMl::class.java.protectionDomain.codeSource.location.toURI()).parentFile }.getOrNull()
            ?.let { File(it, "winml") }?.takeIf { File(it, "onnxruntime.dll").isFile }
    }

    /** Whether setting it up can be offered here. */
    val offered: Boolean get() = testLib != null || dir != null || Cuda.possible

    /** A processor with AMD's NPU the engine takes. */
    private val ryzenAi: Boolean by lazy {
        NativeFiles.windows && runCatching {
            val p = ProcessBuilder("reg", "query", "HKLM\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0", "/v", "ProcessorNameString")
                .redirectErrorStream(true).start()
            "Ryzen AI" in p.inputStream.bufferedReader().readText()
        }.getOrDefault(false)
    }

    /** [offered], and this computer has what the engines are for. Not on the UI thread. */
    fun fits(gpus: List<ThermalSr.Gpu>): Boolean =
        testLib != null || Cuda.possible || (dir != null && (gpus.any { it.index >= FIRST || SrDevices.rtx(it.name) } || ryzenAi))

    /** Opens the libraries, once; null when done, else why not. */
    private val opened: String? by lazy {
        val t = testLib; val d = dir
        ThermalSr.loaded.exceptionOrNull()?.let { return@lazy it.message ?: "no native library" }
        if (t != null) nativeOpen(t.absolutePath, "")
        else if (d != null) nativeOpen(File(d, "onnxruntime.dll").path, File(d, "Microsoft.Windows.AI.MachineLearning.dll").path)
        else if (Cuda.possible && Cuda.installed()) nativeOpen(Cuda.runtime.path, Cuda.dir.path)
        else "not in this package"
    }

    // ---- what the setup found, remembered ([Settings.accel]) ----

    /** A model that passed for one size: [ms] a frame, [form] of the graph ([onnx]), [otherMs]
     *  on AUTO's other device. */
    class Passed(val ms: Float, val form: Int, val otherMs: Float)

    private fun key(e: Engine, model: String, w: Int, h: Int) = "${e.ep}|$model|${w}x$h"
    fun passed(device: Int, model: String, w: Int, h: Int): Passed? {
        val e = ENGINES.getOrNull(device - FIRST) ?: return null
        val p = Settings.accel(key(e, model, w, h))?.split('\t') ?: return null
        return Passed(p.getOrNull(0)?.toFloatOrNull() ?: return null, p.getOrNull(1)?.toIntOrNull() ?: return null,
                      p.getOrNull(2)?.toFloatOrNull() ?: 0f)
    }

    /** The engines set up here, for the device list. */
    val devices: List<ThermalSr.Gpu>
        get() = if (!offered || !trust) emptyList() else
            ENGINES.mapIndexedNotNull { i, e -> if (Settings.accel(e.ep) != null) ThermalSr.Gpu(FIRST + i, e.label, e.kind) else null }

    /** AUTO quality on [device]: the sharpest model that passed for this size within [budgetMs],
     *  else the fastest that did; null when none has. */
    fun autoModel(device: Int, w: Int, h: Int, budgetMs: Float): String? {
        val t = ThermalSr.LIGHT_FIRST.mapNotNull { n -> passed(device, n, w, h)?.let { n to it.ms } }
        return (t.lastOrNull { it.second <= budgetMs } ?: t.minByOrNull { it.second })?.first
    }

    /** AUTO's device among these for a [w]×[h] picture, and its model: one that passed and beat
     *  the others; for AUTO quality no lighter than [than], theirs. Null: none. */
    fun auto(asked: String, w: Int, h: Int, budgetMs: Float, than: () -> String): Pair<Int, String>? =
        devices.mapNotNull { d ->
            val name = if (asked == ThermalSr.AUTO_MODEL) autoModel(d.index, w, h, budgetMs) else asked
            val p = name?.let { passed(d.index, it, w, h) } ?: return@mapNotNull null
            if (p.ms < p.otherMs && (asked != ThermalSr.AUTO_MODEL || ThermalSr.LIGHT_FIRST.run { indexOf(name) >= indexOf(than()) }))
                Triple(d.index, name, p.ms) else null
        }.minByOrNull { it.third }?.let { it.first to it.second }

    /** False after a start in which the engine took the app down with it. */
    private val trust: Boolean by lazy {
        val died = Settings.accel(RUNNING)?.split('\t')
        if (died != null && ProcessHandle.of(died[0].toLongOrNull() ?: -1).map { it.isAlive }.orElse(false) != true) {
            System.err.println("Windows ML: ${died.getOrNull(1)} ended the app last time: off until it is set up again")
            Settings.clearAccel()
            false
        } else true
    }

    /** A session of [model] for [w]×[h] on [device] (ThermalSr.nativeRun runs it); 0: see nativeLastError. */
    fun open(model: ThermalSr.Model, device: Int, w: Int, h: Int): Long {
        val e = ENGINES[device - FIRST]
        val p = passed(device, model.name, w, h) ?: error("${e.label}: not set up for $w×$h")
        opened?.let { error(it) }
        closing                                  // an ordinary exit meanwhile is no crash
        Settings.setAccel(RUNNING, "${ProcessHandle.current().pid()}\t${e.label}")
        return session(e, model, w, h, p.form)
    }

    private val closing by lazy { Runtime.getRuntime().addShutdownHook(Thread { survived() }) }

    /** The first frame came out of [open]'s session: it did not crash. */
    fun survived() = Settings.setAccel(RUNNING, null)

    private fun session(e: Engine, model: ThermalSr.Model, w: Int, h: Int, form: Int): Long {
        val text = model.param.readText(); val bin = model.bin.readBytes()
        // named after the content: a new model never meets an old compiled form
        val id = MessageDigest.getInstance("SHA-256").apply { update(text.toByteArray()); update(bin) }.digest()
            .take(5).joinToString("") { "%02x".format(it) } + "_${w}x${h}_f$form"
        val to = File(NativeFiles.cacheHome, "LibreTherm/winml").apply { mkdirs() }
        val f = File(to, "$id.onnx")
        if (!f.isFile) {
            val tmp = File(to, "$id.${ProcessHandle.current().pid()}.tmp")
            tmp.writeBytes(onnx(text, bin, w, h, form))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
        val version = Settings.accel(e.ep).orEmpty().replace(Regex("[^0-9A-Za-z.]"), "")
        val compiled = File(to, "$id.${e.ep.take(6)}.$version.ctx.onnx")
        return nativeInit(f.path, compiled.path, e.ep, e.kind, ThermalSr.paramChannels(text), w, h,
                          if (model.iirLead) 2 else if (model.aligned) 1 else 0)
    }

    // ---- the model as ONNX ----

    /** Forms of the graph, tried in this order: PReLU as itself, or as two ReLUs for an engine
     *  that lacks it. */
    const val FORMS = 2

    /** Protocol-buffer writer, as much as ONNX needs. */
    private class Pb {
        val o = ByteArrayOutputStream()
        fun varint(v: Long) { var x = v; while (x and 0x7f.inv() != 0L) { o.write((x.toInt() and 0x7f) or 0x80); x = x ushr 7 }; o.write(x.toInt()) }
        fun int(field: Int, v: Long) = apply { varint((field shl 3).toLong()); varint(v) }
        fun bytes(field: Int, b: ByteArray) = apply { varint(((field shl 3) or 2).toLong()); varint(b.size.toLong()); o.write(b) }
        fun str(field: Int, s: String) = bytes(field, s.toByteArray())
        fun msg(field: Int, m: Pb) = bytes(field, m.o.toByteArray())
    }

    /**
     * The ncnn model [param] / [bin] as an ONNX file for a [w]×[h] picture: `x` (1, channels, h, w)
     * → `y` (1, 16, h, w), the convolutions and their activations. The rest — the first channel
     * added, the ×4 shuffle, the clamp — is the native side's (wml_net.h).
     */
    internal fun onnx(param: String, bin: ByteArray, w: Int, h: Int, form: Int): ByteArray {
        val b = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
        val graph = Pb()
        val nodes = ArrayList<Pb>(); val inits = ArrayList<Pb>()
        fun floats(name: String, shape: List<Int>, half: Boolean): String {
            val n = shape.reduce(Int::times)
            val raw = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(n) { raw.putFloat(if (half) java.lang.Float.float16ToFloat(b.getShort()) else b.getFloat()) }
            if (half && n % 2 == 1) b.getShort()
            inits += Pb().apply { shape.forEach { int(1, it.toLong()) }; int(2, 1); str(8, name); bytes(9, raw.array()) }
            return name
        }
        fun node(op: String, ins: List<String>, out: String, attrs: Map<String, List<Int>> = emptyMap()) {
            nodes += Pb().apply {
                ins.forEach { str(1, it) }; str(2, out); str(3, "${op}_${nodes.size}"); str(4, op)
                for ((k, v) in attrs) msg(5, Pb().apply { str(1, k); v.forEach { int(8, it.toLong()) }; int(20, 7) })
            }
        }
        val lines = param.lineSequence().map { it.trim().split(Regex("\\s+")) }.filter { it.size > 4 }.toList()
        val chIn = ThermalSr.paramChannels(param)
        var ch = chIn; var x = "x"; var i = 0
        val last = lines.indexOfLast { it[0] == "Convolution" }
        for ((at, l) in lines.withIndex()) {
            val kv = l.mapNotNull { t -> t.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            when (l[0]) {
                "Convolution" -> {
                    val o = kv.getValue("0").toInt(); val k = kv.getValue("1").toInt(); val pad = kv["4"]?.toInt() ?: 0
                    require(kv.getValue("6").toInt() == o * ch * k * k && kv["5"] == "1") { "unknown convolution ${l[1]}" }
                    val half = when (val tag = b.getInt()) { 0x01306B47 -> true; 0 -> false; else -> error("unknown weights $tag in ${l[1]}") }
                    val wt = floats("w$i", listOf(o, ch, k, k), half)
                    val bias = floats("b$i", listOf(o), false)
                    val out = if (at == last) "y" else "c$i"
                    node("Conv", listOf(x, wt, bias), out, mapOf("kernel_shape" to listOf(k, k), "pads" to List(4) { pad }))
                    ch = o; x = out; i++
                }
                "PReLU" -> {
                    require(kv["0"] == "$ch" && at < last) { "unknown PReLU ${l[1]}" }
                    val s = floats("s$i", listOf(ch, 1, 1), false)
                    val out = "p$i"
                    if (form == 0) node("PRelu", listOf(x, s), out)
                    else {                       // max(x, 0) − slope · max(−x, 0)
                        node("Relu", listOf(x), "${out}p"); node("Neg", listOf(x), "${out}n"); node("Relu", listOf("${out}n"), "${out}m")
                        node("Mul", listOf("${out}m", s), "${out}s"); node("Sub", listOf("${out}p", "${out}s"), out)
                    }
                    x = out
                }
                "Input", "Split", "PixelShuffle", "Crop", "Interp", "BinaryOp", "Clip" -> Unit   // the fixed end: native
                else -> error("unknown layer ${l[0]}")
            }
        }
        require(ch == 16 && b.position() == bin.size) { "unknown model" }
        fun value(name: String, c: Int) = Pb().apply {
            val shape = Pb().apply { for (d in listOf(1, c, h, w)) msg(1, Pb().apply { int(1, d.toLong()) }) }
            str(1, name); msg(2, Pb().msg(1, Pb().int(1, 1).msg(2, shape)))
        }
        nodes.forEach { graph.msg(1, it) }
        graph.str(2, "thermal_sr")
        inits.forEach { graph.msg(5, it) }
        graph.msg(11, value("x", chIn)); graph.msg(12, value("y", 16))
        return Pb().int(1, 8).str(2, "LibreTherm").msg(7, graph).msg(8, Pb().str(1, "").int(2, 17)).o.toByteArray()
    }

    // ---- setting it up: the process of its own ----

    /** `--accel-setup <w> <h>`: installs, compiles, compares and times, a line for each step on
     *  stdout ([Setup] reads them; also of use by hand). */
    fun setup(args: List<String>) {
        val w = args.getOrNull(0)?.toIntOrNull() ?: 256; val h = args.getOrNull(1)?.toIntOrNull() ?: 192
        fun say(vararg s: Any) { println(s.joinToString("\t")); System.out.flush() }
        if (testLib == null && Cuda.possible) runCatching {
            Cuda.install { mb, of -> say("STEP", "download", "NVIDIA · CUDA", mb, of) }
        }.onFailure { say("FAIL", "NVIDIA · CUDA: ${it.message ?: it.javaClass.simpleName}"); return }
        opened?.let { say("FAIL", it); return }
        val found = nativeEngines().map { it.split('\t') }
        say("LOG", "engines offered: " + found.joinToString { it.joinToString(" ") }.ifEmpty { "none" })
        var any = false
        for (e in ENGINES) {
            val f = found.firstOrNull { it[0] == e.ep } ?: continue
            any = true
            say("STEP", if (f.getOrNull(2) == "2") "download" else "install", e.label)
            val not = nativeReady(e.ep)
            if (not != null) { say("NO", e.ep, "${e.label}: $not"); continue }
            val kinds = nativeKinds(e.ep).toList()
            say("LOG", "${e.label}: devices " + kinds.joinToString().ifEmpty { "none" })
            if (e.kind !in kinds) continue
            say("ENGINE", e.ep, f.getOrNull(1).orEmpty())
            // AMD's compiler leaves PRelu to the CPU (form 0), so it starts with the other one
            var form = if (e.ep == "VitisAIExecutionProvider") 1 else 0
            for ((i, name) in ThermalSr.LIGHT_FIRST.withIndex()) {
                val m = ThermalSr.model(name).getOrNull() ?: continue
                say("STEP", "model", e.label, i + 1, ThermalSr.LIGHT_FIRST.size)
                while (form < FORMS) {
                    val t0 = System.nanoTime()
                    val r = runCatching { ThermalSr.trial(m, w, h) { session(e, m, w, h, form) } }
                    val sec = (System.nanoTime() - t0) / 1e9
                    val t = r.getOrNull()
                    if (t != null && t.diff <= ThermalSr.MAX_DIFF) {
                        say("PASS", e.ep, name, w, h, "%.2f".format(java.util.Locale.ROOT, t.ms), form,
                            "%.2f".format(java.util.Locale.ROOT, t.otherMs), t.other, "max difference ${t.diff}/255, ready in %.0f s".format(sec))
                        break
                    }
                    say("LOG", "$name form $form: " + (t?.let { "max difference ${it.diff}/255" } ?: r.exceptionOrNull()?.message))
                    // the form is settled by the first model that runs; a wrong picture is no matter of form alone
                    if (form == FORMS - 1) break
                    form++
                }
            }
        }
        say(if (any) "END" else "NONE")
    }

    /** The setup as the app runs it. [state]: what to show, from its thread. */
    class Setup(private val w: Int, private val h: Int, private val state: (State) -> Unit) {
        /** [step]: download, install, model (with [label], [n] of [of]); at the [done] end [device]: a
         *  set-up device's index, or null and [why]. [faster]: against AUTO's device, both ms. */
        class State(val step: String = "", val label: String = "", val n: Int = 0, val of: Int = 0, val done: Boolean = false,
                    val device: Int? = null, val ms: Float = 0f, val otherMs: Float = 0f, val why: String? = null)

        @Volatile private var proc: Process? = null
        @Volatile private var stopped = false
        @Volatile private var heard = System.nanoTime()

        fun cancel() { stopped = true; proc?.destroyForcibly() }

        fun start() = thread(name = "accel-setup", isDaemon = true) {
            val log = StringBuilder()
            val end = runCatching { read(log) }.getOrElse { State(done = true, why = it.message ?: it.javaClass.simpleName) }
            runCatching { logFile.apply { parentFile.mkdirs() }.writeText(log.toString()) }
            state(if (stopped) State(done = true) else end)
        }

        private fun read(log: StringBuilder): State {
            state(State("install"))
            val p = SrWorker.process("--accel-setup", "$w", "$h").redirectErrorStream(true).start()
            proc = p; heard = System.nanoTime()
            p.outputStream.close()
            // compiling is silent and slow: only half an hour without a word counts as hung
            thread(name = "accel-watch", isDaemon = true) {
                while (!p.waitFor(5, TimeUnit.SECONDS)) if ((System.nanoTime() - heard) / 1e9 > SILENCE_S) { log.append("no answer, stopped\n"); p.destroyForcibly() }
            }
            Runtime.getRuntime().addShutdownHook(Thread { p.destroyForcibly() })
            var ended: String? = null; var why: String? = null
            var best: State? = null; var label = ""
            p.inputStream.bufferedReader().forEachLine { line ->
                heard = System.nanoTime(); log.append(line).append('\n')
                val f = line.split('\t')
                when (f[0]) {
                    "STEP" -> { label = f.getOrElse(2) { "" }; state(State(f[1], label, f.getOrNull(3)?.toIntOrNull() ?: 0, f.getOrNull(4)?.toIntOrNull() ?: 0)) }
                    "ENGINE" -> { Settings.forgetAccel(f[1]); pending[f[1]] = f.getOrElse(2) { "" }.ifEmpty { "?" } }
                    "PASS" -> runCatching {
                        val i = ENGINES.indexOfFirst { it.ep == f[1] }
                        pending.remove(f[1])?.let { Settings.setAccel(f[1], it) }
                        Settings.setAccel("${f[1]}|${f[2]}|${f[3]}x${f[4]}", f[5] + "\t" + f[6] + "\t" + f[7])
                        // compared on the sharpest model that passed
                        best = State(done = true, device = FIRST + i, ms = f[5].toFloat(), otherMs = f[7].toFloat(), label = ENGINES[i].label)
                    }
                    "NO" -> why = f.getOrNull(2)
                    "FAIL" -> { ended = f[0]; why = f.getOrNull(1) }
                    "NONE", "END" -> ended = f[0]
                }
            }
            val code = p.waitFor()
            log.append("exit $code\n")
            // what passed before a later model crashed the driver is not to be relied on either
            if (ended == null) { ENGINES.forEach { Settings.forgetAccel(it.ep) }; return State(done = true, why = "crash", label = label.ifEmpty { if (NativeFiles.windows) "Windows ML" else "CUDA" }) }
            return best ?: State(done = true, why = if (ended == "NONE") "none" else why ?: "failed")
        }
        private val pending = HashMap<String, String>()
    }

    /** The last setup's lines, for a report. */
    val logFile: File get() = File(NativeFiles.cacheHome, "LibreTherm/winml/setup.log")

    private const val RUNNING = "running"
    private const val SILENCE_S = 1800

    private external fun nativeOpen(ort: String, catalog: String): String?
    private external fun nativeEngines(): Array<String>
    private external fun nativeReady(name: String): String?
    private external fun nativeKinds(name: String): Array<String>
    private external fun nativeInit(model: String, compiled: String, ep: String, kind: String, ch: Int, w: Int, h: Int, mode: Int): Long
}
