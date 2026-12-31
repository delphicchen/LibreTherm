package com.magnity.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SrDevicesTest {
    private val nuc = listOf(ThermalSr.Gpu(OpenVino.FIRST, "Iris Plus 655 · OpenVINO", "integrated"),
                             ThermalSr.Gpu(0, "Iris Plus 655", "integrated"), ThermalSr.Gpu(1, "NVIDIA RTX A1000", "discrete"),
                             ThermalSr.Gpu(WinMl.FIRST + 2, "NVIDIA · CUDA", "gpu"))

    @Test fun kinds() {
        assertEquals(listOf("auto", "CPU"), SrDevices.kinds(emptyList()))
        assertEquals(listOf("auto", "CPU", "GPU"), SrDevices.kinds(nuc))
        assertEquals("GPU", SrDevices.kindOf(nuc, 1))
        assertEquals("auto", SrDevices.kindOf(nuc, 77))
        assertEquals(4, SrDevices.of(nuc, "GPU").size)
        assertEquals("NPU", SrDevices.kinds(nuc + ThermalSr.Gpu(WinMl.FIRST, "AMD", "npu")).last())
    }

    @Test fun best() {
        assertEquals(WinMl.FIRST + 2, SrDevices.best(nuc, "GPU") { true })
        assertEquals(1, SrDevices.best(nuc, "GPU") { false })
        assertEquals(OpenVino.FIRST, SrDevices.best(nuc.take(2), "GPU") { false })
        assertEquals(ThermalSr.CPU, SrDevices.best(nuc, "CPU") { true })
        assertEquals(ThermalSr.AUTO, SrDevices.best(nuc, "auto") { true })
    }

    @Test fun rtx() {
        for (n in listOf("NVIDIA GeForce RTX 3060", "NVIDIA RTX A1000", "NVIDIA GeForce RTX 5090")) assert(SrDevices.rtx(n)) { n }
        for (n in listOf("NVIDIA GeForce RTX 2070", "Quadro RTX 4000", "NVIDIA GeForce GTX 1660", "AMD Radeon 890M")) assert(!SrDevices.rtx(n)) { n }
    }

    /** 30 ms for a frame: that much for 160×120, a fraction of it for the bigger cameras. */
    @Test fun budgetFollowsThePictureSize() {
        assertEquals(30f, Renderer.per160(30f, 160, 120))
        assertEquals(30f, Renderer.per160(30f, 120, 160))
        assertEquals(30f / 2.56f, Renderer.per160(30f, 256, 192), 0.01f)
        assertEquals(30f / 5.76f, Renderer.per160(30f, 384, 288), 0.01f)
    }

    @Test fun note() {
        val s = srState("SR full · NVIDIA · CUDA · 10.8 ms")!!
        assertEquals("full", s.model); assertEquals("NVIDIA · CUDA", s.device); assertEquals(10.8f, s.ms)
        assertNull(srState("no Vulkan"))
    }
}
