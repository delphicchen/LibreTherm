package com.magnity.desktop

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SetupTest {
    private val model = File("src/main/resources/sr/thermal_light_a16w8.onnx").readBytes()

    /** An idle CPU clocks down between a camera's frames: that must not make a model look too slow for it. */
    @Test fun anIdleProcessorsSlowRunsDoNotCount() {
        val net = List(20) { if (it % 5 == 0) 14f else 10f }; val cpu = List(20) { if (it < 3) 2f else 20f }
        assertEquals(12f, ThermalSr.paced(net, cpu))
        assertEquals(5f, ThermalSr.paced(listOf(4f), listOf(1f)))
    }

    @Test fun theLastFiveLogsAreKept() {
        val d = Files.createTempDirectory("lt-setup").toFile(); val log = File(d, "setup.log")
        for (i in 1..7) WinMl.newLog(log).writeText("$i")
        assertEquals(listOf("7", "6", "5", "4", "3"), listOf("setup.log") .plus((1..4).map { "setup.$it.log" }).map { File(d, it).readText() })
        assertEquals(5, d.list()!!.size)
    }

    @Test fun aQuantisedModelTakesItsSizeAndEnds() {
        val (sx, sy) = SrOnnx.steps(model)
        assertTrue(sx > 0 && sy > 0)
        val plain = SrOnnx.ops(model)
        assertEquals(plain, SrOnnx.ops(SrOnnx.int8(model, 256, 192, SrOnnx.INT8)))
        val ends = SrOnnx.ops(SrOnnx.int8(model, 256, 192, SrOnnx.INT8_ENDS))
        assertEquals(plain.getValue("QuantizeLinear") + 1, ends["QuantizeLinear"])
        assertEquals(plain.getValue("DequantizeLinear") + 1, ends["DequantizeLinear"])
        System.getenv("LIBRETHERM_ONNX_OUT")?.let(::File)?.let { o ->
            for (f in listOf(SrOnnx.INT8, SrOnnx.INT8_ENDS)) File(o, "light_int8_$f.onnx").writeBytes(SrOnnx.int8(model, 160, 120, f))
        }
    }

    @Test fun aFloatModelBeforeItDoesNotKeepTheInt8OneOut() {
        val all = listOf(SrOnnx.INT8, SrOnnx.INT8_ENDS, SrOnnx.MAX, SrOnnx.RELUS)
        assertEquals(listOf(SrOnnx.INT8, SrOnnx.INT8_ENDS, SrOnnx.RELUS), SrOnnx.toTry(all, SrOnnx.RELUS))
        assertEquals(all, SrOnnx.toTry(all, null))
        assertEquals(listOf(SrOnnx.MAX), SrOnnx.toTry(listOf(SrOnnx.MAX, SrOnnx.RELUS), SrOnnx.MAX))
        assertEquals(listOf(SrOnnx.PRELU), SrOnnx.toTry(listOf(SrOnnx.PRELU), SrOnnx.MAX))
    }

    @Test fun maxNeedsNoReluAndNoLargerSlope() {
        val m = "models/v9/thermal_light"
        val ops = SrOnnx.ops(SrOnnx.onnx(File("$m.param").readText(), File("$m.bin").readBytes(), 160, 120, SrOnnx.MAX))
        assertFalse("Relu" in ops || "PRelu" in ops); assertEquals(ops["Mul"], ops["Max"])
    }

    @Test fun turningTwiceIsTheSamePicture() {
        val w = 37; val h = 21; val a = IntArray(w * h) { it }; val b = IntArray(a.size); val c = IntArray(a.size)
        ThermalSr.turn(w, h) { f, t -> b[t] = a[f] }
        assertEquals(a[5 * w + 30], b[30 * h + 5])
        ThermalSr.turn(h, w) { f, t -> c[t] = b[f] }
        assertTrue(a.contentEquals(c))
    }

    @Test fun aFewEdgesOffAreFineAWrongPictureIsNot() {
        assertTrue(ThermalSr.Diff(16, 3f).fine); assertTrue(ThermalSr.Diff(30, 0.7f).fine)
        assertFalse(ThermalSr.Diff(30, 2f).fine); assertFalse(ThermalSr.Diff(120, 0.5f).fine)
    }
}
