package com.redline.reprobe8

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin
import com.redline.reprobe8.plugin.SafetyMode
import com.redline.reprobe8.ui.StubModeContent
import java.net.URI

const val PERMISSION_INTERNET = "android.permission.INTERNET"
const val PERMISSION_USE_LOOPBACK_INTERFACE = "android.permission.USE_LOOPBACK_INTERFACE"
const val PERMISSION_ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
const val PERMISSION_BLUETOOTH_SCAN = "android.permission.BLUETOOTH_SCAN"
const val PERMISSION_BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
const val PERMISSION_ACCESS_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
const val PERMISSION_CAMERA = "android.permission.CAMERA"
const val PERMISSION_ACCESS_HID = "android.permission.ACCESS_HID"

/** All permissions declared in the manifest, including future-mode permissions. */
val DECLARED_APP_PERMISSIONS: List<String> = listOf(
    PERMISSION_INTERNET,
    PERMISSION_USE_LOOPBACK_INTERFACE,
    PERMISSION_ACCESS_LOCAL_NETWORK,
    PERMISSION_BLUETOOTH_SCAN,
    PERMISSION_BLUETOOTH_CONNECT,
    PERMISSION_ACCESS_FINE_LOCATION,
    PERMISSION_CAMERA,
    PERMISSION_ACCESS_HID,
)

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
        (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    } catch (_: Exception) {
        false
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

/**
 * Temporary registration used in Task 5 before the feature modules expose their
 * full plugin implementations (Task 6/7 replace these with InferencePlugin and
 * SelfDiagPlugin).
 */
class PendingActivePlugin(
    override val mode: ProbeMode,
    override val summary: String,
    override val requiredPermissions: List<String>,
) : ProbePlugin {
    override val status: PluginStatus = PluginStatus.ACTIVE

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        Box(Modifier.fillMaxSize().padding(20.dp)) {
            Text(
                text = "${mode.label} cockpit is being wired to its feature module.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

fun defaultPlugins(
    inferencePlugin: ProbePlugin = PendingActivePlugin(
        mode = ProbeMode.INFERENCE,
        summary = "Local LLM cockpit: streaming chat, reasoning traces, model picker and context control.",
        requiredPermissions = listOf(PERMISSION_INTERNET, PERMISSION_USE_LOOPBACK_INTERFACE),
    ),
    selfDiagPlugin: ProbePlugin = PendingActivePlugin(
        mode = ProbeMode.SELF_DIAG,
        summary = "Hardware readiness: battery, memory, thermal state and permission audit.",
        requiredPermissions = DECLARED_APP_PERMISSIONS,
    ),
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
