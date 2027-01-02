package com.magnity.viewer.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magnity.viewer.R
import com.magnity.viewer.pipeline.Fusion
import com.magnity.viewer.pipeline.FusionCalibration
import com.magnity.viewer.pipeline.SrTier
import com.magnity.viewer.pipeline.TempUnit
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** The drawer's cards; the bit of each in [ViewerViewModel.drawerCards] says it is open. */
private enum class DrawerCard { MEASURE, PICTURE, FUSION, CAMERA, STORAGE, ADVANCED }

/**
 * The settings drawer: six cards that fold, what is used most first. What has a button on the
 * main screen (fusion on / off, frame interpolation, the palette, the upscaler) is not repeated
 * here. The developers' tools show only while Debug is on — except the HIK 4117's stream test,
 * whose report testers are asked for.
 */
@Composable
internal fun DrawerControls(vm: ViewerViewModel, onAlign: () -> Unit, onWizard: () -> Unit,
                            onCloseDrawer: () -> Unit) {
    val ctx = LocalContext.current
    val version = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
    }
    @Composable
    fun card(c: DrawerCard, icon: androidx.compose.ui.graphics.vector.ImageVector, title: Int, summary: String,
             content: @Composable ColumnScope.() -> Unit) {
        val bit = 1 shl c.ordinal
        SettingsCard(icon, stringResource(title), summary, vm.drawerCards and bit != 0,
                     { vm.drawerCards = vm.drawerCards xor bit }, content)
    }
    Column(
        Modifier.fillMaxHeight().verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.Bottom) {
            Text("LibreTherm", color = FG, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                 modifier = Modifier.weight(1f))
            Text(version, color = DIM, fontSize = 12.sp)
        }
        card(DrawerCard.MEASURE, IC_MEASURE, R.string.sec_measure,
             "ε %.2f · %s".format(vm.emissivityNow, TempUnit.symbol)) { MeasureSettings(vm) }
        card(DrawerCard.PICTURE, IC_PICTURE, R.string.sec_picture,
             stringResource(R.string.sec_picture_sum)) { PictureSettings(vm) }
        card(DrawerCard.FUSION, IC_FUSION, R.string.fusion,
             if (vm.fusionOn) fusionModeName(vm.fusionMode) else stringResource(R.string.cam_off)) {
            FusionSettings(vm, onAlign, onWizard)
        }
        card(DrawerCard.CAMERA, IC_CAMERA, R.string.sec_camera,
             if (vm.connected) vm.cameraKind else stringResource(R.string.st_disconnected)) { CameraSettings(vm) }
        card(DrawerCard.STORAGE, IC_STORAGE, R.string.sec_storage,
             stringResource(R.string.sec_storage_sum)) { StorageSettings(vm, onCloseDrawer) }
        card(DrawerCard.ADVANCED, IC_ADVANCED, R.string.sec_advanced,
             stringResource(R.string.sec_advanced_sum)) { AdvancedSettings(vm) }
    }
}

@Composable
private fun fusionModeName(m: Fusion.Mode) = stringResource(when (m) {
    Fusion.Mode.EDGES -> R.string.fusion_edges
    Fusion.Mode.BLEND -> R.string.fusion_blend
    Fusion.Mode.SEARCH -> R.string.fusion_wide
})

@Composable
private fun MeasureSettings(vm: ViewerViewModel) {
    val own = vm.ownEmissivity
    if (own != null) SettingsItem(stringResource(R.string.emissivity), "%.2f".format(own)) {
        Text(stringResource(R.string.emis_camera_own), color = DIM, fontSize = 12.sp, lineHeight = 16.sp)
    } else SettingsItem(stringResource(R.string.emissivity), "%.2f".format(vm.emissivity),
                 stringResource(R.string.emis_metal_hint)) {
        ThinSlider(vm.emissivity, 0.10f..1f) { vm.emissivity = (it * 100).roundToInt() / 100f }
        val presets = listOf(1f to "1.00", 0.98f to stringResource(R.string.emis_skin),
                             0.95f to stringResource(R.string.emis_matte), 0.90f to stringResource(R.string.emis_wood))
        Segmented(presets, presets.firstOrNull { abs(vm.emissivity - it.first) < 0.005f }?.first) { vm.emissivity = it }
    }
    SettingsItem(stringResource(R.string.temp_unit)) {
        Segmented(listOf(false to "°C", true to "°F"), vm.fahrenheit) { vm.fahrenheit = it }
    }
    SettingsItem(stringResource(R.string.marker_style), info = stringResource(R.string.help_live)) {
        Segmented(listOf(MarkerStyle.DEFAULT to stringResource(R.string.marker_default),
                         MarkerStyle.CROSS to stringResource(R.string.marker_cross),
                         MarkerStyle.DOT to stringResource(R.string.marker_dot),
                         MarkerStyle.RING to stringResource(R.string.marker_ring)), vm.markerStyle) { vm.markerStyle = it }
    }
    ReadoutRate(vm)
}

/** How often the MIN / MAX / CTR / ROI numbers change: typed in Hz, 0.1 … 10. */
@Composable
private fun ReadoutRate(vm: ViewerViewModel) {
    fun shown() = "%.2f".format(java.util.Locale.ROOT, 1000f / vm.readoutMs.coerceAtLeast(1))
        .trimEnd('0').trimEnd('.')
    var hzText by remember { mutableStateOf(shown()) }
    val hz = hzText.trim().replace(',', '.').toFloatOrNull()?.takeIf { it in 0.1f..10f }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // OK button as well as the IME's Done: some keyboards (friend's phone) show no Done
    // on a number pad and Back leaves them up. A bad number falls back to the current rate.
    val commit = {
        hz?.let { vm.readoutMs = (1000f / it).roundToInt() }
        hzText = shown()
        focus.clearFocus()
        keyboard?.hide()
    }
    SettingsItem(stringResource(R.string.readout_rate)) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = hzText, singleLine = true, isError = hz == null,
                              onValueChange = { t ->
                                  hzText = t
                                  t.trim().replace(',', '.').toFloatOrNull()?.takeIf { it in 0.1f..10f }
                                      ?.let { vm.readoutMs = (1000f / it).roundToInt() }
                              },
                              suffix = { Text("Hz", color = DIM) },
                              textStyle = TextStyle(color = FG, fontSize = 14.sp),
                              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal,
                                                                imeAction = ImeAction.Done),
                              keyboardActions = KeyboardActions(onDone = { commit() }),
                              modifier = Modifier.weight(1f))
            SettingsButton(stringResource(R.string.confirm), Modifier) { commit() }
        }
        HintText(stringResource(R.string.readout_rate_hint), if (hz == null) HOT else DIM)
    }
}

@Composable
private fun PictureSettings(vm: ViewerViewModel) {
    SettingsSwitch(stringResource(R.string.hd_picture), vm.hdPicture, { vm.hdPicture = it },
                   hint = stringResource(R.string.hd_picture_hint))
    SettingsSwitch(stringResource(R.string.temporal_denoise), vm.temporalDenoise, { vm.temporalDenoise = it })
    if (vm.temporalDenoise) {
        SettingsItem(stringResource(R.string.denoise_strength), "%.2f".format(vm.temporalStrength)) {
            ThinSlider(vm.temporalStrength, 0.5f..0.95f) { vm.temporalStrength = it }
        }
    }
    SettingsSwitch(stringResource(R.string.spatial_denoise), vm.spatialDenoise && !vm.thermalSrActive,
                   { vm.spatialDenoise = it }, enabled = !vm.thermalSrActive,
                   hint = if (vm.thermalSrActive) stringResource(R.string.spatial_off_sr) else null)
    // auto range floor: what it is and which way to turn it behind its ⓘ
    SettingsItem(stringResource(R.string.min_span), TempUnit.fmtDelta(vm.minSpan),
                 stringResource(R.string.min_span_hint)) {
        ThinSlider(vm.minSpan, 0.2f..3f) { vm.minSpan = (it * 10f).roundToInt() / 10f }
    }
}

@Composable
private fun FusionSettings(vm: ViewerViewModel, onAlign: () -> Unit, onWizard: () -> Unit) {
    if (!vm.fusionOn) {                 // its switch is the main screen's button
        HintText(stringResource(R.string.fusion_off_hint, stringResource(R.string.fusion_short)))
        return
    }
    Segmented(Fusion.Mode.entries.map { it to fusionModeName(it) }, vm.fusionMode) { vm.fusionMode = it }
    SettingsItem(stringResource(when (vm.fusionMode) {
                     Fusion.Mode.EDGES -> R.string.edge_strength
                     Fusion.Mode.BLEND -> R.string.thermal_weight
                     Fusion.Mode.SEARCH -> R.string.thermal_opacity
                 }), "%.2f".format(vm.fusionStrength)) {
        ThinSlider(vm.fusionStrength, 0f..1f) { vm.fusionStrength = it }
    }
    if (vm.fusionMode == Fusion.Mode.SEARCH) {
        SettingsSwitch(stringResource(R.string.wide_ai_align), vm.wideAiAlign, { vm.wideAiAlign = it },
                       hint = stringResource(R.string.wide_ai_align_hint))
    }
    SettingsItem(stringResource(R.string.wide_ai_lag), "${vm.wideAiLagMs} ms",
                 stringResource(R.string.wide_ai_lag_hint)) {
        ThinSlider(vm.wideAiLagMs.toFloat(), 0f..300f) { vm.wideAiLagMs = (it / 10f).roundToInt() * 10 }
    }
    SettingsFold(stringResource(R.string.fusion_dist_calib)) { FusionCalibSettings(vm, onAlign, onWizard) }
}

/** Object distance, the calibration and the visible camera's mounting: set once per phone. */
@Composable
private fun FusionCalibSettings(vm: ViewerViewModel, onAlign: () -> Unit, onWizard: () -> Unit) {
    val frameGrid by rememberFrameGrid(vm)
    val distSrc = vm.fusionDistanceSource
    val effSrc = vm.effectiveDistanceSource()
    SettingsItem(stringResource(R.string.object_distance)) {
        Segmented(listOf(FusionCalibration.DistanceSource.AUTO to stringResource(R.string.dist_auto),
                         FusionCalibration.DistanceSource.MANUAL to stringResource(R.string.dist_manual),
                         FusionCalibration.DistanceSource.INFINITY to "∞"), distSrc) { vm.fusionDistanceSource = it }
    }
    if (distSrc == FusionCalibration.DistanceSource.AUTO) {
        val learned = vm.focusMap
        when {
            effSrc == FusionCalibration.DistanceSource.MANUAL ->
                HintText(stringResource(R.string.auto_unavailable), WARN)
            vm.focusTrusted() -> {}
            learned.usable -> HintText(stringResource(R.string.auto_learned, learned.points))
            else -> HintText(stringResource(R.string.focus_uncalibrated, learned.points))
        }
        SettingsSwitch(stringResource(R.string.offer_align), vm.fusionCalibPrompt, { vm.fusionCalibPrompt = it },
                       info = stringResource(R.string.offer_align_hint, FusionCalibration.RANGE_TOL_M))
    }
    if (effSrc == FusionCalibration.DistanceSource.MANUAL) {
        SettingsItem(stringResource(R.string.distance), vm.distanceText(vm.fusionManualInvZ)) {
            // linear in 1/Z: equal thumb travel = equal parallax change
            ThinSlider(vm.fusionManualInvZ, 0f..FusionCalibration.MAX_INVZ) {
                vm.fusionManualInvZ = it.coerceIn(0f, FusionCalibration.MAX_INVZ)
            }
            InvZStopLabels()
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsButton(stringResource(R.string.wizard_button), Modifier.weight(1f), strong = true, onClick = onWizard)
        SettingsButton(stringResource(R.string.align_live), Modifier.weight(1f), onClick = onAlign)
    }
    HintText(stringResource(R.string.zoom_offset, vm.zoomInEffect(frameGrid?.first), vm.fusionDx, vm.fusionDy))
    CalibrationSection(vm)
    SettingsItem(stringResource(R.string.visible_rotation)) {
        Segmented(listOf(0, 90, 180, 270).map { it to "$it°" }, vm.fusionRotation) { vm.fusionRotation = it }
    }
    SettingsSwitch(stringResource(R.string.show_crosshair), vm.fusionCrosshair, { vm.fusionCrosshair = it },
                   hint = stringResource(R.string.crosshair_hint))
    FocusLine(vm)
}

@Composable
private fun CameraSettings(vm: ViewerViewModel) {
    if (vm.canFocus)
        SettingsSwitch(stringResource(R.string.auto_focus), vm.autoFocus, { vm.autoFocus = it })
    // the Tiny1C / 1B module's own temporal filter (trails in low gain); its auto-FFC interval
    // is on the FFC button's ▾ (issue #53)
    if (vm.cameraKind == "tiny1c" || vm.cameraKind == "tiny1b") {
        SettingsItem(stringResource(R.string.module_tnr), info = stringResource(R.string.module_tnr_hint)) {
            Segmented(listOf(-1 to stringResource(R.string.cam_default), 0 to stringResource(R.string.cam_off),
                             1 to "1", 2 to "2", 3 to "3"), vm.moduleTnr) { vm.pickModuleTnr(it) }
        }
    }
    // flat field: the ring of a bigger / add-on lens, any camera
    SettingsSwitch(stringResource(R.string.flat_field), vm.flatFieldOn && vm.flatField != null,
                   { vm.flatFieldOn = it }, enabled = vm.flatField != null,
                   hint = vm.flatField?.let { stringResource(R.string.flat_field_saved, TempUnit.fmtDelta(it.spanC)) },
                   info = stringResource(R.string.flat_field_hint))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsButton(stringResource(if (vm.flatCapturing) R.string.flat_field_busy else R.string.flat_field_calibrate),
                       Modifier.weight(1f), enabled = vm.connected && !vm.flatCapturing) { vm.startFlatCapture() }
        SettingsButton(stringResource(R.string.flat_field_clear), Modifier.weight(1f),
                       enabled = vm.flatField != null && !vm.flatCapturing) { vm.clearFlatField() }
    }
    // the HIK 4117 diagnostic (PLAN_HIK4117.md): always here, its report is asked for
    if (vm.cameraKind.startsWith("hik")) {
        SettingsItem(stringResource(R.string.hik_test_title), info = stringResource(R.string.hik_test_hint)) {
            SettingsButton(stringResource(if (vm.sdkBusy) R.string.running else R.string.run_hik_test),
                           enabled = vm.connected && !vm.sdkBusy) { vm.runHik4117Test() }
        }
        TestLog(vm)
    }
    if (vm.cameraKind == "tm-x3") {                      // an experiment (issue #99): its report is asked for
        X3TemperaturePoints(vm)
        SettingsItem(stringResource(R.string.x3_raw_title), info = stringResource(R.string.x3_raw_hint)) {
            SettingsButton(stringResource(if (vm.sdkBusy) R.string.running else R.string.x3_raw_save),
                           enabled = vm.connected && !vm.sdkBusy) { vm.saveX3Pictures() }
        }
        TestLog(vm)
    }
    SettingsButton(stringResource(R.string.disconnect), enabled = vm.connected, danger = true) { vm.disconnect() }
}

/** Surfaces of known temperature for the X3's estimate: type one, then say which spot it is. */
@Composable
private fun X3TemperaturePoints(vm: ViewerViewModel) {
    var typed by remember { mutableStateOf("") }
    val celsius = typed.trim().replace(',', '.').toFloatOrNull()?.let(TempUnit::toC)?.takeIf { it in -40f..600f }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val done = { focus.clearFocus(); keyboard?.hide(); Unit }
    val add = { hottest: Boolean -> celsius?.let { vm.addX3Point(hottest, it) }; done() }
    SettingsItem(stringResource(R.string.x3_cal_title), info = stringResource(R.string.x3_cal_hint)) {
        OutlinedTextField(value = typed, singleLine = true, isError = typed.isNotBlank() && celsius == null,
                          onValueChange = { typed = it },
                          label = { Text(stringResource(R.string.x3_cal_known), color = DIM, fontSize = 12.sp) },
                          suffix = { Text(TempUnit.symbol, color = DIM) },
                          textStyle = TextStyle(color = FG, fontSize = 14.sp),
                          // not Decimal: such a keyboard may have no minus
                          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
                          keyboardActions = KeyboardActions(onDone = { done() }),
                          modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val on = vm.connected && celsius != null
            SettingsButton(stringResource(R.string.x3_cal_hottest), Modifier.weight(1f), enabled = on) { add(true) }
            SettingsButton(stringResource(R.string.x3_cal_coldest), Modifier.weight(1f), enabled = on) { add(false) }
        }
        if (vm.x3Points.isNotEmpty()) {
            val points = com.magnity.viewer.usb.X3Calibration.parse(vm.x3Points).points.sortedBy { it.celsius }
            HintText(stringResource(R.string.x3_cal_points, points.joinToString(" · ") { TempUnit.fmt(it.celsius, 1, space = true) }))
            SettingsButton(stringResource(R.string.x3_cal_clear), danger = true) { vm.x3Points = "" }
        }
    }
}

/** The last test's report, to read and to copy. */
@Composable
private fun TestLog(vm: ViewerViewModel) {
    val logText = vm.sdkLog ?: return
    Text(logText, color = Color(0xFF9DD69D), fontSize = 10.sp, lineHeight = 13.sp,
         fontFamily = FontFamily.Monospace,
         modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()))
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val copied = stringResource(R.string.n_report_copied)
    SettingsButton(stringResource(R.string.copy_report)) {
        clipboard.setText(androidx.compose.ui.text.AnnotatedString(vm.reportText()))
        vm.notice = copied
    }
}

@Composable
private fun StorageSettings(vm: ViewerViewModel, onCloseDrawer: () -> Unit) {
    val frameGrid by rememberFrameGrid(vm)
    SettingsSwitch(stringResource(R.string.save_thermal), vm.saveThermalData, { vm.saveThermalData = it },
                   hint = stringResource(R.string.save_thermal_hint,
                                         frameGrid?.let { it.first * it.second * 2 / 1024f } ?: 38f))
    SettingsSwitch(stringResource(R.string.fusion_photos), vm.fusionPhotos, { vm.fusionPhotos = it },
                   hint = stringResource(R.string.fusion_photos_hint))
    val locationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        vm.geotag = granted[Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (!vm.geotag) vm.notice = vm.str(R.string.geotag_needs_permission)
    }
    SettingsSwitch(stringResource(R.string.geotag), vm.geotag, { on ->
        if (on && !vm.hasLocationPermission()) {
            locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,
                                              Manifest.permission.ACCESS_COARSE_LOCATION))
        } else {
            vm.geotag = on
        }
    }, hint = if (!vm.geotag) null else vm.location?.let { stringResource(R.string.location_fix, it.accuracy) }
                                             ?: stringResource(R.string.waiting_location))
    val openCapture = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { vm.openPlayback(it) } }
    SettingsButton(stringResource(R.string.open_capture)) { openCapture.launch(arrayOf("*/*")); onCloseDrawer() }
}

@Composable
private fun AdvancedSettings(vm: ViewerViewModel) {
    // language names are written in their own language, so each is findable from any;
    // before Android 13 the app follows the system language (no per-app setting)
    if (vm.languageSelectable) SettingsItem(stringResource(R.string.language)) {
        Segmented(listOf("" to stringResource(R.string.lang_system), "en" to "English",
                         "zh-TW" to "繁體中文", "zh-CN" to "简体中文"), vm.appLanguage) { vm.setLanguage(it) }
    }
    SrModelSettings(vm)
    SettingsSwitch(stringResource(R.string.debug_info), vm.debugOsd, { vm.debugOsd = it },
                   hint = stringResource(R.string.debug_info_hint))
    if (vm.debugOsd) DebugTools(vm)
}

/** Thermal SR models: which upscaler and model size runs is the SR button's menu (bottom
 *  right of the main screen); getting and replacing the models stays here. */
@Composable
private fun SrModelSettings(vm: ViewerViewModel) {
    val frameGrid by rememberFrameGrid(vm)
    val tierNames = SrTier.entries.associateWith { stringResource(srTierLabel(it)) }
    // a model package = the zip of thermal_<w>x<h>_fp16.param/.bin from sr_train's
    // Colab export; it overrides the built-in model until removed
    val importModel = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { vm.importSrModel(it) } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HintText(if (vm.srImported.isEmpty()) stringResource(R.string.sr_model_builtin)
                 else stringResource(R.string.sr_model_imported, vm.srImported.entries.joinToString("; ") {
                     (t, sizes) -> tierNames.getValue(t) + " " + sizes.joinToString() }))
        if (!vm.ncnnModelInstalled(frameGrid))
            HintText(stringResource(R.string.sr_needs_model, vm.ncnnModelDir()), WARN)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsButton(stringResource(R.string.load_sr_model), Modifier.weight(1f)) {
                importModel.launch(arrayOf("*/*"))
            }
            if (vm.srImported.isNotEmpty())
                SettingsButton(stringResource(R.string.use_builtin), Modifier) { vm.removeSrModel() }
        }
    }
}

/** The developers' tools: shown only while Debug is on. */
@Composable
private fun DebugTools(vm: ViewerViewModel) {
    // the networks timed on this phone's processors (runs with the next camera frame)
    SettingsButton(stringResource(R.string.ai_bench)) { vm.requestAiBench() }
    if (vm.aiBenchText.isNotEmpty()) HintText(vm.aiBenchText)
    if (vm.fusionOn) {
        // B1 data collection for image-based triangulation (PLAN_TRIANGULATION.md)
        SettingsButton(stringResource(R.string.fusion_dump, vm.fusionDumpCount)) { vm.requestFusionDump() }
        // send the dumps without adb: one zip to the share sheet; then clear them
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsButton(stringResource(R.string.fusion_dumps_share), Modifier.weight(1f)) {
                scope.launch {
                    val zip = try {
                        vm.zipFusionDumps()
                    } catch (e: java.io.IOException) {
                        vm.notice = ctx.getString(R.string.n_fusion_dumps_failed, e.message ?: "")
                        return@launch
                    }
                    if (zip == null) {
                        vm.notice = ctx.getString(R.string.n_fusion_dumps_none)
                        return@launch
                    }
                    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", zip)
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND)
                        .setType("application/zip")
                        .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    ctx.startActivity(android.content.Intent.createChooser(send, zip.name))
                }
            }
            SettingsButton(stringResource(R.string.fusion_dumps_clear), Modifier.weight(1f)) { vm.clearFusionDumps() }
        }
    }
    // the smoke test drives the MAG SDK only
    if (vm.cameraKind == "mag160") {
        SettingsItem(stringResource(R.string.sdk_test_title)) {
            HintText(stringResource(R.string.sdk_test_interrupts))
            SettingsButton(stringResource(if (vm.sdkBusy) R.string.running else R.string.run_sdk_test),
                           enabled = !vm.sdkBusy) { vm.runSdkSmokeTest() }
        }
        TestLog(vm)
    }
}
