package com.magnity.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.compose.ui.graphics.Color
import com.magnity.viewer.ui.ACCENT
import com.magnity.viewer.ui.DIM
import com.magnity.viewer.ui.FG
import kotlin.system.exitProcess
import com.magnity.viewer.ui.SHEET_BG
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.window.WindowPlacement
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/**
 * LibreTherm Desktop (PLAN_DESKTOP.md, D0): plays the phone's temperature recordings (.mgt)
 * with the phone's own pipeline code, and shows / records the cameras (Live.kt).
 * `LibreTherm [file.mgt]` opens a file, `LibreTherm --camera <# | file.mgt>` starts on a camera;
 * `LibreTherm --snapshot in.mgt out.png [frame]` renders one frame without a window.
 */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "--accel-worker") {
        SrWorker.serve(args.drop(1))
        kotlin.system.exitProcess(0)
    }
    OpenVino.prepare()
    com.magnity.viewer.pipeline.TempUnit.fahrenheit = Settings.fahrenheit
    if (args.firstOrNull() == "--snapshot") {
        Snapshot.run(args.drop(1))
        return
    }
    if (args.firstOrNull() == "--usb-test") {
        // each USB device's descriptors as rebuilt from libusb (hex) and its interfaces as the
        // Android stand-ins see them — compared with the kernel's copy in /sys by a script
        LibUsb.loaded.getOrThrow()
        for (d in LibUsb.list()) {
            val u = android.hardware.usb.UsbDevice.peek(d.bus, d.address) ?: continue
            println("DEV %d %d %04x:%04x %s".format(d.bus, d.address, u.vendorId, u.productId, u.raw.joinToString("") { "%02x".format(it) }))
            for (i in 0 until u.interfaceCount) {
                val f = u.getInterface(i)
                println("  if%d alt%d class %d/%d eps %s".format(f.id, f.alternateSetting, f.interfaceClass, f.interfaceSubclass,
                    (0 until f.endpointCount).joinToString(",") { e -> f.getEndpoint(e).let { "%02x:t%d:%d".format(it.address, it.type, it.maxPacketSize) } }))
            }
            // a UVC device: the phone's HIK code walks its descriptors (not opened: it stops
            // before any transfer, at the stream check or the claim)
            if ((0 until u.interfaceCount).any { u.getInterface(it).interfaceClass == 14 }) {
                val h = com.magnity.viewer.usb.Hik4117Source(u)
                val why = runCatching { h.attach(android.hardware.usb.UsbManager().openDevice(u)!!) }.exceptionOrNull()?.message
                println(h.report().lines().filter { it.isNotBlank() }.joinToString("\n") { "  hik> $it" })
                println("  hik> stopped: $why")
            }
        }
        return
    }
    if (args.firstOrNull() == "--sr-bench") {
        ThermalSr.bench(args.drop(1))
        return
    }
    if (args.firstOrNull() == "--accel-setup") {
        WinMl.setup(args.drop(1))
        kotlin.system.exitProcess(0)
    }
    if (args.firstOrNull() == "--sr-check") {
        ThermalSr.check()
        return
    }
    if (args.firstOrNull() == "--pipeline-bench") {
        PipelineBench.run(args.drop(1))
        return
    }
    if (args.firstOrNull() == "--sr-compare") {
        PipelineBench.compare(args.drop(1))
        return
    }
    if (args.firstOrNull() == "--export-test") {
        Snapshot.exportTest(args.drop(1))
        return
    }
    // `--raw-frames <#> <folder>`: the camera menu's "Save raw frames", # as --live-snapshot lists them
    if (args.firstOrNull() == "--raw-frames") {
        val all = UvcSource.candidates()
        val (d, _) = all.getOrNull(args.getOrNull(1)?.toIntOrNull() ?: 0) ?: run { System.err.println("no such camera (${all.size} found)"); exitProcess(1) }
        println(RawFrames.save(d, File(args.getOrNull(2) ?: ".")))
        return
    }
    if (args.firstOrNull() == "--live-snapshot") {
        Snapshot.live(args.drop(1))
        return
    }
    application {
        val scope = rememberCoroutineScope()
        val player = remember { Player(scope) }
        LaunchedEffect(Unit) {
            when (val a = args.firstOrNull()) {
                null -> {}
                // `--camera <# | file.mgt>`: start on a camera (the --live-snapshot list's
                // number) or a recording replayed as one
                "--camera" -> args.getOrNull(1)?.let { c ->
                    if (c.endsWith(".${MgtFile.EXT}")) player.startLive(c) { ReplaySource(File(c)) }
                    else if (c == "mag160") player.startLive("MAG160") { Mag160Source() }
                    else player.startLive("camera $c") {
                        val (d, f) = UvcSource.candidates()[c.toInt()]
                        UvcSource(d, f)
                    }
                }
                else -> player.open(File(a))
            }
            // LIBRETHERM_TAB=<0…3>: the side panel with only that card open (screenshots)
            System.getenv("LIBRETHERM_TAB")?.toIntOrNull()?.let { player.panel = true; player.cards = 1 shl it.coerceIn(0, 3) }
            // LIBRETHERM_DEMO=1: a box, a profile line and the charts on the file opened (screenshots)
            if (System.getenv("LIBRETHERM_DEMO") != null) {
                while (player.shown == null) kotlinx.coroutines.delay(100)
                val r = player.shown!!
                player.rois.add(Roi(r.w / 4, r.h / 4, r.w / 2, r.h / 2))
                player.line = Line(2f, r.h / 2f, r.w - 2f, r.h / 2f)
                player.spots.add(r.w / 2 to r.h / 3); player.spots.add(r.w / 3 to r.h * 2 / 3)
                player.values = true; player.lineAt = 0.35f
                player.tool = Tool.ROI
                player.charts = true
            }
            // LIBRETHERM_REPORT=<file.html>: the report saved after some seconds (tests)
            System.getenv("LIBRETHERM_REPORT")?.let { delay(8000); player.saveReport(File(it)) }
            // LIBRETHERM_ZOOM=<z>: the picture enlarged; LIBRETHERM_FULLSCREEN=1 (screenshots)
            System.getenv("LIBRETHERM_ZOOM")?.toFloatOrNull()?.let { delay(1500); player.zoom = it }
            if (System.getenv("LIBRETHERM_FULLSCREEN") != null) player.fullscreen = true
            // LIBRETHERM_ACCEL=1: "Set up the NPU / RTX engine" pressed once a picture is there (tests)
            if (System.getenv("LIBRETHERM_ACCEL") != null) {
                while (player.shown == null) delay(100)
                player.startAccel()
                // =live: then a camera replayed on the device set up
                if (System.getenv("LIBRETHERM_ACCEL") == "live") {
                    while (player.accel?.done != true) delay(200)
                    player.look = player.look.copy(srGpu = player.accel?.device ?: ThermalSr.AUTO, srModel = "v6l")
                    player.startLive("replay") { ReplaySource(File(args[0])) }
                }
            }
        }
        // LIBRETHERM_WINDOW=<w>x<h>: another size (screenshots of the whole side panel)
        val size = System.getenv("LIBRETHERM_WINDOW")?.split('x')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 }
        val last = Settings.windowSize
        val state = rememberWindowState(
            width = (size?.get(0) ?: last?.first ?: 1280).dp, height = (size?.get(1) ?: last?.second ?: 820).dp,
            placement = if (size == null && Settings.windowMaximized) WindowPlacement.Maximized else WindowPlacement.Floating,
        )
        // LIBRETHERM_RESIZE=<w>x<h>: resized so, 4 s in (a test that the picture follows the window)
        System.getenv("LIBRETHERM_RESIZE")?.split('x')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 2 }?.let { r ->
            LaunchedEffect(Unit) { delay(4000); state.size = DpSize(r[0].dp, r[1].dp) }
        }
        /** The window's size and whether it is maximised, for the next run. */
        fun remember() {
            if (state.placement == WindowPlacement.Fullscreen) return
            Settings.windowMaximized = state.placement == WindowPlacement.Maximized
            if (state.placement == WindowPlacement.Floating)
                Settings.windowSize = state.size.width.value.toInt() to state.size.height.value.toInt()
        }
        /** The window, for the open dialog from a key press (the key handler is outside its scope). */
        val owner = remember { arrayOfNulls<Frame>(1) }
        val before = remember { arrayOf(WindowPlacement.Floating) }
        val wasFull = remember { booleanArrayOf(false) }
        val icon = remember {
            val png = Thread.currentThread().contextClassLoader.getResourceAsStream("icon.png")!!.use { it.readBytes() }
            BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(png).toComposeImageBitmap())
        }
        Window(
            icon = icon,
            // a recording running is closed (its frame count written) before the app goes
            onCloseRequest = { if (size == null) remember(); player.stopLive(); player.finishVideo(); exitApplication() },
            title = player.file?.let { "${it.file.name} — ${S.appName}" }
                ?: player.live?.let { "${it.label} — ${S.appName}" } ?: S.appName,
            state = state,
            onKeyEvent = { e ->
                if (e.type != KeyEventType.KeyDown) return@Window false
                when {
                    e.key == Key.O && e.isCtrlPressed -> { chooseFile(owner[0])?.let(player::open); true }
                    e.key == Key.S && e.isCtrlPressed -> { player.snapshot(); true }
                    e.key == Key.P && e.isCtrlPressed -> { saveReport(player); true }
                    e.key == Key.R && e.isCtrlPressed -> { player.toggleRecording(); true }
                    e.key == Key.Zero && e.isCtrlPressed -> { player.zoom = 1f; true }
                    e.key == Key.F11 -> { player.fullscreen = !player.fullscreen; true }
                    e.key == Key.Escape && player.fullscreen -> { player.fullscreen = false; true }
                    e.key == Key.Spacebar -> { if (player.file != null) player.playing = !player.playing; true }
                    e.key == Key.DirectionLeft -> { player.step(-1); true }
                    e.key == Key.DirectionRight -> { player.step(1); true }
                    e.key == Key.MoveHome -> { player.step(-Int.MAX_VALUE / 2); true }
                    e.key == Key.MoveEnd -> { player.step(Int.MAX_VALUE / 2); true }
                    else -> false
                }
            },
        ) {
            owner[0] = window
            LaunchedEffect(Unit) { window.minimumSize = java.awt.Dimension(960, 600) }
            // full screen and back to what the window was (maximised or not)
            LaunchedEffect(player.fullscreen) {
                if (player.fullscreen) {
                    if (state.placement != WindowPlacement.Fullscreen) before[0] = state.placement
                    state.placement = WindowPlacement.Fullscreen
                    wasFull[0] = true
                } else if (wasFull[0]) {
                    wasFull[0] = false
                    // by way of Floating: only that ends full screen, Maximized alone leaves the
                    // window without its frame (#95)
                    state.placement = WindowPlacement.Floating
                    if (before[0] == WindowPlacement.Maximized) { delay(200); state.placement = WindowPlacement.Maximized }
                }
            }
            MaterialTheme(colorScheme = darkColorScheme(
                primary = ACCENT, background = SHEET_BG, surface = SHEET_BG, onSurface = FG, onSurfaceVariant = DIM,
                surfaceContainer = Color(0xFF1C2128), outline = Color(0xFF3D444D), outlineVariant = Color(0xFF30363D))) {
                App(player, onOpen = { chooseFile(window)?.let(player::open) },
                    onRecordDir = { chooseDir()?.let { Settings.recordDir = it.path } })
            }
        }
    }
}

/** A folder for the recordings (AWT's dialog can't pick folders on Windows; Swing's can). */
private fun chooseDir(): File? {
    val c = javax.swing.JFileChooser(Settings.recordDir)
    c.dialogTitle = S.recordFolderTitle
    c.fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
    return if (c.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) c.selectedFile else null
}

/** The system's open dialog, starting in the last folder; .mgt only. */
private fun chooseFile(owner: Frame?): File? {
    val d = FileDialog(owner, S.openTitle, FileDialog.LOAD)
    Settings.lastDir?.let { d.directory = it }
    d.setFilenameFilter { _, name -> name.endsWith(".${MgtFile.EXT}", ignoreCase = true) }
    d.file = "*.${MgtFile.EXT}"                 // Windows ignores the filter, takes a pattern
    d.isVisible = true
    val name = d.file ?: return null
    return File(d.directory, name)
}
