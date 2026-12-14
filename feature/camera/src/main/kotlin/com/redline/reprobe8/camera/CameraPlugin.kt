package com.redline.reprobe8.camera

import androidx.compose.runtime.Composable
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin

class CameraPlugin : ProbePlugin {
    override val mode: ProbeMode = ProbeMode.CAMERA
    override val status: PluginStatus = PluginStatus.ACTIVE
    override val summary: String =
        "Camera probes: PCB loupe, OCR/barcode, NV low-light boost, NIR/UVC detector and PWM/LED viewer."
    override val requiredPermissions: List<String> = listOf(PERMISSION_CAMERA)

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        CameraScreen()
    }
}
