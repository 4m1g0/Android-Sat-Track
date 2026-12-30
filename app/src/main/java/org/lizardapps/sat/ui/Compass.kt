package org.lizardapps.sat.ui

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import org.lizardapps.sat.core.Station
import org.lizardapps.sat.core.Vec3
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Attitude of the phone. [top] (the top of the screen as it is turned now) and [back] are directions in east, north, up, from the magnetic north.
 * [accuracy] is a SensorManager.SENSOR_STATUS_*; [errorDeg] the estimate of the heading error, if the sensor gives it.
 */
data class CompassReading(val top: Vec3, val back: Vec3, val accuracy: Int, val errorDeg: Float?) {
    /** Azimuth that is "up" in a map on the screen: of the top edge when the phone lies flat, of the back when it is held upright. */
    fun heading(declination: Float): Float = azimuth(top + back, declination).toFloat()

    /** Azimuth and elevation where the back of the phone, or its top edge, points. */
    fun pointing(topEdge: Boolean, declination: Float): Pair<Double, Double> {
        val v = if (topEdge) top else back
        return azimuth(v, declination) to Math.toDegrees(asin((v.z / v.length).coerceIn(-1.0, 1.0)))
    }

    private fun azimuth(v: Vec3, declination: Float) = (Math.toDegrees(atan2(v.x, v.y)) + declination + 360) % 360
}

/** Degrees from the magnetic to the true north at the station. */
fun declination(station: Station): Float =
    GeomagneticField(station.lat.toFloat(), station.lon.toFloat(), station.altM.toFloat(), System.currentTimeMillis()).declination

/** The attitude while the screen is resumed; null without sensors or before the first reading. */
@Composable
fun rememberCompass(enabled: Boolean): State<CompassReading?> {
    val context = LocalContext.current
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    return produceState<CompassReading?>(null, enabled, owner) {
        value = null
        if (enabled) owner.repeatOnLifecycle(Lifecycle.State.RESUMED) { readings(context, view).conflate().collect { value = it } }
    }
}

private fun readings(context: Context, view: View) = callbackFlow<CompassReading> {
    val sensors = context.getSystemService(SensorManager::class.java)
    val rotation = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    val magnetometer = sensors.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    val accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    val listener = object : SensorEventListener {
        val matrix = FloatArray(9)
        var gravity: FloatArray? = null
        var field: FloatArray? = null
        var accuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
        var error: Float? = null
        var top: Vec3? = null
        var back: Vec3? = null

        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR -> {
                    SensorManager.getRotationMatrixFromVector(matrix, event.values)
                    error = event.values.getOrNull(4)?.takeIf { it > 0 }?.let { Math.toDegrees(it.toDouble()).toFloat() }
                }
                Sensor.TYPE_ACCELEROMETER -> gravity = event.values.clone()
                else -> {
                    field = event.values.clone()
                    accuracy = event.accuracy
                }
            }
            if (rotation == null) {
                if (!SensorManager.getRotationMatrix(matrix, null, gravity ?: return, field ?: return)) return
            } else if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
            // Columns of the matrix: the axes of the device in world coordinates.
            val x = Vec3(matrix[0].toDouble(), matrix[3].toDouble(), matrix[6].toDouble())
            val y = Vec3(matrix[1].toDouble(), matrix[4].toDouble(), matrix[7].toDouble())
            val z = Vec3(matrix[2].toDouble(), matrix[5].toDouble(), matrix[8].toDouble())
            val up = when (view.display?.rotation) {
                Surface.ROTATION_90 -> x
                Surface.ROTATION_180 -> y * -1.0
                Surface.ROTATION_270 -> x * -1.0
                else -> y
            }
            // Smoothing the vectors, not the angles, has no jump between 359 and 0.
            val newTop = smooth(top, up)
            val newBack = smooth(back, z * -1.0)
            top = newTop
            back = newBack
            trySend(CompassReading(newTop, newBack, accuracy, error))
        }

        fun smooth(old: Vec3?, new: Vec3) = if (old == null) new else old + (new - old) * 0.25

        override fun onAccuracyChanged(sensor: Sensor, value: Int) {
            if (sensor.type == Sensor.TYPE_MAGNETIC_FIELD) accuracy = value
        }
    }
    // The magnetometer is also read with the rotation vector: its accuracy tells when to calibrate.
    for (sensor in listOfNotNull(rotation, magnetometer, accelerometer.takeIf { rotation == null })) {
        sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
    }
    awaitClose { sensors.unregisterListener(listener) }
}
