package com.example.service

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * Pure Kotlin circular heading smoother for walking navigation.
 * Combines reliable GPS bearing (when moving) and phone compass/rotation vector (when available),
 * ignores tiny jitter when stationary, retains the last reliable heading when briefly stopped,
 * and never invents random headings.
 */
class HeadingSmoother(
    private val smoothingAlpha: Float = 0.25f,
    private val deadbandDegrees: Float = 4.0f,
    private val minMovingSpeedMps: Float = 0.8f,
) {
    var currentHeading: Float? = null
        private set

    fun update(
        gpsBearing: Float?,
        speedMps: Float?,
        sensorAzimuth: Float?,
        hasGpsMovement: Boolean = (speedMps != null && speedMps >= minMovingSpeedMps),
    ): Float? {
        val candidate = when {
            hasGpsMovement && gpsBearing != null && gpsBearing.isFinite() -> normalizeAngle(gpsBearing)
            sensorAzimuth != null && sensorAzimuth.isFinite() -> normalizeAngle(sensorAzimuth)
            else -> return currentHeading
        }
        val prev = currentHeading ?: return candidate.also { currentHeading = it }
        val delta = shortestAngleDelta(prev, candidate)
        // Deadband prevents nervous spinning when stationary or facing small sensor noise.
        if (abs(delta) < deadbandDegrees) return prev
        val smoothed = normalizeAngle(prev + delta * smoothingAlpha)
        currentHeading = smoothed
        return smoothed
    }

    fun reset() {
        currentHeading = null
    }

    companion object {
        fun normalizeAngle(deg: Float): Float {
            val mod = deg % 360f
            return if (mod < 0f) mod + 360f else mod
        }

        fun shortestAngleDelta(fromDeg: Float, toDeg: Float): Float {
            var delta = (toDeg - fromDeg) % 360f
            if (delta > 180f) delta -= 360f
            if (delta < -180f) delta += 360f
            return delta
        }
    }
}

/**
 * Reads device azimuth from SensorManager using DisplayManager for screen rotation remapping.
 * Gracefully emits null when orientation sensors are unavailable.
 */
class HeadingSensorSource(private val context: Context) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val displayManager = context.getSystemService(DisplayManager::class.java)

    private val rotationVectorSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val accelSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)

    private val rotationMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private val lastAccel = FloatArray(3)
    private val lastMag = FloatArray(3)
    private var hasAccel = false
    private var hasMag = false
    private var running = false

    val isAvailable: Boolean
        get() = sensorManager != null &&
            (rotationVectorSensor != null || (accelSensor != null && magSensor != null))

    private val _azimuthDegrees = MutableStateFlow<Float?>(null)
    val azimuthDegrees: StateFlow<Float?> = _azimuthDegrees.asStateFlow()

    fun start() {
        if (running || sensorManager == null) return
        if (rotationVectorSensor != null) {
            running = sensorManager.registerListener(
                this,
                rotationVectorSensor,
                SensorManager.SENSOR_DELAY_UI,
            )
        } else if (accelSensor != null && magSensor != null) {
            val aOk = sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_UI)
            val mOk = sensorManager.registerListener(this, magSensor, SensorManager.SENSOR_DELAY_UI)
            running = aOk && mOk
        }
    }

    fun stop() {
        if (!running || sensorManager == null) return
        try {
            sensorManager.unregisterListener(this)
        } catch (_: Exception) {
            // Ignore unregister errors
        }
        running = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        val valid = when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                true
            }
            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(event.values, 0, lastAccel, 0, 3)
                hasAccel = true
                hasMag && SensorManager.getRotationMatrix(rotationMatrix, null, lastAccel, lastMag)
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(event.values, 0, lastMag, 0, 3)
                hasMag = true
                hasAccel && SensorManager.getRotationMatrix(rotationMatrix, null, lastAccel, lastMag)
            }
            else -> false
        }
        if (!valid) return

        val rotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val (axisX, axisY) = when (rotation) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        if (SensorManager.remapCoordinateSystem(rotationMatrix, axisX, axisY, remappedMatrix)) {
            SensorManager.getOrientation(remappedMatrix, orientationAngles)
            val azimuth = HeadingSmoother.normalizeAngle(Math.toDegrees(orientationAngles[0].toDouble()).toFloat())
            if (azimuth.isFinite()) {
                _azimuthDegrees.value = azimuth
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
