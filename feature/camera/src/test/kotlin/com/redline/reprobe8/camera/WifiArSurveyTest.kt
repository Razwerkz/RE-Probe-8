package com.redline.reprobe8.camera

import com.redline.reprobe8.diagnostics.ProbeReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiArSurveyTest {

    private fun samplePins(): List<WifiArSurveyPin> = listOf(
        WifiArSurveyPin(
            id = 1,
            worldX = 0f,
            worldZ = 0f,
            snapshot = WifiPinSnapshot(
                ssid = "LabNet",
                bssid = "aa:bb:cc:dd:ee:01",
                rssi = -45,
                frequencyMhz = 5180,
                latencyMs = 12L,
                wifiStandard = "Wi-Fi 6",
                isRoamPoint = false,
            ),
        ),
        WifiArSurveyPin(
            id = 2,
            worldX = 3f,
            worldZ = 4f,
            snapshot = WifiPinSnapshot(
                ssid = "LabNet",
                bssid = "aa:bb:cc:dd:ee:02",
                rssi = -80,
                frequencyMhz = 5180,
                latencyMs = 70L,
                wifiStandard = "Wi-Fi 6",
                isRoamPoint = true,
            ),
        ),
        WifiArSurveyPin(
            id = 3,
            worldX = 1f,
            worldZ = 0f,
            snapshot = null,
        ),
    )

    @Test
    fun `summary computes rssi stats worst dead zone roam count and latency spikes`() {
        val summary = summarizeWifiArSurvey(samplePins())

        assertEquals(3, summary.pinCount)
        assertEquals(-80, summary.rssiMin)
        assertEquals(-45, summary.rssiMax)
        assertEquals(-62.5, summary.rssiAvg ?: 0.0, 0.001)
        assertEquals(2, summary.worstDeadZonePinId)
        assertEquals(-80, summary.worstDeadZoneRssi)
        assertEquals(5f, summary.worstDeadZoneOffsetMeters ?: 0f, 0.0001f)
        assertEquals(1, summary.roamCount)
        assertEquals(1, summary.latencySpikeCount)
        assertEquals(70L, summary.latencyMaxMs)
    }

    @Test
    fun `empty survey summary is safe`() {
        val summary = summarizeWifiArSurvey(emptyList())
        assertEquals(0, summary.pinCount)
        assertEquals(null, summary.rssiMin)
        assertEquals(null, summary.rssiMax)
        assertEquals(null, summary.rssiAvg)
        assertEquals(null, summary.worstDeadZoneOffsetMeters)
        assertEquals(0, summary.roamCount)
        assertEquals(0, summary.latencySpikeCount)
    }

    @Test
    fun `survey report emits compact camera ProbeReport with metrics and findings`() {
        val report = buildWifiArSurveyReport(samplePins(), generatedAtEpochMs = 1_700_000_000_000L)

        assertEquals("CAMERA", report.mode)
        assertEquals(1_700_000_000_000L, report.generatedAtEpochMs)
        assertEquals("3", report.metrics["wifi_ar.pin_count"])
        assertEquals("-80", report.metrics["wifi_ar.rssi_min_dbm"])
        assertEquals("-45", report.metrics["wifi_ar.rssi_max_dbm"])
        assertEquals("-62.5", report.metrics["wifi_ar.rssi_avg_dbm"])
        assertEquals("5.00", report.metrics["wifi_ar.worst_dead_zone_offset_m"])
        assertEquals("1", report.metrics["wifi_ar.bssid_roam_count"])
        assertEquals("1", report.metrics["wifi_ar.latency_spike_count"])
        assertEquals("70", report.metrics["wifi_ar.latency_max_ms"])
        assertTrue(report.summary.contains("3 pins"))
        assertTrue(report.findings.any { it.contains("pin 2") && it.contains("-80 dBm") && it.contains("5.00 m") })
        assertNotNull(report.findings.firstOrNull { it.contains("BSSID roam") })

        val json = report.toCompactPromptJson()
        assertTrue(json.contains("\"mode\":\"CAMERA\""))
        assertTrue(json.contains("\"wifi_ar.worst_dead_zone_offset_m\":\"5.00\""))
        assertTrue(json.startsWith("{\"mode\":\"CAMERA\""))
    }

    @Test
    fun `probe report mode is compatible with serialized probe report`() {
        val report: ProbeReport = buildWifiArSurveyReport(emptyList(), generatedAtEpochMs = 5L)
        assertEquals("CAMERA", report.mode)
        assertEquals("0", report.metrics["wifi_ar.pin_count"])
        assertEquals(5L, report.generatedAtEpochMs)
        assertTrue(report.summary.contains("no pins"))
    }
}
