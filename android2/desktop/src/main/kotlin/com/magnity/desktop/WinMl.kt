package com.magnity.desktop

import java.io.File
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
 * model chosen for the camera's size, compares the picture with the CPU's and times it. Only what
 * passed there runs in the app, for pictures of that size upright or turned ([ThermalSr.Session]). A crash in the app all the same is noticed at the next start
 * ([trust]), and the engine left alone until it is set up again.
 */
object WinMl {
    /** [ThermalSr.Gpu.index] of the first Windows ML device ([ENGINES]' order). */
    const val FIRST = 200

    class Engine(val ep: String, val kind: String, val label: String)

    /** The engines taken, each on one kind of device. AMD's NPU: Ryzen AI 300 and later; the
     *  first ones (7040 / 8040) take only int8 models of another kind, and are refused. */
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

    /** Setting up takes long enough to choose the models first: AMD's compiler needed 23–29
     *  minutes a model (HX 370, float ones). */
    val slow: Boolean get() = ryzenAi || System.getenv("LIBRETHERM_ACCEL_SLOW") != null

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

    /** A model that passed for one size: [ms] a frame, [form] of the graph ([SrOnnx]), [otherMs]
     *  on AUTO's other device. */
    class Passed(val ms: Float, val form: Int, val otherMs: Float)

    /** The same for a picture upright and turned: [ThermalSr.Session] turns it. */
    private fun key(ep: String, model: String, w: Int, h: Int) = "$ep|$model|${maxOf(w, h)}x${minOf(w, h)}"
    fun passed(device: Int, model: String, w: Int, h: Int): Passed? {
        val e = ENGINES.getOrNull(device - FIRST) ?: return null
        val p = Settings.accel(key(e.ep, model, w, h))?.split('\t') ?: return null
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
        return session(e, model, w, h, p.form, false)
    }

    private val closing by lazy { Runtime.getRuntime().addShutdownHook(Thread { survived() }) }

    /** The first frame came out of [open]'s session: it did not crash. */
    fun survived() = Settings.setAccel(RUNNING, null)

    /** The engines' versions as [setup] found them, before the app has noted them. */
    private val versions = HashMap<String, String>()

    /** [compile] false: AMD's engine, which takes minutes to, only loads what is there. */
    private fun session(e: Engine, model: ThermalSr.Model, w: Int, h: Int, form: Int, compile: Boolean): Long {
        val text = model.param.readText(); val bin = model.bin.readBytes()
        val int8 = if (form >= SrOnnx.INT8) int8(model.name, SrOnnx.perTensor(form)) ?: error("no int8 version") else null
        // named after the content: a new model never meets an old compiled form
        val id = MessageDigest.getInstance("SHA-256").apply { update(text.toByteArray()); update(bin); int8?.let(::update) }.digest()
            .take(5).joinToString("") { "%02x".format(it) } + "_${w}x${h}_f$form"
        val to = File(NativeFiles.cacheHome, "LibreTherm/winml").apply { mkdirs() }
        val f = File(to, "$id.onnx")
        if (!f.isFile) {
            val tmp = File(to, "$id.${ProcessHandle.current().pid()}.tmp")
            tmp.writeBytes(if (int8 != null) SrOnnx.int8(int8, w, h, form) else SrOnnx.onnx(text, bin, w, h, form))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
        val version = (versions[e.ep] ?: Settings.accel(e.ep).orEmpty()).replace(Regex("[^0-9A-Za-z.]"), "")
        val compiled = File(to, "$id.${e.ep.take(6)}.$version.ctx.onnx")
        val floatEnds = SrOnnx.floatEnds(form)
        val steps = if (int8 != null && !floatEnds) SrOnnx.steps(int8) else 0f to 0f
        val s = nativeInit(f.path, compiled.path, e.ep, e.kind, ThermalSr.paramChannels(text), w, h,
                           if (model.iirLead) 2 else if (model.aligned) 1 else 0, steps.first, steps.second, !floatEnds, compile)
        // the two ends may run on the CPU, nothing else: it would pass for the NPU
        if (s != 0L && floatEnds && e.kind != "cpu") {
            val left = if (compiled.isFile) SrOnnx.ops(compiled.readBytes()) - setOf("EPContext", "QuantizeLinear", "DequantizeLinear") else mapOf("everything" to 1)
            if (left.isNotEmpty()) { ThermalSr.release(s); compiled.delete(); error("left to the CPU: " + left.entries.joinToString { "${it.key} ×${it.value}" }) }
        }
        return s
    }

    /** The quantised version of a bundled model, where there is one (sr_train/scripts/export_onnx_a16w8.py). */
    private fun int8(model: String, perTensor: Boolean): ByteArray? =
        ThermalSr.MODELS[model]?.let { WinMl::class.java.getResourceAsStream("/sr/${it.replace(Regex("_\\d+x.*"), "")}_a16w8${if (perTensor) "_t" else ""}.onnx") }
            ?.use { it.readBytes() }

    /** The forms to try, in this order, until one runs. AMD's NPU computes int16 × int8 faster
     *  than the bfloat16 it makes of a float model. */
    private fun forms(e: Engine, model: String): List<Int> =
        System.getenv("LIBRETHERM_FORMS")?.split(',')?.mapNotNull { it.toIntOrNull() }        // tests
            ?: if (e.ep != "VitisAIExecutionProvider") listOf(SrOnnx.PRELU, SrOnnx.RELUS)
            else (if (int8(model, false) != null) listOf(SrOnnx.INT8, SrOnnx.INT8_TENSOR, SrOnnx.INT8_ENDS, SrOnnx.INT8_TENSOR_ENDS) else emptyList()) +
                 listOf(SrOnnx.MAX, SrOnnx.RELUS)


    // ---- setting it up: the process of its own ----

    /** `--accel-setup <w> <h> [model,…]`: installs, compiles, compares and times, a line for each
     *  step on stdout ([Setup] reads them; also of use by hand). */
    fun setup(args: List<String>) {
        val size = listOf(args.getOrNull(0)?.toIntOrNull() ?: 256, args.getOrNull(1)?.toIntOrNull() ?: 192)
        val w = size.max(); val h = size.min()
        val names = args.getOrNull(2)?.split(',')?.let { a -> ThermalSr.LIGHT_FIRST.filter { it in a } } ?: ThermalSr.LIGHT_FIRST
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
            versions[e.ep] = f.getOrNull(1).orEmpty()
            var settled: Int? = null             // the float form of the first model that ran
            for ((i, name) in names.withIndex()) {
                val m = ThermalSr.model(name).getOrNull() ?: continue
                say("STEP", "model", e.label, i + 1, names.size, name, w, h, e.ep)
                var passed = false
                var int8 = true
                for (form in SrOnnx.toTry(forms(e, name), settled)) {
                    if (form >= SrOnnx.INT8 && !int8) continue
                    val t0 = System.nanoTime()
                    val r = runCatching { ThermalSr.trial(m, w, h) { session(e, m, w, h, form, true) } }
                    val sec = (System.nanoTime() - t0) / 1e9
                    val t = r.getOrNull()
                    val what = "$name as ${SrOnnx.NAMES[form]}: " + (t?.let { "${it.diff}" } ?: r.exceptionOrNull()?.message)
                    if (t == null || !t.diff.fine) { say("LOG", what + " (%.0f s)".format(sec)); if (sec > SLOW_S) int8 = false; continue }
                    passed = true
                    if (form < SrOnnx.INT8) settled = form
                    say("PASS", e.ep, name, w, h, "%.2f".format(java.util.Locale.ROOT, t.ms), form,
                        "%.2f".format(java.util.Locale.ROOT, t.otherMs), t.other, what + ", ready in %.0f s".format(sec))
                    break
                }
                if (!passed) say("LOST", e.ep, name)
            }
        }
        say(if (any) "END" else "NONE")
    }

    /** The setup as the app runs it. [state]: what to show, from its thread. */
    class Setup(private val w: Int, private val h: Int, private val models: List<String>, private val state: (State) -> Unit) {
        /** [step]: download, install, model ([model], with [label], [n] of [of]), begun at [sinceMs];
         *  at the [done] end [device]: a set-up device's index, or null and [why]; against AUTO's
         *  device, both ms; [lost]: the models that did not pass. */
        class State(val step: String = "", val label: String = "", val n: Int = 0, val of: Int = 0, val done: Boolean = false,
                    val device: Int? = null, val ms: Float = 0f, val otherMs: Float = 0f, val why: String? = null,
                    val model: String = "", val lost: List<String> = emptyList(), val sinceMs: Long = System.currentTimeMillis())

        @Volatile private var proc: Process? = null
        @Volatile private var stopped = false
        @Volatile private var heard = System.nanoTime()

        fun cancel() { stopped = true; proc?.destroyForcibly() }

        fun start() = thread(name = "accel-setup", isDaemon = true) {
            // written as it comes: a compile can take an hour, and the app may be closed meanwhile
            val end = runCatching { newLog().bufferedWriter().use(::read) }
                .getOrElse { State(done = true, why = it.message ?: it.javaClass.simpleName) }
            state(if (stopped && end.device == null) State(done = true) else end)
        }

        private fun read(log: java.io.Writer): State {
            fun note(line: String) { runCatching { log.append(line).append('\n').flush() } }
            state(State("install"))
            val p = SrWorker.process("--accel-setup", "$w", "$h", models.joinToString(",")).redirectErrorStream(true).start()
            proc = p; heard = System.nanoTime()
            if (stopped) p.destroyForcibly()
            p.outputStream.close()
            // compiling is silent and slow: only an hour without a word counts as hung
            thread(name = "accel-watch", isDaemon = true) {
                while (!p.waitFor(5, TimeUnit.SECONDS)) if ((System.nanoTime() - heard) / 1e9 > SILENCE_S) { note("no answer, stopped"); p.destroyForcibly() }
            }
            Runtime.getRuntime().addShutdownHook(Thread { p.destroyForcibly() })
            var ended: String? = null; var why: String? = null
            var best: State? = null; var label = ""; var model = ""
            var had: Pair<String, String>? = null       // what the model being checked again passed with before
            val lost = ArrayList<String>()
            p.inputStream.bufferedReader().forEachLine { line ->
                heard = System.nanoTime(); note(line)
                val f = line.split('\t')
                when (f[0]) {
                    "STEP" -> {
                        label = f.getOrElse(2) { "" }; model = f.getOrElse(5) { "" }
                        // to be made again: what it was no longer counts
                        if (f[1] == "model" && f.size > 8) runCatching {
                            val k = key(f[8], model, f[6].toInt(), f[7].toInt())
                            had = Settings.accel(k)?.let { k to it }
                            Settings.setAccel(k, null)
                        }
                        state(State(f[1], label, f.getOrNull(3)?.toIntOrNull() ?: 0, f.getOrNull(4)?.toIntOrNull() ?: 0, model = model))
                    }
                    // another version of the engine: nothing made with the old one counts
                    "ENGINE" -> f.getOrElse(2) { "" }.ifEmpty { "?" }.let { v -> if (Settings.accel(f[1]) != v) Settings.forgetAccel(f[1]); versions[f[1]] = v }
                    "PASS" -> runCatching {              // kept at once: a later model may fail, or be stopped
                        val i = ENGINES.indexOfFirst { it.ep == f[1] }
                        Settings.setAccel(f[1], versions.getValue(f[1]))
                        Settings.setAccel(key(f[1], f[2], f[3].toInt(), f[4].toInt()), f[5] + "\t" + f[6] + "\t" + f[7])
                        model = ""
                        // compared on the sharpest model that passed
                        best = State(done = true, device = FIRST + i, ms = f[5].toFloat(), otherMs = f[7].toFloat(), label = ENGINES[i].label)
                    }
                    "LOST" -> { lost += f.getOrElse(2) { "" }; model = "" }
                    "NO" -> why = f.getOrNull(2)
                    "FAIL" -> { ended = f[0]; why = f.getOrNull(1) }
                    "NONE", "END" -> ended = f[0]
                }
            }
            val code = p.waitFor()
            note("exit $code")
            if (stopped && model.isNotEmpty()) had?.let { (k, v) -> Settings.setAccel(k, v) }
            if (ended == null && !stopped) {             // it died: with the model it was at
                if (model.isNotEmpty()) lost += model
                why = "crash"; label = label.ifEmpty { if (NativeFiles.windows) "Windows ML" else "CUDA" }
            }
            return best?.let { State(done = true, device = it.device, ms = it.ms, otherMs = it.otherMs, label = it.label, lost = lost) }
                ?: State(done = true, why = if (ended == "NONE") "none" else why ?: "failed", label = label, lost = lost)
        }
        private val versions = HashMap<String, String>()
    }

    /** The last setup's lines, for a report; the ones before it: setup.1.log … setup.4.log. */
    val logFile: File get() = File(NativeFiles.cacheHome, "LibreTherm/winml/setup.log")
    internal fun newLog(log: File = logFile): File {
        log.parentFile.mkdirs()
        fun old(n: Int) = if (n == 0) log else File(log.parentFile, "setup.$n.log")
        old(4).delete()
        for (n in 3 downTo 0) if (old(n).isFile) old(n).renameTo(old(n + 1))
        return log
    }

    private const val RUNNING = "running"
    /** An int8 form refused only after this long: the others would take as long. */
    private const val SLOW_S = 600
    private const val SILENCE_S = 3600

    private external fun nativeOpen(ort: String, catalog: String): String?
    private external fun nativeEngines(): Array<String>
    private external fun nativeReady(name: String): String?
    private external fun nativeKinds(name: String): Array<String>
    private external fun nativeInit(model: String, compiled: String, ep: String, kind: String, ch: Int, w: Int, h: Int, mode: Int,
                                    sx: Float, sy: Float, whole: Boolean, compile: Boolean): Long
}
