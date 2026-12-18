package com.redline.reprobe8.network

import java.io.IOException
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NetworkTlsTest {

    @Test
    fun `tls helpers identify ip literals server names and key exchange auth types`() {
        assertTrue(isIpLiteral("127.0.0.1"))
        assertTrue(isIpLiteral("::1"))
        assertTrue(isIpLiteral("[2001:db8::1]"))
        assertFalse(isIpLiteral("example.test"))

        assertNull(tlsServerNameFor("127.0.0.1"))
        assertNull(tlsServerNameFor("::1"))
        assertEquals("example.test", tlsServerNameFor("example.test")?.asciiName)

        assertEquals(
            "ECDHE_RSA",
            tlsAuthType("TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256", "RSA"),
        )
        assertEquals(
            "ECDHE_ECDSA",
            tlsAuthType("TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256", "EC"),
        )
        assertEquals("RSA", tlsAuthType("TLS_RSA_WITH_AES_128_CBC_SHA", "RSA"))
        assertEquals("ECDHE_ECDSA", tlsAuthType("TLS_AES_128_GCM_SHA256", "EC"))
    }

    @Test
    fun `self signed self inspection notice is emitted only for opt in https`() {
        assertEquals(
            "TLS verification: BYPASSED (self-signed inspection mode)",
            tlsVerificationNotice(scheme = "https", allowSelfSigned = true),
        )
        assertNull(tlsVerificationNotice(scheme = "https", allowSelfSigned = false))
        assertNull(tlsVerificationNotice(scheme = "http", allowSelfSigned = true))
    }

    @Test
    fun `tls server name application mutates and preserves existing ssl parameters`() {
        val parameters = SSLParameters().apply {
            endpointIdentificationAlgorithm = "HTTPS"
            needClientAuth = true
        }

        val updated = withTlsServerName(parameters, SNIHostName("example.test"))

        assertSame(parameters, updated)
        assertEquals("HTTPS", updated.endpointIdentificationAlgorithm)
        assertTrue(updated.needClientAuth)
        assertEquals(listOf(SNIHostName("example.test")), updated.serverNames)
    }

    @Test
    fun `self signed http tls inspection is opt in`() {
        val heldCertificate = HeldCertificate.Builder()
            .commonName("localhost")
            .addSubjectAlternativeName("localhost")
            .build()
        val serverCertificates = HandshakeCertificates.Builder()
            .heldCertificate(heldCertificate)
            .build()
        val server = MockWebServer()
        server.useHttps(serverCertificates.sslSocketFactory(), false)
        server.start()
        val url = server.url("/").toString()
        val strictClient = buildHttpTlsClient(timeoutMs = 2_000, allowSelfSigned = false)
        val inspectionClient = buildHttpTlsClient(timeoutMs = 2_000, allowSelfSigned = true)
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            try {
                strictClient.newCall(Request.Builder().url(url).build()).execute().use { }
                fail("strict client should reject a self-signed certificate")
            } catch (_: IOException) {
                // Expected TLS validation failure without opt-in inspection.
            }
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            inspectionClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                assertEquals(200, response.code)
            }
        } finally {
            strictClient.connectionPool.evictAll()
            strictClient.dispatcher.executorService.shutdown()
            inspectionClient.connectionPool.evictAll()
            inspectionClient.dispatcher.executorService.shutdown()
            server.shutdown()
        }
    }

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
