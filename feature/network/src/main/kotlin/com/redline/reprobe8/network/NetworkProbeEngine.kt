package com.redline.reprobe8.network

import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

class NetworkProbeEngine(private val context: Context) {

    sealed interface ProbeResult {
        data class Success(val title: String, val lines: List<String>) : ProbeResult
        data class Failure(val message: String) : ProbeResult
    }

    private fun hasLocalNetworkPermission(): Boolean =
        context.checkSelfPermission(PERMISSION_ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    suspend fun probeTcp(host: String, port: Int, timeoutMs: Int = 2_000): ProbeResult =
        withContext(Dispatchers.IO) {
            if (!hasLocalNetworkPermission()) {
                return@withContext ProbeResult.Failure("ACCESS_LOCAL_NETWORK permission is not granted.")
            }
            val started = System.nanoTime()
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), timeoutMs)
                    val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                    ProbeResult.Success(
                        title = "TCP PROBE",
                        lines = listOf(
                            "Target: $host:$port",
                            "Remote: ${socket.inetAddress?.hostAddress ?: host}:${socket.port}",
                            "Connect: OK",
                            "Latency: $elapsedMs ms",
                        ),
                    )
                }
            } catch (error: Exception) {
                ProbeResult.Failure("TCP connect failed: ${error.message ?: error::class.simpleName}")
            }
        }

    suspend fun probeHttpTls(urlText: String, timeoutMs: Int = 4_000): ProbeResult =
        withContext(Dispatchers.IO) {
            if (!hasLocalNetworkPermission()) {
                return@withContext ProbeResult.Failure("ACCESS_LOCAL_NETWORK permission is not granted.")
            }
            val url = urlText.trim().toHttpUrlOrNull()
                ?: return@withContext ProbeResult.Failure("Enter a valid http:// or https:// URL.")
            val client = OkHttpClient.Builder()
                .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .writeTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .build()
            val request = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "REProbe8/0.1")
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    val lines = mutableListOf(
                        "URL: $url",
                        "Status: HTTP ${response.code} ${response.message}",
                        "Protocol: ${response.protocol}",
                    )
                    listOf("server", "content-type", "content-length", "allow", "location").forEach { name ->
                        response.header(name)?.let { lines += "$name: $it" }
                    }
                    val handshake = response.handshake
                    if (handshake != null) {
                        lines += "TLS: ${handshake.tlsVersion} / ${handshake.cipherSuite}"
                        val certificate = handshake.peerCertificates.firstOrNull() as? X509Certificate
                        if (certificate != null) {
                            lines += "Subject: ${certificate.subjectDN.name}"
                            lines += "Issuer: ${certificate.issuerDN.name}"
                            lines += "Valid until: ${certificate.notAfter}"
                        }
                    } else if (url.scheme == "https") {
                        lines += "TLS: no peer certificate"
                    }
                    ProbeResult.Success("HTTP / TLS PROBE", lines)
                }
            } catch (error: Exception) {
                ProbeResult.Failure("HTTP/TLS probe failed: ${error.message ?: error::class.simpleName}")
            } finally {
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            }
        }

    suspend fun discoverMdns(
        serviceType: String = "_services._dns-sd._udp.",
        timeoutMs: Long = 3_000L,
    ): ProbeResult {
        if (!hasLocalNetworkPermission()) {
            return ProbeResult.Failure("ACCESS_LOCAL_NETWORK permission is not granted.")
        }
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return ProbeResult.Failure("Network service discovery is unavailable.")
        val found = LinkedHashMap<String, NsdServiceInfo>()
        val completed = AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        return suspendCancellableCoroutine { continuation ->
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) = Unit

                override fun onServiceFound(service: NsdServiceInfo) {
                    synchronized(found) {
                        found["${service.serviceName}.${service.serviceType}"] = service
                    }
                }

                override fun onServiceLost(service: NsdServiceInfo) {
                    synchronized(found) {
                        found.remove("${service.serviceName}.${service.serviceType}")
                    }
                }

                override fun onDiscoveryStopped(serviceType: String) = Unit

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    if (completed.compareAndSet(false, true)) {
                        try {
                            nsdManager.stopServiceDiscovery(this)
                        } catch (_: Exception) {
                            // Discovery may not have started.
                        }
                        if (continuation.isActive) {
                            continuation.resume(
                                ProbeResult.Failure("mDNS discovery failed to start (code $errorCode)."),
                            )
                        }
                    }
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            }
            val finish = Runnable {
                if (completed.compareAndSet(false, true)) {
                    try {
                        nsdManager.stopServiceDiscovery(listener)
                    } catch (_: Exception) {
                        // Discovery may already have stopped.
                    }
                    val services = synchronized(found) { found.values.toList() }
                    val lines = mutableListOf(
                        "Service type: $serviceType",
                        "Services found: ${services.size}",
                    )
                    services.sortedBy { it.serviceName }.forEach { service ->
                        lines += "${service.serviceName} · ${service.serviceType}"
                    }
                    if (services.isEmpty()) {
                        lines += "No mDNS services responded within ${timeoutMs}ms."
                    }
                    if (continuation.isActive) {
                        continuation.resume(ProbeResult.Success("MDNS DISCOVERY", lines))
                    }
                }
            }
            try {
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (error: Exception) {
                if (completed.compareAndSet(false, true) && continuation.isActive) {
                    continuation.resume(
                        ProbeResult.Failure("mDNS discovery error: ${error.message ?: error::class.simpleName}"),
                    )
                }
                return@suspendCancellableCoroutine
            }
            handler.postDelayed(finish, timeoutMs)
            continuation.invokeOnCancellation {
                handler.removeCallbacks(finish)
                if (completed.compareAndSet(false, true)) {
                    try {
                        nsdManager.stopServiceDiscovery(listener)
                    } catch (_: Exception) {
                        // Discovery may already have stopped.
                    }
                }
            }
        }
    }

    suspend fun discoverSsdp(timeoutMs: Long = 3_000L): ProbeResult =
        withContext(Dispatchers.IO) {
            if (!hasLocalNetworkPermission()) {
                return@withContext ProbeResult.Failure("ACCESS_LOCAL_NETWORK permission is not granted.")
            }
            val payload = (
                "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 1\r\n" +
                    "ST: ssdp:all\r\n\r\n"
                ).toByteArray(Charsets.UTF_8)
            val socket = DatagramSocket()
            try {
                socket.soTimeout = 400
                val target = InetAddress.getByName("239.255.255.250")
                socket.send(DatagramPacket(payload, payload.size, target, 1900))
                val deadline = System.nanoTime() + timeoutMs * 1_000_000L
                val responses = LinkedHashMap<String, SsdpResponse>()
                while (System.nanoTime() < deadline) {
                    val packet = DatagramPacket(ByteArray(2048), 2048)
                    try {
                        socket.receive(packet)
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val parsed = SsdpParser.parse(text) ?: continue
                        val key = parsed.headers["usn"]
                            ?: parsed.headers["location"]
                            ?: "${packet.address?.hostAddress}:${packet.port}"
                        responses.putIfAbsent(key, parsed)
                    } catch (_: SocketTimeoutException) {
                        // Keep receiving until the bounded deadline.
                    }
                }
                val lines = mutableListOf(
                    "M-SEARCH sent to 239.255.255.250:1900 (ST: ssdp:all)",
                    "Responses: ${responses.size}",
                )
                responses.values.forEach { response ->
                    lines += String.format(
                        Locale.US,
                        "%s · ST %s · %s · %s",
                        response.headers["usn"] ?: "no-usn",
                        response.headers["st"] ?: "?",
                        response.headers["location"] ?: "no-location",
                        response.headers["server"] ?: "no-server",
                    )
                }
                if (responses.isEmpty()) {
                    lines += "No SSDP responses within ${timeoutMs}ms."
                }
                ProbeResult.Success("SSDP DISCOVERY", lines)
            } catch (error: Exception) {
                ProbeResult.Failure("SSDP discovery failed: ${error.message ?: error::class.simpleName}")
            } finally {
                try {
                    socket.close()
                } catch (_: Exception) {
                    // Socket cleanup is best-effort.
                }
            }
        }
}
