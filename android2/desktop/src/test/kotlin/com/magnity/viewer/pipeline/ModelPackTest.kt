package com.magnity.viewer.pipeline

import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** ModelPack: the files come out of a pack as they went in, and a cut one is refused. */
class ModelPackTest {
    private fun <T> unpack(pack: ByteArray, check: (File) -> T): T {
        val dir = createTempDirectory("pack").toFile()
        return try { ModelPack.extract(pack.inputStream(), dir); check(dir) } finally { dir.deleteRecursively() }
    }

    @Test
    fun namesThePack() {
        assertEquals("npu/qnn/thermal_sr_lite_a16w8_SM8550.xz", ModelPack.packOf("npu/qnn/thermal_sr_lite_320x240_a16w8_SM8550.qnn"))
        assertEquals("npu/qnn/thermal_sr_fp32_SM8850.xz", ModelPack.packOf("npu/qnn/thermal_sr_160x120_fp32_SM8850.qnn"))
        assertEquals("npu/qnn/align_fp32_SM8650.xz", ModelPack.packOf("npu/qnn/align_30x40_fp32_SM8650.qnn"))
    }

    @Test
    fun givesBackEachFile() {
        val files = mapOf("a_1x2_x" to ByteArray(200_000) { (it * 7).toByte() }, "b_3x4_x" to ByteArray(0), "c_5x6_x" to ByteArray(70_001) { 3 })
        val raw = ByteArrayOutputStream()
        DataOutputStream(XZOutputStream(raw, LZMA2Options())).use { o ->
            for ((n, b) in files) { o.writeShort(n.length); o.writeBytes(n); o.writeInt(b.size); o.write(b) }
        }
        unpack(raw.toByteArray()) { d ->
            assertEquals(files.keys, d.list()!!.toSet())
            for ((n, b) in files) assertContentEquals(b, File(d, n).readBytes())
        }
        assertFailsWith<IOException> { unpack(raw.toByteArray().copyOf(raw.size() / 2)) {} }
    }

    /** The real packs (tools/qnn_prepare.py, never in git), where this machine has them. */
    @Test
    fun readsTheRealPacks() {
        val app = File("../app/qnn")
        val models = File(app, "models").listFiles { f -> f.extension == "qnn" }.orEmpty()
        if (models.isEmpty()) return
        for ((pack, ms) in models.groupBy { ModelPack.packOf("npu/qnn/${it.name}") }) {
            unpack(File(app, "assets/$pack").readBytes()) { d ->
                assertEquals(ms.map { it.name }.toSet(), d.list()!!.toSet(), pack)
                for (m in ms) assertContentEquals(m.readBytes(), File(d, m.name).readBytes(), m.name)
            }
        }
    }
}
