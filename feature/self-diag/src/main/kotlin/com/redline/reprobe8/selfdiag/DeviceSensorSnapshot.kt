package com.redline.reprobe8.selfdiag

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class DeviceSensorSnapshot(private val context: Context) {
    suspend fun sample(durationMs: Long = 600L): List<String> = withContext(Dispatchers.Main.immediate) {
        val manager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            ?: return@withContext listOf("Sensor service unavailable.")
        val wanted = listOf(
            Sensor.TYPE_LIGHT to "ambient_light_lux",
            Sensor.TYPE_PROXIMITY to "proximity",
            Sensor.TYPE_PRESSURE to "pressure_hpa",
            Sensor.TYPE_MAGNETIC_FIELD to "magnetic_field_uT",
            Sensor.TYPE_ACCELEROMETER to "acceleration_mps2",
            Sensor.TYPE_ROTATION_VECTOR to "rotation_vector",
            Sensor.TYPE_HINGE_ANGLE to "hinge_angle_deg",
        )
        val latest = mutableMapOf<Int, FloatArray>()
        val registered = mutableListOf<Pair<Sensor, SensorEventListener>>()
        val handler = Handler(Looper.getMainLooper())
        wanted.forEach { (type, _) ->
            val sensor = manager.getDefaultSensor(type) ?: return@forEach
            val listener = object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    latest[type] = event.values.copyOf()
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            if (manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI, handler)) {
                registered += sensor to listener
            }
        }
        try {
            delay(durationMs)
        } finally {
            registered.forEach { (sensor, listener) ->
                try {
                    manager.unregisterListener(listener, sensor)
                } catch (_: Exception) {
                    // Best-effort cleanup.
                }
            }
        }
        val sensors = manager.getSensorList(Sensor.TYPE_ALL).orEmpty()
        val lines = mutableListOf("Sensors available: ${sensors.size}")
        wanted.forEach { (type, label) ->
            val sensor = manager.getDefaultSensor(type)
            val values = latest[type]
            lines += when {
                sensor == null -> "$label: unavailable"
                values == null -> "$label: no reading from ${sensor.name}"
                else -> "$label: ${SensorSnapshotFormatter.format(values)} (${sensor.name})"
            }
        }
        lines
    }
}

object SensorSnapshotFormatter {
    fun format(values: FloatArray): String = values.joinToString(", ") {
        String.format(Locale.US, "%.2f", it)
    }
}
