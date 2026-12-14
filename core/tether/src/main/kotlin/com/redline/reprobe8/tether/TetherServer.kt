package com.redline.reprobe8.tether

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Loopback-only HTTP bridge for PC tethering. A workstation reaches it through
 * `adb forward tcp:<port> tcp:<port>`; it is never bound to a LAN interface.
 */
class TetherServer(
    private val port: Int = 8090,
    private val snapshotProvider: () -> String,
) {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    val boundPort: Int
        get() = serverSocket?.localPort ?: port

    @Synchronized
    fun start(): Boolean {
        if (isRunning) return false
        val socket = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
            }
        } catch (_: Exception) {
            return false
        }
        serverSocket = socket
        isRunning = true
        val thread = Thread({ acceptLoop(socket) }, "reprobe8-tether").apply {
            isDaemon = true
            start()
        }
        acceptThread = thread
        return true
    }

    @Synchronized
    fun stop() {
        isRunning = false
        val socket = serverSocket
        serverSocket = null
        try {
            socket?.close()
        } catch (_: Exception) {
            // Listener already closed.
        }
        val thread = acceptThread
        acceptThread = null
        if (thread != null) {
            thread.interrupt()
            try {
                thread.join(500L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (isRunning && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                break
            }
            try {
                client.use { handle(it) }
            } catch (_: Exception) {
                // Malformed or abruptly closed client connection.
            }
        }
    }

    private fun handle(client: Socket) {
        client.soTimeout = 2_000
        val reader = client.getInputStream().bufferedReader(Charsets.UTF_8)
        val requestLine = reader.readLine() ?: return
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
        }
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0)?.uppercase()
        val path = parts.getOrNull(1)?.substringBefore('?')
        val response = when {
            method != "GET" -> HttpResponse(405, "Method Not Allowed", """{"error":"method not allowed"}""")
            path == "/health" -> HttpResponse(
                200,
                "OK",
                """{"status":"ok","service":"reprobe8-tether"}""",
            )
            path == "/snapshot" -> {
                try {
                    HttpResponse(200, "OK", snapshotProvider())
                } catch (_: Exception) {
                    HttpResponse(500, "Internal Server Error", """{"error":"snapshot unavailable"}""")
                }
            }
            else -> HttpResponse(404, "Not Found", """{"error":"not found"}""")
        }
        writeResponse(client, response)
    }

    private fun writeResponse(client: Socket, response: HttpResponse) {
        val body = response.body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 ${response.status} ${response.reason}\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\n" +
            "Connection: close\r\n\r\n"
        val output = client.getOutputStream()
        output.write(header.toByteArray(Charsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private data class HttpResponse(val status: Int, val reason: String, val body: String)
}
