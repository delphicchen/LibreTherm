package com.magnity.viewer.usb

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SeekProtocolTest {

    @Test
    fun frameRequestPayloadMatchesRawWordCount() {
        // Compact: 208 * 156 = 32448 = 0x00007EC0 → little-endian C0 7E 00 00
        assertContentEquals(
            byteArrayOf(0xC0.toByte(), 0x7E, 0x00, 0x00),
            SeekProtocol.frameRequestPayload(SeekModel.COMPACT.rawWords),
        )
        // Pro: 342 * 260 = 88920 = 0x00015B58 → little-endian 58 5B 01 00
        assertContentEquals(
            byteArrayOf(0x58, 0x5B, 0x01, 0x00),
            SeekProtocol.frameRequestPayload(SeekModel.PRO.rawWords),
        )
    }

    @Test
    fun decodeRawWordsLittleEndian() {
        val raw = byteArrayOf(0x34, 0x12, 0xFF.toByte(), 0x00, 0x00, 0x40)
        val out = IntArray(3)
        SeekProtocol.decodeRawWords(raw, out)
        assertContentEquals(intArrayOf(0x1234, 0x00FF, 0x4000), out)
    }

    @Test
    fun deadPixelFilterInterpolatesZerosAndOutliers() {
        val w = 5
        val h = 5
        val cal = IntArray(w * h) { 8000 }
        // Inject a patent/dead pixel (0) at center (2, 2) and an adjacent dead pixel (2, 3)
        cal[2 * w + 2] = 0
        cal[3 * w + 2] = 100
        val filter = SeekDeadPixelFilter.build(cal, w, h)
        assertEquals(2, filter.deadCount)
        assertTrue(filter.isDead[2 * w + 2])
        assertTrue(filter.isDead[3 * w + 2])
        assertFalse(filter.isDead[0])

        val frame = IntArray(w * h) { 16400 }
        frame[2 * w + 2] = 0
        frame[3 * w + 2] = 0
        filter.applyInPlace(frame)
        assertEquals(16400, frame[2 * w + 2])
        assertEquals(16400, frame[3 * w + 2])
    }

    @Test
    fun processorAppliesFfcDeadPixelMaskAndNonUniformGain() {
        val model = SeekModel.COMPACT
        val proc = SeekFrameProcessor(model)

        // Frame 4 (gain/calibration): median 8000, dead pixel at ROI (10, 10),
        // and a half-responsivity pixel (4000 → gain = 8000/4000 = 2.0) at ROI (5, 5).
        val gainFrame = IntArray(model.rawWords) { 8000 }
        gainFrame[model.frameIdIndex] = SeekCmd.FRAME_GAIN
        gainFrame[(10 + model.roiY) * model.rawWidth + (10 + model.roiX)] = 0
        gainFrame[(5 + model.roiY) * model.rawWidth + (5 + model.roiX)] = 4000
        assertNull(proc.process(gainFrame))
        assertTrue(proc.hasDeadPixelFilter)
        assertEquals(1, proc.deadPixelCount)

        // Thermal frame before any FFC is skipped
        val preThermal = IntArray(model.rawWords) { 5000 }
        preThermal[model.frameIdIndex] = SeekCmd.FRAME_THERMAL
        assertNull(proc.process(preThermal))
        assertEquals(1L, proc.skippedFrames)

        // Frame 1 (FFC shutter)
        val ffcFrame = IntArray(model.rawWords) { 5000 }
        ffcFrame[model.frameIdIndex] = SeekCmd.FRAME_FFC
        assertNull(proc.process(ffcFrame))
        assertTrue(proc.hasFfc)
        assertEquals(1L, proc.ffcFrames)

        // Frame 3 (Thermal): +375 counts above shutter on normal pixels → +10.0 °C above 25.0 °C = 35.0 °C;
        // half-responsivity pixel at (5, 5) sees +188 counts, which gain=2.0 boosts to +376 → ~35.03 °C.
        val thermal = IntArray(model.rawWords) { 5375 }
        thermal[model.frameIdIndex] = SeekCmd.FRAME_THERMAL
        thermal[(10 + model.roiY) * model.rawWidth + (10 + model.roiX)] = 0
        thermal[(5 + model.roiY) * model.rawWidth + (5 + model.roiX)] = 5188
        val temps = proc.process(thermal, emissivity = 1.0f, shutterTempC = 25.0f)
        assertNotNull(temps)
        assertEquals(model.width * model.height, temps.size)
        assertEquals(35_000, temps[0])
        assertEquals(35_000, temps[10 * model.width + 10])
        assertEquals(35_027, temps[5 * model.width + 5])
        assertEquals(1L, proc.thermalFrames)

        // Second FFC updates the baseline (shutter drifted up to 5375 → same raw now reads 25.0 °C)
        val ffc2 = IntArray(model.rawWords) { 5375 }
        ffc2[model.frameIdIndex] = SeekCmd.FRAME_FFC
        assertNull(proc.process(ffc2))
        assertEquals(2L, proc.ffcFrames)
        val temps2 = proc.process(thermal, emissivity = 1.0f, shutterTempC = 25.0f)
        assertNotNull(temps2)
        assertEquals(25_000, temps2[0])

        // Reset clears FFC, dead-pixel filter, and counters
        proc.reset()
        assertFalse(proc.hasFfc)
        assertFalse(proc.hasDeadPixelFilter)
        assertEquals(0L, proc.ffcFrames)
        assertEquals(0L, proc.thermalFrames)
        assertEquals(0, proc.deadPixelCount)
        assertNull(proc.process(thermal))
    }

    @Test
    fun proModelUsesProRoiAndHeaderOffsets() {
        val model = SeekModel.PRO
        val proc = SeekFrameProcessor(model)

        val gainFrame = IntArray(model.rawWords) { 9000 }
        gainFrame[model.frameIdIndex] = SeekCmd.FRAME_GAIN
        assertNull(proc.process(gainFrame))

        val ffcFrame = IntArray(model.rawWords) { 4000 }
        ffcFrame[model.frameIdIndex] = SeekCmd.FRAME_FFC
        assertNull(proc.process(ffcFrame))

        val thermal = IntArray(model.rawWords) { 4000 }
        thermal[model.frameIdIndex] = SeekCmd.FRAME_THERMAL
        // Put +400 counts (+10 °C at 40 counts/°C) at PRO ROI origin (roiX=1, roiY=4)
        thermal[model.roiY * model.rawWidth + model.roiX] = 4400
        val temps = proc.process(thermal, emissivity = 1.0f, shutterTempC = 30.0f)
        assertNotNull(temps)
        assertEquals(320 * 240, temps.size)
        assertEquals(40_000, temps[0])
        assertEquals(30_000, temps[1])
    }
}
