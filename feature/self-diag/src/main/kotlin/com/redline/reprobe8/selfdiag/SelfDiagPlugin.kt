package com.redline.reprobe8.selfdiag

import androidx.compose.runtime.Composable
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin

class SelfDiagPlugin : ProbePlugin {
    override val mode: ProbeMode = ProbeMode.SELF_DIAG
    override val status: PluginStatus = PluginStatus.ACTIVE
    override val summary: String =
        "Hardware readiness: battery, memory, thermal state and permission audit."
    override val requiredPermissions: List<String> = DeclaredPermissions.ALL

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        SelfDiagScreen(onSendToInference = onSendToInference)
    }
}
