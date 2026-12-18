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
    fun `active configuration detection prefers queried configuration id over index fallback`() {
        assertTrue(
            isTargetConfigurationActive(
                targetConfigurationId = 2,
                targetConfigurationIndex = 0,
                activeConfigurationId = 2,
            ),
        )
        assertFalse(
            isTargetConfigurationActive(
                targetConfigurationId = 1,
                targetConfigurationIndex = 0,
                activeConfigurationId = 2,
            ),
        )
        assertTrue(
            isTargetConfigurationActive(
                targetConfigurationId = 3,
                targetConfigurationIndex = 0,
                activeConfigurationId = null,
            ),
        )
        assertFalse(
            isTargetConfigurationActive(
                targetConfigurationId = 2,
                targetConfigurationIndex = 1,
                activeConfigurationId = null,
            ),
        )
    }

    @Test
    fun `queued request lifecycle requires cancel until matching completion`() {
        val lifecycle = QueuedRequestLifecycle()
        assertFalse(lifecycle.requiresCancel())
        lifecycle.onQueued()
        assertTrue(lifecycle.requiresCancel())
        lifecycle.onCompleted(matches = false)
        assertTrue(lifecycle.requiresCancel())
        lifecycle.onCompleted(matches = true)
        assertFalse(lifecycle.requiresCancel())

        lifecycle.onQueued()
        assertTrue(lifecycle.requiresCancel())
        lifecycle.onCompleted(matches = true)
        assertFalse(lifecycle.requiresCancel())
    }

    @Test
    fun `raw HID permission gate applies only to HID interfaces on API 37 plus`() {
        assertTrue(
            hidRawTransferDenied(
                sdkInt = 37,
                permissionGranted = false,
                interfaceClass = 0x03,
            ),
        )
        assertFalse(
            hidRawTransferDenied(
                sdkInt = 37,
                permissionGranted = true,
                interfaceClass = 0x03,
            ),
        )
        assertFalse(
            hidRawTransferDenied(
                sdkInt = 37,
                permissionGranted = false,
                interfaceClass = 0xFF,
            ),
        )
        assertFalse(
            hidRawTransferDenied(
                sdkInt = 36,
                permissionGranted = false,
                interfaceClass = 0x03,
            ),
        )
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
