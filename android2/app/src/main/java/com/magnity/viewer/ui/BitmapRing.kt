package com.magnity.viewer.ui

import android.graphics.Bitmap
import java.util.Collections
import java.util.IdentityHashMap

/**
 * [n] Bitmaps used in turn for the frames on screen: at 960×1280 a new one per frame (5 MB)
 * would keep the garbage collector busy. A frame's Bitmap is its own until [n] newer ones have
 * been made — half a second at 15 fps, long after it left the screen; who needs one for longer
 * (a photo being saved) [hold]s it.
 */
internal class BitmapRing(private val n: Int) {
    private val all = ArrayDeque<Bitmap>()                      // the oldest first
    private val held = Collections.newSetFromMap(IdentityHashMap<Bitmap, Boolean>())

    /** [px] as a Bitmap. */
    @Synchronized fun next(px: IntArray, w: Int, h: Int): Bitmap {
        all.removeAll { it.width != w || it.height != h }       // another size: the collector's
        val old = if (all.size < n) null else all.firstOrNull { it !in held }
        val b = old?.also { all.remove(it) }
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
        b.setPixels(px, 0, w, 0, 0, w, h)
        all.addLast(b)
        return b
    }

    @Synchronized fun hold(b: Bitmap) { held.add(b) }
    @Synchronized fun release(b: Bitmap) {
        held.remove(b)
        while (all.size > n) all.removeFirst()                  // made while it was held
    }
}
