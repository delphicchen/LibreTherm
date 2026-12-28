package com.magnity.viewer.usb

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File

/**
 * Why the app last died, for the X3 test's report (issue #99: it crashed, and a tester has no
 * logcat). Kotlin errors: the stack, kept in a file. Native ones: the names in the system's own
 * crash record. Nothing leaves the phone but by Copy report.
 */
internal object X3Crash {
    private const val FILE = "x3_crash.txt"
    private const val DAY_MS = 86_400_000L
    private var installed = false

    @Synchronized fun watch(context: Context) {
        if (installed) return
        installed = true
        val f = File(context.filesDir, FILE)
        val next = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { f.writeText("in ${t.name}: " + e.stackTraceToString().lineSequence().take(24).joinToString("\n")) }
            next?.uncaughtException(t, e)
        }
    }

    /** The last crash of the past day, "" when there was none. */
    fun last(context: Context): String = runCatching {
        val sb = StringBuilder()
        if (Build.VERSION.SDK_INT >= 30) {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.getHistoricalProcessExitReasons(null, 0, 8)
                .filter { System.currentTimeMillis() - it.timestamp < DAY_MS }
                .firstOrNull { it.reason == ApplicationExitInfo.REASON_CRASH || it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                               it.reason == ApplicationExitInfo.REASON_ANR || it.reason == ApplicationExitInfo.REASON_LOW_MEMORY }
                ?.let { x ->
                    sb.append("last crash: reason ${x.reason}, ${x.description.orEmpty().take(120)}, " +
                              "${(System.currentTimeMillis() - x.timestamp) / 60_000} min ago\n")
                    if (x.reason == ApplicationExitInfo.REASON_CRASH_NATIVE && Build.VERSION.SDK_INT >= 31)
                        x.traceInputStream?.use { s -> names(s.readBytes()).forEach { sb.append("  $it\n") } }
                }
        }
        val f = File(context.filesDir, FILE)
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < DAY_MS) sb.append("last error ").append(f.readText().take(2400)).append('\n')
        sb.toString()
    }.getOrDefault("")

    /** Library and signal names out of the binary crash record, paths cut off, in its order. */
    internal fun names(b: ByteArray): List<String> =
        Regex("[ -~]{5,}").findAll(String(b, Charsets.ISO_8859_1)).map { it.value }
            .filter { ".so" in it || it.startsWith("SIG") || it.startsWith("_Z") || it.startsWith("Java_") }
            .map { it.substringAfterLast('/').take(90) }.distinct().take(40).toList()
}
