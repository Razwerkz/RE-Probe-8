package com.redline.reprobe8.bluetooth

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

data class DecodedGattValue(
    val summary: String,
    val hex: String,
)

object GattValueDecoder {
    private val shortUuidRegex = Regex(
        "^0000([0-9a-f]{4})-0000-1000-8000-00805f9b34fb$",
        RegexOption.IGNORE_CASE,
    )

    fun decode(uuid: String, value: ByteArray): DecodedGattValue {
        val hex = formatHex(value)
        val summary = when (shortCode(uuid)) {
            "2a19" -> if (value.isNotEmpty()) {
                "${value[0].toInt() and 0xFF}%"
            } else {
                fallback(value, hex)
            }

            "2a00", "2a24", "2a29" -> decodeUtf8(value) ?: fallback(value, hex)
            "2a6e" -> decodeTemperature(value) ?: fallback(value, hex)
            else -> fallback(value, hex)
        }
        return DecodedGattValue(summary = summary, hex = hex)
    }

    fun formatHex(value: ByteArray): String =
        value.joinToString(" ") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }

    fun decodeUtf8(value: ByteArray): String? {
        val text = value.toString(Charsets.UTF_8).trimEnd('\u0000')
        if (text.isEmpty() || text.contains('\uFFFD')) return null
        val hasControl = text.any { ch ->
            ch.isISOControl() && ch != '\t' && ch != '\n' && ch != '\r'
        }
        if (hasControl) return null
        return text.trim().takeIf { it.isNotEmpty() }
    }

    private fun decodeTemperature(value: ByteArray): String? {
        if (value.size < 2) return null
        val raw = ByteBuffer.wrap(value, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
        return String.format(Locale.US, "%.2f °C", raw / 100.0)
    }

    private fun fallback(value: ByteArray, hex: String): String {
        if (value.isEmpty()) return "(empty)"
        val text = decodeUtf8(value)
        return if (text != null) "$text · $hex" else hex
    }

    private fun shortCode(uuid: String): String? {
        val trimmed = uuid.trim()
        shortUuidRegex.matchEntire(trimmed)?.let { match ->
            return match.groupValues[1].lowercase()
        }
        if (trimmed.length == 4 && trimmed.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            return trimmed.lowercase()
        }
        return null
    }
}
