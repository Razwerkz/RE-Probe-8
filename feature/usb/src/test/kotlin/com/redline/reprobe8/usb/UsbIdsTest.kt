package com.redline.reprobe8.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbIdsTest {

    @Test
    fun `known vendor and product ids resolve offline`() {
        assertEquals("FTDI", UsbIds.vendorName(0x0403))
        assertEquals("FT232R USB UART", UsbIds.productName(0x0403, 0x6001))
        assertEquals("FT232R USB UART", UsbIds.displayName(0x0403, 0x6001))
        assertEquals("Arduino Uno", UsbIds.displayName(0x2341, 0x0043))
        assertEquals("CH340 USB-Serial Adapter", UsbIds.displayName(0x1A86, 0x7523))
    }

    @Test
    fun `unknown ids fall back to stable hex labels`() {
        assertNull(UsbIds.vendorName(0xFFFF))
        assertNull(UsbIds.productName(0xFFFF, 0x0001))
        assertEquals("USB device", UsbIds.displayName(0xFFFF, 0x0001))
        assertEquals("VID_FFFF&PID_0001", UsbIds.formatVidPid(0xFFFF, 0x0001))
        assertEquals("VID_0403&PID_6001", UsbIds.formatVidPid(0x0403, 0x6001))
    }

    @Test
    fun `usb classes map to standard labels with unknown fallback`() {
        assertEquals("PER-INTERFACE", UsbIds.className(0x00))
        assertEquals("AUDIO", UsbIds.className(0x01))
        assertEquals("CDC / COMMUNICATIONS", UsbIds.className(0x02))
        assertEquals("HID", UsbIds.className(0x03))
        assertEquals("MASS STORAGE", UsbIds.className(0x08))
        assertEquals("HUB", UsbIds.className(0x09))
        assertEquals("WIRELESS CONTROLLER", UsbIds.className(0xE0))
        assertEquals("VENDOR SPECIFIC", UsbIds.className(0xFF))
        assertEquals("CLASS 0x99", UsbIds.className(0x99))
    }

    @Test
    fun `endpoint address and attributes decode direction and type`() {
        assertEquals("IN", UsbIds.endpointDirection(0x81))
        assertEquals("IN", UsbIds.endpointDirection(0x80))
        assertEquals("OUT", UsbIds.endpointDirection(0x02))
        assertEquals("CONTROL", UsbIds.endpointType(0x00))
        assertEquals("ISOCHRONOUS", UsbIds.endpointType(0x01))
        assertEquals("BULK", UsbIds.endpointType(0x02))
        assertEquals("INTERRUPT", UsbIds.endpointType(0x03))
        assertEquals("BULK", UsbIds.endpointType(0x42))
    }
}
