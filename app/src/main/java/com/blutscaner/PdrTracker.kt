package com.blutscaner

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pedestrian Dead Reckoning (PDR):
 * Відстежує позицію користувача (x, y) в метрах відносно точки старту (0, 0)
 * за допомогою крокоміра (апаратного або fallback по акселерометру) + гіроскопа/компаса.
 */
class PdrTracker(private val context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val stepDetectorSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    private val accelSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    private var smoothSin = 0f
    private var smoothCos = 1f
    private var headingInitialized = false
    private var initialHeadingDeg: Float? = null

    // Fallback-детектор кроків по акселерометру
    private var useHardwareStepDetector = false
    private var lastAccelStepMs = 0L
    private var filteredAccelMag = 0f

    var xMeters: Float = 0f
        private set
    var yMeters: Float = 0f
        private set
    var relativeHeadingDeg: Float = 0f
        private set
    var stepCount: Int = 0
        private set

    var onPoseUpdated: ((x: Float, y: Float, headingDeg: Float, steps: Int, stepped: Boolean) -> Unit)? = null

    fun start() {
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }

        val canUseHwStep = stepDetectorSensor != null && hasActivityRecognitionPermission()
        useHardwareStepDetector = canUseHwStep

        if (canUseHwStep) {
            sensorManager.registerListener(this, stepDetectorSensor, SensorManager.SENSOR_DELAY_FASTEST)
        } else {
            accelSensor?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            }
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    fun resetOrigin() {
        xMeters = 0f
        yMeters = 0f
        stepCount = 0
        initialHeadingDeg = null
        relativeHeadingDeg = 0f
        onPoseUpdated?.invoke(xMeters, yMeters, relativeHeadingDeg, stepCount, false)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                SensorManager.getOrientation(rotationMatrix, orientationAngles)

                val azRad = orientationAngles[0].toDouble()
                val s = sin(azRad).toFloat()
                val c = cos(azRad).toFloat()

                if (!headingInitialized) {
                    smoothSin = s
                    smoothCos = c
                    headingInitialized = true
                } else {
                    val alpha = 0.2f
                    smoothSin += alpha * (s - smoothSin)
                    smoothCos += alpha * (c - smoothCos)
                }

                val smoothAzDeg = ((Math.toDegrees(atan2(smoothSin.toDouble(), smoothCos.toDouble())).toFloat()) + 360f) % 360f
                if (initialHeadingDeg == null) {
                    initialHeadingDeg = smoothAzDeg
                }
                relativeHeadingDeg = ((smoothAzDeg - (initialHeadingDeg ?: 0f)) + 360f) % 360f
                onPoseUpdated?.invoke(xMeters, yMeters, relativeHeadingDeg, stepCount, false)
            }

            Sensor.TYPE_STEP_DETECTOR -> {
                registerStep()
            }

            Sensor.TYPE_LINEAR_ACCELERATION -> {
                if (useHardwareStepDetector) return
                val mag = sqrt(
                    event.values[0] * event.values[0] +
                        event.values[1] * event.values[1] +
                        event.values[2] * event.values[2]
                )
                detectAccelStep(mag, threshold = 2.4f)
            }

            Sensor.TYPE_ACCELEROMETER -> {
                if (useHardwareStepDetector) return
                val mag = sqrt(
                    event.values[0] * event.values[0] +
                        event.values[1] * event.values[1] +
                        event.values[2] * event.values[2]
                )
                val linearApprox = kotlin.math.abs(mag - SensorManager.GRAVITY_EARTH)
                detectAccelStep(linearApprox, threshold = 2.2f)
            }
        }
    }

    private fun detectAccelStep(magnitude: Float, threshold: Float) {
        filteredAccelMag = filteredAccelMag * 0.7f + magnitude * 0.3f
        val now = System.currentTimeMillis()
        if (filteredAccelMag > threshold && (now - lastAccelStepMs) > STEP_DEBOUNCE_MS) {
            lastAccelStepMs = now
            registerStep()
        }
    }

    private fun registerStep() {
        stepCount++
        val rad = Math.toRadians(relativeHeadingDeg.toDouble())
        // 0° = прямо вгору на карті (-Y у координатах екрана)
        xMeters += (sin(rad) * STEP_LENGTH_METERS).toFloat()
        yMeters -= (cos(rad) * STEP_LENGTH_METERS).toFloat()
        onPoseUpdated?.invoke(xMeters, yMeters, relativeHeadingDeg, stepCount, true)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
    }

    private fun hasActivityRecognitionPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACTIVITY_RECOGNITION
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    companion object {
        private const val STEP_LENGTH_METERS = 0.65f
        private const val STEP_DEBOUNCE_MS = 400L
    }
}
