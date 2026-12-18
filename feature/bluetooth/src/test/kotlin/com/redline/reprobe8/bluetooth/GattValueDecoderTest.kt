package com.redline.reprobe8.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GattValueDecoderTest {

    private val batteryUuid = "00002a19-0000-1000-8000-00805f9b34fb"
    private val deviceNameUuid = "00002a00-0000-1000-8000-00805f9b34fb"
    private val modelUuid = "00002a24-0000-1000-8000-00805f9b34fb"
    private val manufacturerUuid = "00002a29-0000-1000-8000-00805f9b34fb"
    private val temperatureUuid = "00002a6e-0000-1000-8000-00805f9b34fb"
    private val vendorUuid = "0000abcd-0000-1000-8000-00805f9b34fb"

    @Test
    fun `decodes battery level percentage`() {
        val decoded = GattValueDecoder.decode(batteryUuid, byteArrayOf(87))
        assertEquals("87%", decoded.summary)
        assertEquals("57", decoded.hex)
        assertEquals("0%", GattValueDecoder.decode("2A19", byteArrayOf(0)).summary)
    }

    @Test
    fun `decodes standard utf8 string characteristics`() {
        assertEquals("Probe8", GattValueDecoder.decode(deviceNameUuid, "Probe8".toByteArray()).summary)
        assertEquals("Model-X", GattValueDecoder.decode(modelUuid, "Model-X\u0000".toByteArray()).summary)
        assertEquals(
            "Redline Labs",
            GattValueDecoder.decode(manufacturerUuid, "Redline Labs".toByteArray()).summary,
        )
        assertEquals(
            "50 72 6F 62 65 38",
            GattValueDecoder.decode(deviceNameUuid, "Probe8".toByteArray()).hex,
        )
    }

    @Test
    fun `decodes signed little endian temperature`() {
        val warm = GattValueDecoder.decode(temperatureUuid, byteArrayOf(0x2E, 0x09))
        assertEquals("23.50 °C", warm.summary)
        assertEquals("2E 09", warm.hex)

        val cold = GattValueDecoder.decode(temperatureUuid, byteArrayOf(0x0C, 0xFE.toByte()))
        assertEquals("-5.00 °C", cold.summary)
    }

    @Test
    fun `falls back to printable utf8 plus hex for unknown characteristics`() {
        val printable = GattValueDecoder.decode(vendorUuid, "OK".toByteArray())
        assertEquals("OK · 4F 4B", printable.summary)
        assertEquals("4F 4B", printable.hex)

        val binary = GattValueDecoder.decode(vendorUuid, byteArrayOf(0x01, 0x02, 0xFF.toByte()))
        assertEquals("01 02 FF", binary.summary)
        assertEquals("01 02 FF", binary.hex)

        val empty = GattValueDecoder.decode(vendorUuid, ByteArray(0))
        assertEquals("(empty)", empty.summary)
        assertEquals("", empty.hex)
    }

    @Test
    fun `short malformed payloads fall back instead of throwing`() {
        val batteryMissing = GattValueDecoder.decode(batteryUuid, ByteArray(0))
        assertEquals("(empty)", batteryMissing.summary)
        val tempShort = GattValueDecoder.decode(temperatureUuid, byteArrayOf(0x05))
        assertEquals("05", tempShort.summary)
        assertNull(GattValueDecoder.decodeUtf8(byteArrayOf(0xFF.toByte(), 0xFE.toByte())))
        assertEquals("hello", GattValueDecoder.decodeUtf8("hello".toByteArray()))
    }
}
