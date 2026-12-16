package com.redline.reprobe8.network

import java.security.cert.X509Certificate
import java.util.Locale

object BannerFormatter {
    fun ascii(bytes: ByteArray, maxBytes: Int = 512): String {
        val limit = minOf(bytes.size, maxBytes.coerceAtLeast(0))
        return buildString(limit) {
            for (i in 0 until limit) {
                val value = bytes[i].toInt() and 0xFF
                append(if (value in 0x20..0x7E) value.toChar() else '.')
            }
        }
    }

    fun hex(bytes: ByteArray, maxBytes: Int = 128): String {
        val limit = minOf(bytes.size, maxBytes.coerceAtLeast(0))
        val text = (0 until limit).joinToString(" ") {
            String.format(Locale.US, "%02X", bytes[it].toInt() and 0xFF)
        }
        return if (bytes.size > limit) "$text …" else text
    }
}

object TlsCertificateFormatter {
    fun format(cert: X509Certificate, index: Int): List<String> {
        val sans = runCatching {
            cert.subjectAlternativeNames
                ?.flatten()
                ?.mapNotNull { it?.toString() }
                ?.filter { it.isNotBlank() }
                ?.joinToString(", ")
                .orEmpty()
        }.getOrDefault("")
        return listOf(
            "Cert $index subject: ${cert.subjectX500Principal.name}",
            "Cert $index issuer: ${cert.issuerX500Principal.name}",
            "Cert $index valid: ${cert.notBefore.toInstant()} .. ${cert.notAfter.toInstant()}",
            "Cert $index serial: ${cert.serialNumber.toString(16)}",
            "Cert $index signature: ${cert.sigAlgName}",
            "Cert $index SANs: ${sans.ifBlank { "(none)" }}",
        )
    }
}

object PortInventory {
    val DEFAULT_PORTS: List<Int> = listOf(
        21, 22, 23, 25, 53, 80, 110, 143, 443, 445, 993, 995, 1433,
        1883, 3306, 3389, 5432, 5900, 6379, 8080, 8443, 27017,
    )

    fun formatOpenPorts(openPorts: List<Int>): String =
        openPorts.sorted().joinToString(", ").ifBlank { "(none)" }

    fun formatCheckedPorts(): String = DEFAULT_PORTS.joinToString(", ")
}
