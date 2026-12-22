package com.magnity.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The APK's own models, read as ThermalSr reads them: frames, channels and input kind. */
class ThermalSrParamTest {
    private fun param(p: String) = File("../app/src/main/assets/$p.param").readText()

    @Test fun v8cTakesThreeAlignedFramesAndTheDenoisedOne() {
        for (p in listOf("model/thermal_160x120_fp16", "model/thermal_256x192_fp16")) {
            val t = param(p)
            assertEquals("aligned_iir", ThermalSr.paramInput(t))
            assertEquals(8, ThermalSr.paramChannels(t))      // IIR + 3 frames + 2 × (dx, dy)
            assertEquals(3, ThermalSr.paramFrames(t))
        }
    }

    @Test fun v6TakesThreeFrames() {
        for (p in listOf("model-medium/thermal_160x120_fp16", "model-lite/thermal_160x120_fp16")) {
            assertEquals("frames", ThermalSr.paramInput(param(p)))
            assertEquals(3, ThermalSr.paramFrames(param(p)))
        }
    }

    @Test fun oldModelNamesAreMapped() {
        assertEquals(listOf("v8", "v8t", "v6m", "auto"), listOf("v7", "v6", "v6m", "auto").map(ThermalSr::currentName))
    }
}
