package com.magnity.viewer.usb

import android.hardware.usb.UsbDevice

/** Which [ThermalSource] serves an attached USB device. */
object ThermalSources {
    /** VID/PID pairs a Tiny2C has streamed from on this phone (the viewer persists them);
     *  treated like the built-in ids from then on. */
    @Volatile var learned: Set<Pair<Int, Int>> = emptySet()

    /** A camera the viewer connects to without asking first (known VID/PID). */
    fun isKnown(device: UsbDevice): Boolean =
        MagDeviceWrapper.isMagnity(device) || Hik4117Source.isKnown(device) ||
            ThermalMasterSource.isKnown(device) || X3Source.isKnown(device) || SeekSource.isKnown(device) ||
            MobirSource.isKnown(device) || Tiny1Source.isKnown(device) || Tiny2cSource.isKnown(device) || (device.vendorId to device.productId) in learned

    /** [isKnown], or a UVC device that may be a Tiny2C under another id — Android's USB
     *  permission dialog is the user's say before it is opened. */
    fun isCandidate(device: UsbDevice): Boolean = isKnown(device) || Tiny2cSource.isUvc(device)

    /** "0A0A:2602" — what the viewer shows and what a device filter needs. */
    fun idText(device: UsbDevice): String = "%04X:%04X".format(device.vendorId, device.productId)

    /** What the viewer takes [device] for, for the device list; null = not a camera. */
    fun label(device: UsbDevice): String? = when {
        MagDeviceWrapper.isMagnity(device) -> "MAG160"
        Hik4117Source.is0102(device) -> "HIK 256×192"
        Hik4117Source.isKnown(device) -> "HIK 4117"
        MobirSource.isKnown(device) -> "MobIR"
        Tiny1Source.isTiny1b(device) -> "Tiny1B"
        Tiny1Source.isKnown(device) -> "Tiny1C"
        ThermalMasterSource.isKnown(device) ->
            if (ThermalMasterSource.isP1(device)) "Thermal Master P1" else "Thermal Master P3"
        X3Source.isKnown(device) -> "Thermal Master X3"
        SeekSource.isKnown(device) -> SeekSource.modelOf(device)?.displayName ?: "Seek Compact"
        isKnown(device) -> "Tiny2C"
        Tiny2cSource.isUvc(device) -> "UVC"
        else -> null
    }

    /** The source for [device], reusing [current] when it is already the right kind. */
    fun forDevice(device: UsbDevice, current: ThermalSource?): ThermalSource = when {
        MagDeviceWrapper.isMagnity(device) -> current as? MagDeviceWrapper ?: MagDeviceWrapper()
        Hik4117Source.isKnown(device) ->
            (current as? Hik4117Source)?.takeIf { it.device == device } ?: Hik4117Source(device)
        MobirSource.isKnown(device) ->
            (current as? MobirSource)?.takeIf { it.device == device } ?: MobirSource(device)
        Tiny1Source.isKnown(device) ->
            (current as? Tiny1Source)?.takeIf { it.device == device } ?: Tiny1Source(device)
        ThermalMasterSource.isKnown(device) ->
            (current as? ThermalMasterSource)?.takeIf { it.device == device } ?: ThermalMasterSource(device)
        X3Source.isKnown(device) ->
            (current as? X3Source)?.takeIf { it.device == device } ?: X3Source(device)
        SeekSource.isKnown(device) ->
            (current as? SeekSource)?.takeIf { it.device == device } ?: SeekSource(device)
        else -> (current as? Tiny2cSource)?.takeIf { it.device == device } ?: Tiny2cSource(device)
    }
}
