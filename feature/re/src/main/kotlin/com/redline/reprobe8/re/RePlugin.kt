package com.redline.reprobe8.re

import androidx.compose.runtime.Composable
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin

class RePlugin : ProbePlugin {
    override val mode: ProbeMode = ProbeMode.RE
    override val status: PluginStatus = PluginStatus.ACTIVE
    override val summary: String =
        "Reverse-engineering workbench: hex dump, struct teardown, strings and optional REA MCP bridge."
    override val requiredPermissions: List<String> = listOf(
        DeclaredPermissions.INTERNET,
        DeclaredPermissions.USE_LOOPBACK_INTERFACE,
    )

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        ReScreen(onSendToInference = onSendToInference)
    }
}
