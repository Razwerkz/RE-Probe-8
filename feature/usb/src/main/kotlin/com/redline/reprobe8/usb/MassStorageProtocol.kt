package com.redline.reprobe8.usb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

data class MscCsw(
    val signature: Int,
    val tag: Int,
    val residue: Int,
    val status: Int,
)

data class MscInquiry(
    val vendor: String,
    val product: String,
    val revision: String,
)

data class MscCapacity(
    val lastLba: Long,
    val blockSize: Long,
) {
    val capacityBytes: Long get() = (lastLba + 1L) * blockSize
}

/**
 * Minimal read-only USB Mass Storage Bulk-Only Transport helpers.
 * Only INQUIRY and READ CAPACITY are implemented; no READ/WRITE media commands.
 */
object MassStorageProtocol {
    private const val CBW_SIGNATURE = 0x43425355
    private const val CSW_SIGNATURE = 0x53425355
    private const val INQUIRY_RESPONSE_LENGTH = 36

    private val INQUIRY_CDB = byteArrayOf(0x12, 0x00, 0x00, 0x00, 0x24, 0x00)
    private val READ_CAPACITY_CDB = byteArrayOf(0x25, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)

    fun buildInquiryCbw(tag: Int, lun: Int = 0): ByteArray =
        buildCbw(tag = tag, transferLength = INQUIRY_RESPONSE_LENGTH, lun = lun, cdb = INQUIRY_CDB)

    fun buildReadCapacityCbw(tag: Int, lun: Int = 0): ByteArray =
        buildCbw(tag = tag, transferLength = 8, lun = lun, cdb = READ_CAPACITY_CDB)

    fun parseCsw(bytes: ByteArray, expectedTag: Int? = null): MscCsw {
        require(bytes.size >= 13) { "CSW must be at least 13 bytes" }
        val buffer = ByteBuffer.wrap(bytes, 0, 13).order(ByteOrder.LITTLE_ENDIAN)
        val csw = MscCsw(
            signature = buffer.int,
            tag = buffer.int,
            residue = buffer.int,
            status = bytes[12].toInt() and 0xFF,
        )
        require(csw.signature == CSW_SIGNATURE) { "Invalid CSW signature" }
        if (expectedTag != null) {
            require(csw.tag == expectedTag) { "CSW tag does not match CBW tag" }
        }
        return csw
    }

    fun parseInquiry(data: ByteArray): MscInquiry {
        require(data.size >= INQUIRY_RESPONSE_LENGTH) { "INQUIRY response must be at least 36 bytes" }
        return MscInquiry(
            vendor = String(data, 8, 8, Charsets.US_ASCII).trimAsciiField(),
            product = String(data, 16, 16, Charsets.US_ASCII).trimAsciiField(),
            revision = String(data, 32, 4, Charsets.US_ASCII).trimAsciiField(),
        )
    }

    /**
     * Accepts a full 36-byte INQUIRY response, or a short response whose
     * received length matches `36 - csw.residue`. Missing trailing bytes are
     * padded with NULs so the fixed ASCII fields can still be parsed.
     */
    fun parseInquiryWithResidue(data: ByteArray, residue: Int): MscInquiry? {
        if (residue < 0 || residue >= INQUIRY_RESPONSE_LENGTH) return null
        val expectedLength = INQUIRY_RESPONSE_LENGTH - residue
        if (data.size != expectedLength) return null
        val padded = if (data.size == INQUIRY_RESPONSE_LENGTH) {
            data
        } else {
            data.copyOf(INQUIRY_RESPONSE_LENGTH)
        }
        return runCatching { parseInquiry(padded) }.getOrNull()
    }

    fun parseReadCapacity(data: ByteArray): MscCapacity {
        require(data.size >= 8) { "READ CAPACITY response must be 8 bytes" }
        val buffer = ByteBuffer.wrap(data, 0, 8).order(ByteOrder.BIG_ENDIAN)
        val lastLba = buffer.int.toLong() and 0xFFFFFFFFL
        val blockSize = buffer.int.toLong() and 0xFFFFFFFFL
        return MscCapacity(lastLba = lastLba, blockSize = blockSize)
    }

    private fun String.trimAsciiField(): String = trim { it == '\u0000' || it.isWhitespace() }

    private fun buildCbw(tag: Int, transferLength: Int, lun: Int, cdb: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocate(31).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(CBW_SIGNATURE)
        buffer.putInt(tag)
        buffer.putInt(transferLength)
        buffer.put(0x80.toByte())
        buffer.put((lun and 0x0F).toByte())
        buffer.put(cdb.size.toByte())
        buffer.put(cdb)
        while (buffer.position() < 31) buffer.put(0)
        return buffer.array()
    }
}

fun formatMassStorageProbeLines(
    deviceLabel: String,
    inquiry: MscInquiry,
    capacity: MscCapacity?,
): List<String> {
    val capacityLines = if (capacity != null) {
        listOf(
            "Last LBA: ${capacity.lastLba}",
            "Block size: ${capacity.blockSize} bytes",
            "Capacity: ${formatMassStorageBytes(capacity.capacityBytes)}",
        )
    } else {
        listOf("Capacity: unavailable / no media")
    }
    return listOf(
        "Device: $deviceLabel",
        "Vendor: ${inquiry.vendor}",
        "Product: ${inquiry.product}",
        "Revision: ${inquiry.revision}",
    ) + capacityLines + listOf(
        "Read-only: only INQUIRY and READ CAPACITY were sent; no media blocks were read or written.",
    )
}

private fun formatMassStorageBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L ->
        String.format(Locale.US, "%.1f GiB", bytes / (1024.0 * 1024.0 * 1024.0))

    bytes >= 1024L * 1024L ->
        String.format(Locale.US, "%.1f MiB", bytes / (1024.0 * 1024.0))

    bytes >= 1024L -> String.format(Locale.US, "%.1f KiB", bytes / 1024.0)
    else -> "$bytes bytes"
}
