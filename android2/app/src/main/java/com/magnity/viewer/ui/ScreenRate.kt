package com.magnity.viewer.ui

import android.app.Activity
import android.os.Build
import android.view.Display
import kotlin.math.abs

/**
 * The display's refresh rate for this app's window. The picture changes at most 30 times a
 * second (frame interpolation on), so at 120 Hz the panel and the UI mostly redraw what is
 * already there: the app asks for the display's 60 Hz mode while its window is shown. A
 * request — the phone's own refresh-rate setting may override it; a display without a 60 Hz
 * mode at its current resolution keeps its mode.
 */
internal object ScreenRate {
    /** Ask for 60 Hz ([sixty]) or leave the rate to the system again. Main thread. */
    fun request(activity: Activity, sixty: Boolean) {
        val d = display(activity) ?: return
        val cur = d.mode
        val mode = if (!sixty) null else d.supportedModes.firstOrNull {
            it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight &&
                abs(it.refreshRate - 60f) < 1f
        }
        val w = activity.window
        w.attributes = w.attributes.also { a ->
            a.preferredDisplayModeId = mode?.modeId ?: 0
            a.preferredRefreshRate = if (mode != null) 60f else 0f
        }
        // Android 15+: a touch would otherwise lift the rate to the panel's top for a while
        if (Build.VERSION.SDK_INT >= 35) w.setFrameRateBoostOnTouchEnabled(mode == null)
    }

    private fun display(a: Activity): Display? =
        if (Build.VERSION.SDK_INT >= 30) a.display else @Suppress("DEPRECATION") a.windowManager.defaultDisplay
}
