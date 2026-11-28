package com.blutscaner

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class OrientationTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)

    private val rotationMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    private var smoothSin = 0f
    private var smoothCos = 1f
    private var initialized = false

    var azimuthDeg: Float = 0f
        private set
    var pitchDeg: Float = 0f
        private set
    var isAvailable: Boolean = rotationSensor != null
        private set

    var onOrientationChanged: ((azimuthDeg: Float, pitchDeg: Float) -> Unit)? = null

    fun start() {
        val sensor = rotationSensor ?: return
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR &&
            event.sensor.type != Sensor.TYPE_GAME_ROTATION_VECTOR
        ) return

        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
        // Переорієнтовуємо осі для вертикального тримання телефона (режим камери)
        SensorManager.remapCoordinateSystem(
            rotationMatrix,
            SensorManager.AXIS_X,
            SensorManager.AXIS_Z,
            remappedMatrix
        )
        SensorManager.getOrientation(remappedMatrix, orientationAngles)

        val rawAzimuthRad = orientationAngles[0].toDouble()
        val rawPitchDeg = Math.toDegrees(orientationAngles[1].toDouble()).toFloat()

        val s = sin(rawAzimuthRad).toFloat()
        val c = cos(rawAzimuthRad).toFloat()

        if (!initialized) {
            smoothSin = s
            smoothCos = c
            pitchDeg = rawPitchDeg
            initialized = true
        } else {
            val alpha = 0.22f
            smoothSin += alpha * (s - smoothSin)
            smoothCos += alpha * (c - smoothCos)
            pitchDeg += alpha * (rawPitchDeg - pitchDeg)
        }

        val smoothAzRad = atan2(smoothSin.toDouble(), smoothCos.toDouble())
        azimuthDeg = ((Math.toDegrees(smoothAzRad).toFloat()) + 360f) % 360f

        onOrientationChanged?.invoke(azimuthDeg, pitchDeg)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Не потребує окремої обробки
    }
}
