package com.redline.reprobe8.network

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkTlsTest {

    @Test
    fun `formats http status headers and tls certificate details`() {
        val heldCertificate = HeldCertificate.Builder()
            .commonName("probe.test")
            .addSubjectAlternativeName("localhost")
            .build()
        val serverCertificates = HandshakeCertificates.Builder()
            .heldCertificate(heldCertificate)
            .build()
        val clientCertificates = HandshakeCertificates.Builder()
            .addTrustedCertificate(heldCertificate.certificate)
            .build()
        val server = MockWebServer()
        server.useHttps(serverCertificates.sslSocketFactory(), false)
        server.start()
        val client = OkHttpClient.Builder()
            .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
            .build()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Server", "tls-test")
                    .setBody("ok"),
            )
            val url = server.url("/").toString()
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                val lines = NetworkResponseFormatter.formatHttpResponse(
                    url = url,
                    code = response.code,
                    message = response.message,
                    protocol = response.protocol.toString(),
                    headers = listOfNotNull(
                        response.header("server")?.let { "server" to it },
                        response.header("content-type")?.let { "content-type" to it },
                    ),
                    handshake = response.handshake,
                    scheme = "https",
                )
                assertTrue(lines.any { it.contains("Status: HTTP 200") })
                assertTrue(lines.any { it.startsWith("server: tls-test") })
                assertTrue(lines.any { it.startsWith("TLS:") && it.contains("TLS") })
                assertTrue(lines.any { it.startsWith("Subject:") && it.contains("CN=probe.test") })
                assertTrue(lines.any { it.startsWith("Issuer:") && it.contains("CN=probe.test") })
                assertTrue(lines.any { it.startsWith("Valid until:") })
            }
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
            server.shutdown()
        }
    }
}
