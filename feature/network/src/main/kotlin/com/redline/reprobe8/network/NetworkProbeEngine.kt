package com.redline.reprobe8.network

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.redline.reprobe8.plugin.DeclaredPermissions
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal fun isIpLiteral(host: String): Boolean {
    val candidate = host.trim().removeSurrounding("[", "]")
    if (candidate.isEmpty()) return false
    if (candidate.contains(':')) return true
    val parts = candidate.split('.')
    if (parts.size != 4) return false
    return parts.all { part ->
        part.isNotEmpty() &&
            part.length <= 3 &&
            part.all(Char::isDigit) &&
            part.toIntOrNull() in 0..255
    }
}

internal fun tlsServerNameFor(host: String): SNIHostName? {
    if (isIpLiteral(host)) return null
    val candidate = host.trim().removeSurrounding("[", "]")
    if (candidate.isEmpty()) return null
    return runCatching { SNIHostName(candidate) }.getOrNull()
}

internal fun tlsAuthType(cipherSuite: String, publicKeyAlgorithm: String): String {
    val cipher = cipherSuite.uppercase(Locale.US)
    return when {
        "ECDHE_ECDSA" in cipher -> "ECDHE_ECDSA"
        "ECDHE_RSA" in cipher -> "ECDHE_RSA"
        "DHE_RSA" in cipher -> "DHE_RSA"
        "DHE_DSS" in cipher -> "DHE_DSS"
        "ECDH_ECDSA" in cipher -> "ECDH_ECDSA"
        "ECDH_RSA" in cipher -> "ECDH_RSA"
        "_RSA_" in cipher -> "RSA"
        else -> when (publicKeyAlgorithm.uppercase(Locale.US)) {
            "EC", "ECDSA" -> "ECDHE_ECDSA"
            "DSA" -> "DHE_DSS"
            else -> "ECDHE_RSA"
        }
    }
}

private fun inspectionTrustManager(): X509TrustManager = object : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

internal fun tlsVerificationNotice(scheme: String, allowSelfSigned: Boolean): String? =
    if (allowSelfSigned && scheme.equals("https", ignoreCase = true)) {
        "TLS verification: BYPASSED (self-signed inspection mode)"
    } else {
        null
    }

internal fun withTlsServerName(parameters: SSLParameters, serverName: SNIHostName): SSLParameters =
    parameters.apply { serverNames = listOf(serverName) }

internal fun buildHttpTlsClient(timeoutMs: Int, allowSelfSigned: Boolean): OkHttpClient {
    val builder = OkHttpClient.Builder()
        .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .writeTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .followRedirects(false)
    if (allowSelfSigned) {
        val trustManager = inspectionTrustManager()
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), SecureRandom())
        }
        builder.sslSocketFactory(sslContext.socketFactory, trustManager)
        builder.hostnameVerifier { _, _ -> true }
    }
    return builder.build()
}

class NetworkProbeEngine(private val context: Context) {

    sealed interface ProbeResult {
        data class Success(val title: String, val lines: List<String>) : ProbeResult
        data class Failure(val message: String) : ProbeResult
    }

    private fun hasLocalNetworkPermission(): Boolean =
        context.checkSelfPermission(DeclaredPermissions.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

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

    suspend fun probeHttpTls(
        urlText: String,
        timeoutMs: Int = 4_000,
        allowSelfSigned: Boolean = false,
    ): ProbeResult =
        withContext(Dispatchers.IO) {
            if (!hasLocalNetworkPermission()) {
                return@withContext ProbeResult.Failure("ACCESS_LOCAL_NETWORK permission is not granted.")
            }
            val url = urlText.trim().toHttpUrlOrNull()
                ?: return@withContext ProbeResult.Failure("Enter a valid http:// or https:// URL.")
            val client = buildHttpTlsClient(timeoutMs, allowSelfSigned)
            val request = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "REProbe8/0.1")
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    val headers = listOf("server", "content-type", "content-length", "allow", "location")
                        .mapNotNull { name -> response.header(name)?.let { value -> name to value } }
                    val baseLines = NetworkResponseFormatter.formatHttpResponse(
                        url = url.toString(),
                        code = response.code,
                        message = response.message,
                        protocol = response.protocol.toString(),
                        headers = headers,
                        handshake = response.handshake,
                        scheme = url.scheme,
                    )
                    val lines = tlsVerificationNotice(url.scheme, allowSelfSigned)
                        ?.let { baseLines + it }
                        ?: baseLines
                    ProbeResult.Success("HTTP / TLS PROBE", lines)
                }
            } catch (error: Exception) {
                ProbeResult.Failure("HTTP/TLS probe failed: ${error.message ?: error::class.simpleName}")
            } finally {
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            }
        }

    suspend fun inventoryPorts(
        host: String,
        timeoutMs: Int = 350,
        ports: List<Int> = PortInventory.DEFAULT_PORTS,
    ): ProbeResult = withContext(Dispatchers.IO) {
        if (!hasLocalNetworkPermission()) {
            return@withContext ProbeResult.Failure("ACCESS_LOCAL_NETWORK permission is not granted.")
        }
        val address = try {
            InetAddress.getByName(host)
        } catch (error: Exception) {
            return@withContext ProbeResult.Failure("Could not resolve host: ${error.message ?: "unknown error"}")
        }
        val openPorts = coroutineScope {
            ports.chunked(6).flatMap { chunk ->
                chunk.map { port ->
                    async(Dispatchers.IO) { port to checkPort(address, port, timeoutMs) }
                }.awaitAll()
            }
        }.filter { it.second }.map { it.first }.sorted()
        ProbeResult.Success(
            title = "PORT INVENTORY",
            lines = listOf(
                "Target: $host",
                "Checked ports: ${PortInventory.formatCheckedPorts()}",
                "Ports checked: ${ports.size}",
                "Open ports: ${PortInventory.formatOpenPorts(openPorts)}",
                "No payload was sent; TCP connect checks only.",
            ),
        )
    }

    private fun checkPort(address: InetAddress, port: Int, timeoutMs: Int): Boolean =
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(address, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }

    suspend fun probeBanner(host: String, port: Int, timeoutMs: Int = 2_000): ProbeResult =
        withContext(Dispatchers.IO) {
            if (!hasLocalNetworkPermission()) {
                return@withContext ProbeResult.Failure("ACCESS_LOCAL_NETWORK permission is not granted.")
            }
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), timeoutMs)
                    socket.soTimeout = timeoutMs
                    val buffer = ByteArray(512)
                    val read = try {
                        socket.getInputStream().read(buffer)
                    } catch (_: SocketTimeoutException) {
                        -1
                    } catch (_: IOException) {
                        -1
                    }
                    if (read <= 0) {
                        ProbeResult.Failure("No service banner received within ${timeoutMs}ms.")
                    } else {
                        val bytes = buffer.copyOf(read)
                        ProbeResult.Success(
                            title = "SERVICE BANNER",
                            lines = listOf(
                                "Target: $host:$port",
                                "Remote: ${socket.inetAddress?.hostAddress ?: host}",
                                "Read: $read bytes",
                                "ASCII: ${BannerFormatter.ascii(bytes)}",
                                "Hex: ${BannerFormatter.hex(bytes)}",
                                "No client payload was sent.",
                            ),
                        )
                    }
                }
            } catch (error: Exception) {
                ProbeResult.Failure("Banner probe failed: ${error.message ?: error::class.simpleName}")
            }
        }

    suspend fun probeTls(host: String, port: Int, timeoutMs: Int = 4_000): ProbeResult =
        withContext(Dispatchers.IO) {
            if (!hasLocalNetworkPermission()) {
                return@withContext ProbeResult.Failure("ACCESS_LOCAL_NETWORK permission is not granted.")
            }
            val targetHost = host.trim().removeSurrounding("[", "]")
            try {
                val sslContext = SSLContext.getInstance("TLS")
                sslContext.init(null, arrayOf(inspectionTrustManager()), SecureRandom())
                val socket = sslContext.socketFactory.createSocket() as SSLSocket
                socket.use {
                    it.soTimeout = timeoutMs
                    val serverName = tlsServerNameFor(targetHost)
                    if (serverName != null) {
                        it.sslParameters = withTlsServerName(it.sslParameters, serverName)
                    }
                    it.connect(InetSocketAddress(targetHost, port), timeoutMs)
                    it.startHandshake()
                    val session = it.session
                    val certs = session.peerCertificates.filterIsInstance<X509Certificate>()
                    val trustLine = if (certs.isEmpty()) {
                        "System trust: not evaluated (no certificate)"
                    } else {
                        runCatching {
                            val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                            factory.init(null as KeyStore?)
                            val manager = factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
                                ?: throw IllegalStateException("No system trust manager")
                            val authType = tlsAuthType(session.cipherSuite, certs.first().publicKey.algorithm)
                            manager.checkServerTrusted(certs.toTypedArray(), authType)
                            "System trust: OK"
                        }.getOrElse { error ->
                            "System trust: NO (${error.message ?: error::class.simpleName})"
                        }
                    }
                    val hostnameLine = try {
                        val verified = HttpsURLConnection.getDefaultHostnameVerifier().verify(targetHost, session)
                        if (verified) "Hostname: OK" else "Hostname: NO"
                    } catch (error: Exception) {
                        "Hostname: NO (${error.message ?: error::class.simpleName})"
                    }
                    val lines = mutableListOf(
                        "Target: $host:$port",
                        "Protocol: ${session.protocol}",
                        "Cipher: ${session.cipherSuite}",
                        trustLine,
                        hostnameLine,
                    )
                    certs.forEachIndexed { index, cert ->
                        lines += TlsCertificateFormatter.format(cert, index + 1)
                    }
                    if (certs.isEmpty()) lines += "No peer certificate presented."
                    ProbeResult.Success("TLS PROBE", lines)
                }
            } catch (error: Exception) {
                ProbeResult.Failure("TLS probe failed: ${error.message ?: error::class.simpleName}")
            }
        }

    fun localSnapshotNow(): ProbeResult {
        val lines = mutableListOf<String>()
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        try {
            val active = connectivity?.activeNetwork
            val capabilities = active?.let { connectivity.getNetworkCapabilities(it) }
            val linkProperties = active?.let { connectivity.getLinkProperties(it) }
            if (capabilities == null) {
                lines += "Active network: none"
            } else {
                val transports = buildList {
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("WIFI")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("CELLULAR")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("ETHERNET")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("VPN")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) add("BLUETOOTH")
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_USB)) add("USB")
                }.ifEmpty { listOf("UNKNOWN") }
                val flags = buildList {
                    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) add("INTERNET")
                    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) add("VALIDATED")
                    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) add("NOT_METERED")
                }
                lines += "Active transports: ${transports.joinToString(", ")}"
                lines += "Capabilities: ${flags.joinToString(", ").ifBlank { "none" }}"
            }
            if (linkProperties != null) {
                lines += "Interface: ${linkProperties.interfaceName ?: "n/a"}"
                val addresses = linkProperties.linkAddresses.joinToString(", ") { link ->
                    val host = link.address.hostAddress ?: "?"
                    "$host/${link.prefixLength}"
                }
                lines += "Addresses: ${addresses.ifBlank { "(none)" }}"
                lines += "DNS: ${linkProperties.dnsServers.joinToString(", ") { it.hostAddress ?: "?" }.ifBlank { "(none)" }}"
                lines += "Domains: ${linkProperties.domains?.ifBlank { "(none)" } ?: "(none)"}"
                lines += "Proxy: ${linkProperties.httpProxy?.let { "${it.host}:${it.port}" } ?: "(none)"}"
                lines += "Private DNS: ${linkProperties.privateDnsServerName ?: "(none)"}"
            }
        } catch (error: Exception) {
            lines += "Connectivity snapshot unavailable: ${error.message ?: error::class.simpleName}"
        }
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp }
                .sortedBy { it.name }
            lines += "Up interfaces: ${interfaces.size}"
            interfaces.forEach { iface ->
                val addrs = iface.inetAddresses.toList().joinToString(", ") { address ->
                    address.hostAddress ?: "?"
                }
                lines += "${iface.name}${if (iface.isLoopback) " (loopback)" else ""}: " +
                    addrs.ifBlank { "(no addresses)" }
            }
        } catch (error: Exception) {
            lines += "Interface enumeration failed: ${error.message ?: error::class.simpleName}"
        }
        return ProbeResult.Success("LOCAL NETWORK SNAPSHOT", lines)
    }

    suspend fun localSnapshot(): ProbeResult = withContext(Dispatchers.IO) { localSnapshotNow() }

    suspend fun discoverMdns(
        serviceType: String = "_services._dns-sd._udp.",
        timeoutMs: Long = 3_000L,
    ): ProbeResult {
        if (!hasLocalNetworkPermission()) {
            return ProbeResult.Failure("ACCESS_LOCAL_NETWORK permission is not granted.")
        }
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return ProbeResult.Failure("Network service discovery is unavailable.")
        val discovered = discoverMdnsServices(nsdManager, serviceType, timeoutMs)
            .getOrElse { error ->
                return ProbeResult.Failure(error.message ?: "mDNS discovery error.")
            }
        val endpoints = if (discovered.isEmpty()) {
            emptyList()
        } else {
            withContext(Dispatchers.Main) {
                coroutineScope {
                    discovered
                        .sortedBy { it.serviceName }
                        .map { service ->
                            async { resolveMdnsEndpoint(nsdManager, service) }
                        }
                        .awaitAll()
                }
            }
        }
        val lines = mutableListOf(
            "Service type: $serviceType",
            "Services found: ${endpoints.size}",
        )
        endpoints.forEach { endpoint ->
            lines += formatMdnsServiceLines(endpoint)
        }
        if (endpoints.isEmpty()) {
            lines += "No mDNS services responded within ${timeoutMs}ms."
        }
        val unresolved = endpoints.count { !it.resolved }
        if (unresolved > 0) {
            lines += "$unresolved service(s) could not be fully resolved; showing names only."
        }
        return ProbeResult.Success("MDNS DISCOVERY", lines)
    }

    private suspend fun discoverMdnsServices(
        nsdManager: NsdManager,
        serviceType: String,
        timeoutMs: Long,
    ): Result<List<NsdServiceInfo>> {
        val found = LinkedHashMap<String, NsdServiceInfo>()
        val completed = AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        return suspendCancellableCoroutine { continuation ->
            var finishRunnable: Runnable? = null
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
                        finishRunnable?.let { handler.removeCallbacks(it) }
                        try {
                            nsdManager.stopServiceDiscovery(this)
                        } catch (_: Exception) {
                            // Discovery may not have started.
                        }
                        if (continuation.isActive) {
                            continuation.resume(
                                Result.failure(
                                    IllegalStateException(
                                        "mDNS discovery failed to start (code $errorCode).",
                                    ),
                                ),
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
                    if (continuation.isActive) {
                        continuation.resume(Result.success(services))
                    }
                }
            }
            finishRunnable = finish
            try {
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (error: Exception) {
                handler.removeCallbacks(finish)
                if (completed.compareAndSet(false, true) && continuation.isActive) {
                    continuation.resume(
                        Result.failure(
                            IllegalStateException(
                                "mDNS discovery error: ${error.message ?: error::class.simpleName}",
                            ),
                        ),
                    )
                }
                return@suspendCancellableCoroutine
            }
            if (!completed.get()) {
                handler.postDelayed(finish, timeoutMs)
            }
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

    private suspend fun resolveMdnsEndpoint(
        nsdManager: NsdManager,
        service: NsdServiceInfo,
    ): MdnsServiceEndpoint {
        val resolved = if (Build.VERSION.SDK_INT >= 34) {
            resolveMdnsServiceInfoCallback(nsdManager, service)
        } else {
            resolveMdnsServiceLegacy(nsdManager, service)
        }
        val addresses = addressesOf(resolved)
        val port = resolved?.port ?: 0
        val serviceName = resolved?.serviceName?.takeIf { it.isNotBlank() }
            ?: service.serviceName
        val serviceType = resolved?.serviceType?.takeIf { it.isNotBlank() }
            ?: service.serviceType
        return MdnsServiceEndpoint(
            serviceName = serviceName,
            serviceType = serviceType,
            addresses = addresses,
            port = port,
            txt = decodeMdnsTxt(resolved?.attributes.orEmpty()),
            resolved = resolved != null && (port > 0 || addresses.isNotEmpty()),
        )
    }

    @Suppress("DEPRECATION")
    private fun addressesOf(info: NsdServiceInfo?): List<String> {
        if (info == null) return emptyList()
        val addresses = if (Build.VERSION.SDK_INT >= 34) {
            try {
                info.hostAddresses.mapNotNull { address -> address?.hostAddress }
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        val fallback = if (addresses.isEmpty()) {
            try {
                info.host?.hostAddress?.let { listOf(it) } ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        return (addresses + fallback).distinct()
    }

    private suspend fun resolveMdnsServiceInfoCallback(
        nsdManager: NsdManager,
        service: NsdServiceInfo,
        timeoutMs: Long = MDNS_RESOLVE_TIMEOUT_MS,
    ): NsdServiceInfo? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { continuation ->
            val callback = object : NsdManager.ServiceInfoCallback {
                private fun unregisterSelf() {
                    try {
                        nsdManager.unregisterServiceInfoCallback(this)
                    } catch (_: Exception) {
                        // Callback may not be registered or already unregistered.
                    }
                }

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    if (!continuation.isActive) return
                    val hasEndpoint = serviceInfo.port > 0 || addressesOf(serviceInfo).isNotEmpty()
                    if (!hasEndpoint) return
                    unregisterSelf()
                    continuation.resume(serviceInfo)
                }

                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onServiceLost() {
                    if (!continuation.isActive) return
                    unregisterSelf()
                    continuation.resume(null)
                }

                override fun onServiceInfoCallbackUnregistered() = Unit
            }
            try {
                nsdManager.registerServiceInfoCallback(service, context.mainExecutor, callback)
            } catch (_: Exception) {
                if (continuation.isActive) continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation {
                try {
                    nsdManager.unregisterServiceInfoCallback(callback)
                } catch (_: Exception) {
                    // Callback may already be unregistered.
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveMdnsServiceLegacy(
        nsdManager: NsdManager,
        service: NsdServiceInfo,
        timeoutMs: Long = MDNS_RESOLVE_TIMEOUT_MS,
    ): NsdServiceInfo? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { continuation ->
            val listener = object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    if (continuation.isActive) continuation.resume(serviceInfo)
                }
            }
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    nsdManager.resolveService(service, context.mainExecutor, listener)
                } else {
                    nsdManager.resolveService(service, listener)
                }
            } catch (_: Exception) {
                if (continuation.isActive) continuation.resume(null)
            }
        }
    }

    suspend fun sweepLan(
        subnetText: String,
        timeoutMs: Long = LanSweep.SWEEP_TIMEOUT_MS,
    ): ProbeResult = withContext(Dispatchers.IO) {
        if (!hasLocalNetworkPermission()) {
            return@withContext ProbeResult.Failure("ACCESS_LOCAL_NETWORK permission is not granted.")
        }
        val prefix = LanSweep.subnetPrefix24(subnetText)
            ?: return@withContext ProbeResult.Failure(
                "Enter a /24 subnet like 192.168.1 or 192.168.1.0/24.",
            )
        val hosts = LanSweep.hostsForPrefix24(prefix)
            ?: return@withContext ProbeResult.Failure("Invalid /24 subnet.")
        val startedNs = System.nanoTime()
        val capMs = timeoutMs.coerceIn(1_000L, LanSweep.SWEEP_TIMEOUT_MS)
        val deadlineNs = startedNs + capMs * 1_000_000L
        val open = Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
        val semaphore = Semaphore(LanSweep.MAX_CONCURRENCY)
        withTimeoutOrNull(capMs) {
            coroutineScope {
                hosts.flatMap { host ->
                    LanSweep.PORTS.map { port ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                val remainingNs = deadlineNs - System.nanoTime()
                                if (remainingNs <= 0L) return@withPermit
                                val connectTimeout = ((remainingNs / 1_000_000L)
                                    .coerceAtMost(LanSweep.CONNECT_TIMEOUT_MS.toLong()))
                                    .toInt()
                                    .coerceAtLeast(1)
                                if (checkTcpEndpoint(host, port, connectTimeout)) {
                                    open.add(host to port)
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        val sorted = synchronized(open) { open.toList() }.sortedWith(
            compareBy<Pair<String, Int>> { endpoint ->
                endpoint.first.substringAfterLast('.').toIntOrNull() ?: 0
            }.thenBy { it.second },
        )
        val lines = mutableListOf(
            "Subnet: $prefix.0/24",
            "Hosts swept: ${hosts.size}",
            "Ports checked: ${LanSweep.PORTS.joinToString(", ")}",
            "Cap: ${capMs} ms · elapsed: $elapsedMs ms" +
                if (elapsedMs >= capMs) " (cap reached)" else "",
            "Open endpoints: ${sorted.size}",
        )
        sorted.forEach { (host, port) -> lines += "  $host:$port" }
        lines += "TCP connect checks only; no payloads were sent."
        ProbeResult.Success("LAN /24 SWEEP", lines)
    }

    private fun checkTcpEndpoint(host: String, port: Int, timeoutMs: Int): Boolean =
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }

    suspend fun sendWakeOnLan(
        macText: String,
        broadcastAddress: String = "255.255.255.255",
        port: Int = 9,
    ): ProbeResult = withContext(Dispatchers.IO) {
        if (!hasLocalNetworkPermission()) {
            return@withContext ProbeResult.Failure("ACCESS_LOCAL_NETWORK permission is not granted.")
        }
        val packet = WakeOnLan.buildMagicPacket(macText)
            ?: return@withContext ProbeResult.Failure(
                "Enter a valid MAC address (AA:BB:CC:DD:EE:FF).",
            )
        if (port !in 1..65535) {
            return@withContext ProbeResult.Failure("WoL port must be 1..65535.")
        }
        val normalized = WakeOnLan.normalizeMac(macText) ?: macText
        val target = try {
            InetAddress.getByName(broadcastAddress.trim())
        } catch (error: Exception) {
            return@withContext ProbeResult.Failure(
                "Invalid broadcast address: ${error.message ?: error::class.simpleName}",
            )
        }
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.send(DatagramPacket(packet, packet.size, target, port))
            }
            ProbeResult.Success(
                "WAKE-ON-LAN",
                listOf(
                    "Target MAC: $normalized",
                    "Broadcast: ${target.hostAddress}:$port",
                    "Packet: ${packet.size} bytes (6x 0xFF + 16x MAC)",
                    "Sent: OK",
                ),
            )
        } catch (error: Exception) {
            ProbeResult.Failure("Wake-on-LAN send failed: ${error.message ?: error::class.simpleName}")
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
                val coroutineContext = currentCoroutineContext()
                while (coroutineContext.isActive && System.nanoTime() < deadline) {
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

    private companion object {
        const val MDNS_RESOLVE_TIMEOUT_MS = 1_500L
    }
}
