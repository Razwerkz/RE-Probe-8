package com.redline.reprobe8.usb

import java.util.Locale

data class Ep0ControlInRequest(
    val bmRequestType: Int,
    val bRequest: Int,
    val wValue: Int,
    val wIndex: Int,
    val wLength: Int,
)

data class ControlInPreset(
    val label: String,
    val request: Ep0ControlInRequest,
)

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

    fun parseControlNumber(text: String): Result<Int> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Value is empty."))
        val parsed = if (trimmed.startsWith("0x", ignoreCase = true)) {
            trimmed.substring(2).toIntOrNull(16)
        } else {
            trimmed.toIntOrNull(10)
        }
        if (parsed == null || parsed < 0) {
            return Result.failure(IllegalArgumentException("Enter a non-negative decimal or 0x-prefixed hex value."))
        }
        return Result.success(parsed)
    }

    fun validateControlIn(request: Ep0ControlInRequest): Result<Ep0ControlInRequest> {
        if (request.bmRequestType !in 0..0xFF || request.bmRequestType and 0x80 == 0) {
            return Result.failure(
                IllegalArgumentException("Only read-only IN requests are allowed (bmRequestType bit 7 must be set)."),
            )
        }
        if (request.bRequest !in 0..0xFF) {
            return Result.failure(IllegalArgumentException("bRequest must be 0..255."))
        }
        if (request.wValue !in 0..0xFFFF) {
            return Result.failure(IllegalArgumentException("wValue must be 0..65535."))
        }
        if (request.wIndex !in 0..0xFFFF) {
            return Result.failure(IllegalArgumentException("wIndex must be 0..65535."))
        }
        if (request.wLength !in 1..4096) {
            return Result.failure(IllegalArgumentException("wLength must be 1..4096 bytes."))
        }
        return Result.success(request)
    }

    fun controlInPresets(): List<ControlInPreset> = listOf(
        ControlInPreset(
            label = "GET_DESCRIPTOR: Device",
            request = Ep0ControlInRequest(
                bmRequestType = 0x80,
                bRequest = 0x06,
                wValue = 0x0100,
                wIndex = 0,
                wLength = 18,
            ),
        ),
        ControlInPreset(
            label = "GET_DESCRIPTOR: String 0",
            request = Ep0ControlInRequest(
                bmRequestType = 0x80,
                bRequest = 0x06,
                wValue = 0x0300,
                wIndex = 0,
                wLength = 255,
            ),
        ),
        ControlInPreset(
            label = "GET_DESCRIPTOR: HID Report",
            request = Ep0ControlInRequest(
                bmRequestType = 0x81,
                bRequest = 0x06,
                wValue = 0x2200,
                wIndex = 0,
                wLength = 4096,
            ),
        ),
    )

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
