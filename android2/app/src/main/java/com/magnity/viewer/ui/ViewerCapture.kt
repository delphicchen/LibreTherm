package com.magnity.viewer.ui

import com.magnity.viewer.ui.ViewerViewModel.Companion.FUSED_PROVIDER
import com.magnity.viewer.ui.ViewerViewModel.Companion.TAG
import com.magnity.viewer.ui.ViewerViewModel.Companion.THERMAL_BACKLOG_MAX
import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.location.Location
import android.location.LocationManager
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import androidx.lifecycle.viewModelScope
import com.magnity.viewer.R
import com.magnity.viewer.media.FrameComposer
import com.magnity.viewer.media.MediaSaver
import com.magnity.viewer.media.ThermalStream
import com.magnity.viewer.media.VideoRecorder
import com.magnity.viewer.pipeline.ArgbImage
import com.magnity.viewer.pipeline.Chroma
import com.magnity.viewer.pipeline.HdOut
import com.magnity.viewer.pipeline.VisiblePhoto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/* ViewerViewModel, part: what leaves the app — screenshots, video and .mgt recordings,
 * saved temperature captures and their geo-tag. The state lives in ViewerViewModel. */

// ---- geo-tag --------------------------------------------------------------

fun ViewerViewModel.hasLocationPermission(): Boolean =
    ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

/** Listen for fixes only while geo-tagging is on; a listener on the main executor just
 *  stores the fix, so nothing touches the processing loop. */
@SuppressLint("MissingPermission")
internal fun ViewerViewModel.updateLocationUpdates() {
    val ctx = getApplication<Application>()
    val lm = ctx.getSystemService(LocationManager::class.java) ?: return
    val want = geotag && hasLocationPermission()
    if (want == locationActive) return
    if (!want) {
        removeLocationUpdates(lm)
        locationActive = false
        location = null
        return
    }
    // "fused" is a platform provider from Android 12; older phones may still list one
    val providers = if (LocationManagerCompat.hasProvider(lm, FUSED_PROVIDER))
        listOf(FUSED_PROVIDER)
    else listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { LocationManagerCompat.hasProvider(lm, it) }
    val req = LocationRequestCompat.Builder(10_000)
        .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
        .setMinUpdateDistanceMeters(5f)
        .build()
    try {
        location = providers.mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        providers.forEach {
            LocationManagerCompat.requestLocationUpdates(lm, it, req, ctx.mainExecutor, locationListener)
        }
        locationActive = true
    } catch (e: Exception) {
        Log.e(TAG, "location updates failed", e)
        notice = str(R.string.n_location_unavailable, e.message ?: "")
    }
}

/** Removing a listener needs no location permission (the platform call asks for
 *  none); the compat wrapper is only annotated as if it did. */
@SuppressLint("MissingPermission")
internal fun ViewerViewModel.removeLocationUpdates(lm: LocationManager) {
    runCatching { LocationManagerCompat.removeUpdates(lm, locationListener) }
}

/** The fix to embed in a capture: null when geo-tag is off or the fix is over 10 min old. */
private fun ViewerViewModel.captureLocation(): Location? =
    location?.takeIf { geotag && System.currentTimeMillis() - it.time < 10 * 60_000 }

// ---- screenshot / video ---------------------------------------------------

/** [scale]: as fine as the frame's own pixels unless a running video has its size already. */
private fun ViewerViewModel.composite(fr: FrameResult, scale: Int = FrameComposer.finer(fr)) = FrameComposer.compose(
    fr, displayLut(), showMaxRoi, showMinRoi, measures,
    if (showCenter) centerCelsius(fr) else null, scale)

/** [work] on the IO threads, with [fr]'s Bitmap kept from being drawn over meanwhile. */
private fun ViewerViewModel.withFrame(fr: FrameResult, work: () -> Unit) {
    frameBitmaps.hold(fr.bitmap)
    viewModelScope.launch(Dispatchers.IO) { work() }.invokeOnCompletion { frameBitmaps.release(fr.bitmap) }
}

fun ViewerViewModel.takeScreenshot() {
    val fr = lastRealFrame ?: return
    val ctx = getApplication<Application>()
    val shot = fr.fused?.takeIf { fusionPhotos }
    if (shot != null) { saveFusionPhotos(fr, shot); return }
    withFrame(fr) {
        val loc = captureLocation()
        notice = try {
            MediaSaver.savePng(ctx, composite(fr), loc)
                ?.let { (_, tagged) ->
                    str(R.string.n_snapshot_saved) + geoSuffix(loc, tagged) +
                        thermalSuffix(fr)
                }
                ?: str(R.string.n_snapshot_failed)
        } catch (e: Throwable) {
            Log.e(TAG, "screenshot failed", e); str(R.string.n_snapshot_failed_msg, e.message ?: "")
        }
    }
}

/**
 * A fused frame as three photos of the same moment, each geo-tagged when that is on: the
 * visible camera's own picture, the thermal one alone (marks and scale as in the fused one)
 * and the fused one — last, so the gallery shows it first. One that fails does not cost the
 * others; the message names it.
 */
private fun ViewerViewModel.saveFusionPhotos(fr: FrameResult, shot: FusedShot) {
    val ctx = getApplication<Application>()
    // first of all, on this thread: its memory is soon a newer frame's
    val visible = shot.visible.withFull { p ->
        fun bytes(b: java.nio.ByteBuffer, from: Int) =
            b.duplicate().run { position(from); ByteArray(remaining()).also { get(it) } }
        p?.let { VisibleShot(bytes(it.y, 0), it.w, it.h, if (it.hasColor) Chroma(bytes(it.uv, 0), bytes(it.uv, 1), it.w, 2) else null) }
    } ?: shot.visible.let { VisibleShot(it.data, it.width, it.height, it.color) }
    withFrame(fr) {
        val loc = captureLocation()
        val stamp = MediaSaver.stamp()
        val saved = ArrayList<String>(); val failed = ArrayList<String>()
        var tagged = true
        fun save(suffix: String, label: Int, picture: () -> Bitmap) {
            val r = try {
                MediaSaver.savePng(ctx, picture(), loc, stamp + suffix)
            } catch (e: Throwable) {
                Log.e(TAG, "photo $suffix failed", e); null
            }
            if (r == null) failed += str(label) else { saved += str(label); tagged = tagged && r.second }
        }
        save("_visible", R.string.photo_visible) {
            VisiblePhoto.upright(visible.y, visible.w, visible.h, visible.color, shot.rotation).toBitmap()
        }
        save("_ir", R.string.photo_ir) {
            // drawn again from this frame's field, so nothing extra is kept for every frame
            val bmp = renderExec.submit(Callable { thermalPicture(shot.p, HdOut.LOOK).toBitmap() }).get(15, TimeUnit.SECONDS)
            composite(fr.copy(bitmap = bmp, inset = null, wide = null, wideSrc = null, fused = null))
        }
        save("_fusion", R.string.photo_fusion) { composite(fr) }
        val sep = str(R.string.list_separator)
        notice = if (saved.isEmpty()) str(R.string.n_snapshot_failed)
            else str(R.string.n_photos_saved, saved.joinToString(sep)) + geoSuffix(loc, tagged) +
                thermalSuffix(fr) +
                if (failed.isEmpty()) "" else " " + str(R.string.n_photos_failed, failed.joinToString(sep))
    }
}

private class VisibleShot(val y: ByteArray, val w: Int, val h: Int, val color: Chroma?)

private fun ArgbImage.toBitmap(): Bitmap = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)

/** Companion .mgt for a snapshot, when the option is on: the field behind the PNG. */
private fun ViewerViewModel.thermalSuffix(fr: FrameResult): String {
    if (!saveThermalData || fr.videoOnly) return ""
    val name = ThermalStream.writeSingle(getApplication(), fr.temps, fr.w, fr.h,
                                         fr.emissivity)
    return if (name != null) " + $name" else " " + str(R.string.n_temp_file_failed)
}

fun ViewerViewModel.toggleRecording() {
    if (recording) { stopRecording(); return }
    val fr = lastFrame ?: return
    val ctx = getApplication<Application>()
    viewModelScope.launch(Dispatchers.IO) {
        val (w, h) = FrameComposer.outSize(fr)
        val fine = FrameComposer.finer(fr)
        try {
            val loc = captureLocation()
            // a phone whose encoders will not take the doubled size: the usual one
            val r = runCatching { VideoRecorder(ctx, w * fine, h * fine, loc) }
                .getOrElse { if (fine > 1) VideoRecorder(ctx, w, h, loc) else throw it }
            // a failed temperature file must not cost the video
            thermalWriter = if (saveThermalData)
                runCatching { ThermalStream.Writer(ctx, fr.w, fr.h, emissivityNow) }
                    .onFailure { Log.e(TAG, "thermal stream start failed", it) }
                    .getOrNull()
            else null
            recorder = r                    // last: frames start flowing from here
            if (geotag && loc == null) notice = str(R.string.n_rec_no_geotag)
            recordStartMs = System.currentTimeMillis()
            recording = true
        } catch (e: Throwable) {
            Log.e(TAG, "recorder start failed", e)
            notice = str(R.string.n_rec_start_failed, e.message ?: "")
        }
    }
}

private fun ViewerViewModel.geoSuffix(loc: Location?, tagged: Boolean) = when {
    !geotag -> ""
    loc == null -> " " + str(R.string.n_geo_no_fix)
    tagged -> " " + str(R.string.n_geo_tagged)
    else -> " " + str(R.string.n_geo_failed)
}

fun ViewerViewModel.stopRecording() {
    val r = recorder; val t = thermalWriter
    recorder = null; thermalWriter = null
    // queued behind the frames already handed to each executor, so a stop / close never
    // runs while a write is still in progress
    val closed = t?.let { w ->
        runCatching {
            thermalExec.submit<String?> {
                closedWriter = w
                if (w.close() != null) w.displayName else null
            }
        }.getOrNull()
    }
    if (r == null) return
    recording = false
    runCatching {
        recExec.execute {
            val uri = r.stop()
            val temps = runCatching { closed?.get() }.getOrNull()
            notice = if (uri != null)
                         plural(if (r.geoTagged) R.plurals.n_video_saved_geo
                                else R.plurals.n_video_saved, r.frames, r.codecName, r.frames) +
                             (temps?.let { " + $it" } ?: "")
                     else str(R.string.n_rec_failed)
        }
    }
}

/** Called on the render thread right after a frame is built; never blocks. */
internal fun ViewerViewModel.feedRecorder(fr: FrameResult) {
    val r = recorder ?: return
    val (w, h) = FrameComposer.outSize(fr)
    val fine = r.width / w                        // the video's, whatever this frame's
    if (fine < 1 || w * fine != r.width || h * fine != r.height) return     // rotated mid-recording: skip
    // fr.temps is this frame's own array and never written again
    val t = thermalWriter?.takeIf { !fr.videoOnly && it.width == fr.w && it.height == fr.h }
    if (t != null && thermalBacklog.get() < THERMAL_BACKLOG_MAX) {
        thermalBacklog.incrementAndGet()
        runCatching {
            thermalExec.execute {
                try {
                    if (closedWriter !== t) t.addFrame(fr.temps)
                } catch (e: Throwable) {
                    Log.e(TAG, "temperature frame failed", e)
                } finally { thermalBacklog.decrementAndGet() }
            }
        }.onFailure { thermalBacklog.decrementAndGet() }
    }
    if (!recBusy.compareAndSet(false, true)) return
    recExec.execute {
        var broke = false
        try {
            val bmp = composite(fr, fine)
            val cur = recorder
            if (cur === r && bmp.width == r.width && bmp.height == r.height) r.addFrame(bmp)
        } catch (e: Throwable) {
            Log.e(TAG, "video frame failed", e)
            notice = str(R.string.n_rec_stopped, e.message ?: "")
            broke = true
        } finally { recBusy.set(false) }
        if (broke) stopRecording()   // encoder broke — finalise what we have
    }
}

// ---- saved temperature captures --------------------------------------------

/** Open a .mgt capture for review; the live stream keeps running underneath. */
fun ViewerViewModel.openPlayback(uri: android.net.Uri) {
    val ctx = getApplication<Application>()
    viewModelScope.launch(Dispatchers.IO) {
        val name = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                                      null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "capture"
        val opened = runCatching { ThermalStream.Reader(ctx, uri) }
        withContext(Dispatchers.Main) {
            opened.onSuccess { r ->
                playback?.close()
                playback = ThermalPlayback(r, name)
            }.onFailure {
                Log.e(TAG, "playback open failed", it)
                notice = str(R.string.n_cannot_read_capture, it.message ?: "")
            }
        }
    }
}

fun ViewerViewModel.closePlayback() {
    playback?.close()
    playback = null
}

/**
 * Playback (.mgt): [field] through the live view's upscaler (the button's mode, model
 * and size) on the render thread, coloured with [lut]. Returns the frame's own Bitmap —
 * the upscaler reuses its pixel buffers. [fresh]: not the frame after the last one.
 */
suspend fun ViewerViewModel.renderForPlayback(field: FloatArray, w: Int, h: Int, lo: Float, hi: Float,
                              history: List<FloatArray>, lut: IntArray,
                              raw: FloatArray = field, rawHistory: List<FloatArray> = history,
                              fresh: Boolean = false): android.graphics.Bitmap =
    kotlinx.coroutines.suspendCancellableCoroutine { c ->
        val queued = runCatching {
            renderExec.execute {
                if (!c.isActive) return@execute           // superseded by a newer frame
                c.resumeWith(runCatching {
                    // v8 (PLAN_V8.md) takes the unfiltered fields; the range stays the filtered one's
                    val hd = hdOut(w, h, HdOut.PLAYBACK, fresh || rawHistory.isEmpty())
                    val img = if (srAligned) render(raw, w, h, lo, hi, rawHistory, lut, lead = field, hd = hd)
                              else render(field, w, h, lo, hi, history, lut, hd = hd)
                    android.graphics.Bitmap.createBitmap(img.px, 0, img.w, img.w, img.h,
                        android.graphics.Bitmap.Config.ARGB_8888)
                })
            }
        }
        queued.exceptionOrNull()?.let { c.resumeWith(Result.failure(it)) }
    }
