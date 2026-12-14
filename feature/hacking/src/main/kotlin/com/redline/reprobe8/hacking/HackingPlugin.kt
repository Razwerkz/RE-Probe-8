package com.redline.reprobe8.hacking

import androidx.compose.runtime.Composable
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin

class HackingPlugin : ProbePlugin {
    override val mode: ProbeMode = ProbeMode.HACKING
    override val status: PluginStatus = PluginStatus.ACTIVE
    override val summary: String =
        "Local Agent Kit: Decepticon-derived skills, scoped engagement, approval gates and evidence-backed findings."
    override val requiredPermissions: List<String> = DeclaredPermissions.ALL

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        HackingScreen()
    }
}
