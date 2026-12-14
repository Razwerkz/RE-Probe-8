package com.redline.reprobe8.plugin

import androidx.compose.runtime.Composable

/**
 * The eight top-level workbench modes, in launch/roadmap order.
 * The enum constant names are stable identifiers (e.g. serialized in ProbeReport);
 * [label] is the human-readable title rendered in the UI and exported reports.
 */
enum class ProbeMode(val label: String) {
    USB("USB"),
    NETWORK("Network"),
    BLUETOOTH("Bluetooth"),
    CAMERA("Camera"),
    SELF_DIAG("Self-Diagnosis"),
    HACKING("Hacking"),
    RE("Reverse-Engineering"),
    INFERENCE("Inference"),
}

enum class PluginStatus { ACTIVE, STUB }

enum class SafetyMode { PASSIVE_ONLY, ARMED_APPROVAL_REQUIRED }

/**
 * Contract implemented by every mode module registered in the 8-mode shell.
 * Stub modes implement this with [PluginStatus.STUB] and planned-scope text.
 */
interface ProbePlugin {
    val mode: ProbeMode
    val status: PluginStatus
    val summary: String
    val requiredPermissions: List<String>

    @Composable
    fun Content(onSendToInference: (String) -> Unit)
}
