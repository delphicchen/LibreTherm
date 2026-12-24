package com.magnity.desktop

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Intel GPUs and NPUs for Thermal SR through OpenVINO (native/sr/ov_net.h): the same models as
 * ncnn runs, several times faster there (UHD 620, 160×120: v6 lite 45 → 9 ms). Its libraries are
 * files of the package ([dir]), not of the jar; without them, or without an Intel device,
 * [devices] is empty and ncnn does everything.
 */
object OpenVino {
    /** [ThermalSr.Gpu.index] of the first OpenVINO device; Vulkan's are below. */
    const val FIRST = 100

    class Device(val id: String, val name: String) {
        /** OpenVINO's names end in (iGPU) or (dGPU). */
        val kind = if (id.startsWith("NPU")) "npu" else if ("dGPU" in name) "discrete" else "integrated"
    }

    /** The package's openvino folder: Linux's app resources, beside the jars on Windows, or
     *  LIBRETHERM_OPENVINO (`off`: do without). */
    private val dir: File? by lazy {
        val e = System.getenv("LIBRETHERM_OPENVINO")
        if (e != null) return@lazy File(e).takeIf { it.isDirectory }
        val jars = runCatching { File(OpenVino::class.java.protectionDomain.codeSource.location.toURI()).parentFile }.getOrNull()
        listOfNotNull(System.getProperty("compose.application.resources.dir")?.let { File(it, "openvino") },
                      jars?.let { File(it, "openvino") }).firstOrNull { it.isDirectory }
    }

    /** To be called before anything of Skia's (ltsr_jni.cpp says why); without it, on Linux,
     *  [devices] stays empty. */
    fun prepare() {
        if (!NativeFiles.windows && dir != null && ThermalSr.loaded.isSuccess)
            prepared = runCatching { nativePrepare() }.isSuccess
    }
    private var prepared = NativeFiles.windows

    /** Why there is none, for the console. */
    var note: String? = null; private set

    /** OpenVINO's GPU plugin lists any OpenCL GPU, an AMD one too ("gfx1150 (iGPU)"), whose
     *  driver then crashes the process: only Intel's are taken. An NPU here is always Intel's. */
    internal fun intel(id: String, name: String) = id.startsWith("NPU") || name.contains("Intel", ignoreCase = true)

    /** Found once; needs [ThermalSr.loaded]. */
    val devices: List<Device> by lazy {
        val d = dir?.takeIf { prepared } ?: return@lazy emptyList()
        runCatching {
            val files = d.listFiles().orEmpty().map { it.name }
            fun lib(name: String) = files.firstOrNull { f ->
                if (NativeFiles.windows) f.equals("$name.dll", true) else f == "lib$name.so" || f.startsWith("lib$name.so.") }
            // dependencies first; OpenVINO is built with MSVC, whose runtime comes with the JRE
            val crt = if (!NativeFiles.windows) emptyList() else listOf("vcruntime140", "vcruntime140_1", "msvcp140")
                .map { File(System.getProperty("java.home"), "bin/$it.dll") }.filter { it.isFile }
            val own = listOf("hwloc", "tbb", "tbb12", "openvino", "openvino_c").mapNotNull { lib(it)?.let { n -> File(d, n) } }
            nativeOpen((crt + own).map { it.absolutePath }.toTypedArray())?.let { error(it) }
            nativeDevices().map { s -> s.split('\t').let { Device(it[0], it.getOrElse(1) { _ -> it[0] }) } }
                .filter { intel(it.id, it.name) }
        }.getOrElse { note = it.message; System.err.println("OpenVINO: ${it.message}"); emptyList() }
    }

    /** A session of [model] for [w]×[h] on [device] (ThermalSr.nativeRun runs it). */
    fun open(model: ThermalSr.Model, device: Device, w: Int, h: Int): Long {
        val g = graph(model.param.readText(), model.bin.readBytes(), w, h)
        val cache = File(NativeFiles.cacheHome, "LibreTherm/openvino").apply { mkdirs() }
        return nativeInit(g.xml, g.weights, device.id, cache.path, w, h, if (model.iirLead) 2 else if (model.aligned) 1 else 0)
    }

    class Graph(val xml: String, val weights: ByteArray)

    /**
     * The ncnn model [param] / [bin] as an OpenVINO graph for a [w]×[h] picture, its constants
     * read where they are in [bin]. The models are all one shape: 3×3 convolutions with PReLU,
     * then a pixel shuffle ×4 added to the first channel enlarged ×4 (nearest), clamped to 0..1.
     * That channel is added to all 16 before the shuffle, which is the same sum.
     */
    internal fun graph(param: String, bin: ByteArray, w: Int, h: Int): Graph {
        val b = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
        // behind the weights (i64): Slice's start, stop, step and axis, then Tile's repeats
        val tail = (bin.size + 7) / 8 * 8
        val weights = bin.copyOf(tail + 64)
        ByteBuffer.wrap(weights).order(ByteOrder.LITTLE_ENDIAN).apply {
            position(tail); for (v in longArrayOf(0, 1, 1, 1, 1, 16, 1, 1)) putLong(v)
        }

        val layers = StringBuilder(); val edges = StringBuilder(); var id = 0
        val outPort = HashMap<Int, Int>()      // each layer's output port number
        fun dims(d: List<Int>) = d.joinToString("") { "<dim>$it</dim>" }
        /** One operation; [ins]: the layers it takes. Returns its own number. */
        fun op(type: String, set: String, data: String, ins: List<Pair<Int, List<Int>>>, out: List<Int>?, prec: String = "FP32"): Int {
            val n = id++
            layers.append("""<layer id="$n" name="${type.lowercase()}_$n" type="$type" version="$set">""")
            if (data.isNotEmpty()) layers.append("<data $data/>")
            if (ins.isNotEmpty()) layers.append("<input>")
            ins.forEachIndexed { i, (from, d) ->
                layers.append("""<port id="$i">${dims(d)}</port>""")
                edges.append("""<edge from-layer="$from" from-port="${outPort.getValue(from)}" to-layer="$n" to-port="$i"/>""")
            }
            if (ins.isNotEmpty()) layers.append("</input>")
            if (out != null) layers.append("""<output><port id="${ins.size}" precision="$prec">${dims(out)}</port></output>""")
            layers.append("</layer>")
            outPort[n] = ins.size
            return n
        }
        fun const(type: String, prec: String, shape: List<Int>, at: Int, bytes: Int) =
            op("Const", "opset1", """element_type="$type" shape="${shape.joinToString(",")}" offset="$at" size="$bytes"""", emptyList(), shape, prec)
        fun floats(shape: List<Int>): Int = const("f32", "FP32", shape, b.position(), shape.reduce(Int::times) * 4)
            .also { b.position(b.position() + shape.reduce(Int::times) * 4) }

        val lines = param.lineSequence().map { it.trim().split(Regex("\\s+")) }.filter { it.size > 4 }.toList()
        var ch = ThermalSr.paramChannels(param)
        val input = op("Parameter", "opset1", """shape="1,$ch,$h,$w" element_type="f32"""", emptyList(), listOf(1, ch, h, w))
        val inShape = listOf(1, ch, h, w)
        var x = input
        for (l in lines) {
            val kv = l.mapNotNull { t -> t.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            when (l[0]) {
                "Convolution" -> {
                    val o = kv.getValue("0").toInt(); val k = kv.getValue("1").toInt(); val pad = kv["4"]?.toInt() ?: 0
                    val n = kv.getValue("6").toInt()
                    require(n == o * ch * k * k && kv["5"] == "1") { "unknown convolution ${l[1]}" }
                    val shape = listOf(o, ch, k, k)
                    // ncnn: a tag, then the weights (half floats, padded to 4 bytes, or floats)
                    val tag = b.getInt()
                    val wt = when (tag) {
                        0x01306B47 -> {
                            val c = const("f16", "FP16", shape, b.position(), n * 2)
                            b.position(b.position() + (n * 2 + 3) / 4 * 4)
                            op("Convert", "opset1", """destination_type="f32"""", listOf(c to shape), shape)
                        }
                        0 -> floats(shape)
                        else -> error("unknown weights in ${l[1]}")
                    }
                    val c = op("Convolution", "opset1",
                        """strides="1,1" dilations="1,1" pads_begin="$pad,$pad" pads_end="$pad,$pad" auto_pad="explicit"""",
                        listOf(x to listOf(1, ch, h, w), wt to shape), listOf(1, o, h, w))
                    ch = o
                    val bias = floats(listOf(1, o, 1, 1))
                    x = op("Add", "opset1", """auto_broadcast="numpy"""",
                           listOf(c to listOf(1, o, h, w), bias to listOf(1, o, 1, 1)), listOf(1, o, h, w))
                }
                "PReLU" -> {
                    require(kv["0"] == "$ch") { "unknown PReLU ${l[1]}" }
                    val s = floats(listOf(ch))
                    x = op("PReLU", "opset1", "", listOf(x to listOf(1, ch, h, w), s to listOf(ch)), listOf(1, ch, h, w))
                }
                "Input", "Split", "PixelShuffle", "Crop", "Interp", "BinaryOp", "Clip" -> Unit   // the fixed end, below
                else -> error("unknown layer ${l[0]}")
            }
        }
        require(ch == 16 && b.position() == bin.size) { "unknown model" }
        val part = List(4) { const("i64", "I64", listOf(1), tail + 8 * it, 8) to listOf(1) }
        val one = listOf(1, 1, h, w)
        val first = op("Slice", "opset8", "", listOf(input to inShape) + part, one)
        // written out as 16 channels: left to the Add to spread, the GPU plugin runs the last
        // convolution with its slow reference kernel (UHD 620: 17 ms of 24)
        val all = listOf(1, 16, h, w)
        val times = const("i64", "I64", listOf(4), tail + 32, 32)
        val spread = op("Tile", "opset1", "", listOf(first to one, times to listOf(4)), all)
        x = op("Add", "opset1", """auto_broadcast="numpy"""", listOf(x to all, spread to all), all)
        val big = listOf(1, 1, h * 4, w * 4)
        x = op("DepthToSpace", "opset1", """mode="depth_first" block_size="4"""", listOf(x to listOf(1, 16, h, w)), big)
        x = op("Clamp", "opset1", """min="0" max="1"""", listOf(x to big), big)
        op("Result", "opset1", "", listOf(x to big), null)
        return Graph("""<?xml version="1.0"?><net name="thermal_sr" version="11"><layers>$layers</layers><edges>$edges</edges></net>""", weights)
    }

    private external fun nativePrepare()
    private external fun nativeOpen(files: Array<String>): String?
    private external fun nativeDevices(): Array<String>
    private external fun nativeInit(xml: String, weights: ByteArray, device: String, cache: String, w: Int, h: Int, mode: Int): Long
}
