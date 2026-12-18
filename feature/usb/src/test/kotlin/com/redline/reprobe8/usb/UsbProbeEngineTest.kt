package com.redline.reprobe8.usb

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbProbeEngineTest {

    @Test
    fun `requires ACCESS_HID on API 37 and above when permission is not granted`() {
        assertFalse(hidPermissionRequired(sdkInt = 36, permissionGranted = false))
        assertTrue(hidPermissionRequired(sdkInt = 37, permissionGranted = false))
        assertFalse(hidPermissionRequired(sdkInt = 37, permissionGranted = true))
    }
}
