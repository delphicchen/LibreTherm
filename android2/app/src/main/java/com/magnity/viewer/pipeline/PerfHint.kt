package com.magnity.viewer.pipeline

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.util.Log

/**
 * Android's performance hints (ADPF) for the thread that makes the picture: how long a frame may
 * take (the camera's frame period) and how long it did, so the phone can clock the CPU to fit
 * instead of guessing. Off by default, a Debug switch: what it saves is up to the phone maker.
 * All on the thread it is for.
 */
internal class PerfHint(ctx: Context) {
    enum class Mode { OFF, ON, SAVE }

    private val mgr = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(PerformanceHintManager::class.java) else null
    private var session: PerformanceHintManager.Session? = null
    private var made = Mode.OFF
    private var target = 0L

    /** What came of it, for the Debug page: "" while off. */
    @Volatile var state = ""; private set

    /** One frame took [workNs] of the [periodNs] between two camera frames. */
    fun frame(mode: Mode, periodNs: Long, workNs: Long) {
        if (Build.VERSION.SDK_INT < 31) { state = if (mode == Mode.OFF) "" else "needs Android 12"; return }
        if (mode != made) {
            close()
            made = mode
            if (mode != Mode.OFF && periodNs > 0) open(mode, periodNs)
            else if (mode != Mode.OFF) made = Mode.OFF            // no frame rate yet: next frame
        }
        val s = session ?: return
        if (workNs <= 0 || periodNs <= 0) return
        runCatching {
            // the measured rate wobbles: only a real change moves the target
            if (kotlin.math.abs(periodNs - target) > target / 10) { s.updateTargetWorkDuration(periodNs); target = periodNs }
            s.reportActualWorkDuration(workNs)
        }.onFailure { state = "failed: ${it.message}"; close() }
    }

    private fun open(mode: Mode, periodNs: Long) {
        if (Build.VERSION.SDK_INT < 31) return
        session = runCatching { mgr?.createHintSession(intArrayOf(Process.myTid()), periodNs) }.getOrNull()
        target = periodNs
        val s = session
        state = when {
            s == null -> "not offered by this phone"
            mode == Mode.SAVE && Build.VERSION.SDK_INT >= 35 ->
                runCatching { s.setPreferPowerEfficiency(true); "on, prefers saving power" }
                    .getOrElse { "on; saving power refused: ${it.message}" }
            mode == Mode.SAVE -> "on (preferring to save power needs Android 15)"
            else -> "on"
        }
        Log.i("MagViewer", "performance hints: $state, target %.1f ms".format(periodNs / 1e6))
    }

    fun close() {
        if (Build.VERSION.SDK_INT >= 31) runCatching { session?.close() }
        session = null
    }
}
