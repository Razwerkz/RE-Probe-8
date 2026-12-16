package com.redline.reprobe8.network

import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import com.redline.reprobe8.plugin.DeclaredPermissions

@Suppress("DEPRECATION")
class WifiSurveyEngine(private val context: Context) {
    fun recentScanResults(): NetworkProbeEngine.ProbeResult {
        val appContext = context.applicationContext
        val hasWifiPermission = appContext.checkSelfPermission(DeclaredPermissions.ACCESS_WIFI_STATE) ==
            PackageManager.PERMISSION_GRANTED
        val hasLocation = appContext.checkSelfPermission(DeclaredPermissions.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasWifiPermission || !hasLocation) {
            return NetworkProbeEngine.ProbeResult.Failure(
                "ACCESS_WIFI_STATE and ACCESS_FINE_LOCATION permissions are required for Wi-Fi survey.",
            )
        }
        val manager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return NetworkProbeEngine.ProbeResult.Failure("Wi-Fi service unavailable.")
        val results = try {
            manager.scanResults.orEmpty()
        } catch (error: SecurityException) {
            return NetworkProbeEngine.ProbeResult.Failure("Location permission is required for Wi-Fi scan results.")
        } catch (error: Exception) {
            return NetworkProbeEngine.ProbeResult.Failure(
                "Wi-Fi scan results unavailable: ${error.message ?: error::class.simpleName}",
            )
        }
        val sorted = results.sortedByDescending { it.level }
        val lines = mutableListOf(
            "Cached Wi-Fi scan results: ${sorted.size}",
            "Results come from the system cache; open Wi-Fi settings if the list is stale.",
        )
        sorted.forEach { result ->
            val ssid = result.SSID?.takeIf { it.isNotBlank() } ?: "(hidden)"
            val frequency = result.frequency
            val channel = WifiSurveyFormatter.channelForFrequency(frequency)
            val band = WifiSurveyFormatter.bandLabel(frequency)
            lines += "$ssid · ${result.BSSID ?: "?"} · RSSI ${result.level} dBm · " +
                "${frequency} MHz · ch $channel ($band) · ${result.capabilities.orEmpty()}"
        }
        if (sorted.isEmpty()) lines += "No cached Wi-Fi scan results."
        return NetworkProbeEngine.ProbeResult.Success("WIFI SURVEY", lines)
    }
}

object WifiSurveyFormatter {
    fun channelForFrequency(frequencyMhz: Int): Int = when {
        frequencyMhz == 2484 -> 14
        frequencyMhz in 2412..2472 -> (frequencyMhz - 2407) / 5
        frequencyMhz in 5180..5885 -> (frequencyMhz - 5000) / 5
        frequencyMhz in 5955..7115 -> (frequencyMhz - 5950) / 5
        else -> 0
    }

    fun bandLabel(frequencyMhz: Int): String = when {
        frequencyMhz in 2400..2500 -> "2.4 GHz"
        frequencyMhz in 4900..5895 -> "5 GHz"
        frequencyMhz in 5925..7125 -> "6 GHz"
        frequencyMhz > 0 -> "$frequencyMhz MHz"
        else -> "unknown"
    }
}
