package com.redline.reprobe8.camera

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

sealed interface WifiScanOutcome {
    data class Success(val networks: List<WifiSignal>) : WifiScanOutcome
    data class Failure(val message: String) : WifiScanOutcome
}

class WifiArScanner(private val context: Context) {
    suspend fun scan(triggerScan: Boolean = true): WifiScanOutcome = withContext(Dispatchers.IO) {
        val manager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return@withContext WifiScanOutcome.Failure("Wi-Fi service unavailable.")
        try {
            if (triggerScan) {
                val started = runCatching { manager.startScan() }.getOrDefault(false)
                if (started) delay(1200L)
            }
            val networks = manager.scanResults.orEmpty().mapNotNull { result ->
                val ssid = result.SSID?.trim().orEmpty()
                val bssid = result.BSSID?.trim().orEmpty()
                if (ssid.isEmpty() && bssid.isEmpty()) {
                    null
                } else {
                    WifiSignal(
                        ssid = ssid.ifBlank { "<hidden>" },
                        bssid = bssid.ifBlank { "unknown" },
                        rssi = result.level,
                        frequencyMhz = result.frequency,
                    )
                }
            }
            WifiScanOutcome.Success(WifiSignalAr.organize(networks))
        } catch (error: SecurityException) {
            WifiScanOutcome.Failure("Wi-Fi scan requires location permission and location services enabled.")
        } catch (error: Exception) {
            WifiScanOutcome.Failure("Wi-Fi scan failed: ${error.message ?: error::class.simpleName ?: "unknown error"}")
        }
    }
}
