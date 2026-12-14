package com.redline.reprobe8.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RawTransferTest {

    @Test
    fun `parses common hex payload formats`() {
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03), RawTransfer.parseHexPayload("01 02 03").getOrThrow())
        assertArrayEquals(byteArrayOf(0x0A.toByte(), 0xFF.toByte()), RawTransfer.parseHexPayload("0x0A,0xFF").getOrThrow())
        assertArrayEquals(byteArrayOf(0xAB.toByte(), 0xCD.toByte()), RawTransfer.parseHexPayload("ABCD").getOrThrow())
    }

    @Test
    fun `rejects empty odd and non hex payloads`() {
        assertTrue(RawTransfer.parseHexPayload("").isFailure)
        assertTrue(RawTransfer.parseHexPayload("ABC").isFailure)
        assertTrue(RawTransfer.parseHexPayload("GG").isFailure)
    }

    @Test
    fun `supports only bulk and interrupt endpoints`() {
        assertTrue(RawTransfer.isSupportedEndpoint(UsbEndpointDescriptor(0x81, "IN", "BULK", 64, 0)))
        assertTrue(RawTransfer.isSupportedEndpoint(UsbEndpointDescriptor(0x81, "IN", "INTERRUPT", 8, 10)))
        assertFalse(RawTransfer.isSupportedEndpoint(UsbEndpointDescriptor(0x81, "IN", "ISOCHRONOUS", 64, 1)))
        assertFalse(RawTransfer.isSupportedEndpoint(UsbEndpointDescriptor(0x00, "OUT", "CONTROL", 64, 0)))
    }
}
