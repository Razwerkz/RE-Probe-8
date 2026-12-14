package com.redline.reprobe8.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbDescriptorModelsTest {

    @Test
    fun `formats a readable descriptor tree with ids classes and endpoints`() {
        val tree = formatUsbDeviceTree(sampleDevice())

        assertTrue(tree.contains("USB DEVICE 1"))
        assertTrue(tree.contains("NAME FT232R USB UART"))
        assertTrue(tree.contains("IDS VID_0403&PID_6001"))
        assertTrue(tree.contains("CLASS 0xFF VENDOR SPECIFIC"))
        assertTrue(tree.contains("ACCESS GRANTED"))
        assertTrue(tree.contains("CONFIG 1"))
        assertTrue(tree.contains("IF 0"))
        assertTrue(tree.contains("CLASS 0xFF"))
        assertTrue(tree.contains("EP 0x81 IN INTERRUPT max=64 interval=10"))
        assertTrue(tree.contains("EP 0x02 OUT BULK max=64 interval=0"))
    }

    @Test
    fun `display name prefers product then manufacturer then fallback`() {
        assertEquals("FT232R USB UART", sampleDevice().displayName)
        assertEquals(
            "FTDI",
            sampleDevice(productName = null, manufacturerName = "FTDI").displayName,
        )
        assertEquals(
            "USB device",
            sampleDevice(productName = null, manufacturerName = null).displayName,
        )
    }

    @Test
    fun `permission state is visible in the tree`() {
        assertTrue(formatUsbDeviceTree(sampleDevice(permissionsGranted = true)).contains("ACCESS GRANTED"))
        val deniedTree = formatUsbDeviceTree(sampleDevice(permissionsGranted = false))
        assertTrue(deniedTree.contains("ACCESS DENIED"))
        assertFalse(deniedTree.contains("ACCESS GRANTED"))
    }

    @Test
    fun `empty configurations still produce a valid device header`() {
        val tree = formatUsbDeviceTree(sampleDevice(configurations = emptyList()))

        assertTrue(tree.contains("USB DEVICE 1"))
        assertTrue(tree.contains("IDS VID_0403&PID_6001"))
        assertFalse(tree.contains("CONFIG 1"))
        assertFalse(tree.contains("IF 0"))
    }

    private fun sampleDevice(
        productName: String? = "FT232R USB UART",
        manufacturerName: String? = "FTDI",
        permissionsGranted: Boolean = true,
        configurations: List<UsbConfigurationDescriptor> = listOf(
            UsbConfigurationDescriptor(
                id = 1,
                interfaces = listOf(
                    UsbInterfaceDescriptor(
                        id = 0,
                        alternateSetting = 0,
                        classCode = 0xFF,
                        subClass = 0x00,
                        protocol = 0x00,
                        className = UsbIds.className(0xFF),
                        endpoints = listOf(
                            UsbEndpointDescriptor(
                                address = 0x81,
                                direction = UsbIds.endpointDirection(0x81),
                                type = UsbIds.endpointType(0x03),
                                maxPacketSize = 64,
                                interval = 10,
                            ),
                            UsbEndpointDescriptor(
                                address = 0x02,
                                direction = UsbIds.endpointDirection(0x02),
                                type = UsbIds.endpointType(0x02),
                                maxPacketSize = 64,
                                interval = 0,
                            ),
                        ),
                    ),
                ),
            ),
        ),
    ): UsbDeviceDescriptor = UsbDeviceDescriptor(
        deviceId = 1,
        vendorId = 0x0403,
        productId = 0x6001,
        vendorName = "FTDI",
        productName = productName,
        manufacturerName = manufacturerName,
        serialNumber = "ABC123",
        version = "1.00",
        deviceClassName = UsbIds.className(0xFF),
        permissionsGranted = permissionsGranted,
        configurations = configurations,
    )
}
