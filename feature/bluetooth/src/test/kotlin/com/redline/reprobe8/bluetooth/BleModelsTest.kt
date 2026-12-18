package com.redline.reprobe8.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleModelsTest {

    @Test
    fun `scan throttle allows four starts per thirty seconds`() {
        val throttle = BleScanThrottle(maxStarts = 4, windowMs = 30_000L)
        assertTrue(throttle.tryAcquire(1_000L))
        assertTrue(throttle.tryAcquire(2_000L))
        assertTrue(throttle.tryAcquire(3_000L))
        assertTrue(throttle.tryAcquire(4_000L))
        assertFalse(throttle.tryAcquire(5_000L))
        assertTrue(throttle.retryAfterMs(5_000L) > 0L)
        assertEquals(0, throttle.remainingStarts(5_000L))
    }

    @Test
    fun `scan throttle resets as the window slides`() {
        val throttle = BleScanThrottle(maxStarts = 4, windowMs = 30_000L)
        assertTrue(throttle.tryAcquire(0L))
        assertTrue(throttle.tryAcquire(1_000L))
        assertTrue(throttle.tryAcquire(2_000L))
        assertTrue(throttle.tryAcquire(3_000L))
        assertFalse(throttle.tryAcquire(29_999L))
        assertTrue(throttle.tryAcquire(30_000L))
        assertEquals(0, throttle.remainingStarts(30_000L))
    }

    @Test
    fun `process wide scan guard persists across callers and resets only after window`() {
        BleScanGuard.resetForTest()
        try {
            assertTrue(BleScanGuard.tryAcquire(0L))
            assertTrue(BleScanGuard.tryAcquire(1_000L))
            assertTrue(BleScanGuard.tryAcquire(2_000L))
            assertTrue(BleScanGuard.tryAcquire(3_000L))
            assertFalse(BleScanGuard.tryAcquire(4_000L))
            assertTrue(BleScanGuard.retryAfterMs(4_000L) > 0L)
            assertEquals(0, BleScanGuard.remainingStarts(4_000L))
            assertTrue(BleScanGuard.tryAcquire(30_000L))
        } finally {
            BleScanGuard.resetForTest()
            assertEquals(4, BleScanGuard.remainingStarts(0L))
        }
    }

    @Test
    fun `scan throttle rollback returns a reserved slot after a failed start`() {
        val throttle = BleScanThrottle(maxStarts = 2, windowMs = 30_000L)
        assertTrue(throttle.tryAcquire(1_000L))
        assertTrue(throttle.tryAcquire(2_000L))
        assertFalse(throttle.tryAcquire(3_000L))

        throttle.rollback(2_000L)

        assertEquals(1, throttle.remainingStarts(3_000L))
        assertTrue(throttle.tryAcquire(3_000L))
        assertFalse(throttle.tryAcquire(4_000L))
    }

    @Test
    fun `location off error explains Bluetooth scans cannot proceed`() {
        assertNull(bluetoothScanLocationError(locationEnabled = true))
        val error = bluetoothScanLocationError(locationEnabled = false)
        assertTrue(error != null)
        assertTrue(error!!.contains("Location", ignoreCase = true))
        assertTrue(error.contains("off", ignoreCase = true))
    }

    @Test
    fun `gatt names resolve standard uuid aliases and fallbacks`() {
        assertEquals("Generic Access", GattNames.serviceName("00001800-0000-1000-8000-00805f9b34fb"))
        assertEquals("Battery Service", GattNames.serviceName("0000180F-0000-1000-8000-00805F9B34FB"))
        assertEquals("Device Name", GattNames.characteristicName("00002a00-0000-1000-8000-00805f9b34fb"))
        assertEquals("Battery Level", GattNames.characteristicName("00002a19-0000-1000-8000-00805f9b34fb"))
        assertEquals("Service 0xABCD", GattNames.serviceName("0000abcd-0000-1000-8000-00805f9b34fb"))
        assertEquals("Characteristic 0xABCD", GattNames.characteristicName("0000abcd-0000-1000-8000-00805f9b34fb"))
        assertTrue(GattNames.serviceName("11111111-2222-3333-4444-555555555555").contains("11111111"))
    }

    @Test
    fun `gatt property bitmask describes standard properties`() {
        assertEquals("READ", GattNames.describeProperties(0x02))
        assertEquals("READ, NOTIFY", GattNames.describeProperties(0x02 or 0x10))
        assertEquals("BROADCAST, WRITE NO RESPONSE, INDICATE", GattNames.describeProperties(0x01 or 0x04 or 0x20))
        assertEquals("NONE", GattNames.describeProperties(0))
    }

    @Test
    fun `advertisement formatter renders bounded uppercase hex`() {
        assertEquals("0102FF", BleAdvertisementFormatter.hex(byteArrayOf(1, 2, 0xFF.toByte())))
        assertEquals("0102…", BleAdvertisementFormatter.hex(byteArrayOf(1, 2, 3), maxBytes = 2))
        assertEquals("", BleAdvertisementFormatter.hex(ByteArray(0)))
    }

    @Test
    fun `classic bluetooth device class labels decode major class`() {
        assertEquals("unknown", ClassicBluetoothFormatter.deviceClassLabel(null))
        assertTrue(ClassicBluetoothFormatter.deviceClassLabel(0x0400).startsWith("AUDIO_VIDEO"))
        assertTrue(ClassicBluetoothFormatter.deviceClassLabel(0x0200).startsWith("PHONE"))
        assertTrue(ClassicBluetoothFormatter.deviceClassLabel(0x1F00).contains("MAJOR_0x1F"))
    }
}
