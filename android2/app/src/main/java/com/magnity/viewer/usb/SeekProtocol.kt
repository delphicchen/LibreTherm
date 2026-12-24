package com.magnity.viewer.usb

import kotlin.math.roundToInt

/**
 * Pure-Kotlin protocol and frame processing for Seek Thermal Compact / Compact XR
 * (VID 0x289D, PID 0x0010) and Seek Thermal Compact PRO (VID 0x289D, PID 0x0011).
 *
 * Protocol constants, initialization sequences, and dead-pixel filtering follow
 * OpenThermal/libseek-thermal (MIT License) with protocol facts cross-checked against
 * lod/seek-thermal-documentation.
 *
 * Unlike UVC radiometric modules, Seek Compact dongles output raw 14-bit microbolometer
 * counts rather than factory-calibrated Kelvin values. Flat-field calibration (shutter
 * frame subtraction), per-pixel gain normalization, and dead/patent-pixel interpolation
 * produce clean relative thermal images; absolute °C values are approximate (centered on
 * an assumed 42 °C housing shutter temperature with a nominal counts/°C slope).
 */
enum class SeekModel(
    val pid: Int,
    val kind: String,
    val displayName: String,
    val rawWidth: Int,
    val rawHeight: Int,
    val requestSize: Int,
    val roiX: Int,
    val roiY: Int,
    val width: Int,
    val height: Int,
    val frameIdIndex: Int,
    val fps: Int,
    /** Thermal lens focal length in native pixels: (width / 2) / tan(HFOV / 2). */
    val focalPx: Float,
    val countsPerC: Float,
) {
    /** Seek Compact / Compact XR (PIR206): 208×156 raw → 206×154 active even-sized ROI.
     *  Compact HFOV ≈ 36° → 103 / tan(18°) ≈ 317 px (XR shares PID 0x0010 with ~20° HFOV). */
    COMPACT(
        pid = 0x0010,
        kind = "seek-compact",
        displayName = "Seek Compact",
        rawWidth = 208,
        rawHeight = 156,
        requestSize = 16224,
        roiX = 0,
        roiY = 1,
        width = 206,
        height = 154,
        frameIdIndex = 10,
        fps = 9,
        focalPx = 317f,
        countsPerC = 37.5f,
    ),

    /** Seek Compact PRO: 342×260 raw → 320×240 active ROI.
     *  PRO HFOV ≈ 32° → 160 / tan(16°) ≈ 558 px. */
    PRO(
        pid = 0x0011,
        kind = "seek-pro",
        displayName = "Seek Compact PRO",
        rawWidth = 342,
        rawHeight = 260,
        requestSize = 13680,
        roiX = 1,
        roiY = 4,
        width = 320,
        height = 240,
        frameIdIndex = 2,
        fps = 9,
        focalPx = 558f,
        countsPerC = 40.0f,
    );

    val rawWords: Int get() = rawWidth * rawHeight
    val rawBytes: Int get() = rawWords * 2

    companion object {
        const val VID = 0x289D

        fun fromPid(pid: Int): SeekModel? = entries.firstOrNull { it.pid == pid }
    }
}

/** Vendor-specific USB control request IDs (SeekDevice.h in OpenThermal/libseek-thermal). */
object SeekCmd {
    const val READ_CHIP_ID = 54                   // 0x36
    const val TOGGLE_SHUTTER = 55                 // 0x37
    const val SET_OPERATION_MODE = 60             // 0x3C
    const val GET_OPERATION_MODE = 61             // 0x3D
    const val SET_IMAGE_PROCESSING_MODE = 62      // 0x3E
    const val GET_FIRMWARE_INFO = 78              // 0x4E
    const val START_GET_IMAGE_TRANSFER = 83       // 0x53
    const val TARGET_PLATFORM = 84                // 0x54
    const val SET_FIRMWARE_INFO_FEATURES = 85     // 0x55
    const val SET_FACTORY_SETTINGS_FEATURES = 86  // 0x56
    const val GET_FACTORY_SETTINGS = 88           // 0x58

    /** Frame status IDs in the raw frame header. */
    const val FRAME_FFC = 1       // Shutter flat-field calibration frame
    const val FRAME_THERMAL = 3   // Live thermal scene frame
    const val FRAME_GAIN = 4      // Startup calibration / dead-pixel reference frame
}

/** One vendor control transfer in the camera init sequence. */
class SeekControlStep(
    val isGet: Boolean,
    val cmd: Int,
    val payload: ByteArray,
)

object SeekProtocol {
    const val FFC_OFFSET = 0x4000
    const val DEFAULT_SHUTTER_TEMP_C = 42.0f
    const val MIN_TEMP_MC = -40_000
    const val MAX_TEMP_MC = 350_000

    private fun setStep(cmd: Int, vararg bytes: Int) =
        SeekControlStep(false, cmd, ByteArray(bytes.size) { bytes[it].toByte() })

    private fun getStep(cmd: Int, len: Int) =
        SeekControlStep(true, cmd, ByteArray(len))

    /** 4-byte little-endian word count payload for START_GET_IMAGE_TRANSFER. */
    fun frameRequestPayload(rawWords: Int): ByteArray = byteArrayOf(
        (rawWords and 0xFF).toByte(),
        ((rawWords ushr 8) and 0xFF).toByte(),
        ((rawWords ushr 16) and 0xFF).toByte(),
        ((rawWords ushr 24) and 0xFF).toByte(),
    )

    /** Sleep/shutdown payload sent to SET_OPERATION_MODE on close. */
    fun sleepPayload(): ByteArray = byteArrayOf(0x00, 0x00)

    /** Initialization steps after TARGET_PLATFORM (which is handled with deinit-retry). */
    fun initSteps(model: SeekModel): List<SeekControlStep> = when (model) {
        SeekModel.COMPACT -> listOf(
            setStep(SeekCmd.SET_OPERATION_MODE, 0x00, 0x00),
            getStep(SeekCmd.GET_FIRMWARE_INFO, 4),
            getStep(SeekCmd.READ_CHIP_ID, 12),
            setStep(SeekCmd.SET_FACTORY_SETTINGS_FEATURES, 0x20, 0x00, 0x30, 0x00, 0x00, 0x00),
            getStep(SeekCmd.GET_FACTORY_SETTINGS, 64),
            setStep(SeekCmd.SET_FACTORY_SETTINGS_FEATURES, 0x20, 0x00, 0x50, 0x00, 0x00, 0x00),
            getStep(SeekCmd.GET_FACTORY_SETTINGS, 64),
            setStep(SeekCmd.SET_FACTORY_SETTINGS_FEATURES, 0x0C, 0x00, 0x70, 0x00, 0x00, 0x00),
            getStep(SeekCmd.GET_FACTORY_SETTINGS, 24),
            setStep(SeekCmd.SET_FACTORY_SETTINGS_FEATURES, 0x06, 0x00, 0x08, 0x00, 0x00, 0x00),
            getStep(SeekCmd.GET_FACTORY_SETTINGS, 12),
            setStep(SeekCmd.SET_IMAGE_PROCESSING_MODE, 0x08, 0x00),
            getStep(SeekCmd.GET_OPERATION_MODE, 2),
            setStep(SeekCmd.SET_IMAGE_PROCESSING_MODE, 0x08, 0x00),
            setStep(SeekCmd.SET_OPERATION_MODE, 0x01, 0x00),
            getStep(SeekCmd.GET_OPERATION_MODE, 2),
        )

        SeekModel.PRO -> buildList {
            add(setStep(SeekCmd.SET_OPERATION_MODE, 0x00, 0x00))
            add(getStep(SeekCmd.GET_FIRMWARE_INFO, 4))
            add(getStep(SeekCmd.READ_CHIP_ID, 12))
            add(setStep(SeekCmd.SET_FACTORY_SETTINGS_FEATURES, 0x06, 0x00, 0x08, 0x00, 0x00, 0x00))
            add(getStep(SeekCmd.GET_FACTORY_SETTINGS, 12))
            add(setStep(SeekCmd.SET_FIRMWARE_INFO_FEATURES, 0x17, 0x00))
            add(getStep(SeekCmd.GET_FIRMWARE_INFO, 64))
            add(setStep(SeekCmd.SET_FACTORY_SETTINGS_FEATURES, 0x01, 0x00, 0x00, 0x06, 0x00, 0x00))
            add(getStep(SeekCmd.GET_FACTORY_SETTINGS, 2))
            add(setStep(SeekCmd.SET_FACTORY_SETTINGS_FEATURES, 0x01, 0x00, 0x01, 0x06, 0x00, 0x00))
            add(getStep(SeekCmd.GET_FACTORY_SETTINGS, 2))
            var addr = 0
            while (addr < 2560) {
                add(setStep(SeekCmd.SET_FACTORY_SETTINGS_FEATURES, 0x20, 0x00, addr and 0xFF, (addr ushr 8) and 0xFF, 0x00, 0x00))
                add(getStep(SeekCmd.GET_FACTORY_SETTINGS, 64))
                addr += 32
            }
            add(setStep(SeekCmd.SET_FIRMWARE_INFO_FEATURES, 0x15, 0x00))
            add(getStep(SeekCmd.GET_FIRMWARE_INFO, 64))
            add(setStep(SeekCmd.SET_IMAGE_PROCESSING_MODE, 0x08, 0x00))
            add(setStep(SeekCmd.SET_OPERATION_MODE, 0x01, 0x00))
        }
    }

    /** Decode little-endian unsigned 16-bit words from [rawBytes] into [outWords]. */
    fun decodeRawWords(rawBytes: ByteArray, outWords: IntArray, wordCount: Int = outWords.size) {
        for (i in 0 until wordCount) {
            val lo = rawBytes[i * 2].toInt() and 0xFF
            val hi = rawBytes[i * 2 + 1].toInt() and 0xFF
            outWords[i] = lo or (hi shl 8)
        }
    }

    /** Crop the active sensor ROI out of [rawWords] into row-major [outRoi] (width × height). */
    fun extractRoi(rawWords: IntArray, model: SeekModel, outRoi: IntArray) {
        val rw = model.rawWidth
        val w = model.width
        val h = model.height
        val x0 = model.roiX
        val y0 = model.roiY
        for (y in 0 until h) {
            val srcOff = (y + y0) * rw + x0
            val dstOff = y * w
            System.arraycopy(rawWords, srcOff, outRoi, dstOff, w)
        }
    }

    /** Format firmware info (4 bytes) as "a.b.c.d" and chip ID (12 bytes) as hex. */
    fun formatInfo(fwInfo: ByteArray?, chipId: ByteArray?): String {
        val parts = mutableListOf<String>()
        if (fwInfo != null && fwInfo.size >= 4) {
            parts += "fw %d.%d.%d.%d".format(
                fwInfo[0].toInt() and 0xFF,
                fwInfo[1].toInt() and 0xFF,
                fwInfo[2].toInt() and 0xFF,
                fwInfo[3].toInt() and 0xFF,
            )
        }
        if (chipId != null && chipId.isNotEmpty()) {
            parts += "id " + chipId.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        }
        return parts.joinToString(" · ")
    }
}

/**
 * Dead-pixel & patent-pixel mask plus ordered 4-neighbor interpolation list,
 * built from Seek's startup calibration frame (frame ID 4).
 */
class SeekDeadPixelFilter private constructor(
    val width: Int,
    val height: Int,
    val isDead: BooleanArray,
    val orderedIndices: IntArray,
) {
    val deadCount: Int get() = orderedIndices.size

    /** Replace dead pixels in [frame] in-place with the mean of their valid 4-neighbors. */
    fun applyInPlace(frame: IntArray) {
        if (orderedIndices.isEmpty()) return
        val w = width
        val h = height
        val marker = -1
        for (idx in orderedIndices) frame[idx] = marker
        for (idx in orderedIndices) {
            val x = idx % w
            val y = idx / w
            var sum = 0
            var count = 0
            if (x > 0) {
                val v = frame[idx - 1]
                if (v != marker) { sum += v; count++ }
            }
            if (x < w - 1) {
                val v = frame[idx + 1]
                if (v != marker) { sum += v; count++ }
            }
            if (y > 0) {
                val v = frame[idx - w]
                if (v != marker) { sum += v; count++ }
            }
            if (y < h - 1) {
                val v = frame[idx + w]
                if (v != marker) { sum += v; count++ }
            }
            frame[idx] = if (count > 0) sum / count else SeekProtocol.FFC_OFFSET
        }
    }

    companion object {
        private const val HIST_SIZE = 0x4000

        /**
         * Build a dead-pixel filter from a frame-4 ROI.
         * Marks patent pixels (0), saturated pixels (>= 0x3FFF), and severely low-response
         * pixels (< median / 4) as dead without falsely masking vignetted corners.
         */
        fun build(calRoi: IntArray, width: Int, height: Int): SeekDeadPixelFilter {
            val n = width * height
            val nonZero = IntArray(n)
            var nzCount = 0
            for (i in 0 until n) {
                val v = calRoi[i]
                if (v in 1 until (HIST_SIZE - 1)) {
                    nonZero[nzCount++] = v
                }
            }
            val median = if (nzCount > 0) {
                nonZero.sort(0, nzCount)
                nonZero[nzCount / 2]
            } else 0

            val lowThreshold = median / 4
            val isDead = BooleanArray(n) { i ->
                val v = calRoi[i]
                v <= 0 || v >= HIST_SIZE - 1 || v < lowThreshold
            }

            // Order dead pixels iteratively so each has at least one valid 4-neighbor.
            val resolved = BooleanArray(n) { !isDead[it] }
            val ordered = ArrayList<Int>(n / 10)
            var pass = 0
            val maxPasses = width + height
            while (pass < maxPasses) {
                var added = false
                var remaining = false
                for (y in 0 until height) {
                    val row = y * width
                    for (x in 0 until width) {
                        val idx = row + x
                        if (resolved[idx]) continue
                        val hasNeighbor =
                            (x > 0 && resolved[idx - 1]) ||
                            (x < width - 1 && resolved[idx + 1]) ||
                            (y > 0 && resolved[idx - width]) ||
                            (y < height - 1 && resolved[idx + width])
                        if (hasNeighbor) {
                            ordered.add(idx)
                            resolved[idx] = true
                            added = true
                        } else {
                            remaining = true
                        }
                    }
                }
                if (!remaining || !added) break
                pass++
            }
            // Fallback for any isolated dead pixels (e.g., synthetic all-zero frame)
            for (i in 0 until n) {
                if (!resolved[i]) ordered.add(i)
            }

            return SeekDeadPixelFilter(width, height, isDead, ordered.toIntArray())
        }
    }
}

/**
 * Stateful frame pipeline: flat-field subtraction, per-pixel gain normalization,
 * dead-pixel interpolation, and approximate raw-to-milli-Celsius conversion.
 */
class SeekFrameProcessor(val model: SeekModel) {
    private val n = model.width * model.height
    private val scratch = IntArray(n)
    private var ffcRoi: IntArray? = null
    private var gainMap: FloatArray? = null
    private var deadFilter: SeekDeadPixelFilter? = null

    @Volatile var ffcFrames: Long = 0L; private set
    @Volatile var thermalFrames: Long = 0L; private set
    @Volatile var skippedFrames: Long = 0L; private set
    @Volatile var deadPixelCount: Int = 0; private set
    val hasFfc: Boolean get() = ffcRoi != null
    val hasDeadPixelFilter: Boolean get() = deadFilter != null

    /** Clear calibration state and counters when starting a fresh streaming session. */
    fun reset() {
        ffcRoi = null
        gainMap = null
        deadFilter = null
        ffcFrames = 0L
        thermalFrames = 0L
        skippedFrames = 0L
        deadPixelCount = 0
    }

    /**
     * Feed one decoded raw frame ([rawWords], size [SeekModel.rawWords]).
     * Returns milli-Celsius [IntArray] (width × height) when a thermal frame (ID 3) is
     * ready and FFC has been captured, or null for calibration/skipped frames.
     */
    fun process(rawWords: IntArray, emissivity: Float = 1f, shutterTempC: Float = SeekProtocol.DEFAULT_SHUTTER_TEMP_C): IntArray? {
        if (rawWords.size < model.rawWords) return null
        val frameId = rawWords[model.frameIdIndex]

        return when (frameId) {
            SeekCmd.FRAME_GAIN -> {
                val roi = IntArray(n)
                SeekProtocol.extractRoi(rawWords, model, roi)
                val filter = SeekDeadPixelFilter.build(roi, model.width, model.height)
                deadFilter = filter
                deadPixelCount = filter.deadCount
                // Build per-pixel gain normalization map (median / pixel) from frame 4
                val valid = IntArray(n)
                var vc = 0
                for (i in 0 until n) if (!filter.isDead[i]) valid[vc++] = roi[i]
                if (vc > 0) {
                    valid.sort(0, vc)
                    val med = valid[vc / 2].toFloat()
                    gainMap = FloatArray(n) { i ->
                        if (filter.isDead[i] || roi[i] <= 0) 1.0f
                        else (med / roi[i]).coerceIn(0.5f, 2.0f)
                    }
                }
                null
            }

            SeekCmd.FRAME_FFC -> {
                val roi = ffcRoi ?: IntArray(n).also { ffcRoi = it }
                SeekProtocol.extractRoi(rawWords, model, roi)
                ffcFrames++
                null
            }

            SeekCmd.FRAME_THERMAL -> {
                val ffc = ffcRoi ?: run { skippedFrames++; return null }
                SeekProtocol.extractRoi(rawWords, model, scratch)
                val gain = gainMap
                for (i in 0 until n) {
                    val diff = (scratch[i] - ffc[i]).toFloat()
                    val scaled = if (gain != null) (diff * gain[i]).roundToInt() else diff.roundToInt()
                    scratch[i] = (scaled + SeekProtocol.FFC_OFFSET).coerceIn(0, 0xFFFF)
                }
                deadFilter?.applyInPlace(scratch)
                val out = IntArray(n)
                val invScale = 1000.0f / (model.countsPerC * emissivity.coerceIn(0.1f, 1.0f))
                val baseMc = shutterTempC * 1000.0f
                for (i in 0 until n) {
                    val mc = (baseMc + (scratch[i] - SeekProtocol.FFC_OFFSET) * invScale).roundToInt()
                    out[i] = mc.coerceIn(SeekProtocol.MIN_TEMP_MC, SeekProtocol.MAX_TEMP_MC)
                }
                thermalFrames++
                out
            }

            else -> {
                skippedFrames++
                null
            }
        }
    }
}
