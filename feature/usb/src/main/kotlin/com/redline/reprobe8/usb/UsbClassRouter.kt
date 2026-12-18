package com.redline.reprobe8.usb

object UsbClassRouter {

    private val serialBridgeVendorIds: Set<Int> = setOf(
        0x1A86, // WCH CH340 / CH9102
        0x10C4, // Silicon Labs CP210x
        0x0403, // FTDI
        0x067B, // Prolific PL2303
    )

    fun isSerialBridgeVendor(vendorId: Int): Boolean =
        (vendorId and 0xFFFF) in serialBridgeVendorIds

    fun findCdcDataInterface(device: UsbDeviceDescriptor): UsbInterfaceDescriptor? =
        interfaces(device).firstOrNull { it.classCode and 0xFF == 0x0A }
            ?: findVendorSerialInterface(device)

    fun findVendorSerialInterface(device: UsbDeviceDescriptor): UsbInterfaceDescriptor? {
        if (!isSerialBridgeVendor(device.vendorId)) return null
        return interfaces(device).firstOrNull { usbInterface ->
            usbInterface.classCode and 0xFF == 0xFF &&
                bulkInEndpoint(usbInterface) != null
        }
    }

    fun findHidInterface(device: UsbDeviceDescriptor): UsbInterfaceDescriptor? =
        interfaces(device).firstOrNull { it.classCode and 0xFF == 0x03 }

    fun findMassStorageInterface(device: UsbDeviceDescriptor): UsbInterfaceDescriptor? =
        interfaces(device).firstOrNull { it.classCode and 0xFF == 0x08 }

    fun bulkEndpoints(
        interfaceDescriptor: UsbInterfaceDescriptor,
    ): Pair<UsbEndpointDescriptor?, UsbEndpointDescriptor?> {
        val bulk = interfaceDescriptor.endpoints.filter { it.type.equals("BULK", ignoreCase = true) }
        return bulk.firstOrNull { it.direction.equals("IN", ignoreCase = true) } to
            bulk.firstOrNull { it.direction.equals("OUT", ignoreCase = true) }
    }

    fun bulkInEndpoint(interfaceDescriptor: UsbInterfaceDescriptor): UsbEndpointDescriptor? =
        interfaceDescriptor.endpoints.firstOrNull {
            it.type.equals("BULK", ignoreCase = true) &&
                it.direction.equals("IN", ignoreCase = true)
        }

    fun interruptInEndpoint(interfaceDescriptor: UsbInterfaceDescriptor): UsbEndpointDescriptor? =
        interfaceDescriptor.endpoints.firstOrNull {
            it.type.equals("INTERRUPT", ignoreCase = true) &&
                it.direction.equals("IN", ignoreCase = true)
        }

    private fun interfaces(device: UsbDeviceDescriptor): List<UsbInterfaceDescriptor> =
        device.configurations.flatMap { it.interfaces }
}
