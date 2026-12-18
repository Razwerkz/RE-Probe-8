package com.redline.reprobe8.usb

import java.util.Locale

data class UsbRawDescriptorEntry(
    val offset: Int,
    val length: Int,
    val type: Int,
    val typeName: String,
    val summary: String,
)

data class UsbRawDescriptorDump(
    val bytes: ByteArray,
    val entries: List<UsbRawDescriptorEntry>,
    val hexDump: List<String>,
)

fun descriptorTypeName(type: Int): String = when (type and 0xFF) {
    0x01 -> "Device"
    0x02 -> "Configuration"
    0x03 -> "String"
    0x04 -> "Interface"
    0x05 -> "Endpoint"
    0x06 -> "Device Qualifier"
    0x07 -> "Other Speed Configuration"
    0x0B -> "Interface Association (IAD)"
    0x21 -> "HID"
    0x24 -> "CDC Functional"
    0xFF -> "Vendor Specific"
    else -> String.format(Locale.US, "Type 0x%02X", type and 0xFF)
}

fun parseUsbRawDescriptors(bytes: ByteArray): UsbRawDescriptorDump {
    if (bytes.isEmpty()) return UsbRawDescriptorDump(ByteArray(0), emptyList(), emptyList())
    val entries = mutableListOf<UsbRawDescriptorEntry>()
    var offset = 0
    while (offset < bytes.size) {
        if (offset + 1 >= bytes.size) {
            val remaining = bytes.copyOfRange(offset, bytes.size)
            entries += UsbRawDescriptorEntry(
                offset = offset,
                length = remaining.size,
                type = -1,
                typeName = "INVALID / TRUNCATED",
                summary = "Incomplete descriptor header",
            )
            break
        }
        val length = bytes[offset].toInt() and 0xFF
        val type = bytes[offset + 1].toInt() and 0xFF
        if (length < 2) {
            entries += UsbRawDescriptorEntry(
                offset = offset,
                length = 2.coerceAtMost(bytes.size - offset),
                type = type,
                typeName = "INVALID",
                summary = "Descriptor bLength is smaller than its header",
            )
            break
        }
        val available = (bytes.size - offset).coerceAtMost(length)
        val descriptor = bytes.copyOfRange(offset, offset + available)
        val truncated = available < length
        entries += UsbRawDescriptorEntry(
            offset = offset,
            length = available,
            type = type,
            typeName = descriptorTypeName(type) + if (truncated) " (TRUNCATED)" else "",
            summary = summarizeDescriptor(type, descriptor),
        )
        if (truncated) break
        offset += length
    }
    return UsbRawDescriptorDump(
        bytes = bytes.copyOf(),
        entries = entries,
        hexDump = usbHexDump(bytes),
    )
}

fun formatUsbRawDescriptorReport(bytes: ByteArray): List<String> {
    val dump = parseUsbRawDescriptors(bytes)
    return buildList {
        add("DESCRIPTORS: ${dump.entries.size} · ${bytes.size} BYTES")
        dump.entries.forEach { entry ->
            add(
                String.format(
                    Locale.US,
                    "0x%04X  %-32s (%d bytes)  %s",
                    entry.offset,
                    entry.typeName,
                    entry.length,
                    entry.summary,
                ),
            )
        }
        if (dump.hexDump.isNotEmpty()) {
            add("HEX DUMP")
            addAll(dump.hexDump)
        }
    }
}

private fun summarizeDescriptor(type: Int, descriptor: ByteArray): String {
    fun u8(index: Int): Int = if (index in descriptor.indices) descriptor[index].toInt() and 0xFF else 0
    fun u16(index: Int): Int = u8(index) or (u8(index + 1) shl 8)
    return when (type and 0xFF) {
        0x01 -> String.format(
            Locale.US,
            "bcdUSB %04X · class %02X/%02X/%02X · VID %04X · PID %04X · configs %d",
            u16(2),
            u8(4),
            u8(5),
            u8(6),
            u16(8),
            u16(10),
            u8(17),
        )

        0x02 -> String.format(
            Locale.US,
            "totalLength %d · interfaces %d · value %d · attributes 0x%02X · maxPower %dmA",
            u16(2),
            u8(4),
            u8(5),
            u8(7),
            u8(8) * 2,
        )

        0x03 -> "string descriptor ${u8(2)}"

        0x04 -> String.format(
            Locale.US,
            "interface %d alpha %d · endpoints %d · class %02X/%02X/%02X",
            u8(2),
            u8(3),
            u8(4),
            u8(5),
            u8(6),
            u8(7),
        )

        0x05 -> String.format(
            Locale.US,
            "address 0x%02X · attributes 0x%02X · maxPacket %d · interval %d",
            u8(2),
            u8(3),
            u16(4),
            u8(6),
        )

        0x0B -> String.format(
            Locale.US,
            "firstInterface %d · count %d · function %02X/%02X/%02X",
            u8(2),
            u8(3),
            u8(4),
            u8(5),
            u8(6),
        )

        0x21 -> String.format(
            Locale.US,
            "bcdHID %04X · country %d · descriptors %d",
            u16(2),
            u8(4),
            u8(5),
        )

        0x24 -> if (u8(2) == 0x00 && descriptor.size >= 7) {
            String.format(Locale.US, "header bcdCDC %04X", u16(3))
        } else {
            String.format(
                Locale.US,
                "subtype 0x%02X · data %s",
                u8(2),
                descriptor.copyOfRange(3, descriptor.size).toHex(),
            )
        }

        0xFF -> "payload ${descriptor.copyOfRange(2, descriptor.size).toHex()}"

        else -> if (descriptor.size > 2) {
            "payload ${descriptor.copyOfRange(2, descriptor.size).toHex()}"
        } else {
            "empty"
        }
    }
}

private fun usbHexDump(bytes: ByteArray, maxBytes: Int = 4096): List<String> {
    if (bytes.isEmpty()) return emptyList()
    val limit = minOf(bytes.size, maxBytes)
    return (0 until limit step 16).map { offset ->
        val end = minOf(offset + 16, limit)
        val chunk = bytes.copyOfRange(offset, end)
        val hex = chunk.joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
            .padEnd(16 * 3 - 1)
        val ascii = chunk.joinToString("") { value ->
            val intValue = value.toInt() and 0xFF
            if (intValue in 0x20..0x7E) intValue.toChar().toString() else "."
        }
        String.format(Locale.US, "%04X  %s  |%s|", offset, hex, ascii)
    }
}

private fun ByteArray.toHex(): String = joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
