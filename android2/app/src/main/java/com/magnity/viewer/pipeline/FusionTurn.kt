package com.magnity.viewer.pipeline

/** The mounting rotation: from an upright pixel to its place in the raw sensor frame. */
internal object FusionTurn {
    /** Row part of the raw sensor index of upright (ux, uy); see [colPart]. */
    internal fun rowPart(uy: Int, rotation: Int, lw: Int, lh: Int) = when (rotation) {
        90 -> uy
        180 -> (lh - 1 - uy) * lw
        270 -> lw - 1 - uy
        else -> uy * lw
    }

    /** Column part: rowPart(uy) + colPart(ux) is the raw index for every rotation. */
    internal fun colPart(ux: Int, rotation: Int, lw: Int, lh: Int) = when (rotation) {
        90 -> (lh - 1 - ux) * lw
        180 -> lw - 1 - ux
        270 -> ux * lw
        else -> ux
    }
}
