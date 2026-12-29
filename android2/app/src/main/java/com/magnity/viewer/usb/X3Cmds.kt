package com.magnity.viewer.usb

import com.energy.ac020library.IrcmdEngine

/** AC020 commands the SDK's Java side leaves out (cpp/x3_cmds.cpp), for [X3Source]. */
internal object X3Cmds {
    private val loaded = runCatching { System.loadLibrary("magviewer_ncnn") }.isSuccess
    private val handleField = runCatching {
        IrcmdEngine::class.java.getDeclaredField("mIrcmdHandleNativePtr").apply { isAccessible = true }
    }.getOrNull()

    const val HOT_COLD = 0
    const val POINT = 1
    const val OUTPUT_GET = 2
    const val OUTPUT_SET = 3
    const val SOURCE_GET = 4
    const val SOURCE_SET = 5

    /** 0 = done, else the library's error; [out] takes up to 6 answers. */
    fun call(c: IrcmdEngine, op: Int, out: FloatArray, a: Int = 0, b: Int = 0, d: Int = 0): Int {
        val h = if (loaded) handleField?.getLong(c) ?: 0L else 0L
        return if (h == 0L) -9999 else run(h, op, intArrayOf(a, b, d, 0), out)
    }

    private external fun run(handle: Long, op: Int, args: IntArray, out: FloatArray): Int
}
