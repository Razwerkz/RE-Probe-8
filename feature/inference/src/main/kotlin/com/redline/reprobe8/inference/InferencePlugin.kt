package com.redline.reprobe8.inference

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import java.io.File
import com.redline.reprobe8.llm.DEFAULT_LLM_BASE_URL
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.llm.LlmProviderInfo
import com.redline.reprobe8.llm.ServerStatus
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

    private val _pendingSourceLabel = MutableStateFlow<String?>(null)
    val pendingSourceLabel: StateFlow<String?> = _pendingSourceLabel.asStateFlow()

    fun submit(prompt: String, sourceLabel: String? = null) {
        _pendingPrompt.value = prompt
        _pendingSourceLabel.value = sourceLabel
    }

    fun consume() {
        _pendingPrompt.value = null
        _pendingSourceLabel.value = null
    }
}

class InferencePlugin(
    private val client: LlmClientApi,
    private val serverStatusFlow: StateFlow<ServerStatus> = MutableStateFlow(ServerStatus.OFFLINE),
    private val providerInfoFlow: StateFlow<LlmProviderInfo> = MutableStateFlow(client.providerInfo),
    private val baseUrlFlow: StateFlow<String> = MutableStateFlow(DEFAULT_LLM_BASE_URL),
    private val onOpenSettings: () -> Unit = {},
    private val onRetryConnection: () -> Unit = {},
) : ProbePlugin {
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
        val pendingSource by InferencePromptRelay.pendingSourceLabel.collectAsStateWithLifecycle()
        val serverStatus by serverStatusFlow.collectAsStateWithLifecycle()
        val providerInfo by providerInfoFlow.collectAsStateWithLifecycle()
        val llmBaseUrl by baseUrlFlow.collectAsStateWithLifecycle()
        val context = LocalContext.current.applicationContext
        val historyStore = remember(context) {
            InferenceHistoryStore(File(context.filesDir, "inference_history.json"))
        }
        val viewModel: InferenceViewModel = viewModel(
            key = "inference",
            factory = InferenceViewModel.factory(client = client, historyStore = historyStore),
        )
        InferenceScreen(
            client = client,
            serverStatus = serverStatus,
            providerInfo = providerInfo,
            llmBaseUrl = llmBaseUrl,
            onOpenSettings = onOpenSettings,
            onRetryConnection = onRetryConnection,
            initialPrompt = pendingPrompt,
            initialSourceLabel = pendingSource,
            onPromptConsumed = { InferencePromptRelay.consume() },
            onSendToInference = onSendToInference,
            viewModel = viewModel,
        )
    }
}
