package com.redline.reprobe8.inference

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide relay that lets any mode hand a prompt to Inference through the
 * fixed ProbePlugin.Content(onSendToInference) contract without widening it.
 * The app shell submits the prompt and selects the Inference mode; the
 * InferencePlugin consumes the relayed value once.
 */
object InferencePromptRelay {
    private val _pendingPrompt = MutableStateFlow<String?>(null)
    val pendingPrompt: StateFlow<String?> = _pendingPrompt.asStateFlow()

    fun submit(prompt: String) {
        _pendingPrompt.value = prompt
    }

    fun consume() {
        _pendingPrompt.value = null
    }
}

class InferencePlugin(private val client: LlmClientApi) : ProbePlugin {
    override val mode: ProbeMode = ProbeMode.INFERENCE
    override val status: PluginStatus = PluginStatus.ACTIVE
    override val summary: String =
        "Local LLM cockpit: streaming chat, reasoning traces, model picker and context control."
    override val requiredPermissions: List<String> = listOf(
        "android.permission.INTERNET",
        "android.permission.USE_LOOPBACK_INTERFACE",
    )

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        val pendingPrompt by InferencePromptRelay.pendingPrompt.collectAsStateWithLifecycle()
        InferenceScreen(
            client = client,
            initialPrompt = pendingPrompt,
            onPromptConsumed = { InferencePromptRelay.consume() },
            onSendToInference = onSendToInference,
        )
    }
}
