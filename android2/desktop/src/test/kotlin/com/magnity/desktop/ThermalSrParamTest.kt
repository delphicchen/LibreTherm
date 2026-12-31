package com.magnity.desktop

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** The app's own models, read as ThermalSr reads them: frames, channels and input kind. */
class ThermalSrParamTest {
    private fun param(p: String) = File("$p.param").readText()

    @Test fun everyModelIsTheSameKind() {
        for (name in ThermalSr.MODELS.values) {
            val t = param("models/v9/$name")
            assertEquals("aligned_iir_state", ThermalSr.paramInput(t), name)
            assertEquals(25, ThermalSr.paramChannels(t))     // denoised + 3 frames + 2 × (dx, dy) + the average's 17
            assertEquals(3, ThermalSr.paramFrames(t))
        }
    }

    @Test fun olderKindsAreStillRead() {
        val v8c = param("models/v8c/thermal_256x192_fp16")
        assertEquals("aligned_iir", ThermalSr.paramInput(v8c)); assertEquals(3, ThermalSr.paramFrames(v8c))
    }

    @Test fun oldModelNamesAreMapped() {
        assertEquals(listOf("full", "light", "full", "light", "medium", "lite", "auto"),
                     listOf("v7", "v6", "v8", "v8t", "v6m", "v6l", "auto").map(ThermalSr::currentName))
    }
}
