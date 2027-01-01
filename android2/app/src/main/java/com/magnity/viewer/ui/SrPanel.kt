package com.magnity.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnity.viewer.R
import kotlin.math.roundToInt

/**
 * The Thermal SR button's panel: the model sizes from the heaviest to none at all, under
 * the phone's draw and the picture's time per frame — pick one and watch both curves — and
 * detail enhancement.
 * Which processor runs it is the processor panel's ([AccelPanel]).
 */
@Composable
internal fun SrPanel(vm: ViewerViewModel, w: Int, h: Int, onClose: () -> Unit) {
    DisposableEffect(Unit) { onDispose { vm.srPanel = false } }     // as in AccelPanel
    PanelSheet(onClose) {
        val st = vm.accelStats
        PanelHeader(stringResource(R.string.upscaler_ncnn), st, onClose, beside = {
            val name = stringResource(R.string.detail_enhance)
            Text("DDE", color = DIM, fontSize = 13.sp, modifier = Modifier.padding(start = 16.dp, end = 8.dp))
            Box(Modifier.weight(1f).semantics { contentDescription = name }) {
                ThinSlider(vm.detailStrength, 0f..1f) {
                    val to = (it * 20).roundToInt() / 20f
                    if (to > 0f && vm.detailStrength == 0f) vm.notice = vm.str(R.string.detail_enhance_hint)
                    vm.detailStrength = to
                }
            }
            val on = vm.detailStrength > 0f
            Text(if (on) "${(vm.detailStrength * 100).roundToInt()}%" else stringResource(R.string.detail_off),
                 color = if (on) ACCENT else DIM, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                 textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(40.dp))
        }) {
            Chart(stringResource(R.string.accel_time), st?.let { s -> ms(s.upMs) } ?: "…", st?.upHist, 4f, COLD, it)
        }
        val sizes = vm.srSizes(w, h)
        SizeStep(
            title = stringResource(R.string.sr_tier),
            // what drew the last frame: the processor and the picture's size
            value = st?.let { s -> listOfNotNull(vm.accel, pictureSize(s.upPath, w * h)).joinToString(" · ") },
            share = st?.let { s -> share(s, s.upMs) },
            options = sizes.map { it to stringResource(srSizeLabel(it)) },
            selected = vm.srSize(w, h),
        ) { vm.chooseSrSize(it, w, h) }
    }
}

/** The size at the end of [path] ("Thermal SR 960×1280"); where high quality doubled the model's
 *  4× picture of a [pixels]-pixel frame, the model's own size first, high quality's beside it. */
@Composable
private fun pictureSize(path: String, pixels: Int): String {
    val out = path.substringAfterLast(' ')
    val (w, h) = out.split('×').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return out
    return if (w * h <= 16 * pixels) out else stringResource(R.string.sr_size_hd, "${w / 2}×${h / 2}", out)
}
