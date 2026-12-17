package com.redline.reprobe8

import androidx.compose.runtime.Composable
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.llm.LlmProviderAvailability
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.isGeminiNano
import com.redline.reprobe8.llm.LlmProviderKind
import com.redline.reprobe8.llm.LOCAL_LLM_PROVIDER_INFO
import com.redline.reprobe8.llm.LlmProviderMode
import com.redline.reprobe8.llm.ProviderSelection
import com.redline.reprobe8.llm.ServerStatus
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin
import com.redline.reprobe8.plugin.SafetyMode
import java.net.URI

fun llmStatusBanner(status: ServerStatus): String =
    llmStatusBanner(status, LOCAL_LLM_PROVIDER_INFO)

fun llmStatusBanner(status: ServerStatus, providerInfo: LlmProviderInfo): String = when (status) {
    ServerStatus.ONLINE -> "Online"
    ServerStatus.OFFLINE -> if (providerInfo.isGeminiNano) {
        when (providerInfo.availability) {
            LlmProviderAvailability.DOWNLOADABLE -> "Gemini Nano is downloadable — open Settings to download"
            LlmProviderAvailability.DOWNLOADING -> "Gemini Nano is downloading — check Settings"
            LlmProviderAvailability.UNAVAILABLE, LlmProviderAvailability.AVAILABLE ->
                "Gemini Nano is unavailable — check Settings"
        }
    } else {
        "Unable to reach inference server."
    }
}

fun llmProviderPrefix(providerInfo: LlmProviderInfo): String =
    if (providerInfo.isGeminiNano) "GEMINI NANO //" else "LOCAL LLM //"

fun providerSelectionLabel(mode: LlmProviderMode, selection: ProviderSelection): String = when (mode) {
    LlmProviderMode.AUTO -> if (selection.inference == LlmProviderKind.GEMINI_NANO) {
        "Auto → Gemini Nano (AICore)"
    } else {
        "Auto → Local server (llama.cpp) (Gemini Nano unavailable)"
    }

    LlmProviderMode.GEMINI_NANO -> "Gemini Nano (AICore)"
    LlmProviderMode.LOCAL_SERVER -> "Local server (llama.cpp)"
}

fun safetyModeLabel(mode: SafetyMode): String = when (mode) {
    SafetyMode.PASSIVE_ONLY -> "PASSIVE ONLY"
    SafetyMode.ARMED_APPROVAL_REQUIRED -> "ARMED · APPROVAL REQUIRED"
}

fun inferenceSourceLabel(mode: ProbeMode): String? = when (mode) {
    ProbeMode.USB -> "USB probe"
    ProbeMode.NETWORK -> "Network probe"
    ProbeMode.BLUETOOTH -> "Bluetooth probe"
    ProbeMode.CAMERA -> "Camera OCR/barcode"
    ProbeMode.SELF_DIAG -> "Self-Diagnosis"
    ProbeMode.HACKING -> "Hacking report"
    ProbeMode.RE -> "Reverse-Engineering"
    ProbeMode.INFERENCE -> null
}

fun safetyModeFor(plugins: List<ProbePlugin>): SafetyMode =
    if (plugins.any { it.mode == ProbeMode.HACKING && it.status == PluginStatus.ACTIVE }) {
        SafetyMode.ARMED_APPROVAL_REQUIRED
    } else {
        SafetyMode.PASSIVE_ONLY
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

fun defaultPlugins(
    inferencePlugin: ProbePlugin,
    selfDiagPlugin: ProbePlugin,
    usbPlugin: ProbePlugin,
    hackingPlugin: ProbePlugin,
    networkPlugin: ProbePlugin,
    bluetoothPlugin: ProbePlugin,
    cameraPlugin: ProbePlugin,
    rePlugin: ProbePlugin,
): List<ProbePlugin> = listOf(
    usbPlugin,
    networkPlugin,
    bluetoothPlugin,
    cameraPlugin,
    selfDiagPlugin,
    hackingPlugin,
    rePlugin,
    inferencePlugin,
)
