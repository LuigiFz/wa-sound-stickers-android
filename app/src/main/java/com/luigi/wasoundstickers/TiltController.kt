package com.luigi.wasoundstickers

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 3D tilt suave con el acelerómetro: la vista se inclina según cómo sostienes
 * el teléfono y un brillo (glare) se desplaza en sentido contrario.
 */
class TiltController(
    context: Context,
    private val target: View,
    private val glare: View?
) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val sensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val density = context.resources.displayMetrics.density

    private var neutralRoll = Float.NaN
    private var neutralPitch = Float.NaN
    private var roll = 0f
    private var pitch = 0f
    private var started = false

    init {
        target.cameraDistance = 12000f * density
    }

    fun start() {
        if (sensor == null || started) return
        neutralRoll = Float.NaN
        neutralPitch = Float.NaN
        roll = 0f
        pitch = 0f
        sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        started = true
        target.post {
            target.pivotX = target.width / 2f
            target.pivotY = target.height / 2f
        }
    }

    fun stop() {
        if (!started) return
        sensorManager?.unregisterListener(this)
        started = false
        target.rotationX = 0f
        target.rotationY = 0f
        glare?.alpha = 0f
    }

    fun recenter() {
        neutralRoll = Float.NaN
        neutralPitch = Float.NaN
        target.rotationX = 0f
        target.rotationY = 0f
        glare?.alpha = 0f
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val currentRoll = Math.toDegrees(
            atan2(x.toDouble(), sqrt((y * y + z * z).toDouble()))
        ).toFloat()
        val currentPitch = Math.toDegrees(
            atan2(y.toDouble(), sqrt((x * x + z * z).toDouble()))
        ).toFloat()

        if (neutralRoll.isNaN()) {
            neutralRoll = currentRoll
            neutralPitch = currentPitch
            return
        }

        val deltaRoll = (currentRoll - neutralRoll).coerceIn(-7f, 7f)
        val deltaPitch = (currentPitch - neutralPitch).coerceIn(-7f, 7f)

        roll += (deltaRoll - roll) * 0.18f
        pitch += (deltaPitch - pitch) * 0.18f

        if (!target.isShown) return

        target.rotationY = -roll
        target.rotationX = pitch
        glare?.let {
            it.alpha = 0.05f + ((abs(roll) + abs(pitch)) / 14f) * 0.16f
            it.translationX = -roll * 2.6f * density
            it.translationY = pitch * 2.6f * density
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
