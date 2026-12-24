package com.magnity.viewer.pipeline

import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ModelPack: a file comes out of its pack as it went in, and one that is not there is said so. */
class ModelPackTest {
    private fun read(pack: ByteArray, name: String): ByteArray? =
        ByteArrayOutputStream().let { o -> if (ModelPack.extract(pack.inputStream(), name, o)) o.toByteArray() else null }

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
        for ((n, b) in files) assertContentEquals(b, read(raw.toByteArray(), n))
        assertFalse(ModelPack.extract(raw.toByteArray().inputStream(), "d", ByteArrayOutputStream()))
    }

    /** The real packs (tools/qnn_prepare.py, never in git), where this machine has them. */
    @Test
    fun readsTheRealPacks() {
        val app = File("../app/qnn")
        val models = File(app, "models").listFiles { f -> f.extension == "qnn" }.orEmpty()
        if (models.isEmpty()) return
        val t = System.nanoTime()
        for (m in models) {
            val pack = File(app, "assets/" + ModelPack.packOf("npu/qnn/${m.name}"))
            assertTrue(pack.isFile, "$pack")
            assertContentEquals(m.readBytes(), read(pack.readBytes(), m.name), m.name)
        }
        println("ModelPack: ${models.size} models read back, %.0f ms each".format((System.nanoTime() - t) / 1e6 / models.size))
    }
}
