package com.magnity.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import com.magnity.viewer.ui.ACCENT
import com.magnity.viewer.ui.DIM
import com.magnity.viewer.ui.FG
import com.magnity.viewer.ui.HOT
import com.magnity.viewer.ui.IC_CAMERA
import com.magnity.viewer.ui.SHEET_BG
import com.magnity.viewer.ui.SettingsButton
import com.magnity.viewer.ui.ThinSlider
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnity.viewer.pipeline.Palettes
import com.magnity.viewer.pipeline.TempUnit
import java.awt.datatransfer.DataFlavor
import java.text.SimpleDateFormat
import java.util.Date

/** The colour bar's strip and its labels, right of the picture, px. */
private const val BAR_W = 18f
private const val BAR_GAP = 12f
private const val BAR_LABELS = 64f

/** A toolbar button's ground, and one that is on. */
internal val BAR_BG = Color(0xFF262C36)
private val BAR_ON = Color(0xFF1F6FEB)

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun App(p: Player, onOpen: () -> Unit) {
    // a recording dropped on the window opens
    val drop = remember(p) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val f = runCatching {
                    (event.awtTransferable.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<java.io.File>()
                }.getOrNull()?.firstOrNull { it.extension.equals(MgtFile.EXT, true) }
                if (f == null) { p.notice = null; p.error = S.dropOnlyMgt; return false }
                p.open(f)
                return true
            }
        }
    }
    Surface(Modifier.fillMaxSize().dragAndDropTarget({ it.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor) }, drop), color = SHEET_BG) {
        Column(Modifier.fillMaxSize()) {
            if (!p.fullscreen) { TopBar(p, onOpen); HorizontalDivider(color = BAR_BG) }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    val showing = p.file != null || p.live != null
                    Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) {
                        if (showing) Picture(p) else Start(p, onOpen)
                        // a camera that shows nothing (yet), or nothing useful, says so on its black picture
                        (p.liveWarning ?: S.waitingPicture.takeIf { p.live != null && p.shown == null })?.let {
                            Text(it, Modifier.align(if (p.shown == null) Alignment.Center else Alignment.TopCenter).padding(24.dp).widthIn(max = 520.dp)
                                .background(Color(0xCC1C1C22), RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
                                 fontSize = 14.sp, color = if (p.liveWarning != null) HOT else FG)
                        }
                    }
                    if (p.shown != null && showing) ReadoutBar(p)
                    if (p.charts && p.shown != null && !p.fullscreen) Charts(p)
                    Messages(p)
                    if (p.live != null) StatusBar(p) else if (showing) Transport(p)
                }
                if (p.panel && !p.fullscreen) {
                    VerticalDivider(color = BAR_BG)
                    SidePanel(p, onOpen)
                }
            }
        }
    }
}

/** A toolbar button: an icon, a word or both; its name and key in a tooltip. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BarButton(tip: String, icon: ImageVector? = null, text: String? = null, key: String? = null, on: Boolean = false,
                      enabled: Boolean = true, tint: Color = FG, onClick: () -> Unit) {
    TooltipArea(delayMillis = 500, tooltip = {
        Row(Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF30363D)).padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tip, color = FG, fontSize = 12.sp, modifier = Modifier.widthIn(max = 320.dp))
            key?.let { Text(it, color = DIM, fontSize = 12.sp) }
        }
    }) {
        Row(Modifier.height(36.dp).widthIn(min = 36.dp).clip(RoundedCornerShape(10.dp)).background(if (on) BAR_ON else BAR_BG)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = if (text == null) 8.dp else 11.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
            val c = if (!enabled) DIM.copy(alpha = 0.5f) else if (on) Color.White else tint
            icon?.let { Icon(it, if (text == null) tip else null, Modifier.size(19.dp), tint = c) }
            text?.let { Text(it, color = c, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp)) }
        }
    }
}

/** [left] and [right] at the two ends, with as many words as there is room for: tried from
 *  level 0, all of them, to [last], the fewest. */
@Composable
private fun FitBar(last: Int, left: @Composable (Int) -> Unit, right: @Composable (Int) -> Unit) {
    SubcomposeLayout(Modifier.fillMaxWidth().background(SHEET_BG).padding(horizontal = 10.dp, vertical = 7.dp)) { c ->
        val gap = 12.dp.roundToPx()
        lateinit var ends: List<Placeable>
        for (level in 0..last) {
            ends = subcompose(level) { BarRow { left(level) }; BarRow { right(level) } }.map { it.measure(Constraints(maxHeight = c.maxHeight)) }
            if (ends.sumOf { it.width } + gap <= c.maxWidth) break
        }
        val h = ends.maxOf { it.height }
        layout(c.maxWidth, h) {
            ends[0].place(0, (h - ends[0].height) / 2)
            ends[1].place(maxOf(c.maxWidth - ends[1].width, ends[0].width + gap), (h - ends[1].height) / 2)
        }
    }
}

@Composable
private fun BarRow(content: @Composable () -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { content() }

/** Across the top: open, camera, the picture tools, palette, AI SR and interpolation,
 *  snapshot, recording, full screen, and the side panel's switch. Narrow, the words go first. */
@Composable
private fun TopBar(p: Player, onOpen: () -> Unit) {
    val look = p.look
    FitBar(2, left = { level ->
        val words = level == 0; val few = level == 2
        OpenMenu(p, few, onOpen)
        CameraMenu(p, few)
        if (p.live?.canFfc == true) BarButton(S.ffc, text = "FFC") { p.ffc() }
        BarGap()
        BarButton(S.spotHint, AppIcons.Spot, if (words) S.toolSpot else null, on = p.tool == Tool.SPOT) { p.tool = Tool.SPOT }
        BarButton(S.roiHint, AppIcons.Box, if (words) S.toolRoi else null, on = p.tool == Tool.ROI) { p.tool = Tool.ROI }
        BarButton(S.lineHint, AppIcons.Line, if (words) S.toolLine else null, on = p.tool == Tool.LINE) { p.tool = Tool.LINE }
        BarGap()
        PaletteMenu(p, few)
        BarButton(S.sr, AppIcons.Sparkle, if (few) null else S.srShort, on = look.sr) { p.look = look.copy(sr = !look.sr) }
        BarButton(S.interpHint, null, if (few) "×2" else S.interpShort, on = look.interp) { p.look = look.copy(interp = !look.interp) }
    }, right = { level ->
        BarButton(S.snapshot, AppIcons.Camera, if (level == 0) S.snapshot else null, "Ctrl+S", enabled = p.shown != null) { p.snapshot() }
        if (p.live != null) {
            if (p.recFile != null) BarButton(S.stopRecord, AppIcons.Stop, if (level == 2) null else S.stopRecord, "Ctrl+R", tint = HOT) { p.toggleRecording() }
            else BarButton(S.record, AppIcons.Record, if (level == 2) null else S.record, "Ctrl+R", tint = HOT) { p.toggleRecording() }
        }
        FoldersMenu(p)
        BarButton(S.fullscreen, AppIcons.Fullscreen, key = "F11") { p.fullscreen = true }
        BarButton(if (p.panel) S.panelHide else S.panelShow, AppIcons.Panel, on = p.panel) { p.panel = !p.panel }
    })
}

/** Where snapshots and recordings go, beside the buttons that make them. */
@Composable
private fun FoldersMenu(p: Player) {
    var open by remember { mutableStateOf(false) }
    Box {
        BarButton(S.folders, AppIcons.Folder) { open = true }
        DropdownMenu(open, { open = false }) {
            FolderItem(S.snapshotFolderTitle, p.snapshotDir) { open = false; p.pickSnapshotDir() }
            FolderItem(S.recordFolderTitle, p.recordDir) { open = false; p.pickRecordDir() }
        }
    }
}

@Composable
private fun FolderItem(title: String, path: String, onClick: () -> Unit) =
    DropdownMenuItem(text = { Column(Modifier.widthIn(max = 420.dp)) {
        Text(title, fontSize = 13.sp, color = FG)
        Text(path, fontSize = 11.sp, color = DIM, maxLines = 1, overflow = TextOverflow.Ellipsis)
    } }, trailingIcon = { Text(S.change, fontSize = 12.sp, color = ACCENT) }, onClick = onClick)

@Composable
private fun BarGap() = Box(Modifier.padding(horizontal = 3.dp).width(1.dp).height(24.dp).background(BAR_BG))

/** Open…, and the recordings opened before. */
@Composable
private fun OpenMenu(p: Player, few: Boolean, onOpen: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        BarButton(S.openTitle, AppIcons.Open, if (few) null else S.open, "Ctrl+O", onClick = onOpen)
        Box {
            BarButton(S.recent, text = "▾", enabled = p.recent.isNotEmpty()) { open = true }
            DropdownMenu(open, { open = false }) {
                for (f in p.recent) DropdownMenuItem(text = { RecentName(f) }, onClick = { open = false; p.open(f) })
            }
        }
    }
}

@Composable
private fun RecentName(f: java.io.File) = Column(Modifier.widthIn(max = 420.dp)) {
    Text(f.name, fontSize = 13.sp, color = FG, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(f.parent ?: "", fontSize = 11.sp, color = DIM, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Nothing open yet: the two ways to start, the cameras found, the recordings opened before. */
@Composable
private fun Start(p: Player, onOpen: () -> Unit) {
    LaunchedEffect(Unit) { p.scanCameras() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
           horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
        Text(S.appName, color = FG, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
        Text(p.error ?: S.startHint, color = if (p.error != null) HOT else DIM, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingsButton(S.openTitle, Modifier.width(220.dp), strong = true, onClick = onOpen)
            SettingsButton(S.findCameras, Modifier.width(220.dp)) { p.scanCameras() }
        }
        StartList(S.camera) {
            for (c in p.cameras) StartRow({ pickCamera(p, c) }) {
                Text(c.title, fontSize = 13.sp, color = FG); Text(c.detail, fontSize = 11.sp, color = DIM)
            }
            val note = p.cameraNote ?: S.scanning.takeIf { p.cameras.isEmpty() }
            note?.let { SelectionContainer { Text(it, fontSize = 12.sp, color = DIM, modifier = Modifier.padding(10.dp)) } }
        }
        if (p.recent.isNotEmpty()) StartList(S.recent) { for (f in p.recent.take(5)) StartRow({ p.open(f) }) { RecentName(f) } }
    }
}

@Composable
private fun StartList(title: String, rows: @Composable () -> Unit) {
    Column(Modifier.width(452.dp)) {
        Text(title, color = DIM, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF161B22)).padding(4.dp)) { rows() }
    }
}

@Composable
private fun StartRow(onClick: () -> Unit, content: @Composable () -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 7.dp)) { content() }

/** Show camera [c]; the MAG160's SDK is asked for once and kept (Mag160.importSdk). */
private fun pickCamera(p: Player, c: CameraChoice) {
    if (!(c.needsSdk && !Mag160.sdkReady() && !pickSdk(p))) p.startLive(c.title, c.open)
}

/** The camera button: the one shown (or "Camera"); its menu finds the cameras plugged in. */
@Composable
private fun CameraMenu(p: Player, few: Boolean) {
    var open by remember { mutableStateOf(false) }
    Box {
        BarButton(p.live?.label ?: S.camera, IC_CAMERA, if (few) "▾" else (p.live?.label ?: S.camera) + " ▾",
                  tint = if (p.live != null) Color(0xFF40D060) else FG) { open = true; p.scanCameras() }
        DropdownMenu(open, { open = false }) {
            val rawFrames = @Composable { d: UvcRaw.Device ->
                DropdownMenuItem(text = { Text("    " + S.rawFrames, fontSize = 12.sp) }, enabled = !p.rawBusy,
                                 onClick = { open = false; p.saveRawFrames(d) })
            }
            // the camera in use may be missing from the list below (its formats can't be read then)
            val shown = (p.live as? UvcSource)?.dev
            if (p.live != null) {
                DropdownMenuItem(text = { Text(S.disconnect) }, onClick = { open = false; p.stopLive() })
                shown?.let { rawFrames(it) }
                HorizontalDivider()
            }
            for (c in p.cameras) {
                DropdownMenuItem(
                    text = {
                        Column(Modifier.widthIn(max = 380.dp)) {
                            Text(c.title, fontSize = 14.sp)
                            Text(c.detail, fontSize = 11.sp, color = DIM)
                        }
                    },
                    onClick = { open = false; pickCamera(p, c) },
                )
                if (c.needsSdk && Mag160.sdkReady())
                    DropdownMenuItem(text = { Text("    " + S.sdkChange, fontSize = 12.sp) },
                                     onClick = { open = false; if (pickSdk(p)) p.scanCameras() })
                c.uvc?.takeIf { it.id != shown?.id }?.let { rawFrames(it) }
            }
            // with a camera running, "none found" would only confuse: its own entry may be missing here
            (if (p.live == null) p.cameraNote ?: S.noCameras.takeIf { p.cameras.isEmpty() } else null)?.let {
                SelectionContainer { Text(it, fontSize = 12.sp, color = DIM,
                     modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 380.dp)) }
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text(S.findCameras) }, onClick = { p.scanCameras() })
        }
    }
}

@Composable
private fun Swatch(name: String, w: Int = 56) {
    val lut = Palettes.lut(name)
    Box(Modifier.width(w.dp).height(14.dp).clip(RoundedCornerShape(4.dp))
        .background(Brush.horizontalGradient(List(16) { Color(lut[it * 17] or (0xFF shl 24)) })))
}

@Composable
private fun PaletteMenu(p: Player, few: Boolean) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.height(36.dp).clip(RoundedCornerShape(10.dp)).background(BAR_BG).clickable(role = Role.Button) { open = true }
                .padding(horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Swatch(p.look.palette, 48); Text((if (few) "" else S.paletteName(p.look.palette) + " ") + "▾", fontSize = 13.sp, color = FG, maxLines = 1)
        }
        DropdownMenu(open, { open = false }) {
            for (name in Palettes.NAMES)
                DropdownMenuItem(
                    text = { Row(verticalAlignment = Alignment.CenterVertically) { Swatch(name, 90); Spacer(Modifier.width(10.dp))
                        Text(S.paletteName(name), fontSize = 13.sp, color = if (name == p.look.palette) ACCENT else FG) } },
                    onClick = { open = false; p.look = p.look.copy(palette = name) },
                )
        }
    }
}

/** Right under the picture: max, min, centre, the pinned spots, the pointer, each box — on as
 *  many lines as they need. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadoutBar(p: Player) {
    val d = p.shown ?: return
    FlowRow(
        Modifier.fillMaxWidth().background(Color(0xFF161B22)).padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        MarkChip(p, MARK_MAX, S.max, d.max, Color(0xFFFF5040))
        MarkChip(p, MARK_MIN, S.min, d.min, Color(0xFF40A0FF))
        MarkChip(p, MARK_CENTRE, S.center, d.center(), Color.White)
        p.spots.forEachIndexed { i, (x, y) -> ReadoutChip("S${i + 1}", d.at(x, y), SPOT) }
        p.rois.forEachIndexed { i, b ->
            val st = Analysis.stats(d.raw, d.w, d.h, b)
            ReadoutChip("R${i + 1} ${S.mean}", st.mean, Color(Analysis.ROI_COLOURS[i % Analysis.ROI_COLOURS.size] or (0xFF shl 24)))
        }
        // last: it comes and goes with the pointer and must not move the others
        ReadoutChip(S.cursor, p.hover?.let { (x, y) -> d.at(x, y) }, Color.LightGray)
    }
}

/** A readout with a mark on the picture: a click hides or shows that (its dot then a ring). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MarkChip(p: Player, bit: Int, k: String, v: Float?, col: Color) {
    val on = p.marks and bit != 0
    TooltipArea(delayMillis = 500, tooltip = {
        Text(S.markTip(on), color = FG, fontSize = 12.sp,
             modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFF30363D)).padding(horizontal = 10.dp, vertical = 6.dp))
    }) {
        Box(Modifier.clip(RoundedCornerShape(6.dp)).clickable(role = Role.Checkbox) { p.toggleMark(bit) }) { ReadoutChip(k, v, col, on) }
    }
}

@Composable
private fun ReadoutChip(k: String, v: Float?, col: Color, filled: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).then(if (filled) Modifier.background(col, RoundedCornerShape(5.dp)) else Modifier.border(1.5.dp, col.copy(alpha = 0.6f), RoundedCornerShape(5.dp))))
        Spacer(Modifier.width(6.dp))
        Text(k, fontSize = 12.sp, color = Color.Gray)
        Spacer(Modifier.width(6.dp))
        Text(v?.let { TempUnit.fmt(it, 2, space = true) } ?: "—", fontSize = 16.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
    }
}

/** A file saved, or what went wrong — whichever page the side panel shows. */
@Composable
private fun Messages(p: Player) {
    val err = p.error?.takeIf { p.file != null || p.live != null }
    val note = p.notice
    if (err == null && note == null && p.exportProgress == null) return
    Row(Modifier.fillMaxWidth().background(Color(0xFF1C1C22)).padding(horizontal = 12.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        p.exportProgress?.let { Text(S.exporting(it), fontSize = 12.sp); Spacer(Modifier.width(16.dp)) }
        p.exportCancel?.let { c -> TextButton(onClick = { c.set(true) }) { Text(S.cancel) } }
        err?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f)) }
        if (err == null) note?.let { Text(it, fontSize = 12.sp, color = Color(0xFF80D080), modifier = Modifier.weight(1f)) }
        TextButton(onClick = { p.error = null; p.notice = null }) { Text("×") }
    }
}

/** Where a pw × ph picture fits in [size], leaving room for the colour bar; [keep] off:
 *  stretched over all of it. */
private fun fit(size: IntSize, pw: Int, ph: Int, keep: Boolean = true): Rect {
    val aw = size.width - BAR_W - BAR_GAP - BAR_LABELS
    val ah = size.height.toFloat()
    if (aw <= 0 || ah <= 0) return Rect.Zero
    if (!keep) return Rect(0f, 0f, aw, ah)
    val s = minOf(aw / pw, ah / ph)
    val w = pw * s; val h = ph * s
    val l = (aw - w) / 2; val t = (ah - h) / 2
    return Rect(l, t, l + w, t + h)
}

/** The part of the canvas the picture may cover (the colour bar has the rest). */
private fun area(size: IntSize) = Rect(0f, 0f, (size.width - BAR_W - BAR_GAP - BAR_LABELS).coerceAtLeast(0f), size.height.toFloat())

/** [fit], enlarged [zoom] times about the picture's point [at] (0..1 across and down). */
private fun view(size: IntSize, pw: Int, ph: Int, keep: Boolean, zoom: Float, at: Offset): Rect {
    val f = fit(size, pw, ph, keep)
    if (zoom <= 1f || f.width <= 0f) return f
    val a = area(size); val w = f.width * zoom; val h = f.height * zoom
    // no gap at an edge once the picture is larger than the room for it
    fun place(room: Float, len: Float, c: Float) = if (len <= room) (room - len) / 2 else (room / 2 - c * len).coerceIn(room - len, 0f)
    val l = place(a.width, w, at.x); val t = place(a.height, h, at.y)
    return Rect(l, t, l + w, t + h)
}

private const val ZOOM_MAX = 12f

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Picture(p: Player) {
    val tm = rememberTextMeasurer()
    var size by remember { mutableStateOf(IntSize.Zero) }
    val r = p.shown
    // the values box as last drawn, and where in it a drag of it holds it
    val table = remember { TableRect() }
    var tableBy by remember { mutableStateOf<Offset?>(null) }
    fun rectNow(d: Rendered) = view(size, d.pw, d.ph, p.keepAspect, p.zoom, p.zoomAt)
    /** Zoom to [z] with the picture's point under [o] staying there; [by]: then moved so far. */
    fun zoomTo(z: Float, o: Offset, by: Offset = Offset.Zero) {
        val d = r ?: return
        val old = rectNow(d); if (old.width <= 0f) return
        val a = area(size); val base = fit(size, d.pw, d.ph, p.keepAspect)
        val nz = z.coerceIn(1f, ZOOM_MAX); val w = base.width * nz; val h = base.height * nz
        val u = (o.x - old.left) / old.width; val v = (o.y - old.top) / old.height
        val c = Offset((a.width / 2 - (o.x + by.x - u * w)) / w, (a.height / 2 - (o.y + by.y - v * h)) / h)
        p.zoom = nz
        // held where [view] will hold it, so that a drag back takes effect at once
        fun hold(x: Float, room: Float, len: Float) = if (len <= room) 0.5f else x.coerceIn(room / 2 / len, 1f - room / 2 / len)
        p.zoomAt = Offset(hold(c.x, a.width, w), hold(c.y, a.height, h))
    }
    var panFrom by remember { mutableStateOf<Offset?>(null) }
    fun sensorAt(o: Offset): Pair<Int, Int>? {
        val d = r ?: return null
        val rect = rectNow(d)
        if (!rect.contains(o) || !area(size).contains(o)) return null
        return ((o.x - rect.left) / rect.width * d.w).toInt().coerceIn(0, d.w - 1) to
               ((o.y - rect.top) / rect.height * d.h).toInt().coerceIn(0, d.h - 1)
    }
    /** [o] on the sensor grid in pixel units, held to the picture (a drag may leave it). */
    fun sensorF(o: Offset): Offset? {
        val d = r ?: return null
        val rect = rectNow(d)
        if (rect.width <= 0f) return null
        return Offset(((o.x - rect.left) / rect.width * d.w).coerceIn(0f, d.w.toFloat()),
                      ((o.y - rect.top) / rect.height * d.h).coerceIn(0f, d.h.toFloat()))
    }
    // a box or line being drawn: from where the drag began to the pointer, sensor units
    var dragA by remember { mutableStateOf<Offset?>(null) }
    var dragB by remember { mutableStateOf<Offset?>(null) }
    Box(Modifier.fillMaxSize()) {
    Canvas(
        Modifier.fillMaxSize()
            .onSizeChanged { size = it }
            .onPointerEvent(PointerEventType.Scroll) {
                val c = it.changes.first()
                if (c.scrollDelta.y != 0f) zoomTo(p.zoom * Math.pow(1.2, -c.scrollDelta.y.toDouble().coerceIn(-3.0, 3.0)).toFloat(), c.position)
            }
            .onPointerEvent(PointerEventType.Move) {
                val pos = it.changes.first().position
                panFrom?.let { f -> zoomTo(p.zoom, f, pos - f); panFrom = pos }
                tableBy?.let { by -> p.valuesAt = table.at(pos - by); p.hover = null; return@onPointerEvent }
                p.hover = sensorAt(pos)
                if (dragA != null && it.buttons.isPrimaryPressed) dragB = sensorF(pos)
            }
            .onPointerEvent(PointerEventType.Exit) { p.hover = null }
            .onPointerEvent(PointerEventType.Press) {
                val pos = it.changes.first().position
                // the right or middle button moves an enlarged picture
                if (!it.buttons.isPrimaryPressed) { if (p.zoom > 1f) panFrom = pos; return@onPointerEvent }
                if (p.values && table.box.contains(pos)) { tableBy = pos - table.box.topLeft; return@onPointerEvent }
                when (p.tool) {
                    Tool.SPOT -> {
                        val s = sensorAt(pos) ?: return@onPointerEvent
                        val old = p.spots.indexOfFirst { near(it, s) }
                        if (old >= 0) p.spots.removeAt(old) else if (p.spots.size < Analysis.MAX_SPOTS) p.spots.add(s)
                    }
                    Tool.ROI, Tool.LINE -> if (sensorAt(pos) != null) { dragA = sensorF(pos); dragB = dragA }
                }
            }
            .onPointerEvent(PointerEventType.Release) {
                panFrom = null
                if (tableBy != null) { tableBy = null; Settings.valuesAt = p.valuesAt; return@onPointerEvent }
                val a = dragA; val b = dragB; val d = r
                dragA = null; dragB = null
                if (a == null || b == null || d == null) return@onPointerEvent
                when (p.tool) {
                    Tool.ROI -> {
                        val box = Roi.of(a.x.toInt().coerceIn(0, d.w - 1) to a.y.toInt().coerceIn(0, d.h - 1),
                                         b.x.toInt().coerceIn(0, d.w - 1) to b.y.toInt().coerceIn(0, d.h - 1))
                        if (box.w >= 2 && box.h >= 2) { if (p.rois.size < Analysis.MAX_ROIS) p.rois.add(box) }
                        else {   // a click: on a box removes it
                            val x = a.x.toInt(); val y = a.y.toInt()
                            p.rois.indexOfLast { x in it.x0..it.x1 && y in it.y0..it.y1 }.takeIf { it >= 0 }?.let { p.rois.removeAt(it) }
                        }
                    }
                    Tool.LINE -> {
                        val l = Line(a.x, a.y, b.x, b.y)
                        if (l.length >= 2f) { p.line = l; p.charts = true }     // its chart with it
                    }
                    Tool.SPOT -> {}
                }
            }
    ) {
        val d = r ?: return@Canvas
        val img = p.image ?: return@Canvas
        val full = IntSize(this.size.width.toInt(), this.size.height.toInt())
        val rect = view(full, d.pw, d.ph, p.keepAspect, p.zoom, p.zoomAt)
        if (rect.width <= 0f) return@Canvas
        val seen = rect.intersect(area(full))
        val big = TEXT_SIZES[p.textSize]
        val labels = Labels(tm, seen, labelStyle.copy(fontSize = labelStyle.fontSize * big))
        clipRect(seen.left, seen.top, seen.right, seen.bottom) {
        drawImage(img, dstOffset = IntOffset(rect.left.toInt(), rect.top.toInt()),
                  dstSize = IntSize(rect.width.toInt(), rect.height.toInt()),
                  filterQuality = if (p.look.smooth) FilterQuality.Low else FilterQuality.None)
        fun pos(x: Int, y: Int) = Offset(rect.left + (x + 0.5f) / d.w * rect.width, rect.top + (y + 0.5f) / d.h * rect.height)
        if (p.marks and MARK_MAX != 0) labels.keep(pos(d.maxPos % d.w, d.maxPos / d.w))
        if (p.marks and MARK_MIN != 0) labels.keep(pos(d.minPos % d.w, d.minPos / d.w))
        p.spots.forEach { (x, y) -> labels.keep(pos(x, y)) }
        if (p.marks and MARK_MAX != 0) marker(pos(d.maxPos % d.w, d.maxPos / d.w), Color(0xFFFF5040), TempUnit.num(d.max), labels)
        if (p.marks and MARK_MIN != 0) marker(pos(d.minPos % d.w, d.minPos / d.w), Color(0xFF40A0FF), TempUnit.num(d.min), labels)
        if (p.marks and MARK_CENTRE != 0) cross(Offset(rect.center.x, rect.center.y), Color.White, 10f)
        p.spots.forEachIndexed { i, (x, y) ->
            d.at(x, y)?.let { v -> cross(pos(x, y), SPOT, 8f); labels.put(this, pos(x, y), "S${i + 1} " + TempUnit.num(v), SPOT) }
        }
        fun at(x: Float, y: Float) = Offset(rect.left + x / d.w * rect.width, rect.top + y / d.h * rect.height)
        p.rois.forEachIndexed { i, b ->
            val col = Color(Analysis.ROI_COLOURS[i % Analysis.ROI_COLOURS.size] or (0xFF shl 24))
            val tl = at(b.x0.toFloat(), b.y0.toFloat()); val br = at(b.x1 + 1f, b.y1 + 1f)
            drawRect(Color.Black, tl, Size(br.x - tl.x, br.y - tl.y), style = Stroke(3f))
            drawRect(col, tl, Size(br.x - tl.x, br.y - tl.y), style = Stroke(1.5f))
            val st = Analysis.stats(d.raw, d.w, d.h, b)
            labels.put(this, Offset(tl.x, tl.y + 4f), "R${i + 1} " + TempUnit.num(st.mean), col)
        }
        p.line?.let { l ->
            val a = at(l.ax, l.ay); val b = at(l.bx, l.by)
            drawLine(Color.Black, a, b, 3.5f); drawLine(Color.White, a, b, 1.5f)
            labels.put(this, a, "A"); labels.put(this, b, "B")
            // the point under the pointer in the line's chart
            p.lineAt?.let { t ->
                val c = Offset(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
                drawCircle(Color.Black, 6.5f, c); drawCircle(LINE_AT, 5f, c)
            }
        }
        val da = dragA; val db = dragB
        if (da != null && db != null) {
            val a = at(da.x, da.y); val b = at(db.x, db.y)
            val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))
            if (p.tool == Tool.ROI) drawRect(Color.White, Offset(minOf(a.x, b.x), minOf(a.y, b.y)),
                                             Size(kotlin.math.abs(b.x - a.x), kotlin.math.abs(b.y - a.y)), style = Stroke(1.5f, pathEffect = dash))
            else drawLine(Color.White, a, b, 1.5f, pathEffect = dash)
        }
        p.hover?.let { (x, y) ->
            if (p.hover !in p.spots) d.at(x, y)?.let { v -> labels.put(this, pos(x, y), TempUnit.fmt(v, 2, space = true)) }
        }
        }
        colourBar(tm, seen, d.lo, d.hi, Palettes.lut(p.look.palette, d.gamma))
        if (p.values) valuesBox(tm, seen, Analysis.values(d, Overlay(p.spots, p.rois, p.line)), big, p.valuesAt, table)
    }
    if (p.zoom > 1f) Box(Modifier.align(Alignment.TopStart).padding(10.dp)) {
        BarButton(S.zoomHint, text = "%.1f× ✕".format(p.zoom), key = "Ctrl+0") { p.zoom = 1f }
    }
    }
}

private fun near(a: Pair<Int, Int>, b: Pair<Int, Int>) = kotlin.math.abs(a.first - b.first) <= 2 && kotlin.math.abs(a.second - b.second) <= 2

private val labelStyle = TextStyle(color = Color.White, fontSize = 13.sp, fontFamily = FontFamily.Monospace)

/** The temperatures written on the picture: each beside its point, on the first side where it
 *  covers none of those before it. */
private class Labels(private val tm: TextMeasurer, private val bounds: Rect, private val style: TextStyle) {
    private val taken = ArrayList<Rect>()

    /** A mark at [c], which no label should cover. */
    fun keep(c: Offset) { taken += Rect(c, 8f) }

    fun put(on: DrawScope, at: Offset, text: String, col: Color = Color.White) {
        // a point outside an enlarged picture's visible part has no label
        if (at.x < bounds.left - 12f || at.x > bounds.right + 12f || at.y < bounds.top - 12f || at.y > bounds.bottom + 12f) return
        val m = tm.measure(text, style.copy(color = col))
        val w = m.size.width.toFloat(); val h = m.size.height.toFloat()
        fun box(x: Float, y: Float) = Rect(x - 3f, y - 1f, x + w + 3f, y + h + 1f)
        val right = at.x + 10f; val left = at.x - 10f - w; val above = at.y - h - 6f; val below = at.y + 8f
        val spots = listOf(box(right, above), box(right, below), box(left, above), box(left, below),
                           box(right, above - h - 4f), box(right, below + h + 4f), box(left, above - h - 4f), box(left, below + h + 4f))
        fun inside(r: Rect) = r.left >= bounds.left && r.right <= bounds.right && r.top >= bounds.top && r.bottom <= bounds.bottom
        val r = spots.firstOrNull { s -> inside(s) && taken.none { it.overlaps(s) } } ?: spots.firstOrNull(::inside) ?: spots[0]
        taken += r
        on.drawRect(Color(0xAA000000), r.topLeft, r.size)
        on.drawText(m, topLeft = Offset(r.left + 3f, r.top + 1f))
    }
}

private fun DrawScope.cross(c: Offset, col: Color, r: Float) {
    for ((w, cc) in listOf(3f to Color.Black, 1.5f to col)) {
        drawLine(cc, Offset(c.x - r, c.y), Offset(c.x + r, c.y), w)
        drawLine(cc, Offset(c.x, c.y - r), Offset(c.x, c.y + r), w)
    }
}

private fun DrawScope.marker(c: Offset, col: Color, text: String, labels: Labels) {
    drawCircle(Color.Black, 7f, c, style = Stroke(3.5f))
    drawCircle(col, 7f, c, style = Stroke(2f))
    labels.put(this, c, text)
}

/** Where the values box is, for a drag: [box], and the room its top left corner has. */
private class TableRect {
    var box = Rect.Zero
    var room = Rect.Zero
    /** [topLeft] as 0..1 of the room. */
    fun at(topLeft: Offset): Pair<Float, Float> {
        fun part(v: Float, from: Float, len: Float) = if (len <= 0f) 0f else ((v - from) / len).coerceIn(0f, 1f)
        return part(topLeft.x, room.left, room.width) to part(topLeft.y, room.top, room.height)
    }
}

/** The values box, [place]d (0..1) in the picture's visible part [pic]; its text is a little
 *  smaller than the labels', which are [big] times their usual size. */
private fun DrawScope.valuesBox(tm: TextMeasurer, pic: Rect, rows: List<Analysis.Value>, big: Float, place: Pair<Float, Float>, table: TableRect) {
    val style = labelStyle.copy(fontSize = labelStyle.fontSize * (0.85f * big))
    val names = rows.map { tm.measure(it.name, style.copy(color = Color(it.rgb or (0xFF shl 24)))) }
    val texts = rows.map { tm.measure(it.text, style) }
    val kw = names.maxOf { it.size.width }; val vw = texts.maxOf { it.size.width }; val lh = names.maxOf { it.size.height } + 1f
    val box = Size(kw + vw + 22f, rows.size * lh + 10f)
    table.room = Rect(pic.left + 8f, pic.top + 8f, maxOf(pic.left + 8f, pic.right - box.width - 8f), maxOf(pic.top + 8f, pic.bottom - box.height - 8f))
    val at = Offset(table.room.left + place.first * table.room.width, table.room.top + place.second * table.room.height)
    table.box = Rect(at, box)
    drawRoundRect(Color(0xAA000000), at, box, androidx.compose.ui.geometry.CornerRadius(4f))
    for (i in rows.indices) {
        drawText(names[i], topLeft = Offset(at.x + 6f, at.y + 5f + i * lh))
        drawText(texts[i], topLeft = Offset(at.x + box.width - 6f - texts[i].size.width, at.y + 5f + i * lh))
    }
}

private fun DrawScope.colourBar(tm: TextMeasurer, pic: Rect, lo: Float, hi: Float, lut: IntArray) {
    val x = pic.right + BAR_GAP
    val top = pic.top; val h = pic.height
    val n = 64
    for (i in 0 until n) {
        val c = lut[255 - i * 255 / (n - 1)]
        drawRect(Color(c or (0xFF shl 24)), Offset(x, top + i * h / n), Size(BAR_W, h / n + 1f))
    }
    drawRect(Color.Gray, Offset(x, top), Size(BAR_W, h), style = Stroke(1f))
    val hiT = tm.measure(TempUnit.num(hi), labelStyle)
    val loT = tm.measure(TempUnit.num(lo), labelStyle)
    drawText(hiT, topLeft = Offset(x + BAR_W + 4f, top))
    drawText(loT, topLeft = Offset(x + BAR_W + 4f, top + h - loT.size.height))
}

@Composable
private fun Transport(p: Player) {
    val f = p.file
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BarButton(S.prevFrame, AppIcons.Previous, key = "←", enabled = f != null) { p.step(-1) }
        BarButton(S.playPause, if (p.playing) AppIcons.Pause else AppIcons.Play, key = S.spaceKey, on = p.playing,
                  enabled = f != null && f.frameCount > 1) { p.playing = !p.playing }
        BarButton(S.nextFrame, AppIcons.Next, key = "→", enabled = f != null) { p.step(1) }
        val n = f?.frameCount ?: 1
        Box(Modifier.weight(1f)) {
            ThinSlider(p.index.toFloat(), 0f..maxOf(1, n - 1).toFloat()) { if (n > 1) p.index = it.toInt().coerceIn(0, n - 1) }
        }
        val t = if (f != null && p.times.isNotEmpty()) (p.times[p.index.coerceIn(0, p.times.size - 1)] - p.times[0]) / 1000f else 0f
        Text("%6.1f / %.1f s  #%d".format(t, p.durationMs() / 1000f, p.index), Modifier.padding(horizontal = 8.dp),
             fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BarButton(S.speed, text = "${if (p.speed < 1f) p.speed.toString() else p.speed.toInt().toString()}×", on = p.speed != 1f) {
                p.speed = SPEEDS[(SPEEDS.indexOf(p.speed) + 1) % SPEEDS.size]
            }
            BarButton(S.loop, AppIcons.Loop, on = p.loop) { p.loop = !p.loop }
        }
    }
}

internal val SPOT = Color(Analysis.SPOT_COLOUR or (0xFF shl 24))
private val LINE_AT = Color(0xFFFF7A1A)
private val SPEEDS = listOf(0.25f, 0.5f, 1f, 2f, 4f)

/** In place of the transport while a camera is shown: what the camera sends and what is
 *  shown, the SR and interpolation at work, the recording. */
@Composable
private fun StatusBar(p: Player) {
    val src = p.live ?: return
    val small = Modifier.padding(end = 18.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("● ", color = Color(0xFF40D060))
        Text(src.label, fontSize = 13.sp, modifier = small)
        Text(S.cameraFps(p.liveFps), fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = small)
        Text(S.displayFps(p.displayFps), fontSize = 13.sp, fontFamily = FontFamily.Monospace, modifier = small,
             color = if (p.displayFps < p.liveFps * 0.8f) Color(0xFFFFC060) else Color.Unspecified)
        val d = p.shown
        val srText = when {
            ThermalSr.timing -> S.srTiming
            p.look.sr -> d?.srNote?.takeIf { it.isNotEmpty() }?.let { srLabel(it) }
            else -> null
        }
        srText?.let { Text(it, fontSize = 12.sp, color = Color.Gray, modifier = small, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        if (p.look.interp && p.interpNote.isNotEmpty())
            Text(p.interpNote, fontSize = 12.sp, color = Color.Gray, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
        if (p.recFile != null)
            Text(S.recording(p.recFrames, p.recFrames / maxOf(p.liveFps, 1f)), color = Color(0xFFFF5040),
                 fontSize = 13.sp, fontFamily = FontFamily.Monospace)
    }
}

/** "SR lite · CPU 2T · 39.1 ms" taken apart; null when SR did not run. */
internal class SrState(val model: String, val device: String, val ms: Float)
internal fun srState(note: String): SrState? {
    val f = note.takeIf { it.startsWith("SR ") }?.removePrefix("SR ")?.split(" · ") ?: return null
    val ms = f.last().removeSuffix(" ms").replace(',', '.').toFloatOrNull() ?: return null
    return if (f.size < 3) null else SrState(f[0], f.subList(1, f.size - 1).joinToString(" · "), ms)
}

/** "SR lite · CPU 2T · 39.1 ms" with the model's name in the UI's words, or why SR can't run. */
internal fun srLabel(note: String): String {
    if (!note.startsWith("SR ")) return S.srCannot(note)
    val name = note.removePrefix("SR ").substringBefore(" ·")
    return "SR " + S.srModelName(name).substringBefore(" — ") + note.removePrefix("SR $name")
}

internal fun csvName(p: Player, what: String): String =
    (p.file?.file?.nameWithoutExtension ?: "LibreTherm_" + SimpleDateFormat("yyyyMMdd_HHmmss").format(Date())) + "_$what.csv"

/** The system's save dialog for a CSV, starting in the last folder. */
internal fun saveCsv(name: String): java.io.File? = saveAs(name, S.exportTitle, ".csv")

/** "Save report": asks where, then writes and opens it. */
internal fun saveReport(p: Player) {
    if (p.shown == null) return
    saveAs(csvName(p, "report").removeSuffix(".csv") + ".html", S.saveReport, ".html")?.let(p::saveReport)
}

/** "Export video": asks where, then writes it. */
internal fun exportVideo(p: Player) {
    if (p.shown == null || p.file == null || p.exportProgress != null) return
    saveAs(p.file!!.file.nameWithoutExtension + ".mp4", S.exportVideoTitle, ".mp4")?.let(p::exportVideo)
}

private fun saveAs(name: String, title: String, ext: String): java.io.File? {
    val d = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.SAVE)
    Settings.lastDir?.let { d.directory = it }
    d.file = name
    d.isVisible = true
    val f = d.file ?: return null
    return java.io.File(d.directory, if (f.endsWith(ext, true)) f else f + ext)
}

/** A folder (Swing's chooser: AWT's can't pick folders on Windows). */
internal fun chooseFolder(title: String, start: String): java.io.File? {
    val c = javax.swing.JFileChooser(start)
    c.dialogTitle = title
    c.fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
    return if (c.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) c.selectedFile else null
}

private const val PROFILE_LEFT = 44f       // the profile chart's axis labels

/** Under the picture: the frame's histogram (coloured as drawn) and the profile along A → B. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Charts(p: Player) {
    val d = p.shown ?: return
    val tm = rememberTextMeasurer()
    val lut = Palettes.lut(p.look.palette, d.gamma)
    val small = TextStyle(color = Color.LightGray, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
    val density = LocalDensity.current
    // the strip above the charts: dragged, it makes them taller or lower
    Box(Modifier.fillMaxWidth().height(9.dp).background(Color(0xFF161B22))
            .pointerHoverIcon(PointerIcon(java.awt.Cursor(java.awt.Cursor.N_RESIZE_CURSOR)))
            .draggable(rememberDraggableState { dy -> p.chartsHeight = (p.chartsHeight - with(density) { dy.toDp().value }).coerceIn(110f, 420f) },
                       Orientation.Vertical, onDragStopped = { Settings.chartsHeight = p.chartsHeight }),
        contentAlignment = Alignment.Center) { Box(Modifier.width(44.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(DIM)) }
    Row(Modifier.fillMaxWidth().height(p.chartsHeight.dp).background(Color(0xFF0D1117)).padding(8.dp)) {
        Canvas(Modifier.weight(1f).fillMaxHeight()) {
            val bins = 64
            val lo = d.min; val hi = maxOf(d.max, d.min + 0.1f)
            val hist = Analysis.histogram(d.raw, bins, lo, hi)
            val top = 16f; val bottom = size.height - 16f; val hh = bottom - top
            val peak = (hist.maxOrNull() ?: 1).coerceAtLeast(1)
            val bw = size.width / bins
            // light bars (the palette's dark end would vanish on the dark strip), the palette
            // as drawn in a band under them
            for (i in 0 until bins) {
                val t = lo + (i + 0.5f) * (hi - lo) / bins
                val v = (((t - d.lo) / (d.hi - d.lo)) * 255f).toInt().coerceIn(0, 255)
                val bh = hist[i].toFloat() / peak * (hh - 6f)
                drawRect(Color(0xFFB8BCC8), Offset(i * bw, bottom - 6f - bh), Size(bw - 1f, bh))
                drawRect(Color(lut[v] or (0xFF shl 24)), Offset(i * bw, bottom - 4f), Size(bw, 4f))
            }
            drawText(tm.measure(S.histogram, small), topLeft = Offset(0f, 0f))
            drawText(tm.measure(TempUnit.num(lo), small), topLeft = Offset(0f, bottom + 1f))
            val hiT = tm.measure(TempUnit.fmt(hi, 1, space = true), small)
            drawText(hiT, topLeft = Offset(size.width - hiT.size.width, bottom + 1f))
        }
        Spacer(Modifier.width(12.dp))
        var chartW by remember { mutableStateOf(0) }
        Canvas(Modifier.weight(1f).fillMaxHeight().onSizeChanged { chartW = it.width }
                .onPointerEvent(PointerEventType.Move) {
                    val t = (it.changes.first().position.x - PROFILE_LEFT) / (chartW - PROFILE_LEFT).coerceAtLeast(1f)
                    p.lineAt = if (p.line != null && t in 0f..1f) t else null
                }
                .onPointerEvent(PointerEventType.Exit) { p.lineAt = null }) {
            drawText(tm.measure(S.profile, small), topLeft = Offset(0f, 0f))
            val l = p.line
            if (l == null) { drawText(tm.measure(S.noLine, small), topLeft = Offset(0f, size.height / 2)); return@Canvas }
            val v = Analysis.profile(d.raw, d.w, d.h, l)
            val mn = v.min(); val mx = maxOf(v.max(), mn + 0.1f)
            val left = PROFILE_LEFT; val top = 16f; val bottom = size.height - 16f
            val ww = size.width - left; val hh = bottom - top
            drawRect(Color.DarkGray, Offset(left, top), Size(ww, hh), style = Stroke(1f))
            var prev: Offset? = null
            for (i in v.indices) {
                val pt = Offset(left + i * ww / (v.size - 1), bottom - (v[i] - mn) / (mx - mn) * hh)
                prev?.let { drawLine(Color.White, it, pt, 1.5f) }
                prev = pt
            }
            p.lineAt?.let { t ->
                val i = Math.round(t * (v.size - 1)).coerceIn(0, v.size - 1)
                val pt = Offset(left + i * ww / (v.size - 1), bottom - (v[i] - mn) / (mx - mn) * hh)
                drawLine(DIM, Offset(pt.x, top), Offset(pt.x, bottom), 1f)
                drawCircle(LINE_AT, 4.5f, pt)
                val m = tm.measure(TempUnit.fmt(v[i], 2, space = true), small.copy(color = Color.White))
                drawText(m, topLeft = Offset((size.width - m.size.width) , 0f))
            }
            drawText(tm.measure(TempUnit.num(mx), small), topLeft = Offset(0f, top))
            drawText(tm.measure(TempUnit.num(mn), small), topLeft = Offset(0f, bottom - 14f))
            drawText(tm.measure("A", small), topLeft = Offset(left, bottom + 1f))
            val bT = tm.measure("B  %.0f px".format(l.length), small)
            drawText(bT, topLeft = Offset(size.width - bT.size.width, bottom + 1f))
        }
    }
}

/** Asks for the MAG160 SDK (libcoresdk.so, or the APK carrying it); true once it is in place. */
private fun pickSdk(p: Player): Boolean {
    val d = java.awt.FileDialog(null as java.awt.Frame?, S.sdkPickTitle, java.awt.FileDialog.LOAD)
    d.setFilenameFilter { _, n -> n.endsWith(".so", true) || n.endsWith(".apk", true) || n.endsWith(".zip", true) }
    d.isVisible = true
    val name = d.file ?: return false
    val why = Mag160.importSdk(java.io.File(d.directory, name))
    if (why != null) p.error = S.cameraFailed(why)
    return why == null
}
