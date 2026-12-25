package com.magnity.desktop

import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * CUDA for Thermal SR on Linux ([WinMl]'s engine there): ONNX Runtime with NVIDIA's libraries,
 * far too big for the package (1.2 GB to download, 1.7 GB on disk), so fetched from PyPI when
 * the user asks — the makers' own wheels, checked by SHA-256, only the libraries our models use —
 * into ~/.cache/LibreTherm/cuda.
 */
object Cuda {
    /** CUDA 13's oldest driver. */
    private const val DRIVER = 580
    private const val DISK = 3_500_000_000L          // the unpacked files and the largest wheel, with room

    private class Wheel(val url: String, val sha: String, val bytes: Long, val files: List<String>)
    private const val PYPI = "https://files.pythonhosted.org/packages"
    private val WHEELS = listOf(
        Wheel("$PYPI/a9/b6/759cc7838e5640d30e365e3b8466987172526faabf1779f0bf776f566b1e/onnxruntime_gpu-1.32.0-cp313-cp313-manylinux_2_28_x86_64.whl",
              "d3cec70e7a7dcfb085e0e6458210211541a33ffbf89c6a6e4e3d6adf7262cd6d", 251_000_000,
              listOf("libonnxruntime.so.1.32.0", "libonnxruntime_providers_shared.so", "libonnxruntime_providers_cuda.so")),
        Wheel("$PYPI/88/50/3e587a53bc63b696945a9d40b61c30d4bf96d811883fd84f0b745a3981ce/nvidia_cuda_runtime-13.5.76-py3-none-manylinux2014_x86_64.manylinux_2_17_x86_64.whl",
              "9b23c3a1cfd00e47ab730c5f74c5ae75521feb803bf4e65b7870e8b6bbff5f13", 2_000_000, listOf("libcudart.so.13")),
        Wheel("$PYPI/04/00/2e4c5fea10635a4c722f5d6e6b854ab6846ece521c0f78c6fe873a84e937/nvidia_cublas-13.11.0.59-py3-none-manylinux1_x86_64.manylinux_2_5_x86_64.whl",
              "f174229685d908a1c98313d1ac6c9acb7e5072d6c8c3830c237deb8ea3789ad8", 401_000_000, listOf("libcublas.so.13", "libcublasLt.so.13")),
        Wheel("$PYPI/ba/87/2019ee052c035e2e7d41bfd2c9eee424972b547113d6f2583d5ffb52dd95/nvidia_curand-10.4.5.76-py3-none-manylinux_2_27_x86_64.whl",
              "7a1dc0a6779b2a2f16822b420f36b2c6b1e67efb9f498af913cd21a8acfda16b", 77_000_000, listOf("libcurand.so.10")),
        Wheel("$PYPI/b7/93/026d80a7faa58a6df3e2fbefb68f8951362d62d91ef9a7f2cea3d586612f/nvidia_cudnn_cu13-9.29.0.40-py3-none-manylinux_2_27_x86_64.whl",
              "281e8733cf5fa4b43c062d39b4286a053567ac21f786de87a7c1794bd5e92c82", 498_000_000,
              listOf("libcudnn.so.9", "libcudnn_cnn.so.9", "libcudnn_ops.so.9", "libcudnn_graph.so.9", "libcudnn_heuristic.so.9",
                     "libcudnn_engines_precompiled.so.9", "libcudnn_engines_runtime_compiled.so.9", "libcudnn_engines_tensor_ir.so.9")),
    )
    const val VERSION = "1.32.0-cu13"

    val dir: File get() = File(NativeFiles.cacheHome, "LibreTherm/cuda/$VERSION")
    val runtime: File get() = File(dir, "libonnxruntime.so.1.32.0")
    private val done: File get() = File(dir, "complete")
    fun installed() = done.isFile

    /** Linux with NVIDIA's own driver, new enough. */
    val possible: Boolean by lazy {
        NativeFiles.osDir == "linux-x64" && runCatching {
            Regex("""\s(\d{3,})\.\d+""").find(File("/proc/driver/nvidia/version").readLines().first())!!.groupValues[1].toInt() >= DRIVER
        }.getOrDefault(false)
    }

    /** Downloads and unpacks what is missing; [progress]: MB so far, of. Throws when it can't. */
    fun install(progress: (Int, Int) -> Unit) {
        if (installed()) return
        dir.mkdirs()
        check(dir.usableSpace > DISK) { "needs %.1f GB free in $dir".format(DISK / 1e9) }
        val all = WHEELS.sumOf { it.bytes }
        var before = 0L
        for (w in WHEELS) {
            if (w.files.any { !File(dir, it).isFile }) {
                val part = File(dir, "download.part")
                try {
                    fetch(w, part) { progress(((before + it) / 1_000_000).toInt(), (all / 1_000_000).toInt()) }
                    unpack(w, part)
                } finally { part.delete() }
            }
            before += w.bytes
        }
        done.writeText(VERSION)
    }

    private fun fetch(w: Wheel, to: File, progress: (Long) -> Unit) {
        val sha = MessageDigest.getInstance("SHA-256")
        val c = URI(w.url).toURL().openConnection().apply {
            connectTimeout = 20_000; readTimeout = 60_000
            setRequestProperty("User-Agent", "LibreTherm")
        }
        var n = 0L; var told = 0L
        c.getInputStream().use { inp -> to.outputStream().use { out ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val k = inp.read(buf); if (k < 0) break
                out.write(buf, 0, k); sha.update(buf, 0, k); n += k
                if (n - told > 5_000_000) { told = n; progress(n) }
            }
        } }
        check(sha.digest().joinToString("") { "%02x".format(it) } == w.sha) { "a download arrived damaged; try again" }
    }

    /** The wheel's libraries wanted and its licence, flat into [dir]: they find each other there. */
    private fun unpack(w: Wheel, from: File) = ZipFile(from).use { z ->
        val byName = z.entries().asSequence().filter { !it.isDirectory }.toList()
        fun out(e: java.util.zip.ZipEntry, name: String) {
            val tmp = File(dir, "$name.tmp")
            z.getInputStream(e).use { i -> tmp.outputStream().use { i.copyTo(it, 1 shl 16) } }
            check(tmp.renameTo(File(dir, name))) { "cannot write $name" }
        }
        byName.firstOrNull { ".dist-info/" in it.name && it.name.substringAfterLast('/').startsWith("LICENSE") }
            ?.let { out(it, "LICENSE-" + w.url.substringAfterLast('/').substringBefore('-') + ".txt") }
        for (f in w.files) out(byName.firstOrNull { it.name.substringAfterLast('/') == f } ?: error("no $f in its package"), f)
    }
}
