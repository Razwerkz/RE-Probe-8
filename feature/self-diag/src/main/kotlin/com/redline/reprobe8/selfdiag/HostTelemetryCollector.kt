package com.redline.reprobe8.selfdiag

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.PowerManager
import com.redline.reprobe8.diagnostics.ProbeReport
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
    metrics["power.thermal_status"] = telemetry.thermalStatus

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
    }

    val voltageText = telemetry.batteryVoltageMv?.let { "$it mV" } ?: "voltage n/a"
    val summary = "Self-Diagnosis snapshot: $voltageText, ${telemetry.chargingState} (${telemetry.powerSource}), " +
        "$availableMb/$totalMb MB RAM free, thermal ${telemetry.thermalStatus}"

    val notes = buildList {
        add("Collected on-device by Self-Diagnosis readiness screen")
        if (telemetry.degradedSources.isNotEmpty()) {
            add("Degraded telemetry sources: ${telemetry.degradedSources.joinToString(", ")}")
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
    )
}

class HostTelemetryCollector(private val context: Context) {

    fun collect(): HostTelemetry = collectHostTelemetrySafely(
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
        return MemorySnapshot(totalBytes = info.totalMem, availableBytes = info.availMem)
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
