package com.redline.reprobe8.network

import java.util.Locale

data class HostPort(val host: String, val port: Int)

fun formatHostPortText(host: String, port: String): String {
    val trimmedHost = host.trim()
    val hostPart = if (trimmedHost.contains(':') && !trimmedHost.startsWith("[")) {
        "[$trimmedHost]"
    } else {
        trimmedHost
    }
    return "$hostPart:$port"
}

object NetworkTargetParser {
    fun parseHostPort(text: String, defaultPort: Int = 80): Result<HostPort> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Host is empty."))
        val host: String
        val portText: String?
        if (trimmed.startsWith("[")) {
            val close = trimmed.indexOf(']')
            if (close < 0) return Result.failure(IllegalArgumentException("Unclosed IPv6 address."))
            host = trimmed.substring(1, close)
            val suffix = trimmed.substring(close + 1)
            portText = when {
                suffix.isEmpty() -> null
                suffix.startsWith(":") -> suffix.substring(1)
                else -> return Result.failure(IllegalArgumentException("Unexpected text after IPv6 address."))
            }
        } else {
            val colonCount = trimmed.count { it == ':' }
            when (colonCount) {
                0 -> {
                    host = trimmed
                    portText = null
                }
                1 -> {
                    val index = trimmed.lastIndexOf(':')
                    host = trimmed.substring(0, index).trim()
                    portText = trimmed.substring(index + 1).trim()
                }
                else -> {
                    host = trimmed
                    portText = null
                }
            }
        }
        if (host.isBlank()) return Result.failure(IllegalArgumentException("Host is empty."))
        val port = if (portText == null) {
            defaultPort
        } else {
            portText.toIntOrNull()
                ?: return Result.failure(IllegalArgumentException("Port is not a number."))
        }
        if (port !in 1..65535) {
            return Result.failure(IllegalArgumentException("Port must be 1..65535."))
        }
        return Result.success(HostPort(host, port))
    }
}

data class SsdpResponse(
    val statusLine: String,
    val headers: Map<String, String>,
)

object SsdpParser {
    fun parse(packet: String): SsdpResponse? {
        val lines = packet
            .replace("\r\n", "\n")
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val statusLine = lines.first()
        val upper = statusLine.uppercase()
        if (!upper.startsWith("HTTP/1.1 200") && !upper.startsWith("HTTP/1.0 200")) return null
        val headers = LinkedHashMap<String, String>()
        lines.drop(1).forEach { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) return@forEach
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            if (key.isNotEmpty()) headers[key] = value
        }
        return SsdpResponse(statusLine = statusLine, headers = headers)
    }
}

data class MdnsServiceEndpoint(
    val serviceName: String,
    val serviceType: String,
    val addresses: List<String>,
    val port: Int,
    val txt: Map<String, String>,
    val resolved: Boolean,
)

fun decodeMdnsTxt(attributes: Map<String, ByteArray>): Map<String, String> =
    attributes.mapValues { (_, bytes) ->
        buildString(bytes.size) {
            bytes.toString(Charsets.UTF_8).forEach { ch ->
                when {
                    ch == '\n' || ch == '\r' || ch == '\t' -> append(' ')
                    ch.code < 0x20 || ch.code == 0x7F -> append('.')
                    else -> append(ch)
                }
            }
        }
    }

fun formatMdnsServiceLines(service: MdnsServiceEndpoint): List<String> = buildList {
    add("SERVICE ${service.serviceName} · ${service.serviceType}")
    add("  Host: ${service.addresses.firstOrNull() ?: "unresolved"}")
    add("  Addresses: ${service.addresses.joinToString(", ").ifBlank { "(none)" }}")
    add("  Port: ${if (service.port > 0) service.port.toString() else "unknown"}")
    if (service.txt.isEmpty()) {
        add("  TXT: (none)")
    } else {
        service.txt.toSortedMap().forEach { (key, value) ->
            add("  TXT $key=$value")
        }
    }
    if (!service.resolved) {
        add("  Resolution: failed")
    }
}

object WakeOnLan {
    const val MAGIC_PACKET_LENGTH = 102

    fun parseMac(macText: String): ByteArray? {
        val trimmed = macText.trim()
        if (trimmed.isEmpty()) return null
        val bytes = if (
            trimmed.length == 12 &&
            trimmed.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
        ) {
            (0 until 12 step 2).map { index ->
                trimmed.substring(index, index + 2).toIntOrNull(16)
            }
        } else {
            val parts = trimmed.split(':', '-', '.', ' ')
            if (parts.size != 6) return null
            parts.map { part ->
                if (part.length !in 1..2) return null
                part.toIntOrNull(16)
            }
        }
        if (bytes.any { it == null || it !in 0..255 }) return null
        return ByteArray(6) { index -> bytes[index]!!.toByte() }
    }

    fun isValidMac(macText: String): Boolean = parseMac(macText) != null

    fun normalizeMac(macText: String): String? = parseMac(macText)?.joinToString(":") { value ->
        String.format(Locale.US, "%02X", value.toInt() and 0xFF)
    }

    fun buildMagicPacket(macText: String): ByteArray? {
        val mac = parseMac(macText) ?: return null
        val packet = ByteArray(MAGIC_PACKET_LENGTH)
        for (index in 0 until 6) {
            packet[index] = 0xFF.toByte()
        }
        var offset = 6
        repeat(16) {
            for (index in 0 until 6) {
                packet[offset++] = mac[index]
            }
        }
        return packet
    }
}

object LanSweep {
    val PORTS: List<Int> = listOf(80, 443, 22, 445, 8080)
    const val SWEEP_TIMEOUT_MS = 10_000L
    const val CONNECT_TIMEOUT_MS = 250
    const val MAX_HOSTS = 254
    const val MAX_CONCURRENCY = 48

    fun subnetPrefix24(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.contains('/') && !trimmed.endsWith("/24")) return null
        val base = trimmed.removeSuffix("/24")
        val parts = base.split('.')
        if (parts.size !in 3..4) return null
        val octets = parts.map { part ->
            if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return null
            part.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
        }
        return octets.take(3).joinToString(".")
    }

    fun hostsForPrefix24(prefix: String): List<String>? {
        val normalized = subnetPrefix24(prefix) ?: return null
        return (1..MAX_HOSTS).map { host -> "$normalized.$host" }
    }
}
