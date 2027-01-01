package com.reactivewallpaper.engine

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.abs

/**
 * Host-side sensor controller that listens to rotation/tilt only while the wallpaper is visible
 * and pushes normalized [-1, 1] values only when they meaningfully change.
 */
class TiltSensorController(
    context: Context,
    private val onTiltChanged: (GyroState) -> Unit,
    private val onShake: (Float) -> Unit = {}
) : SensorEventListener {

    companion object {
        private const val MIN_DISPATCH_INTERVAL_MS = 16L
        private const val DELTA_THRESHOLD = 0.008f
        private const val MAX_TILT_RADIANS = (Math.PI / 3.0).toFloat()
        private const val SHAKE_ACCEL_THRESHOLD = 14.5f
        private const val SHAKE_COOLDOWN_MS = 450L
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val activeSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val shakeSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            ?: if (activeSensor?.type != Sensor.TYPE_ACCELEROMETER) {
                sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            } else {
                null
            }

    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    private var isRegistered = false
    private var lastDispatchMs = 0L
    private var lastShakeMs = 0L
    private var lastState: GyroState? = null
    private var baselineRoll: Float? = null
    private var baselinePitch: Float? = null

    fun start() {
        if (isRegistered || (activeSensor == null && shakeSensor == null)) return
        baselineRoll = null
        baselinePitch = null
        lastState = null
        lastDispatchMs = 0L
        var anyRegistered = false
        if (activeSensor != null) {
            anyRegistered = sensorManager.registerListener(
                this,
                activeSensor,
                SensorManager.SENSOR_DELAY_GAME
            ) || anyRegistered
        }
        if (shakeSensor != null && shakeSensor != activeSensor) {
            anyRegistered = sensorManager.registerListener(
                this,
                shakeSensor,
                SensorManager.SENSOR_DELAY_GAME
            ) || anyRegistered
        }
        isRegistered = anyRegistered
    }

    fun stop() {
        if (!isRegistered) return
        sensorManager.unregisterListener(this)
        isRegistered = false
        lastState = null
        baselineRoll = null
        baselinePitch = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!isRegistered) return
        val now = SystemClock.uptimeMillis()

        if (event.sensor.type == Sensor.TYPE_LINEAR_ACCELERATION ||
            event.sensor.type == Sensor.TYPE_ACCELEROMETER
        ) {
            val ax = event.values[0]
            val ay = event.values[1]
            val az = event.values[2]
            val mag = kotlin.math.sqrt(ax * ax + ay * ay + az * az)
            val linearMag = if (event.sensor.type == Sensor.TYPE_LINEAR_ACCELERATION) {
                mag
            } else {
                abs(mag - SensorManager.GRAVITY_EARTH)
            }
            if (linearMag >= SHAKE_ACCEL_THRESHOLD && now - lastShakeMs >= SHAKE_COOLDOWN_MS) {
                lastShakeMs = now
                val intensity = ((linearMag - SHAKE_ACCEL_THRESHOLD) / 14f).coerceIn(0.25f, 1f)
                onShake(intensity)
            }
            if (event.sensor != activeSensor) return
        }

        if (now - lastDispatchMs < MIN_DISPATCH_INTERVAL_MS) return

        val next = when (event.sensor.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_ROTATION_VECTOR -> computeFromRotationVector(event.values)
            Sensor.TYPE_ACCELEROMETER -> computeFromAccelerometer(event.values)
            else -> return
        }

        val prev = lastState
        if (prev == null ||
            abs(next.x - prev.x) >= DELTA_THRESHOLD ||
            abs(next.y - prev.y) >= DELTA_THRESHOLD ||
            abs(next.z - prev.z) >= DELTA_THRESHOLD
        ) {
            lastState = next
            lastDispatchMs = now
            onTiltChanged(next)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op
    }

    private fun computeFromRotationVector(values: FloatArray): GyroState {
        SensorManager.getRotationMatrixFromVector(rotationMatrix, values)
        SensorManager.getOrientation(rotationMatrix, orientationAngles)
        val pitch = orientationAngles[1]
        val roll = orientationAngles[2]

        val baseRoll = baselineRoll ?: roll.also { baselineRoll = it }
        val basePitch = baselinePitch ?: pitch.also { baselinePitch = it }

        val normX = ((roll - baseRoll) / MAX_TILT_RADIANS).coerceIn(-1f, 1f)
        val normY = ((pitch - basePitch) / MAX_TILT_RADIANS).coerceIn(-1f, 1f)
        val normZ = (orientationAngles[0] / Math.PI.toFloat()).coerceIn(-1f, 1f)
        return GyroState(x = normX, y = normY, z = normZ)
    }

    private fun computeFromAccelerometer(values: FloatArray): GyroState {
        val normX = (-values[0] / SensorManager.GRAVITY_EARTH).coerceIn(-1f, 1f)
        val normY = (values[1] / SensorManager.GRAVITY_EARTH).coerceIn(-1f, 1f)
        return GyroState(x = normX, y = normY, z = 0f)
    }
}
