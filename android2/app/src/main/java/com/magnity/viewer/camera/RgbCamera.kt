package com.magnity.viewer.camera

import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.magnity.viewer.pipeline.Chroma
import com.magnity.viewer.pipeline.FusionHd
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Phone (RGB) camera source for the thermal/visible sensor-fusion overlay.
 *
 * Streams luma (Y-plane) frames from the back camera via CameraX ImageAnalysis at
 * ~VGA resolution — enough for the nets and the MSX-style edge overlay while keeping the
 * per-frame Sobel + warp cheap — and in HD ([start]) at 1280×960 as well, for the picture
 * ([Planes]). Frames are delivered in SENSOR orientation (we deliberately do
 * NOT auto-rotate: the USB thermal camera is physically fixed relative to the phone,
 * so the rotation between the two sensors is a constant the user sets once in the
 * alignment controls, independent of how the phone is held).
 *
 * CameraX wants a LifecycleOwner; we drive a private LifecycleRegistry so the stream
 * follows the fusion toggle instead of the Activity. start()/stop() must be called
 * from the main thread.
 */
@OptIn(ExperimentalCamera2Interop::class)
class RgbCamera(private val context: Context) {

    companion object {
        private const val TAG = "RgbCamera"
        /** Settled focus readings kept for the median (~0.25 s at 30 fps). */
        private const val FOCUS_MEDIAN_N = 7
        /** Side of the centred AF window, as a fraction of the sensor array.
         *  The fusion overlay draws this box so you can see what the AF — and with it
         *  the AUTO object distance — is measuring. */
        const val AF_CENTER_FRAC = 0.2f
        /** Frames kept for [nearest]: ~0.5 s at 30 fps. Each is its own array, so this
         *  costs no copies. */
        private const val RECENT_N = 16
        /** Full-size frames kept: 0.4 s at 30 fps, 22 MB. The one that goes with a thermal
         *  frame is a tenth of a second old when it is drawn. */
        private const val FULL_N = 12
        /** Of those, the last ones drawn stay: the picture on screen, one waiting to be shown
         *  and one being drawn, so that a photo of the picture still finds its full-size frame. */
        private const val DRAWN_N = 3
        /** A frame this wide is a full-size one, and [LumaFrame.data] half of it. */
        private const val FULL_MIN_W = 1000

        /** A sensor timestamp on the System.nanoTime() clock. It runs on that clock or on
         *  elapsedRealtimeNanos (SENSOR_INFO_TIMESTAMP_SOURCE); the nearer one is it. */
        private fun captureNs(ts: Long): Long {
            val now = System.nanoTime()
            val real = SystemClock.elapsedRealtimeNanos()
            val t = if (abs(ts - real) < abs(ts - now)) ts - (real - now) else ts
            return if (ts <= 0L || abs(now - t) > 2_000_000_000L) now else t
        }
    }

    /** One luma frame in sensor orientation. `id` increments per frame (cache key); [tNs]
     *  is when the sensor took it, on the System.nanoTime() clock (its arrival when the
     *  image's own timestamp is unusable); [color] is there with [keepColor]; [full]: the
     *  frame at twice the size, for as long as it lasts ([withFull]). */
    class LumaFrame(val data: ByteArray, val width: Int, val height: Int, val id: Long,
                    val tNs: Long = System.nanoTime(), val color: Chroma? = null,
                    @PublishedApi internal val full: Planes? = null) {
        /** Runs [f] with the full-size frame, which stays this frame's own meanwhile; with null
         *  when there is none or a newer frame has taken its place. */
        inline fun <T> withFull(f: (Planes?) -> T): T {
            val p = full?.takeIf { it.hold(id) }
            try { return f(p) } finally { p?.release() }
        }
    }

    /** A full-size frame's memory, used again and again: luma w × h, chroma as U V pairs
     *  ([hasColor]). */
    class Planes internal constructor(val w: Int, val h: Int) {
        val y: ByteBuffer = ByteBuffer.allocateDirect(w * h)
        val uv: ByteBuffer = ByteBuffer.allocateDirect(w * h / 2)
        @Volatile var hasColor = false; internal set
        private var owner = 0L                       // the frame it holds
        private var users = 0

        /** [id]'s from now on; false = in use. Camera thread. */
        @Synchronized internal fun claim(id: Long): Boolean { if (users > 0) return false; owner = id; return true }
        @Synchronized fun hold(id: Long): Boolean { if (owner != id) return false; users++; return true }
        @Synchronized fun release() { users-- }
        internal val age: Long @Synchronized get() = owner
    }

    private class FusionLifecycle : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private val lifecycleOwner = FusionLifecycle()
    private var provider: ProcessCameraProvider? = null
    private var analysisExecutor: ExecutorService? = null
    private val frameId = AtomicLong(0)

    @Volatile private var latestFrame: LumaFrame? = null
    @Volatile var running = false; private set

    fun latest(): LumaFrame? = latestFrame

    /** The full-size frames handed out so far stay as they are (the picture is paused, and a
     *  photo of it may still be taken); new frames come without one meanwhile. */
    @Volatile var keepFull = false
    /** Frame [id] goes into a picture ([DRAWN_N]). Render thread. */
    fun drawing(id: Long) { if (id !in drawn) drawn = (drawn + id).takeLast(DRAWN_N) }
    @Volatile private var drawn = emptyList<Long>()

    // camera thread
    private val fullPool = ArrayList<Planes>()
    private var fullSpare: Planes? = null

    /** The next frame's full-size memory: the oldest one nobody is drawing from, or the spare
     *  that goes with no frame. */
    private fun nextFull(w: Int, h: Int, id: Long): Pair<Planes, Boolean> {
        if (fullPool.any { it.w != w || it.h != h }) fullPool.clear()
        if (!keepFull) {
            if (fullPool.size < FULL_N) return Planes(w, h).also { it.claim(id); fullPool.add(it) } to true
            val shown = drawn
            fullPool.sortedBy { it.age }.firstOrNull { it.age !in shown && it.claim(id) }?.let { return it to true }
        }
        val s = fullSpare?.takeIf { it.w == w && it.h == h } ?: Planes(w, h).also { fullSpare = it }
        return s to false
    }

    /** A full-size camera frame as a [LumaFrame] of half its size with the full one attached;
     *  null when its planes are not laid out as expected. */
    private fun fullFrame(proxy: ImageProxy): LumaFrame? {
        val p = proxy.planes
        val w = proxy.width; val h = proxy.height
        if (p.size < 3 || w % 2 != 0 || h % 2 != 0) return null
        val id = frameId.incrementAndGet()
        val (full, own) = nextFull(w, h, id)
        val color = keepColor && p[1].rowStride == p[2].rowStride && p[1].pixelStride == p[2].pixelStride
        val half = ByteArray(w / 2 * (h / 2))
        // the half-size frame has its own colour, for a photo taken when the full one is gone
        val halfColor = if (!color || w % 4 != 0 || h % 4 != 0) null
            else (w / 4 * (h / 4)).let { Chroma(ByteArray(it), ByteArray(it), w / 4, 1) }
        if (!FusionHd.take(p[0].buffer, p[0].rowStride, p[1].buffer, p[2].buffer, p[1].rowStride,
                           p[1].pixelStride, w, h, full.y, if (color) full.uv else null, half, halfColor)) return null
        full.hasColor = color
        return LumaFrame(half, w / 2, h / 2, id, captureNs(proxy.imageInfo.timestamp), halfColor, full.takeIf { own })
    }

    /** Keep each frame's colour too: only the visible photo saved with a fused one needs it. */
    @Volatile var keepColor = false

    /** The frame's colour planes, or null when they are not laid out as YUV_420_888's. */
    private fun chroma(proxy: ImageProxy): Chroma? {
        val u = proxy.planes.getOrNull(1) ?: return null
        val v = proxy.planes.getOrNull(2) ?: return null
        val last = (proxy.height / 2 - 1) * u.rowStride + (proxy.width / 2 - 1) * u.pixelStride
        if (u.rowStride != v.rowStride || u.pixelStride != v.pixelStride ||
            u.buffer.remaining() <= last || v.buffer.remaining() <= last) return null
        fun bytes(b: ByteBuffer) = ByteArray(last + 1).also { b.get(it) }
        return Chroma(bytes(u.buffer), bytes(v.buffer), u.rowStride, u.pixelStride)
    }

    private val recent = ArrayDeque<LumaFrame>()

    /** Of the last [RECENT_N] frames, the one taken nearest to [tNs] (System.nanoTime()
     *  clock): wide search's AI colouring pairs the thermal frame with the visible one of the
     *  same moment, not the newest (PLAN_WIDE_COLORIZE.md, ghosting). */
    fun nearest(tNs: Long): LumaFrame? = synchronized(recent) { recent.minByOrNull { abs(it.tNs - tNs) } }

    // Focus-distance reporting, read for the fusion distance source. Calibration
    // level is a static lens characteristic (0 UNCALIBRATED / 1 APPROXIMATE /
    // 2 CALIBRATED); diopters is the median of the last settled LENS_FOCUS_DISTANCE
    // readings (1/m on a calibrated lens, 0 = ∞) — readings taken while AF is
    // sweeping the lens are dropped, that sweep is what made the value jump.
    @Volatile var focusCalibration: Int? = null; private set
    @Volatile var minFocusDiopters: Float? = null; private set
    @Volatile var focusDiopters: Float? = null; private set
    @Volatile var afActive = false; private set
    /** AF is searching right now; [focusDiopters] holds the last settled value. */
    @Volatile var afScanning = false; private set
    /** The centred AF window was accepted by the HAL (else AF weights the whole frame). */
    @Volatile var afCentreRegion = false; private set
    /** Last CONTROL_AF_STATE (null = not reported) — diagnostics: tells a settled
     *  focus from one the AF gave up on (PASSIVE_UNFOCUSED / NOT_FOCUSED_LOCKED). */
    @Volatile var afState: Int? = null; private set
    /** AF regions the HAL reports in its capture results, normalized to the sensor
     *  active array (sensor orientation). Null = not reported; empty = no weighted
     *  region, i.e. the HAL meters the whole frame. */
    @Volatile var halAfRegions: List<RectF>? = null; private set
    /** tan of the half field of view along the sensor's x and y (lens intrinsics, else
     *  focal length / sensor size); null = not reported. Assumes the 4:3 analysis stream
     *  spans the whole sensor — it is what the fusion zoom is estimated from. */
    @Volatile var fovTan: Pair<Float, Float>? = null; private set
    /** SENSOR_INFO_ACTIVE_ARRAY_SIZE, what the AF regions are expressed in. */
    @Volatile private var activeArray: Rect? = null
    private var lastHalRegions: Array<MeteringRectangle>? = null
    /** Physical lens the logical camera is streaming from (null = not a logical
     *  multi-camera, or not reported) — a hidden switch to another lens changes what
     *  the raw focus reading means. [lensSwitches] counts changes since start, so a
     *  brief switch between two 2 Hz UI polls still shows. */
    @Volatile var activePhysicalId: String? = null; private set
    @Volatile var lensSwitches = 0; private set
    private val focusRing = FloatArray(FOCUS_MEDIAN_N)
    private var focusRingN = 0
    private var focusRingPos = 0

    /** Camera thread: keep settled readings only, publish their median. */
    private fun onFocusReading(d: Float?, af: Int?) {
        afState = af
        afActive = af != null && af != CaptureResult.CONTROL_AF_STATE_INACTIVE
        afScanning = af == CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN ||
                     af == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN
        if (d == null || d < 0f || afScanning) return
        focusRing[focusRingPos] = d
        focusRingPos = (focusRingPos + 1) % FOCUS_MEDIAN_N
        if (focusRingN < FOCUS_MEDIAN_N) focusRingN++
        val sorted = focusRing.copyOf(focusRingN).also { it.sort() }
        focusDiopters = sorted[focusRingN / 2]
    }

    /** Camera thread: publish the AF regions the HAL says it used (diagnostics). */
    private fun onAfRegions(regions: Array<MeteringRectangle>?) {
        val arr = activeArray ?: return
        if (regions != null && regions.contentEquals(lastHalRegions)) return
        lastHalRegions = regions
        halAfRegions = regions?.filter { it.meteringWeight > 0 && it.width > 0 && it.height > 0 }
            ?.map { m ->
                RectF(m.x.toFloat() / arr.width(), m.y.toFloat() / arr.height(),
                      (m.x + m.width).toFloat() / arr.width(),
                      (m.y + m.height).toFloat() / arr.height())
            }
    }

    /** The stream was started for full-size frames ([start]). */
    @Volatile var hd = false; private set

    /** Bind the analysis stream, [hd]: at 1280×960 where the camera has it. Main thread only;
     *  CAMERA permission must be granted. */
    fun start(hd: Boolean = false, onError: (String) -> Unit = {}) {
        if (running) return
        running = true
        this.hd = hd
        lifecycleOwner.registry.currentState = Lifecycle.State.STARTED
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val prov = future.get()
                provider = prov
                if (!running) return@addListener      // stopped while initialising

                val selector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            if (hd) Size(1280, 960) else Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                        )
                    )
                    .build()
                val builder = ImageAnalysis.Builder()
                    .setResolutionSelector(selector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                // Stabilisation shifts the image relative to the rigidly mounted thermal
                // camera, so ask for it off. A HAL may ignore the request. An
                // analysis-only use case may not enable continuous AF by itself, so
                // request it explicitly and read the lens focus distance per frame —
                // the fusion overlay uses it as the AUTO object distance.
                Camera2Interop.Extender(builder)
                    .setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                    .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE,
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    .setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession, request: CaptureRequest,
                            result: TotalCaptureResult,
                        ) {
                            onFocusReading(result.get(CaptureResult.LENS_FOCUS_DISTANCE),
                                           result.get(CaptureResult.CONTROL_AF_STATE))
                            onAfRegions(result.get(CaptureResult.CONTROL_AF_REGIONS))
                            result.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)?.let { id ->
                                if (activePhysicalId != null && id != activePhysicalId) lensSwitches++
                                activePhysicalId = id
                            }
                        }
                    })
                val analysis = builder.build()

                val exec = Executors.newSingleThreadExecutor()
                analysisExecutor = exec
                if (!hd) exec.execute { fullPool.clear(); fullSpare = null }
                fun plainFrame(proxy: ImageProxy): LumaFrame {
                    val plane = proxy.planes[0]           // Y plane, pixelStride 1
                    val w = proxy.width
                    val h = proxy.height
                    val rowStride = plane.rowStride
                    val buf = plane.buffer
                    val out = ByteArray(w * h)
                    if (rowStride == w) {
                        buf.get(out, 0, w * h)
                    } else {
                        for (y in 0 until h) {
                            buf.position(y * rowStride)
                            buf.get(out, y * w, w)
                        }
                    }
                    return LumaFrame(out, w, h, frameId.incrementAndGet(),
                                     captureNs(proxy.imageInfo.timestamp),
                                     if (keepColor) chroma(proxy) else null)
                }
                analysis.setAnalyzer(exec) { proxy ->
                    try {
                        val fr = (if (proxy.width >= FULL_MIN_W && FusionHd.available) fullFrame(proxy) else null)
                            ?: plainFrame(proxy)
                        latestFrame = fr
                        synchronized(recent) {
                            recent.addLast(fr)
                            while (recent.size > RECENT_N) recent.removeFirst()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "luma extract failed", e)
                    } finally {
                        proxy.close()
                    }
                }

                lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
                prov.unbind()      // nothing else of ours is bound, but be tidy
                val camera = prov.bindToLifecycle(
                    lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
                // Registration is only valid for one lens: hold the logical camera at 1x so
                // the HAL has no reason to hand over to the ultra-wide or telephoto.
                camera.cameraControl.setZoomRatio(1f)
                // Whether the focus distance above can be trusted: only APPROXIMATE
                // (1) or CALIBRATED (2) lenses report usable values.
                runCatching {
                    val info = Camera2CameraInfo.from(camera.cameraInfo)
                    focusCalibration = info.getCameraCharacteristic(
                        CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)
                    minFocusDiopters = info.getCameraCharacteristic(
                        CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
                    // Focus on the centre only: the thermal overlay is judged by what's in
                    // the middle, and a whole-frame AF keeps re-picking foreground/background.
                    val maxAf = info.getCameraCharacteristic(
                        CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
                    val arr = info.getCameraCharacteristic(
                        CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                    activeArray = arr
                    val k = info.getCameraCharacteristic(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
                    val pre = info.getCameraCharacteristic(
                        CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE) ?: arr
                    val f = info.getCameraCharacteristic(
                        CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                    val phys = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                    // intrinsics are in pre-correction array pixels
                    fovTan = if (k != null && k.size >= 2 && k[0] > 0f && k[1] > 0f && pre != null)
                        (pre.width() / 2f / k[0]) to (pre.height() / 2f / k[1])
                    else if (f != null && f > 0f && phys != null)
                        (phys.width / 2f / f) to (phys.height / 2f / f)
                    else null
                    if (maxAf > 0 && arr != null) {
                        val rw = (arr.width() * AF_CENTER_FRAC).toInt()
                        val rh = (arr.height() * AF_CENTER_FRAC).toInt()
                        val region = MeteringRectangle(arr.centerX() - rw / 2,
                            arr.centerY() - rh / 2, rw, rh, MeteringRectangle.METERING_WEIGHT_MAX)
                        Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(
                            CaptureRequestOptions.Builder()
                                .setCaptureRequestOption(CaptureRequest.CONTROL_AF_REGIONS,
                                                         arrayOf(region))
                                .build())
                        afCentreRegion = true
                    }
                }.onFailure { Log.w(TAG, "focus characteristics unavailable", it) }
            } catch (e: Exception) {
                Log.e(TAG, "camera start failed", e)
                running = false
                onError(e.message ?: "camera start failed")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** Unbind and drop the stream. Main thread only. */
    fun stop() {
        running = false
        runCatching { provider?.unbindAll() }
        lifecycleOwner.registry.currentState = Lifecycle.State.CREATED
        analysisExecutor?.shutdown()
        analysisExecutor = null
        latestFrame = null
        synchronized(recent) { recent.clear() }
        focusDiopters = null
        afActive = false
        afScanning = false
        afCentreRegion = false
        afState = null
        halAfRegions = null
        lastHalRegions = null
        activeArray = null
        activePhysicalId = null
        lensSwitches = 0
        focusRingN = 0
        focusRingPos = 0
        focusCalibration = null
        minFocusDiopters = null
    }
}
