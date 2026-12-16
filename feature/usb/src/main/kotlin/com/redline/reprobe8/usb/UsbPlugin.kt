package com.redline.reprobe8.usb

import androidx.compose.runtime.Composable
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin

class UsbPlugin : ProbePlugin {
    override val mode: ProbeMode = ProbeMode.USB
    override val status: PluginStatus = PluginStatus.ACTIVE
    override val summary: String =
        "USB Host Descriptor Engine: OTG monitor, VID/PID and configuration/interface/endpoint tree with offline lookup."
    override val requiredPermissions: List<String> = emptyList()

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        UsbScreen(onSendToInference = onSendToInference)
    }
}
