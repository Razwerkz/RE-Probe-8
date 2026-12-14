package com.redline.reprobe8.tether

import java.io.IOException
import java.net.Socket
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TetherServerTest {

    @Test
    fun `health endpoint returns ok json on loopback`() {
        val server = TetherServer(port = 0, snapshotProvider = { """{"mode":"SELF_DIAG"}""" })
        assertTrue(server.start())
        assertTrue(server.boundPort > 0)
        try {
            val response = request(server.boundPort, "GET", "/health")
            assertTrue(response.startsWith("HTTP/1.1 200 OK"))
            assertTrue(response.contains("""{"status":"ok","service":"reprobe8-tether"}"""))
            assertFalse(server.start())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `snapshot endpoint returns provider output and errors as 500 json`() {
        var providerValue = """{"mode":"SELF_DIAG","summary":"ok"}"""
        val server = TetherServer(port = 0, snapshotProvider = { providerValue })
        assertTrue(server.start())
        try {
            val response = request(server.boundPort, "GET", "/snapshot")
            assertTrue(response.startsWith("HTTP/1.1 200 OK"))
            assertTrue(response.contains("""{"mode":"SELF_DIAG","summary":"ok"}"""))

            providerValue = """{"mode":"USB"}"""
            assertTrue(request(server.boundPort, "GET", "/snapshot").contains("""{"mode":"USB"}"""))
        } finally {
            server.stop()
        }

        val failing = TetherServer(port = 0, snapshotProvider = { error("collector failed") })
        assertTrue(failing.start())
        try {
            val response = request(failing.boundPort, "GET", "/snapshot")
            assertTrue(response.startsWith("HTTP/1.1 500"))
            assertTrue(response.contains("snapshot unavailable"))
        } finally {
            failing.stop()
        }
    }

    @Test
    fun `rejects unknown paths and non get methods`() {
        val server = TetherServer(port = 0, snapshotProvider = { "{}" })
        assertTrue(server.start())
        try {
            val notFound = request(server.boundPort, "GET", "/missing")
            assertTrue(notFound.startsWith("HTTP/1.1 404"))
            val methodNotAllowed = request(server.boundPort, "POST", "/health")
            assertTrue(methodNotAllowed.startsWith("HTTP/1.1 405"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun `stop closes the loopback listener`() {
        val server = TetherServer(port = 0, snapshotProvider = { "{}" })
        assertTrue(server.start())
        val port = server.boundPort
        server.stop()
        assertFalse(server.isRunning)
        try {
            request(port, "GET", "/health")
            fail("expected connection failure after stop")
        } catch (_: IOException) {
            // Expected: listener closed.
        }
    }

    private fun request(port: Int, method: String, path: String): String {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 3_000
            val request = "$method $path HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(request.toByteArray(Charsets.US_ASCII))
                flush()
            }
            return socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
    }
}
