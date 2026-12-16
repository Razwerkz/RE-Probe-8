package com.redline.reprobe8.hacking

import androidx.compose.runtime.Composable
import com.redline.reprobe8.llm.LlmClientApi
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin

class HackingPlugin(private val client: LlmClientApi) : ProbePlugin {
    override val mode: ProbeMode = ProbeMode.HACKING
    override val status: PluginStatus = PluginStatus.ACTIVE
    override val summary: String =
        "Decepticon-derived Local Agent Kit: scoped engagement, human-approved local probe tools, Qwen3.5-4B or Gemini Nano tool calling and evidence-backed findings."
    override val requiredPermissions: List<String> = listOf(
        DeclaredPermissions.INTERNET,
        DeclaredPermissions.USE_LOOPBACK_INTERFACE,
        DeclaredPermissions.ACCESS_LOCAL_NETWORK,
        DeclaredPermissions.BLUETOOTH_SCAN,
        DeclaredPermissions.BLUETOOTH_CONNECT,
        DeclaredPermissions.ACCESS_FINE_LOCATION,
    )

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        HackingScreen(client = client)
    }
}
