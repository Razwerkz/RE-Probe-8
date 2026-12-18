package com.redline.reprobe8.camera

import androidx.compose.runtime.Composable
import com.redline.reprobe8.plugin.DeclaredPermissions
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin

class CameraPlugin : ProbePlugin {
    override val mode: ProbeMode = ProbeMode.CAMERA
    override val status: PluginStatus = PluginStatus.ACTIVE
    override val summary: String =
        "Camera probes: viewfinder, OCR/barcode, NV low-light boost and auto Wi-Fi AR signal snapshots."
    override val requiredPermissions: List<String> =
        listOf(DeclaredPermissions.CAMERA, DeclaredPermissions.ACCESS_LOCAL_NETWORK)

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        CameraScreen(onSendToInference = onSendToInference)
    }
}
