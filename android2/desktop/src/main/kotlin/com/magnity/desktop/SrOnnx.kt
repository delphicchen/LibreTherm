package com.magnity.desktop

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The Thermal SR models as ONNX files for one picture size, for [WinMl]'s engines: made from the
 * ncnn files ([onnx]), or a quantised one of the package given its size ([int8]). `x`
 * (1, channels, h, w) → `y` (1, 16, h, w), the convolutions and their activations. The rest — the
 * first channel added, the ×4 shuffle, the clamp — is the native side's (wml_net.h).
 */
internal object SrOnnx {
    /** The float model's PReLU as itself, */
    const val PRELU = 0
    /** as two ReLUs, */
    const val RELUS = 1
    /** or as max(x, slope · x): two operations in place of five. */
    const val MAX = 2
    /** int16 activations and int8 weights: a scale for each channel of the weights, */
    const val INT8 = 3
    /** or one for a layer's; */
    const val INT8_TENSOR = 4
    /** and these two with float ends, which an engine may leave to the CPU. */
    const val INT8_ENDS = 5
    const val INT8_TENSOR_ENDS = 6
    val NAMES = listOf("float, PRelu", "float, two Relu", "float, Max", "int8", "int8 per tensor", "int8, float ends", "int8 per tensor, float ends")

    fun perTensor(form: Int) = form == INT8_TENSOR || form == INT8_TENSOR_ENDS
    fun floatEnds(form: Int) = form == INT8_ENDS || form == INT8_TENSOR_ENDS

    /** Of the forms [all] of a model, those to try: every int8 one it has, but of the float ones
     *  only that [settled] by another model, which the engine is known to run. */
    fun toTry(all: List<Int>, settled: Int?) = if (settled in all) all.filter { it >= INT8 || it == settled } else all

    /** Protocol-buffer writer, as much as ONNX needs. */
    private class Pb {
        val o = ByteArrayOutputStream()
        fun varint(v: Long) { var x = v; while (x and 0x7f.inv() != 0L) { o.write((x.toInt() and 0x7f) or 0x80); x = x ushr 7 }; o.write(x.toInt()) }
        fun int(field: Int, v: Long) = apply { varint((field shl 3).toLong()); varint(v) }
        fun bytes(field: Int, b: ByteArray) = apply { varint(((field shl 3) or 2).toLong()); varint(b.size.toLong()); o.write(b) }
        fun str(field: Int, s: String) = bytes(field, s.toByteArray())
        fun msg(field: Int, m: Pb) = bytes(field, m.o.toByteArray())
    }

    /** A message's fields: number, and its bytes; numbers and fixed ones as [raw] alone. */
    private class Field(val no: Int, val raw: ByteArray, val body: ByteArray?)
    private fun fields(b: ByteArray): List<Field> {
        val r = ArrayList<Field>(); var p = 0
        fun varint(): Long { var v = 0L; var s = 0; while (true) { val c = b[p++].toInt(); v = v or ((c and 0x7f).toLong() shl s); if (c >= 0) return v; s += 7 } }
        while (p < b.size) {
            val at = p; val tag = varint().toInt(); var body: ByteArray? = null
            when (tag and 7) {
                0 -> varint()
                1 -> p += 8
                2 -> { val n = varint().toInt(); body = b.copyOfRange(p, p + n); p += n }
                5 -> p += 4
                else -> error("not a protocol buffer")
            }
            r += Field(tag ushr 3, b.copyOfRange(at, p), body)
        }
        return r
    }
    private const val GRAPH = 7
    private const val FLOAT = 1
    private const val INT16 = 5

    /** A graph's input or output. */
    private fun value(name: String, type: Int, c: Int, w: Int, h: Int) = Pb().apply {
        val shape = Pb().apply { for (d in listOf(1, c, h, w)) msg(1, Pb().apply { int(1, d.toLong()) }) }
        str(1, name); msg(2, Pb().msg(1, Pb().int(1, type.toLong()).msg(2, shape)))
    }

    /** The ncnn model [param] / [bin] for a [w]×[h] picture, in one of the float forms. */
    fun onnx(param: String, bin: ByteArray, w: Int, h: Int, form: Int): ByteArray {
        val b = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)
        class Init(val name: String, val shape: List<Int>, val v: FloatArray)
        val nodes = ArrayList<Pb>(); val inits = ArrayList<Init>()
        fun floats(name: String, shape: List<Int>, half: Boolean): Init {
            val n = shape.reduce(Int::times)
            val v = FloatArray(n) { if (half) java.lang.Float.float16ToFloat(b.getShort()) else b.getFloat() }
            if (half && n % 2 == 1) b.getShort()
            return Init(name, shape, v).also { inits += it }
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
        var weights: Init? = null; var biases: Init? = null
        var undo: FloatArray? = null             // what the next layer multiplies its inputs' weights by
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
                    undo?.let { u -> for (j in wt.v.indices) wt.v[j] *= u[j / (k * k) % ch] }
                    undo = null; weights = wt; biases = bias
                    val out = if (at == last) "y" else "c$i"
                    node("Conv", listOf(x, wt.name, bias.name), out, mapOf("kernel_shape" to listOf(k, k), "pads" to List(4) { pad }))
                    ch = o; x = out; i++
                }
                "PReLU" -> {
                    require(kv["0"] == "$ch" && at < last) { "unknown PReLU ${l[1]}" }
                    val s = floats("s$i", listOf(ch, 1, 1), false)
                    val out = "p$i"
                    when (form) {
                        PRELU -> node("PRelu", listOf(x, s.name), out)
                        MAX -> {
                            // for slopes up to 1; a larger one's channel is negated, which makes it
                            // 1 / slope, and the next layer takes −slope times the result
                            val u = FloatArray(ch) { 1f }
                            for (c in 0 until ch) if (s.v[c] > 1f) {
                                val wt = weights!!.v; val n = wt.size / ch
                                for (j in c * n until (c + 1) * n) wt[j] = -wt[j]
                                biases!!.v[c] = -biases!!.v[c]
                                u[c] = -s.v[c]; s.v[c] = 1f / s.v[c]
                            }
                            undo = u
                            node("Mul", listOf(x, s.name), "${out}m"); node("Max", listOf(x, "${out}m"), out)
                        }
                        else -> {                // max(x, 0) − slope · max(−x, 0)
                            node("Relu", listOf(x), "${out}p"); node("Neg", listOf(x), "${out}n"); node("Relu", listOf("${out}n"), "${out}m")
                            node("Mul", listOf("${out}m", s.name), "${out}s"); node("Sub", listOf("${out}p", "${out}s"), out)
                        }
                    }
                    x = out
                }
                "Input", "Split", "PixelShuffle", "Crop", "Interp", "BinaryOp", "Clip" -> Unit   // the fixed end: native
                else -> error("unknown layer ${l[0]}")
            }
        }
        require(ch == 16 && b.position() == bin.size) { "unknown model" }
        val graph = Pb()
        nodes.forEach { graph.msg(1, it) }
        graph.str(2, "thermal_sr")
        for (t in inits) {
            val raw = ByteBuffer.allocate(t.v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            t.v.forEach(raw::putFloat)
            graph.msg(5, Pb().apply { t.shape.forEach { int(1, it.toLong()) }; int(2, 1); str(8, t.name); bytes(9, raw.array()) })
        }
        graph.msg(11, value("x", FLOAT, chIn, w, h)); graph.msg(12, value("y", FLOAT, 16, w, h))
        return Pb().int(1, 8).str(2, "LibreTherm").msg(GRAPH, graph).msg(8, Pb().str(1, "").int(2, 17)).o.toByteArray()
    }

    /** A quantised [model] of the package (`xq` → `yq`, int16) for a [w]×[h] picture, as it is or,
     *  by its [form], with float ends. */
    fun int8(model: ByteArray, w: Int, h: Int, form: Int): ByteArray {
        val (sx, sy) = steps(model)
        val out = Pb()
        for (f in fields(model)) if (f.no != GRAPH) out.o.write(f.raw) else {
            val g = Pb(); val body = fields(f.body!!)
            val ch = channels(body.first { it.no == 11 }.body!!)
            val ends = floatEnds(form)
            fun edge(op: String, from: String, step: String, to: String) = Pb().str(1, from).str(1, step).str(1, "end_z").str(2, to)
                .str(3, "end_$to").str(4, op).str(7, "com.microsoft")
            if (ends) g.msg(1, edge("QuantizeLinear", "x", "end_x", "xq"))
            for (n in body) if (n.no != 11 && n.no != 12) g.o.write(n.raw)
            if (ends) {
                g.msg(1, edge("DequantizeLinear", "yq", "end_y", "y"))
                fun step(name: String, v: Float) = Pb().int(2, FLOAT.toLong()).str(8, name).bytes(9, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array())
                g.msg(5, step("end_x", sx)); g.msg(5, step("end_y", sy))
                g.msg(5, Pb().int(2, INT16.toLong()).str(8, "end_z").bytes(9, ByteArray(2)))
            }
            g.msg(11, if (ends) value("x", FLOAT, ch, w, h) else value("xq", INT16, ch, w, h))
            g.msg(12, if (ends) value("y", FLOAT, 16, w, h) else value("yq", INT16, 16, w, h))
            out.msg(GRAPH, g)
        }
        return out.o.toByteArray()
    }

    /** The channels in a graph input's shape. */
    private fun channels(input: ByteArray): Int {
        fun in1(b: ByteArray, no: Int) = fields(b).first { it.no == no }.body!!
        val dims = fields(in1(in1(in1(input, 2), 1), 2)).filter { it.no == 1 }
        return dims[1].body!![1].toInt()         // dim_value, below 128
    }

    /** What one step of a quantised model's input and output is worth. */
    fun steps(model: ByteArray): Pair<Float, Float> {
        val p = fields(model).filter { it.no == 14 }.associate { m ->
            fields(m.body!!).let { f -> String(f.first { it.no == 1 }.body!!) to String(f.first { it.no == 2 }.body!!) }
        }
        return p.getValue("x_scale").toFloat() to p.getValue("y_scale").toFloat()
    }

    /** The kinds of operation in a file's graph, and how many of each. */
    fun ops(model: ByteArray): Map<String, Int> =
        fields(fields(model).first { it.no == GRAPH }.body!!).filter { it.no == 1 }
            .map { n -> String(fields(n.body!!).first { it.no == 4 }.body!!) }.groupingBy { it }.eachCount()
}
