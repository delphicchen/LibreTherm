package com.magnity.viewer.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* The settings drawer's building blocks: plain Compose, no app state and no resources. */

internal val DIM = Color(0xFF8B949E)
internal val FG = Color(0xFFE6EDF3)
internal val ACCENT = Color(0xFF58A6FF)
internal val HOT = Color(0xFFF85149)
internal val COLD = Color(0xFF3FB950)

/** The drawer behind the cards, a card, and a control's own ground on a card. */
internal val SHEET_BG = Color(0xFF0D1117)
private val CARD_BG = Color(0xFF161B22)
private val TRACK_BG = Color(0xFF262C36)
private val SELECTED_BG = Color(0xFF1F6FEB)

/** Material icons (Apache 2.0) as path data: a few glyphs do not need an icon library. */
internal fun materialIcon(name: String, d: String) =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(d), fill = SolidColor(Color.White)).build()

internal val IC_MEASURE = materialIcon("Thermostat", "M15 13V5c0-1.66-1.34-3-3-3S9 3.34 9 5v8c-1.21.91-2 2.37-2 4 0 2.76 2.24 5 5 5s5-2.24 5-5c0-1.63-.79-3.09-2-4zm-4-8c0-.55.45-1 1-1s1 .45 1 1h-1v1h1v2h-1v1h1v2h-2V5z")
internal val IC_PICTURE = materialIcon("Image", "M21 19V5c0-1.1-.9-2-2-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2zM8.5 13.5l2.5 3.01L14.5 12l4.5 6H5l3.5-4.5z")
internal val IC_FUSION = materialIcon("Layers", "M11.99 18.54l-7.37-5.73L3 14.07l9 7 9-7-1.63-1.27-7.38 5.74zM12 16l7.36-5.73L21 9l-9-7-9 7 1.63 1.27L12 16z")
internal val IC_CAMERA = materialIcon("Videocam", "M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z")
internal val IC_STORAGE = materialIcon("Folder", "M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z")
internal val IC_ADVANCED = materialIcon("Tune", "M3 17v2h6v-2H3zM3 5v2h10V5H3zm10 16v-2h8v-2h-8v-2h-2v6h2zM7 9v2H3v2h4v2h2V9H7zm14 4v-2H11v2h10zm-6-4h2V7h4V5h-4V3h-2v6z")
internal val IC_DEBUG = materialIcon("BugReport", "M20 8h-2.81c-.45-.78-1.07-1.45-1.82-1.96L17 4.41 15.59 3l-2.17 2.17C12.96 5.06 12.49 5 12 5c-.49 0-.96.06-1.41.17L8.41 3 7 4.41l1.62 1.63C7.88 6.55 7.26 7.22 6.81 8H4v2h2.09c-.05.33-.09.66-.09 1v1H4v2h2v1c0 .34.04.67.09 1H4v2h2.81c1.04 1.79 2.97 3 5.19 3s4.15-1.21 5.19-3H20v-2h-2.09c.05-.33.09-.66.09-1v-1h2v-2h-2v-1c0-.34-.04-.67-.09-1H20V8zm-6 8h-4v-2h4v2zm0-4h-4v-2h4v2z")
private val IC_INFO = materialIcon("Info", "M11 7h2v2h-2zm0 4h2v6h-2zm1-9C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.41 0-8-3.59-8-8s3.59-8 8-8 8 3.59 8 8-3.59 8-8 8z")
private val IC_EXPAND = materialIcon("ExpandMore", "M16.59 8.59L12 13.17 7.41 8.59 6 10l6 6 6-6z")

/** A card that folds: icon, name and (folded or not) a line of what is set in it. The
 *  content is composed only while open, so a folded card costs nothing per frame. */
@Composable
internal fun SettingsCard(icon: ImageVector, title: String, summary: String, open: Boolean,
                          onToggle: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CARD_BG)) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onToggle)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                    .background(ACCENT.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(20.dp), tint = ACCENT)
            }
            Column(Modifier.weight(1f)) {
                Text(title, color = FG, fontSize = 15.sp, lineHeight = 20.sp,
                     fontWeight = FontWeight.SemiBold)
                if (summary.isNotEmpty())
                    Text(summary, color = DIM, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1,
                         overflow = TextOverflow.Ellipsis)
            }
            Expander(open)
        }
        AnimatedVisibility(open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                   verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@Composable
private fun Expander(open: Boolean) {
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "expander")
    Icon(IC_EXPAND, null, Modifier.size(22.dp).rotate(turn), tint = DIM)
}

/** A fold inside a card, for the settings touched once. */
@Composable
internal fun SettingsFold(title: String, content: @Composable ColumnScope.() -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button) { open = !open }.heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = ACCENT, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Expander(open)
        }
        AnimatedVisibility(open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(Modifier.fillMaxWidth().padding(top = 6.dp),
                   verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@Composable
internal fun HintText(text: String, color: Color = DIM) {
    Text(text, color = color, fontSize = 12.sp, lineHeight = 17.sp)
}

/** ⓘ: shows / hides the row's long explanation. */
@Composable
private fun InfoButton(on: Boolean, onClick: () -> Unit) {
    Icon(IC_INFO, "info", tint = if (on) ACCENT else DIM,
         modifier = Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onClick).padding(7.dp))
}

@Composable
private fun InfoBody(on: Boolean, text: String?) {
    AnimatedVisibility(on && text != null, enter = fadeIn() + expandVertically(),
                       exit = fadeOut() + shrinkVertically()) {
        Box(Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(10.dp))
                .background(SHEET_BG).padding(10.dp)) { HintText(text ?: "") }
    }
}

/** A setting's name, its value at the right, a long explanation behind ⓘ, the control under it. */
@Composable
internal fun SettingsItem(label: String, value: String? = null, info: String? = null,
                          control: @Composable ColumnScope.() -> Unit) {
    var shown by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(label, color = FG, fontSize = 14.sp, modifier = Modifier.weight(1f, fill = false))
                if (info != null) InfoButton(shown) { shown = !shown }
            }
            if (value != null) Text(value, color = ACCENT, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                                    maxLines = 1, modifier = Modifier.padding(start = 8.dp))
        }
        InfoBody(shown, info)
        control()
    }
}

/** On / off, the whole row the target. [hint]: a short line always shown; [info]: behind ⓘ. */
@Composable
internal fun SettingsSwitch(label: String, on: Boolean, onChange: (Boolean) -> Unit,
                            hint: String? = null, info: String? = null, enabled: Boolean = true) {
    var shown by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange)
                .heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, color = if (enabled) FG else DIM, fontSize = 14.sp, lineHeight = 19.sp,
                         modifier = Modifier.weight(1f, fill = false))
                    if (info != null) InfoButton(shown) { shown = !shown }
                }
                if (hint != null) HintText(hint)
            }
            // the row takes the tap; the switch only shows the state
            Switch(on, onCheckedChange = null, enabled = enabled,
                   modifier = Modifier.padding(start = 10.dp).scale(0.82f),
                   colors = SwitchDefaults.colors(
                       checkedTrackColor = SELECTED_BG, checkedThumbColor = Color.White,
                       uncheckedTrackColor = TRACK_BG, uncheckedThumbColor = DIM,
                       uncheckedBorderColor = Color.Transparent,
                       disabledUncheckedTrackColor = TRACK_BG.copy(alpha = 0.6f),
                       disabledUncheckedThumbColor = DIM.copy(alpha = 0.5f),
                       disabledUncheckedBorderColor = Color.Transparent))
        }
        InfoBody(shown, info)
    }
}

/** On / off as one button in [Segmented]'s look, lit while on. */
@Composable
internal fun ToggleButton(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Box(Modifier.height(30.dp).clip(RoundedCornerShape(8.dp)).background(if (on) SELECTED_BG else TRACK_BG)
            .toggleable(on, role = Role.Switch, onValueChange = onChange).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = if (on) Color.White else FG.copy(alpha = 0.75f), fontSize = 12.sp, lineHeight = 16.sp,
             fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
    }
}

/** One of a few, side by side on one ground. Nothing lit when [selected] is not among them;
 *  those not [enabled] greyed out; [flat]: lower buttons, where height is short; [byLength]:
 *  longer names get more room, for many choices. */
@Composable
internal fun <T> Segmented(options: List<Pair<T, String>>, selected: T?, modifier: Modifier = Modifier,
                           enabled: (T) -> Boolean = { true }, flat: Boolean = false, byLength: Boolean = false, onPick: (T) -> Unit) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(TRACK_BG)
            .padding(if (flat) 2.dp else 3.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEach { (v, label) ->
            val lit = v == selected
            Box(Modifier.weight(if (byLength) label.length + 2f else 1f).height(if (flat) 26.dp else 34.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (lit) SELECTED_BG else Color.Transparent)
                    .selectable(lit, enabled = enabled(v), role = Role.RadioButton) { onPick(v) }
                    .padding(horizontal = if (byLength) 0.dp else 2.dp),
                contentAlignment = Alignment.Center) {
                Text(label, color = if (lit) Color.White else if (enabled(v)) FG.copy(alpha = 0.75f) else DIM.copy(alpha = 0.4f), fontSize = 12.sp, lineHeight = 16.sp,
                     fontWeight = if (lit) FontWeight.SemiBold else FontWeight.Normal,
                     maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Material's slider with a thin track and a round thumb. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThinSlider(value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    val colors = SliderDefaults.colors(activeTrackColor = ACCENT, inactiveTrackColor = TRACK_BG)
    Slider(value, onValueChange = onChange, valueRange = range,
           modifier = Modifier.fillMaxWidth().height(36.dp), colors = colors,
           thumb = { Box(Modifier.size(20.dp).clip(CircleShape).background(Color.White)) },
           track = { s ->
               SliderDefaults.Track(s, Modifier.height(4.dp), colors = colors, thumbTrackGapSize = 0.dp,
                                    drawStopIndicator = null)
           })
}

/** A button on a card: quiet, or [strong] for the one to press, or [danger]. */
@Composable
internal fun SettingsButton(label: String, modifier: Modifier = Modifier.fillMaxWidth(),
                            enabled: Boolean = true, strong: Boolean = false, danger: Boolean = false,
                            onClick: () -> Unit) {
    Button(onClick, modifier.defaultMinSize(minHeight = 40.dp), enabled = enabled,
           shape = RoundedCornerShape(10.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
           interactionSource = remember { MutableInteractionSource() },
           colors = ButtonDefaults.buttonColors(
               containerColor = when { strong -> SELECTED_BG; danger -> HOT.copy(alpha = 0.16f); else -> TRACK_BG },
               contentColor = when { strong -> Color.White; danger -> HOT; else -> FG },
               disabledContainerColor = TRACK_BG.copy(alpha = 0.5f), disabledContentColor = DIM.copy(alpha = 0.6f))) {
        Text(label, fontSize = 13.sp, lineHeight = 17.sp, textAlign = TextAlign.Center)
    }
}
