package com.magnity.viewer.pipeline

import org.tukaani.xz.XZInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream

/** The Snapdragon NPU models in the APK (tools/qnn_prepare.py `pack`): one xz stream per
 *  network and chip, its files for every frame shape one after another — name (u16 length),
 *  size (u32), bytes. */
internal object ModelPack {
    /** `…/thermal_sr_lite_206x154_a16w8_SM8550.qnn` → the pack it is in. */
    fun packOf(asset: String) = asset.replaceFirst(Regex("_\\d+x\\d+"), "").removeSuffix(".qnn") + ".xz"

    /** Write every file of the pack [xz] into [dir]. */
    fun extract(xz: InputStream, dir: File) {
        val d = DataInputStream(XZInputStream(xz, MAX_KB))
        val buf = ByteArray(1 shl 16)
        while (true) {
            val hi = d.read()
            if (hi < 0) return                     // the end; a cut stream throws instead
            val len = (hi shl 8) or d.readUnsignedByte()
            val name = ByteArray(len).also { d.readFully(it) }.decodeToString()
            require('/' !in name && name != "..") { "bad name in the pack: $name" }
            var left = d.readInt()
            File(dir, name).outputStream().use { o ->
                while (left > 0) {
                    val k = d.read(buf, 0, minOf(left, buf.size))
                    if (k < 0) throw EOFException("pack cut short in $name")
                    o.write(buf, 0, k)
                    left -= k
                }
            }
        }
    }

    /** Decoder memory limit, KiB: the packs' 32 MB dictionary and change. */
    private const val MAX_KB = 40 * 1024
}
