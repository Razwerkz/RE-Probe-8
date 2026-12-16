package com.redline.reprobe8.network

import androidx.compose.runtime.Composable
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin

class NetworkPlugin : ProbePlugin {
    override val mode: ProbeMode = ProbeMode.NETWORK
    override val status: PluginStatus = PluginStatus.ACTIVE
    override val summary: String =
        "Local network probes: TCP connect, HTTP/TLS inspection, mDNS and SSDP discovery."
    override val requiredPermissions: List<String> = listOf(
        "android.permission.INTERNET",
        DeclaredPermissions.ACCESS_LOCAL_NETWORK,
        DeclaredPermissions.ACCESS_NETWORK_STATE,
    )

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        NetworkScreen(onSendToInference = onSendToInference)
    }
}
