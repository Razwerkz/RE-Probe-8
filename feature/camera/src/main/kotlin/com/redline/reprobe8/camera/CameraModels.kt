package com.redline.reprobe8.camera

const val PERMISSION_CAMERA = "android.permission.CAMERA"

enum class CameraMode(val label: String, val description: String) {
    PCB_LOUPE("PCB LOUPE", "Magnified camera view for board inspection."),
    OCR_BARCODE("OCR / BARCODE", "On-device text and barcode recognition."),
    LOW_LIGHT("NV LOW LIGHT", "Max exposure compensation boost; torch is a separate control."),
    NIR_UVC("NIR / UVC", "External UVC IR/thermal false-color viewfinder; built-in RGB cameras cannot detect IR."),
    PWM_VIEWER("PWM / LED", "Frame-rate-limited luminance waveform viewer."),
}

enum class CameraLens(val label: String) {
    BACK("REAR"),
    FRONT("FRONT"),
    EXTERNAL("UVC / EXTERNAL"),
}

data class LuminanceStats(
    val average: Double,
    val peak: Double,
)

object LuminanceAnalyzer {
    fun analyzeYPlane(
        data: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        pixelStride: Int = 1,
        sampleStep: Int = 4,
        dataSize: Int = data.size,
    ): LuminanceStats {
        val limit = dataSize.coerceAtMost(data.size)
        if (limit <= 0 || width <= 0 || height <= 0 || rowStride <= 0 || pixelStride <= 0) {
            return LuminanceStats(0.0, 0.0)
        }
        val step = sampleStep.coerceAtLeast(1)
        var sum = 0.0
        var count = 0L
        var peak = 0
        var y = 0
        while (y < height) {
            val rowBase = y.toLong() * rowStride
            var x = 0
            while (x < width) {
                val index = rowBase + x.toLong() * pixelStride
                if (index >= 0L && index < limit.toLong()) {
                    val value = data[index.toInt()].toInt() and 0xFF
                    sum += value
                    count += 1
                    if (value > peak) peak = value
                }
                x += step
            }
            y += step
        }
        if (count == 0L) return LuminanceStats(0.0, 0.0)
        return LuminanceStats(average = sum / count, peak = peak.toDouble())
    }
}

class PwmTrace(private val capacity: Int = 120) {
    private val samples = ArrayDeque<Double>()

    fun add(sample: Double) {
        if (capacity <= 0) return
        if (samples.size >= capacity) samples.removeFirst()
        samples.addLast(sample)
    }

    fun samples(): List<Double> = samples.toList()

    fun normalizedPoints(): List<Float> = samples.map { sample ->
        (sample / 255.0).coerceIn(0.0, 1.0).toFloat()
    }

    fun clear() {
        samples.clear()
    }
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

    fun stateAfterModeSwitch(
        newMode: CameraMode,
        torchOn: Boolean,
        lowLightBoost: Boolean,
    ): CameraModeSwitchState = CameraModeSwitchState(
        torchOn = torchOn && (newMode == CameraMode.PCB_LOUPE || newMode == CameraMode.LOW_LIGHT),
        lowLightBoost = lowLightBoost && newMode == CameraMode.LOW_LIGHT,
    )
}
