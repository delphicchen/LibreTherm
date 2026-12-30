package com.magnity.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.magnity.viewer.pipeline.FlatField
import com.magnity.viewer.pipeline.TempUnit
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.concurrent.Executors

/**
 * The state behind the window: the open recording or the live camera, the frame shown, the
 * look. Frames are rendered on one background thread, the newest request wins; playback
 * follows the frames' own timestamps (× [speed]), skipping frames rather than falling behind.
 * A camera is read on its own thread ([startLive]); [startRecording] writes its frames to a
 * .mgt as they arrive, every one, whatever the display keeps up with, and the pictures shown to
 * an MP4 ([VideoWriter]).
 */
class Player(private val scope: CoroutineScope) {
    var file by mutableStateOf<MgtFile?>(null); private set
    /** Each frame's time from the start, ms. */
    var times = LongArray(0); private set
    var index by mutableIntStateOf(0)
    var playing by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)
    var loop by mutableStateOf(Settings.loop)
    var look by mutableStateOf(Settings.loadLook())
    var shown by mutableStateOf<Rendered?>(null); private set
    var image by mutableStateOf<ImageBitmap?>(null); private set
    var error by mutableStateOf<String?>(null)
    /** Pinned spots (S1, S2 …) and the pointer, in sensor pixels. */
    val spots = mutableStateListOf<Pair<Int, Int>>()
    var hover by mutableStateOf<Pair<Int, Int>?>(null)
    /** What a click or a drag on the picture does; the boxes and the profile line drawn. */
    var tool by mutableStateOf(Tool.SPOT)
    val rois = mutableStateListOf<Roi>()
    var line by mutableStateOf<Line?>(null)
    /** The point of [line] under the pointer in its chart, 0 (A) … 1 (B). */
    var lineAt by mutableStateOf<Float?>(null)
    /** The values box on the picture; saved pictures have them in a strip below. */
    var values by mutableStateOf(Settings.values)
    /** Where it is, 0..1 of the room it has; the size of its text and the labels' ([TEXT_SIZES]). */
    var valuesAt by mutableStateOf(Settings.valuesAt)
    var textSize by mutableIntStateOf(Settings.textSize)
    /** Which of the maximum, minimum and centre are marked on it (MARK_MAX …). */
    var marks by mutableIntStateOf(Settings.marks); private set
    fun toggleMark(bit: Int) { marks = marks xor bit; Settings.marks = marks }
    private fun overlay() = Overlay(spots.toList(), rois.toList(), line, values, marks, TEXT_SIZES[textSize])
    /** The histogram / profile charts under the picture. */
    var charts by mutableStateOf(Settings.charts)
    /** The side panel: shown, the
     *  picture kept in proportion or stretched to the window. */
    var panel by mutableStateOf(Settings.panel)
    /** The side panel's open cards, a bit each (CARD_DISPLAY …). */
    var cards by mutableIntStateOf(Settings.cards)
    /** The window full screen: the picture, its readouts and the transport alone. */
    var fullscreen by mutableStateOf(false)
    /** The picture enlarged ×[zoom] about its point [zoomAt] (0..1 across and down). */
    var zoom by mutableFloatStateOf(1f)
    var zoomAt by mutableStateOf(androidx.compose.ui.geometry.Offset(0.5f, 0.5f))
    var chartsHeight by mutableFloatStateOf(Settings.chartsHeight)
    /** Recordings opened before, the newest first. */
    var recent by mutableStateOf(Settings.recent.map(::File)); private set
    init { scope.launch { recent = withContext(Dispatchers.IO) { recent.filter { it.isFile } } } }
    var keepAspect by mutableStateOf(Settings.keepAspect)
    /** A short note for the user (a file saved); [exportProgress] while a CSV is written. */
    var notice by mutableStateOf<String?>(null)
    var exportProgress by mutableStateOf<Float?>(null)
    /** Frame interpolation's state, for the panel. */
    var interpNote by mutableStateOf(""); private set
    /** Pictures put on screen per second (in-between ones counted): what the eye gets, against
     *  [liveFps], what the camera sends. */
    var displayFps by mutableFloatStateOf(0f); private set
    private val shownCount = java.util.concurrent.atomic.AtomicInteger()

    /** The camera shown, while one is; [file] is null then. */
    var live by mutableStateOf<LiveSource?>(null); private set
    var liveFps by mutableFloatStateOf(0f); private set
    var liveInfo by mutableStateOf(""); private set
    /** [LiveSource.warning] of the camera shown. */
    var liveWarning by mutableStateOf<String?>(null); private set
    /** The recording being written, and its frames so far. */
    var recFile by mutableStateOf<File?>(null); private set
    var recFrames by mutableIntStateOf(0); private set
    /** Cameras found by the last [scanCameras]; [cameraNote]: what failed, or why no thermal one is there. */
    var cameras by mutableStateOf<List<CameraChoice>>(emptyList()); private set
    var cameraNote by mutableStateOf<String?>(null); private set
    /** Thermal SR's Vulkan devices, probed once in the background; null until then. */
    var srGpus by mutableStateOf<List<ThermalSr.Gpu>?>(null); private set
    /** Whether setting up a maker's engine makes sense on this computer ([WinMl.fits]). */
    var accelFits by mutableStateOf(false); private set
    init {
        scope.launch {
            srGpus = withContext(Dispatchers.IO) { ThermalSr.gpus }
            accelFits = withContext(Dispatchers.IO) { WinMl.fits(srGpus.orEmpty()) }
        }
    }

    /** Setting up AMD's NPU / NVIDIA's engine (WinMl.Setup): where it stands; null: not asked for. */
    var accel by mutableStateOf<WinMl.Setup.State?>(null); private set
    private var accelRun: WinMl.Setup? = null
    fun startAccel(models: List<String> = ThermalSr.LIGHT_FIRST) {
        val (w, h) = shown?.let { it.w to it.h } ?: (256 to 192)
        accelRun = WinMl.Setup(w, h, models) { s ->
            scope.launch {
                accel = s
                if (s.done) {
                    accelRun = null
                    srGpus = withContext(Dispatchers.IO) { ThermalSr.gpus }
                    if (s.device != null && s.ms < s.otherMs) look = look.copy(srGpu = ThermalSr.AUTO)   // which now takes it
                    else if (look.srGpu >= WinMl.FIRST && srGpus.orEmpty().none { it.index == look.srGpu }) look = look.copy(srGpu = ThermalSr.AUTO)
                }
            }
        }.also { accel = WinMl.Setup.State("install"); it.start() }
    }
    fun cancelAccel() { accelRun?.cancel() }

    /** The camera's frames now and then, for the report's trends. */
    @Volatile private var history: History? = null
    private class LiveFrame(val src: LiveSource, val t: FloatArray, val n: Int, val tMs: Long)
    private val liveFrames = MutableStateFlow<LiveFrame?>(null)
    @Volatile private var liveThread: Thread? = null
    private val recLock = Any()
    private var writer: MgtWriter? = null
    private var video: VideoWriter? = null
    /** The last recording's video while its end is written. */
    @Volatile private var ending: VideoWriter? = null
    /** The orientation the recording was started in: its frames are written turned so (the
     *  phone's .mgt holds the oriented grid), whatever the picture does meanwhile. */
    private var recRotation = 0
    private var recMirror = false
    /** Whose orientation [look] carries: "file", or "cam:<name>" (Settings.orientation). */
    private var orientKey = "file"

    private val renderer = Renderer()
    private val renderThread = Executors.newSingleThreadExecutor { Thread(it, "render").apply { isDaemon = true } }
        .asCoroutineDispatcher()
    /** Frame interpolation on its own thread: the next frame renders (SR) while the last two
     *  are blended, so a slow SR no longer leaves no time for it. */
    private val interpThread = Executors.newSingleThreadExecutor { Thread(it, "interp").apply { isDaemon = true } }
        .asCoroutineDispatcher()
    private val interp by lazy { Interp() }          // interp thread only
    /** Where [present] runs: off the UI thread, which can sit in the GPU's glFinish for up to a
     *  second (Skiko on XWayland, a window not on screen) — the pipeline, the recording's
     *  readouts and the pacing keep going; only the drawing waits. */
    private val presentThread = Executors.newSingleThreadExecutor { Thread(it, "present").apply { isDaemon = true } }
        .asCoroutineDispatcher()
    /** A rendered frame for [present]; [motion]: part of a moving sequence (a camera, playback),
     *  not a still or a step — only those get in-between pictures. */
    private class Ready(val rd: Rendered, val img: ImageBitmap, val from: Any, val motion: Boolean, val look: Look)
    private val ready = MutableStateFlow<Ready?>(null)
    private var prevShown: Rendered? = null
    private var prevFrom: Any? = null
    private var realLater: Job? = null

    init {
        // both collectors run on the render thread itself, not the UI thread (see presentThread)
        scope.launch(renderThread) {
            var last = -2
            snapshotFlow { Triple(file, index, look) to srGpus }.conflate().collect { (at, _) ->
                val (f, i, l) = at
                if (f == null) { shown = null; image = null; return@collect }
                val r = withContext(renderThread) {
                    runCatching { renderer.render(f, i, l).let { it to toImage(it.argb, it.pw, it.ph) } }
                }
                val (rd, img) = r.getOrElse { if (file === f) error = it.message ?: it.javaClass.simpleName; return@collect }
                if (file !== f) return@collect
                ready.value = Ready(rd, img, f, playing && i > last && i - last <= 4, l)
                last = i
            }
        }
        // the newest camera frame (a StateFlow keeps only that one while a render runs)
        scope.launch(renderThread) {
            liveFrames.filterNotNull().collect { fr ->
                if (live !== fr.src) return@collect
                val l = look
                val r = runCatching {
                    val t0 = System.nanoTime()
                    val rd = renderer.renderLive(fr.src, fr.t, fr.src.width, fr.src.height, fr.n, fr.tMs, l, fr.src.baseEmissivity)
                    val t1 = System.nanoTime()
                    val img = toImage(rd.argb, rd.pw, rd.ph)
                    prof.add(0, t1 - t0); prof.add(1, System.nanoTime() - t1)
                    rd to img
                }
                val (rd, img) = r.getOrElse { error = it.message ?: it.javaClass.simpleName; return@collect }
                if (live !== fr.src) return@collect
                ready.value = Ready(rd, img, fr.src, true, l)
            }
        }
        // the second stage: in-between pictures, then on screen (the newest rendered frame)
        scope.launch(presentThread) { ready.filterNotNull().collect { present(it) } }
        // the pictures shown each second; AUTO quality's budget from the source's frame rate
        scope.launch(Dispatchers.Default) {
            while (true) {
                delay(1000)
                displayFps = shownCount.getAndSet(0).toFloat()
                prof.report(displayFps)
                // a camera's first seconds (a few frames while it starts) would ask for v8
                val fps = if (live != null) liveFps else if (file != null) fps() * speed else 0f
                if (fps >= 5f) renderer.srBudgetMs = 750f / fps
            }
        }
        scope.launch { snapshotFlow { look }.drop(1).collect { Settings.saveLook(it) } }
        scope.launch { snapshotFlow { charts }.drop(1).collect { Settings.charts = it } }
        scope.launch { snapshotFlow { panel }.drop(1).collect { Settings.panel = it } }
        scope.launch { snapshotFlow { cards }.drop(1).collect { Settings.cards = it } }
        scope.launch { snapshotFlow { keepAspect }.drop(1).collect { Settings.keepAspect = it } }
        scope.launch { snapshotFlow { loop }.drop(1).collect { Settings.loop = it } }
        scope.launch { snapshotFlow { playing }.collectLatest { if (it) play() } }
    }

    private var lastArrival = 0L
    private var arrivalMs = 0f

    /**
     * Show a rendered frame. With frame interpolation on and [r] following the frame shown in a
     * moving sequence, an in-between picture of the two goes up first and [r]'s own half the
     * time between arrivals later — twice the pictures the renderer makes, whatever it keeps
     * up with (frames it skipped don't matter: the blend spans the gap). The readouts are
     * [r]'s throughout (an in-between picture measures nothing).
     */
    private suspend fun present(r: Ready) {
        val rd = r.rd
        // a recording's video gets what goes on screen, the in-between picture first
        fun record(vararg pics: Rendered) {
            if (r.from !== live) return
            val v = synchronized(recLock) { video } ?: return
            val o = overlay()
            pics.forEach { v.add(it, r.look, o) }
            if (synchronized(recLock) { writer } == null) { val k = v.frames; scope.launch { recFrames = k } }
        }
        val now = System.nanoTime()
        if (lastArrival != 0L) {
            val dt = (now - lastArrival) / 1e6f
            arrivalMs = if (arrivalMs <= 0f || dt > 1000f) dt.coerceAtMost(1000f) else arrivalMs * 0.8f + dt * 0.2f
        }
        lastArrival = now
        val prev = prevShown?.takeIf { r.motion && prevFrom === r.from && it.pw == rd.pw && it.ph == rd.ph && it.w == rd.w && it.h == rd.h }
        prevShown = rd; prevFrom = r.from
        val gap = prev?.let { rd.tMs - it.tMs } ?: -1L
        val why = when {
            !look.interp -> null
            !r.motion -> ""
            prev == null || gap !in 1L..Interp.MAX_GAP -> S.interpWaiting
            else -> "go"
        }
        if (why != "go") { record(rd); realLater?.cancel(); interpNote = why ?: ""; show(rd, r.img); return }
        val mid = withContext(interpThread) {
            val t0 = System.nanoTime()
            runCatching {
                interp.between(prev!!, rd)?.let { Triple(it, toImage(it.argb, rd.pw, rd.ph), interp.stats.copyOf()) }
            }.also { prof.add(2, System.nanoTime() - t0) }
        }
        // the frame before's own picture, if still waiting, has had its turn: this one is newer
        realLater?.cancel(); realLater = null
        val (between, pic, st) = mid.getOrElse { record(rd); interpNote = S.interpFailed(it.message ?: it.javaClass.simpleName); show(rd, r.img); return }
            ?: run { record(rd); interpNote = S.interpCut; show(rd, r.img); return }
        record(between, rd)
        interpNote = S.interpOn(st[0] + st[1])
        show(rd, pic)
        val half = (arrivalMs / 2f).coerceIn(4f, 200f)
        realLater = scope.launch(presentThread) { delay(half.toLong()); if (shown === rd) { image = r.img; shownCount.incrementAndGet() } }
    }

    /** LIBRETHERM_PROFILE=1: each second, the frames rendered and the mean render, picture
     *  and interpolation times, to stderr. */
    private val prof = Prof(System.getenv("LIBRETHERM_PROFILE") != null)
    private class Prof(val on: Boolean) {
        private val sum = LongArray(3); private val n = IntArray(3)
        @Synchronized fun add(i: Int, ns: Long) { if (on) { sum[i] += ns; n[i]++ } }
        @Synchronized fun report(shown: Float) {
            if (!on) return
            fun ms(i: Int) = if (n[i] == 0) 0f else sum[i] / 1e6f / n[i]
            System.err.println("prof: rendered %d (%.1f ms) + image %.1f ms; blended %d (%.1f ms); shown %.0f"
                .format(n[0], ms(0), ms(1), n[2], ms(2), shown))
            sum.fill(0); n.fill(0)
        }
    }

    private fun show(rd: Rendered, img: ImageBitmap) { shown = rd; image = img; shownCount.incrementAndGet() }

    /** Spot, boxes and line go with the picture they were drawn on. */
    private fun clearMarks() { spots.clear(); lineAt = null; rois.clear(); line = null; zoom = 1f }

    /** Turn or mirror the picture, remembered for what is shown; locked while recording. */
    fun setOrientation(rotation: Int, mirror: Boolean) {
        if (recFile != null) return
        val r = ((rotation % 360) + 360) % 360
        if (r == look.rotation && mirror == look.mirror) return
        clearMarks(); prevShown = null
        look = look.copy(rotation = r, mirror = mirror)
        Settings.setOrientation(orientKey, r, mirror)
    }

    /** [look] with [key]'s remembered orientation; marks drawn in another one are dropped. */
    private fun useOrientation(key: String) {
        orientKey = key
        val (r, m) = Settings.orientation(key)
        if (r != look.rotation || m != look.mirror) { clearMarks(); look = look.copy(rotation = r, mirror = m) }
    }

    /** Where recordings and snapshots go (Settings), shown in the toolbar and in the settings card. */
    var recordDir by mutableStateOf(Settings.recordDir); private set
    var snapshotDir by mutableStateOf(Settings.snapshotDir); private set
    fun pickRecordDir() = chooseFolder(S.recordFolderTitle, recordDir)?.let { Settings.recordDir = it.path; recordDir = it.path }
    fun pickSnapshotDir() = chooseFolder(S.snapshotFolderTitle, snapshotDir)?.let { Settings.snapshotDir = it.path; snapshotDir = it.path }

    /** The picture as shown, with its marks, to the snapshot folder (PNG + one-frame .mgt). */
    fun snapshot() {
        val r = shown ?: return
        val o = overlay(); val l = look
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { Export.snapshot(File(Settings.snapshotDir), r, l, o) } }
                .onSuccess { notice = S.saved(it.path) }
                .onFailure { error = S.saveFailed(it.message ?: it.javaClass.simpleName) }
        }
    }

    /** The frame shown, °C per pixel, as CSV. */
    fun exportFrameCsv(to: File) {
        val r = shown ?: return
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { Export.frameCsv(to, r) } }
                .onSuccess { notice = S.saved(to.path) }
                .onFailure { error = S.saveFailed(it.message ?: it.javaClass.simpleName) }
        }
    }

    /** Every frame of the open recording's readouts (max, min, centre, spots, boxes) as CSV. */
    fun exportSeriesCsv(to: File) {
        val src = file?.file ?: return
        if (exportProgress != null) return
        val l = look; val sp = spots.toList(); val rs = rois.toList()
        exportProgress = 0f
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { Export.seriesCsv(to, src, l, sp, rs) { v -> scope.launch { exportProgress = v } } }
            }.onSuccess { notice = S.saved(to.path) }
             .onFailure { error = S.saveFailed(it.message ?: it.javaClass.simpleName) }
            exportProgress = null
        }
    }

    /** The open recording as a video, each picture as shown now ([Export.video]). */
    fun exportVideo(to: File) {
        val f = file ?: return
        if (exportProgress != null) return
        playing = false                              // the window's own drawing gives way
        val l = look; val o = overlay(); val sr = renderer.srUsed
        exportProgress = 0f; notice = null
        val cancel = java.util.concurrent.atomic.AtomicBoolean().also { exportCancel = it }
        exportEnd = java.util.concurrent.CountDownLatch(1)
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { Export.video(to, f.file, l, o, sr, { v -> scope.launch { if (exportCancel === cancel) exportProgress = v } }, cancel::get) }.also { exportEnd.countDown() } }
                .onSuccess { notice = S.saved(to.path) }
                .onFailure { if (!cancel.get()) error = S.saveFailed(it.message ?: it.javaClass.simpleName) }
            exportCancel = null; exportProgress = null
        }
    }
    @Volatile private var exportEnd = java.util.concurrent.CountDownLatch(0)
    /** Set by "Cancel" beside the progress; null when what is exported cannot be stopped. */
    var exportCancel by mutableStateOf<java.util.concurrent.atomic.AtomicBoolean?>(null); private set

    /** The report of what is shown (Report), and it opened in the browser. */
    fun saveReport(to: File) {
        val r = shown ?: return
        if (exportProgress != null) return
        val o = overlay(); val l = look; val src = file?.file; val hist = history; val name = src?.name ?: live?.label ?: S.appName
        val start = if (src != null) times.firstOrNull() ?: 0L else null
        exportProgress = 0f
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val t = if (src != null) Report.trends(src, l, o) { v -> scope.launch { exportProgress = v } } else hist?.let { Report.trends(it, l, o) }
                    Report.write(to, r, l, o, name, start?.let { r.tMs - it }, t)
                }.onSuccess { if (System.getenv("LIBRETHERM_REPORT") == null) runCatching { java.awt.Desktop.getDesktop().browse(to.toURI()) } }
            }.onSuccess { notice = S.saved(to.path) }
             .onFailure { error = S.saveFailed(it.message ?: it.javaClass.simpleName) }
            exportProgress = null
        }
    }

    fun open(f: File) {
        scope.launch {
            val opened = withContext(Dispatchers.IO) {
                runCatching { MgtFile(f).let { m -> m to LongArray(m.frameCount) { m.timeOf(it) } } }
            }
            opened.onSuccess { (m, t) ->
                stopLive()
                val old = file
                playing = false
                times = t
                index = 0
                if (old == null || old.width != m.width || old.height != m.height) clearMarks()
                useOrientation("file")
                error = null
                file = m
                Settings.lastDir = f.absoluteFile.parent
                recent = (listOf(f.absoluteFile) + recent.filter { it != f.absoluteFile }).take(8)
                Settings.recent = recent.map { it.path }
                // after any render of it still running on that thread
                if (old != null) scope.launch(renderThread) { old.close() }
            }.onFailure { error = S.openFailed(it.message ?: it.javaClass.simpleName) }
        }
    }

    fun step(d: Int) {
        val f = file ?: return
        playing = false
        index = (index + d).coerceIn(0, f.frameCount - 1)
    }

    /** Until [playing] goes false: move [index] along the timestamps. A seek or a speed change
     *  while playing starts the clock again from there. */
    private suspend fun play() {
        val f = file ?: run { playing = false; return }
        val n = f.frameCount
        if (n < 2) { playing = false; return }
        if (index >= n - 1) index = 0
        var at = index; var t0 = times[at]; var wall0 = System.nanoTime(); var sp = speed
        while (playing) {
            if (index != at || speed != sp) { at = index; t0 = times[at]; wall0 = System.nanoTime(); sp = speed }
            val target = t0 + ((System.nanoTime() - wall0) / 1e6 * sp).toLong()
            var i = at
            while (i + 1 < n && times[i + 1] <= target) i++
            if (i != at) { index = i; at = i }
            if (i >= n - 1) {
                if (!loop) { playing = false; return }
                delay(((times[n - 1] - times[n - 2]).coerceIn(1, 200) / sp).toLong())
                index = 0; at = 0; t0 = times[0]; wall0 = System.nanoTime()
                continue
            }
            delay(((times[i + 1] - target) / sp).toLong().coerceIn(1, 50))
        }
    }

    private var hik: Result<Boolean> = Result.success(false)
    private var tm: List<Int> = emptyList()

    /** The cameras on this computer: a MAG160 (Mag160), a HIK 4117, Seek Compact/PRO, then UVC ones, thermal first. */
    fun scanCameras() {
        scope.launch {
            tm = withContext(Dispatchers.IO) { runCatching { TmSource.present() }.getOrDefault(emptyList()) }
            val (magUvc, hikSeek) = withContext(Dispatchers.IO) {
                // no helper for this OS: no MAG160 entry, and nothing to say about it
                val m = Mag160.helper.map { runCatching { Mag160.present() } }.getOrNull()
                (m to runCatching { UvcSource.choices() }) to
                    (runCatching { HikSource.present() } to runCatching { SeekDesktopSource.present() })
            }
            val (mag, uvc) = magUvc
            val (h, seek) = hikSeek
            hik = h
            val list = mutableListOf<CameraChoice>()
            val notes = mutableListOf<String>()
            mag?.onSuccess { pr ->
                if (pr.count > 0) list += CameraChoice("MAG160",
                    if (pr.noAccess) S.mag160NoAccess else if (Mag160.sdkReady()) S.mag160Detail else S.sdkMissing,
                    needsSdk = true) { Mag160Source() }
            }?.onFailure { notes += S.cameraFailed("MAG160: ${it.message ?: it.javaClass.simpleName}") }
            if (hik.getOrDefault(false)) list += CameraChoice("HIK 4117", S.hikDetail) { HikSource() }
            tm.forEach { pid -> list += CameraChoice("Thermal Master ${TmSource.name(pid)}", S.tmDetail) { TmSource(pid) } }
            for (model in seek.getOrDefault(emptyList())) {
                list += CameraChoice(model.displayName, S.seekDetail) { SeekDesktopSource(model.pid) }
            }
            uvc.onSuccess { list += it }.onFailure { notes += S.cameraFailed(it.message ?: it.javaClass.simpleName) }
            // a webcam alone is not what was looked for: say what is on USB instead
            if (list.none { it.thermal }) notes += withContext(Dispatchers.IO) {
                UsbSeen.hint(UsbSeen.items(list.mapNotNull { it.uvc }), LibUsb.problem())
            }
            cameras = list
            cameraNote = notes.joinToString("\n").ifEmpty { null }
        }
    }

    /** A shutter calibration on the camera shown, where it has one. */
    fun ffc() { live?.takeIf { it.canFfc }?.ffc() }

    /** Flat field (FlatField: a bigger / add-on lens's ring) of the camera shown, taken off
     *  each of its frames while [flatFieldOn], before the recording and the display see it. */
    var flatField by mutableStateOf<FlatField?>(null); private set
    var flatFieldOn by mutableStateOf(Settings.flatFieldOn); private set
    var flatCapturing by mutableStateOf(false); private set
    var flatNote by mutableStateOf<String?>(null); private set
    @Volatile private var flatCapture: FlatField.Capture? = null
    @Volatile private var flatNow: FlatField? = null        // the camera thread's copies
    @Volatile private var flatApply = Settings.flatFieldOn
    private var flatKey = ""

    fun setFlatOn(on: Boolean) { flatFieldOn = on; flatApply = on; Settings.flatFieldOn = on }

    fun startFlatCapture() {
        val src = live ?: return
        if (flatCapture != null) return
        flatNote = S.flatHold
        flatCapturing = true
        flatCapture = FlatField.Capture(src.width, src.height)
    }

    fun clearFlatField() {
        Settings.setFlatField(flatKey, null)
        flatField = null; flatNow = null; flatNote = null
    }

    private fun loadFlat(key: String) {
        flatKey = key
        val f = FlatField.decode(Settings.flatField(key))
        flatField = f; flatNow = f; flatNote = null
    }

    /** The camera thread: [c] has its frames. */
    private fun finishFlat(c: FlatField.Capture) {
        flatCapture = null
        val res = c.result()
        val key = flatKey
        scope.launch {
            flatCapturing = false
            val f = res.field
            if (f == null) {
                flatNote = if (res.moved) S.flatMoved(TempUnit.fmtDelta(res.movedC)) else S.flatFailed(TempUnit.fmtDelta(res.spanC, 0))
                return@launch
            }
            Settings.setFlatField(key, f.encode())
            flatField = f; flatNow = f
            setFlatOn(true)
            flatNote = if (res.small) S.flatSmall(TempUnit.fmtDelta(f.spanC, 2)) else S.flatDone(TempUnit.fmtDelta(f.spanC))
        }
    }

    /** Save what camera [dev] sends, undecoded, next to the snapshots ([RawFrames]); the camera
     *  shown is let go of first, as it may be that one. */
    var rawBusy by mutableStateOf(false); private set
    fun saveRawFrames(dev: UvcRaw.Device) {
        if (rawBusy) return
        rawBusy = true
        val prev = liveThread
        stopLive()
        error = null; notice = S.rawReading
        scope.launch {
            withContext(Dispatchers.IO) { prev?.join(2000); runCatching { RawFrames.save(dev, File(Settings.snapshotDir)) } }
                .onSuccess { notice = S.rawSaved(it.path) }
                .onFailure { notice = null; error = S.saveFailed(it.message ?: it.javaClass.simpleName) }
            rawBusy = false
        }
    }

    /** Show [open]'s camera, in place of a file or another camera. */
    fun startLive(label: String, open: () -> LiveSource) {
        if (rawBusy) return
        val prev = liveThread
        stopLive()
        scope.launch {
            // the camera may be the one just shown: its thread lets go of it first
            val r = withContext(Dispatchers.IO) { prev?.join(2000); runCatching(open) }
            r.onSuccess { src ->
                playing = false
                file?.let { old -> scope.launch(renderThread) { old.close() } }
                file = null; times = LongArray(0); clearMarks(); error = null; shown = null; image = null
                useOrientation("cam:$label")
                loadFlat("flat@cam:$label")
                live = src
                liveThread = Thread({ readLive(src) }, "camera").apply { isDaemon = true; start() }
            }.onFailure { error = S.cameraFailed("$label: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    /** The camera thread: every frame to the recording, the newest to the display. */
    private fun readLive(src: LiveSource) {
        var n = 0; var count = 0; var t0 = System.nanoTime(); val start = System.currentTimeMillis()
        val hist = History(src.width, src.height, src.baseEmissivity).also { history = it }
        try {
            while (live === src && !Thread.currentThread().isInterrupted) {
                val t = src.next(500)
                if (t != null) {
                    // the lens ring: learnt from the uncorrected frames, then taken off before
                    // the recording and the display see them
                    flatCapture?.let { c -> c.add(t); if (c.done) finishFlat(c) }
                    if (flatApply) flatNow?.apply(t, src.width, src.height)
                    synchronized(recLock) {
                        writer?.let { w ->
                            w.add(Renderer.orient(t, src.width, src.height, recRotation, recMirror))
                            val k = w.frames; scope.launch { recFrames = k }
                        }
                    }
                    hist.add(System.currentTimeMillis() - start, t)
                    liveFrames.value = LiveFrame(src, t, n++, System.currentTimeMillis() - start)
                    count++
                }
                val now = System.nanoTime()
                if (now - t0 >= 1_000_000_000L) {
                    val fps = count * 1e9f / (now - t0); val d = src.diag(); val w = src.warning
                    scope.launch { if (live === src) { liveFps = fps; liveInfo = d; liveWarning = w } }
                    count = 0; t0 = now
                }
            }
        } catch (e: Throwable) {
            if (live === src) scope.launch { error = S.cameraLost(e.message ?: e.javaClass.simpleName); stopLive() }
        } finally {
            runCatching { src.close() }
        }
    }

    fun stopLive() {
        stopRecording()
        val src = live ?: return
        live = null                                  // the camera thread sees it and closes the camera
        liveThread = null
        liveFps = 0f; liveInfo = ""; liveWarning = null
        flatCapture = null; flatCapturing = false; flatField = null; flatNow = null; flatNote = null
        if (file == null) { shown = null; image = null }
        liveFrames.value = null; history = null
        check(src !== live)
    }

    /** What [startRecording] writes, from the next one on. */
    var recordAs by mutableStateOf(Settings.recordAs); private set
    fun pickRecordAs(v: String) { recordAs = v; Settings.recordAs = v }

    /** Start writing the camera's frames to a new .mgt in [dir], and / or the pictures to an
     *  .mp4 of the same name ([recordAs]). */
    fun startRecording(dir: File) {
        val src = live ?: return
        val base = "LibreTherm_" + SimpleDateFormat("yyyyMMdd_HHmmss").format(Date())
        runCatching {
            dir.mkdirs()
            // the camera's own readings and emissivity (a custom ε is applied again on playback),
            // turned as shown, like the phone's
            val l = look
            val (ow, oh) = Renderer.orientedSize(src.width, src.height, l)
            val w = if (recordAs == REC_VIDEO) null else MgtWriter(File(dir, "$base.${MgtFile.EXT}"), ow, oh, src.baseEmissivity)
            val v = if (recordAs == REC_DATA) null else VideoWriter(File(dir, "$base.mp4")) { e ->
                scope.launch { error = S.recordFailed(e.message ?: e.javaClass.simpleName); if (w == null) stopRecording() }
            }
            synchronized(recLock) { recRotation = l.rotation; recMirror = l.mirror; writer = w; video = v }
            recFile = w?.file ?: v!!.file; recFrames = 0
            Settings.recordDir = dir.path
        }.onFailure { error = S.recordFailed(it.message ?: it.javaClass.simpleName) }
    }

    fun toggleRecording() {
        if (live == null) return
        if (recFile == null) { notice = null; startRecording(File(Settings.recordDir)); return }
        val data = recFile?.takeIf { it.extension == MgtFile.EXT }
        stopRecording()
        val v = ending
        if (v == null) { notice = data?.let { S.saved(it.path) }; return }
        // the video's last pictures are still being written
        scope.launch {
            withContext(Dispatchers.IO) { v.join() }
            val ok = v.frames > 0 && !v.failed
            val names = listOfNotNull(v.file.takeIf { ok }?.path, data?.let { if (ok) it.name else it.path })
            if (names.isNotEmpty()) notice = S.saved(names.joinToString(" + "))
        }
    }

    /** Close the recording; its video's end is written in the background ([finishVideo]). */
    fun stopRecording() {
        val (w, v) = synchronized(recLock) { (writer to video).also { writer = null; video = null } }
        if (w == null && v == null) return
        w?.let { runCatching { it.close() }.onFailure { e -> error = S.recordFailed(e.message ?: e.javaClass.simpleName) } }
        v?.finish(); ending = v
        recFile = null
    }

    /** Before the app goes: the video just stopped, to its end; one being exported is given up. */
    fun finishVideo() {
        exportCancel?.let { it.set(true); exportEnd.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        ending?.join(5000)
    }

    /** Length of the recording, ms. */
    fun durationMs(): Long = if (times.isEmpty()) 0 else times.last() - times.first()

    /** Frames per second from the timestamps. */
    fun fps(): Float = if (times.size < 2 || durationMs() <= 0) 0f else (times.size - 1) * 1000f / durationMs()

    companion object {
        /** ARGB pixels → a Compose image (Skia BGRA). */
        fun toImage(px: IntArray, w: Int, h: Int): ImageBitmap {
            // an ARGB int stored little-endian is B, G, R, A in memory — Skia's BGRA_8888 — so
            // one bulk copy instead of a per-pixel loop (the alpha byte is ignored: OPAQUE)
            val b = ByteArray(w * h * 4)
            java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer().put(px, 0, w * h)
            val bmp = Bitmap()
            bmp.allocPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE))
            bmp.installPixels(b)
            return bmp.asComposeImageBitmap()
        }
    }
}
