package com.redline.reprobe8.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkModelsTest {

    @Test
    fun `parses host port targets`() {
        assertEquals(HostPort("127.0.0.1", 8080), NetworkTargetParser.parseHostPort("127.0.0.1:8080").getOrThrow())
        assertEquals(HostPort("example.local", 80), NetworkTargetParser.parseHostPort("example.local").getOrThrow())
        assertEquals(HostPort("localhost", 443), NetworkTargetParser.parseHostPort("localhost", defaultPort = 443).getOrThrow())
    }

    @Test
    fun `rejects blank hosts and invalid ports`() {
        assertTrue(NetworkTargetParser.parseHostPort("").isFailure)
        assertTrue(NetworkTargetParser.parseHostPort(" :80").isFailure)
        assertTrue(NetworkTargetParser.parseHostPort("host:0").isFailure)
        assertTrue(NetworkTargetParser.parseHostPort("host:70000").isFailure)
        assertTrue(NetworkTargetParser.parseHostPort("host:abc").isFailure)
    }

    @Test
    fun `formats host and port with bare ipv6 addresses bracketed`() {
        assertEquals("127.0.0.1:8080", formatHostPortText("127.0.0.1", "8080"))
        assertEquals("example.local:443", formatHostPortText(" example.local ", "443"))
        assertEquals("[::1]:8080", formatHostPortText("::1", "8080"))
        assertEquals("[fe80::1]:80", formatHostPortText(" fe80::1 ", "80"))
        assertEquals("[2001:db8::1]:443", formatHostPortText("[2001:db8::1]", "443"))
    }

    @Test
    fun `parses ssdp responses with case insensitive headers`() {
        val response = SsdpParser.parse(
            "HTTP/1.1 200 OK\r\n" +
                "CACHE-CONTROL: max-age=120\r\n" +
                "LOCATION: http://192.168.1.20:8080/desc.xml\r\n" +
                "ST: upnp:rootdevice\r\n" +
                "USN: uuid:abc::upnp:rootdevice\r\n\r\n",
        )!!
        assertEquals("HTTP/1.1 200 OK", response.statusLine)
        assertEquals("upnp:rootdevice", response.headers["st"])
        assertEquals("http://192.168.1.20:8080/desc.xml", response.headers["location"])
        assertEquals("uuid:abc::upnp:rootdevice", response.headers["usn"])
    }

    @Test
    fun `rejects malformed ssdp packets`() {
        assertNull(SsdpParser.parse(""))
        assertNull(SsdpParser.parse("NOTIFY * HTTP/1.1\r\nHOST: x\r\n"))
        assertNull(SsdpParser.parse("HTTP/1.1 404 Not Found\r\nST: x\r\n"))
    }

    @Test
    fun `parses and validates mac addresses for wake on lan`() {
        assertEquals("AA:BB:CC:DD:EE:FF", WakeOnLan.normalizeMac("aa:bb:cc:dd:ee:ff"))
        assertEquals("AA:BB:CC:DD:EE:FF", WakeOnLan.normalizeMac("AA-BB-CC-DD-EE-FF"))
        assertEquals("AA:BB:CC:DD:EE:FF", WakeOnLan.normalizeMac("aabbccddeeff"))
        assertTrue(WakeOnLan.isValidMac("00:11:22:33:44:55"))
        assertFalse(WakeOnLan.isValidMac(""))
        assertFalse(WakeOnLan.isValidMac("AA:BB:CC"))
        assertFalse(WakeOnLan.isValidMac("GG:BB:CC:DD:EE:FF"))
        assertFalse(WakeOnLan.isValidMac("AA:BB:CC:DD:EE:100"))
        assertNull(WakeOnLan.buildMagicPacket("not-a-mac"))
    }

    @Test
    fun `builds a 102 byte wake on lan magic packet`() {
        val mac = WakeOnLan.parseMac("AA:BB:CC:DD:EE:FF")!!
        val packet = WakeOnLan.buildMagicPacket("AA:BB:CC:DD:EE:FF")!!

        assertEquals(102, packet.size)
        assertEquals(102, WakeOnLan.MAGIC_PACKET_LENGTH)
        assertTrue(packet.take(6).all { (it.toInt() and 0xFF) == 0xFF })
        for (repeatIndex in 0 until 16) {
            val offset = 6 + repeatIndex * 6
            for (byteIndex in 0 until 6) {
                assertEquals(mac[byteIndex], packet[offset + byteIndex])
            }
        }
    }

    @Test
    fun `validates subnet prefix and enumerates host addresses for a 24 sweep`() {
        assertEquals("192.168.1", LanSweep.subnetPrefix24("192.168.1"))
        assertEquals("192.168.1", LanSweep.subnetPrefix24("192.168.1.0/24"))
        assertEquals("192.168.1", LanSweep.subnetPrefix24("192.168.1.42"))
        assertNull(LanSweep.subnetPrefix24("192.168.1.0/16"))
        assertNull(LanSweep.subnetPrefix24("192.168"))
        assertNull(LanSweep.subnetPrefix24("192.168.1.999"))
        assertNull(LanSweep.subnetPrefix24("abc.1.1"))

        val hosts = LanSweep.hostsForPrefix24("10.0.5")!!
        assertEquals(254, hosts.size)
        assertEquals("10.0.5.1", hosts.first())
        assertEquals("10.0.5.254", hosts.last())
        assertTrue(LanSweep.PORTS.containsAll(listOf(80, 443, 22, 445, 8080)))
        assertEquals(10_000L, LanSweep.SWEEP_TIMEOUT_MS)
    }

    @Test
    fun `decodes mdns txt attributes and formats endpoint resolution lines`() {
        val txt = decodeMdnsTxt(
            mapOf(
                "path" to "/api".toByteArray(),
                "note" to "line1\nline2".toByteArray(),
                "raw" to byteArrayOf(0x01, 0x41),
            ),
        )
        assertEquals("/api", txt["path"])
        assertEquals("line1 line2", txt["note"])
        assertEquals(".A", txt["raw"])

        val lines = formatMdnsServiceLines(
            MdnsServiceEndpoint(
                serviceName = "Probe 8",
                serviceType = "_http._tcp.",
                addresses = listOf("192.168.1.5", "fe80::1"),
                port = 8080,
                txt = mapOf("path" to "/api", "model" to "X1"),
                resolved = true,
            ),
        )
        assertTrue(lines.any { it.contains("Probe 8") && it.contains("_http._tcp.") })
        assertTrue(lines.any { it.contains("Host: 192.168.1.5") })
        assertTrue(lines.any { it.contains("192.168.1.5") && it.contains("fe80::1") })
        assertTrue(lines.any { it.contains("Port: 8080") })
        assertTrue(lines.any { it.contains("TXT model=X1") })
        assertTrue(lines.any { it.contains("TXT path=/api") })

        val unresolved = formatMdnsServiceLines(
            MdnsServiceEndpoint(
                serviceName = "Mystery",
                serviceType = "_ssh._tcp.",
                addresses = emptyList(),
                port = 0,
                txt = emptyMap(),
                resolved = false,
            ),
        )
        assertTrue(unresolved.any { it.contains("Host: unresolved") })
        assertTrue(unresolved.any { it.contains("Port: unknown") })
        assertTrue(unresolved.any { it.contains("Resolution: failed") })
    }
}
