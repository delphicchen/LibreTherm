package com.magnity.viewer.pipeline

import org.tukaani.xz.XZInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/** The Snapdragon NPU models in the APK (tools/qnn_prepare.py `pack`): one xz stream per
 *  network and chip, its files for every frame shape one after another — name (u16 length),
 *  size (u32), bytes. */
internal object ModelPack {
    /** `…/thermal_sr_lite_206x154_a16w8_SM8550.qnn` → the pack it is in. */
    fun packOf(asset: String) = asset.replaceFirst(Regex("_\\d+x\\d+"), "").removeSuffix(".qnn") + ".xz"

    /** Copy the file [name] of the pack [xz] to [out]; false when it is not in there. */
    fun extract(xz: InputStream, name: String, out: OutputStream): Boolean {
        val d = DataInputStream(XZInputStream(xz, MAX_KB))
        val buf = ByteArray(1 shl 16)
        while (true) {
            val len = try { d.readUnsignedShort() } catch (_: EOFException) { return false }
            val n = ByteArray(len).also { d.readFully(it) }.decodeToString()
            var left = d.readInt()
            while (left > 0) {
                val k = d.read(buf, 0, minOf(left, buf.size))
                if (k < 0) throw EOFException("pack cut short in $n")
                if (n == name) out.write(buf, 0, k)
                left -= k
            }
            if (n == name) return true
        }
    }

    /** Decoder memory limit, KiB: the packs' 32 MB dictionary and change. */
    private const val MAX_KB = 40 * 1024
}
