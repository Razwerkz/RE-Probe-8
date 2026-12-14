package com.redline.reprobe8.network

import java.security.cert.X509Certificate
import okhttp3.Handshake

object NetworkResponseFormatter {
    fun formatHttpResponse(
        url: String,
        code: Int,
        message: String,
        protocol: String,
        headers: List<Pair<String, String>>,
        handshake: Handshake?,
        scheme: String,
    ): List<String> {
        val lines = mutableListOf(
            "URL: $url",
            "Status: HTTP $code $message",
            "Protocol: $protocol",
        )
        headers.forEach { (name, value) ->
            lines += "$name: $value"
        }
        if (handshake != null) {
            lines += "TLS: ${handshake.tlsVersion} / ${handshake.cipherSuite}"
            val certificate = handshake.peerCertificates.firstOrNull() as? X509Certificate
            if (certificate != null) {
                lines += "Subject: ${certificate.subjectDN.name}"
                lines += "Issuer: ${certificate.issuerDN.name}"
                lines += "Valid until: ${certificate.notAfter}"
            }
        } else if (scheme == "https") {
            lines += "TLS: no peer certificate"
        }
        return lines
    }
}
