package com.redline.reprobe8.camera

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.rtt.RangingRequest
import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import android.net.wifi.rtt.WifiRttManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.redline.reprobe8.plugin.DeclaredPermissions
import java.io.IOException
import java.net.ConnectException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun gatewayToProbe(
    sdkInt: Int,
    hasLocalNetworkPermission: Boolean,
    gateway: String?,
): String? = if (sdkInt < 37 || hasLocalNetworkPermission) gateway else null

private data class ConnectivitySnapshot(
    val capabilities: NetworkCapabilities?,
    val linkProperties: LinkProperties?,
)

@Suppress("DEPRECATION")
class WifiConnectionMonitor(context: Context) {
    private val appContext = context.applicationContext

    suspend fun sample(): WifiConnectionOutcome = withContext(Dispatchers.IO) {
        val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
        try {
            val snapshot = connectivity?.let { fetchConnectivitySnapshot(it) }
            val callbackInfo = snapshot?.capabilities?.transportInfo as? WifiInfo
            val fallbackInfo = try {
                wifiManager?.connectionInfo
            } catch (_: Throwable) {
                null
            }
            val info = callbackInfo ?: fallbackInfo
            if (info == null) {
                if (wifiManager == null && connectivity == null) {
                    return@withContext WifiConnectionOutcome.Failure("Wi-Fi service unavailable.")
                }
                return@withContext WifiConnectionOutcome.Failure("Not connected to Wi-Fi.")
            }
            val ssid = info.ssid?.trim()?.removeSurrounding("\"")?.trim().orEmpty()
            if (ssid.isEmpty() || ssid.equals("<unknown ssid>", ignoreCase = true)) {
                return@withContext WifiConnectionOutcome.Failure("Not connected to Wi-Fi.")
            }
            if (callbackInfo == null && info.networkId == -1) {
                return@withContext WifiConnectionOutcome.Failure("Not connected to Wi-Fi.")
            }
            val bssid = info.bssid?.trim().orEmpty().ifBlank { "unknown" }
            val gateway = defaultGateway(snapshot?.linkProperties)
                ?: try {
                    wifiManager?.dhcpInfo?.gateway?.let(WifiSignalAr::ipv4FromDhcpInt)
                } catch (_: Throwable) {
                    null
                }
            val localNetworkGranted = if (Build.VERSION.SDK_INT >= 37) {
                ContextCompat.checkSelfPermission(
                    appContext,
                    DeclaredPermissions.ACCESS_LOCAL_NETWORK,
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            val latencyMs = gatewayToProbe(Build.VERSION.SDK_INT, localNetworkGranted, gateway)
                ?.let { measureGatewayLatency(it) }
            val frequencyMhz = info.frequency
            val standard = try {
                info.wifiStandard
            } catch (_: Throwable) {
                0
            }
            val scanResult = findScanResult(wifiManager, bssid)
            val channelWidth = scanResult?.channelWidth ?: 0
            val txSpeed = try {
                info.txLinkSpeedMbps
            } catch (_: Throwable) {
                0
            }
            val rxSpeed = try {
                info.rxLinkSpeedMbps
            } catch (_: Throwable) {
                0
            }
            val rttDistanceMm = measureRttDistanceMm(bssid, scanResult)
            WifiConnectionOutcome.Success(
                ConnectedWifiStatus(
                    ssid = ssid,
                    bssid = bssid,
                    rssi = info.rssi,
                    frequencyMhz = frequencyMhz,
                    latencyMs = latencyMs,
                    txLinkSpeedMbps = txSpeed,
                    rxLinkSpeedMbps = rxSpeed,
                    wifiStandard = WifiSignalAr.wifiStandardLabel(standard, frequencyMhz),
                    channelWidthMhz = channelWidth,
                    rttDistanceMm = rttDistanceMm,
                ),
            )
        } catch (error: SecurityException) {
            WifiConnectionOutcome.Failure("Location permission is required for Wi-Fi details.")
        } catch (error: Exception) {
            WifiConnectionOutcome.Failure(
                "Wi-Fi status unavailable: ${error.message ?: error::class.simpleName ?: "unknown error"}",
            )
        }
    }

    private suspend fun fetchConnectivitySnapshot(
        connectivity: ConnectivityManager,
    ): ConnectivitySnapshot? {
        val activeNetwork = try {
            connectivity.activeNetwork
        } catch (_: Throwable) {
            null
        } ?: return null
        val callbackSample = withTimeoutOrNull(CONNECTIVITY_CALLBACK_TIMEOUT_MS) {
            awaitNetworkCallback(connectivity)
        }
        if (callbackSample != null) return callbackSample
        val capabilities = try {
            connectivity.getNetworkCapabilities(activeNetwork)
        } catch (_: Throwable) {
            null
        }
        val linkProperties = try {
            connectivity.getLinkProperties(activeNetwork)
        } catch (_: Throwable) {
            null
        }
        if (capabilities == null && linkProperties == null) return null
        return ConnectivitySnapshot(capabilities, linkProperties)
    }

    private suspend fun awaitNetworkCallback(
        connectivity: ConnectivityManager,
    ): ConnectivitySnapshot? = suspendCancellableCoroutine { continuation ->
        val callback = object : ConnectivityManager.NetworkCallback(
            ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO,
        ) {
            private var capabilities: NetworkCapabilities? = null
            private var linkProperties: LinkProperties? = null

            private fun finishIfReady() {
                val caps = capabilities ?: return
                val links = linkProperties ?: return
                if (!continuation.isActive) return
                try {
                    connectivity.unregisterNetworkCallback(this)
                } catch (_: Throwable) {
                    // Callback may already be unregistered.
                }
                continuation.resume(ConnectivitySnapshot(caps, links))
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                capabilities = networkCapabilities
                finishIfReady()
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: LinkProperties,
            ) {
                this.linkProperties = linkProperties
                finishIfReady()
            }
        }
        try {
            connectivity.registerDefaultNetworkCallback(callback)
        } catch (_: Throwable) {
            if (continuation.isActive) continuation.resume(null)
            return@suspendCancellableCoroutine
        }
        continuation.invokeOnCancellation {
            try {
                connectivity.unregisterNetworkCallback(callback)
            } catch (_: Throwable) {
                // Callback may already be unregistered.
            }
        }
    }

    private fun defaultGateway(linkProperties: LinkProperties?): String? {
        val routes = linkProperties?.routes ?: return null
        val ipv4 = routes.firstOrNull { route ->
            route.isDefaultRoute && route.gateway is Inet4Address
        }?.gateway?.hostAddress
        if (!ipv4.isNullOrBlank() && ipv4 != "0.0.0.0") return ipv4
        val gateway = routes.firstOrNull { route ->
            route.isDefaultRoute && route.gateway != null
        }?.gateway
        val host = gateway?.hostAddress
        return host?.takeIf { it != "0.0.0.0" && it != "::" }
    }

    private fun findScanResult(
        wifiManager: WifiManager?,
        bssid: String,
    ): android.net.wifi.ScanResult? {
        if (wifiManager == null) return null
        if (bssid.isBlank() || bssid.equals("unknown", ignoreCase = true)) return null
        return try {
            wifiManager.scanResults.firstOrNull { result ->
                result.BSSID.equals(bssid, ignoreCase = true)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun measureRttDistanceMm(
        bssid: String,
        scanResult: android.net.wifi.ScanResult?,
    ): Int? {
        if (bssid.isBlank() || bssid.equals("unknown", ignoreCase = true)) return null
        val matchedScan = scanResult ?: return null
        val rttManager = appContext.getSystemService(Context.WIFI_RTT_RANGING_SERVICE) as? WifiRttManager
            ?: return null
        val available = try {
            rttManager.isAvailable
        } catch (_: Throwable) {
            false
        }
        if (!available) return null
        val request = try {
            RangingRequest.Builder().addAccessPoints(listOf(matchedScan)).build()
        } catch (_: Throwable) {
            return null
        }
        return withTimeoutOrNull(RTT_TIMEOUT_MS) {
            suspendCancellableCoroutine<Int?> { continuation ->
                val callback = object : RangingResultCallback() {
                    override fun onRangingResults(results: MutableList<RangingResult>) {
                        if (!continuation.isActive) return
                        val distance = results
                            .firstOrNull { it.status == RangingResult.STATUS_SUCCESS }
                            ?.distanceMm
                        continuation.resume(distance)
                    }

                    override fun onRangingFailure(code: Int) {
                        if (continuation.isActive) continuation.resume(null)
                    }
                }
                try {
                    rttManager.startRanging(request, appContext.mainExecutor, callback)
                } catch (_: Throwable) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }
    }

    private fun measureGatewayLatency(gateway: String): Long? {
        for (port in GATEWAY_PROBE_PORTS) {
            val startNs = System.nanoTime()
            try {
                Socket().use { socket ->
                    socket.tcpNoDelay = true
                    socket.connect(InetSocketAddress(gateway, port), PROBE_TIMEOUT_MS)
                }
                return elapsedMillis(startNs)
            } catch (_: SocketTimeoutException) {
                // Try the next common gateway port.
            } catch (_: ConnectException) {
                // A gateway RST still completes the round trip and can time latency.
                val elapsed = elapsedMillis(startNs)
                if (elapsed in 0..<PROBE_TIMEOUT_MS) return elapsed
            } catch (_: IOException) {
                // Try the next port.
            }
        }
        return null
    }

    private fun elapsedMillis(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)

    private companion object {
        val GATEWAY_PROBE_PORTS = intArrayOf(80, 443, 53)
        const val PROBE_TIMEOUT_MS = 350
        const val CONNECTIVITY_CALLBACK_TIMEOUT_MS = 350L
        const val RTT_TIMEOUT_MS = 750L
    }
}
