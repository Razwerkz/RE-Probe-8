package com.redline.reprobe8.diagnostics

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Compact, LLM-friendly snapshot of a diagnostic probe run.
 *
 * Pure Kotlin/JVM with no Android dependencies so every core/feature module can
 * construct a report and send it to Inference without pulling in framework types.
 * [mode] holds the stable [ProbeMode] enum constant name (for example "SELF_DIAG").
 */
@Serializable
data class ProbeReport(
    val mode: String,
    val generatedAtEpochMs: Long = 0L,
    val summary: String = "",
    val metrics: Map<String, String> = emptyMap(),
    val permissions: Map<String, String> = emptyMap(),
    val findings: List<String> = emptyList(),
    val notes: List<String> = emptyList(),
) {
    /**
     * Serializes this report as a single-line compact JSON object, omitting
     * default/empty sections so the prompt stays token-efficient.
     */
    fun toCompactPromptJson(): String = compactJson.encodeToString(this)

    private companion object {
        val compactJson = Json {
            encodeDefaults = false
            explicitNulls = false
        }
    }
}
