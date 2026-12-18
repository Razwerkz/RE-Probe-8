package com.redline.reprobe8.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbClassRouterTest {

    @Test
    fun `routes cdc hid and mass storage interfaces by class code`() {
        val cdcData = interfaceDescriptor(id = 1, classCode = 0x0A, endpoints = listOf(bulkIn(), bulkOut()))
        val hid = interfaceDescriptor(
            id = 2,
            classCode = 0x03,
            endpoints = listOf(
                UsbEndpointDescriptor(0x81, "IN", "INTERRUPT", 8, 10),
            ),
        )
        val msc = interfaceDescriptor(id = 3, classCode = 0x08, endpoints = listOf(bulkIn(), bulkOut()))
        val device = deviceDescriptor(listOf(cdcData, hid, msc))

        assertEquals(cdcData, UsbClassRouter.findCdcDataInterface(device))
        assertEquals(hid, UsbClassRouter.findHidInterface(device))
        assertEquals(msc, UsbClassRouter.findMassStorageInterface(device))
        assertNull(UsbClassRouter.findHidInterface(deviceDescriptor(listOf(msc))))
    }

    @Test
    fun `detects vendor specific serial bridge interfaces for known UART vendors`() {
        val serial = interfaceDescriptor(id = 1, classCode = 0xFF, endpoints = listOf(bulkIn(), bulkOut()))
        listOf(0x1A86, 0x10C4, 0x0403, 0x067B).forEach { vendorId ->
            val device = deviceDescriptor(listOf(serial), vendorId = vendorId)
            assertEquals(serial, UsbClassRouter.findCdcDataInterface(device))
        }
        val unknownVendor = deviceDescriptor(listOf(serial), vendorId = 0x1234)
        assertNull(UsbClassRouter.findCdcDataInterface(unknownVendor))

        val noBulkIn = interfaceDescriptor(
            id = 1,
            classCode = 0xFF,
            endpoints = listOf(bulkOut()),
        )
        assertNull(UsbClassRouter.findCdcDataInterface(deviceDescriptor(listOf(noBulkIn), vendorId = 0x1A86)))
    }

    @Test
    fun `finds bulk endpoints and interrupt input endpoint`() {
        val cdcInterface = interfaceDescriptor(
            id = 1,
            classCode = 0x0A,
            endpoints = listOf(bulkIn(), bulkOut(), UsbEndpointDescriptor(0x83, "IN", "INTERRUPT", 8, 5)),
        )

        val (input, output) = UsbClassRouter.bulkEndpoints(cdcInterface)
        assertEquals(0x81, input?.address)
        assertEquals(0x02, output?.address)
        assertEquals(0x83, UsbClassRouter.interruptInEndpoint(cdcInterface)?.address)
        assertNull(UsbClassRouter.interruptInEndpoint(interfaceDescriptor(id = 2, classCode = 0x03, endpoints = listOf(bulkIn()))))
    }

    private fun bulkIn() = UsbEndpointDescriptor(0x81, "IN", "BULK", 64, 0)
    private fun bulkOut() = UsbEndpointDescriptor(0x02, "OUT", "BULK", 64, 0)

    private fun interfaceDescriptor(
        id: Int,
        classCode: Int,
        endpoints: List<UsbEndpointDescriptor>,
    ) = UsbInterfaceDescriptor(
        id = id,
        alternateSetting = 0,
        classCode = classCode,
        subClass = 0,
        protocol = 0,
        className = UsbIds.className(classCode),
        endpoints = endpoints,
    )

    private fun deviceDescriptor(
        interfaces: List<UsbInterfaceDescriptor>,
        vendorId: Int = 0x0403,
    ) = UsbDeviceDescriptor(
        deviceId = 1,
        vendorId = vendorId,
        productId = 0x6001,
        vendorName = "FTDI",
        productName = "FT232R USB UART",
        manufacturerName = "FTDI",
        serialNumber = "ABC",
        version = "1.0",
        deviceClassName = UsbIds.className(0x00),
        permissionsGranted = true,
        configurations = listOf(UsbConfigurationDescriptor(1, interfaces)),
    )
}
