package com.magnity.viewer.pipeline

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The visible photo saved with a fused one: colours and the way up. */
class VisiblePhotoTest {
    private val w = 8; private val h = 6
    /** A colour of its own for every 2×2 block (chroma has half the resolution). */
    private fun rgb(x: Int, y: Int): IntArray {
        val bx = x / 2; val by = y / 2
        return intArrayOf(40 + bx * 50, 60 + by * 60, 200 - bx * 30 - by * 20)
    }

    /** The scene as a camera would send it; [ps] 1 = separate planes, 2 = interleaved. */
    private fun frame(ps: Int, pad: Int): Pair<ByteArray, Chroma> {
        val y = ByteArray(w * h); val rs = w / 2 * ps + pad
        val u = ByteArray(rs * (h / 2)); val v = ByteArray(rs * (h / 2))
        for (yy in 0 until h) for (x in 0 until w) {
            val (r, g, b) = rgb(x, yy).map { it.toDouble() }
            val l = 0.299 * r + 0.587 * g + 0.114 * b
            y[yy * w + x] = l.roundToInt().toByte()
            val k = yy / 2 * rs + x / 2 * ps
            u[k] = (128 + (b - l) / 1.772).roundToInt().toByte()
            v[k] = (128 + (r - l) / 1.402).roundToInt().toByte()
        }
        return y to Chroma(u, v, rs, ps)
    }

    private fun check(img: ArgbImage, ux: Int, uy: Int, x: Int, y: Int) {
        val p = img.px[uy * img.w + ux]
        assertEquals(0xFF, p ushr 24)
        val got = intArrayOf(p shr 16 and 0xFF, p shr 8 and 0xFF, p and 0xFF); val want = rgb(x, y)
        for (i in 0..2) assertTrue(abs(got[i] - want[i]) <= 3, "($ux,$uy): ${got.toList()} vs ${want.toList()}")
    }

    @Test fun coloursAndRotation() {
        for ((ps, pad) in listOf(1 to 0, 2 to 0, 2 to 5)) {
            val (y, c) = frame(ps, pad)
            for (rot in listOf(0, 90, 180, 270)) {
                val img = VisiblePhoto.upright(y, w, h, c, rot)
                val turned = rot % 180 != 0
                assertEquals(if (turned) h else w, img.w); assertEquals(if (turned) w else h, img.h)
                for (sy in 0 until h) for (sx in 0 until w) when (rot) {   // clockwise, as Bitmap rotation is
                    0 -> check(img, sx, sy, sx, sy)
                    90 -> check(img, h - 1 - sy, sx, sx, sy)
                    180 -> check(img, w - 1 - sx, h - 1 - sy, sx, sy)
                    else -> check(img, sy, w - 1 - sx, sx, sy)
                }
            }
        }
    }

    @Test fun greyWithoutColour() {
        val (y, _) = frame(1, 0)
        val img = VisiblePhoto.upright(y, w, h, null, 0)
        for (i in y.indices) {
            val l = y[i].toInt() and 0xFF
            assertEquals((0xFF shl 24) or (l shl 16) or (l shl 8) or l, img.px[i])
        }
    }
}
