package com.redline.reprobe8.camera

import com.redline.reprobe8.diagnostics.ProbeReport
import java.util.Locale
import kotlin.math.sqrt

data class ConnectedWifiStatus(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequencyMhz: Int,
    val latencyMs: Long?,
    val txLinkSpeedMbps: Int = 0,
    val rxLinkSpeedMbps: Int = 0,
    val wifiStandard: String = "Unknown",
    val channelWidthMhz: Int = 0,
    val isRoamPoint: Boolean = false,
    val rttDistanceMm: Int? = null,
)

data class WifiPinSnapshot(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequencyMhz: Int,
    val latencyMs: Long?,
    val txLinkSpeedMbps: Int = 0,
    val rxLinkSpeedMbps: Int = 0,
    val wifiStandard: String = "Unknown",
    val channelWidthMhz: Int = 0,
    val isRoamPoint: Boolean = false,
    val rttDistanceMm: Int? = null,
)

fun ConnectedWifiStatus.toPinSnapshot(): WifiPinSnapshot = WifiPinSnapshot(
    ssid = ssid,
    bssid = bssid,
    rssi = rssi,
    frequencyMhz = frequencyMhz,
    latencyMs = latencyMs,
    txLinkSpeedMbps = txLinkSpeedMbps,
    rxLinkSpeedMbps = rxLinkSpeedMbps,
    wifiStandard = wifiStandard,
    channelWidthMhz = channelWidthMhz,
    isRoamPoint = isRoamPoint,
    rttDistanceMm = rttDistanceMm,
)

sealed interface WifiConnectionOutcome {
    data class Success(val status: ConnectedWifiStatus) : WifiConnectionOutcome
    data class Failure(val message: String) : WifiConnectionOutcome
}

data class WifiArSurveyPin(
    val id: Int,
    val worldX: Float,
    val worldZ: Float,
    val snapshot: WifiPinSnapshot?,
)

data class WifiArSurveySummary(
    val pinCount: Int,
    val rssiMin: Int?,
    val rssiMax: Int?,
    val rssiAvg: Double?,
    val worstDeadZoneOffsetMeters: Float?,
    val worstDeadZonePinId: Int?,
    val worstDeadZoneRssi: Int?,
    val roamCount: Int,
    val latencySpikeCount: Int,
    val latencyMaxMs: Long?,
)

fun summarizeWifiArSurvey(pins: List<WifiArSurveyPin>): WifiArSurveySummary {
    val rssiPins = pins.mapNotNull { pin -> pin.snapshot?.let { snapshot -> pin to snapshot.rssi } }
    val rssis = rssiPins.map { it.second }
    val worst = rssiPins.minByOrNull { it.second }
    val best = rssiPins.maxByOrNull { it.second }
    val worstOffset = if (worst != null && best != null) {
        val dx = worst.first.worldX - best.first.worldX
        val dz = worst.first.worldZ - best.first.worldZ
        sqrt(dx * dx + dz * dz)
    } else {
        null
    }
    val latencies = pins.mapNotNull { it.snapshot?.latencyMs }
    return WifiArSurveySummary(
        pinCount = pins.size,
        rssiMin = rssis.minOrNull(),
        rssiMax = rssis.maxOrNull(),
        rssiAvg = rssis.takeIf { it.isNotEmpty() }?.average(),
        worstDeadZoneOffsetMeters = worstOffset,
        worstDeadZonePinId = worst?.first?.id,
        worstDeadZoneRssi = worst?.second,
        roamCount = pins.count { it.snapshot?.isRoamPoint == true },
        latencySpikeCount = latencies.count { it >= WifiSignalAr.LATENCY_SPIKE_THRESHOLD_MS },
        latencyMaxMs = latencies.maxOrNull(),
    )
}

fun buildWifiArSurveyReport(
    pins: List<WifiArSurveyPin>,
    generatedAtEpochMs: Long = System.currentTimeMillis(),
): ProbeReport {
    val summary = summarizeWifiArSurvey(pins)
    val avgLabel = summary.rssiAvg?.let { String.format(Locale.US, "%.1f", it) } ?: "n/a"
    val offsetLabel = summary.worstDeadZoneOffsetMeters
        ?.let { String.format(Locale.US, "%.2f", it) }
        ?: "n/a"
    val metrics = buildMap {
        put("wifi_ar.pin_count", summary.pinCount.toString())
        summary.rssiMin?.let { put("wifi_ar.rssi_min_dbm", it.toString()) }
        summary.rssiMax?.let { put("wifi_ar.rssi_max_dbm", it.toString()) }
        summary.rssiAvg?.let { put("wifi_ar.rssi_avg_dbm", avgLabel) }
        summary.worstDeadZoneOffsetMeters?.let {
            put("wifi_ar.worst_dead_zone_offset_m", offsetLabel)
        }
        summary.worstDeadZonePinId?.let {
            put("wifi_ar.worst_dead_zone_pin_id", it.toString())
        }
        summary.worstDeadZoneRssi?.let {
            put("wifi_ar.worst_dead_zone_rssi_dbm", it.toString())
        }
        put("wifi_ar.bssid_roam_count", summary.roamCount.toString())
        put("wifi_ar.latency_spike_count", summary.latencySpikeCount.toString())
        put(
            "wifi_ar.latency_spike_threshold_ms",
            WifiSignalAr.LATENCY_SPIKE_THRESHOLD_MS.toString(),
        )
        summary.latencyMaxMs?.let { put("wifi_ar.latency_max_ms", it.toString()) }
    }
    val summaryLine = when {
        summary.pinCount == 0 -> "Wi-Fi AR survey: no pins recorded."
        summary.rssiMin != null && summary.rssiMax != null ->
            "Wi-Fi AR survey: ${summary.pinCount} pins · " +
                "RSSI ${summary.rssiMin}..${summary.rssiMax} dBm (avg $avgLabel) · " +
                "${summary.roamCount} BSSID roams · ${summary.latencySpikeCount} latency spikes"

        else ->
            "Wi-Fi AR survey: ${summary.pinCount} pins · no Wi-Fi snapshots · " +
                "${summary.roamCount} BSSID roams · ${summary.latencySpikeCount} latency spikes"
    }
    val findings = buildList {
        if (summary.worstDeadZonePinId != null && summary.worstDeadZoneRssi != null) {
            add(
                "Worst dead zone: pin ${summary.worstDeadZonePinId} at " +
                    "${summary.worstDeadZoneRssi} dBm, $offsetLabel m from strongest pin.",
            )
        } else {
            add("Worst dead zone: no RSSI snapshots recorded.")
        }
        add("BSSID roam points: ${summary.roamCount}.")
        add(
            "Latency spikes (>= ${WifiSignalAr.LATENCY_SPIKE_THRESHOLD_MS} ms): " +
                "${summary.latencySpikeCount}.",
        )
    }
    return ProbeReport(
        mode = "CAMERA",
        generatedAtEpochMs = generatedAtEpochMs,
        summary = summaryLine,
        metrics = metrics,
        findings = findings,
        notes = listOf("Wi-Fi AR survey exported from the phone-local workbench."),
    )
}

object WifiSignalAr {
    const val STANDARD_11N = 4
    const val STANDARD_11AC = 5
    const val STANDARD_11AX = 6
    const val STANDARD_11BE = 8
    const val LATENCY_SPIKE_THRESHOLD_MS = 50L

    fun bandLabel(frequencyMhz: Int): String = when {
        frequencyMhz in 2400..2500 -> "2.4 GHz"
        frequencyMhz in 4900..5895 -> "5 GHz"
        frequencyMhz in 5925..7125 -> "6 GHz"
        frequencyMhz > 0 -> "$frequencyMhz MHz"
        else -> "unknown"
    }

    fun wifiStandardLabel(standard: Int, frequencyMhz: Int = 0): String = when (standard) {
        STANDARD_11AC -> "Wi-Fi 5"
        STANDARD_11AX -> if (bandLabel(frequencyMhz) == "6 GHz") "Wi-Fi 6E" else "Wi-Fi 6"
        STANDARD_11BE -> "Wi-Fi 7"
        STANDARD_11N -> "Wi-Fi 4"
        else -> "Unknown"
    }

    fun isRoamPoint(previousBssid: String?, currentBssid: String): Boolean {
        val current = currentBssid.trim()
        if (current.isEmpty() || current.equals("unknown", ignoreCase = true)) return false
        val previous = previousBssid?.trim().orEmpty()
        if (previous.isEmpty() || previous.equals("unknown", ignoreCase = true)) return false
        return !previous.equals(current, ignoreCase = true)
    }

    fun signalLevel(rssi: Int): Int = when {
        rssi >= -50 -> 4
        rssi >= -60 -> 3
        rssi >= -70 -> 2
        rssi >= -80 -> 1
        else -> 0
    }

    fun formatLatency(latencyMs: Long?): String =
        if (latencyMs == null) "— ms" else "${latencyMs.coerceAtLeast(0)} ms"

    fun ipv4FromDhcpInt(value: Int): String? {
        if (value == 0) return null
        return "${value and 0xFF}.${(value ushr 8) and 0xFF}.${(value ushr 16) and 0xFF}.${(value ushr 24) and 0xFF}"
    }
}
