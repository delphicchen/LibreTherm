package com.magnity.desktop

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The phone's models. */
internal const val APK = "../app/src/main/assets"

/** OpenVino.graph on the app's own models: every constant inside the weights, every edge between
 *  ports of the same shape. (What it computes: `--sr-check`, which needs an Intel device.) */
class OpenVinoGraphTest {
    private fun Element.all(tag: String) = getElementsByTagName(tag).let { l -> List(l.length) { l.item(it) as Element } }

    @Test fun graphsAreWhole() {
        for (m in listOf("models/v8c/thermal_160x120_fp16", "models/v8c/thermal_256x192_fp16", "$APK/model-medium/thermal_160x120_fp16",
                         "$APK/model-lite/thermal_160x120_fp16")) for ((w, h) in listOf(160 to 120, 192 to 256)) {
            val bin = File("$m.bin").readBytes()
            val g = OpenVino.graph(File("$m.param").readText(), bin, w, h)
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(g.xml.byteInputStream()).documentElement
            val out = HashMap<String, String>(); val into = HashMap<String, String>()
            for (l in doc.all("layer")) {
                fun ports(side: String) = l.all(side).flatMap { it.all("port") }.map { p ->
                    "${l.getAttribute("id")}:${p.getAttribute("id")}" to p.all("dim").joinToString("x") { it.textContent } }
                out += ports("output"); into += ports("input")
                if (l.getAttribute("type") == "Const") l.all("data")[0].let { d ->
                    val size = d.getAttribute("size").toInt()
                    val bytes = when (d.getAttribute("element_type")) { "f16" -> 2; "f32" -> 4; else -> 8 }
                    assertEquals(d.getAttribute("shape").split(',').fold(bytes) { a, s -> a * s.toInt() }, size)
                    assertTrue(d.getAttribute("offset").toInt() + size <= g.weights.size)
                }
            }
            val edges = doc.all("edge")
            assertEquals(into.size, edges.size)
            for (e in edges) assertEquals(
                into.getValue(e.getAttribute("to-layer") + ":" + e.getAttribute("to-port")),
                out.getValue(e.getAttribute("from-layer") + ":" + e.getAttribute("from-port")))
            assertTrue("1x1x${h * 4}x${w * 4}" in out.values)
        }
    }
}
