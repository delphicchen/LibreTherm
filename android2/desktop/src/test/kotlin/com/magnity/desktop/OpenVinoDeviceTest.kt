package com.magnity.desktop

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which of OpenVINO's devices Thermal SR may use. */
class OpenVinoDeviceTest {
    @Test fun onlyIntelDevices() {
        assertTrue(OpenVino.intel("GPU", "Intel(R) UHD Graphics 620 (iGPU)"))
        assertTrue(OpenVino.intel("GPU.1", "Intel(R) Arc(TM) A770 Graphics (dGPU)"))
        assertTrue(OpenVino.intel("NPU", "NPU"))
        assertFalse(OpenVino.intel("GPU", "gfx1150 (iGPU)"))      // Radeon 890M
    }
}
