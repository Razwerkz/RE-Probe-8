package com.redline.reprobe8.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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

    @Test
    fun `validates read only ep0 control requests and rejects out or oversized requests`() {
        val standard = RawTransfer.validateControlIn(
            Ep0ControlInRequest(
                bmRequestType = 0x80,
                bRequest = 0x06,
                wValue = 0x0100,
                wIndex = 0,
                wLength = 18,
            ),
        )
        assertTrue(standard.isSuccess)
        assertTrue(
            RawTransfer.validateControlIn(
                Ep0ControlInRequest(0xA1, 0x01, 0, 0, 8),
            ).isSuccess,
        )
        assertTrue(
            RawTransfer.validateControlIn(
                Ep0ControlInRequest(0xC0, 0x01, 0, 0, 64),
            ).isSuccess,
        )
        assertTrue(RawTransfer.validateControlIn(Ep0ControlInRequest(0x00, 6, 0, 0, 8)).isFailure)
        assertTrue(RawTransfer.validateControlIn(Ep0ControlInRequest(0x40, 6, 0, 0, 8)).isFailure)
        assertTrue(RawTransfer.validateControlIn(Ep0ControlInRequest(0x80, 6, 0, 0, 0)).isFailure)
        assertTrue(RawTransfer.validateControlIn(Ep0ControlInRequest(0x80, 6, 0, 0, 4097)).isFailure)
        assertTrue(RawTransfer.validateControlIn(Ep0ControlInRequest(0x80, 256, 0, 0, 8)).isFailure)
        assertTrue(RawTransfer.validateControlIn(Ep0ControlInRequest(0x80, 6, 65536, 0, 8)).isFailure)
        assertTrue(RawTransfer.validateControlIn(Ep0ControlInRequest(0x80, 6, 0, 65536, 8)).isFailure)
    }

    @Test
    fun `parses decimal and hex control fields and exposes read only presets`() {
        assertEquals(0x1234, RawTransfer.parseControlNumber("0x1234").getOrThrow())
        assertEquals(18, RawTransfer.parseControlNumber("18").getOrThrow())
        assertTrue(RawTransfer.parseControlNumber("xyz").isFailure)
        assertTrue(RawTransfer.parseControlNumber("").isFailure)

        val presets = RawTransfer.controlInPresets()
        assertEquals(
            listOf(
                "GET_DESCRIPTOR: Device",
                "GET_DESCRIPTOR: String 0",
                "GET_DESCRIPTOR: HID Report",
            ),
            presets.map { it.label },
        )
        presets.forEach { preset ->
            assertTrue(preset.request.bmRequestType and 0x80 != 0)
            assertTrue(RawTransfer.validateControlIn(preset.request).isSuccess)
        }
        assertEquals(18, presets.first().request.wLength)
    }
}
