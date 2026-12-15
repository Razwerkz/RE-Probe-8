package com.redline.reprobe8.camera

const val PERMISSION_ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"

data class ConnectedWifiStatus(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequencyMhz: Int,
    val latencyMs: Long?,
)

data class WifiPinSnapshot(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequencyMhz: Int,
    val latencyMs: Long?,
)

fun ConnectedWifiStatus.toPinSnapshot(): WifiPinSnapshot = WifiPinSnapshot(
    ssid = ssid,
    bssid = bssid,
    rssi = rssi,
    frequencyMhz = frequencyMhz,
    latencyMs = latencyMs,
)

sealed interface WifiConnectionOutcome {
    data class Success(val status: ConnectedWifiStatus) : WifiConnectionOutcome
    data class Failure(val message: String) : WifiConnectionOutcome
}

object WifiSignalAr {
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

    fun signalLevel(rssi: Int): Int = when {
        rssi >= -50 -> 4
        rssi >= -60 -> 3
        rssi >= -70 -> 2
        rssi >= -80 -> 1
        else -> 0
    }

    fun signalPercent(rssi: Int): Int = (((rssi + 100) * 100) / 70).coerceIn(0, 100)

    fun formatLatency(latencyMs: Long?): String =
        if (latencyMs == null) "— ms" else "${latencyMs.coerceAtLeast(0)} ms"

    fun ipv4FromDhcpInt(value: Int): String? {
        if (value == 0) return null
        return "${value and 0xFF}.${(value ushr 8) and 0xFF}.${(value ushr 16) and 0xFF}.${(value ushr 24) and 0xFF}"
    }
}
