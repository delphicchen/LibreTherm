package com.magnity.viewer.pipeline

/** The colour planes of a YUV_420_888 camera frame (half its width and height), byte for
 *  byte as the camera laid them out. */
class Chroma(val u: ByteArray, val v: ByteArray, val rowStride: Int, val pixelStride: Int)

/** The visible camera's own picture, for the photo saved next to a fused one. */
object VisiblePhoto {

    /**
     * Frame [y] ([w]×[h], sensor orientation) turned upright by the mounting [rotation], as
     * the fused picture shows it, in colour; grey without [c]. YUV as Android's cameras
     * deliver it: BT.601, full range.
     */
    fun upright(y: ByteArray, w: Int, h: Int, c: Chroma?, rotation: Int): ArgbImage {
        val turned = rotation == 90 || rotation == 270
        val uw = if (turned) h else w
        val uh = if (turned) w else h
        val out = IntArray(uw * uh)
        for (uy in 0 until uh) {
            val row = FusionTurn.rowPart(uy, rotation, w, h)
            for (ux in 0 until uw) {
                val i = row + FusionTurn.colPart(ux, rotation, w, h)
                val l = y[i].toInt() and 0xFF
                out[uy * uw + ux] = if (c == null) argb(l, l, l) else {
                    val k = i / w / 2 * c.rowStride + i % w / 2 * c.pixelStride
                    val cb = (c.u[k].toInt() and 0xFF) - 128
                    val cr = (c.v[k].toInt() and 0xFF) - 128
                    // 16.16 fixed point: 1.402, 0.344136, 0.714136, 1.772
                    argb(l + (91881 * cr + 32768 shr 16),
                         l - (22554 * cb + 46802 * cr + 32768 shr 16),
                         l + (116130 * cb + 32768 shr 16))
                }
            }
        }
        return ArgbImage(out, uw, uh)
    }

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or
        (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)
}
