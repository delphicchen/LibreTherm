package com.magnity.desktop

/** SR's devices as the side panel offers them: by kind of processor, then by name. */
internal object SrDevices {
    const val AUTO = "auto"
    const val CPU = "CPU"
    const val GPU = "GPU"
    const val NPU = "NPU"

    private fun kind(g: ThermalSr.Gpu) = when (g.kind) {
        "npu" -> NPU
        "discrete", "integrated", "gpu", "virtual" -> GPU
        else -> CPU                      // a software driver, the tests' engine
    }

    /** The kinds to choose from; [CPU] always. */
    fun kinds(gpus: List<ThermalSr.Gpu>) = listOf(AUTO, CPU) + listOf(GPU, NPU).filter { k -> gpus.any { kind(it) == k } }

    /** The kind of the device chosen; one that is gone runs as Automatic. */
    fun kindOf(gpus: List<ThermalSr.Gpu>, device: Int) = when (device) {
        ThermalSr.AUTO -> AUTO
        ThermalSr.CPU -> CPU
        else -> gpus.firstOrNull { it.index == device }?.let(::kind) ?: AUTO
    }

    /** The devices of a [kind], by index. */
    fun of(gpus: List<ThermalSr.Gpu>, kind: String): List<Int> =
        (if (kind == CPU) listOf(ThermalSr.CPU) else emptyList()) + gpus.filter { kind != AUTO && kind(it) == kind }.map { it.index }

    /** The one to start with: the maker's engine where it is [ready], a graphics card, else the first
     *  (OpenVINO's come before Vulkan's). */
    fun best(gpus: List<ThermalSr.Gpu>, kind: String, ready: (Int) -> Boolean): Int {
        if (kind == AUTO) return ThermalSr.AUTO
        val l = of(gpus, kind)
        if (kind == CPU) return ThermalSr.CPU
        return l.firstOrNull { it >= WinMl.FIRST && ready(it) }
            ?: l.firstOrNull { i -> gpus.any { it.index == i && it.kind == "discrete" } }
            ?: l.firstOrNull { it < WinMl.FIRST } ?: l.firstOrNull() ?: ThermalSr.AUTO
    }

    /** NVIDIA RTX 30 and later by name: what TensorRT's engine is for. */
    fun rtx(name: String) = "RTX" in name && !Regex("""RTX 20\d\d|Quadro RTX|TITAN RTX""").containsMatchIn(name)
}
