package com.magnity.viewer.ui

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import com.magnity.viewer.pipeline.NpuClock
import java.io.File

/**
 * CPU and GPU load for the Debug overlay, sampled at most once a second.
 *
 * CPU: this app's own share of all cores, from `/proc/self/stat` — Android keeps the
 * system-wide `/proc/stat` from apps. GPU: Android has no API for it; the first vendor
 * counter that turns out readable (Adreno kgsl, MediaTek GED, Mali), probed once, else
 * "n/a" — many phones' SELinux policy keeps them from apps.
 *
 * NPU: no counter either; the time this app's NPU models spend running ([NpuClock]) over
 * the second. Heat: the battery's temperature (the sticky battery broadcast) and Android's
 * thermal headroom (1.0 = the phone starts throttling; Android 11+) and status. Draw: what
 * the whole phone takes from the battery while unplugged (the fuel gauge's current, which
 * apps may read where adb may not) — for before / after power tests from logcat.
 */
class SystemLoad(private val ctx: Context) {
    private class GpuNode(val name: String, val path: String, val parse: (String) -> Int?)

    /** One second's figures; null where the phone does not tell. */
    class Load(
        /** This app's share of all [cores], %. */
        val cpuPct: Float?,
        val cores: Int,
        val gpuPct: Int?,
        val gpuName: String?,
        /** This app's NPU models' running time over the second, %. */
        val npuPct: Float?,
        val refreshHz: Float,
        val batteryC: Float?,
        /** The whole phone's draw from the battery; null while plugged in ([plugged]) or
         *  unreadable. [drawW] also needs the battery's voltage. */
        val drawA: Float?,
        val drawW: Float?,
        val plugged: Boolean,
        val headroom: Float?,
        val thermal: String?,
    )

    private val cores = Runtime.getRuntime().availableProcessors()
    private val tickHz = runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }.getOrDefault(100L)
        .coerceAtLeast(1L)
    private val gpuNodes = listOf(
        GpuNode("Adreno", "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage", ::firstInt),
        GpuNode("Adreno", "/sys/class/kgsl/kgsl-3d0/gpubusy") { s ->   // "busy total"
            val v = s.trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
            if (v.size >= 2 && v[1] > 0) (100 * v[0] / v[1]).toInt() else null
        },
        GpuNode("GED", "/sys/kernel/ged/hal/gpu_utilization", ::firstInt),  // MediaTek
        GpuNode("Mali", "/sys/kernel/gpu/gpu_busy", ::firstInt),
        GpuNode("Mali", "/sys/class/misc/mali0/device/utilization", ::firstInt),
    )
    private val displays = ctx.getSystemService(android.hardware.display.DisplayManager::class.java)
    /** The screen's refresh rate at the last [text] (the app asks for 60 Hz: ScreenRate; the
     *  phone may not follow). */
    var refreshHz = 60f; private set
    private var gpuNode: GpuNode? = null
    private var gpuProbed = false
    private var lastTicks = -1L
    private var lastAt = 0L
    private var lastNpuNs = -1L
    private var load: Load? = null
    private var text = ""
    private var textOf: Load? = null

    /** The last second's figures, taken at most once a second (the Debug overlay and the
     *  processor panel share them). One thread: the render thread. */
    fun sample(): Load {
        val now = SystemClock.elapsedRealtime()
        load?.let { if (now - lastAt < 1000) return it }
        val ticks = cpuTicks()
        val cpu = if (ticks >= 0 && lastTicks >= 0 && now > lastAt) {
            100f * (ticks - lastTicks) / tickHz / ((now - lastAt) / 1000f * cores)
        } else null
        val npuNs = NpuClock.total()
        val npu = if (npuNs > 0 && lastNpuNs >= 0 && now > lastAt) {
            (npuNs - lastNpuNs) / 1e4f / (now - lastAt)          // ns / (10 000 × ms) = %
        } else null
        lastTicks = ticks; lastAt = now; lastNpuNs = npuNs
        val gpu = gpuPercent()
        displays?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.refreshRate?.let { refreshHz = it }
        val sticky = runCatching {
            ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val batteryC = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f }
        val plugged = (sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val amps = if (sticky == null || plugged) null else drawAmps()
        val volts = (sticky?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0) / 1000f
        // NaN until the thermal service has a forecast (and when asked more than once a second)
        val headroom = if (Build.VERSION.SDK_INT >= 30)
            runCatching { power?.getThermalHeadroom(0) }.getOrNull()?.takeUnless { it.isNaN() } else null
        val thermal = if (Build.VERSION.SDK_INT >= 29) when (power?.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "cool"
            PowerManager.THERMAL_STATUS_LIGHT -> "light"
            PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
            PowerManager.THERMAL_STATUS_SEVERE -> "severe"
            PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
            else -> null
        } else null
        return Load(cpu, cores, gpu, gpu?.let { gpuNode?.name }, npu, refreshHz, batteryC,
                    amps, amps?.takeIf { volts > 0f }?.let { it * volts }, plugged, headroom, thermal)
            .also { load = it }
    }

    /** "CPU 23% of 8 cores (app) · GPU 41% (GED) · screen 60 Hz\nNPU 52% (app) · battery
     *  36.5 °C · draw 1.23 A 4.9 W · headroom 0.62 (light)" — the last second's figures. */
    fun text(): String {
        val l = sample()
        if (l === textOf) return text
        val heat = StringBuilder(l.batteryC?.let { "battery %.1f °C".format(it) } ?: "battery n/a")
        l.drawA?.let { a ->
            heat.append(" · draw ").append(l.drawW?.let { "%.2f A %.1f W".format(a, it) } ?: "%.2f A".format(a))
        }
        l.headroom?.let { heat.append(" · headroom %.2f".format(it)) }
        l.thermal?.let { heat.append(" ($it)") }
        text = "CPU " + (l.cpuPct?.let { "%.0f%%".format(it) } ?: "…") + " of ${l.cores} cores (app) · GPU " +
            (l.gpuPct?.let { "$it% (${l.gpuName})" } ?: "n/a") + " · screen %.0f Hz".format(l.refreshHz) + "\n" +
            listOfNotNull(l.npuPct?.let { "NPU %.0f%% (app)".format(it) }, heat.toString()).joinToString(" · ")
        textOf = l
        return text
    }

    private val power = ctx.getSystemService(PowerManager::class.java)
    private val battery = ctx.getSystemService(BatteryManager::class.java)

    /** The current out of the battery in A (the gauge reports µA, or mA on some phones);
     *  null where it cannot be read. */
    private fun drawAmps(): Float? {
        val raw = runCatching { battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) }
            .getOrNull()?.takeIf { it != Int.MIN_VALUE && it != 0 } ?: return null
        return kotlin.math.abs(raw) / (if (kotlin.math.abs(raw) < 20_000) 1e3f else 1e6f)
    }

    /** utime + stime of this process, in clock ticks; −1 if unreadable. Fields 14 and 15
     *  of /proc/self/stat, counted after the parenthesised name (which may hold spaces). */
    private fun cpuTicks(): Long = runCatching {
        val s = File("/proc/self/stat").readText()
        val f = s.substring(s.lastIndexOf(')') + 2).split(' ')
        f[11].toLong() + f[12].toLong()
    }.getOrDefault(-1L)

    private fun gpuPercent(): Int? {
        if (!gpuProbed) {
            gpuProbed = true
            gpuNode = gpuNodes.firstOrNull { read(it) != null }
        }
        return gpuNode?.let { read(it) }
    }

    private fun read(n: GpuNode): Int? =
        runCatching { n.parse(File(n.path).readText()) }.getOrNull()?.takeIf { it in 0..100 }
}

private fun firstInt(s: String): Int? = Regex("\\d+").find(s)?.value?.toIntOrNull()
