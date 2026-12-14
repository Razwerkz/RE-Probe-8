package com.redline.reprobe8.usb

object UsbClassRouter {

    fun findCdcDataInterface(device: UsbDeviceDescriptor): UsbInterfaceDescriptor? =
        interfaces(device).firstOrNull { it.classCode and 0xFF == 0x0A }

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

    fun interruptInEndpoint(interfaceDescriptor: UsbInterfaceDescriptor): UsbEndpointDescriptor? =
        interfaceDescriptor.endpoints.firstOrNull {
            it.type.equals("INTERRUPT", ignoreCase = true) &&
                it.direction.equals("IN", ignoreCase = true)
        }

    private fun interfaces(device: UsbDeviceDescriptor): List<UsbInterfaceDescriptor> =
        device.configurations.flatMap { it.interfaces }
}
