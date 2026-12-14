package com.redline.reprobe8.bluetooth

import androidx.compose.runtime.Composable
import com.redline.reprobe8.plugin.PluginStatus
import com.redline.reprobe8.plugin.ProbeMode
import com.redline.reprobe8.plugin.ProbePlugin

class BluetoothPlugin : ProbePlugin {
    override val mode: ProbeMode = ProbeMode.BLUETOOTH
    override val status: PluginStatus = PluginStatus.ACTIVE
    override val summary: String =
        "BLE scanner with a 4-per-30s throttle guard and a read-only GATT explorer."
    override val requiredPermissions: List<String> = listOf(
        PERMISSION_BLUETOOTH_SCAN,
        PERMISSION_BLUETOOTH_CONNECT,
        PERMISSION_ACCESS_FINE_LOCATION,
    )

    @Composable
    override fun Content(onSendToInference: (String) -> Unit) {
        BluetoothScreen()
    }
}
