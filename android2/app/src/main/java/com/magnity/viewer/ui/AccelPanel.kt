package com.magnity.viewer.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnity.viewer.R
import com.magnity.viewer.pipeline.Fusion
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
    Box(Modifier.fillMaxSize().background(Color(0x66000000))
            .clickable(interactionSource = outside, indication = null, onClick = onClose),
        contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                .background(Color(0xFF161B22))
                .clickable(interactionSource = inside, indication = null) {}   // taps stay here
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Header(vm, onClose)
            val st = vm.accelStats
            SrRow(vm, st)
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
                 fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text("✕", color = DIM, fontSize = 18.sp,
                 modifier = Modifier.clickable(onClick = onClose).padding(horizontal = 8.dp, vertical = 2.dp))
        }
        val draw = when {
            l == null -> "…"
            l.drawW != null -> "%.1f W".format(l.drawW)
            l.drawA != null -> "%.2f A".format(l.drawA)
            l.plugged -> stringResource(R.string.accel_charging)
            else -> "n/a"
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Chart(stringResource(R.string.accel_draw), draw, st?.drawHist, 1f, ACCENT,
                  Modifier.weight(1f))
            Chart(stringResource(R.string.accel_battery_temp), l?.batteryC?.let { TempUnit.fmt(it) } ?: "…",
                  st?.tempHist?.let { h -> FloatArray(h.size) { TempUnit.value(h[it]) } },
                  TempUnit.delta(1f), WARM, Modifier.weight(1f))
        }
        if (st != null) {
            val lines = mutableListOf(stringResource(R.string.accel_rates, st.irFps, st.shownFps))
            l?.cpuPct?.let { cpu ->
                lines += stringResource(R.string.accel_load, cpu / 100f * l.cores,
                                        l.gpuPct?.let { "$it%" } ?: "n/a",
                                        l.npuPct?.let { "%.0f%%".format(it) } ?: "—")
            }
            Text(lines.joinToString("\n"), color = DIM, fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}

private val WARM = Color(0xFFE3A13B)

/** A flat line chart of the last minute ([CHART_SECONDS] points, newest at the right), its
 *  name and the latest value above it; the scale follows the data, at least [minSpan] tall. */
@Composable
private fun Chart(label: String, value: String, data: FloatArray?, minSpan: Float, color: Color,
                  modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = FG, fontSize = 13.sp, maxLines = 1, modifier = Modifier.weight(1f))
            Text(value, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Canvas(Modifier.fillMaxWidth().height(30.dp)) {
            drawRoundRect(Color(0xFF0D1117), cornerRadius = CornerRadius(6.dp.toPx()))
            val v = data?.filter { it.isFinite() } ?: return@Canvas
            if (v.isEmpty()) return@Canvas
            val mid = (v.max() + v.min()) / 2f
            val span = maxOf(v.max() - v.min(), minSpan) * 1.2f
            val inset = 3.dp.toPx()
            val h = size.height - 2 * inset
            val step = size.width / (CHART_SECONDS - 1)
            val x0 = size.width - (data.size - 1) * step
            fun y(x: Float) = inset + h * (0.5f - (x - mid) / span)
            val line = Path(); val fill = Path()
            var open = false; var startX = 0f; var lastX = 0f
            fun close() { if (open) { fill.lineTo(lastX, size.height); fill.lineTo(startX, size.height); fill.close() } }
            data.forEachIndexed { i, d ->
                val x = x0 + i * step
                if (!d.isFinite()) { close(); open = false; return@forEachIndexed }
                if (!open) { line.moveTo(x, y(d)); fill.moveTo(x, y(d)); startX = x; open = true }
                else { line.lineTo(x, y(d)); fill.lineTo(x, y(d)) }
                lastX = x
            }
            close()
            drawPath(fill, color.copy(alpha = 0.15f))
            drawPath(line, color, style = Stroke(width = 1.5.dp.toPx()))
            drawCircle(color, 2.dp.toPx(), Offset(lastX, y(v.last())))
        }
    }
}

/** Points in [Chart]: a minute at the panel's one figure a second. */
internal const val CHART_SECONDS = 60

/** Thermal SR: Auto / NPU / GPU / CPU (the processors this phone lacks greyed out); beside
 *  its time, the processor at work (what Auto chose). */
@Composable
private fun SrRow(vm: ViewerViewModel, st: AccelStats?) {
    val thermal = vm.srMode == ViewerViewModel.SrMode.THERMAL
    val devs = SrDevice.entries
    val drawing = st != null && st.upPath.startsWith("Thermal SR")
    ChoiceRow(
        title = "Thermal SR",
        value = when {
            !thermal -> stringResource(R.string.accel_off)
            drawing -> listOfNotNull(vm.accel, ms(st!!.upMs)).joinToString(" ")
            else -> "—"
        },
        options = devs.map { if (it == SrDevice.AUTO) stringResource(R.string.sr_device_auto) else it.name },
        enabled = devs.map { it in vm.srDevicesPresent },
        selected = if (thermal) devs.indexOf(vm.srDevice) else -1,
    ) { vm.chooseSrDevice(devs[it]) }
}

/** Wide search's AI colouring (in place of Thermal SR there): GPU / CPU. */
@Composable
private fun AiColourRow(vm: ViewerViewModel, st: AccelStats?) {
    val drawing = st != null && st.upPath.startsWith("AI colour")
    val failed = vm.wideAiGpu && vm.guidedCpu        // the GPU gave invalid output: CPU since
    ChoiceRow(
        title = stringResource(R.string.accel_ai_colour),
        value = if (drawing) listOfNotNull(vm.accel, ms(st!!.upMs)).joinToString(" ") else "—",
        options = listOf("GPU", "CPU"),
        enabled = listOf(SrDevice.GPU in vm.srDevicesPresent, true),
        selected = if (vm.wideAiGpu && !failed) 0 else 1,
    ) { i ->
        if (i == 0) { vm.guidedCpu = false; vm.wideAiGpu = true } else vm.wideAiGpu = false
    }
}

/** Frame interpolation's blend: GPU (Android 13+, after its check) / CPU. Beside the time
 *  (motion search + a CPU blend), where the blend ran: CPU while the GPU makes the picture. */
@Composable
private fun InterpRow(vm: ViewerViewModel, st: AccelStats?) {
    val newEnough = Build.VERSION.SDK_INT >= 33
    val failed = vm.gpuWarpOk == false
    ChoiceRow(
        title = stringResource(R.string.accel_interp),
        value = st?.let { (if (it.warpGpu) "GPU " else "CPU ") + ms(it.flowMs + if (it.warpGpu) 0f else it.warpMs) },
        options = listOf("GPU", "CPU"),
        enabled = listOf(newEnough && !failed, true),
        selected = if (newEnough && vm.interpGpu && !failed) 0 else 1,
    ) { vm.interpGpu = it == 0 }
}

/** The display's refresh rate: ask for 60 Hz, or leave it to the system; beside it the
 *  rate the display runs at (some phones keep theirs whatever an app asks). */
@Composable
private fun ScreenRow(vm: ViewerViewModel, st: AccelStats?) {
    ChoiceRow(
        title = stringResource(R.string.accel_screen),
        value = st?.let { "%.0f Hz".format(it.load.refreshHz) },
        options = listOf("60 Hz", stringResource(R.string.accel_screen_system)),
        enabled = listOf(true, true),
        selected = if (vm.screen60) 0 else 1,
    ) { vm.screen60 = it == 0 }
}

private fun ms(v: Float) = "%.1f ms".format(v)

/** A step: its name and time on one line, its processors as one row of buttons. */
@Composable
private fun ChoiceRow(title: String, value: String?, options: List<String>, enabled: List<Boolean>,
                      selected: Int, onPick: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = FG, fontSize = 14.sp, modifier = Modifier.weight(1f))
            value?.let { Text(it, color = ACCENT, fontSize = 13.sp) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEachIndexed { i, label ->
                val on = enabled[i]
                val sel = i == selected
                val shape = RoundedCornerShape(8.dp)
                Box(Modifier.weight(1f).height(34.dp).clip(shape)
                        .background(if (sel) ACCENT.copy(alpha = 0.18f) else Color.Transparent)
                        .border(1.dp, if (sel) ACCENT else Color(0xFF30363D), shape)
                        .clickable(enabled = on && !sel) { onPick(i) },
                    contentAlignment = Alignment.Center) {
                    Text(label, fontSize = 13.sp, maxLines = 1,
                         color = when { sel -> ACCENT; on -> FG; else -> DIM.copy(alpha = 0.45f) })
                }
            }
        }
    }
}
