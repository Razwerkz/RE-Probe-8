package com.redline.reprobe8.network

import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkToolkitModelsTest {

    @Test
    fun `banner formatter sanitizes ASCII and bounds hex`() {
        val bytes = "SSH-2.0-OpenSSH_9.0\r\n".toByteArray() + byteArrayOf(0x00, 0xFF.toByte())
        val ascii = BannerFormatter.ascii(bytes)
        assertTrue(ascii.startsWith("SSH-2.0-OpenSSH_9.0..."))
        assertTrue(ascii.endsWith(".."))

        val hex = BannerFormatter.hex(byteArrayOf(0x01, 0xAB.toByte(), 0x00), maxBytes = 2)
        assertEquals("01 AB …", hex)
    }

    @Test
    fun `port inventory formats fixed port list and wifi channel helpers`() {
        assertEquals("(none)", PortInventory.formatOpenPorts(emptyList()))
        assertEquals("22, 80, 443", PortInventory.formatOpenPorts(listOf(443, 22, 80)))
        assertTrue(PortInventory.DEFAULT_PORTS.contains(443))
        assertTrue(PortInventory.formatCheckedPorts().contains("8080"))

        assertEquals(6, WifiSurveyFormatter.channelForFrequency(2437))
        assertEquals(36, WifiSurveyFormatter.channelForFrequency(5180))
        assertEquals("2.4 GHz", WifiSurveyFormatter.bandLabel(2412))
        assertEquals("5 GHz", WifiSurveyFormatter.bandLabel(5180))
        assertEquals("6 GHz", WifiSurveyFormatter.bandLabel(5955))
    }

    @Test
    fun `TLS formatter includes subject issuer validity signature and SANs`() {
        val certificate = HeldCertificate.Builder()
            .commonName("example.test")
            .addSubjectAlternativeName("example.test")
            .addSubjectAlternativeName("127.0.0.1")
            .build()
            .certificate
        val lines = TlsCertificateFormatter.format(certificate, 1).joinToString("\n")
        assertTrue(lines.contains("Cert 1 subject:"))
        assertTrue(lines.contains("CN=example.test"))
        assertTrue(lines.contains("Cert 1 issuer:"))
        assertTrue(lines.contains("Cert 1 valid:"))
        assertTrue(lines.contains("Cert 1 signature:"))
        assertTrue(lines.contains("example.test"))
        assertTrue(lines.contains("127.0.0.1"))
    }
}
