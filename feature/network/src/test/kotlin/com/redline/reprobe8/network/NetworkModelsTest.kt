package com.redline.reprobe8.network

import org.junit.Assert.assertEquals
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
}
