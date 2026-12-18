package com.redline.reprobe8.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbSerialDriverTest {

    @Test
    fun `cdc acm builder emits line coding and control line state`() {
        val commands = UsbSerialDriver.initCommands(
            vendorId = 0x303A,
            interfaceClass = 0x0A,
            interfaceId = 2,
            baudRate = 115200,
        )

        assertEquals(2, commands.size)
        val lineCoding = commands[0]
        assertEquals(0x21, lineCoding.bmRequestType)
        assertEquals(0x20, lineCoding.bRequest)
        assertEquals(2, lineCoding.wIndex)
        assertArrayEquals(byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00, 0x00, 0x00, 0x08), lineCoding.data)

        val control = commands[1]
        assertEquals(0x21, control.bmRequestType)
        assertEquals(0x22, control.bRequest)
        assertEquals(0x0003, control.wValue)
        assertEquals(2, control.wIndex)
    }

    @Test
    fun `wch ch340 builder initializes and emits baud prescaler divisor`() {
        val commands = UsbSerialDriver.initCommands(0x1A86, 0xFF, interfaceId = 1, baudRate = 115200)

        assertTrue(commands.size >= 2)
        assertTrue(commands.any { it.bRequest == 0xA1 })
        val baudCommands = commands.filter { it.bRequest == 0x9A }
        assertTrue(baudCommands.isNotEmpty())
        assertTrue(commands.all { it.bmRequestType == 0x40 })
        assertNotNull(commands.firstOrNull { it.description.contains("prescaler", ignoreCase = true) })
        assertNotNull(commands.firstOrNull { it.description.contains("divisor", ignoreCase = true) })

        val fast = UsbSerialDriver.initCommands(0x1A86, 0xFF, 1, 230400)
        assertTrue(fast != commands)
    }

    @Test
    fun `cp210x ftdi and pl2303 builders emit expected vendor sequences`() {
        val cp = UsbSerialDriver.initCommands(0x10C4, 0xFF, interfaceId = 3, baudRate = 57600)
        assertTrue(cp.any { it.bRequest == 0x00 })
        assertTrue(cp.any { it.bRequest == 0x1E })
        assertTrue(cp.any { it.bRequest == 0x03 })
        val cpBaud = cp.first { it.bRequest == 0x1E }
        assertArrayEquals(byteArrayOf(0x00, 0xE1.toByte(), 0x00, 0x00), cpBaud.data)

        val ftdi = UsbSerialDriver.initCommands(0x0403, 0xFF, interfaceId = 0, baudRate = 115200)
        assertTrue(ftdi.any { it.bRequest == 0x00 })
        assertTrue(ftdi.any { it.bRequest == 0x04 })
        assertTrue(ftdi.any { it.bRequest == 0x03 })
        val ftdiBaud = ftdi.first { it.bRequest == 0x04 }
        assertEquals(0x001A, ftdiBaud.wValue)

        val pl = UsbSerialDriver.initCommands(0x067B, 0xFF, interfaceId = 1, baudRate = 9600)
        assertTrue(pl.any { it.bRequest == 0x20 })
        assertTrue(pl.any { it.bRequest == 0x22 })
        val plBaud = pl.first { it.bRequest == 0x20 }
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x25, 0x00, 0x00, 0x00, 0x00, 0x08), plBaud.data)
    }

    @Test
    fun `unsupported vendor falls back to cdc line setup and reports supported bauds`() {
        val fallback = UsbSerialDriver.initCommands(0xFFFF, 0xFF, interfaceId = 0, baudRate = 9600)
        assertEquals(0x21, fallback.first().bmRequestType)
        assertEquals(listOf(9600, 19200, 38400, 57600, 115200, 230400), UsbSerialDriver.SUPPORTED_BAUDS)
        assertTrue(UsbSerialDriver.supportsVendor(0x1A86))
        assertTrue(UsbSerialDriver.supportsVendor(0x10C4))
        assertTrue(UsbSerialDriver.supportsVendor(0x0403))
        assertTrue(UsbSerialDriver.supportsVendor(0x067B))
        assertFalse(UsbSerialDriver.supportsVendor(0x1234))
    }

    @Test
    fun `byte buffer formatting supports ASCII and hex terminal views`() {
        val bytes = "Hi".toByteArray() + byteArrayOf(0x00, 0xFF.toByte())
        assertEquals("Hi..", UsbSerialDriver.formatTerminal(bytes, TerminalEncoding.ASCII))
        assertEquals("48 69 00 FF", UsbSerialDriver.formatTerminal(bytes, TerminalEncoding.HEX))
        assertTrue(UsbSerialDriver.isSupportedBaud(230400))
        assertFalse(UsbSerialDriver.isSupportedBaud(12345))
    }
}
