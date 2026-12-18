package com.redline.reprobe8.camera

import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.redline.reprobe8.plugin.DeclaredPermissions
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun gatewayToProbe(
    sdkInt: Int,
    hasLocalNetworkPermission: Boolean,
    gateway: String?,
): String? = if (sdkInt < 37 || hasLocalNetworkPermission) gateway else null

@Suppress("DEPRECATION")
class WifiConnectionMonitor(context: Context) {
    private val appContext = context.applicationContext

    suspend fun sample(): WifiConnectionOutcome = withContext(Dispatchers.IO) {
        val manager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return@withContext WifiConnectionOutcome.Failure("Wi-Fi service unavailable.")
        try {
            val info = manager.connectionInfo
                ?: return@withContext WifiConnectionOutcome.Failure("Not connected to Wi-Fi.")
            val ssid = info.ssid?.trim()?.removeSurrounding("\"")?.trim().orEmpty()
            if (info.networkId == -1 || ssid.isEmpty() || ssid.equals("<unknown ssid>", ignoreCase = true)) {
                return@withContext WifiConnectionOutcome.Failure("Not connected to Wi-Fi.")
            }
            val bssid = info.bssid?.trim().orEmpty().ifBlank { "unknown" }
            val gateway = manager.dhcpInfo?.gateway?.let(WifiSignalAr::ipv4FromDhcpInt)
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
            WifiConnectionOutcome.Success(
                ConnectedWifiStatus(
                    ssid = ssid,
                    bssid = bssid,
                    rssi = info.rssi,
                    frequencyMhz = info.frequency,
                    latencyMs = latencyMs,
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
    }
}
