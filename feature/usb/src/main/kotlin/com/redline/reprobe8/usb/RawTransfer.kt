package com.redline.reprobe8.usb

import java.util.Locale

object RawTransfer {

    fun parseHexPayload(text: String): Result<ByteArray> {
        val cleaned = text
            .trim()
            .replace("0x", "", ignoreCase = true)
            .replace(Regex("[\\s,;:_-]"), "")
        if (cleaned.isEmpty()) return Result.failure(IllegalArgumentException("Payload is empty."))
        if (!cleaned.matches(Regex("[0-9a-fA-F]+"))) {
            return Result.failure(IllegalArgumentException("Payload contains non-hex characters."))
        }
        if (cleaned.length % 2 != 0) {
            return Result.failure(IllegalArgumentException("Hex payload must have an even number of digits."))
        }
        val bytes = ByteArray(cleaned.length / 2) { index ->
            cleaned.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return Result.success(bytes)
    }

    fun isSupportedEndpoint(endpoint: UsbEndpointDescriptor): Boolean =
        endpoint.type.equals("BULK", ignoreCase = true) ||
            endpoint.type.equals("INTERRUPT", ignoreCase = true)

    fun describeTransfer(endpoint: UsbEndpointDescriptor, payload: ByteArray): String = String.format(
        Locale.US,
        "%s EP 0x%02X %s %d bytes",
        endpoint.direction,
        endpoint.address and 0xFF,
        endpoint.type,
        payload.size,
    )
}
