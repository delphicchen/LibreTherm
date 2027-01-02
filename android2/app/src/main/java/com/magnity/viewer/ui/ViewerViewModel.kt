package com.magnity.viewer.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.app.LocaleManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.LocaleList
import android.util.Log
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.magnity.viewer.R
import com.magnity.viewer.camera.RgbCamera
import com.magnity.viewer.media.ThermalStream
import com.magnity.viewer.media.VideoRecorder
import com.magnity.viewer.pipeline.AlignAhead
import com.magnity.viewer.pipeline.LiteRtSr
import com.magnity.viewer.pipeline.ArgbImage
import com.magnity.viewer.pipeline.GpuWarp
import com.magnity.viewer.pipeline.FlatField
import com.magnity.viewer.pipeline.FrameInterp
import com.magnity.viewer.pipeline.Fusion
import com.magnity.viewer.pipeline.FusionHd
import com.magnity.viewer.pipeline.HdOut
import com.magnity.viewer.pipeline.FusionCalibration
import com.magnity.viewer.pipeline.TempUnit
import com.magnity.viewer.pipeline.ImageOps
import com.magnity.viewer.pipeline.Measure
import com.magnity.viewer.pipeline.AutoGamma
import com.magnity.viewer.pipeline.RangeGlide
import com.magnity.viewer.pipeline.DetailEnhance
import com.magnity.viewer.pipeline.NcnnAlignNet
import com.magnity.viewer.pipeline.LiteRtAlign
import com.magnity.viewer.pipeline.NcnnUpscaler
import com.magnity.viewer.pipeline.SrDevice
import com.magnity.viewer.pipeline.Palettes
import com.magnity.viewer.pipeline.SrTier
import com.magnity.viewer.pipeline.TemporalDenoise
import com.magnity.viewer.pipeline.TnrMotion
import com.magnity.viewer.usb.Gain
import com.magnity.viewer.usb.Hik4117Source
import com.magnity.viewer.usb.MagDeviceWrapper
import com.magnity.viewer.usb.ThermalSource
import com.magnity.viewer.usb.ThermalSources
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One processed display frame + measurement results. */
/** The gain chip's choice: a fixed gain, or [AUTO] (switches by the scene, see
 *  [ViewerViewModel.autoGainStep]). */
enum class GainMode { HIGH, LOW, AUTO }

data class FrameResult(
    val bitmap: android.graphics.Bitmap,  // palette-mapped, oriented, upscaled (w·k × h·k)
    val w: Int,                   // native oriented grid — stats, markers, SPOT live here
    val h: Int,
    val tempMin: Float,
    val tempMax: Float,
    val minPos: Int,              // index into the oriented native grid
    val maxPos: Int,
    val fpa: Long?,
    val scaleLoC: Float,          // display range in °C (colour bar labels)
    val scaleHiC: Float,
    val emissivity: Float,        // ε in effect for this frame (stamped into captures)
    /** Oriented native grid of absolute °C, before any denoising — what SPOT reads and
     *  what the .mgt temperature file stores. Read-only: it is the pipeline's buffer. */
    val temps: FloatArray,
    /** Where the thermal grid sits inside [bitmap], normalized; null = it fills it
     *  (everything except the wide-search fusion mode). Markers and taps map through it. */
    val inset: android.graphics.RectF? = null,
    /** Wide search: the registration (zoom, dx, dy) and the window (left, top, side) this
     *  frame was composed with ([Fusion.wideWindow]) — the screen scales it to a pinched
     *  [ViewerViewModel.wideView] until the next frame catches up. */
    val wide: FloatArray? = null,
    /** The visible camera's AF window in normalized [bitmap] coordinates — the patch the
     *  AUTO object distance is measured on. Null = fusion off or the crosshair is off. */
    val afBox: android.graphics.RectF? = null,
    /** AF regions the HAL reports using, in the same coordinates as [afBox]
     *  (diagnostics). Null = not reported, fusion off or the crosshair is off. */
    val afHalBoxes: List<android.graphics.RectF>? = null,
    /** The camera's own picture ([ThermalSource.videoFrame]): no temperatures — [temps]
     *  is empty, min/max are NaN, readouts, markers and the colour bar stay off. */
    val videoOnly: Boolean = false,
    /** A display-only in-between frame ([ViewerViewModel.frameInterp]): the picture is
     *  interpolated, everything else is the previous real frame's. */
    val interpolated: Boolean = false,
    /** An in-between frame drawn on the GPU ([GpuWarp]): the two real frames and the flow
     *  between them. [bitmap] then stays the previous real frame's — what anything that does
     *  not draw the warp shows. */
    val warp: GpuWarp.Frame? = null,
    /** Wide search's parts before they were put together, kept while frame interpolation
     *  makes in-between frames there ([WideSrc]); null otherwise. */
    val wideSrc: WideSrc? = null,
    /** What a fused frame was made of; null = no visible camera in it. */
    val fused: FusedShot? = null,
)

/** The visible frame drawn into a fused frame, the mounting [rotation] that turns it upright,
 *  and the thermal frame [p]: the visible and infrared photos saved with the fused one are
 *  drawn from these, so all three show the same moment. */
class FusedShot internal constructor(
    val visible: RgbCamera.LumaFrame, val rotation: Int, internal val p: ViewerViewModel.Prepared,
)

/**
 * One wide-search frame before the visible went round it: the thermal picture ([px],
 * [w]×[h]), the visible frame and the placement
 * [Fusion.composeWide] drew them with. Frame interpolation moves the thermal picture half
 * way to the next one and puts it into a visible frame of the moment in between; the
 * inset's place needs no search, it is the two real frames' average.
 */
class WideSrc(
    val px: IntArray, val w: Int, val h: Int,
    val luma: RgbCamera.LumaFrame, val strength: Float,
    val zoom: Float, val dx: Float, val dy: Float, val rotation: Int, val view: Float,
) {
    /** [px] as a Bitmap, for the GPU warp (present thread, made once). */
    var bitmap: android.graphics.Bitmap? = null
}

/**
 * Live viewer state. Temperature comes from the factory SDK only — it reports absolute
 * °C and runs its own NUC and shutter management.
 *
 * Our own reconstruction pipeline (FactoryNuc + Radiometry + flat-field + seam fixes)
 * was removed on 2026-09-16; see docs/OWN_PIPELINE_REMOVED.md for what it did and how to
 * bring it back from git history.
 */
class ViewerViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        const val TAG = "MagViewer"
        const val ACTION_USB_PERMISSION = "com.magnity.viewer.USB_PERMISSION"
        /** LocationManager.FUSED_PROVIDER, which the SDK only has from Android 12. */
        internal const val FUSED_PROVIDER = "fused"
        /** AUTO 1/Z smoothing factor per thermal frame (~0.3 s time constant). */
        internal const val AUTO_INVZ_ALPHA = 0.15f
        /** AI 對齊 loop gain per answer at full confidence: small while the picture sits right
         *  (no shaking), growing to 1 as the error goes from ERR_LO to ERR_HI of the thermal
         *  frame — a real change of distance is followed in 1–3 answers. A fixed 0.3 took ~9
         *  and the overlay slid along the parallax line (fusion_train/scripts/sim_step.py). */
        internal const val ALIGN_GAIN = 0.15f
        internal const val ALIGN_ERR_LO = 0.01f
        internal const val ALIGN_ERR_HI = 0.04f
        /** Gain across the parallax line: calibration error does not move with the scene. */
        internal const val ALIGN_OFF_GAIN = 0.05f
        /** Confidence (softmax peak over 165 shifts): below LO no update, full gain from HI,
         *  and a lock is only taken from ACQ. search32d on the phone dumps: matched scenes
         *  0.3–0.8, a wrong visible p99 ~0.45 — so a lock also needs to be close to the
         *  parallax line (ALIGN_ACQ_*): 1 wrong lock in 612, right scenes in 2 answers
         *  (fusion_train/scripts/sim_twostage.py). 2.16 updated from 0.05, so close-up false
         *  matches (0.07–0.10) drove the distance to the 0.4 m limit. */
        internal const val ALIGN_CONF_LO = 0.2f
        internal const val ALIGN_CONF_HI = 0.45f
        internal const val ALIGN_CONF_ACQ = 0.35f
        /** Taking a lock: at most this far across the parallax line (visible-frame fraction),
         *  and the second look this close along it (m⁻¹) to where the wide one pointed. */
        internal const val ALIGN_ACQ_CROSS = 0.04f
        internal const val ALIGN_ACQ_STEP = 0.25f
        /** Answers in a row below ALIGN_CONF_LO (~5 s) before the image distance is dropped. */
        internal const val ALIGN_LOST = 40
        /** Image ranging: nearest 0.4 m — nearer, the thermal footprint leaves the visible
         *  frame (MAG160 on the 14T Pro). */
        internal const val IMG_MAX_INVZ = 2.5f
        /** The cross-line correction c0 + c1·(1/Z) (frame fractions; c1 per m⁻¹): a parallax
         *  line fitted from two calibrated distances can be tilted, and its error across the
         *  line grows as the object comes closer — 2.16's fixed ±0.05 ran out close up. */
        internal const val ALIGN_C0_MAX = 0.05f
        internal const val ALIGN_C1_MAX = 0.04f
        /** Per unmatched answer, the cross-line correction fades (half in ~65 answers). */
        internal const val ALIGN_DECAY = 0.989f
        /** Unmatched answers before the lock is given up. */
        internal const val ALIGN_SCAN = 8
        /** The wide look is centred here (1/Z): its ±0.7 of the footprint covers 0…2.5 m⁻¹. */
        internal const val ALIGN_WIDE_INVZ = 1.2f
        /** Nothing found for ALIGN_IDLE answers: from then on one look per ALIGN_IDLE_MS. */
        internal const val ALIGN_IDLE = 24
        internal const val ALIGN_IDLE_MS = 200L
        /** Quiet answers before the wide look's NPU model is compiled. */
        internal const val ALIGN_CALM = 30
        /** 2 Hz ticks out of the calibrated range before the align panel opens (1.5 s). */
        internal const val PROMPT_TICKS = 3
        /** Share of the previous smoothed edge map kept per visible frame — kills
         *  frame-to-frame Sobel flicker at the cost of one frame of trail. */
        internal const val EDGE_IIR_KEEP = 0.5f
        /** Sensor pixels added around the sampled patch when computing EDGES, so a small
         *  registration drift stays inside what already has history. */
        internal const val EDGE_ROI_MARGIN = 8
        /** Wide search's on-screen zoom changes by this factor per +/− tap. */
        private const val WIDE_VIEW_STEP = 1.25f
        /** Upper limit of the picture's on-screen zoom ([viewZoom]). */
        const val VIEW_ZOOM_MAX = 8f
        /** The fusion zoom's default: also the mark of "never set" (see [zoomInEffect]). */
        const val DEFAULT_FUSION_ZOOM = 1.6f
        /** Per-frame processing stages timed for the status line, in order. */
        internal val STAGES = arrayOf("in", "dn", "rng", "up", "fuse", "bmp", "rec")
        /** Real frames further apart than this are not interpolated (a stall, or so slow
         *  that half-way motion is a guess). */
        private const val INTERP_MAX_GAP_MS = 200f
        /** A camera's own picture is stretched over no fewer than this (20 grey levels, X3Frames.brightness). */
        private const val PICTURE_MIN_SPAN = 2f
        /** Wide search interpolates a camera slower than this (frames/s; the MAG160's 15),
         *  and stops above [WIDE_INTERP_OFF_FPS]: at 25/s (Tiny, HIK) it is smooth already
         *  and twice the pictures would cost about twice the work. */
        private const val WIDE_INTERP_ON_FPS = 18f
        private const val WIDE_INTERP_OFF_FPS = 22f
        /** The Debug overlay's text changes at most this often (it is read, not watched). */
        private const val DEBUG_EVERY_MS = 250L
        /** The GPU warp's off-screen frame against the CPU warp's: below this, the CPU warps.
         *  The two differ only in rounding (the GPU samples once, in half floats). */
        private const val GPU_WARP_MIN_DB = 35.0
        private val NO_PX = IntArray(0)
        /** Past fields kept for a multi-frame upscaler (v6 takes 2; room for up to 5 frames). */
        private const val SR_HISTORY_MAX = 4
        /** AUTO gain (InfiRay's autoGainSwitch values): high → low when this share of the
         *  pixels is above GAIN_UP_C, low → high when this share is below GAIN_DOWN_C, each
         *  held for GAIN_TRIGGER_MS; no new switch within GAIN_HOLD_MS of the last one. */
        const val GAIN_UP_C = 130f
        internal const val GAIN_UP_SHARE = 0.10f
        const val GAIN_DOWN_C = 110f
        internal const val GAIN_DOWN_SHARE = 0.95f
        internal const val GAIN_TRIGGER_MS = 5000L
        internal const val GAIN_HOLD_MS = 7000L
        // auto AF (autoFocusStep)
        internal const val AF_GRID = 8
        internal const val AF_SETTLE_MS = 2500L
        internal const val AF_STILL_MS = 1000L
        internal const val AF_GAP_MS = 4000L
        internal const val AF_STILL = 0.04f
        internal const val AF_SCENE = 0.15f
        internal const val AF_MIN_SPAN_C = 3f
        /** Manual focus (volume keys): the shortest gap between two steps. */
        internal const val FOCUS_STEP_MS = 300L
        /** A frozen stream ([ThermalSource.frozenSince]): FFC after this long, reconnect
         *  after the longer one — not counting the first seconds after connect or a gain
         *  switch, while the module may still hold its picture. */
        private const val FROZEN_FFC_MS = 4000L
        private const val FROZEN_RECOVER_MS = 10_000L
        private const val FROZEN_GRACE_MS = 8000L
        /** .mgt frames waiting for the writer thread before new ones are dropped (~2 s). */
        internal const val THERMAL_BACKLOG_MAX = 50
        private const val ST_IN = 0; private const val ST_DN = 1; private const val ST_RNG = 2
        internal const val ST_UP = 3; private const val ST_FUSE = 4; private const val ST_BMP = 5
        private const val ST_REC = 6
        /** Smoothing of the stage timings (≈ the last 10 frames). */
        internal const val STAGE_EMA = 0.1f
        /** Calibration wizard: suggested distance per step (m; the first, far one also takes ∞). */
        val WIZARD_STEPS_M = floatArrayOf(3f, 1f, 0.5f, 0.3f)
        /** Simple wizard: far, then two nearer points whose distance comes from the lens
         *  spacing ([FusionCalibration.invZFromParallax]) — nothing to measure there. */
        val WIZARD_SIMPLE_STEPS_M = floatArrayOf(3f, 1f, 0.4f)
        /** Nearer than the far point by at least this (1/m), or the two are one distance. */
        const val WIZARD_MIN_DINVZ = 0.2f
        /** A wizard sample further than this from the fitted line is flagged for a redo. */
        const val WIZARD_MAX_RESIDUAL_PX = 3f
        /** Consecutive frames one press of the fusion debug dump saves. */
        internal const val FUSION_DUMP_FRAMES = 10
        // the auto range's glide (0.4 s) and AUTO γ's (1 s, slower, or the two together make the
        // picture pump) are in pipeline/AutoDisplay.kt, shared with the desktop app
        /** Default [minSpan], °C: a few times an uncooled core's noise (~50 mK), still
         *  narrow enough to show half-degree differences in the middle of the palette. */
        const val DEFAULT_MIN_SPAN = 1.0f
        /** Thermal SR speed guard: frames skipped after it loads (Vulkan warm-up), frames
         *  measured before judging, and the share of the camera's rate it must keep. */
        private const val SR_WARMUP_FRAMES = 25
        private const val SR_CHECK_FRAMES = 50
        private const val SR_MIN_RATE_SHARE = 0.65f
        /** On a large frame the averaging is half of the CPU's work: high quality goes back sooner there. */
        private const val SR_LARGE_HD_SHARE = 0.85f
        /** Steps the speed guard takes high quality back in ([hdSteps]). */
        internal const val HD_STEPS = 2
        /** Frames of more pixels than this are large ([largeFrame]): above 256×192. */
        internal const val LARGE_FRAME = 256 * 192
        /** Thermal SR's 4× picture is doubled ([HdOut]) up to this long a side: a 160×120 camera's.
         *  A 256×192 one's has nearly a phone screen's pixels already. */
        private const val HD_TWICE_MAX_SIDE = 720
    }

    /** The Thermal SR panel's choices, heaviest first: [MAX] the deep network only 160×120
     *  cameras have, [FULL]…[MICRO] the same ones for every camera ([SrTier]), [NATIVE] = the
     *  sensor's own grid. */
    enum class SrSize { MAX, FULL, MEDIUM, LITE, MICRO, NATIVE }

    /** The connected camera's source; swapped in [connect] when another kind is plugged in. */
    @Volatile var sdk: ThermalSource = MagDeviceWrapper(); internal set

    // ---- UI state ---------------------------------------------------------------

    /** UI text in the app's current language. Status and notices are built with it, so a
     *  line already on screen stays in the old language until it is next replaced. */
    fun str(@StringRes id: Int, vararg args: Any): String =
        getApplication<Application>().getString(id, *args)

    internal fun plural(@PluralsRes id: Int, n: Int, vararg args: Any): String =
        getApplication<Application>().resources.getQuantityString(id, n, *args)

    // Per-app language (Android 13+ LocaleManager): the system stores it, shows it under
    // Settings → Apps → Language too, and applies it without restarting the activity.
    // "" = follow the system — the only choice before Android 13, where the drawer hides it.
    val languageSelectable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    var appLanguage by mutableStateOf(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            app.getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
        else ""); private set

    fun setLanguage(tag: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        getApplication<Application>().getSystemService(LocaleManager::class.java)
            .applicationLocales = LocaleList.forLanguageTags(tag)
        appLanguage = tag
    }

    var status by mutableStateOf(str(R.string.st_disconnected)); internal set
    var connected by mutableStateOf(false); internal set
    /** The picture holds still; the visible frames behind it are kept, for a photo of it. */
    var paused: Boolean
        get() = pausedState
        set(v) {
            pausedState = v
            if (rgbCameraLazy.isInitialized()) rgbCamera.keepFull = v
        }
    private var pausedState by mutableStateOf(false)

    // User settings persist across runs (SharedPreferences); runtime state below does not.
    internal val prefs = app.getSharedPreferences("viewer_settings", Context.MODE_PRIVATE)
    private fun pref(key: String, def: Boolean, onSet: (Boolean) -> Unit = {}) =
        Persisted(prefs, key, def, { k, d -> getBoolean(k, d) }, { k, v -> putBoolean(k, v) },
                  onSet = onSet)
    private fun pref(key: String, def: Int, onSet: (Int) -> Unit = {}) =
        Persisted(prefs, key, def, { k, d -> getInt(k, d) }, { k, v -> putInt(k, v) },
                  onSet = onSet)
    private fun pref(key: String, def: Float, skipWrite: () -> Boolean = { false },
                     onSet: (Float) -> Unit = {}) =
        Persisted(prefs, key, def, { k, d -> getFloat(k, d) }, { k, v -> putFloat(k, v) },
                  skipWrite, onSet)

    /** The user's temperature points for the Thermal Master X3 ([com.magnity.viewer.usb.X3Calibration]). */
    var x3Points by Persisted(prefs, "x3_points", "", { k, d -> getString(k, d) ?: d }, { k, v -> putString(k, v) },
        onSet = { com.magnity.viewer.usb.X3Calibration.current = com.magnity.viewer.usb.X3Calibration.parse(it) })

    /** The spot now hottest / coldest in the X3's picture is at [celsius]. */
    fun addX3Point(hottest: Boolean, celsius: Float) {
        val answer = (sdk as? com.magnity.viewer.usb.X3Source)?.steadyAnswer(hottest)
        val with = answer?.let { com.magnity.viewer.usb.X3Calibration.current.plus(it, celsius) }
        if (with != null) x3Points = with.text()
        notice = str(if (answer == null) R.string.n_x3_cal_steady else if (with == null) R.string.n_x3_cal_odd else R.string.n_x3_cal_added)
    }

    var paletteName by Persisted(prefs, "palette", Palettes.NAMES.first(),
        { k, d -> getString(k, d)?.takeIf { it in Palettes.NAMES } ?: d },
        { k, v -> putString(k, v) })
    var autoScale: Boolean by pref("auto_scale", true) { auto ->
        // the auto range is kept in memory only; save it when it becomes the manual range
        if (!auto) prefs.edit().putFloat("scale_lo", scaleLo).putFloat("scale_hi", scaleHi).apply()
    }
    // Module measurement range the manual scale slider spans: the current gain's span on
    // a camera that switches gain, else the MAG160 spec (its SDK does not report one).
    val tempMinC: Float get() = (gainSpans[gainNow] ?: fixedSpan)?.start ?: -20f
    val tempMaxC: Float get() = (gainSpans[gainNow] ?: fixedSpan)?.endInclusive ?: 150f
    var scaleLo: Float by pref("scale_lo", 0f, skipWrite = { autoScale })   // manual display range, °C
    var scaleHi: Float by pref("scale_hi", 100f, skipWrite = { autoScale })
    /** Auto range is never narrower than this (°C); see [ImageOps.autoRange]. */
    var minSpan: Float by pref("min_span", DEFAULT_MIN_SPAN)
    /** Display gamma (contrast curve) of the palette, see [Palettes.lut]; display only. */
    var displayGamma: Float by pref("display_gamma", 1f)
    /** AUTO γ (the colour bar's AUTO button): γ follows the scene so its median
     *  temperature gets the palette's middle colour; a manual γ turns it off. */
    var autoGamma by pref("auto_gamma", false)
    /** The γ AUTO picked last (0.05 steps, glides like the range). */
    var autoGammaValue by mutableFloatStateOf(1f); private set
    private val autoGammaCalc = AutoGamma()       // processing thread
    /** The γ the picture uses: AUTO's or the manual one. */
    val shownGamma: Float get() = if (autoGamma) autoGammaValue else displayGamma
    /** The palette LUT as shown: [paletteName] through [shownGamma]. */
    fun displayLut(): IntArray = Palettes.lut(paletteName, shownGamma)
    // default = camera plugged straight into the phone's USB-C port, portrait UI
    var rotation by pref("rotation", 90)            // 0/90/180/270 clockwise
    var mirror by pref("mirror", true)
    var upscale by pref("upscale", 4)               // 4 = Thermal SR, 1 = the sensor's own grid
    /** The user chose Thermal SR over frame rate; the speed guard stays out of it. */
    var srKeepSlow by pref("sr_keep_slow", false)
    /** Thermal SR model size the user picked ([chooseSrSize]); a lighter one runs cooler.
     *  When none of that size is installed, the full model runs. */
    var srTier by Persisted(prefs, "sr_tier", SrTier.FULL,
        { k, d -> runCatching { SrTier.valueOf(getString(k, d.name)!!) }.getOrDefault(d) },
        { _, v -> putString(tierKey(), v.name) },
        onSet = { ncnnReload = true }); internal set
    /** The camera has more than [LARGE_FRAME] pixels (Thermal Master X3): its own remembered size, lite
     *  until another is picked — the only one that kept the camera's 30 fps on a Snapdragon 8 Gen 3 (#104). */
    @Volatile internal var largeFrame = false
    private fun tierKey() = if (largeFrame) "sr_tier_large" else "sr_tier"
    private fun startTier() = if (largeFrame) SrTier.LITE else SrTier.FULL
    internal fun savedTier(): SrTier = startTier().let { d ->
        runCatching { SrTier.valueOf(prefs.getString(tierKey(), d.name)!!) }.getOrDefault(d)
    }

    /** High quality: Thermal SR's pictures averaged over time and, on a small sensor, twice the
     *  pixels ([HdOut]); fusion from the visible camera's 1280×960 frames ([FusionHd]). Off =
     *  the picture up to 2.24. */
    var hdPicture: Boolean by pref("hd_picture", true) {
        hdSteps = 0
        if (rgbCameraLazy.isInitialized() && rgbCamera.running) { rgbCamera.stop(); updateFusionCamera() }
    }
    /** What the speed guard took back of it: 1 = the doubled pixels, 2 = all of it. */
    internal var hdSteps by pref("hd_steps", 0)

    /** How Thermal SR finishes a w×h picture now (render thread); null = plain 4×. Twice the
     *  pixels only while they show: not inside wide search's smaller inset, and not when the CPU
     *  makes the in-between frames (its warp's time goes with the pixels). */
    internal fun hdOut(w: Int, h: Int, stream: Int, fresh: Boolean, texture: Boolean = true): HdOut? {
        val detail = if (stream != HdOut.PLAYBACK) detailStrength else 0f
        if (!hdPicture || hdSteps >= HD_STEPS)
            return if (detail > 0f) HdOut(1, HdOut.ONCE, fresh, detail = detail) else null
        val cpuWarp = frameInterp && (android.os.Build.VERSION.SDK_INT < 33 || !interpGpu ||
            gpuWarpOk == false || accel == "GPU")
        val twice = hdSteps == 0 && 4 * maxOf(w, h) <= HD_TWICE_MAX_SIDE &&
            (stream != HdOut.LIVE || !(cpuWarp || fusionOn && fusionMode == Fusion.Mode.SEARCH))
        return HdOut(if (twice) 2 else 1, stream, fresh, texture, detail)
    }

    /** The full size at 160×120 as the lighter network the bigger cameras run: less work for
     *  about the same picture (sr_train/PLAN_V8.md, v8h). Other frame sizes have only that one. */
    var srLight by pref("sr_full_light", false) { ncnnReload = true }; private set

    /** Where Thermal SR runs ([chooseSrDevice], the processor tag's menu). */
    var srDevice by Persisted(prefs, "sr_device", SrDevice.AUTO,
        { k, d -> runCatching { SrDevice.valueOf(getString(k, d.name)!!) }.getOrDefault(d) },
        { k, v -> putString(k, v.name) },
        onSet = { ncnnReload = true }); private set
    /** NPU models with int8 weights (Thermal SR's full size, AI 對齊) instead of fp32: less
     *  work for the NPU; not on Snapdragon. The processor panel's row, for comparing the draw. */
    var npuInt8 by pref("npu_int8", true); private set
    /** Thermal SR runs an int8-weight model now (written only when it changes; render thread). */
    var srInt8Now by mutableStateOf(false); private set
    fun chooseNpuInt8(on: Boolean) {
        if (on == npuInt8) return
        npuInt8 = on
        ncnnReload = true
        // the align thread opens its net again, as the first time
        runCatching { alignExec.execute {
            alignNpu?.close(); alignNpu = null; alignOnNpu = false; alignNpuTried = false
            alignNpuWide?.close(); alignNpuWide = null; alignWideTried = false
        } }
    }
    /** What the processor menu can offer here; NPU and GPU are looked for when it first opens
     *  ([findSrDevices]), not at start: that loads their runtimes. */
    var srDevicesPresent by mutableStateOf(setOf(SrDevice.AUTO, SrDevice.CPU)); private set
    private var srDevicesFound = false
    /** The NPU picked by hand but not to be had has been said, for this pick. */
    @Volatile private var srDeviceNoted = false

    fun findSrDevices() {
        if (srDevicesFound) return
        srDevicesFound = true
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val npu = runCatching { LiteRtSr.npuAvailable(ctx) }.getOrDefault(false)
            val gpu = NcnnUpscaler.gpuAvailable()
            srDevicesPresent = buildSet {
                add(SrDevice.AUTO)
                if (npu) add(SrDevice.NPU)
                if (gpu) add(SrDevice.GPU)
                add(SrDevice.CPU)
            }
        }
    }

    /** The processor menu's pick. A fresh start for the speed guard, which may have stepped
     *  down or switched Thermal SR off for the old processor: the full model again (a size
     *  picked by hand stays). The menu is Thermal SR's, so it turns Thermal SR on. */
    fun chooseSrDevice(d: SrDevice) {
        if (d == srDevice) return
        if (srSteppedForSpeed) srTier = startTier()
        srSteppedForSpeed = false
        srSwitchedForSpeed = false
        srFullV6 = false
        srDeviceNoted = false
        srDevice = d                        // reloads the model
        upscale = 4
    }

    /** Only 160×120 cameras have the deep network ([SrSize.MAX]). */
    private fun hasMax(w: Int, h: Int) = w * h == 160 * 120

    /** What a model size is called on a w×h camera, in the panel and in notices. */
    private fun sizeOf(t: SrTier, light: Boolean, w: Int, h: Int): SrSize = when (t) {
        SrTier.FULL -> if (hasMax(w, h) && !light) SrSize.MAX else SrSize.FULL
        SrTier.MEDIUM -> SrSize.MEDIUM
        SrTier.LITE -> SrSize.LITE
        SrTier.MICRO -> SrSize.MICRO
    }

    /** The sizes a w×h camera can pick from: the installed ones, and native. */
    fun srSizes(w: Int, h: Int): List<SrSize> = SrSize.entries.filter { z ->
        when (z) {
            SrSize.NATIVE -> true
            SrSize.MAX -> hasMax(w, h) && SrTier.FULL in srTiers
            else -> SrTier.valueOf(z.name) in srTiers
        }
    }

    /** The size in use; [srFullV6]: the speed guard's own step from the deep network. */
    fun srSize(w: Int, h: Int): SrSize =
        if (!thermalSrActive) SrSize.NATIVE else sizeOf(srTier, srLight || srFullV6, w, h)

    /** The Thermal SR panel's pick; after the speed guard stepped down or switched Thermal SR
     *  off, picking a size again = keep it. */
    fun chooseSrSize(z: SrSize, w: Int, h: Int) {
        if (z == SrSize.NATIVE) { upscale = 1; return }
        if (srSteppedForSpeed || srSwitchedForSpeed) srKeepSlow = true
        if (hasMax(w, h) && (z == SrSize.MAX || z == SrSize.FULL)) (z == SrSize.FULL).let { if (srLight != it) srLight = it }
        srFullV6 = false              // the deep network again, if that is the one picked
        hdSteps = 0                   // and its high quality is measured afresh
        srTier = if (z == SrSize.MAX) SrTier.FULL else SrTier.valueOf(z.name)
        upscale = 4
    }
    var spatialDenoise by pref("spatial_denoise", true)
    /**
     * The thermal SR model was trained on noisy, FPN-degraded input and denoises on its
     * own; a bilateral pass in front of it only removes detail the model reconstructs from
     * and costs frame time. Spatial denoise is skipped while this is true — the saved
     * setting is untouched, so it comes back with the native picture. Temporal denoise
     * stays: a single-frame model cannot remove frame-to-frame flicker.
     */
    val thermalSrActive: Boolean get() = upscale > 1
    var temporalDenoise by pref("temporal_denoise", true)   // display only — readouts stay per-frame
    /** Display frame interpolation ×2 (see [presentNow]); display only. */
    var frameInterp by pref("frame_interp", false)
    /** Frame interpolation's warp on the GPU (Android 13+, [GpuWarp]) rather than the CPU:
     *  the Debug-only switch for A/B tests. Its one-off check can still turn it off. */
    var interpGpu by pref("interp_gpu", true)
    /** The processor panel ([AccelPanel]) is open. */
    var accelPanel by mutableStateOf(false)
    /** The Thermal SR panel ([SrPanel]) is open. */
    var srPanel by mutableStateOf(false)
    /** One of them is: the render thread takes their figures. */
    private val panelOpen: Boolean get() = accelPanel || srPanel
    /** The panels' figures, about once a second while one is open. */
    internal var accelStats by mutableStateOf<AccelStats?>(null); private set
    var temporalStrength by pref("temporal_strength", 0.85f)
    /** The Tiny1C / 1B module's own temporal filter: −1 = leave it as the module starts,
     *  0 = off … 3. Not stored in the module: set again on every connect and gain switch. */
    var moduleTnr by pref("module_tnr", -1); private set

    fun pickModuleTnr(level: Int) {
        moduleTnr = level
        if (!connected || !sdk.hasModuleTnr) return
        viewModelScope.launch(Dispatchers.IO) {
            if (!sdk.setModuleTnr(moduleTnrLevel())) notice = str(R.string.n_module_tnr_failed)
        }
    }

    /** The level to send for [moduleTnr] at the current gain: on a Tiny1C in low gain
     *  "default" means off — its own filter trails there, off removes them (issue #66). */
    internal fun moduleTnrLevel(): Int =
        if (moduleTnr < 0 && sdk.kind == "tiny1c" && gainNow == Gain.LOW) 0 else moduleTnr

    /** Set again after a gain switch: the module may take its own TNR default with the gain,
     *  and a Tiny1C on "default" changes level with it. */
    internal fun reapplyModuleTnr() {
        if (sdk.hasModuleTnr && (moduleTnr >= 0 || sdk.kind == "tiny1c")) sdk.setModuleTnr(moduleTnrLevel())
    }

    /** The Tiny1C / 1B / 2C module's auto FFC: −1 = as the module starts, 0 = off (only the
     *  FFC button), else every that many s. The module's own schedule on a Tiny1C — an app
     *  timer would shutter on top of it; a Tiny1B ignores it, so its source runs the interval
     *  as an app timer (issue #62); a Tiny2C's has no known unit, so it does the same with the
     *  module's own off (#81). Not stored in the module: set again on every connect. */
    var ffcInterval by pref("ffc_interval", -1); private set

    fun pickFfcInterval(seconds: Int) {
        ffcInterval = seconds
        if (!connected || !sdk.hasFfcSchedule) return
        viewModelScope.launch(Dispatchers.IO) {
            if (!sdk.setFfcInterval(seconds)) notice = str(R.string.n_ffc_interval_failed)
        }
    }

    /** Flat field ([FlatField]: a bigger / add-on lens's ring) of this camera at this gain,
     *  subtracted from every frame while [flatFieldOn]; recordings get the corrected field. */
    var flatFieldOn by pref("flat_field_on", true)
    var flatField by mutableStateOf<FlatField?>(null); private set
    var flatCapturing by mutableStateOf(false); internal set
    @Volatile internal var flatCapture: FlatField.Capture? = null

    private fun flatKey() = "flat@${sdk.kind}" + if (gainSpans.isEmpty()) "" else "@${gainNow.name}"
    internal fun loadFlatField() { flatField = FlatField.decode(prefs.getString(flatKey(), null)) }

    fun startFlatCapture() {
        if (!connected || flatCapture != null) return
        flatCapture = FlatField.Capture(sdk.width, sdk.height)
        flatCapturing = true
        notice = str(R.string.n_flat_hold)
    }

    /** Processing thread: one frame (°C, sensor orientation, no flat field yet). */
    private fun flatCaptureStep(degC: FloatArray) {
        val c = flatCapture ?: return
        c.add(degC)
        if (!c.done) return
        flatCapture = null
        val res = c.result()
        val key = flatKey()
        viewModelScope.launch {
            flatCapturing = false
            val f = res.field
            if (f == null) {
                notice = if (res.moved) str(R.string.n_flat_moved, TempUnit.fmtDelta(res.movedC))
                         else str(R.string.n_flat_failed, TempUnit.fmtDelta(res.spanC, 0))
                return@launch
            }
            prefs.edit().putString(key, f.encode()).apply()
            flatField = f
            flatFieldOn = true
            notice = if (res.small) str(R.string.n_flat_small, TempUnit.fmtDelta(f.spanC, 2))
                     else str(R.string.n_flat_done, TempUnit.fmtDelta(f.spanC))
        }
    }

    fun clearFlatField() {
        prefs.edit().remove(flatKey()).apply()
        flatField = null
    }
    /** DDE on the display, after Thermal SR (cpp/sr_detail.h; without it [DetailEnhance]); 0 = off … 1;
     *  palette no longer linear in °C while on. "detail_enhance": the on / off up to 2.30. */
    var detailStrength by pref("detail_strength", if (prefs.getBoolean("detail_enhance", false)) 1f else 0f)
    var showMaxRoi by pref("show_max", true)
    /** How long the on-screen MIN / MAX / CTR / ROI numbers hold, in ms: 500 / 1000 / 2000
     *  (2, 1 or 0.5 Hz; every frame was too fast to read). The MAX / MIN markers move at
     *  the same pace; captures stay per frame ([readingsOf]). */
    var readoutMs by pref("readout_ms", 1000)
    /** Focus by itself (MobIR 2S / 2T): after connecting, and when the camera holds still
     *  on a new scene ([autoFocusStep]). */
    var autoFocus by pref("auto_focus", true)
    var showMinRoi by pref("show_min", true)
    var showCenter by pref("show_center", true)
    /** Temperatures shown in °F (display only; see [TempUnit]). */
    var fahrenheit by pref("temp_f", false) { TempUnit.fahrenheit = it }
    /** The marks' shape ([MarkerStyle]), on screen, in playback and in captures. */
    var markerStyle by pref("marker_style", MarkerStyle.DEFAULT) { MarkerStyle.current = it }
    /** The settings drawer's open cards, a bit each (measuring and picture at first). */
    var drawerCards by pref("drawer_cards", 0b11)
    /** Target emissivity handed to the SDK, (0, 1]; applied on connect and on change. */
    var emissivity: Float by pref("emissivity", 1.0f, onSet = { applyEmissivity() })
    /** Write the phone's location into snapshots and videos (needs precise location). */
    var geotag: Boolean by pref("geotag", false) { updateLocationUpdates() }
    /** Latest fix while [geotag] is on; null = none yet. */
    var location by mutableStateOf<Location?>(null); internal set
    // the compat listener: before Android 11 LocationListener's other callbacks are abstract,
    // and a bare lambda dies with AbstractMethodError when the system calls one
    internal val locationListener = LocationListenerCompat { location = it }
    internal var locationActive = false

    // ---- visible-camera fusion (beta) ----
    var fusionOn: Boolean by pref("fusion_on", false) { updateFusionCamera() }
    var fusionMode by Persisted(prefs, "fusion_mode", Fusion.Mode.EDGES,
        { k, d -> runCatching { Fusion.Mode.valueOf(getString(k, d.name)!!) }.getOrDefault(d) },
        { k, v -> putString(k, v.name) })
    var fusionStrength by pref("fusion_strength", 0.6f)
    // manual registration: the visible FOV (~75°) is wider than the thermal lens (~50°)
    var fusionZoom by pref("fusion_zoom", DEFAULT_FUSION_ZOOM)
    var fusionDx by pref("fusion_dx", 0f)
    var fusionDy by pref("fusion_dy", 0f)
    var fusionRotation by pref("fusion_rotation", 90)   // visible sensor → portrait
    /** Wide search's on-screen zoom around the thermal footprint (the +/− buttons over the
     *  picture): 1 = the whole visible frame, up to [wideViewMax], where the footprint
     *  fills the screen as in overlay. Session only: wide search opens on the whole frame. */
    var wideView by mutableFloatStateOf(1f); private set
    /** The registration zoom of the last wide-search frame: [wideView]'s upper limit. */
    var wideViewMax by mutableFloatStateOf(1f); internal set
    /** Processing thread: the last wide-search compose's registration + window. */
    internal var fusedWide: FloatArray? = null
    fun wideZoomIn() { wideView = (wideView * WIDE_VIEW_STEP).coerceAtMost(wideViewMax) }
    fun wideZoomOut() { wideView = (wideView / WIDE_VIEW_STEP).coerceAtLeast(1f) }
    /** Pinch in wide search: [wideView] by [factor]; the screen bridges to the next frame. */
    fun wideZoomBy(factor: Float) { wideView = (wideView * factor).coerceIn(1f, wideViewMax.coerceAtLeast(1f)) }

    /** On-screen zoom of the picture outside wide search (pinch; the 1× button glides
     *  back): display only — readings, the colour range, snapshots and recordings keep the
     *  whole frame. [viewCx] / [viewCy]: the shown window's centre, 0..1 across the
     *  picture. Session only, like [wideView]. */
    var viewZoom by mutableFloatStateOf(1f); private set
    var viewCx by mutableFloatStateOf(0.5f); private set
    var viewCy by mutableFloatStateOf(0.5f); private set

    /** Zoom to [z], keeping the picture point under ([fx], [fy]) — 0..1 across the
     *  picture box — where it is on screen. */
    fun zoomViewAt(z: Float, fx: Float = 0.5f, fy: Float = 0.5f) {
        val z0 = viewZoom
        val z1 = z.coerceIn(1f, VIEW_ZOOM_MAX)
        val px = (fx - 0.5f) / z0 + viewCx
        val py = (fy - 0.5f) / z0 + viewCy
        viewZoom = z1
        setViewCentre(px - (fx - 0.5f) / z1, py - (fy - 0.5f) / z1)
    }

    /** Moves the zoomed picture by ([dx], [dy]), fractions of the picture box. */
    fun panView(dx: Float, dy: Float) = setViewCentre(viewCx - dx / viewZoom, viewCy - dy / viewZoom)

    private fun setViewCentre(cx: Float, cy: Float) {
        val h = 0.5f / viewZoom              // the window never leaves the picture
        viewCx = cx.coerceIn(h, 1f - h)
        viewCy = cy.coerceIn(h, 1f - h)
    }

    fun resetView() { viewZoom = 1f; viewCx = 0.5f; viewCy = 0.5f }
    /** Straight-line spacing between the phone's lens and the thermal lens, cm (ruler);
     *  0 = not entered. What the simple wizard turns an alignment into a distance with. */
    var fusionBaselineCm by pref("fusion_baseline_cm", 0f)
    /** The align sliders replace the range/action rows while this is on. */
    var fusionAligning by mutableStateOf(false)

    // ---- distance-compensated registration ----
    /** Where the object distance comes from; AUTO degrades to MANUAL while the
     *  lens focus distance is unreported or untrusted (see [effectiveDistanceSource]). */
    var fusionDistanceSource by Persisted(prefs, "fusion_dist_src",
        FusionCalibration.DistanceSource.MANUAL,
        { k, d -> runCatching {
            FusionCalibration.DistanceSource.valueOf(getString(k, d.name)!!) }.getOrDefault(d) },
        { k, v -> putString(k, v.name) })
    /** Manual slider position, linear in 1/Z over 0…[FusionCalibration.MAX_INVZ]. */
    var fusionManualInvZ by pref("fusion_manual_invz", 1f / 3f)
    /** Saved alignments at known distances, as a small JSON string. */
    var fusionCalibJson: String by Persisted(prefs, "fusion_calib", "",
        { k, d -> getString(k, d) ?: d }, { k, v -> putString(k, v) },
        onSet = { FusionCalibration.decodeSamples(it).let { ss ->
            calibFit = FusionCalibration.fit(ss); focusMap = FusionCalibration.FocusMap(ss) } })
    var calibSamples by mutableStateOf(FusionCalibration.decodeSamples(fusionCalibJson))
        internal set
    @Volatile internal var calibFit = FusionCalibration.fit(calibSamples)
    /** Fit over [calibSamples]; not [FusionCalibration.Fit.usable] until the first sample. */
    val calibFitState: FusionCalibration.Fit get() = calibFit
    /** Raw lens reading → 1/Z learned from the samples (UNCALIBRATED lenses). */
    @Volatile var focusMap = FusionCalibration.FocusMap(calibSamples); private set
    /** Offer to re-align when the focus leaves the calibrated range (AUTO). */
    var fusionCalibPrompt: Boolean by pref("fusion_calib_prompt", true)
    /** [ThermalSource.kind] of the last camera connected; the registration above
     *  (zoom / offset / samples) belongs to it — see [switchCameraProfile]. */
    var cameraKind by Persisted(prefs, "camera_kind", "mag160",
        { k, d -> getString(k, d) ?: d }, { k, v -> putString(k, v) })
    /** Draw the visible camera's AF window over the fused image. */
    var fusionCrosshair: Boolean by pref("fusion_crosshair", true)
    /** How long a thermal frame takes from the sensor to [prepare], in ms: the fusion pairs
     *  it with the visible frame taken that much before it arrived, not the newest one — two
     *  moments apart are what ghosts when anything moves (PLAN_WIDE_COLORIZE.md C5). */
    var wideAiLagMs: Int by pref("wide_ai_lag_ms", 60)
    /** Use TinyAlignNet for alignment-only correction; thermal SR still runs (test7). */
    var wideAiAlign: Boolean by pref("wide_ai_align", false)
    /** Snap/Rec also write the per-pixel temperatures as a .mgt file. */
    var saveThermalData: Boolean by pref("save_thermal_data", false)
    /** Snap with the fusion on saves the visible and the infrared picture beside the fused one. */
    var fusionPhotos: Boolean by pref("fusion_photos", true) { rgbCamera.keepColor = fusionPhotos }
    /** Timing overlay on the thermal image (the main screen's Debug button). */
    var debugOsd: Boolean by pref("debug_osd", false)
    /** The align panel is open because of that prompt (not the drawer button). */
    var calibPromptActive by mutableStateOf(false); internal set
    internal var calibPromptSnoozed = false
    internal var outOfRangeTicks = 0
    /** Distance currently driving the overlay ("≈3.0 m" / "∞"), updated per frame in fuse(). */
    var fusionDistanceLabel by mutableStateOf("∞"); internal set

    // RGB focus diagnostics, mirrored from RgbCamera (~2 Hz) for the drawer line.
    var focusCalibration by mutableStateOf<Int?>(null); private set
    var focusDiopters by mutableStateOf<Float?>(null); private set
    var afActive by mutableStateOf(false); private set
    var afScanning by mutableStateOf(false); private set
    /** The centred AF window is in force (else the HAL meters the whole frame). */
    var afCentreRegion by mutableStateOf(false); private set
    /** Last CONTROL_AF_STATE, null = not reported. */
    var afState by mutableStateOf<Int?>(null); private set
    /** How many weighted AF regions the HAL reports; 0 = whole frame, null = not reported. */
    var halAfRegionCount by mutableStateOf<Int?>(null); private set
    /** Physical lens behind the logical camera (null = not reported) and how often it changed. */
    var activePhysicalId by mutableStateOf<String?>(null); private set
    var lensSwitches by mutableStateOf(0); private set
    private val rgbCameraLazy = lazy { RgbCamera(getApplication()) }
    internal val rgbCamera by rgbCameraLazy
    /** From the Activity's onStart / onStop; read by the processing loop too. */
    @Volatile internal var appVisible = true; private set

    /** The user's points, boxes and lines on the oriented grid (issue #5), oldest first,
     *  at most [Measure.MAX]; each labelled on the picture. */
    var measures by mutableStateOf<List<Measure>>(emptyList()); private set

    /** ROI switched on from its readout: only then does a tap (a point) or a drag (a box or
     *  a line) on the picture place one — a stray touch places nothing. */
    var measureOn by mutableStateOf(false); private set
    /** What a drag draws while [measureOn]: a line, or (false) a box. */
    var dragLine by mutableStateOf(false)

    fun addPoint(x: Int, y: Int) { measures = Measure.add(measures, Measure.Point(x, y)); refreshReadings() }
    /** A drag from ([x0], [y0]) to ([x1], [y1]): [first] adds the box / line, later calls
     *  move its far end. */
    fun dragMeasure(x0: Int, y0: Int, x1: Int, y1: Int, first: Boolean) {
        val m = if (dragLine) Measure.Line(x0, y0, x1, y1) else Measure.box(x0, y0, x1, y1)
        measures = if (first || measures.isEmpty()) Measure.add(measures, m) else measures.dropLast(1) + m
        refreshReadings()
    }
    /** Long press: the measurement nearest to ([x], [y]) (grid units) goes. */
    fun removeMeasureNear(x: Float, y: Float) { measures = Measure.removeNearest(measures, x, y) }
    fun clearMeasures() { measures = emptyList() }
    /** The ROI readout: on (then tap or drag the picture), or off and cleared. */
    fun toggleMeasure() { if (measureOn) { measureOn = false; clearMeasures() } else measureOn = true }

    var lastFrame by mutableStateOf<FrameResult?>(null); internal set
    /** The last real frame on screen: what captures take while an in-between frame shows
     *  (that frame carries this one's readouts anyway). */
    @Volatile var lastRealFrame: FrameResult? = null; internal set
    /** The real frame the on-screen numbers come from, renewed every [readoutMs]. */
    internal var readFrame by mutableStateOf<FrameResult?>(null)
    @Volatile private var readAtNs = 0L

    /** What the readouts and the image's labels read for [fr]: [fr] itself, or with
     *  [readoutMs] set the frame held since the last refresh — if it has [fr]'s grid. */
    fun readingsOf(fr: FrameResult?): FrameResult? {
        val held = readFrame
        return if (fr != null && held != null && readoutMs > 0 && !fr.videoOnly &&
                   !held.videoOnly && held.w == fr.w && held.h == fr.h) held else fr
    }

    /** A new SPOT / ROI reads the newest frame at once, not at the next refresh. */
    private fun refreshReadings() {
        lastRealFrame?.let { readFrame = it; readAtNs = System.nanoTime() }
    }
    var ffcBusy by mutableStateOf(false); internal set
    /** The connected camera has a focus motor (MobIR 2S / 2T): the AF button shows. */
    var canFocus by mutableStateOf(false); internal set
    var afBusy by mutableStateOf(false); internal set
    /** °C span per gain of the connected camera; empty = it has one fixed range (MAG160,
     *  HIK) and the gain chip stays hidden. */
    var gainSpans by mutableStateOf<Map<Gain, ClosedFloatingPointRange<Float>>>(emptyMap()); internal set
    /** The °C of a camera with one range that says which; shown where the gain chip would be. */
    var fixedSpan by mutableStateOf<ClosedFloatingPointRange<Float>?>(null); internal set
    /** The connected camera's own ε where the viewer's is not used ([ThermalSource.ownEmissivity]). */
    var ownEmissivity by mutableStateOf<Float?>(null); internal set
    /** The ε the temperatures on screen are read at. */
    val emissivityNow: Float get() = ownEmissivity ?: emissivity
    /** The user's pick for this camera kind (saved as `gain_mode@<kind>`). */
    var gainMode by mutableStateOf(GainMode.HIGH); internal set
    /** The gain the camera runs at now — [GainMode.AUTO] moves it. */
    var gainNow by mutableStateOf(Gain.HIGH); internal set
    var sdkBusy by mutableStateOf(false); internal set
    var fps by mutableFloatStateOf(0f); internal set     // processed (= displayed) frames/s
    var recording by mutableStateOf(false); internal set
    var recordStartMs by mutableStateOf(0L); internal set
    /** transient user message (screenshot saved, …); the UI clears it */
    var notice by mutableStateOf<String?>(null)
    /** Per-stage timing text for the debug overlay; only built while [debugOsd] is on. */
    var debugInfo by mutableStateOf(""); private set
    /** Transcript of the last [runSdkSmokeTest], or the HIK 4117 diagnostic report (kept
     *  current while that camera is connected); null = neither. */
    var sdkLog by mutableStateOf<String?>(null); internal set
    /** Open temperature capture (.mgt) being reviewed; null = live view. */
    var playback by mutableStateOf<ThermalPlayback?>(null); internal set
    // above init, which loads them on Dispatchers.IO (see `connecting` below)
    /** Imported Thermal SR models: input sizes ("120x160", …) per model size; empty = only
     *  the APK's own. */
    var srImported by mutableStateOf<Map<SrTier, List<String>>>(emptyMap()); internal set
    /** Model sizes installed (bundled or imported) — the ones the drawer lets you pick. */
    var srTiers by mutableStateOf(setOf(SrTier.FULL)); internal set

    internal var loop: Job? = null

    // Declared ABOVE init: init launches the auto-connect poll on Dispatchers.IO, which can
    // run before the constructor reaches properties declared further down — `connecting`
    // was still null there (NPE on launch, only on some starts).
    internal val connecting = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile internal var retryNotBefore = 0L        // cooldown after a failed open
    @Volatile internal var lastDevId: String? = null   // detect replug (re-enumeration)
    /** A UVC device under an unknown id that failed to open or stream as a Tiny2C (a
     *  webcam, say): skipped by the poll until it is replugged (new deviceId). */
    @Volatile internal var rejectedCandidate: String? = null
    /** A MAG160 stream stopped while the app is in the background (pauseForBackground). */
    @Volatile internal var streamPaused = false
    /** The background stop and the foreground start of that stream: one thread, in order. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    internal val camSerial = Dispatchers.IO.limitedParallelism(1)
    @Volatile internal var currentDevice: UsbDevice? = null

    /** One attached USB device, for the list shown while no camera streams. */
    data class UsbEntry(val id: String, val label: String?, val name: String?)
    /** Everything on the USB bus, refreshed by the 2 s poll. */
    var usbDevices by mutableStateOf<List<UsbEntry>>(emptyList()); private set
    /** "0A0A:2602 · Tiny2C" of the streaming camera; null when none. */
    var connectedUsb by mutableStateOf<String?>(null); internal set

    internal fun devKey(d: UsbDevice) = "${d.vendorId}:${d.productId}:${d.deviceId}"

    /** VID/PID pairs a Tiny2C has streamed from, "0a0a:2602,…" (see [ThermalSources.learned]). */
    internal var tiny2cIds by Persisted(prefs, "tiny2c_ids", "",
        { k, d -> getString(k, d) ?: d }, { k, v -> putString(k, v) })

    init {
        TempUnit.fahrenheit = fahrenheit
        MarkerStyle.current = markerStyle
        com.magnity.viewer.usb.X3Calibration.current = com.magnity.viewer.usb.X3Calibration.parse(x3Points)
        // permission may have been revoked in system settings since the last run
        if (geotag && !hasLocationPermission()) geotag = false else updateLocationUpdates()
        if (fusionOn && !hasCameraPermission()) fusionOn = false else updateFusionCamera()
        refreshSrModelInfo()
        LiteRtSr.unpackAhead(getApplication(), srTier, npuInt8)

        ThermalSources.learned = parseUsbIds(tiny2cIds)

        // Poll-based auto-connect — USB attach broadcasts are unreliable on newer
        // Androids; scanning UsbManager every 2 s always works. By way of the main thread's
        // queue: a camera must not start streaming before the rest of this class exists.
        viewModelScope.launch(Dispatchers.Main) { withContext(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
            while (isActive) {
                val all = usb.deviceList.values.toList()
                usbDevices = all.map { d ->
                    UsbEntry(ThermalSources.idText(d), ThermalSources.label(d),
                             runCatching { d.productName }.getOrNull())
                }
                autoConnectOnce(usb, all)
                delay(2000)
            }
        } }

        // Mirror the RGB focus diagnostics into Compose state (~2 Hz) so the drawer
        // line updates without the camera executor touching UI state itself. Only while
        // the phone camera runs: otherwise nothing there changes.
        viewModelScope.launch {
            while (isActive) {
                if (appVisible && rgbCameraLazy.isInitialized() && rgbCamera.running) {
                    focusCalibration = rgbCamera.focusCalibration
                    focusDiopters = rgbCamera.focusDiopters
                    afActive = rgbCamera.afActive
                    afScanning = rgbCamera.afScanning
                    afCentreRegion = rgbCamera.afCentreRegion
                    afState = rgbCamera.afState
                    halAfRegionCount = rgbCamera.halAfRegions?.size
                    activePhysicalId = rgbCamera.activePhysicalId
                    lensSwitches = rgbCamera.lensSwitches
                    checkCalibRange()
                }
                delay(500)
            }
        }
    }

    // ---- connection (functions: ViewerConnection.kt) ----------------------------

    internal val focusBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    /** The volume keys focus by hand ([focusStep]): a camera with a focus motor is live on
     *  screen (not a capture in playback). */
    val volumeFocus: Boolean get() = connected && canFocus && playback == null

    /** When the last manual focus step went out (elapsedRealtime ms). */
    @Volatile internal var focusStepAt = 0L

    /** When the last AF command went out (elapsedRealtime ms); 0 = none since connecting. */
    @Volatile internal var afAt = 0L
    // auto AF, stage A thread only: the picture as block means ([afBlocks])
    internal var afRef: FloatArray? = null       // what the last AF focused on
    internal var afRefOf = -1L                   // the [afAt] that [afRef] belongs to
    internal var afAnchor: FloatArray? = null    // the start of the current still stretch
    internal var afStillSince = 0L

    internal val gainQueue = com.magnity.viewer.pipeline.LatestOnly<Gain>()
    /** When the camera last changed gain (elapsedRealtime ms): AUTO waits after it. */
    @Volatile internal var gainSwitchedAt = 0L
    /** Since when AUTO's switch condition has held (stage A thread); 0 = it does not. */
    internal var gainCondSince = 0L

    internal var emissivityJob: Job? = null

    fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    /** Main thread. The phone camera runs only while fusion is on AND the app is in the
     *  foreground — Android revokes background camera access anyway. */
    private fun updateFusionCamera() {
        if (!fusionOn) fusionAligning = false
        val want = fusionOn && appVisible && hasCameraPermission()
        if (want == (rgbCameraLazy.isInitialized() && rgbCamera.running)) return
        if (want) {
            rgbCamera.keepColor = fusionPhotos
            rgbCamera.keepFull = paused
            rgbCamera.start(hdPicture) { msg -> fusionOn = false; notice = str(R.string.n_visible_failed, msg) }
        } else {
            rgbCamera.stop()
            edgeSmooth = null
            edgeRoi = null
        }
    }

    /** From the Activity's onStart / onStop. */
    fun onAppVisible(visible: Boolean) {
        appVisible = visible
        updateFusionCamera()
        // a MAG160's stream stops in the background (pauseForBackground) and starts on return;
        // a camera that went away meanwhile is picked up at once rather than at the next poll
        if (!visible) {
            if (!recording) pauseForBackground()
        } else {
            resumeFromBackground()
            viewModelScope.launch(Dispatchers.IO) {
                val usb = getApplication<Application>().getSystemService(Context.USB_SERVICE) as UsbManager
                autoConnectOnce(usb, usb.deviceList.values.toList())
            }
        }
    }

    /**
     * One pass of the auto-connect: a known (or candidate) camera this app already has USB
     * permission for, only while the app is on screen. Permission is requested elsewhere
     * (ATTACHED broadcast in MainActivity, and the manual Connect button) — NOT here — so we
     * never spam the USB-permission dialog on every re-enumeration the way the old 2 s poll
     * did. Not in the background: a camera opened there streams into a process the system
     * soon freezes ([pauseForBackground]).
     */
    internal fun autoConnectOnce(usb: UsbManager, all: List<UsbDevice>) {
        if (!appVisible || connected || connecting.get() || System.currentTimeMillis() < retryNotBefore) return
        val dev = all.firstOrNull { ThermalSources.isKnown(it) }
            ?: all.firstOrNull { ThermalSources.isCandidate(it) && devKey(it) != rejectedCandidate }
            ?: return
        if (devKey(dev) != lastDevId) {
            retryNotBefore = 0L   // replug / re-enumeration → clear cooldown
        }
        if (usb.hasPermission(dev)) {
            Log.i(TAG, "auto-connect")
            connect(dev, true)
        }
    }

    // ---- distance compensation, calibration (functions: ViewerFusionCalib.kt) ------

    /** Wizard page: null = not running, 0 = intro, 1..[wizardSteps].size = one distance
     *  each, past that = the summary. */
    var wizardStep by mutableStateOf<Int?>(null); internal set
    /** Simple run (distances from the lens spacing) or the advanced, measured one. */
    var wizardSimple by mutableStateOf(true); internal set
    /** Suggested distance per step of this run (m). */
    val wizardSteps: FloatArray get() = if (wizardSimple) WIZARD_SIMPLE_STEPS_M else WIZARD_STEPS_M

    /** Samples taken in this run, by step; the saved calibration changes only on finish. */
    var wizardTaken by mutableStateOf(mapOf<Int, FusionCalibration.CalibSample>()); internal set
    internal var wizardBackup: Triple<Float, Float, Float>? = null

    // exponential smoothing of the AUTO 1/Z so AF hunting doesn't jitter the overlay
    internal var autoInvZ = 0f
    internal var lastDistSrc: FusionCalibration.DistanceSource? = null

    /** The registration in effect this frame: the fit evaluated at [invZ] once
     *  samples exist, else the manual sliders (also while aligning, so the
     *  sliders move the overlay live). */
    internal data class Registration(val zoom: Float, val dx: Float, val dy: Float)

    /** Visible frame, registration and 1/Z the last [fuse] used (render thread). */
    internal var lastFuse: Triple<RgbCamera.LumaFrame, Registration, Float>? = null

    // ---- fused frame, fusion debug dump (functions: ViewerFusion.kt) --------------

    /** Frames of the current burst still to write; set from the UI, counted down by the processing loop. */
    @Volatile internal var fusionDumpLeft = 0
    internal var fusionDumpStamp = ""
    var fusionDumpCount by mutableStateOf(0); internal set

    /** [fuse] publishes the AF window for the frame it just built (render thread). */
    internal var afBoxOut: android.graphics.RectF? = null
    internal var afHalBoxesOut: List<android.graphics.RectF>? = null

    /** Temporally smoothed EDGES map in sensor pixels — what compose() samples. */
    internal var edgeSmooth: FloatArray? = null
    /** Visible frame and sensor rect [edgeSmooth] was last brought up to date for. */
    internal var edgeCacheId = -1L
    internal var edgeRoi: IntArray? = null
    /** Wide-search output, reused per frame (the Bitmap copies it). */
    internal var wideBuf = IntArray(0)
    /** The fused picture in HD, for the render and the present thread; null = [hdPicture] is off
     *  (or the guard took it back) or the native side is missing. */
    private val fusionHdRender = lazy { FusionHd() }
    private val fusionHdPresent = lazy { FusionHd() }
    internal fun fusionHd(present: Boolean = false): FusionHd? =
        if (!hdPicture || hdSteps >= HD_STEPS || !FusionHd.available) null
        else (if (present) fusionHdPresent else fusionHdRender).value
    /** The frames' Bitmaps, of the render and (in-between ones) the present thread. */
    internal val frameBitmaps = BitmapRing(8)
    private val midBitmaps = BitmapRing(5)
    /** [fuse]'s wide-search parts of the frame it just built, when [wideInterpWanted]
     *  (render thread). */
    internal var wideSrcOut: WideSrc? = null
    /** Thermal-picture buffers for [WideSrc.px]: the present thread hands one back when it
     *  has made the in-between frame after it, the render thread takes one per frame. */
    internal val widePxPool = java.util.concurrent.ConcurrentLinkedQueue<IntArray>()
    private var wideInterpRate = false

    /** Whether wide search keeps its frames' parts for in-between frames: interpolation on
     *  and a slow camera ([WIDE_INTERP_ON_FPS], with a margin against flapping). Render
     *  thread. */
    internal fun wideInterpWanted(): Boolean {
        if (!frameInterp) return false
        val f = fps
        if (f > 0f && f < WIDE_INTERP_ON_FPS) wideInterpRate = true
        else if (f > WIDE_INTERP_OFF_FPS) wideInterpRate = false
        return wideInterpRate
    }

    override fun onCleared() {
        if (rgbCameraLazy.isInitialized()) rgbCamera.stop()
        if (locationActive) {
            getApplication<Application>().getSystemService(LocationManager::class.java)
                ?.let { removeLocationUpdates(it) }
        }
        loop?.cancel()
        // each closes behind the frames already queued for it; shutdown() lets them run
        recorder?.let { r -> recorder = null; runCatching { recExec.execute { r.stop() } } }
        thermalWriter?.let { t -> thermalWriter = null; runCatching { thermalExec.execute { t.close() } } }
        recExec.shutdown()
        thermalExec.shutdown()
        playback?.close(); playback = null
        // ncnn belongs to the render thread: close it there, after whatever
        // frame it is still finishing
        streamGen++
        runCatching { renderExec.execute { ncnn?.close() } }
        renderExec.shutdown()
        runCatching { alignExec.execute { alignNet?.close(); alignNet = null; alignNpu?.close(); alignNpu = null; alignNpuWide?.close(); alignNpuWide = null } }
        alignExec.shutdown()
        presentExec.shutdownNow()
        runCatching { sdk.close() }
    }

    // ---- processing loop --------------------------------------------------------

    /**
     * The SDK pushes frames from its own thread into the [ThermalSource]; this picks each
     * new one up as soon as it lands. No FFC bookkeeping — the SDK does its own.
     */
    internal fun startSdkLoop() {
        loop?.cancel()
        val gen = ++streamGen
        loop = viewModelScope.launch(Dispatchers.Default) {
            val startedAt = System.currentTimeMillis()
            val startedAtE = android.os.SystemClock.elapsedRealtime()
            var frozenFfcSent = false
            var lastSeen = 0L
            var lastSeenAt = startedAt
            var lastProcessed = -1L
            var lastVideo = 0L
            var learnChecked = false
            rangeGlide.snap(); pictureGlide.snap()
            srHistoryReset = true
            var hidden = false
            // the next frame: the source's doorbell when it has one, else a short poll
            suspend fun idle(pollMs: Long) {
                val sig = sdk.frameSignal
                if (sig != null) sig.await(1000) else delay(pollMs)
            }
            while (isActive && connected) {
                if (paused) { delay(50); continue }

                val fc = sdk.frameCount
                val now = System.currentTimeMillis()
                if (sdk.stallRecovery && fc == 0L && now - startedAt > 8000) {
                    Log.w(TAG, "SDK delivered no frames — recovering")
                    recover(); break
                }
                if (sdk.stallRecovery && fc == lastSeen && fc > 0L && now - lastSeenAt > 6000) {
                    Log.w(TAG, "SDK stream stalled — recovering")
                    recover(); break
                }
                // frames still coming but frozen (a MobIR 2S after a while, 12-05): FFC
                // once, then reconnect
                // (not in a low-gain range: a scene below its floor may read flat for real)
                val fz = if (gainNow == Gain.LOW && gainSpans.isNotEmpty()) 0L else sdk.frozenSince
                if (fz == 0L) frozenFfcSent = false
                else {
                    val nowE = android.os.SystemClock.elapsedRealtime()
                    val age = nowE - maxOf(fz, maxOf(startedAtE, gainSwitchedAt) + FROZEN_GRACE_MS)
                    if (age > FROZEN_RECOVER_MS) {
                        Log.w(TAG, "SDK stream frozen — recovering")
                        recover()
                        status = str(R.string.st_frozen_reconnect)
                        break
                    }
                    if (age > FROZEN_FFC_MS && !frozenFfcSent) {
                        Log.w(TAG, "SDK stream frozen — FFC")
                        frozenFfcSent = true
                        notice = str(R.string.n_frozen_ffc)
                        doFfc()
                    }
                }
                if (fc != lastSeen) { lastSeen = fc; lastSeenAt = now }
                if (fc > 0L && !learnChecked) { learnChecked = true; learnTiny2c() }

                // App in the background, or a capture open in playback, and not recording:
                // nobody sees the live picture, so no denoise / upscaling / interpolation
                // (the phone used to stay warm; playback gets the render thread to itself).
                // The camera keeps streaming, so the stall checks above still run.
                if ((!appVisible || playback != null) && !recording) {
                    hidden = true
                    lastProcessed = fc
                    delay(250)
                    continue
                }
                if (hidden) {
                    // back on screen: start clean instead of gliding from a stale scene
                    hidden = false
                    rangeGlide.snap(); pictureGlide.snap()
                    srHistoryReset = true
                    temporalFilter.requestReset()
                }

                // no temperatures from this camera: show its own picture instead
                val vs = sdk.videoSeq
                if (fc == 0L && vs > 0L) {
                    if (vs == lastVideo) { idle(4); continue }
                    lastVideo = vs
                    val field = sdk.videoField()
                    if (field != null) {
                        try {
                            submitRender(prepare(field, vs, gen, picture = true))
                        } catch (e: Throwable) {
                            Log.e(TAG, "display error", e)
                            status = "display: ${e::class.java.simpleName}: ${e.message}"
                        }
                        continue
                    }
                    val t0 = System.nanoTime()
                    val bmp = sdk.videoFrame()
                    if (bmp == null) { delay(20); continue }
                    lastFrame = videoResult(bmp).also { lastRealFrame = it }
                    tickFps()
                    status = frameStatus(vs, t0) + " · video only"
                    if (debugOsd) updateDebugInfo()
                    if (panelOpen) updateAccelStats()
                    publishPending()                                   // no show() here
                    sdk.report()?.let { sdkLog = it }
                    continue
                }
                // process each SDK frame once, as soon as it lands (no fixed period)
                if (fc == lastProcessed) { idle(4); continue }
                val temp = sdk.getTemperatureData()
                if (temp == null) { delay(20); continue }
                lastProcessed = fc
                try {
                    // stage A here; upscaling, fusion and the Bitmap run on the render
                    // thread, so this frame's prep overlaps the previous frame's network
                    submitRender(prepare(FloatArray(temp.size) { MagDeviceWrapper.degC(temp[it]) }, fc, gen))
                } catch (e: Throwable) {
                    Log.e(TAG, "display error", e)
                    status = "display: ${e::class.java.simpleName}: ${e.message}"
                }
            }
        }
    }

    // ---- render thread (pipeline stage B) -----------------------------------------

    /** Bumped on every new stream and on disconnect: frames of an older one still in the
     *  render thread are dropped instead of overwriting the new state. */
    @Volatile internal var streamGen = 0

    /**
     * Stage B of the pipeline: Thermal SR, fusion and the frame's Bitmap. One
     * thread, so ncnn and the fusion state are only ever touched from here; the
     * processing loop (stage A) hands each frame over through [renderSlot] and goes on
     * with the next. Throughput is then the slower stage's, not the sum of both.
     */
    internal val renderExec = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "sr-render")
    }
    /** One-frame mailbox: a frame not yet picked up is replaced by the newer one. */
    private val renderSlot = java.util.concurrent.atomic.AtomicReference<Prepared?>(null)
    /** Frames stage A prepared that stage B never got to (it was still busy). */
    @Volatile internal var renderDropped = 0L

    private fun submitRender(p: Prepared) {
        if (renderSlot.getAndSet(p) != null) { renderDropped++; return }
        // the slot was empty: no drain is pending for it, so queue one (each drain takes
        // at most one frame, whichever is newest when it runs)
        runCatching { renderExec.execute { renderSlot.getAndSet(null)?.let(::deliver) } }
    }

    /** Render thread: finish [p] and publish it. */
    private fun deliver(p: Prepared) {
        if (p.gen != streamGen) return
        try {
            val tB = System.nanoTime()
            val res = finish(p)
            if (p.gen != streamGen) return
            present(res, p.shown, p.gen)
            val tRec = System.nanoTime()
            // the pipeline runs at its slower stage's pace
            checkSrSpeed(maxOf(p.prepMs, (tRec - tB) / 1e6f))
            feedRecorder(res)
            lap(ST_REC, tRec)
            tickFps()
            status = frameStatus(p.fc, p.t0)
            if (debugOsd) updateDebugInfo()
            if (panelOpen) updateAccelStats()
            sdk.report()?.let { sdkLog = it }
        } catch (e: Throwable) {
            Log.e(TAG, "display error", e)
            status = "display: ${e::class.java.simpleName}: ${e.message}"
        }
    }

    // ---- present thread (display frame interpolation) ------------------------------

    /**
     * Puts finished frames on screen. With [frameInterp] off it only forwards them; on, it
     * shows each real frame's in-between frame as soon as the real one arrives and the
     * real one half a frame period later, so the picture moves at twice the rate and real
     * frames show ~½ period late. Its own thread: the flow + warp (a few ms on the CPU)
     * then overlaps the next frame's upscaling instead of adding to it.
     */
    private val presentExec = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "present")
    }
    private val interp by lazy { FrameInterp() }               // present thread

    /** The last real frame, its field (what it was upscaled from) and its pixels (none when
     *  the GPU warps: it reads the frame's own bitmap, which [frameBitmaps] leaves alone long enough). */
    internal class Shown(val fr: FrameResult, val field: FloatArray, val px: IntArray, val gen: Int)

    /** The GPU warp, made with frame interpolation's first frame on Android 13+; null before,
     *  below 13, or when its shader would not compile. Present thread; the screen draws with it. */
    @Volatile internal var gpuWarp: GpuWarp? = null; private set
    private var gpuWarpTried = false                          // present thread
    /** Its one-off check against the CPU warp ([checkGpuWarp]): null = not run, false = the
     *  CPU warps. */
    @Volatile internal var gpuWarpOk: Boolean? = null; private set
    @Volatile private var gpuWarpNote = ""

    /** The GPU warp for a w×h field shown as bw×bh frames, or null for the CPU's (present
     *  thread). Made and checked against the CPU warp the first time. Not while the picture
     *  itself is made on the GPU ([accel]: Thermal SR on it) — the warp would queue behind that model, the slow part there. */
    private fun gpuWarpNow(w: Int, h: Int, bw: Int, bh: Int): GpuWarp? {
        if (android.os.Build.VERSION.SDK_INT < 33 || !interpGpu || gpuWarpOk == false) return null
        if (accel == "GPU") return null
        if (!gpuWarpTried) {
            gpuWarpTried = true
            gpuWarp = runCatching { GpuWarp() }.getOrElse {
                gpuWarpOk = false
                gpuWarpNote = "GPU warp off: ${it.javaClass.simpleName} ${it.message.orEmpty().take(80)}"
                null
            }
            gpuWarp?.let { checkGpuWarp(it, w, h, bw, bh) }
        }
        return gpuWarp.takeIf { gpuWarpOk == true }
    }

    /**
     * The GPU warp against the CPU warp, once, on two made-up frames of the live sizes with a
     * pattern moving 3 and 2 field pixels between them: live frames may hold still, and a GPU
     * that does not hand the flow over as it is (clamps it, colour-converts it) only shows
     * where things move. Below [GPU_WARP_MIN_DB] the CPU warps from then on.
     */
    private fun checkGpuWarp(gw: GpuWarp, w: Int, h: Int, bw: Int, bh: Int) {
        val db = runCatching {
            val lo = 10f; val hi = 40f
            // smooth enough for the flow pyramid at every field size (finer ones alias at 256×192
            // and the flow comes out near the cut limit)
            fun t(x: Float, y: Float) = 25f + 8f * kotlin.math.sin(0.17f * x) * kotlin.math.sin(0.21f * y) +
                4f * kotlin.math.sin(0.08f * (x + y))
            fun argb(v: Float): Int {
                val u = ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
                return (0xFF shl 24) or ((255 * u).toInt() shl 16) or ((255 * u * u).toInt() shl 8) or
                    (255 * (1f - u)).toInt()
            }
            val fa = FloatArray(w * h); val fb = FloatArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                fa[y * w + x] = t(x.toFloat(), y.toFloat()); fb[y * w + x] = t(x - 3f, y + 2f)
            }
            val sx = bw.toFloat() / w; val sy = bh.toFloat() / h
            val pa = IntArray(bw * bh); val pb = IntArray(bw * bh)
            for (y in 0 until bh) for (x in 0 until bw) {
                val fx = (x + 0.5f) / sx - 0.5f; val fy = (y + 0.5f) / sy - 0.5f
                pa[y * bw + x] = argb(t(fx, fy)); pb[y * bw + x] = argb(t(fx - 3f, fy + 2f))
            }
            val cpu = interp.interpolate(fa, fb, w, h, lo, hi, pa, pb, bw, bh)
                ?: error("no flow on the test frames")
            check(interp.flowHalf(fa, fb, w, h, lo, hi, gw.buffer(w, h))) { "no flow on the test frames" }
            val cfg = android.graphics.Bitmap.Config.ARGB_8888
            val g = gw.render(gw.frame(android.graphics.Bitmap.createBitmap(pa, bw, bh, cfg),
                                       android.graphics.Bitmap.createBitmap(pb, bw, bh, cfg), w, h))
            val gp = IntArray(bw * bh).also { g.getPixels(it, 0, bw, 0, 0, bw, bh) }
            g.recycle()
            var se = 0.0
            for (i in gp.indices) {
                val x = gp[i]; val y = cpu[i]
                val er = (x shr 16 and 0xFF) - (y shr 16 and 0xFF)
                val eg = (x shr 8 and 0xFF) - (y shr 8 and 0xFF)
                val eb = (x and 0xFF) - (y and 0xFF)
                se += (er * er + eg * eg + eb * eb).toDouble()
            }
            10.0 * kotlin.math.log10(255.0 * 255.0 / maxOf(se / (3.0 * gp.size), 1e-6))
        }.getOrElse {
            gpuWarpOk = false
            gpuWarpNote = "GPU warp off: check failed, ${it.javaClass.simpleName} ${it.message.orEmpty().take(80)}"
            return
        }
        gpuWarpOk = db >= GPU_WARP_MIN_DB
        gpuWarpNote = (if (gpuWarpOk == true) "GPU warp check" else "GPU warp off: check") +
            " %.1f dB vs CPU".format(db)
    }

    // present thread only
    private var presPrev: Shown? = null
    private var presPending: java.util.concurrent.ScheduledFuture<*>? = null
    private var presPendingFrame: FrameResult? = null
    private var presPendingGen = 0
    private var presLastNs = 0L
    private var presPeriodMs = 0f
    private var pxSpare = IntArray(0)
    private val interpMs = FloatArray(2)
    private var shownWindowStart = 0L
    private var shownWindowFrames = 0
    /** Frames/s on screen, interpolated ones included ([frameInterp]); present thread. */
    var displayFps by mutableFloatStateOf(0f); internal set
    /** Debug overlay line for the interpolation (written by the present thread). */
    @Volatile internal var interpNote = ""
    /** The last in-between frame was blended on the GPU (the processor panel). */
    @Volatile internal var interpWarpGpu = false

    /** Render thread: hand a finished real frame and the field it came from over. */
    private fun present(res: FrameResult, field: FloatArray, gen: Int) {
        runCatching { presentExec.execute { presentNow(res, field, gen) } }
    }

    /** [com.magnity.viewer.usb.ThermalSource.roughRange], whole °C, under the picture. */
    var roughRange by mutableStateOf<Pair<Float, Float>?>(null); private set

    private fun show(fr: FrameResult, real: Boolean) {
        val now = System.nanoTime()
        val rough = if (fr.videoOnly) sdk.roughRange()?.let { (a, b) -> Math.round(a).toFloat() to Math.round(b).toFloat() } else null
        // one snapshot: the picture, its readouts, the rate and the Debug text change at once,
        // in one UI frame — written one by one they could each land in a vsync of their own
        Snapshot.withMutableSnapshot {
            lastFrame = fr
            roughRange = rough
            if (real) {
                lastRealFrame = fr
                val held = readFrame
                val ms = readoutMs
                if (ms <= 0 || held == null || held.w != fr.w || held.h != fr.h ||
                    held.videoOnly != fr.videoOnly || now - readAtNs >= ms * 1_000_000L) {
                    readFrame = fr; readAtNs = now
                }
            }
            if (shownWindowStart == 0L) shownWindowStart = now
            shownWindowFrames++
            if (now - shownWindowStart >= 1_000_000_000L) {
                displayFps = shownWindowFrames * 1e9f / (now - shownWindowStart)
                shownWindowStart = now; shownWindowFrames = 0
            }
            publishPending()
        }
    }

    /** A real frame still waiting for its slot goes up now (before a newer one). */
    private fun flushPending() {
        presPending?.cancel(false)
        presPending = null
        val fr = presPendingFrame ?: return
        presPendingFrame = null
        if (presPendingGen == streamGen) show(fr, real = true)
    }

    private fun presentNow(res: FrameResult, field: FloatArray, gen: Int) {
        if (gen != streamGen) return
        flushPending()
        val now = System.nanoTime()
        val gapMs = if (presLastNs == 0L) 0f else (now - presLastNs) / 1e6f
        presLastNs = now
        if (gapMs in 1f..INTERP_MAX_GAP_MS) {
            presPeriodMs = if (presPeriodMs == 0f) gapMs else presPeriodMs + 0.2f * (gapMs - presPeriodMs)
        }
        if (!frameInterp) {
            presPrev = null
            interpNote = ""
            show(res, real = true)
            return
        }
        // the CPU warp needs this frame's pixels: for the in-between frame now, and as the
        // next one's "previous"; the GPU's reads the bitmaps themselves. Wide search warps
        // only the thermal picture, before the visible goes round it
        val ws = res.wideSrc
        val bw = ws?.w ?: res.bitmap.width; val bh = ws?.h ?: res.bitmap.height
        val gw = when {
            ws != null -> gpuWarpNow(res.w, res.h, bw, bh)
            res.inset != null -> null
            else -> gpuWarpNow(res.w, res.h, bw, bh)
        }
        val px = when {
            ws != null -> ws.px
            res.inset != null || gw != null -> NO_PX
            else -> (pxSpare.takeIf { it.size == bw * bh } ?: IntArray(bw * bh))
                .also { res.bitmap.getPixels(it, 0, bw, 0, 0, bw, bh) }
        }
        val prev = presPrev
        val pws = prev?.fr?.wideSrc
        val why = when {
            prev == null || prev.gen != gen -> "first frame"
            res.videoOnly != prev.fr.videoOnly -> "view changed"
            (res.inset != null) != (prev.fr.inset != null) -> "view changed"
            res.inset != null && (ws == null || pws == null) -> "wide search, %.0f fps".format(fps)
            prev.fr.w != res.w || prev.fr.h != res.h ||
                (pws?.w ?: prev.fr.bitmap.width) != bw || (pws?.h ?: prev.fr.bitmap.height) != bh -> "size changed"
            gw == null && prev.px.size != px.size -> "warp back on the CPU"
            gapMs !in 1f..INTERP_MAX_GAP_MS -> "gap %.0f ms".format(gapMs)
            else -> null
        }
        var mid: FrameResult? = null
        if (why == null && prev != null) {
            val made: Boolean
            if (ws != null && pws != null) {
                mid = if (gw != null) wideMidGpu(prev, pws, res, ws, field, gw)
                      else wideMid(prev, pws, res, ws, field, px)
                made = mid != null
            } else if (gw != null) {
                made = interp.flowHalf(prev.field, field, res.w, res.h, res.scaleLoC,
                                       res.scaleHiC, gw.buffer(res.w, res.h))
                if (made) {
                    mid = prev.fr.copy(warp = gw.frame(prev.fr.bitmap, res.bitmap, res.w, res.h),
                                       interpolated = true)
                }
            } else {
                val out = interp.interpolate(prev.field, field, res.w, res.h, res.scaleLoC,
                                             res.scaleHiC, prev.px, px, bw, bh)
                made = out != null
                if (out != null) {
                    mid = prev.fr.copy(
                        bitmap = android.graphics.Bitmap.createBitmap(
                            out, bw, bh, android.graphics.Bitmap.Config.ARGB_8888),
                        interpolated = true)
                }
            }
            val st = interp.stats
            for (i in 0..1) interpMs[i] += STAGE_EMA * (st[i] - interpMs[i])
            interpWarpGpu = mid?.warp != null
            val warpText = if (mid?.warp != null) "warp GPU" else "warp %.1f ms".format(interpMs[1]) +
                (if (ws != null) " (wide)" else "") +
                (if (accel == "GPU" && interpGpu && android.os.Build.VERSION.SDK_INT >= 33) " (GPU busy)" else "")
            interpNote = "interp ×2 · flow %.1f · %s · occl %.0f%% · |F| %.1f px · display %.1f fps"
                .format(interpMs[0], warpText, st[2] * 100f, st[3], displayFps) +
                (if (!made) " · skipped (cut)" else "") +
                (if (gpuWarpNote.isNotEmpty()) " · $gpuWarpNote" else "")
        } else {
            interpNote = "interp ×2 · off this frame: $why · display %.1f fps".format(displayFps)
        }
        // the older buffer is free again: a wide frame's goes back to the render thread's pool
        if (pws != null) { if (widePxPool.size < 3) widePxPool.add(pws.px) }
        else pxSpare = prev?.px ?: IntArray(0)
        presPrev = Shown(res, field, px, gen)
        if (mid == null) { show(res, real = true); return }
        show(mid, real = false)
        // the real frame half a period later, so frames land evenly spaced
        val waitUs = ((presPeriodMs / 2f) * 1000f).toLong() - (System.nanoTime() - now) / 1000L
        if (waitUs < 1000L) { show(res, real = true); return }
        presPendingFrame = res
        presPendingGen = gen
        presPending = presentExec.schedule({ flushPending() }, waitUs,
                                           java.util.concurrent.TimeUnit.MICROSECONDS)
    }

    /**
     * [wideMid] with the thermal picture warped on the GPU (Android 13+): the visible frame of
     * the moment in between alone (composeWide at strength 0: its grey and the outline) as the
     * base, and the GPU draws the two thermal pictures, each moved half way along the flow,
     * into the inset at the fusion strength — composeWide's mix. [FrameResult.bitmap] stays
     * the previous real frame's, as for every GPU in-between frame.
     */
    private fun wideMidGpu(prev: Shown, pws: WideSrc, res: FrameResult, ws: WideSrc, field: FloatArray,
                           gw: GpuWarp): FrameResult? = try {
        if (!interp.flowHalf(prev.field, field, res.w, res.h, res.scaleLoC, res.scaleHiC, gw.buffer(res.w, res.h))) null
        else {
            val luma = rgbCamera.nearest((pws.luma.tNs + ws.luma.tNs) / 2) ?: ws.luma
            val zoom = (pws.zoom + ws.zoom) / 2f
            val dx = (pws.dx + ws.dx) / 2f
            val dy = (pws.dy + ws.dy) / 2f
            val r = wideMidPicture(luma, null, ws, 0f, zoom, dx, dy)
            val base = midBitmaps.next(r.pixels, r.width, r.height)
            fun bmp(s: WideSrc) = s.bitmap ?: android.graphics.Bitmap.createBitmap(
                s.px, s.w, s.h, android.graphics.Bitmap.Config.ARGB_8888).also { s.bitmap = it }
            val f = gw.frame(bmp(pws), bmp(ws), res.w, res.h)
            val inset = android.graphics.RectF(r.rectL, r.rectT, r.rectL + r.rectW, r.rectT + r.rectH)
            val win = Fusion.wideWindow(zoom, dx, dy, ws.view)
            prev.fr.copy(
                warp = GpuWarp.Frame(f.prev, f.cur, f.flow, base, inset, ws.strength.coerceIn(0f, 1f),
                                     vivid = fusionHd(present = true) != null),
                inset = inset, wide = floatArrayOf(zoom, dx, dy, win[0], win[1], win[2]),
                interpolated = true, wideSrc = null)
        }
    } catch (e: Exception) {
        Log.w(TAG, "wide-search in-between frame on the GPU failed", e)
        null
    }

    /** Present thread's wide-search output buffer for in-between frames (the Bitmap copies it). */
    private var wideMidBuf = IntArray(0)

    /** An in-between frame of wide search: [thermal] ([ws]'s size; null = left out) at [strength]
     *  in visible frame [luma]. */
    private fun wideMidPicture(luma: RgbCamera.LumaFrame, thermal: IntArray?, ws: WideSrc, strength: Float,
                               zoom: Float, dx: Float, dy: Float): Fusion.WideResult =
        composeWide(fusionHd(present = true), thermal, ws.w, ws.h, luma, strength, zoom, dx, dy,
                    ws.rotation, ws.view, wideMidBuf).also { wideMidBuf = it.pixels }

    /**
     * Wide search's in-between frame: the thermal picture moved half way from [prev]'s to
     * [res]'s (CPU warp), put into the visible frame taken half way between theirs, at the
     * two real frames' average placement. Null when the warp skipped it (a cut) or it failed:
     * the real frames then show on their own.
     */
    private fun wideMid(prev: Shown, pws: WideSrc, res: FrameResult, ws: WideSrc, field: FloatArray,
                        px: IntArray): FrameResult? = try {
        interp.interpolate(prev.field, field, res.w, res.h, res.scaleLoC, res.scaleHiC,
                           prev.px, px, ws.w, ws.h)?.let { out ->
            val luma = rgbCamera.nearest((pws.luma.tNs + ws.luma.tNs) / 2) ?: ws.luma
            val zoom = (pws.zoom + ws.zoom) / 2f
            val dx = (pws.dx + ws.dx) / 2f
            val dy = (pws.dy + ws.dy) / 2f
            val r = wideMidPicture(luma, out, ws, ws.strength, zoom, dx, dy)
            val win = Fusion.wideWindow(zoom, dx, dy, ws.view)
            prev.fr.copy(
                bitmap = midBitmaps.next(r.pixels, r.width, r.height),
                inset = android.graphics.RectF(r.rectL, r.rectT, r.rectL + r.rectW, r.rectT + r.rectH),
                wide = floatArrayOf(zoom, dx, dy, win[0], win[1], win[2]),
                interpolated = true, wideSrc = null)
        }
    } catch (e: Exception) {
        Log.w(TAG, "wide-search in-between frame failed", e)
        null
    }

    /**
     * One frame as stage A hands it to stage B: everything up to the display range, with
     * arrays of its own — the temporal filter and DDE reuse their buffers, so [dn] and
     * [shown] are this frame's copies.
     */
    internal class Prepared(
        val gen: Int, val fc: Long, val t0: Long, val prepMs: Float,
        /** Oriented °C before any smoothing (SPOT, .mgt). */
        val raw: FloatArray,
        /** After the temporal/spatial denoisers (EDGES gate, fusion dump). */
        val dn: FloatArray,
        /** What gets upscaled: [dn], or its DDE. */
        val shown: FloatArray,
        /** The [shown] fields of the frames before this one, newest first (multi-frame SR). */
        val history: List<FloatArray>,
        /** Their [raw] fields, for a v8 model (sr_train/PLAN_V8.md: no IIR, aligned natively). */
        val rawHistory: List<FloatArray>,
        val ow: Int, val oh: Int, val lo: Float, val hi: Float,
        val mn: Float, val mx: Float, val mnI: Int, val mxI: Int,
        val fpa: Long?, val emissivity: Float,
        /** A camera's own picture, no temperatures ([prepare]). */
        val picture: Boolean = false,
        /** [raw] and [rawHistory] ready for the model ([AlignAhead]). */
        val aligned: FloatArray? = null,
    )

    /**
     * SDK values are already absolute temperature, so the whole domain here is °C.
     *
     * min/max are taken BEFORE any smoothing — the denoisers pull in the extremes, and
     * on this path the reading is the point.
     *
     * Stage A (processing loop): up to the display range; [finish] does the rest on the
     * render thread.
     *
     * [picture]: [degC] is a camera's own picture ([ThermalSource.videoField]), not °C: nothing
     * that reads or steers by temperatures runs, and its range is always automatic, apart from
     * the scale the user set for real temperatures.
     */
    private fun prepare(degC: FloatArray, fc: Long, gen: Int, picture: Boolean = false): Prepared {
        val t0 = System.nanoTime()
        var t = t0
        val w = sdk.width; val h = sdk.height
        // the lens ring: learnt from the uncorrected frames, then taken off before anything
        // reads them (SPOT, the range, .mgt)
        if (flatCapture != null && !picture) flatCaptureStep(degC)
        if (flatFieldOn && !picture) flatField?.apply(degC, w, h)

        val raw = orient(degC, w, h)          // absolute °C, what SPOT and .mgt read
        var oriented = raw
        val ow: Int; val oh: Int
        if (rotation % 180 == 0) { ow = w; oh = h } else { ow = h; oh = w }

        var mn = Float.MAX_VALUE; var mx = -Float.MAX_VALUE
        var mnI = 0; var mxI = 0
        val autoGain = gainMode == GainMode.AUTO && gainSpans.isNotEmpty() && !picture
        var above = 0; var below = 0
        for (i in oriented.indices) {
            val v = oriented[i]
            if (v < mn) { mn = v; mnI = i }
            if (v > mx) { mx = v; mxI = i }
            if (autoGain) {
                if (v > GAIN_UP_C) above++
                if (v < GAIN_DOWN_C) below++
            }
        }
        if (autoGain) autoGainStep(above, below, oriented.size)
        if (canFocus && autoFocus && connected && !picture) autoFocusStep(raw, ow, oh)
        if (debugOsd) {
            // frame-to-frame change: ~0 means the camera keeps sending the same picture
            prevRaw?.takeIf { it.size == raw.size }?.let { p ->
                var s = 0f
                for (i in raw.indices) s += abs(raw[i] - p[i])
                frameDiffC = s / raw.size
            }
            prevRaw = raw
        }
        t = lap(ST_IN, t)

        oriented = temporal(oriented, ow, oh)
        // the camera's own shutter (auto-FFC) or a jump of the whole scene: a multi-frame
        // upscaler must not mix the frames before it in either
        if (temporalDenoise && temporalFilter.lastSceneCut) srHistoryReset = true
        if (spatialDenoise && !thermalSrActive) {
            // sigmaColor is in °C — 80 counts of range tolerance would be 80 °C here
            // and would flatten the whole scene.
            oriented = ImageOps.bilateral(oriented, ow, oh, 5, 0.5f, 5f)
        }
        t = lap(ST_DN, t)

        val slo: Float; val shi: Float
        if (picture) {
            val (p1, tHi) = ImageOps.autoRange(oriented, PICTURE_MIN_SPAN)
            val (gLo, gHi) = pictureGlide.step(p1, tHi)
            slo = gLo; shi = maxOf(gHi, gLo + 0.1f)
        } else if (autoScale) {
            // one histogram pass for both percentiles — the sorted version's two
            // copies + two sorts per frame were the dominant cost of this stage;
            // no narrower than [minSpan], or a flat scene shows the sensor's noise
            val (p1, tHi) = ImageOps.autoRange(oriented, minSpan)
            // glide toward it: a per-frame jump makes the whole picture pulse when
            // something warm enters or leaves the frame
            val (gLo, gHi) = rangeGlide.step(p1, tHi, scaleLo, scaleHi)
            scaleLo = gLo; scaleHi = gHi
            slo = scaleLo
            shi = maxOf(scaleHi, slo + 0.1f)
        } else {
            slo = scaleLo; shi = scaleHi
        }
        // the readouts and the EDGES gate keep using the denoised field; only the picture
        // changes. A copy: the temporal filter hands back its own buffer, and the render
        // thread reads this one while the next frame is being prepared.
        val dn = if (oriented === raw) raw else oriented.copyOf()
        val shown = detailStrength.let { if (it > 0f && !thermalSrActive) detailFilter.apply(dn, raw, ow, oh, slo, shi, it) else dn }
        if (autoGamma) updateAutoGamma(dn, slo, shi)

        lap(ST_RNG, t)
        val before = pushHistory(shown, ow, oh)
        val rawBefore = pushRawHistory(raw)
        // the largest frames: their alignment here, beside the frame the NPU is drawing
        val u = ncnn
        val ready = if (largeFrame && u != null && u.npu && u.aligned)
            alignAhead.of(raw, rawBefore, u.frames, ow, oh, slo, shi) else null
        return Prepared(
            gen = gen, fc = fc, t0 = t0, prepMs = (System.nanoTime() - t0) / 1e6f,
            raw = raw, dn = dn, shown = shown, history = before,
            rawHistory = rawBefore,
            ow = ow, oh = oh, lo = slo, hi = shi,
            mn = mn, mx = mx, mnI = mnI, mxI = mxI,
            fpa = sdk.sensorTemp()?.toLong(), emissivity = emissivityNow, picture = picture, aligned = ready,
        )
    }
    private val alignAhead by lazy { AlignAhead() }            // processing loop

    // Multi-frame SR history (processing loop): the last frames' upscaler inputs, newest
    // first. Every frame passes through here even when the render thread skips some, so a
    // multi-frame model always gets consecutive frames. Each array is a frame's own copy
    // and is never written again, so the render thread can read it while this goes on.
    private val srHistory = ArrayDeque<FloatArray>()
    private val srRawHistory = ArrayDeque<FloatArray>()   // v8: the raw fields, same rules
    private var srHistoryKey = 0
    /** Set on a new stream, after the shutter (ours or the camera's own, see [prepare]) and
     *  a gain change: the next frame starts a fresh history. */
    @Volatile internal var srHistoryReset = true

    /** The history before [shown] (newest first), then [shown] joins it. */
    private fun pushHistory(shown: FloatArray, ow: Int, oh: Int): List<FloatArray> {
        // the native picture's DDE changes what the fields are: never mix them
        val key = (((ow * 31 + oh) * 31 + rotation) * 2 + (if (mirror) 1 else 0)) * 101 +
            (if (thermalSrActive) 0 else (detailStrength * 100).roundToInt())
        if (srHistoryReset || key != srHistoryKey) {
            srHistoryReset = false
            srHistoryKey = key
            srHistory.clear()
            srRawHistory.clear()
        }
        val before = srHistory.toList()
        srHistory.addFirst(shown)
        while (srHistory.size > SR_HISTORY_MAX) srHistory.removeLast()
        return before
    }

    /** [pushHistory] for the raw fields (called right after it, so they reset together). */
    private fun pushRawHistory(raw: FloatArray): List<FloatArray> {
        val before = srRawHistory.toList()
        srRawHistory.addFirst(raw)
        while (srRawHistory.size > SR_HISTORY_MAX) srRawHistory.removeLast()
        return before
    }

    /** Stage B (render thread): upscale + palette, fusion, the frame's Bitmap. */
    private fun finish(p: Prepared): FrameResult {
        if (aiBenchReq) { aiBenchReq = false; runAiBench() }
        var t = System.nanoTime()
        val ow = p.ow; val oh = p.oh; val slo = p.lo; val shi = p.hi
        // AI 對齊: update the image distance / offset; SR still runs in render() below.
        // Leaving the mode drops both — the next entry starts from the distance source
        if (imageRanging()) alignRender(p)
        else if (imgInvZ != null || alignOffX != 0f || alignOffY != 0f || alignC0 != 0f || alignC1 != 0f ||
                 alignInFlight != null) {
            imgInvZ = null; alignOffX = 0f; alignOffY = 0f; alignC0 = 0f; alignC1 = 0f
            alignLow = 0; alignProbe = null; alignLock = false
            // an answer still on its way belongs to the old run: dropped when it lands
            if (alignInFlight?.let { alignDone.compareAndSet(it, null) } == true) alignInFlight = null
            alignGen++
        }
        var img = thermalPicture(p)
        // the align net ran beside the upscaler: its answer already counts for this frame
        if (imageRanging()) alignCollect()
        t = lap(ST_UP, t)
        var inset: android.graphics.RectF? = null
        var afWindow: android.graphics.RectF? = null
        var afHal: List<android.graphics.RectF>? = null
        var fused: FusedShot? = null
        if (fusionOn) {
            // EDGES: gate the overlay by the thermal gradient so visible structure
            // only fills flat thermal areas (fusion is display-only; the readouts
            // came from the raw field above)
            val gate = if (fusionMode == Fusion.Mode.EDGES)
                edgeGate.of(p.dn, ow, oh, shi - slo) else null
            fuse(img, gate, ow, oh, p.t0)?.let { (i, r) ->
                img = i; inset = r
                fused = lastFuse?.let { FusedShot(it.first, fusionRotation, p) }
            }
            afWindow = afBoxOut
            afHal = afHalBoxesOut
            if (fusionDumpLeft > 0) dumpFusion(p.raw, p.dn, ow, oh, slo, shi, img)
        }
        t = lap(ST_FUSE, t)
        // the one copy of the frame: every stage above worked on reused pixel buffers
        val bitmap = frameBitmaps.next(img.px, img.w, img.h)
        lap(ST_BMP, t)

        return FrameResult(
            bitmap = bitmap, w = ow, h = oh,
            tempMin = if (p.picture) Float.NaN else p.mn, tempMax = if (p.picture) Float.NaN else p.mx,
            minPos = if (p.picture) 0 else p.mnI, maxPos = if (p.picture) 0 else p.mxI,
            fpa = p.fpa,
            scaleLoC = slo, scaleHiC = shi,
            emissivity = p.emissivity,
            temps = if (p.picture) FloatArray(0) else p.raw,
            videoOnly = p.picture,
            inset = inset,
            wide = if (inset != null) fusedWide else null,
            wideSrc = if (inset != null) wideSrcOut else null,
            afBox = afWindow,
            afHalBoxes = afHal,
            fused = fused,
        )
    }

    /** The frame's thermal picture, upscaled and coloured (render thread; a reused buffer). */
    internal fun thermalPicture(p: Prepared, stream: Int = HdOut.LIVE): ArgbImage {
        val hd = hdOut(p.ow, p.oh, stream, fresh = p.rawHistory.isEmpty(), texture = !p.picture)
        // v8 takes the raw frames (it denoises across them itself), v8c also the denoised one in front
        return if (srAligned) render(p.raw, p.ow, p.oh, p.lo, p.hi, p.rawHistory, lead = p.dn, hd = hd, ready = p.aligned)
               else render(p.shown, p.ow, p.oh, p.lo, p.hi, p.history, hd = hd)
    }

    /** [ThermalSource.videoFrame] turned the way the thermal grid would be (rotation, then
     *  mirror, as [orient]); the grid size stays the camera's, for taps and the layout. */
    private fun videoResult(src: android.graphics.Bitmap): FrameResult {
        val m = android.graphics.Matrix()
        if (rotation != 0) m.postRotate(rotation.toFloat())
        if (mirror) m.postScale(-1f, 1f)
        val bmp = if (m.isIdentity) src
                  else android.graphics.Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        val (ow, oh) = if (rotation % 180 == 0) sdk.width to sdk.height else sdk.height to sdk.width
        return FrameResult(bitmap = bmp, w = ow, h = oh, tempMin = Float.NaN, tempMax = Float.NaN,
                           minPos = 0, maxPos = 0, fpa = null, scaleLoC = Float.NaN,
                           scaleHiC = Float.NaN, emissivity = emissivityNow, temps = FloatArray(0),
                           videoOnly = true)
    }

    /**
     * Upscale the (still scalar) field, then palette-map into display pixels — all on
     * the render thread, so the UI only draws. Interpolating before colouring keeps
     * edges clean instead of blending palette colours. The pixels live in a reused
     * buffer (the upscaler's, or [pixBuf]); [finish] turns them into the frame's Bitmap.
     * [history]: the fields before this one, newest first, for a multi-frame model.
     * [lut]: the palette (playback passes its own; the live γ may be AUTO's). [hd]: Thermal SR's
     * finish ([hdOut]).
     */
    internal fun render(field: FloatArray, w: Int, h: Int, lo: Float, hi: Float,
                       history: List<FloatArray> = emptyList(),
                       lut: IntArray = displayLut(), lead: FloatArray? = null, hd: HdOut? = null,
                       ready: FloatArray? = null): ArgbImage {
        if (ncnnReload) {                  // a model was imported/removed: reopen it
            ncnnReload = false
            runCatching { ncnn?.close() }
            ncnn = null; ncnnSize = 0 to 0
        }
        srRendered = false
        if (thermalSrActive) {
            try {
                // one model per input size: the exported graph has a static shape
                val u = ncnn?.takeIf { ncnnSize == w to h }
                    ?: openSr(w, h)?.also {
                        ncnn?.close(); ncnn = it; ncnnSize = w to h
                        notice = str(R.string.n_ncnn_loaded,
                                     srBackend(it) + " · " + str(srSizeLabel(sizeOf(it.tier, srLight || srFullV6, w, h))))
                    }
                if (u != null) {
                    val img = u.render(field, w, h, lo, hi, lut, history, lead, hd, ready)
                    noteSrTimings(u)
                    srRendered = true
                    showAccel(if (u.npu) "NPU" else if (u.gpu) "GPU" else "CPU")
                    renderPath = "Thermal SR ${img.w}×${img.h}"
                    return img
                }
                upscale = 1
                notice = str(R.string.n_no_ncnn, NcnnUpscaler.modelDir(getApplication()).name)
            } catch (e: Throwable) {
                Log.e(TAG, "ncnn failed — native picture", e)
                runCatching { ncnn?.close() }
                ncnn = null
                upscale = 1
                notice = str(R.string.n_ncnn_failed, e.message ?: "")
            }
        }
        val pal = lut
        if (pixBuf.size != field.size) pixBuf = IntArray(field.size)
        val img = pixBuf
        val inv = 255f / (hi - lo)
        for (i in field.indices) {
            var t = (field[i] - lo) * inv
            if (t < 0f) t = 0f else if (t > 255f) t = 255f
            img[i] = pal[(t + 0.5f).toInt()]
        }
        renderPath = "native ${w}×$h"
        showAccel("CPU")
        return ArgbImage(img, w, h)
    }

    /** The native picture's display pixels, reused per frame. */
    private var pixBuf = IntArray(0)

    // debug overlay: which path drew the frame, and the mean per-pixel change since the
    // previous one (the path: render thread; the change: processing loop)
    internal var renderPath = ""
    /** CPU / GPU load for the debug overlay (sampled ≤ 1/s, render thread only). */
    internal val systemLoad = SystemLoad(app)
    /** UI frame timing and GC for the debug overlay; fed by the activity's FrameMetrics. */
    internal val perf = PerfStats()
    private var perfLogAt = 0L

    private var debugAt = 0L
    /** The Debug text made by [updateDebugInfo], for [show] to put on screen with a frame. */
    private val debugPending = java.util.concurrent.atomic.AtomicReference<String?>(null)

    /** The processor panel's figures made by [updateAccelStats], for [show] likewise. */
    private val accelPending = java.util.concurrent.atomic.AtomicReference<AccelStats?>(null)
    private var accelAt = 0L
    /** The panel's charts, the last minute (render thread). */
    private val drawHist = ArrayDeque<Float>()
    private val tempHist = ArrayDeque<Float>()
    private val upHist = ArrayDeque<Float>()

    /** The Debug text and the panel's figures waiting to go on screen. */
    private fun publishPending() {
        debugPending.getAndSet(null)?.let { debugInfo = it }
        accelPending.getAndSet(null)?.let { accelStats = it }
    }

    /** The processor panel's figures, once a second while it is open. Render thread. */
    private fun updateAccelStats() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - accelAt < 1000) return
        if (now - accelAt > 3000) { drawHist.clear(); tempHist.clear(); upHist.clear() }   // reopened: a fresh chart
        accelAt = now
        val load = systemLoad.sample()
        for ((h, v) in listOf(drawHist to load.drawW, tempHist to load.batteryC, upHist to stageMs[ST_UP])) {
            h.addLast(v ?: Float.NaN)
            while (h.size > CHART_SECONDS) h.removeFirst()
        }
        accelPending.set(AccelStats(
            irFps = fps, shownFps = displayFps, upMs = stageMs[ST_UP], upPath = renderPath,
            flowMs = interpMs[0], warpMs = interpMs[1], warpGpu = interpWarpGpu,
            load = load, drawHist = drawHist.toFloatArray(), tempHist = tempHist.toFloatArray(),
            upHist = upHist.toFloatArray()))
    }

    /** The debug overlay's text, at most every [DEBUG_EVERY_MS] (handed to [show], which puts
     *  it up with the next frame: on its own it would redraw the screen once more per frame),
     *  and every 2 s a line of it in logcat (LibreThermPerf). Render thread. */
    private fun updateDebugInfo() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - debugAt < DEBUG_EVERY_MS) return
        debugAt = now
        val text = debugText()
        debugPending.set(text)
        if (now - perfLogAt >= 2000) {
            perfLogAt = now
            Log.i("LibreThermPerf", text.replace("\n", " | "))
        }
    }
    private var prevRaw: FloatArray? = null
    internal var frameDiffC = 0f

    /** The tag next to FFC: the processor that made the picture on screen — "NPU", "GPU" or
     *  "CPU" (Thermal SR's backend, or the native picture's CPU); null
     *  before the first frame. Render thread; written only when it changes. */
    var accel by mutableStateOf<String?>(null); private set

    internal fun showAccel(proc: String) {
        if (accel != proc) accel = proc
    }

    // Thermal SR diagnostics for the status line: which backend/model ran this frame and
    // where its time went (smoothed like the stage split; render thread)
    internal var srFrame = false
    internal var srLabel = ""
    internal var srVulkan = false
    internal val srMs = FloatArray(3)

    // Thermal SR speed guard (render thread)
    internal var srRendered = false             // the last frame came out of Thermal SR
    private var srCheckFrames = 0
    private var srFrameMs = 0f
    @Volatile private var srSwitchedForSpeed = false
    /** The guard picked a lighter model size (see [chooseSrTier]). */
    @Volatile private var srSteppedForSpeed = false
    /** The guard swapped the full v7 for v6, its step before medium; kept, as the size it
     *  steps to is, until a size is picked again. */
    internal var srFullV6 by pref("sr_full_v6", false)

    /**
     * Thermal SR costs per input pixel, so a bigger sensor (a Tiny2C's 256×192 is 2.56×
     * the MAG160's) can take longer than the camera's frame period — and the serial loop
     * then runs at that rate (12–15 fps reported on a Tiny2C). When SR keeps the loop under
     * [SR_MIN_RATE_SHARE] of the camera's rate, step to the next lighter model size that is
     * installed (measured afresh), and past the lightest switch Thermal SR off once; each time
     * say why. Picking Thermal SR or a size again sets [srKeepSlow] and the guard stays off
     * from then on.
     */
    private fun checkSrSpeed(frameMs: Float) {
        // Thermal SR itself is kept slow or already given up: only HD is left to take back
        val srSettled = srKeepSlow || srSwitchedForSpeed
        val hdLeft = hdPicture && hdSteps < HD_STEPS
        if (!srRendered || (srSettled && !hdLeft)) { srCheckFrames = 0; return }
        val camFps = sdk.fps.takeIf { it > 0 } ?: return
        srCheckFrames++
        if (srCheckFrames <= SR_WARMUP_FRAMES) { srFrameMs = frameMs; return }
        srFrameMs += STAGE_EMA * (frameMs - srFrameMs)
        if (srCheckFrames < SR_WARMUP_FRAMES + SR_CHECK_FRAMES) return
        val share = if (hdLeft && com.magnity.viewer.pipeline.NpuCanvas.isLarge(sdk.width, sdk.height)) SR_LARGE_HD_SHARE else SR_MIN_RATE_SHARE
        if (srFrameMs > 1000f / (camFps * share)) {
            // the extras of high quality go first
            if (hdLeft) {
                Log.w(TAG, "High quality %.0f ms/frame vs %d fps camera — step %d"
                    .format(srFrameMs, camFps, hdSteps + 1))
                // (a large sensor never has the doubled pixels: nothing to save there)
                hdSteps = if (hdSteps == 0 && 4 * maxOf(sdk.width, sdk.height) <= HD_TWICE_MAX_SIDE) 1 else HD_STEPS
                srCheckFrames = 0
                notice = str(R.string.n_hd_down, srFrameMs)
                return
            }
            if (srSettled) { srCheckFrames = 0; return }
            // v7 too slow: v6 first, the full model 2.17.9 ran (about 40 % of v7's work),
            // before giving up a size
            val u = ncnn
            // (not on the NPU: it keeps its own v7 whatever ncnn loads)
            if (u != null && u.tier == SrTier.FULL && u.deep && !u.npu && !u.fromFiles && !srFullV6 &&
                NcnnUpscaler.hasV6Full(getApplication())) {
                Log.w(TAG, "Thermal SR %.0f ms/frame vs %d fps camera — v6 full model"
                    .format(srFrameMs, camFps))
                srSteppedForSpeed = true
                srFullV6 = true
                ncnnReload = true           // the next frame reopens it as v6
                srCheckFrames = 0
                notice = str(R.string.n_sr_tier_down, srFrameMs, 1000f / srFrameMs, str(R.string.sr_tier_full))
                return
            }
            val cur = ncnn?.tier ?: srTier
            val lighter = SrTier.entries.drop(cur.ordinal + 1).firstOrNull { it in srTiers }
            if (lighter != null) {
                Log.w(TAG, "Thermal SR %.0f ms/frame vs %d fps camera — %s model"
                    .format(srFrameMs, camFps, lighter.name))
                srSteppedForSpeed = true
                srTier = lighter
                srCheckFrames = 0
                notice = str(R.string.n_sr_tier_down, srFrameMs, 1000f / srFrameMs,
                             str(srTierLabel(lighter)))
                return
            }
            Log.w(TAG, "Thermal SR %.0f ms/frame vs %d fps camera — switching it off"
                .format(srFrameMs, camFps))
            srSwitchedForSpeed = true
            upscale = 1
            notice = str(R.string.n_sr_too_slow, srFrameMs, 1000f / srFrameMs)
        }
    }

    private fun noteSrTimings(u: NcnnUpscaler) {
        val t = u.lastTimings()
        for (i in 0..2) srMs[i] += STAGE_EMA * (t[i] - srMs[i])
        srVulkan = u.gpu
        if (srInt8Now != u.npuInt8) srInt8Now = u.npuInt8
        srLabel = "SR ${srBackend(u)} · ${u.tier.name.lowercase()}" +
            (if (u.fromFiles || u.tier != SrTier.FULL) "" else if (u.deep) " deep" else " light") + " · " +
            (if (u.frames > 1) "${u.frames}-frame ${if (u.iirLead) "aligned+IIR " else if (u.aligned) "aligned " else ""}" else "${u.inChannels}-ch ") +
            (if (u.fromFiles) "imported" else "built-in")
        srFrame = true
    }

    private fun srBackend(u: NcnnUpscaler) = if (u.npu) "NPU ${u.npuModel}" else if (u.liteGpu) "GPU LiteRT ${u.npuModel}" else if (u.vulkan) "Vulkan" else "CPU"

    private var ncnn: NcnnUpscaler? = null
    /** The open SR model is a v8 one (sr_train/PLAN_V8.md): it takes the unfiltered fields. */
    internal val srAligned: Boolean get() = thermalSrActive && ncnn?.aligned == true
    private var ncnnSize = 0 to 0

    // ---- wide search's AI 對齊 + colouring (functions: WideAlign.kt) ------------------

    // AI 對齊 (approach A) + image ranging; SR still runs. Closed loop: the net measures
    // what is still off against the registration in effect. Along the calibration's
    // parallax line that moves [imgInvZ] — the image's own distance, which then replaces
    // the focus reading; across it [alignC0] + [alignC1]·(1/Z) (calibration error, slow).
    // The net itself runs on [alignExec]; the loop's state stays on the render thread.
    /** Align thread only. */
    internal var alignNet: NcnnAlignNet? = null
    /** Align thread only: the encoders on the NPU once they passed [LiteRtAlign.compare]
     *  against [alignNet] (which stays loaded to fall back on); tried once per process. */
    internal var alignNpu: LiteRtAlign? = null
    internal var alignNpuTried = false
    /** The same for the wide look's window. Compiled in a quiet moment ([alignWideOnNpu]) — it
     *  takes about a second —, the CPU until then. */
    internal var alignNpuWide: LiteRtAlign? = null
    @Volatile internal var alignWideTried = false
    /** Render thread: answers in a row that left the picture where it was. */
    internal var alignCalm = 0
    /** The answers come from the NPU (Debug overlay, fusion dump). */
    @Volatile internal var alignOnNpu = false
    @Volatile internal var alignFailed = false
    /** 1/Z from the image (m⁻¹); null = no lock, the distance source rules. */
    @Volatile internal var imgInvZ: Float? = null
    /** The 2-D correction when the calibration has no parallax line (one distance). */
    internal var alignOffX = 0f; internal var alignOffY = 0f
    /** Across the parallax line, along its normal: c0 + c1·(1/Z), fitted as answers come in. */
    internal var alignC0 = 0f; internal var alignC1 = 0f
    /** A match was taken (≥ [ALIGN_CONF_ACQ]) and holds (≥ [ALIGN_CONF_LO]); lost after
     *  [ALIGN_SCAN] unmatched answers. */
    internal var alignLock = false

    /** Without a lock: the 1/Z the last wide look pointed at, for the usual window to confirm;
     *  null = take a wide look next. */
    internal var alignProbe: Float? = null
    /** When the last look was submitted (elapsed ns), for [ALIGN_IDLE_MS]. */
    internal var alignLookNs = 0L

    /** One run of the align net: its inputs, the 1/Z and geometry its crop was placed
     *  with, its answer. Two, used in turn: one on [alignExec], the other the last answer
     *  (the fusion dump saves its inputs). */
    internal class AlignJob {
        val t = FloatArray(NcnnAlignNet.T_W * NcnnAlignNet.T_H)
        val v = FloatArray(NcnnAlignNet.V_W * NcnnAlignNet.V_H)
        /** The wide look's window, and whether this run was one (else [v]). */
        val vWide by lazy { FloatArray(NcnnAlignNet.WIDE_W * NcnnAlignNet.WIDE_H) }
        var wide = false
        val visible get() = if (wide) vWide else v
        val out = FloatArray(3)
        var ok = false
        /** Ran on the NPU. */
        var npu = false
        var invZ = 0f; var z = 1f; var tr = false
        /** [alignGen] at submit: an older one's answer is dropped. */
        var gen = 0
        /** Net time on the align thread; render frames from submit to use. */
        var ms = 0f; var frames = 0
    }
    internal val alignJobs = arrayOf(AlignJob(), AlignJob())
    internal var alignNextJob = 0
    /** Render thread: the job on [alignExec] whose answer is not used yet. */
    internal var alignInFlight: AlignJob? = null
    /** Render thread: the last answer used (dumped). */
    internal var alignLast: AlignJob? = null
    internal var alignGen = 0
    /** The align thread hands its finished job over here. */
    internal val alignDone = java.util.concurrent.atomic.AtomicReference<AlignJob?>(null)
    /** The align net's own thread: the bigger net (~2× search24) no longer holds up the
     *  frame — the loop updates whenever an answer is in, one job at a time. */
    internal val alignExec = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "align")
    }
    /** Last prediction in upright visible-normalised units; whether the net ran transposed. */
    internal val alignPred = FloatArray(2)
    internal var alignTransposed = false
    /** Last answer's confidence (softmax peak); answers in a row below [ALIGN_CONF_LO]. */
    internal var alignConf = 0f
    internal var alignLow = 0
    /** Net answers dropped for being NaN / Inf (dumped). */
    internal var alignBad = 0

    /** The AI speed test's last result (drawer), empty before the first. */
    var aiBenchText by mutableStateOf(""); internal set
    @Volatile internal var aiBenchReq = false

    /** The picked size's model, else the full one; the full one on the NPU when there is
     *  one (PLAN_NPU_SR.md). */
    private fun openSr(w: Int, h: Int): NcnnUpscaler? {
        val ctx = getApplication<Application>()
        val tier = srTier
        val dev = srDevice
        LiteRtSr.int8 = npuInt8
        snapdragonApkHint(ctx)
        fun open(t: SrTier) = NcnnUpscaler.open(ctx, w, h, t,
            useNpu = dev == SrDevice.AUTO || dev == SrDevice.NPU, v6Full = srFullV6,
            useGpu = dev != SrDevice.CPU, npuEvenIfSlower = dev == SrDevice.NPU, light = srLight)
        val u = open(tier) ?: if (tier != SrTier.FULL) open(SrTier.FULL) else null
        // the NPU picked by hand but not to be had here (no NPU model for this camera, it
        // draws differently, a smaller size picked): say so once; the tag shows what runs
        if (u != null && dev == SrDevice.NPU && !u.npu && !srDeviceNoted) {
            srDeviceNoted = true
            notice = str(R.string.n_sr_npu_unused, if (u.gpu) "GPU" else "CPU")
        }
        return u
    }

    /** The general APK on a Snapdragon whose NPU the Snapdragon APK uses (README: which
     *  APK): say so when Thermal SR opens, once per app version. */
    private fun snapdragonApkHint(ctx: Context) {
        if (!LiteRtSr.wantsSnapdragonApk(ctx)) return
        val v = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode
        if (prefs.getLong("snapdragon_apk_hint", 0L) == v) return
        prefs.edit().putLong("snapdragon_apk_hint", v).apply()
        notice = str(R.string.n_snapdragon_apk)
    }

    /** Set from any thread; the processing loop drops its model before the next frame, so
     *  an import takes effect without closing a net that is mid-inference. */
    @Volatile internal var ncnnReload = false

    internal val temporalFilter = TemporalDenoise().apply { motion = TnrMotion }
    private val detailFilter = DetailEnhance()

    // auto range glide state (processing thread); snapped on each new stream
    internal val rangeGlide = RangeGlide()
    /** The same for a camera's own picture, apart from the temperatures' scale. */
    private val pictureGlide = RangeGlide()

    /** AUTO γ: the median's place m in the range gets the middle colour, m^(1/γ) = ½ →
     *  γ = ln m / ln ½ (the bar's knob then sits on the median). m is held to 0.25..0.71
     *  (γ 2 … ½) so a nearly empty scene is not pushed to an extreme. */
    private fun updateAutoGamma(a: FloatArray, lo: Float, hi: Float) {
        val q = autoGammaCalc.update(a, lo, hi)
        if (q != autoGammaValue) autoGammaValue = q
    }

    /** Motion-adaptive temporal IIR on the display field (history resets on orientation
     *  change; moved with the camera, [TnrMotion]). The returned array is the filter's buffer —
     *  read-only. */
    private fun temporal(field: FloatArray, w: Int, h: Int): FloatArray {
        if (!temporalDenoise) { temporalFilter.reset(); return field }
        temporalFilter.strength = temporalStrength
        return temporalFilter.apply(field, rotation * 2 + (if (mirror) 1 else 0), w, h)
    }

    // ---- per-stage timing (both pipeline threads, each its own stages) -----------------------------------

    internal val stageMs = FloatArray(STAGES.size)
    internal var totalMs = 0f

    /** Fold the time since [since] into [stage]'s smoothed ms; returns now for the next lap. */
    private fun lap(stage: Int, since: Long): Long {
        val now = System.nanoTime()
        stageMs[stage] += STAGE_EMA * ((now - since) / 1e6f - stageMs[stage])
        return now
    }

    /** Status line: size, frame count and the smoothed per-frame total. */
    private fun frameStatus(fc: Long, t0: Long): String {
        totalMs += STAGE_EMA * ((System.nanoTime() - t0) / 1e6f - totalMs)
        return "${sdk.width}×${sdk.height} · frames=$fc · " + "%.1f ms".format(totalMs)
    }

    internal var fpsWindowStart = 0L
    internal var fpsWindowFrames = 0

    /** Render thread: count delivered frames, publish the rate once per second. */
    private fun tickFps() {
        val now = System.nanoTime()
        if (fpsWindowFrames == 0 && fpsWindowStart == 0L) fpsWindowStart = now
        fpsWindowFrames++
        val dt = now - fpsWindowStart
        if (dt >= 1_000_000_000L) {
            fps = fpsWindowFrames * 1e9f / dt
            fpsWindowStart = now; fpsWindowFrames = 0
        }
    }

    // ---- screenshot / video, geo-tag (functions: ViewerCapture.kt) --------------

    // Set and cleared from any thread; written to only from their own executor (recExec /
    // thermalExec), which also runs their stop / close — so no lock, and the render thread
    // never waits for an encoder or a file.
    @Volatile internal var recorder: VideoRecorder? = null
    @Volatile internal var thermalWriter: ThermalStream.Writer? = null

    /** One encoder thread: composing + encoding a 480×712 frame took ~30 ms on the
     *  processing loop and halved the live fps. A frame arriving while the last one is
     *  still encoding is skipped (the video gets fewer frames, the live view keeps its rate). */
    internal val recExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    internal val recBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    /** The .mgt writer's thread: every temperature frame, in order — the file write used to
     *  run on the render thread. A backlog beyond [THERMAL_BACKLOG_MAX] frames (storage
     *  stalled) drops frames instead of piling them up in memory. */
    internal val thermalExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    internal val thermalBacklog = java.util.concurrent.atomic.AtomicInteger(0)
    /** thermalExec only: the writer its close task already ran for (frames queued after
     *  the close are dropped, the ones before it still land in the file). */
    internal var closedWriter: ThermalStream.Writer? = null

    /** The ROI readout: the newest measurement's value (a point's °C, a box's mean, a
     *  line's maximum) on [fr]. Raw °C. */
    fun roiCelsius(fr: FrameResult? = lastFrame): Float? {
        fr ?: return null
        val m = measures.lastOrNull() ?: return null
        return m.read(fr.temps, fr.w, fr.h)?.let { m.main(it) }
    }

    /** CTR: mean of the pixels at the grid's geometric centre — the 2×2 block on an even
     *  size, the middle pixel on an odd one. Raw °C, like SPOT. */
    fun centerCelsius(fr: FrameResult? = lastFrame): Float? {
        fr ?: return null
        val t = fr.temps
        if (t.size < fr.w * fr.h || fr.w == 0 || fr.h == 0) return null
        val x0 = (fr.w - 1) / 2; val x1 = fr.w / 2
        val y0 = (fr.h - 1) / 2; val y1 = fr.h / 2
        return (t[y0 * fr.w + x0] + t[y0 * fr.w + x1] + t[y1 * fr.w + x0] + t[y1 * fr.w + x1]) / 4f
    }

    /** Where fusion's EDGES draws its lines (render thread). */
    private val edgeGate = com.magnity.viewer.pipeline.EdgeGate()

    /** rotate then mirror, applied at input so markers/stats stay consistent. */
    private fun orient(src: FloatArray, w: Int, h: Int): FloatArray = ImageOps.orient(src, w, h, rotation, mirror)

    // ---- diagnostics: ViewerDiagnostics.kt; SR model files: SrModels.kt ------------
}

/** The drawer's name for a gain range. */
@StringRes
fun gainLabel(g: Gain): Int = when (g) {
    Gain.HIGH -> R.string.gain_high
    Gain.LOW -> R.string.gain_low
}

/** The drawer's name for a Thermal SR model size. */
@StringRes
fun srTierLabel(t: SrTier): Int = when (t) {
    SrTier.FULL -> R.string.sr_tier_full
    SrTier.MEDIUM -> R.string.sr_tier_medium
    SrTier.LITE -> R.string.sr_tier_lite
    SrTier.MICRO -> R.string.sr_tier_micro
}

/** The Thermal SR panel's name for a size. */
@StringRes
fun srSizeLabel(z: ViewerViewModel.SrSize): Int = when (z) {
    ViewerViewModel.SrSize.MAX -> R.string.sr_tier_max
    ViewerViewModel.SrSize.FULL -> R.string.sr_tier_full
    ViewerViewModel.SrSize.MEDIUM -> R.string.sr_tier_medium
    ViewerViewModel.SrSize.LITE -> R.string.sr_tier_lite
    ViewerViewModel.SrSize.MICRO -> R.string.sr_tier_micro
    ViewerViewModel.SrSize.NATIVE -> R.string.sr_mode_native
}
