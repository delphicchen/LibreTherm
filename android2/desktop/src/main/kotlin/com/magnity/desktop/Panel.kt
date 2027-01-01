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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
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
internal fun SidePanel(p: Player, onOpen: () -> Unit) {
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
                     if (look.sr) p.shown?.srNote?.let(::srState)?.let { S.srModelName(it.model).substringBefore(" — ") + " · %.0f ms".format(it.ms) } ?: S.srShort else S.srOff,
                     open(CARD_QUALITY), { toggle(CARD_QUALITY) }) { QualityCard(p) }
        SettingsCard(IC_ADVANCED, S.tabSettings, S.languageName(S.language) + " · " + TempUnit.symbol,
                     open(CARD_SETTINGS), { toggle(CARD_SETTINGS) }) { SettingsCardBody(p, onOpen) }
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
    p.spots.forEachIndexed { i, (x, y) ->
        MarkRow(SPOT, "S${i + 1} " + (d?.at(x, y)?.let { TempUnit.fmt(it, 2, space = true) } ?: "")) { p.spots.removeAt(i) }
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
    if (p.rois.isNotEmpty() || p.line != null || p.spots.isNotEmpty())
        SettingsButton(S.clearAll) { p.rois.clear(); p.line = null; p.spots.clear() }
    SettingsItem(S.marks, info = S.marksHint) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((bit, name) in listOf(MARK_MAX to S.max, MARK_MIN to S.min, MARK_CENTRE to S.center))
                SettingsButton(name, Modifier.weight(1f), strong = p.marks and bit != 0) { p.toggleMark(bit) }
        }
    }
    SettingsSwitch(S.valuesBox, p.values, { p.values = it; Settings.values = it }, info = S.valuesHint)
    SettingsItem(S.textSize, info = S.textSizeHint) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            S.textSizes.forEachIndexed { i, name ->
                SettingsButton(name, Modifier.weight(1f), strong = p.textSize == i) { p.textSize = i; Settings.textSize = i }
            }
        }
    }
    SettingsSwitch(S.charts, p.charts, { p.charts = it })
    Emissivity(p)
    SettingsItem(S.report, info = S.reportHint) {
        SettingsButton(S.saveReport, enabled = d != null && p.exportProgress == null) { saveReport(p) }
    }
    if (p.file != null) SettingsItem(S.exportVideoTitle, info = S.exportVideoHint) {
        SettingsButton(S.exportVideo, enabled = d != null && p.exportProgress == null) { exportVideo(p) }
    }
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

/** A part of a card. */
@Composable
private fun Part(title: String) =
    Text(title, color = DIM, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 2.dp))

@Composable
private fun QualityCard(p: Player) {
    val look = p.look
    val d = p.shown
    Part(S.srShort)
    if (!look.sr) HintText(S.srOffHint) else {
        val now = d?.srNote?.let(::srState)
        // Automatic's device was timed, no other
        val px = p.shown?.let { it.w * it.h / (160f * 120f) } ?: 1f     // timed at 160×120
        val times = if (look.srGpu != ThermalSr.AUTO) emptyMap() else ThermalSr.knownTimes().associate { (n, t) -> n to " · %.0f ms".format(t.ms * px) }
        PickRow(S.srQuality, look.srModel,
                listOf(ThermalSr.AUTO_MODEL to S.srAutoModel) + ThermalSr.MODELS.keys.map { it to S.srModelName(it) + (times[it] ?: "") },
                shown = now?.takeIf { look.srModel == ThermalSr.AUTO_MODEL }?.let { S.srAutoNow(S.srModelName(it.model).substringBefore(" — ")) }) {
            p.look = look.copy(srModel = it)
        }
        DeviceRow(p.srGpus.orEmpty(), look.srGpu, now?.device, p.shown?.let { it.w to it.h }) { p.look = look.copy(srGpu = it) }
        val fps = if (p.live != null) p.liveFps else if (p.file != null) p.fps() else 0f
        when {
            ThermalSr.timing -> HintText(S.srTiming, AMBER)
            now != null && fps > 1f && now.ms > 1000f / fps -> HintText(S.srBehind(now.ms, fps), AMBER)
            now == null && !d?.srNote.isNullOrEmpty() -> HintText(srLabel(d!!.srNote), AMBER)
        }
        AccelSetup(p)
    }
    if (look.interp) HintText(S.interpShort + ": " + p.interpNote.ifEmpty { S.interpHint })
    HorizontalDivider(color = BAR_BG)
    Part(S.processing)
    Column {
        SettingsSwitch(S.denoise, look.denoise, { p.look = look.copy(denoise = it) })
        SettingsItem(S.dde, if (look.dde > 0f) "${Math.round(look.dde * 100)}%" else S.off, info = S.ddeHint) {
            ThinSlider(look.dde, 0f..1f) { p.look = look.copy(dde = Math.round(it * 20) / 20f) }
        }
        SettingsSwitch(S.smooth, look.smooth, { p.look = look.copy(smooth = it) }, info = S.srSmoothHint)
    }
    // flat field: a bigger / add-on lens's ring, per camera (learnt on the live picture)
    if (p.live != null) {
        SettingsSwitch(S.flatField, p.flatFieldOn && p.flatField != null, { p.setFlatOn(it) },
                       hint = p.flatField?.let { S.flatSaved(TempUnit.fmtDelta(it.spanC)) }, info = S.flatHint)
        p.flatNote?.let { HintText(it, AMBER) }
        SettingsFold(S.flatSetup) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsButton(if (p.flatCapturing) S.flatBusy else S.flatCalibrate, Modifier.weight(1f), enabled = !p.flatCapturing) { p.startFlatCapture() }
                SettingsButton(S.flatClear, Modifier.weight(1f), enabled = p.flatField != null && !p.flatCapturing) { p.clearFlatField() }
            }
        }
    }
}

/** What SR runs on: Automatic, or a kind of processor; which one, where there are several. */
@Composable
private fun DeviceRow(gpus: List<ThermalSr.Gpu>, value: Int, now: String?, size: Pair<Int, Int>?, onPick: (Int) -> Unit) {
    val kinds = SrDevices.kinds(gpus)
    val kind = SrDevices.kindOf(gpus, value)
    SettingsItem(S.srDevice) {
        Segmented(kinds.map { it to when (it) { SrDevices.AUTO -> S.auto; else -> it } }, kind) { k ->
            if (k != kind) onPick(SrDevices.best(gpus, k) { i -> size != null && ThermalSr.MODELS.keys.any { WinMl.passed(i, it, size.first, size.second) != null } })
        }
        val of = SrDevices.of(gpus, kind)
        if (of.size > 1) Column(Modifier.padding(top = 8.dp)) {
            Pick(value, of.map { i -> i to (gpus.firstOrNull { it.index == i }?.let { g -> g.name + S.srKind(g.kind).let { k -> if (k == SrDevices.NPU || k in g.name) "" else " · $k" } } ?: S.srCpu) }, onPick)
        } else if (kind != SrDevices.CPU)
            (now ?: gpus.firstOrNull { it.index == value }?.name)?.let { Box(Modifier.padding(top = 6.dp)) { HintText(it) } }
    }
}

/** The maker's engine (WinMl), set up when asked, for the picture's size; only on a computer
 *  that has what it is for. */
@Composable
private fun AccelSetup(p: Player) {
    if (!p.accelFits) return
    val s = p.accel
    val w = p.shown?.w ?: 256; val h = p.shown?.h ?: 192
    if (s != null && !s.done) {
        SettingsItem(S.accelTitle) {
            var now by remember { mutableStateOf(System.currentTimeMillis()) }
            LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(5000) } }
            HintText(S.accelStep(s) + S.accelMinutes(((now - s.sinceMs) / 60_000).toInt()), AMBER)
            if (s.of > 0) LinearProgressIndicator({ s.n.toFloat() / s.of }, Modifier.fillMaxWidth().padding(vertical = 8.dp), color = ACCENT, trackColor = BAR_BG)
            SettingsButton(S.accelStop, Modifier.fillMaxWidth()) { p.cancelAccel() }
        }
        return
    }
    val ready = remember(p.srGpus, s, w, h) {
        p.srGpus.orEmpty().any { g -> g.index >= WinMl.FIRST && ThermalSr.MODELS.keys.any { WinMl.passed(g.index, it, w, h) != null } }
    }
    SettingsItem(S.accelTitle, if (ready) S.accelReady else null, info = S.accelHint) {
        // a slow compiler: which models first
        var choosing by remember { mutableStateOf(false) }
        val begin = { if (WinMl.slow) choosing = true else p.startAccel() }
        if (choosing) AccelModels(w, h, { choosing = false }) { choosing = false; p.startAccel(it) }
        else if (!ready) SettingsButton(S.accelSetup(w, h), Modifier.fillMaxWidth()) { begin() }
        else Text(if (WinMl.slow) S.accelMore else S.accelAgain, color = ACCENT, fontSize = 12.sp,
                  modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { begin() }.padding(vertical = 4.dp))
        s?.let { S.accelEnd(it) }?.let { Box(Modifier.padding(top = 6.dp)) { HintText(it, if (s.device != null) DIM else AMBER) } }
        if (s != null && s.lost.isNotEmpty()) Box(Modifier.padding(top = 6.dp)) { HintText(S.accelLost(s.lost), AMBER) }
        if (p.look.srGpu >= WinMl.FIRST) {
            if (!ready) Box(Modifier.padding(top = 6.dp)) { HintText(S.accelOtherSize(w, h), AMBER) }
            else if (p.look.srModel != ThermalSr.AUTO_MODEL && WinMl.passed(p.look.srGpu, p.look.srModel, w, h) == null)
                Box(Modifier.padding(top = 6.dp)) { HintText(S.accelOtherModel(p.look.srModel), AMBER) }
        }
    }
}

/** Which models to set up, where each takes many minutes: at first the sharp one that keeps up
 *  with a camera; later those still missing are there to add. */
@Composable
private fun AccelModels(w: Int, h: Int, onCancel: () -> Unit, onStart: (List<String>) -> Unit) {
    val had = remember(w, h) { ThermalSr.LIGHT_FIRST.associateWith { m -> WinMl.ENGINES.indices.firstNotNullOfOrNull { WinMl.passed(WinMl.FIRST + it, m, w, h) } } }
    var picked by remember { mutableStateOf(if (had.values.all { it == null }) setOf("light") else emptySet()) }
    HintText(S.accelSlow, AMBER)
    Spacer(Modifier.height(4.dp))
    for (m in ThermalSr.LIGHT_FIRST.asReversed())
        SettingsSwitch(S.srModelName(m), m in picked, { on -> picked = if (on) picked + m else picked - m },
                       hint = had[m]?.let { S.accelHas(it.ms) })
    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsButton(S.cancel, Modifier.weight(1f), onClick = onCancel)
        SettingsButton(S.accelStart(picked.size), Modifier.weight(1f), enabled = picked.isNotEmpty(), strong = true) { onStart(ThermalSr.LIGHT_FIRST.filter { it in picked }) }
    }
}

@Composable
private fun SettingsCardBody(p: Player, onOpen: () -> Unit) {
    PickRow(S.languageTitle, S.language, S.LANGUAGES.map { it to S.languageName(it) }) { S.pickLanguage(it) }
    SettingsItem(S.tempUnitTitle) {
        Segmented(listOf(false to "°C", true to "°F"), TempUnit.fahrenheit) { TempUnit.fahrenheit = it; Settings.fahrenheit = it }
    }
    SettingsItem(S.recordAs, info = S.recordAsHint) {
        Segmented(listOf(REC_BOTH to "MP4 + .mgt", REC_VIDEO to "MP4", REC_DATA to ".mgt"), p.recordAs) { p.pickRecordAs(it) }
    }
    FolderRow(S.recordFolderTitle, p.recordDir) { p.pickRecordDir() }
    FolderRow(S.snapshotFolderTitle, p.snapshotDir) { p.pickSnapshotDir() }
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

/** One of a longer list: the pick ([shown] in its place, if given) on a button, the list in its menu. */
@Composable
private fun <T> PickRow(label: String, value: T, options: List<Pair<T, String>>, shown: String? = null, onPick: (T) -> Unit) =
    SettingsItem(label) { Pick(value, options, onPick, shown) }

@Composable
private fun <T> Pick(value: T, options: List<Pair<T, String>>, onPick: (T) -> Unit, shown: String? = null) {
    var open by remember { mutableStateOf(false) }
    Box {
        PickButton(shown ?: options.firstOrNull { it.first == value }?.second ?: "", "▾") { open = true }
        DropdownMenu(open, { open = false }) {
            for ((v, name) in options) DropdownMenuItem(
                text = { Text(name, fontSize = 13.sp, color = if (v == value) ACCENT else FG) },
                onClick = { open = false; onPick(v) })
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
