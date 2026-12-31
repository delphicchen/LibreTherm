package com.magnity.desktop

import java.io.File

/**
 * The phone's Thermal SR model on the PC (native/sr/ltsr_jni.cpp: ncnn, the phone's range
 * guard): on a Vulkan GPU — Intel, AMD or NVIDIA — or on the CPU; on an Intel GPU or NPU also
 * through OpenVINO ([OpenVino]), which is several times faster; on AMD NPUs and NVIDIA RTX GPUs
 * through Windows ML ([WinMl]) once the user has set that up. In the jar under /sr/:
 * the phone's own networks (sr_train/PLAN_V9.md, models/v9): full, light (40 % of its work),
 * medium and lite, each for every camera. v9 takes the denoised field, three raw ones, aligned
 * natively, and its own pictures averaged so far ([Next]).
 */
object ThermalSr {
    class Gpu(val index: Int, val name: String, val kind: String)

    /** [Look.srGpu]: the fastest device here ([timedAuto]), or the CPU. */
    const val AUTO = -2
    const val CPU = -1

    val loaded: Result<Unit> by lazy {
        runCatching { System.load(NativeFiles.extract(if (NativeFiles.windows) "ltsr.dll" else "libltsr.so").absolutePath) }
    }

    /** The devices beside the CPU: those timed on their own ([own]), then Windows ML's that were
     *  set up ([WinMl]). */
    val gpus: List<Gpu> get() = own + WinMl.devices

    /** OpenVINO's (from [OpenVino.FIRST] up), then Vulkan's. */
    private val own: List<Gpu> by lazy {
        if (loaded.isFailure) emptyList() else
            OpenVino.devices.mapIndexed { i, d -> Gpu(OpenVino.FIRST + i, "${d.name.replace(Regex(" \\([id]GPU\\)$"), "")} · OpenVINO", d.kind) } + vulkan
    }

    /** The Vulkan devices (probed once: the instance takes a moment); empty without a driver. */
    private val vulkan: List<Gpu> by lazy {
        if (loaded.isFailure) emptyList() else runCatching {
            nativeGpus().mapNotNull { s ->
                val p = s.split('\t')
                p.getOrNull(0)?.toIntOrNull()?.let { Gpu(it, p.getOrElse(1) { "?" }, p.getOrElse(2) { "" }) }
            }.filter { it.kind != "cpu" }   // llvmpipe and the like: Vulkan on the CPU, slower than ncnn's own
        }.getOrDefault(emptyList())
    }

    /** The value of [Look.srModel] that picks the model by speed ([autoModel]). */
    const val AUTO_MODEL = "auto"

    /** The models from the lightest to the sharpest, for [autoModel]. */
    val LIGHT_FIRST = listOf("lite", "medium", "light", "full")

    /** Set while [autoModel] or [cpuThreads] is timing the models (shown in the status bar). */
    @Volatile var timing = false; private set

    /**
     * CPU threads for ncnn: LIBRETHERM_SR_THREADS, else the fastest of a few counts for the
     * lite model on this machine, timed once and remembered — on a 4-core / 8-thread laptop
     * (i5-8250U) 2 threads beat 7 (40 ms against 80): a 160×120 frame is too small to share
     * across many.
     */
    val cpuThreads: Int by lazy {
        System.getenv("LIBRETHERM_SR_THREADS")?.toIntOrNull()?.let { return@lazy it.coerceIn(1, 64) }
        val n = Runtime.getRuntime().availableProcessors()
        val key = "threads|$n"
        Settings.srTimed(key)?.toIntOrNull()?.let { return@lazy it }
        val fallback = (n / 2).coerceIn(1, 4)
        val m = model("lite").getOrNull() ?: return@lazy fallback
        timing = true
        try {
            val best = listOf(1, 2, 4, 6, (n - 1).coerceIn(1, 8)).distinct().filter { it <= n }
                .associateWith { c -> runCatching { timeRuns(m, CPU, c) }.getOrDefault(Float.MAX_VALUE) }
                .minByOrNull { it.value }?.takeIf { it.value < Float.MAX_VALUE }?.key ?: fallback
            Settings.setSrTimed(key, best.toString())
            best
        } finally { timing = false }
    }

    /** A model's AUTO device and its time there. */
    class Timed(val device: Int, val ms: Float)
    private val timed = java.util.concurrent.ConcurrentHashMap<String, Timed>()
    /** Those of [timed] taken from an earlier start's idle timing ([autoModel] may repeat one). */
    private val fromBefore = HashSet<String>()

    /**
     * [name]'s AUTO device and time on it: whichever of ncnn's GPU, Intel's GPUs and NPUs and
     * the CPU runs the model fastest here — an old laptop's iGPU can lose to its CPU (UHD 620:
     * v6 231 ms against 106). Intel's are timed through OpenVINO, taken only if their picture is
     * the CPU's ([difference]), and through Vulkan if that fails. A Windows ML device that was
     * set up and beat this one is preferred to it ([WinMl.auto]). Timed once per model and set
     * of devices, remembered (Settings.srTimed); null when the model can't run.
     */
    @Synchronized
    fun timedAuto(name: String): Timed? {
        timed[name]?.let { return it }
        val key = autoKey(name)
        Settings.srTimed(key)?.split('\t')?.takeIf { it.size >= 2 }?.let { p ->
            val d = p[0].toIntOrNull(); val ms = p[1].toFloatOrNull()
            if (d != null && ms != null && (d == CPU || own.any { it.index == d })) {
                if (p.size == 2) fromBefore += name
                return Timed(d, ms).also { timed[name] = it }
            }
        }
        val m = model(name).getOrNull() ?: return null
        timing = true
        try {
            fun time(d: Int) = runCatching { Timed(d, timeRuns(m, d)) }
                .onFailure { System.err.println("Thermal SR on device $d: ${it.message}") }.getOrNull()
            val vk = vulkanDefault()
            val ov = own.filter { it.index >= OpenVino.FIRST }.mapNotNull { time(it.index) }.sortedBy { it.ms }
                .firstOrNull { runCatching { difference(m, it.device, 160, 120) <= MAX_DIFF }.getOrDefault(false) }
            // an Intel GPU's Vulkan only when OpenVINO can't have it
            val g = if (vk != CPU && (ov == null || !isIntel(vk))) time(vk) else null
            val t = listOfNotNull(ov, g, time(CPU)).minByOrNull { it.ms } ?: return null
            Settings.setSrTimed(key, "${t.device}\t${t.ms}")
            timed[name] = t
            return t
        } finally { timing = false }
    }

    /** [timedAuto]'s remembered result for [name] on this machine's set of devices. */
    private fun autoKey(name: String) =
        "auto5|$name|" + own.joinToString("|") { it.name } + "|${Runtime.getRuntime().availableProcessors()}"

    /** [Renderer]'s check on live frames found [name]'s better AUTO device and time ([t]):
     *  it replaces the idle timing, here and in the remembered one. */
    @Synchronized
    fun setLiveTimed(name: String, t: Timed) {
        timed[name] = t
        fromBefore -= name
        Settings.setSrTimed(autoKey(name), "${t.device}\t${t.ms}\tlive")
    }

    /** A discrete GPU: no need to try the CPU against it on live frames. */
    fun isDiscrete(device: Int) = gpus.firstOrNull { it.index == device }?.kind == "discrete"

    private fun isIntel(device: Int) = gpus.firstOrNull { it.index == device }?.name?.contains("Intel", true) == true

    /** ncnn's own pick: the first discrete Vulkan GPU, else the first one; [CPU] without any. */
    private fun vulkanDefault(): Int = if (vulkan.isEmpty()) CPU else nativeDefaultGpu()

    /** The GPU tried against the CPU: a discrete one, else OpenVINO's, else ncnn's default. */
    fun defaultGpu(): Int {
        val vk = vulkanDefault()
        if (vk != CPU && isDiscrete(vk) && !isIntel(vk)) return vk
        return own.firstOrNull { it.index >= OpenVino.FIRST }?.index ?: vk
    }

    /** The timings made so far ([timedAuto]), lightest model first. For the window: without the
     *  lock, which a timing run holds for seconds. */
    fun knownTimes(): List<Pair<String, Timed>> = LIGHT_FIRST.mapNotNull { n -> timed[n]?.let { n to it } }

    /**
     * AUTO quality: the sharpest model that runs within [budgetMs] on its AUTO device —
     * timed from the lightest up, stopping at the first that is too slow (a sharper one only
     * takes longer); the lightest when none fits. One that an earlier start found too slow is
     * timed once more: the computer may have been busy then.
     */
    fun autoModel(budgetMs: Float): String {
        var pick = LIGHT_FIRST.first()
        for (name in LIGHT_FIRST) {
            var t = timedAuto(name) ?: break
            if (t.ms > budgetMs && again(name)) t = timedAuto(name) ?: break
            if (t.ms > budgetMs) break
            pick = name
        }
        return pick
    }

    /** Forgets [name]'s time from an earlier start; false when this one has timed it. */
    @Synchronized
    private fun again(name: String): Boolean {
        if (!fromBefore.remove(name)) return false
        timed -= name
        Settings.setSrTimed(autoKey(name), "")
        return true
    }

    /** [frames]: fields it takes, current first; [aligned]: v8 and later, which wants them raw;
     *  [iirLead]: v8c and v9, which also takes the denoised current one; [state]: v9, which sees
     *  the average of its pictures. */
    class Model(val name: String, val param: File, val bin: File, val frames: Int, val inCh: Int,
                val aligned: Boolean = false, val iirLead: Boolean = false, val state: Boolean = false) {
        /** The native side's number for its kind of input (v8align::leadOf). */
        val mode get() = if (state) 3 else if (iirLead) 2 else if (aligned) 1 else 0
    }

    /** How a frame follows the last one a session drew: a v9 model's average of its pictures starts
     *  again, goes on, or — the same frame once more, in other colours — is taken back to before it. */
    enum class Next { FRESH, ON, AGAIN }

    /** [Look.srModel]'s values and their files' base names, sharpest (and slowest) first:
     *  64 channels / 24 layers, 64 / 10, 48 / 10 and 32 / 10. */
    val MODELS = linkedMapOf("full" to "thermal_full", "light" to "thermal_light",
                             "medium" to "thermal_medium", "lite" to "thermal_lite")

    private val models = HashMap<String, Result<Model>>()

    /** What [Look.srModel] was called up to 0.3.23, after the models' versions. */
    fun currentName(name: String) = when (name) {
        "v7", "v8" -> "full"; "v6", "v8t" -> "light"; "v6m" -> "medium"; "v6l" -> "lite"; else -> name
    }

    /** A bundled model ([MODELS]; light for an unknown name), on disk for ncnn — or, to try
     *  another one (LIBRETHERM_SR_MODEL), the path of its files without .param / .bin. */
    @Synchronized
    fun model(name: String): Result<Model> {
        if (name !in MODELS && File("$name.param").isFile) return models.getOrPut(name) {
            runCatching { describe(File(name).name, File("$name.param"), File("$name.bin")) }
        }
        val key = if (name in MODELS) name else "light"
        return models.getOrPut(key) { load(key, MODELS.getValue(key)) }
    }

    private fun load(name: String, base: String): Result<Model> =
        runCatching {
            val dir = File(NativeFiles.cacheHome, "LibreTherm/sr")
            fun res(name: String): File {
                val bytes = ThermalSr::class.java.getResourceAsStream("/sr/$name")?.use { it.readBytes() }
                    ?: error("this build has no SR model ($name)")
                val f = File(dir, name)
                if (!f.isFile || !f.readBytes().contentEquals(bytes)) { dir.mkdirs(); f.writeBytes(bytes) }
                return f
            }
            val param = res("$base.param")
            val bin = res("$base.bin")
            describe(name, param, bin)
        }

    private fun describe(name: String, param: File, bin: File): Model {
        val text = param.readText()
        val frames = paramFrames(text)
        val input = paramInput(text)
        return Model(name, param, bin, frames, if (frames > 1) paramChannels(text) else 3,
                     input.startsWith("aligned"), input.startsWith("aligned_iir"), input == "aligned_iir_state")
    }

    /** One model on one device; [run] from one thread. */
    class Session(val model: Model, choice: Int, threads: Int = -1, private val opener: (() -> Long)? = null) : AutoCloseable {
        val gpu: Int = when {
            opener != null -> WinMl.FIRST
            choice == CPU -> CPU
            choice >= 0 && gpus.any { it.index == choice } -> choice
            else -> defaultGpu()
        }
        val device: String = gpus.firstOrNull { it.index == gpu }?.name ?: "CPU"
        /** OpenVINO's device, which compiles the model for one picture size: made in [run]. */
        private val ov = OpenVino.devices.getOrNull(gpu - OpenVino.FIRST)
        /** Windows ML's: likewise. */
        private val wm = gpu >= WinMl.FIRST
        private var firstRun = wm
        /** On Linux in a process of its own ([SrWorker]); [opener]: this is that process, or a trial. */
        private var worker: SrWorker? = null
        private var ovSize = 0 to 0
        private var h = if (ov != null || wm) 0L else nativeInit(model.param.path, model.bin.path, gpu,
                                   if (gpu != CPU) 1 else if (threads > 0) threads else cpuThreads)
        val threads: Int = if (gpu != CPU) 0 else if (threads > 0) threads else cpuThreads
        private var out = IntArray(0)
        private var upright = IntArray(0)
        private var stack = FloatArray(0)
        private val t = FloatArray(3)

        init { if (h == 0L && ov == null && !wm) throw IllegalStateException(nativeLastError()) }

        /** [field] (°C) and the fields before it, newest first → palette-mapped ARGB at ×4,
         *  this session's buffer, valid until the next call. [lead]: the denoised current field for
         *  a model that takes one (default: [field]). [detail]: with detail enhancement (sr_detail.h). */
        fun run(field: FloatArray, history: List<FloatArray>, w: Int, hh: Int, lo: Float, hi: Float, lut: IntArray,
                lead: FloatArray? = null, next: Next = Next.FRESH, detail: Boolean = false): IntArray {
            val n = w * hh
            if (wm && w < hh) {
                // Windows ML's models are compiled lying down, once for both ways to hold a camera
                fun lie(f: FloatArray) = if (f.size == n) FloatArray(n).also { t -> turn(w, hh) { from, to -> t[to] = f[from] } } else f
                val r = run(lie(field), history.map(::lie), hh, w, lo, hi, lut, lead?.let(::lie), next, detail)
                if (upright.size != r.size) upright = IntArray(r.size)
                return upright.also { u -> turn(hh * 4, w * 4) { from, to -> u[to] = r[from] } }
            }
            if ((ov != null || wm) && ovSize != w to hh) {
                close()
                if (wm && opener == null && !NativeFiles.windows) worker = SrWorker(model, gpu, w, hh)
                else {
                    h = if (ov != null) OpenVino.open(model, ov, w, hh) else (opener ?: { WinMl.open(model, gpu, w, hh) })()
                    check(h != 0L) { nativeLastError() }
                }
                ovSize = w to hh
            }
            if (out.size != n * 16) out = IntArray(n * 16)
            val past = history.filter { it.size == n }.take(model.frames - 1)
            val ld = if (model.iirLead) 1 else 0
            val input = if (past.isEmpty() && ld == 0) field else {
                if (stack.size != (model.frames + ld) * n) stack = FloatArray((model.frames + ld) * n)
                if (ld == 1) (lead?.takeIf { it.size == n } ?: field).copyInto(stack, 0, 0, n)
                field.copyInto(stack, ld * n, 0, n)
                past.forEachIndexed { i, f -> f.copyInto(stack, (ld + i + 1) * n, 0, n) }
                stack
            }
            val wk = worker
            if (wk != null) wk.run(input, ld + 1 + past.size, lo, hi, lut, out, t, next, detail)
            else runRaw(input, ld + 1 + past.size, w, hh, lo, hi, lut, out, next, detail)
            if (firstRun) { firstRun = false; if (opener == null) WinMl.survived() }
            return out
        }

        /** The stacked fields as the network takes them ([run]) into [argb]. */
        internal fun runRaw(input: FloatArray, count: Int, w: Int, hh: Int, lo: Float, hi: Float, lut: IntArray, argb: IntArray, next: Next,
                            detail: Boolean) {
            nativeNext(h, next.ordinal, detail)
            check(nativeRun(h, input, count, w, hh, lo, hi, lut, model.inCh, argb)) { nativeLastError() }
            nativeTimings(h, t)
        }

        /** The last run's network time, ms. */
        fun netMs(): Float = t[1]

        /** The last run's input fill, network and palette + copy-out, ms. */
        fun timings(): FloatArray = t.copyOf()

        override fun close() {
            worker?.close(); worker = null
            if (h != 0L) { nativeRelease(h); h = 0L }
        }
    }

    /** [AUTO]'s device for [model] ([timedAuto]); the CPU when it can't be timed. */
    fun autoChoice(model: Model): Int = timedAuto(model.name)?.device ?: CPU

    /** `--sr-bench [runs] [w h]`: each model's time (fill, net, palette) on the CPU (and each GPU), median and
     *  90th percentile of [runs] after three warm-ups, with the history a live view has. */
    fun bench(args: List<String>) {
        val runs = args.getOrNull(0)?.toIntOrNull() ?: 20
        val w = args.getOrNull(1)?.toIntOrNull() ?: 160; val h = args.getOrNull(2)?.toIntOrNull() ?: 120
        val f = FloatArray(w * h) { i -> 20f + (i * 7919 % 97) / 10f }
        val hist = benchHistory(f)
        val lut = IntArray(256) { it }
        println("SR bench ${w}×$h, $runs runs, CPU threads $cpuThreads")
        for (dev in listOf(CPU) + gpus.map { it.index }) for (name in MODELS.keys) {
            val mr = model(name)
            val m = mr.getOrNull() ?: run { println("$name: ${mr.exceptionOrNull()?.message}"); null } ?: continue
            runCatching {
                Session(m, dev).use { s ->
                    repeat(3) { s.run(f, hist, w, h, 20f, 30f, lut, next = Next.ON) }
                    val t = FloatArray(runs) { s.run(f, hist, w, h, 20f, 30f, lut, next = Next.ON); s.timings().sum() }.sorted()
                    println("%-4s %-34s median %6.1f ms  p90 %6.1f ms".format(name, s.device, t[runs / 2], t[(runs * 9) / 10]))
                }
            }.onFailure { println("$name on $dev: ${it.message}") }
        }
    }

    /** The most a device's picture may differ from the CPU's, of 255 (half floats: 1–6). */
    const val MAX_DIFF = 16
    private const val PACE_MS = 50L

    /** Rows and columns of a [w]×[h] picture exchanged: [put] copies one element. In blocks, for the cache. */
    internal inline fun turn(w: Int, h: Int, put: (from: Int, to: Int) -> Unit) {
        for (y0 in 0 until h step 16) for (x0 in 0 until w step 16)
            for (y in y0 until minOf(y0 + 16, h)) for (x in x0 until minOf(x0 + 16, w)) put(y * w + x, x * h + y)
    }

    /** A picture against the CPU's, of 255: the largest difference and the average one. */
    class Diff(val max: Int, val mean: Float) {
        /** The same picture: numbers of fewer bits may be further off at a few edges. */
        val fine get() = max <= MAX_DIFF || (mean <= 1f && max <= MAX_DIFF * 3)
        override fun toString() = "max difference $max/255, average %.2f".format(java.util.Locale.ROOT, mean)
    }

    /** The largest difference, of 255, between [device]'s picture and the CPU's: an object with
     *  sharp edges on a slope, moving a pixel a frame, [w]×[h]. */
    private fun difference(model: Model, device: Int, w: Int, h: Int): Int =
        difference(model, w, h) { Session(model, device) }.max

    private fun difference(model: Model, w: Int, h: Int, other: () -> Session): Diff {
        fun field(dx: Int) = FloatArray(w * h) { i ->
            val x = i % w - dx; val y = i / w
            22f + x * 0.02f + (if ((x - w / 2) * (x - w / 2) + (y - h / 2) * (y - h / 2) < h * h / 16) 5f else 0f) + (i * 7919 % 97) / 500f
        }
        val f = field(2); val hist = listOf(field(1), field(0)); val gray = IntArray(256) { it }
        val f2 = field(3); val hist2 = listOf(f, field(1))
        fun two(s: Session) = s.run(f, hist, w, h, 20f, 30f, gray).copyOf() + s.run(f2, hist2, w, h, 20f, 30f, gray, next = Next.ON)
        val a = Session(model, CPU).use(::two)
        val b = other().use(::two)
        val d = IntArray(a.size) { kotlin.math.abs((a[it] and 255) - (b[it] and 255)) }
        return Diff(d.max(), d.average().toFloat())
    }

    /** [WinMl]'s trial of a session made by [open]: the picture against the CPU's, its time, and
     *  that of AUTO's device ([other]) at the same size. */
    class Trial(val diff: Diff, val ms: Float, val otherMs: Float, val other: String)
    internal fun trial(model: Model, w: Int, h: Int, open: () -> Long): Trial {
        fun make() = Session(model, WinMl.FIRST, opener = open)
        val diff = difference(model, w, h, ::make)
        // at a camera's pace: a graphics card slows down between frames (RTX A1000, v8: 9 ms back
        // to back through Vulkan, 25 at the MAG160's 15 fps, where CUDA stays at 11)
        val ms = make().use { timeRuns(it, w, h, PACE_MS) }
        return Session(model, autoChoice(model)).use { Trial(diff, ms, timeRuns(it, w, h, PACE_MS), it.device) }
    }

    /** `--sr-check`: each device's picture against the CPU's, each model, two or three sizes. */
    fun check() {
        println("devices: " + gpus.joinToString { "${it.index} ${it.name} (${it.kind})" })
        for (g in gpus) for (name in MODELS.keys) for ((w, h) in listOf(160 to 120, 120 to 160, 256 to 192)) {
            if (g.index >= WinMl.FIRST && w < h) continue        // made lying down: as good, not the same picture
            val d = runCatching { model(name).getOrThrow().let { difference(it, g.index, w, h) } }
            println("%-40s %-4s %d×%d  %s".format(g.name, name, w, h, d.fold({ "max difference $it / 255" }, { "failed: ${it.message}" })))
        }
    }

    /** The model's time on [gpu] with [threads] CPU threads, ms: the second fastest of eight runs
     *  after two warm-ups (other programs only ever make it slower), a 160×120 frame with a live view's history. */
    private fun timeRuns(model: Model, gpu: Int, threads: Int = -1): Float = Session(model, gpu, threads).use { timeRuns(it, 160, 120) }
    /** Of runs at a camera's pace: the network's median and the second fastest of the CPU's share. */
    internal fun paced(net: List<Float>, cpu: List<Float>): Float = net.sorted()[net.size / 2] + cpu.sorted()[minOf(1, cpu.size - 1)]

    private fun timeRuns(s: Session, w: Int, h: Int, pause: Long = 0): Float {
        val f = FloatArray(w * h) { i -> 20f + (i * 7919 % 97) / 10f }
        val hist = benchHistory(f)
        val lut = IntArray(256) { it }
        repeat(2) { s.run(f, hist, w, h, 20f, 30f, lut, next = Next.ON) }
// at a camera's pace an idle CPU clocks down too, and its share (input, averaging, palette) takes ten
        // times as long; it speeds up again when that would make a frame late, so its share counts at full speed
        if (pause > 0) {
            val r = List(20) { Thread.sleep(pause); s.run(f, hist, w, h, 20f, 30f, lut, next = Next.ON); s.timings() }
            return paced(r.map { it[1] }, r.map { it[0] + it[2] })
        }
        val t = FloatArray(8) { s.run(f, hist, w, h, 20f, 30f, lut, next = Next.ON); s.timings().sum() }.sorted()
        return t[1]
    }

    /** Two fields before [f], a pixel on each: v8 skips the alignment of an identical one. */
    private fun benchHistory(f: FloatArray) = List(2) { k -> FloatArray(f.size) { i -> f[(i + k + 1) % f.size] } }

    /** Frames a model takes: its first Convolution's input channels when the input blob is
     *  `frames` (v6), less the shift planes of a v8 one's, else 1 — the phone's ncnnParamFrames. */
    internal fun paramFrames(param: String): Int {
        val c = paramChannels(param)
        // v8: F frames + 2(F−1) shift planes; v8c: + the denoised frame in front
        return when (paramInput(param)) {
            "frames" -> c; "aligned" -> (c + 2) / 3; "aligned_iir" -> (c + 1) / 3; "aligned_iir_state" -> (c - STATE + 1) / 3; else -> 1
        }.coerceIn(1, 8)
    }

    /** A v9 model's planes that show it the average (sr_accum.h). */
    private const val STATE = 17

    /** The input blob's name. */
    internal fun paramInput(param: String): String =
        param.lineSequence().firstOrNull { it.startsWith("Input") }?.trim()?.split(Regex("\\s+"))?.lastOrNull() ?: ""

    /** The first Convolution's input channels; 1 when unreadable. */
    internal fun paramChannels(param: String): Int {
        val conv = param.lineSequence().firstOrNull { it.startsWith("Convolution") } ?: return 1
        val kv = conv.split(Regex("\\s+")).mapNotNull { t -> t.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        val outCh = kv["0"]?.toIntOrNull()?.takeIf { it > 0 } ?: return 1
        val kw = kv["1"]?.toIntOrNull()?.takeIf { it > 0 } ?: 1
        val kh = kv["11"]?.toIntOrNull()?.takeIf { it > 0 } ?: kw
        val weights = kv["6"]?.toIntOrNull() ?: return 1
        return (weights / (outCh * kw * kh)).coerceAtLeast(1)
    }

    private external fun nativeGpus(): Array<String>
    private external fun nativeDefaultGpu(): Int
    private external fun nativeLastError(): String
    private external fun nativeInit(param: String, bin: String, gpu: Int, threads: Int): Long
    internal fun release(h: Long) = nativeRelease(h)
    private external fun nativeRelease(h: Long)
    private external fun nativeNext(h: Long, next: Int, detail: Boolean)
    private external fun nativeTimings(h: Long, out: FloatArray)
    private external fun nativeRun(h: Long, field: FloatArray, planes: Int, w: Int, hh: Int, lo: Float, hi: Float,
                                   lut: IntArray, inCh: Int, out: IntArray): Boolean
}
