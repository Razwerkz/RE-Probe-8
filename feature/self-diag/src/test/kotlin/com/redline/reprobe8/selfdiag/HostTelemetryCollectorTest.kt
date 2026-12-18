package com.redline.reprobe8.selfdiag

import com.redline.reprobe8.plugin.DeclaredPermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostTelemetryCollectorTest {

    @Test
    fun `buildSelfDiagReport includes battery memory thermal and permission audit`() {
        val telemetry = HostTelemetry(
            batteryVoltageMv = 4321,
            batteryCurrentUa = -512000,
            batteryTempC = 31.5,
            chargingState = "DISCHARGING",
            powerSource = "BATTERY",
            totalRamBytes = 16L * 1024 * 1024 * 1024,
            availableRamBytes = 7L * 1024 * 1024 * 1024,
            thermalStatus = "LIGHT",
            permissions = listOf(
                PermissionAudit(DeclaredPermissions.CAMERA, granted = false),
                PermissionAudit(DeclaredPermissions.INTERNET, granted = true),
            ),
            collectedAtEpochMs = 1_700_000_000_000L,
        )

        val report = buildSelfDiagReport(telemetry)

        assertEquals("SELF_DIAG", report.mode)
        assertEquals(1_700_000_000_000L, report.generatedAtEpochMs)
        assertEquals("4321", report.metrics["battery.voltage_mv"])
        assertEquals("-512000", report.metrics["battery.current_ua"])
        assertEquals("31.5", report.metrics["battery.temp_c"])
        assertEquals("DISCHARGING", report.metrics["battery.charging_state"])
        assertEquals("BATTERY", report.metrics["battery.power_source"])
        assertEquals("16384", report.metrics["memory.total_mb"])
        assertEquals("7168", report.metrics["memory.available_mb"])
        assertEquals("LIGHT", report.metrics["power.thermal_status"])
        assertEquals("DENIED", report.permissions["CAMERA"])
        assertEquals("GRANTED", report.permissions["INTERNET"])
        assertTrue(report.findings.any { it.contains("CAMERA") })
        assertTrue(report.summary.startsWith("Self-Diagnosis snapshot:"))
        assertTrue(report.summary.contains("4321 mV"))
        assertTrue(report.notes.contains("Collected on-device by Self-Diagnosis readiness screen"))

        val json = report.toCompactPromptJson()
        assertTrue(json.contains("\"mode\":\"SELF_DIAG\""))
        assertFalse(json.contains('\n'))
    }

    @Test
    fun `buildSelfDiagReport omits unavailable battery readings and notes all granted`() {
        val telemetry = HostTelemetry(
            batteryVoltageMv = null,
            batteryCurrentUa = null,
            batteryTempC = null,
            chargingState = "UNKNOWN",
            powerSource = "BATTERY",
            totalRamBytes = 8L * 1024 * 1024 * 1024,
            availableRamBytes = 4L * 1024 * 1024 * 1024,
            thermalStatus = "NONE",
            permissions = DeclaredPermissions.ALL.map { PermissionAudit(it, granted = true) },
            collectedAtEpochMs = 42L,
        )

        val report = buildSelfDiagReport(telemetry)

        assertFalse(report.metrics.containsKey("battery.voltage_mv"))
        assertFalse(report.metrics.containsKey("battery.current_ua"))
        assertFalse(report.metrics.containsKey("battery.temp_c"))
        assertEquals("UNKNOWN", report.metrics["battery.charging_state"])
        assertEquals(DeclaredPermissions.ALL.size, report.permissions.size)
        assertTrue(report.permissions.values.all { it == "GRANTED" })
        assertTrue(report.findings.any { it.contains("All declared permissions granted") })
    }

    @Test
    fun `permission audit list covers all declared Android 17 permissions`() {
        assertEquals(
            listOf(
                "android.permission.INTERNET",
                "android.permission.USE_LOOPBACK_INTERFACE",
                "android.permission.ACCESS_LOCAL_NETWORK",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.ACCESS_WIFI_STATE",
                "android.permission.BLUETOOTH_SCAN",
                "android.permission.BLUETOOTH_CONNECT",
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.CAMERA",
                "android.permission.ACCESS_HID",
            ),
            DeclaredPermissions.ALL,
        )
        assertEquals("USE_LOOPBACK_INTERFACE", shortPermissionLabel(DeclaredPermissions.USE_LOOPBACK_INTERFACE))
        assertEquals("CAMERA", shortPermissionLabel(DeclaredPermissions.CAMERA))
    }

    @Test
    fun `thermal status labels map PowerManager levels`() {
        assertEquals("NONE", HostTelemetryCollector.thermalStatusLabel(0))
        assertEquals("LIGHT", HostTelemetryCollector.thermalStatusLabel(1))
        assertEquals("MODERATE", HostTelemetryCollector.thermalStatusLabel(2))
        assertEquals("SEVERE", HostTelemetryCollector.thermalStatusLabel(3))
        assertEquals("CRITICAL", HostTelemetryCollector.thermalStatusLabel(4))
        assertEquals("EMERGENCY", HostTelemetryCollector.thermalStatusLabel(5))
        assertEquals("SHUTDOWN", HostTelemetryCollector.thermalStatusLabel(6))
    }

    @Test
    fun `collectHostTelemetrySafely degrades gracefully when all host APIs throw`() {
        val telemetry = collectHostTelemetrySafely(
            collectBattery = { throw IllegalStateException("battery failed") },
            collectMemory = { throw SecurityException("memory failed") },
            collectThermal = { throw RuntimeException("thermal failed") },
            collectPermissions = { throw RuntimeException("permissions failed") },
            now = { 1234L },
        )

        assertNull(telemetry.batteryVoltageMv)
        assertNull(telemetry.batteryCurrentUa)
        assertNull(telemetry.batteryTempC)
        assertEquals("UNKNOWN", telemetry.chargingState)
        assertEquals("UNKNOWN", telemetry.powerSource)
        assertEquals(0L, telemetry.totalRamBytes)
        assertEquals(0L, telemetry.availableRamBytes)
        assertEquals("UNKNOWN", telemetry.thermalStatus)
        assertEquals(DeclaredPermissions.ALL.size, telemetry.permissions.size)
        assertTrue(telemetry.permissions.none { it.granted })
        assertEquals(1234L, telemetry.collectedAtEpochMs)
        assertEquals(listOf("battery", "memory", "thermal", "permissions"), telemetry.degradedSources)

        val report = buildSelfDiagReport(telemetry)
        assertTrue(report.notes.any { it.contains("Degraded telemetry sources") })
        assertEquals("SELF_DIAG", report.mode)
        assertEquals("UNKNOWN", report.metrics["power.thermal_status"])
    }

    @Test
    fun `collectHostTelemetrySafely keeps healthy sources when one source throws`() {
        val telemetry = collectHostTelemetrySafely(
            collectBattery = { BatterySnapshot(4200, -500000, 30.0, "DISCHARGING", "BATTERY") },
            collectMemory = { throw SecurityException("memory failed") },
            collectThermal = { "LIGHT" },
            collectPermissions = { listOf(PermissionAudit(DeclaredPermissions.CAMERA, true)) },
            now = { 99L },
        )

        assertEquals(4200, telemetry.batteryVoltageMv)
        assertEquals(-500000, telemetry.batteryCurrentUa)
        assertEquals(30.0, telemetry.batteryTempC!!, 0.001)
        assertEquals("DISCHARGING", telemetry.chargingState)
        assertEquals(0L, telemetry.totalRamBytes)
        assertEquals("LIGHT", telemetry.thermalStatus)
        assertEquals(listOf(PermissionAudit(DeclaredPermissions.CAMERA, true)), telemetry.permissions)
        assertEquals(99L, telemetry.collectedAtEpochMs)
        assertEquals(listOf("memory"), telemetry.degradedSources)
    }

    @Test
    fun `permission guidance identifies modes and permission type`() {
        val camera = permissionGuidance(DeclaredPermissions.CAMERA)
        assertTrue(camera.runtime)
        assertTrue(camera.purpose.contains("Camera"))

        val internet = permissionGuidance(DeclaredPermissions.INTERNET)
        assertFalse(internet.runtime)
        assertTrue(internet.purpose.contains("Inference"))

        val local = permissionGuidance(DeclaredPermissions.ACCESS_LOCAL_NETWORK)
        assertTrue(local.runtime)
        assertTrue(local.purpose.contains("Network"))
    }

    @Test
    fun `service checks derive health url from configured llm base url`() {
        assertEquals(
            "http://127.0.0.1:9090/health",
            SelfDiagServiceChecks.inferenceHealthUrl("http://127.0.0.1:9090/v1"),
        )
        assertEquals(
            "https://localhost:8443/health",
            SelfDiagServiceChecks.inferenceHealthUrl("https://localhost:8443/v1/"),
        )
        assertEquals(
            "http://127.0.0.1:8080/health",
            SelfDiagServiceChecks.inferenceHealthUrl("   "),
        )
    }

    @Test
    fun `extended diagnostics are included in report metrics findings and notes`() {
        val readiness = listOf(
            ReadinessCheck("Camera", CheckStatus.OK, "ready"),
            ReadinessCheck("Bluetooth", CheckStatus.WARN, "Bluetooth is turned off"),
        )
        val telemetry = HostTelemetry(
            batteryVoltageMv = 4000,
            batteryCurrentUa = -100,
            batteryTempC = 30.0,
            chargingState = "DISCHARGING",
            powerSource = "BATTERY",
            totalRamBytes = 8L * 1024 * 1024 * 1024,
            availableRamBytes = 4L * 1024 * 1024 * 1024,
            thermalStatus = "LIGHT",
            permissions = emptyList(),
            collectedAtEpochMs = 77L,
            lowMemory = true,
            memoryThresholdBytes = 512L * 1024 * 1024,
            storageFreeBytes = 10L * 1024 * 1024 * 1024,
            storageTotalBytes = 64L * 1024 * 1024 * 1024,
            appHeapUsedBytes = 128L * 1024 * 1024,
            appHeapLimitBytes = 512L * 1024 * 1024,
            thermalHeadroom = 0.4f,
            deviceModel = "Google Pixel",
            androidVersion = "17",
            sdkInt = 37,
            securityPatch = "2026-12-01",
            supportedAbis = "arm64-v8a",
            displaySummary = "1080x2364 @ 420dpi",
            uptimeMs = 3_661_000L,
            connectivityLines = listOf("Active transports: WIFI", "DNS: 192.168.1.1"),
            readiness = readiness,
        )

        val report = buildSelfDiagReport(telemetry)

        assertEquals("true", report.metrics["memory.low"])
        assertEquals("512", report.metrics["memory.threshold_mb"])
        assertEquals("10240", report.metrics["storage.free_mb"])
        assertEquals("65536", report.metrics["storage.total_mb"])
        assertEquals("128", report.metrics["app.heap_used_mb"])
        assertEquals("0.40", report.metrics["power.thermal_headroom"])
        assertEquals("Google Pixel", report.metrics["device.model"])
        assertEquals("37", report.metrics["device.sdk"])
        assertTrue(report.findings.any { it.contains("Low-memory flag") })
        assertTrue(report.findings.any { it.contains("Readiness checks: 1 OK, 1 WARN, 0 FAIL") })
        assertTrue(report.findings.any { it.contains("Bluetooth: Bluetooth is turned off") })
        assertTrue(report.notes.any { it.contains("Network: Active transports: WIFI") })
    }
}
