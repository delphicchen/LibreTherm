package com.magnity.viewer.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnity.viewer.R
import com.magnity.viewer.pipeline.Fusion
import com.magnity.viewer.pipeline.LiteRtSr
import com.magnity.viewer.pipeline.SrDevice
import com.magnity.viewer.pipeline.TempUnit

/** The processor panel's figures, one second's ([ViewerViewModel.accelStats]). */
internal class AccelStats(
    val irFps: Float,
    val shownFps: Float,
    /** Upscale + palette (or AI colouring), ms per frame, and what drew the frame
     *  ("Thermal SR …", "AI colour …", "Anime4K …", "bicubic …"). */
    val upMs: Float,
    val upPath: String,
    /** Frame interpolation: the motion search (CPU) and the CPU blend, ms per in-between
     *  frame; [warpGpu] the last blend ran on the GPU. */
    val flowMs: Float,
    val warpMs: Float,
    val warpGpu: Boolean,
    val load: SystemLoad.Load,
    /** The last minute, once a second, oldest first: the phone's draw (W) and the
     *  battery's temperature (°C); NaN where it could not be read. */
    val drawHist: FloatArray,
    val tempHist: FloatArray,
)

/**
 * The Accel tag's panel: the steps that can run on another processor, each with its time
 * per frame, and the whole phone's draw over them — pick one and watch the figures. Drawn
 * in the app's own window, not a dialog of its own: a new window would bring its own
 * refresh rate and undo the 60 Hz request while the panel is open.
 */
@Composable
internal fun AccelPanel(vm: ViewerViewModel, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    // leaving the screen (playback) closes it too: it should not come back by itself
    DisposableEffect(Unit) { onDispose { vm.accelPanel = false } }
    val outside = remember { MutableInteractionSource() }
    val inside = remember { MutableInteractionSource() }
    Box(Modifier.fillMaxSize().background(Color(0x33000000))
            .clickable(interactionSource = outside, indication = null, onClick = onClose),
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .background(SHEET_BG)
                .clickable(interactionSource = inside, indication = null) {}   // taps stay here
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp).padding(top = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Header(vm, onClose)
            val st = vm.accelStats
            SrRow(vm, st)
            if (SrDevice.NPU in vm.srDevicesPresent && LiteRtSr.vendor == LiteRtSr.Vendor.MEDIATEK) NpuModelRow(vm)
            if (vm.fusionOn && vm.wideAi && vm.fusionMode == Fusion.Mode.SEARCH) AiColourRow(vm, st)
            if (vm.frameInterp) InterpRow(vm, st)
            ScreenRow(vm, st)
        }
    }
}

@Composable
private fun Header(vm: ViewerViewModel, onClose: () -> Unit) {
    val st = vm.accelStats
    val l = st?.load
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.accel_title), color = FG, fontSize = 16.sp,
                 fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(start = 4.dp))
            Text("✕", color = DIM, fontSize = 18.sp,
                 modifier = Modifier.clip(CircleShape).clickable(onClick = onClose).padding(horizontal = 12.dp, vertical = 6.dp))
        }
        val draw = when {
            l == null -> "…"
            l.drawW != null -> "%.1f W".format(l.drawW)
            l.drawA != null -> "%.2f A".format(l.drawA)
            l.plugged -> stringResource(R.string.accel_charging)
            else -> "n/a"
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chart(stringResource(R.string.accel_draw), draw, st?.drawHist, 1f, ACCENT,
                  Modifier.weight(1f))
            Chart(stringResource(R.string.accel_battery_temp), l?.batteryC?.let { TempUnit.fmt(it) } ?: "…",
                  st?.tempHist?.let { h -> FloatArray(h.size) { TempUnit.value(h[it]) } },
                  TempUnit.delta(1f), WARM, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val w = Modifier.weight(1f)
            fun fps(v: Float?) = v?.let { "%.1f".format(it) } ?: "…"
            StatTile(stringResource(R.string.accel_ir_fps), fps(st?.irFps), w)
            StatTile(stringResource(R.string.accel_shown_fps), fps(st?.shownFps), w)
            // the App's own CPU; GPU and NPU only where the phone lets them be read
            l?.cpuPct?.let { StatTile(stringResource(R.string.accel_cpu_cores), "%.1f".format(it / 100f * l.cores), w) }
            l?.gpuPct?.let { StatTile("GPU", "$it%", w) }
            l?.npuPct?.let { StatTile("NPU", "%.0f%%".format(it), w) }
        }
    }
}

/** [ms] as a part of the time between two thermal frames. */
private fun share(st: AccelStats?, ms: Float): Float? = st?.irFps?.takeIf { it > 1f }?.let { ms * it / 1000f }

/** Thermal SR: Auto / NPU / GPU / CPU (the processors this phone lacks greyed out); beside
 *  its time, the processor at work (what Auto chose). */
@Composable
private fun SrRow(vm: ViewerViewModel, st: AccelStats?) {
    val thermal = vm.srMode == ViewerViewModel.SrMode.THERMAL
    val devs = SrDevice.entries
    val drawing = st != null && st.upPath.startsWith("Thermal SR")
    AccelStep(
        title = "Thermal SR",
        value = when {
            !thermal -> stringResource(R.string.accel_off)
            drawing -> listOfNotNull(vm.accel, ms(st!!.upMs)).joinToString(" ")
            else -> "—"
        },
        share = if (thermal && drawing) share(st, st!!.upMs) else null,
        options = devs.map { it to if (it == SrDevice.AUTO) stringResource(R.string.sr_device_auto) else it.name },
        selected = if (thermal) vm.srDevice else null,
        enabled = { it in vm.srDevicesPresent },
    ) { vm.chooseSrDevice(it) }
}

/** The NPU models' weights: int8 or the original fp32; beside it what Thermal SR runs (fp32
 *  with int8 picked = the int8 one failed its check here, or a smaller size is picked). */
@Composable
private fun NpuModelRow(vm: ViewerViewModel) {
    AccelStep(
        title = stringResource(R.string.accel_npu_model),
        value = if (vm.accel != "NPU") "—" else if (vm.srInt8Now) "int8" else "fp32",
        share = null,
        options = listOf(true to stringResource(R.string.accel_npu_int8), false to stringResource(R.string.accel_npu_fp32)),
        selected = vm.npuInt8,
    ) { vm.chooseNpuInt8(it) }
}

/** Wide search's AI colouring (in place of Thermal SR there): GPU / CPU. */
@Composable
private fun AiColourRow(vm: ViewerViewModel, st: AccelStats?) {
    val drawing = st != null && st.upPath.startsWith("AI colour")
    val failed = vm.wideAiGpu && vm.guidedCpu        // the GPU gave invalid output: CPU since
    AccelStep(
        title = stringResource(R.string.accel_ai_colour),
        value = if (drawing) listOfNotNull(vm.accel, ms(st!!.upMs)).joinToString(" ") else "—",
        share = if (drawing) share(st, st!!.upMs) else null,
        options = listOf(true to "GPU", false to "CPU"),
        selected = vm.wideAiGpu && !failed,
        enabled = { gpu -> !gpu || SrDevice.GPU in vm.srDevicesPresent },
    ) { gpu ->
        if (gpu) { vm.guidedCpu = false; vm.wideAiGpu = true } else vm.wideAiGpu = false
    }
}

/** Frame interpolation's blend: GPU (Android 13+, after its check) / CPU. Beside the time
 *  (motion search + a CPU blend), where the blend ran: CPU while the GPU makes the picture. */
@Composable
private fun InterpRow(vm: ViewerViewModel, st: AccelStats?) {
    val newEnough = Build.VERSION.SDK_INT >= 33
    val failed = vm.gpuWarpOk == false
    AccelStep(
        title = stringResource(R.string.accel_interp),
        value = st?.let { (if (it.warpGpu) "GPU " else "CPU ") + ms(interpMs(it)) },
        share = st?.let { share(it, interpMs(it)) },
        options = listOf(true to "GPU", false to "CPU"),
        selected = newEnough && vm.interpGpu && !failed,
        enabled = { gpu -> !gpu || (newEnough && !failed) },
    ) { vm.interpGpu = it }
}

private fun interpMs(st: AccelStats) = st.flowMs + if (st.warpGpu) 0f else st.warpMs

/** The display's refresh rate: ask for 60 Hz, or leave it to the system; beside it the
 *  rate the display runs at (some phones keep theirs whatever an app asks). */
@Composable
private fun ScreenRow(vm: ViewerViewModel, st: AccelStats?) {
    AccelStep(
        title = stringResource(R.string.accel_screen),
        value = st?.let { "%.0f Hz".format(it.load.refreshHz) },
        share = null,
        options = listOf(true to "60 Hz", false to stringResource(R.string.accel_screen_system)),
        selected = vm.screen60,
    ) { vm.screen60 = it }
}

private fun ms(v: Float) = "%.1f ms".format(v)
