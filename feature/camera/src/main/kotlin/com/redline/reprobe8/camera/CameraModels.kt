package com.redline.reprobe8.camera

const val PERMISSION_CAMERA = "android.permission.CAMERA"

enum class CameraMode(val label: String, val description: String) {
    PCB_LOUPE("VIEWFINDER", "Camera viewfinder with zoom and torch."),
    OCR_BARCODE("OCR / BARCODE", "On-device text and barcode recognition."),
    LOW_LIGHT("NV LOW LIGHT", "Max exposure compensation boost; torch is a separate control."),
    WIFI_AR("WIFI AR", "Auto-pin connected Wi-Fi RSSI and latency every 10 s at the viewfinder."),
}

enum class CameraLens(val label: String) {
    BACK("REAR"),
    FRONT("FRONT"),
}

class FrameThrottle(private val minIntervalMs: Long) {
    private var lastProcessedAt: Long? = null

    @Synchronized
    fun shouldProcess(nowMs: Long): Boolean {
        val last = lastProcessedAt
        if (last != null && nowMs - last < minIntervalMs) return false
        lastProcessedAt = nowMs
        return true
    }
}

data class CameraModeSwitchState(
    val torchOn: Boolean,
    val lowLightBoost: Boolean,
)

object CameraTuning {
    fun exposureIndexForBoost(range: IntRange?, boost: Boolean): Int? =
        if (range == null || !boost) null else range.last.coerceAtLeast(0)

    fun shouldEnableTorch(
        mode: CameraMode,
        torchRequested: Boolean,
        hasFlashUnit: Boolean = true,
    ): Boolean = torchRequested && hasFlashUnit &&
        (mode == CameraMode.PCB_LOUPE || mode == CameraMode.LOW_LIGHT)

    fun torchStateAfterBind(torchOn: Boolean, hasFlashUnit: Boolean): Boolean =
        torchOn && hasFlashUnit

    fun clampTorchStrength(level: Int, maxStrengthLevel: Int): Int =
        if (maxStrengthLevel < 1) 0 else level.coerceIn(1, maxStrengthLevel)

    fun stateAfterModeSwitch(
        newMode: CameraMode,
        torchOn: Boolean,
        lowLightBoost: Boolean,
    ): CameraModeSwitchState = CameraModeSwitchState(
        torchOn = torchOn && (newMode == CameraMode.PCB_LOUPE || newMode == CameraMode.LOW_LIGHT),
        lowLightBoost = lowLightBoost && newMode == CameraMode.LOW_LIGHT,
    )
}
