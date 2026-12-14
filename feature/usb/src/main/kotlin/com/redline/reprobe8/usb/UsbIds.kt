package com.redline.reprobe8.usb

import java.util.Locale

/**
 * Curated offline USB-ID lookup. Deliberately local and read-only: no network
 * calls and no vendor SDKs. Unknown IDs fall back to stable hex labels.
 */
object UsbIds {

    private val vendorNames: Map<Int, String> = mapOf(
        0x18D1 to "Google",
        0x04E8 to "Samsung",
        0x0403 to "FTDI",
        0x10C4 to "Silicon Labs",
        0x2341 to "Arduino",
        0x0483 to "STMicroelectronics",
        0x303A to "Espressif",
        0x1A86 to "WCH",
        0x067B to "Prolific",
        0x05AC to "Apple",
        0x046D to "Logitech",
        0x0BDA to "Realtek",
        0x2E8A to "Raspberry Pi",
        0x1915 to "Nordic Semiconductor",
        0x1209 to "pid.codes",
        0x1D6B to "Linux Foundation",
        0x8087 to "Intel",
        0x0BC2 to "Seagate",
        0x0781 to "SanDisk",
        0x1058 to "Western Digital",
        0x152D to "JMicron",
    )

    private val productNames: Map<Pair<Int, Int>, String> = mapOf(
        (0x0403 to 0x6001) to "FT232R USB UART",
        (0x0403 to 0x6010) to "FT2232H Dual USB UART/FIFO",
        (0x0403 to 0x6014) to "FT232H USB UART/FIFO",
        (0x10C4 to 0xEA60) to "CP210x USB to UART Bridge",
        (0x10C4 to 0xEA70) to "CP2105 Dual UART Bridge",
        (0x1A86 to 0x7523) to "CH340 USB-Serial Adapter",
        (0x1A86 to 0x55D4) to "CH9102 USB-Serial Adapter",
        (0x2341 to 0x0043) to "Arduino Uno",
        (0x2341 to 0x0001) to "Arduino Uno (original)",
        (0x0483 to 0x374B) to "STM32 ST-Link",
        (0x0483 to 0x3748) to "STM32 ST-Link",
        (0x303A to 0x1001) to "ESP32-S2/S3 USB CDC",
        (0x303A to 0x0002) to "ESP32-S2/S3 USB JTAG/serial",
        (0x2E8A to 0x000A) to "Raspberry Pi Pico",
        (0x2E8A to 0x000F) to "Raspberry Pi Debug Probe",
        (0x05AC to 0x12A8) to "Apple Mobile Device",
        (0x046D to 0xC52B) to "Logitech Unifying Receiver",
        (0x067B to 0x2303) to "Prolific PL2303 Serial",
        (0x0BDA to 0x8153) to "Realtek USB GbE Adapter",
        (0x0781 to 0x5581) to "SanDisk Ultra USB Drive",
        (0x152D to 0x0578) to "JMicron USB-SATA Bridge",
    )

    private val classNames: Map<Int, String> = mapOf(
        0x00 to "PER-INTERFACE",
        0x01 to "AUDIO",
        0x02 to "CDC / COMMUNICATIONS",
        0x03 to "HID",
        0x05 to "PHYSICAL",
        0x06 to "IMAGE",
        0x07 to "PRINTER",
        0x08 to "MASS STORAGE",
        0x09 to "HUB",
        0x0A to "CDC DATA",
        0x0B to "SMART CARD",
        0x0D to "CONTENT SECURITY",
        0x0E to "VIDEO",
        0x0F to "HEALTHCARE",
        0x10 to "AUDIO/VIDEO",
        0x11 to "BILLBOARD",
        0x12 to "USB BRIDGE",
        0xDC to "DIAGNOSTIC",
        0xE0 to "WIRELESS CONTROLLER",
        0xEF to "MISCELLANEOUS",
        0xFE to "APPLICATION SPECIFIC",
        0xFF to "VENDOR SPECIFIC",
    )

    fun vendorName(vendorId: Int): String? = vendorNames[vendorId and 0xFFFF]

    fun productName(vendorId: Int, productId: Int): String? =
        productNames[(vendorId and 0xFFFF) to (productId and 0xFFFF)]

    fun displayName(vendorId: Int, productId: Int): String =
        productName(vendorId, productId)
            ?: vendorName(vendorId)
            ?: "USB device"

    fun formatVidPid(vendorId: Int, productId: Int): String = String.format(
        Locale.US,
        "VID_%04X&PID_%04X",
        vendorId and 0xFFFF,
        productId and 0xFFFF,
    )

    fun className(classCode: Int): String {
        val normalized = classCode and 0xFF
        return classNames[normalized] ?: String.format(Locale.US, "CLASS 0x%02X", normalized)
    }

    fun endpointDirection(address: Int): String = if (address and 0x80 != 0) "IN" else "OUT"

    fun endpointType(attributes: Int): String = when (attributes and 0x03) {
        0x00 -> "CONTROL"
        0x01 -> "ISOCHRONOUS"
        0x02 -> "BULK"
        else -> "INTERRUPT"
    }
}
