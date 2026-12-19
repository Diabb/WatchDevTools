/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.SystemClock
import kotlin.math.sqrt

internal data class LiveSensorSnapshot(
    val pressureHpa: Float? = null,
    val altitudeMeters: Float? = null,
    val lightLux: Float? = null,
    val azimuthDeg: Float? = null,
    val magneticUt: Float? = null,
    val onWrist: Boolean? = null,
    val accelG: Float? = null,
    val gyroDps: Float? = null,
    val steps: Float? = null,
) {
    val hasAnyValue: Boolean
        get() = pressureHpa != null ||
                lightLux != null ||
                azimuthDeg != null ||
                magneticUt != null ||
                onWrist != null ||
                accelG != null ||
                gyroDps != null ||
                steps != null
}

/**
 * On-demand live monitor for permission-free watch sensors (barometer, ambient light,
 * compass/magnetometer, off-body wrist detection, and accelerometer).
 *
 * Registers listeners only while started and unregisters them immediately on [stop] so
 * idle battery impact stays zero. All callbacks run on [mainHandler].
 */
internal class LiveSensorsMonitor(
    private val sensorManager: SensorManager?,
    private val mainHandler: Handler,
    private val onUpdate: (LiveSensorSnapshot) -> Unit,
) {
    private val trackedSensors: List<Sensor> = buildList {
        val sm = sensorManager ?: return@buildList
        for (type in TRACKED_TYPES) {
            sm.getDefaultSensor(type)?.let { add(it) }
        }
    }

    val isAvailable: Boolean
        get() = trackedSensors.isNotEmpty()

    var isRunning: Boolean = false
        private set

    var snapshot: LiveSensorSnapshot = LiveSensorSnapshot()
        private set

    private val rotationMatrix = FloatArray(9)
    private val orientation = FloatArray(3)
    private var lastEmitMs = 0L
    private var pendingEmit = false

    private val emitRunnable = Runnable {
        pendingEmit = false
        if (!isRunning) return@Runnable
        lastEmitMs = SystemClock.elapsedRealtime()
        onUpdate(snapshot)
    }

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (!isRunning) return
            var immediate = !snapshot.hasAnyValue
            when (event.sensor.type) {
                Sensor.TYPE_PRESSURE -> {
                    val hpa = event.values[0]
                    val alt =
                        SensorManager.getAltitude(SensorManager.PRESSURE_STANDARD_ATMOSPHERE, hpa)
                    snapshot = snapshot.copy(pressureHpa = hpa, altitudeMeters = alt)
                }

                Sensor.TYPE_LIGHT -> {
                    snapshot = snapshot.copy(lightLux = event.values[0])
                }

                Sensor.TYPE_ROTATION_VECTOR -> {
                    SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                    SensorManager.getOrientation(rotationMatrix, orientation)
                    val deg = Math.toDegrees(orientation[0].toDouble()).toFloat()
                    snapshot = snapshot.copy(azimuthDeg = ((deg % 360f) + 360f) % 360f)
                }

                Sensor.TYPE_MAGNETIC_FIELD -> {
                    val x = event.values[0]
                    val y = event.values[1]
                    val z = event.values[2]
                    val norm = sqrt(x * x + y * y + z * z)
                    snapshot = snapshot.copy(magneticUt = norm)
                }

                Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT -> {
                    val onWrist = event.values[0] >= 1f
                    if (snapshot.onWrist != onWrist) immediate = true
                    snapshot = snapshot.copy(onWrist = onWrist)
                }

                Sensor.TYPE_ACCELEROMETER -> {
                    val x = event.values[0]
                    val y = event.values[1]
                    val z = event.values[2]
                    val g = sqrt(x * x + y * y + z * z) / SensorManager.STANDARD_GRAVITY
                    snapshot = snapshot.copy(accelG = g)
                }

                Sensor.TYPE_GYROSCOPE -> {
                    val x = event.values[0]
                    val y = event.values[1]
                    val z = event.values[2]
                    val dps = sqrt(x * x + y * y + z * z)
                    snapshot = snapshot.copy(gyroDps = dps)
                }

                Sensor.TYPE_STEP_COUNTER -> {
                    snapshot = snapshot.copy(steps = event.values[0])
                }
            }
            scheduleEmit(immediate)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    fun start(): Boolean {
        val sm = sensorManager ?: return false
        if (trackedSensors.isEmpty() || isRunning) return isRunning
        snapshot = LiveSensorSnapshot()
        lastEmitMs = 0L
        pendingEmit = false
        isRunning = true
        for (sensor in trackedSensors) {
            sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI, mainHandler)
        }
        return true
    }

    fun stop() {
        if (!isRunning) return
        isRunning = false
        pendingEmit = false
        mainHandler.removeCallbacks(emitRunnable)
        sensorManager?.unregisterListener(listener)
    }

    private fun scheduleEmit(immediate: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - lastEmitMs
        if (immediate || elapsed >= EMIT_INTERVAL_MS) {
            if (pendingEmit) {
                pendingEmit = false
                mainHandler.removeCallbacks(emitRunnable)
            }
            lastEmitMs = now
            onUpdate(snapshot)
        } else if (!pendingEmit) {
            pendingEmit = true
            mainHandler.postDelayed(emitRunnable, EMIT_INTERVAL_MS - elapsed)
        }
    }

    companion object {
        private const val EMIT_INTERVAL_MS = 250L
        private val TRACKED_TYPES = intArrayOf(
            Sensor.TYPE_PRESSURE,
            Sensor.TYPE_LIGHT,
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_MAGNETIC_FIELD,
            Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT,
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_GYROSCOPE,
            Sensor.TYPE_STEP_COUNTER,
        )
    }
}
