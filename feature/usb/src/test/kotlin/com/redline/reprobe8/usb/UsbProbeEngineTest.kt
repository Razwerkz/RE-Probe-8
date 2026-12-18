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

    @Test
    fun `configuration selection is attempted only for multi-configuration devices`() {
        assertFalse(shouldAttemptConfigurationSelection(configurationCount = 0))
        assertFalse(shouldAttemptConfigurationSelection(configurationCount = 1))
        assertTrue(shouldAttemptConfigurationSelection(configurationCount = 2))
    }

    @Test
    fun `failed configuration selection is non fatal only for the default configuration`() {
        assertFalse(
            configurationSelectionIsFatal(
                attempted = false,
                selected = false,
                isDefaultConfiguration = false,
            ),
        )
        assertFalse(
            configurationSelectionIsFatal(
                attempted = true,
                selected = true,
                isDefaultConfiguration = false,
            ),
        )
        assertFalse(
            configurationSelectionIsFatal(
                attempted = true,
                selected = false,
                isDefaultConfiguration = true,
            ),
        )
        assertTrue(
            configurationSelectionIsFatal(
                attempted = true,
                selected = false,
                isDefaultConfiguration = false,
            ),
        )
    }

    @Test
    fun `setInterface failure is only fatal for nonzero alternate settings`() {
        assertFalse(alternateSettingSelectionIsFatal(alternateSetting = 0, selected = false))
        assertFalse(alternateSettingSelectionIsFatal(alternateSetting = 0, selected = true))
        assertTrue(alternateSettingSelectionIsFatal(alternateSetting = 1, selected = false))
        assertFalse(alternateSettingSelectionIsFatal(alternateSetting = 1, selected = true))
    }

    @Test
    fun `vendor uart timeout message mentions vendor specific initialization`() {
        val standard = cdcTimeoutMessage(timeoutMs = 2_000, vendorBridge = false)
        assertTrue(standard.contains("2000ms"))
        assertFalse(standard.contains("vendor-specific", ignoreCase = true))

        val vendor = cdcTimeoutMessage(timeoutMs = 2_000, vendorBridge = true)
        assertTrue(vendor.contains("2000ms"))
        assertTrue(vendor.contains("vendor-specific", ignoreCase = true))
        assertTrue(vendor.contains("CH340") && vendor.contains("CP210x"))
    }
}
