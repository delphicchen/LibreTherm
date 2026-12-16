package com.magnity.viewer.ui

import com.magnity.viewer.ui.ViewerViewModel.Companion.TAG
import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.magnity.viewer.R
import com.magnity.viewer.pipeline.NcnnUpscaler
import com.magnity.viewer.pipeline.SrTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/* ViewerViewModel, part: Thermal SR model files — what is installed, importing a package,
 * removing it. The state lives in ViewerViewModel. No download: the app has no INTERNET
 * permission (docs/SUPPLY_CHAIN.md); a package from the `sr-models` release is imported. */

/** True when a converted model for the frame size [grid] (w, h) is present on the device.
 *  The grid comes from the drawer's frame-size state: reading [ViewerViewModel.lastFrame]
 *  here made the whole drawer recompose on every frame shown. */
fun ViewerViewModel.ncnnModelInstalled(grid: Pair<Int, Int>?): Boolean {
    val (w, h) = grid ?: return false
    val ctx = getApplication<Application>()
    return NcnnUpscaler.isInstalled(ctx, w, h, srTier) ||
        NcnnUpscaler.isInstalled(ctx, w, h, SrTier.FULL)
}

/** Where to adb-push the .param/.bin — shown in the drawer. */
fun ViewerViewModel.ncnnModelDir(): String = NcnnUpscaler.modelDir(getApplication()).absolutePath

fun ViewerViewModel.refreshSrModelInfo() {
    viewModelScope.launch(Dispatchers.IO) { loadSrModelInfo() }
}

/** Blocking (file listing): [srImported] and [srTiers] from what is on disk. */
private fun ViewerViewModel.loadSrModelInfo() {
    val ctx = getApplication<Application>()
    srImported = SrTier.entries.associateWith { NcnnUpscaler.importedSizes(ctx, it) }
        .filterValues { it.isNotEmpty() }
    srTiers = NcnnUpscaler.availableTiers(ctx)
}

/** "Lite · 256x192, 192x256" for a notice. */
private fun ViewerViewModel.srModelText(tier: SrTier, sizes: List<String>) =
    str(srTierLabel(tier)) + " · " + sizes.joinToString()

/** Install a model package (zip of thermal_<w>x<h>_fp16.param/.bin) picked in the drawer;
 *  its size ([SrTier]) becomes the one in use — it is the model you meant to try. */
fun ViewerViewModel.importSrModel(uri: android.net.Uri) {
    val ctx = getApplication<Application>()
    viewModelScope.launch(Dispatchers.IO) {
        notice = try {
            val got = ctx.contentResolver.openInputStream(uri)
                ?.use { NcnnUpscaler.importPackage(ctx, it) }
                ?: error("cannot open the file")
            loadSrModelInfo()
            srTier = got.tier
            ncnnReload = true
            str(R.string.n_sr_imported, srModelText(got.tier, got.sizes))
        } catch (e: Throwable) {
            Log.e(TAG, "SR model import failed", e)
            str(R.string.n_sr_import_failed, e.message ?: "")
        }
    }
}

/** Back to the model built into the APK (every imported size is removed). */
fun ViewerViewModel.removeSrModel() {
    viewModelScope.launch(Dispatchers.IO) {
        NcnnUpscaler.removeImported(getApplication())
        loadSrModelInfo()
        srTier = SrTier.FULL
        ncnnReload = true
        notice = str(R.string.n_using_builtin)
    }
}
