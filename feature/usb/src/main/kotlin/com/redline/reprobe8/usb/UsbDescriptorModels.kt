package com.redline.reprobe8.usb

import java.util.Locale

data class UsbEndpointDescriptor(
    val address: Int,
    val direction: String,
    val type: String,
    val maxPacketSize: Int,
    val interval: Int,
)

data class UsbInterfaceDescriptor(
    val id: Int,
    val alternateSetting: Int,
    val classCode: Int,
    val subClass: Int,
    val protocol: Int,
    val className: String,
    val endpoints: List<UsbEndpointDescriptor>,
)

data class UsbConfigurationDescriptor(
    val id: Int,
    val interfaces: List<UsbInterfaceDescriptor>,
)

data class UsbDeviceDescriptor(
    val deviceId: Int,
    val vendorId: Int,
    val productId: Int,
    val vendorName: String?,
    val productName: String?,
    val manufacturerName: String?,
    val serialNumber: String?,
    val version: String?,
    val deviceClassName: String,
    val permissionsGranted: Boolean,
    val configurations: List<UsbConfigurationDescriptor>,
) {
    val displayName: String
        get() = productName ?: manufacturerName ?: "USB device"
}

data class UsbHostSnapshot(
    val hostSupported: Boolean,
    val devices: List<UsbDeviceDescriptor>,
    val collectedAtEpochMs: Long,
)

/** Stable line-oriented view of a read-only USB descriptor tree. */
fun formatUsbDeviceTree(device: UsbDeviceDescriptor): String = buildString {
    appendLine("USB DEVICE ${device.deviceId}")
    appendLine("NAME ${device.displayName}")
    appendLine("IDS ${UsbIds.formatVidPid(device.vendorId, device.productId)}")
    appendLine("CLASS ${device.deviceClassName}")
    appendLine(if (device.permissionsGranted) "ACCESS GRANTED" else "ACCESS DENIED")
    device.manufacturerName?.let { appendLine("MANUFACTURER $it") }
    device.serialNumber?.let { appendLine("SERIAL $it") }
    device.version?.let { appendLine("VERSION $it") }

    device.configurations.forEach { configuration ->
        appendLine("CONFIG ${configuration.id}")
        configuration.interfaces.forEach { usbInterface ->
            appendLine(
                String.format(
                    Locale.US,
                    "  IF %d ALT %d CLASS 0x%02X %s SUB 0x%02X PROTO 0x%02X",
                    usbInterface.id,
                    usbInterface.alternateSetting,
                    usbInterface.classCode and 0xFF,
                    usbInterface.className,
                    usbInterface.subClass and 0xFF,
                    usbInterface.protocol and 0xFF,
                ),
            )
            usbInterface.endpoints.forEach { endpoint ->
                appendLine(
                    String.format(
                        Locale.US,
                        "    EP 0x%02X %s %s max=%d interval=%d",
                        endpoint.address and 0xFF,
                        endpoint.direction,
                        endpoint.type,
                        endpoint.maxPacketSize,
                        endpoint.interval,
                    ),
                )
            }
        }
    }
}.trimEnd()
