package com.magnity.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** SrOnnx.onnx takes every bundled model whole, in both forms (it checks the weights' length
 *  itself). LIBRETHERM_ONNX_OUT=<folder> keeps the files, for onnx's own checker. */
class WinMlOnnxTest {
    @Test fun modelsConvert() {
        val out = System.getenv("LIBRETHERM_ONNX_OUT")?.let(::File)
        for (m in ThermalSr.MODELS.values.map { "models/v9/$it" }) for (form in 0 until 3) {
            val bin = File("$m.bin").readBytes()
            val f = SrOnnx.onnx(File("$m.param").readText(), bin, 160, 120, form)
            assertTrue(f.size > bin.size)            // half floats written as floats
            out?.let { File(it, m.replace('/', '_') + "_$form.onnx").writeBytes(f) }
        }
    }
}
