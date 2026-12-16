package com.redline.reprobe8.selfdiag

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.PowerManager
import com.redline.reprobe8.diagnostics.ProbeReport
import com.redline.reprobe8.network.NetworkProbeEngine
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.ProbeMode
import java.util.Locale

data class PermissionAudit(
    val permission: String,
    val granted: Boolean,
)

data class HostTelemetry(
    val batteryVoltageMv: Int?,
    val batteryCurrentUa: Int?,
    val batteryTempC: Double?,
    val chargingState: String,
    val powerSource: String,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val thermalStatus: String,
    val permissions: List<PermissionAudit>,
    val collectedAtEpochMs: Long,
    val degradedSources: List<String> = emptyList(),
    val lowMemory: Boolean = false,
    val memoryThresholdBytes: Long = 0L,
    val storageFreeBytes: Long = 0L,
    val storageTotalBytes: Long = 0L,
    val appHeapUsedBytes: Long = 0L,
    val appHeapLimitBytes: Long = 0L,
    val thermalHeadroom: Float? = null,
    val deviceModel: String = "UNKNOWN",
    val androidVersion: String = "UNKNOWN",
    val sdkInt: Int = 0,
    val securityPatch: String = "UNKNOWN",
    val supportedAbis: String = "UNKNOWN",
    val displaySummary: String = "UNKNOWN",
    val uptimeMs: Long = 0L,
    val connectivityLines: List<String> = emptyList(),
    val readiness: List<ReadinessCheck> = emptyList(),
)

fun shortPermissionLabel(permission: String): String = permission.substringAfterLast('.')

fun buildSelfDiagReport(telemetry: HostTelemetry): ProbeReport {
    val totalMb = telemetry.totalRamBytes / BYTES_PER_MB
    val availableMb = telemetry.availableRamBytes / BYTES_PER_MB

    val metrics = LinkedHashMap<String, String>()
    telemetry.batteryVoltageMv?.let { metrics["battery.voltage_mv"] = it.toString() }
    telemetry.batteryCurrentUa?.let { metrics["battery.current_ua"] = it.toString() }
    telemetry.batteryTempC?.let { metrics["battery.temp_c"] = String.format(Locale.US, "%.1f", it) }
    metrics["battery.charging_state"] = telemetry.chargingState
    metrics["battery.power_source"] = telemetry.powerSource
    metrics["memory.total_mb"] = totalMb.toString()
    metrics["memory.available_mb"] = availableMb.toString()
    metrics["memory.low"] = telemetry.lowMemory.toString()
    if (telemetry.memoryThresholdBytes > 0L) {
        metrics["memory.threshold_mb"] = (telemetry.memoryThresholdBytes / BYTES_PER_MB).toString()
    }
    if (telemetry.storageTotalBytes > 0L) {
        metrics["storage.free_mb"] = (telemetry.storageFreeBytes / BYTES_PER_MB).toString()
        metrics["storage.total_mb"] = (telemetry.storageTotalBytes / BYTES_PER_MB).toString()
    }
    if (telemetry.appHeapLimitBytes > 0L) {
        metrics["app.heap_used_mb"] = (telemetry.appHeapUsedBytes / BYTES_PER_MB).toString()
        metrics["app.heap_limit_mb"] = (telemetry.appHeapLimitBytes / BYTES_PER_MB).toString()
    }
    metrics["power.thermal_status"] = telemetry.thermalStatus
    telemetry.thermalHeadroom?.let {
        metrics["power.thermal_headroom"] = String.format(Locale.US, "%.2f", it)
    }
    if (telemetry.sdkInt > 0) {
        metrics["device.model"] = telemetry.deviceModel
        metrics["device.android"] = telemetry.androidVersion
        metrics["device.sdk"] = telemetry.sdkInt.toString()
        metrics["device.security_patch"] = telemetry.securityPatch
        metrics["device.abis"] = telemetry.supportedAbis
        metrics["device.display"] = telemetry.displaySummary
        metrics["device.uptime_ms"] = telemetry.uptimeMs.toString()
    }

    val permissions = LinkedHashMap<String, String>()
    telemetry.permissions.forEach { audit ->
        permissions[shortPermissionLabel(audit.permission)] = if (audit.granted) "GRANTED" else "DENIED"
    }

    val findings = buildList {
        add("RAM available $availableMb MB of $totalMb MB")
        add("Thermal status ${telemetry.thermalStatus}")
        val denied = telemetry.permissions.filterNot { it.granted }
        if (denied.isEmpty()) {
            add("All declared permissions granted")
        } else {
            add("Denied permissions: ${denied.joinToString(", ") { shortPermissionLabel(it.permission) }}")
        }
        if (telemetry.lowMemory) add("Low-memory flag is set")
        if (telemetry.storageTotalBytes > 0L) {
            val freeMb = telemetry.storageFreeBytes / BYTES_PER_MB
            add("Storage free $freeMb MB")
        }
        if (telemetry.readiness.isNotEmpty()) {
            val ok = telemetry.readiness.count { it.status == CheckStatus.OK }
            val warn = telemetry.readiness.count { it.status == CheckStatus.WARN }
            val fail = telemetry.readiness.count { it.status == CheckStatus.FAIL }
            add("Readiness checks: $ok OK, $warn WARN, $fail FAIL")
            telemetry.readiness.filter { it.status != CheckStatus.OK }.forEach { check ->
                add("${check.name}: ${check.detail}")
            }
        }
    }

    val voltageText = telemetry.batteryVoltageMv?.let { "$it mV" } ?: "voltage n/a"
    val summary = "Self-Diagnosis snapshot: $voltageText, ${telemetry.chargingState} (${telemetry.powerSource}), " +
        "$availableMb/$totalMb MB RAM free, thermal ${telemetry.thermalStatus}"

    val notes = buildList {
        add("Collected on-device by Self-Diagnosis readiness screen")
        if (telemetry.degradedSources.isNotEmpty()) {
            add("Degraded telemetry sources: ${telemetry.degradedSources.joinToString(", ")}")
        }
        telemetry.connectivityLines.take(20).forEach { line ->
            add("Network: $line")
        }
    }

    return ProbeReport(
        mode = ProbeMode.SELF_DIAG.name,
        generatedAtEpochMs = telemetry.collectedAtEpochMs,
        summary = summary,
        metrics = metrics,
        permissions = permissions,
        findings = findings,
        notes = notes,
    )
}

private const val BYTES_PER_MB = 1024L * 1024L

internal data class BatterySnapshot(
    val voltageMv: Int?,
    val currentUa: Int?,
    val tempC: Double?,
    val chargingState: String,
    val powerSource: String,
)

internal data class MemorySnapshot(
    val totalBytes: Long,
    val availableBytes: Long,
    val lowMemory: Boolean = false,
    val thresholdBytes: Long = 0L,
)

/**
 * Runs each host telemetry source defensively so an OEM framework quirk in one
 * API degrades that reading instead of crashing or stranding the Self-Diagnosis screen.
 */
internal fun collectHostTelemetrySafely(
    collectBattery: () -> BatterySnapshot,
    collectMemory: () -> MemorySnapshot,
    collectThermal: () -> String,
    collectPermissions: () -> List<PermissionAudit>,
    now: () -> Long = { System.currentTimeMillis() },
): HostTelemetry {
    val degraded = mutableListOf<String>()
    val battery = runCatching(collectBattery)
        .getOrElse {
            degraded += "battery"
            BatterySnapshot(null, null, null, "UNKNOWN", "UNKNOWN")
        }
    val memory = runCatching(collectMemory)
        .getOrElse {
            degraded += "memory"
            MemorySnapshot(0L, 0L)
        }
    val thermal = runCatching(collectThermal)
        .getOrElse {
            degraded += "thermal"
            "UNKNOWN"
        }
    val permissions = runCatching(collectPermissions)
        .getOrElse {
            degraded += "permissions"
            DeclaredPermissions.ALL.map { PermissionAudit(it, granted = false) }
        }
    return HostTelemetry(
        batteryVoltageMv = battery.voltageMv,
        batteryCurrentUa = battery.currentUa,
        batteryTempC = battery.tempC,
        chargingState = battery.chargingState,
        powerSource = battery.powerSource,
        totalRamBytes = memory.totalBytes,
        availableRamBytes = memory.availableBytes,
        thermalStatus = thermal,
        permissions = permissions,
        collectedAtEpochMs = now(),
        degradedSources = degraded,
        lowMemory = memory.lowMemory,
        memoryThresholdBytes = memory.thresholdBytes,
    )
}

class HostTelemetryCollector(private val context: Context) {

    fun collect(): HostTelemetry {
        val base = collectHostTelemetrySafely(
            collectBattery = { collectBattery() },
            collectMemory = { collectMemory() },
            collectThermal = {
                val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                thermalStatusLabel(powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE)
            },
            collectPermissions = {
                DeclaredPermissions.ALL.map { permission ->
                    val granted = runCatching {
                        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
                    }.getOrDefault(false)
                    PermissionAudit(permission = permission, granted = granted)
                }
            },
        )
        val degraded = base.degradedSources.toMutableList()
        val storage = runCatching { collectStorageSnapshot(context) }.getOrElse {
            degraded += "storage"
            StorageSnapshot(0L, 0L)
        }
        val runtime = Runtime.getRuntime()
        val heapUsed = runtime.totalMemory() - runtime.freeMemory()
        val heapLimit = runtime.maxMemory()
        val thermalHeadroom = runCatching {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            powerManager?.getThermalHeadroom(10)?.takeIf { it.isFinite() && it >= 0f }
        }.getOrElse {
            degraded += "thermal_headroom"
            null
        }
        val device = runCatching { collectDeviceSnapshot(context) }.getOrElse {
            degraded += "device"
            DeviceSnapshot()
        }
        val connectivity = runCatching {
            when (val result = NetworkProbeEngine(context).localSnapshotNow()) {
                is NetworkProbeEngine.ProbeResult.Success -> result.lines
                is NetworkProbeEngine.ProbeResult.Failure -> listOf(result.message)
            }
        }.getOrElse {
            degraded += "connectivity"
            listOf("Connectivity snapshot unavailable: ${it.message ?: it::class.simpleName}")
        }
        val readiness = runCatching { SelfDiagChecks(context).collect() }.getOrElse {
            degraded += "readiness"
            emptyList()
        }
        return base.copy(
            storageFreeBytes = storage.freeBytes,
            storageTotalBytes = storage.totalBytes,
            appHeapUsedBytes = heapUsed,
            appHeapLimitBytes = heapLimit,
            thermalHeadroom = thermalHeadroom,
            deviceModel = device.model,
            androidVersion = device.androidVersion,
            sdkInt = device.sdkInt,
            securityPatch = device.securityPatch,
            supportedAbis = device.abis,
            displaySummary = device.displaySummary,
            uptimeMs = device.uptimeMs,
            connectivityLines = connectivity,
            readiness = readiness,
            degradedSources = degraded.distinct(),
        )
    }

    private fun collectBattery(): BatterySnapshot {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val voltage = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, Int.MIN_VALUE)?.takeIf { it > 0 }
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val chargingState = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "CHARGING"
            BatteryManager.BATTERY_STATUS_FULL -> "FULL"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "DISCHARGING"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "NOT_CHARGING"
            else -> "UNKNOWN"
        }
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val powerSource = when {
            plugged and BatteryManager.BATTERY_PLUGGED_AC != 0 -> "AC"
            plugged and BatteryManager.BATTERY_PLUGGED_USB != 0 -> "USB"
            plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> "WIRELESS"
            else -> "BATTERY"
        }
        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val currentUa = batteryManager
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            ?.takeIf { it != Int.MIN_VALUE && it != 0 }
            ?: batteryManager
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
                ?.takeIf { it != Int.MIN_VALUE && it != 0 }
        return BatterySnapshot(
            voltageMv = voltage,
            currentUa = currentUa,
            tempC = tempTenths?.let { it / 10.0 },
            chargingState = chargingState,
            powerSource = powerSource,
        )
    }

    private fun collectMemory(): MemorySnapshot {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(info)
        return MemorySnapshot(
            totalBytes = info.totalMem,
            availableBytes = info.availMem,
            lowMemory = info.lowMemory,
            thresholdBytes = info.threshold,
        )
    }

    companion object {
        fun thermalStatusLabel(status: Int): String = when (status) {
            PowerManager.THERMAL_STATUS_NONE -> "NONE"
            PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
            PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
            PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
            PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
            else -> "UNKNOWN_$status"
        }
    }
}
