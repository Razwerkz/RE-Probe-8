package com.redline.reprobe8.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbRawDescriptorParserTest {

    private fun descriptor(type: Int, vararg body: Int): ByteArray =
        byteArrayOf((body.size + 2).toByte(), type.toByte()) + body.map { it.toByte() }.toByteArray()

    private fun sampleDescriptors(): ByteArray = buildList<Byte> {
        // Device: 18 bytes, bcdUSB 0x0200, VID 0x1A86, PID 0x7523.
        addAll(descriptor(0x01, 0x00, 0x02, 0x00, 0x00, 0x00, 0x40, 0x86, 0x1A, 0x23, 0x75, 0x00, 0x01, 1, 2, 3, 1).toList())
        // Configuration: 9 bytes.
        addAll(descriptor(0x02, 0x09, 0x00, 0x02, 0x01, 0x01, 0x00, 0x80, 0x32).toList())
        // IAD: 8 bytes.
        addAll(descriptor(0x0B, 0x00, 0x02, 0x02, 0x02, 0x01, 0x00, 0x00).toList())
        // Interface: 9 bytes.
        addAll(descriptor(0x04, 0x00, 0x00, 0x02, 0xFF.toInt(), 0x00, 0x00, 0x00, 0x00).toList())
        // Endpoint: 7 bytes.
        addAll(descriptor(0x05, 0x82, 0x02, 0x40, 0x00, 0x00, 0x00).toList())
        // HID descriptor: 9 bytes.
        addAll(descriptor(0x21, 0x11, 0x01, 0x00, 0x01, 0x22, 0x34, 0x00).toList())
        // CDC Functional descriptor: 5 bytes.
        addAll(descriptor(0x24, 0x00, 0x10, 0x01, 0x02).toList())
        // Vendor descriptor: 4 bytes.
        addAll(descriptor(0xFF, 0xDE, 0xAD, 0xBE).toList())
    }.toByteArray()

    @Test
    fun `parses standard and vendor descriptor headers with summaries`() {
        val bytes = sampleDescriptors()

        val dump = parseUsbRawDescriptors(bytes)

        assertEquals(bytes.size, dump.bytes.size)
        assertEquals(
            listOf(0x01, 0x02, 0x0B, 0x04, 0x05, 0x21, 0x24, 0xFF),
            dump.entries.map { it.type },
        )
        assertTrue(dump.entries[0].typeName.contains("Device"))
        assertTrue(dump.entries[0].summary.contains("VID 1A86"))
        assertTrue(dump.entries[0].summary.contains("PID 7523"))
        assertTrue(dump.entries[1].typeName.contains("Configuration"))
        assertTrue(dump.entries[2].typeName.contains("Interface Association"))
        assertTrue(dump.entries[3].typeName.contains("Interface"))
        assertTrue(dump.entries[4].typeName.contains("Endpoint"))
        assertTrue(dump.entries[5].typeName.contains("HID"))
        assertTrue(dump.entries[6].typeName.contains("CDC"))
        assertTrue(dump.entries[7].typeName.contains("Vendor"))
        assertFalse(dump.hexDump.isEmpty())
        assertTrue(dump.hexDump.first().startsWith("0000"))
    }

    @Test
    fun `handles empty and truncated descriptor streams without throwing`() {
        val empty = parseUsbRawDescriptors(ByteArray(0))
        assertTrue(empty.entries.isEmpty())
        assertTrue(empty.hexDump.isEmpty())

        val truncated = parseUsbRawDescriptors(byteArrayOf(0x0A, 0x01, 0x00, 0x02))
        assertEquals(1, truncated.entries.size)
        assertTrue(truncated.entries.single().typeName.contains("TRUNCATED"))
        assertTrue(truncated.hexDump.isNotEmpty())

        val zeroLength = parseUsbRawDescriptors(byteArrayOf(0x00, 0x01, 0x02))
        assertTrue(zeroLength.entries.single().typeName.contains("INVALID"))
    }

    @Test
    fun `formats a readable raw descriptor report`() {
        val lines = formatUsbRawDescriptorReport(sampleDescriptors())

        assertTrue(lines.any { it.startsWith("DESCRIPTORS:") })
        assertTrue(lines.any { it.contains("Device") && it.contains("VID 1A86") })
        assertTrue(lines.any { it.startsWith("HEX DUMP") })
        assertTrue(lines.any { it.startsWith("0000") })
    }
}
