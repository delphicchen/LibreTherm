package com.magnity.viewer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* The processor panel's building blocks (AccelPanel): plain Compose, no app state and no
 * resources, as SettingsKit. */

internal val WARM = Color(0xFFE3A13B)
private val TILE_BG = Color(0xFF161B22)
private val TRACK = Color(0xFF262C36)

/** One figure: large, its name under it. */
@Composable
internal fun StatTile(label: String, value: String, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(TILE_BG).padding(vertical = 4.dp, horizontal = 4.dp),
           horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = FG, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text(label, color = DIM, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A step that can run on another processor: its name, where it runs and how long it takes,
 * beside the processors to pick from. [share]: its time as a part of the time between two
 * thermal frames, drawn as a bar — green, amber from 70 %, red once it cannot keep up.
 */
@Composable
internal fun <T> AccelStep(title: String, value: String?, share: Float?, options: List<Pair<T, String>>, selected: T?,
                           enabled: (T) -> Boolean = { true }, onPick: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(TILE_BG).padding(start = 12.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
           verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title, color = FG, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                value?.let { Text(it, color = ACCENT, fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
            }
            Segmented(options, selected, Modifier.weight(if (options.size > 2) 1.7f else 1.2f), enabled, flat = true, onPick = onPick)
        }
        ShareBar(share)
    }
}

@Composable
private fun ShareBar(share: Float?) {
    share?.takeIf { it.isFinite() }?.let { v ->
        val col = if (v < 0.7f) COLD else if (v <= 1f) WARM else HOT
        Box(Modifier.fillMaxWidth().padding(end = 4.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(TRACK)) {
            Box(Modifier.fillMaxWidth(v.coerceIn(0.01f, 1f)).fillMaxHeight().background(col))
        }
    }
}

/** [AccelStep] with too many choices to stand beside the name: they take the whole width under
 *  it, with a [hint] below. */
@Composable
internal fun <T> SizeStep(title: String, value: String?, share: Float?, hint: String, options: List<Pair<T, String>>,
                          selected: T?, onPick: (T) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(TILE_BG).padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
           verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = FG, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1, modifier = Modifier.weight(1f))
            value?.let { Text(it, color = ACCENT, fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
        }
        Segmented(options, selected, byLength = true, onPick = onPick)
        ShareBar(share)
        Text(hint, color = DIM, fontSize = 11.sp, lineHeight = 14.sp, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

/** A flat line chart of the last minute ([CHART_SECONDS] points, newest at the right), its
 *  name and the latest value above it; the scale follows the data, at least [minSpan] tall. */
@Composable
internal fun Chart(label: String, value: String, data: FloatArray?, minSpan: Float, color: Color,
                  modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(TILE_BG).padding(horizontal = 10.dp, vertical = 6.dp),
           verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = DIM, fontSize = 12.sp, maxLines = 1, modifier = Modifier.weight(1f))
            Text(value, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Canvas(Modifier.fillMaxWidth().height(26.dp)) {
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
