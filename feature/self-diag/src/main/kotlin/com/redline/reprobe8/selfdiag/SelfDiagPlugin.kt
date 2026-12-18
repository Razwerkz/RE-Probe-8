package com.redline.reprobe8.selfdiag

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class SelfDiagPlugin(
    private val llmBaseUrlFlow: StateFlow<String> = MutableStateFlow(DEFAULT_LLM_BASE_URL),
) : ProbePlugin {
    override val mode: ProbeMode = ProbeMode.SELF_DIAG
    override val status: PluginStatus = PluginStatus.ACTIVE
    override val summary: String =
        "Hardware readiness: feature checks, battery, memory/storage, thermal, sensors, connectivity and permission audit."
    override val requiredPermissions: List<String> = emptyList()

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        val configuredBaseUrl by llmBaseUrlFlow.collectAsStateWithLifecycle()
        SelfDiagScreen(
            onSendToInference = onSendToInference,
            llmBaseUrl = configuredBaseUrl,
        )
    }
}
