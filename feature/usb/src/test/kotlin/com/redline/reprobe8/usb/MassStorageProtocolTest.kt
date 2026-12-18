package com.redline.reprobe8.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MassStorageProtocolTest {

    @Test
    fun `builds inquiry cbw with little endian fields`() {
        val cbw = MassStorageProtocol.buildInquiryCbw(tag = 0x12345678)

        assertEquals(31, cbw.size)
        assertArrayEquals(
            byteArrayOf(0x55, 0x53, 0x42, 0x43),
            cbw.copyOfRange(0, 4),
        )
        assertArrayEquals(byteArrayOf(0x78, 0x56, 0x34, 0x12), cbw.copyOfRange(4, 8))
        assertArrayEquals(byteArrayOf(36, 0, 0, 0), cbw.copyOfRange(8, 12))
        assertEquals(0x80.toByte(), cbw[12])
        assertEquals(0, cbw[13].toInt())
        assertEquals(6, cbw[14].toInt())
        assertArrayEquals(
            byteArrayOf(0x12, 0x00, 0x00, 0x00, 0x24, 0x00),
            cbw.copyOfRange(15, 21),
        )
    }

    @Test
    fun `builds read capacity cbw`() {
        val cbw = MassStorageProtocol.buildReadCapacityCbw(tag = 7)
        assertArrayEquals(byteArrayOf(7, 0, 0, 0), cbw.copyOfRange(4, 8))
        assertArrayEquals(byteArrayOf(8, 0, 0, 0), cbw.copyOfRange(8, 12))
        assertEquals(10, cbw[14].toInt())
        assertArrayEquals(
            byteArrayOf(0x25, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            cbw.copyOfRange(15, 25),
        )
    }

    @Test
    fun `parses csw`() {
        val csw = ByteArray(13)
        littleEndian(csw, 0, 0x53425355)
        littleEndian(csw, 4, 0x12345678)
        littleEndian(csw, 8, 0)
        csw[12] = 0

        val parsed = MassStorageProtocol.parseCsw(csw)
        assertEquals(0x53425355, parsed.signature)
        assertEquals(0x12345678, parsed.tag)
        assertEquals(0, parsed.status)
    }

    @Test
    fun `parses inquiry text fields`() {
        val data = ByteArray(36)
        "SanDisk".toByteArray().copyInto(data, 8)
        "Ultra USB".toByteArray().copyInto(data, 16)
        "1.00".toByteArray().copyInto(data, 32)

        val inquiry = MassStorageProtocol.parseInquiry(data)
        assertEquals("SanDisk", inquiry.vendor)
        assertEquals("Ultra USB", inquiry.product)
        assertEquals("1.00", inquiry.revision)
    }

    @Test
    fun `parses read capacity and computes byte capacity`() {
        val data = ByteArray(8)
        bigEndian(data, 0, 1000)
        bigEndian(data, 4, 512)

        val capacity = MassStorageProtocol.parseReadCapacity(data)
        assertEquals(1000L, capacity.lastLba)
        assertEquals(512L, capacity.blockSize)
        assertEquals(1001L * 512L, capacity.capacityBytes)
    }

    @Test
    fun `rejects invalid csw signature or tag`() {
        val badSignature = ByteArray(13)
        littleEndian(badSignature, 0, 0x11111111)
        littleEndian(badSignature, 4, 42)
        assertTrue(runCatching { MassStorageProtocol.parseCsw(badSignature) }.isFailure)

        val valid = ByteArray(13)
        littleEndian(valid, 0, 0x53425355)
        littleEndian(valid, 4, 42)
        assertTrue(runCatching { MassStorageProtocol.parseCsw(valid, expectedTag = 99) }.isFailure)
        assertTrue(runCatching { MassStorageProtocol.parseCsw(valid, expectedTag = 42) }.isSuccess)
    }

    @Test
    fun `accepts short inquiry response when residue matches remaining length`() {
        val full = ByteArray(36)
        "SanDisk".toByteArray().copyInto(full, 8)
        "Ultra USB".toByteArray().copyInto(full, 16)
        "1.00".toByteArray().copyInto(full, 32)

        val parsedFull = MassStorageProtocol.parseInquiryWithResidue(full, residue = 0)
        assertNotNull(parsedFull)
        assertEquals("SanDisk", parsedFull!!.vendor)

        val short = full.copyOf(34)
        val parsedShort = MassStorageProtocol.parseInquiryWithResidue(short, residue = 2)
        assertNotNull(parsedShort)
        assertEquals("SanDisk", parsedShort!!.vendor)
        assertEquals("Ultra USB", parsedShort.product)

        assertNull(MassStorageProtocol.parseInquiryWithResidue(short, residue = 1))
        assertNull(MassStorageProtocol.parseInquiryWithResidue(short, residue = 0))
        assertNull(MassStorageProtocol.parseInquiryWithResidue(short, residue = 4))
    }

    @Test
    fun `formats mass storage lines with unavailable capacity fallback`() {
        val inquiry = MscInquiry(vendor = "SanDisk", product = "Ultra USB", revision = "1.00")

        val unavailable = formatMassStorageProbeLines("SanDisk Ultra USB", inquiry, capacity = null)
        assertTrue(unavailable.contains("Device: SanDisk Ultra USB"))
        assertTrue(unavailable.contains("Vendor: SanDisk"))
        assertTrue(unavailable.contains("Product: Ultra USB"))
        assertTrue(unavailable.contains("Revision: 1.00"))
        assertTrue(unavailable.contains("Capacity: unavailable / no media"))
        assertTrue(unavailable.any { it.startsWith("Read-only:") })

        val capacity = MscCapacity(lastLba = 1000L, blockSize = 512L)
        val withCapacity = formatMassStorageProbeLines("SanDisk Ultra USB", inquiry, capacity)
        assertTrue(withCapacity.contains("Last LBA: 1000"))
        assertTrue(withCapacity.contains("Block size: 512 bytes"))
        assertTrue(withCapacity.contains("Capacity: 500.5 KiB"))
        assertFalse(withCapacity.contains("Capacity: unavailable / no media"))
    }

    @Test
    fun `rejects malformed csw and capacity`() {
        assertTrue(runCatching { MassStorageProtocol.parseCsw(ByteArray(4)) }.isFailure)
        assertTrue(runCatching { MassStorageProtocol.parseReadCapacity(ByteArray(4)) }.isFailure)
    }

    private fun littleEndian(buffer: ByteArray, offset: Int, value: Int) {
        buffer[offset] = (value and 0xFF).toByte()
        buffer[offset + 1] = ((value shr 8) and 0xFF).toByte()
        buffer[offset + 2] = ((value shr 16) and 0xFF).toByte()
        buffer[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun bigEndian(buffer: ByteArray, offset: Int, value: Int) {
        buffer[offset] = ((value shr 24) and 0xFF).toByte()
        buffer[offset + 1] = ((value shr 16) and 0xFF).toByte()
        buffer[offset + 2] = ((value shr 8) and 0xFF).toByte()
        buffer[offset + 3] = (value and 0xFF).toByte()
    }
}
