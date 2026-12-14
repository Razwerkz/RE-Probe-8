package com.redline.reprobe8

import androidx.compose.runtime.Composable
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin
import com.redline.reprobe8.plugin.SafetyMode
import com.redline.reprobe8.ui.StubModeContent
import java.net.URI

const val PERMISSION_INTERNET = DeclaredPermissions.INTERNET
const val PERMISSION_USE_LOOPBACK_INTERFACE = DeclaredPermissions.USE_LOOPBACK_INTERFACE
const val PERMISSION_ACCESS_LOCAL_NETWORK = DeclaredPermissions.ACCESS_LOCAL_NETWORK
const val PERMISSION_BLUETOOTH_SCAN = DeclaredPermissions.BLUETOOTH_SCAN
const val PERMISSION_BLUETOOTH_CONNECT = DeclaredPermissions.BLUETOOTH_CONNECT
const val PERMISSION_ACCESS_FINE_LOCATION = DeclaredPermissions.ACCESS_FINE_LOCATION
const val PERMISSION_CAMERA = DeclaredPermissions.CAMERA
const val PERMISSION_ACCESS_HID = DeclaredPermissions.ACCESS_HID

/** All permissions declared in the manifest, including future-mode permissions. */
val DECLARED_APP_PERMISSIONS: List<String> = DeclaredPermissions.ALL

fun llmStatusBanner(status: ServerStatus): String = when (status) {
    ServerStatus.ONLINE -> "Online"
    ServerStatus.OFFLINE -> "Server is off — enable the Local LLM tile"
}

fun safetyModeLabel(mode: SafetyMode): String = when (mode) {
    SafetyMode.PASSIVE_ONLY -> "PASSIVE ONLY"
    SafetyMode.ARMED_APPROVAL_REQUIRED -> "ARMED · APPROVAL REQUIRED"
}

fun normalizeLlmBaseUrl(raw: String): String {
    val trimmed = raw.trim().trimEnd('/')
    return trimmed.ifEmpty { DEFAULT_LLM_BASE_URL }
}

fun isValidLlmBaseUrl(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return false
    return try {
        val uri = URI(trimmed)
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()?.removeSurrounding("[", "]")
        if (host.isNullOrBlank()) return false
        when (scheme) {
            "https" -> true
            // The network security config only permits cleartext for loopback hosts.
            "http" -> host == "127.0.0.1" || host == "localhost" || host == "::1"
            else -> false
        }
    } catch (_: Exception) {
        false
    }
}

fun llmBaseUrlValidationError(raw: String): String? {
    val normalized = normalizeLlmBaseUrl(raw)
    if (isValidLlmBaseUrl(normalized)) return null
    return if (normalized.startsWith("http://", ignoreCase = true)) {
        "Cleartext http:// is only allowed for 127.0.0.1, localhost or ::1 — use https:// for other hosts"
    } else {
        "Enter a valid http(s) URL with a host"
    }
}

private const val USB_SCOPE =
    "Host Descriptor Engine: OTG monitor, VID/PID/class/interface/endpoint tree, offline USB-ID lookup."
private const val NETWORK_SCOPE =
    "Local network probes: TCP/HTTP/TLS/mDNS/SSDP reconnaissance with ACCESS_LOCAL_NETWORK."
private const val BLUETOOTH_SCOPE =
    "BLE scanner with a 4-per-30s throttle guard and a GATT service explorer."
private const val CAMERA_SCOPE =
    "PCB loupe, OCR/barcode capture, NV Low Light Boost, NIR emitter detector / UVC thermal feed, PWM/LED signal viewer."
private const val HACKING_SCOPE =
    "Human-approved active Layer 4-7/GATT/USB security checks with Qwen3.5-4B agentic tool calling."
private const val RE_SCOPE =
    "Hex/binary/struct teardown workbench with an REA MCP bridge."

class StubPlugin(
    override val mode: ProbeMode,
    override val summary: String,
) : ProbePlugin {
    override val status: PluginStatus = PluginStatus.STUB
    override val requiredPermissions: List<String> = emptyList()

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        StubModeContent(mode = mode, plannedScope = summary)
    }
}

fun defaultPlugins(
    inferencePlugin: ProbePlugin,
    selfDiagPlugin: ProbePlugin,
): List<ProbePlugin> = listOf(
    StubPlugin(ProbeMode.USB, USB_SCOPE),
    StubPlugin(ProbeMode.NETWORK, NETWORK_SCOPE),
    StubPlugin(ProbeMode.BLUETOOTH, BLUETOOTH_SCOPE),
    StubPlugin(ProbeMode.CAMERA, CAMERA_SCOPE),
    selfDiagPlugin,
    StubPlugin(ProbeMode.HACKING, HACKING_SCOPE),
    StubPlugin(ProbeMode.RE, RE_SCOPE),
    inferencePlugin,
)
