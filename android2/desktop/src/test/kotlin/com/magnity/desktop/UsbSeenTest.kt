package com.magnity.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UsbSeenTest {
    /** A device descriptor of [cls], a configuration, and one interface per class of [itfs]. */
    private fun desc(cls: Int, vararg itfs: Int): ByteArray {
        val d = ByteArray(18).also { it[0] = 18; it[1] = 1; it[4] = cls.toByte() }
        val c = ByteArray(9).also { it[0] = 9; it[1] = 2 }
        return itfs.fold(d + c) { all, k -> all + ByteArray(9).also { it[0] = 9; it[1] = 4; it[5] = k.toByte() } }
    }

    @Test fun hubsAreLeftOutAndClassesNamed() {
        assertTrue(UsbSeen.isHub(desc(9, 9)))
        assertFalse(UsbSeen.isHub(desc(0xEF, 0x0E)))
        assertFalse(UsbSeen.isHub(ByteArray(0)))
        assertEquals(S.usbCamera, UsbSeen.kind(desc(0xEF, 0x0E, 0x0E, 0x01)))   // a webcam with a microphone
        assertEquals(S.usbInput, UsbSeen.kind(desc(0, 3, 3)))
        assertNull(UsbSeen.kind(desc(0, 0xFF)))
        assertNull(UsbSeen.kind(byteArrayOf(0, 0, 0)))                          // a broken length must not loop
    }

    @Test fun aWebcamAloneGetsTheCableAdvice() {
        val h = UsbSeen.hint(listOf(UsbSeen.Item(0x13D3, 0x56A2, "USB2.0 HD UVC WebCam", S.usbCamera)), null)
        assertTrue(S.noThermal in h && S.checkCable in h)
        assertTrue("13D3:56A2 USB2.0 HD UVC WebCam" in h)
    }

    @Test fun aKnownCameraIsNamedInstead() {
        val h = UsbSeen.hint(listOf(UsbSeen.Item(0x2BDF, 0x0102, null, S.usbCamera)), null)
        assertTrue("HIK 256×192 (2BDF:0102)" in h)
        assertFalse(S.checkCable in h)
        assertEquals("InfiRay / Thermal Master", UsbSeen.Item(0x3474, 0x9999, null, null).thermal)
    }

    @Test fun unreadableUsbSaysWhyAndClaimsNothingElse() {
        assertEquals(S.usbUnreadable("libusb_init: LIBUSB_ERROR_OTHER"), UsbSeen.hint(emptyList(), "libusb_init: LIBUSB_ERROR_OTHER"))
        assertTrue(S.usbNothing in UsbSeen.hint(emptyList(), null))
    }

    @Test fun theVersionIsInTheBuild() = assertNotEquals("?", AppInfo.version)
}
