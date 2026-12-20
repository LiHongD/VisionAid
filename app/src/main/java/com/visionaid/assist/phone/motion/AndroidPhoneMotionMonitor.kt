package com.visionaid.assist.phone.motion

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlin.math.sqrt

/** 只在应用前台采集；Android 10 及以上的步伐事件需用户主动授权。 */
internal class AndroidPhoneMotionMonitor(private val context: Context) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val gyro = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val linear = manager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val step = manager?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
    private var estimator = PhoneMotionEstimator()
    private var stepActive = false

    val needsStepPermission: Boolean
        get() = gyro != null && step != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED

    fun start() {
        stop()
        if (manager == null || gyro == null) return
        manager.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME)
        if (linear != null) manager.registerListener(this, linear, SensorManager.SENSOR_DELAY_UI)
        if (step != null && !needsStepPermission) {
            stepActive = try {
                manager.registerListener(this, step, SensorManager.SENSOR_DELAY_NORMAL)
            } catch (_: SecurityException) {
                false
            }
        }
    }

    fun stop() {
        manager?.unregisterListener(this)
        estimator = PhoneMotionEstimator()
        stepActive = false
    }

    fun status(): PhoneMotion = estimator.status(SystemClock.elapsedRealtime(), stepSensorActive = stepActive)

    override fun onSensorChanged(event: SensorEvent) {
        val atMs = event.timestamp / 1_000_000L
        when (event.sensor.type) {
            Sensor.TYPE_STEP_DETECTOR -> estimator.onStep(atMs, SystemClock.elapsedRealtime())
            Sensor.TYPE_GYROSCOPE -> estimator.onRotation(atMs, magnitude(event.values))
            Sensor.TYPE_LINEAR_ACCELERATION -> estimator.onLinearMotion(atMs, magnitude(event.values))
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun magnitude(vector: FloatArray): Float = sqrt(
        vector[0] * vector[0] + vector[1] * vector[1] + vector[2] * vector[2],
    )
}
