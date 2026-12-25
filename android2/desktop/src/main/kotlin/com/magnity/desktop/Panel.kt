package com.magnity.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnity.viewer.pipeline.TempUnit
import com.magnity.viewer.ui.ACCENT
import com.magnity.viewer.ui.DIM
import com.magnity.viewer.ui.FG
import com.magnity.viewer.ui.HintText
import com.magnity.viewer.ui.IC_ADVANCED
import com.magnity.viewer.ui.IC_MEASURE
import com.magnity.viewer.ui.IC_PICTURE
import com.magnity.viewer.ui.SHEET_BG
import com.magnity.viewer.ui.Segmented
import com.magnity.viewer.ui.SettingsButton
import com.magnity.viewer.ui.SettingsCard
import com.magnity.viewer.ui.SettingsFold
import com.magnity.viewer.ui.SettingsItem
import com.magnity.viewer.ui.SettingsSwitch
import com.magnity.viewer.ui.ThinSlider
import java.text.SimpleDateFormat
import java.util.Date

/* The side panel: the phone's folding cards (SettingsKit.kt). What the toolbar switches —
 * palette, AI SR, interpolation — is not repeated here, only set in detail. */

/** The cards' bits in [Player.cards]. */
internal const val CARD_DISPLAY = 0
internal const val CARD_MEASURE = 1
internal const val CARD_QUALITY = 2
internal const val CARD_SETTINGS = 3

private val AMBER = Color(0xFFFFC060)

@Composable
internal fun SidePanel(p: Player, onOpen: () -> Unit, onRecordDir: () -> Unit) {
    Column(Modifier.width(320.dp).fillMaxHeight().background(SHEET_BG).verticalScroll(rememberScrollState()).padding(10.dp),
           verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val look = p.look
        fun open(i: Int) = p.cards and (1 shl i) != 0
        fun toggle(i: Int) { p.cards = p.cards xor (1 shl i) }
        SettingsCard(IC_PICTURE, S.tabDisplay,
                     if (look.auto) S.range + " " + S.auto else "${TempUnit.num(look.lo)} – ${TempUnit.fmt(look.hi, 1, space = true)}",
                     open(CARD_DISPLAY), { toggle(CARD_DISPLAY) }) { DisplayCard(p) }
        SettingsCard(IC_MEASURE, S.tabMeasure, "ε %.2f".format(p.shown?.emissivity ?: look.emissivity),
                     open(CARD_MEASURE), { toggle(CARD_MEASURE) }) { MeasureCard(p) }
        SettingsCard(AppIcons.Sparkle, S.tabQuality,
                     if (look.sr) p.shown?.srNote?.takeIf { it.isNotEmpty() }?.let { srLabel(it) } ?: S.srShort else S.srOff,
                     open(CARD_QUALITY), { toggle(CARD_QUALITY) }) { QualityCard(p) }
        SettingsCard(IC_ADVANCED, S.tabSettings, S.languageName(S.language) + " · " + TempUnit.symbol,
                     open(CARD_SETTINGS), { toggle(CARD_SETTINGS) }) { SettingsCardBody(p, onOpen, onRecordDir) }
    }
}

@Composable
private fun DisplayCard(p: Player) {
    val look = p.look
    val d = p.shown
    SettingsItem(S.range, d?.let { "${TempUnit.num(it.lo)} – ${TempUnit.fmt(it.hi, 1, space = true)}" }) {
        Segmented(listOf(true to S.auto, false to S.manual), look.auto) { auto ->
            // a manual range starts from what is on screen
            p.look = if (auto || d == null) look.copy(auto = auto) else look.copy(auto = false, lo = round1(d.lo), hi = round1(d.hi))
        }
        if (!look.auto) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TempField(S.low, look.lo, Modifier.weight(1f)) { p.look = look.copy(lo = it) }
            TempField(S.high, look.hi, Modifier.weight(1f)) { p.look = look.copy(hi = it) }
        }
    }
    // AUTO γ moves the knob itself; dragging it is a manual γ again (as the phone's bar)
    val g = if (look.autoGamma) d?.gamma ?: look.gamma else look.gamma
    SettingsItem(S.gamma, "%.2f".format(g), info = S.gammaAutoHint) {
        ThinSlider(g, 0.4f..2.5f) { p.look = look.copy(autoGamma = false, gamma = (it * 20).toInt() / 20f) }
        Segmented(listOf(true to S.gammaAuto, false to "γ = 1"),
                  if (look.autoGamma) true else if (look.gamma == 1f) false else null) { auto ->
            p.look = if (auto) look.copy(autoGamma = true) else look.copy(autoGamma = false, gamma = 1f)
        }
    }
    val locked = p.recFile != null
    SettingsItem(S.orientation, S.rotated(look.rotation), info = S.orientHint) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsButton("↺ 90°", Modifier.weight(1f), enabled = !locked) { p.setOrientation(look.rotation - 90, look.mirror) }
            SettingsButton("↻ 90°", Modifier.weight(1f), enabled = !locked) { p.setOrientation(look.rotation + 90, look.mirror) }
        }
        if (locked) HintText(S.orientLocked)
    }
    SettingsSwitch(S.mirror, look.mirror, { p.setOrientation(look.rotation, it) }, enabled = !locked)
    SettingsSwitch(S.keepAspect, p.keepAspect, { p.keepAspect = it }, info = S.keepAspectHint)
}

@Composable
private fun MeasureCard(p: Player) {
    val d = p.shown
    HintText(when (p.tool) { Tool.SPOT -> S.spotHint; Tool.ROI -> S.roiHint; Tool.LINE -> S.lineHint })
    p.spot?.let { (x, y) ->
        MarkRow(Color(0xFFFFE040), "${S.spot} " + (d?.at(x, y)?.let { TempUnit.fmt(it, 2, space = true) } ?: "")) { p.spot = null }
    }
    p.rois.forEachIndexed { i, b ->
        val st = d?.let { Analysis.stats(it.raw, it.w, it.h, b) }
        MarkRow(Color(Analysis.ROI_COLOURS[i % Analysis.ROI_COLOURS.size] or (0xFF shl 24)),
                "R${i + 1} " + (st?.let { "${TempUnit.num(it.mean, 2)}  ↑${TempUnit.num(it.max)} ↓${TempUnit.num(it.min)}" } ?: "")) { p.rois.removeAt(i) }
    }
    p.line?.let { l ->
        val prof = d?.let { Analysis.profile(it.raw, it.w, it.h, l) }
        MarkRow(Color.White, "A→B " + (prof?.let { "↑${TempUnit.num(it.max())} ↓${TempUnit.num(it.min())}" } ?: "")) { p.line = null }
    }
    if (p.rois.isNotEmpty() || p.line != null || p.spot != null)
        SettingsButton(S.clearAll) { p.rois.clear(); p.line = null; p.spot = null }
    SettingsSwitch(S.charts, p.charts, { p.charts = it })
    Emissivity(p)
    SettingsItem(S.exportTitle) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsButton(S.exportFrame, enabled = d != null) { saveCsv(csvName(p, "frame${d?.index ?: 0}"))?.let(p::exportFrameCsv) }
            if (p.file != null)
                SettingsButton(S.exportSeries, enabled = p.exportProgress == null) { saveCsv(csvName(p, "series"))?.let(p::exportSeriesCsv) }
        }
    }
}

/** A mark on the picture: its colour, its reading, × to remove it. */
@Composable
private fun MarkRow(col: Color, text: String, remove: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(SHEET_BG).padding(start = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(col, RoundedCornerShape(4.dp)))
        Text(text, color = FG, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1,
             modifier = Modifier.weight(1f).padding(start = 8.dp))
        Text("×", color = DIM, fontSize = 16.sp, modifier = Modifier.clickable(onClick = remove).padding(horizontal = 12.dp, vertical = 5.dp))
    }
}

@Composable
private fun Emissivity(p: Player) {
    val look = p.look
    val base = p.file?.emissivity ?: p.live?.baseEmissivity ?: 1f
    SettingsSwitch(S.emisCustom, look.emisCustom, { p.look = look.copy(emisCustom = it) }, hint = S.emisSource(base), info = S.emisHint)
    if (!look.emisCustom) return
    SettingsItem(S.emissivity, "ε %.2f".format(look.emissivity)) {
        ThinSlider(look.emissivity, 0.10f..1f) { p.look = look.copy(emissivity = Math.round(it * 100) / 100f) }
        Segmented(listOf(1f to "1.00", 0.98f to S.emisSkin, 0.95f to S.emisMatte, 0.90f to S.emisWood),
                  listOf(1f, 0.98f, 0.95f, 0.90f).firstOrNull { kotlin.math.abs(look.emissivity - it) < 0.005f }) {
            p.look = look.copy(emissivity = it)
        }
        TempField(S.reflected, look.reflected, Modifier.fillMaxWidth().padding(top = 8.dp)) { p.look = look.copy(reflected = it) }
    }
}

@Composable
private fun QualityCard(p: Player) {
    val look = p.look
    val d = p.shown
    if (!look.sr) HintText(S.srOffHint) else {
        val times = ThermalSr.knownTimes().associate { (n, t) -> n to " · %.0f ms".format(t.ms) }
        PickRow(S.srQuality, look.srModel,
                listOf(ThermalSr.AUTO_MODEL to S.srAutoModel) + ThermalSr.MODELS.keys.map { it to S.srModelName(it) + (times[it] ?: "") }) {
            p.look = look.copy(srModel = it)
        }
        // the devices: probed off the UI thread (Player.srGpus), the first time it is shown
        PickRow(S.srDevice, look.srGpu,
                listOf(ThermalSr.AUTO to S.srAuto) + p.srGpus.orEmpty().map { it.index to "${it.name} (${S.srKind(it.kind)})" } +
                    listOf(ThermalSr.CPU to S.srCpu)) { p.look = look.copy(srGpu = it) }
        AccelSetup(p)
        if (ThermalSr.timing) HintText(S.srTiming, AMBER)
        else d?.srNote?.takeIf { it.isNotEmpty() }?.let { HintText(srLabel(it)) }
    }
    if (look.interp) HintText(S.interpShort + ": " + p.interpNote.ifEmpty { S.interpHint })
    SettingsSwitch(S.denoise, look.denoise, { p.look = look.copy(denoise = it) })
    SettingsSwitch(S.dde, look.dde, { p.look = look.copy(dde = it) }, info = S.ddeHint)
    SettingsSwitch(S.smooth, look.smooth, { p.look = look.copy(smooth = it) }, info = S.srSmoothHint)
    // flat field: a bigger / add-on lens's ring, per camera (learnt on the live picture)
    if (p.live != null) {
        SettingsSwitch(S.flatField, p.flatFieldOn && p.flatField != null, { p.setFlatOn(it) },
                       hint = p.flatField?.let { S.flatSaved(TempUnit.fmtDelta(it.spanC)) }, info = S.flatHint)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsButton(if (p.flatCapturing) S.flatBusy else S.flatCalibrate, Modifier.weight(1f), enabled = !p.flatCapturing) { p.startFlatCapture() }
            SettingsButton(S.flatClear, Modifier.weight(1f), enabled = p.flatField != null && !p.flatCapturing) { p.clearFlatField() }
        }
        p.flatNote?.let { HintText(it, AMBER) }
    }
}

/** Windows: AMD's NPU and NVIDIA's engine, set up when asked (WinMl), for the picture's size. */
@Composable
private fun AccelSetup(p: Player) {
    if (!WinMl.offered) return
    val s = p.accel
    val d = p.shown
    if (s != null && !s.done) {
        HintText(S.accelStep(s), AMBER)
        SettingsButton(S.accelStop, Modifier.fillMaxWidth()) { p.cancelAccel() }
        return
    }
    SettingsButton(S.accelSetup(d?.w ?: 256, d?.h ?: 192), Modifier.fillMaxWidth()) { p.startAccel() }
    if (s == null) HintText(S.accelHint) else S.accelEnd(s)?.let { HintText(it, if (s.device != null) DIM else AMBER) }
    if (d != null && p.look.srGpu >= WinMl.FIRST && ThermalSr.MODELS.keys.none { WinMl.passed(p.look.srGpu, it, d.w, d.h) != null })
        HintText(S.accelOtherSize(d.w, d.h), AMBER)
}

@Composable
private fun SettingsCardBody(p: Player, onOpen: () -> Unit, onRecordDir: () -> Unit) {
    PickRow(S.languageTitle, S.language, S.LANGUAGES.map { it to S.languageName(it) }) { S.pickLanguage(it) }
    SettingsItem(S.tempUnitTitle) {
        Segmented(listOf(false to "°C", true to "°F"), TempUnit.fahrenheit) { TempUnit.fahrenheit = it; Settings.fahrenheit = it }
    }
    var snapDir by remember { mutableStateOf(Settings.snapshotDir) }
    var recDir by remember { mutableStateOf(Settings.recordDir) }
    FolderRow(S.recordFolderTitle, recDir) { onRecordDir(); recDir = Settings.recordDir }
    FolderRow(S.snapshotFolderTitle, snapDir) {
        chooseFolder(S.snapshotFolderTitle, Settings.snapshotDir)?.let { Settings.snapshotDir = it.path; snapDir = it.path }
    }
    if (p.file == null && p.live == null) { SettingsButton(S.open, strong = true, onClick = onOpen); return }
    SettingsFold(S.info) {
        p.file?.let { f ->
            Info(S.file, f.file.name)
            Info(S.size, "${f.width} × ${f.height}")
            Info(S.frames, "${f.frameCount}")
            Info(S.duration, "%.1f s".format(p.durationMs() / 1000f))
            Info(S.rate, "%.1f fps".format(p.fps()))
            Info(S.emissivity, "%.2f".format(f.emissivity))
            if (f.startEpochMs > 0) Info(S.recorded, SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(Date(f.startEpochMs)))
        }
        p.live?.let { src ->
            Info(S.camera, src.label)
            Info(S.size, "${src.width} × ${src.height}")
            Info(S.rate, "%.1f fps".format(p.liveFps))
            if (p.liveInfo.isNotEmpty()) HintText(p.liveInfo)
        }
    }
}

@Composable
private fun FolderRow(title: String, path: String, pick: () -> Unit) =
    SettingsItem(title) { PickButton(path, "…", pick) }

/** One of a longer list: the pick on a button, the list in its menu. */
@Composable
private fun <T> PickRow(label: String, value: T, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SettingsItem(label) {
        Box {
            PickButton(options.firstOrNull { it.first == value }?.second ?: "", "▾") { open = true }
            DropdownMenu(open, { open = false }) {
                for ((v, name) in options) DropdownMenuItem(
                    text = { Text(name, fontSize = 13.sp, color = if (v == value) ACCENT else FG) },
                    onClick = { open = false; onPick(v) })
            }
        }
    }
}

@Composable
private fun PickButton(text: String, mark: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(BAR_BG).clickable(onClick = onClick)
            .heightIn(min = 38.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, color = FG, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(mark, color = DIM, fontSize = 13.sp)
    }
}

@Composable
private fun Info(k: String, v: String) {
    Row { Text(k, fontSize = 12.sp, color = DIM, modifier = Modifier.width(90.dp)); Text(v, fontSize = 12.sp, color = FG) }
}

private fun round1(v: Float) = Math.round(v * 10f) / 10f

@Composable
private fun NumberField(label: String, value: Float, modifier: Modifier, set: (Float) -> Unit) {
    var text by remember { mutableStateOf("%.1f".format(value)) }
    // set from outside: show it; typing that parses to the same value stays as typed
    LaunchedEffect(value) {
        // within rounding: a °F value typed in comes back from °C a hair off
        if (text.replace(',', '.').toFloatOrNull()?.let { kotlin.math.abs(it - value) < 0.005f } != true)
            text = "%.1f".format(value)
    }
    OutlinedTextField(text, { s -> text = s; s.replace(',', '.').toFloatOrNull()?.let(set) },
                      label = { Text(label, fontSize = 11.sp, maxLines = 1) }, singleLine = true, modifier = modifier,
                      textStyle = TextStyle(fontSize = 14.sp, color = FG))
}

/** A [NumberField] for a temperature kept in °C, typed and shown in the chosen unit. */
@Composable
private fun TempField(label: String, valueC: Float, modifier: Modifier, set: (Float) -> Unit) =
    NumberField(label, TempUnit.value(valueC), modifier) { set(TempUnit.toC(it)) }
