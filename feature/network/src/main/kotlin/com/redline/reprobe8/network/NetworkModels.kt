package com.redline.reprobe8.network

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
