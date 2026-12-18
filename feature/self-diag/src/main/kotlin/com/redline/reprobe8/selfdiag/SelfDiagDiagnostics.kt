package com.redline.reprobe8.selfdiag

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.usb.UsbManager
import android.location.LocationManager
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.plugin.DeclaredPermissions
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

enum class CheckStatus { OK, WARN, FAIL }

data class ReadinessCheck(
    val name: String,
    val status: CheckStatus,
    val detail: String,
)

data class PermissionGuidance(
    val purpose: String,
    val runtime: Boolean,
)

fun permissionGuidance(permission: String): PermissionGuidance = when (permission) {
    DeclaredPermissions.INTERNET -> PermissionGuidance("Inference, Network, REA and Hacking network access", runtime = false)
    DeclaredPermissions.USE_LOOPBACK_INTERFACE -> PermissionGuidance("Loopback LLM, REA MCP and PC tether", runtime = false)
    DeclaredPermissions.ACCESS_LOCAL_NETWORK -> PermissionGuidance("Network probes, discovery and Hacking tools", runtime = true)
    DeclaredPermissions.ACCESS_NETWORK_STATE -> PermissionGuidance("Connectivity snapshot and Self-Diagnosis", runtime = false)
    DeclaredPermissions.ACCESS_WIFI_STATE -> PermissionGuidance("Camera Wi-Fi AR and Wi-Fi survey", runtime = false)
    DeclaredPermissions.BLUETOOTH_SCAN -> PermissionGuidance("Bluetooth BLE/Classic discovery", runtime = true)
    DeclaredPermissions.BLUETOOTH_CONNECT -> PermissionGuidance("Bluetooth GATT and Classic device info", runtime = true)
    DeclaredPermissions.ACCESS_FINE_LOCATION -> PermissionGuidance("Wi-Fi/BLE scans and Camera Wi-Fi AR", runtime = true)
    DeclaredPermissions.CAMERA -> PermissionGuidance("Camera modes and Hacking evidence", runtime = true)
    DeclaredPermissions.ACCESS_HID -> PermissionGuidance("Future HID capability access", runtime = true)
    else -> PermissionGuidance("Declared permission", runtime = false)
}

class SelfDiagChecks(private val context: Context) {
    private val packageManager: PackageManager = context.packageManager

    fun collect(): List<ReadinessCheck> = listOf(
        cameraCheck(),
        arcoreCheck(),
        aicoreCheck(),
        bluetoothCheck(),
        locationCheck(),
        usbCheck(),
        nfcCheck(),
        networkPermissionCheck(),
        sensorCheck("Ambient light sensor", Sensor.TYPE_LIGHT),
        sensorCheck("Hinge angle sensor", Sensor.TYPE_HINGE_ANGLE),
        sensorCheck("Barometer", Sensor.TYPE_PRESSURE),
    )

    private fun permissionGranted(permission: String): Boolean =
        runCatching {
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    private fun cameraCheck(): ReadinessCheck {
        val hasFeature = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
        val granted = permissionGranted(DeclaredPermissions.CAMERA)
        return when {
            !hasFeature -> ReadinessCheck("Camera", CheckStatus.FAIL, "Camera feature not reported")
            !granted -> ReadinessCheck("Camera", CheckStatus.WARN, "Camera feature present; permission denied")
            else -> ReadinessCheck("Camera", CheckStatus.OK, "Camera feature and permission ready")
        }
    }

    private fun arcoreCheck(): ReadinessCheck =
        packageStatus("ARCore", "com.google.ar.core")

    private fun aicoreCheck(): ReadinessCheck =
        packageStatus("AICore / Gemini Nano", "com.google.android.aicore")

    private fun packageStatus(label: String, packageName: String): ReadinessCheck {
        val installed = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
            true
        }.getOrDefault(false)
        return if (installed) {
            ReadinessCheck(label, CheckStatus.OK, "$packageName installed")
        } else {
            ReadinessCheck(label, CheckStatus.WARN, "$packageName not found")
        }
    }

    private fun bluetoothCheck(): ReadinessCheck {
        val feature = packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        if (!feature) return ReadinessCheck("Bluetooth", CheckStatus.FAIL, "BLE feature not reported")
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return ReadinessCheck("Bluetooth", CheckStatus.WARN, "Bluetooth adapter unavailable")
        if (!adapter.isEnabled) return ReadinessCheck("Bluetooth", CheckStatus.WARN, "Bluetooth is turned off")
        val missing = listOf(
            DeclaredPermissions.BLUETOOTH_SCAN,
            DeclaredPermissions.BLUETOOTH_CONNECT,
            DeclaredPermissions.ACCESS_FINE_LOCATION,
        ).filterNot(::permissionGranted)
        return if (missing.isEmpty()) {
            ReadinessCheck("Bluetooth", CheckStatus.OK, "Adapter enabled; scan/connect permissions granted")
        } else {
            ReadinessCheck("Bluetooth", CheckStatus.WARN, "Missing: ${missing.joinToString(", ") { shortPermissionLabel(it) }}")
        }
    }

    private fun locationCheck(): ReadinessCheck {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val enabled = runCatching { locationManager?.isLocationEnabled == true }.getOrDefault(false)
        val granted = permissionGranted(DeclaredPermissions.ACCESS_FINE_LOCATION)
        return when {
            !enabled -> ReadinessCheck("Location services", CheckStatus.WARN, "Location services are off")
            !granted -> ReadinessCheck("Location services", CheckStatus.WARN, "Enabled; fine-location permission denied")
            else -> ReadinessCheck("Location services", CheckStatus.OK, "Enabled; fine-location permission granted")
        }
    }

    private fun usbCheck(): ReadinessCheck {
        val hostSupported = packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        val deviceCount = runCatching {
            (context.getSystemService(Context.USB_SERVICE) as? UsbManager)?.deviceList?.size ?: 0
        }.getOrDefault(0)
        return if (hostSupported) {
            ReadinessCheck("USB host", CheckStatus.OK, "Supported · $deviceCount device(s) attached")
        } else {
            ReadinessCheck("USB host", CheckStatus.WARN, "USB host feature not reported")
        }
    }

    private fun nfcCheck(): ReadinessCheck =
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_NFC)) {
            ReadinessCheck("NFC", CheckStatus.OK, "NFC feature present")
        } else {
            ReadinessCheck("NFC", CheckStatus.WARN, "NFC feature not reported")
        }

    private fun networkPermissionCheck(): ReadinessCheck {
        val localGranted = permissionGranted(DeclaredPermissions.ACCESS_LOCAL_NETWORK)
        val stateGranted = permissionGranted(DeclaredPermissions.ACCESS_NETWORK_STATE)
        return when {
            !localGranted -> ReadinessCheck(
                "Network permissions",
                CheckStatus.WARN,
                "ACCESS_LOCAL_NETWORK denied; snapshot state ${if (stateGranted) "granted" else "denied"}",
            )
            !stateGranted -> ReadinessCheck(
                "Network permissions",
                CheckStatus.WARN,
                "ACCESS_NETWORK_STATE denied",
            )
            else -> ReadinessCheck("Network permissions", CheckStatus.OK, "Local-network and network-state granted")
        }
    }

    private fun sensorCheck(name: String, type: Int): ReadinessCheck {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = sensorManager?.getDefaultSensor(type)
        return if (sensor != null) {
            ReadinessCheck(name, CheckStatus.OK, sensor.name)
        } else {
            ReadinessCheck(name, CheckStatus.WARN, "Not reported by device")
        }
    }
}

object SelfDiagServiceChecks {
    fun check(llmBaseUrl: String = DEFAULT_LLM_BASE_URL): List<String> = listOf(
        checkHttp("Inference/REA loopback", inferenceHealthUrl(llmBaseUrl)),
        checkHttp("PC tether loopback", "http://127.0.0.1:8090/health"),
    )

    internal fun inferenceHealthUrl(llmBaseUrl: String): String {
        val fallback = "http://127.0.0.1:8080/health"
        val trimmed = llmBaseUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return fallback
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return fallback
            val authority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return fallback
            "$scheme://$authority/health"
        } catch (_: Exception) {
            fallback
        }
    }

    private fun checkHttp(label: String, url: String): String {
        return try {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 1_500
                readTimeout = 1_500
                requestMethod = "GET"
            }
            try {
                val code = connection.responseCode
                "$label · $url → HTTP $code"
            } finally {
                connection.disconnect()
            }
        } catch (error: Exception) {
            "$label · $url → ${error.message ?: error::class.simpleName}"
        }
    }
}

internal data class StorageSnapshot(
    val freeBytes: Long,
    val totalBytes: Long,
)

internal data class DeviceSnapshot(
    val model: String = "UNKNOWN",
    val androidVersion: String = "UNKNOWN",
    val sdkInt: Int = 0,
    val securityPatch: String = "UNKNOWN",
    val abis: String = "UNKNOWN",
    val displaySummary: String = "UNKNOWN",
    val uptimeMs: Long = 0L,
)

internal fun collectStorageSnapshot(context: Context): StorageSnapshot {
    val stat = StatFs(context.filesDir.absolutePath)
    return StorageSnapshot(freeBytes = stat.availableBytes, totalBytes = stat.totalBytes)
}

internal fun collectDeviceSnapshot(context: Context): DeviceSnapshot {
    val metrics = context.resources.displayMetrics
    return DeviceSnapshot(
        model = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        androidVersion = Build.VERSION.RELEASE ?: "UNKNOWN",
        sdkInt = Build.VERSION.SDK_INT,
        securityPatch = Build.VERSION.SECURITY_PATCH ?: "UNKNOWN",
        abis = Build.SUPPORTED_ABIS.joinToString(", ").ifBlank { "UNKNOWN" },
        displaySummary = "${metrics.widthPixels}x${metrics.heightPixels} @ ${metrics.densityDpi}dpi",
        uptimeMs = SystemClock.elapsedRealtime(),
    )
}
