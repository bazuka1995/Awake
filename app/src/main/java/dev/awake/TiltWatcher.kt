package dev.awake

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Works out how the phone is being held:
 *  - tilt: 0 = flat face up, 90 = upright, 180 = face down (e.g. held above you while lying on your back)
 *  - motion: a phone in a hand always wobbles a little; one lying on a table is perfectly still.
 *    This is what tells "held above my face" apart from "face down on the table", which have the same tilt.
 *  - proximity: covered while face down on a surface.
 */
class TiltWatcher(context: Context) : SensorEventListener {
    companion object {
        /** Twisting faster than this (rad/s) is turning the phone, not just holding it. */
        const val TURN_RAD_S = 0.8f
        /** Share of a second's readings above the threshold that counts as held (a hand: most; a desk bump: a few). */
        const val HELD_SHARE = 0.3f
        /** Degrees past the 45° line before the down edge changes. */
        const val EDGE_MARGIN = 15
    }

    private val sm = context.getSystemService(SensorManager::class.java)
    // Only a real gravity sensor: Android's software one (vendor "AOSP", on phones without one) runs the gyroscope at
    // about 200 a second on the main processor even when motion isn't wanted. Without it, the smoothed accelerometer
    // gives the angle instead.
    private val gravity = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)?.takeIf { it.vendor != "AOSP" }
    private val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val proximity = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
    private val light = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
    private var running = false

    private val smooth = FloatArray(3)
    private var primed = false
    private val accSmooth = FloatArray(3)
    private var accPrimed = false

    /** Degrees from flat face up, or null before the first reading. */
    @Volatile var tilt: Int? = null; private set
    /** elapsedRealtime of the last hand-sized movement. */
    @Volatile var lastMotionAt = 0L; private set
    /** Recent movement strength, for the live readout (rad/s with a gyroscope). */
    @Volatile var motion = 0f; private set
    @Volatile var proximityNear = false; private set
    /** Ambient light in lux, or null without a reading (no sensor, or not started). */
    @Volatile var lux: Float? = null; private set
    /** elapsedRealtime of the last real turn of the phone (a fast twist, or a different edge pointing down). */
    @Volatile var lastTurnAt = 0L; private set
    /** Movement above this counts as "in a hand". */
    var threshold = 0.015f

    val hasGyro get() = gyro != null

    /** [motion]: also the gyroscope (or fast accelerometer) for "in your hand" and turning; off when only the angle,
     *  light or proximity are needed, since it's the costliest of them. */
    fun start(motion: Boolean = true) {
        if (running && motion == motionOn) return
        val fresh = !running
        val motionTurnedOn = motion && !motionOn
        if (running) sm.unregisterListener(this)
        running = true
        motionOn = motion
        if (fresh) {
            primed = false
            accPrimed = false
            lastMotionAt = SystemClock.elapsedRealtime() // assume held when the screen comes on
            bucketStart = 0; bucketAbove = 0; bucketTotal = 0
        } else if (motionTurnedOn) {
            // No gyro readings yet: don't let a quiet second count as resting.
            lastMotionAt = SystemClock.elapsedRealtime()
            bucketStart = 0; bucketAbove = 0; bucketTotal = 0
        }
        // Gravity only gives the angle and which edge is down: 5 a second is plenty. Raw acceleration (no gravity
        // sensor) also stands in for the wobble, so it stays fast.
        if (gravity != null) sm.registerListener(this, gravity, SensorManager.SENSOR_DELAY_NORMAL)
        else accel?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        if (motion && gravity != null && gyro == null && accel != null) sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
        // 10 a second, delivered in batches every half second: enough to feel a hand's tremble and a turn.
        if (motion) gyro?.let { sm.registerListener(this, it, 100_000, 500_000) }
        proximity?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        light?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    fun stop() {
        if (!running) return
        running = false
        motionOn = false
        sm.unregisterListener(this)
        tilt = null
        lux = null
        proximityNear = false
    }

    private var motionOn = false

    /** True when the phone hasn't moved for [seconds]: it's lying on something, not in a hand. */
    fun stillFor(seconds: Int) = SystemClock.elapsedRealtime() - lastMotionAt >= seconds * 1000L

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GRAVITY -> updateTilt(e.values, 1f)
            Sensor.TYPE_ACCELEROMETER -> {
                // Without a gyroscope, movement is the accelerometer's deviation from its own smoothed value.
                if (gyro == null) {
                    if (accPrimed) {
                        val d = (0..2).maxOf { abs(e.values[it] - accSmooth[it]) }
                        noteMotion(d / 5f) // scale m/s² jitter to roughly gyroscope-sized numbers
                    }
                    for (i in 0..2) accSmooth[i] += (if (accPrimed) 0.2f else 1f) * (e.values[i] - accSmooth[i])
                    accPrimed = true
                }
                if (gravity == null) updateTilt(e.values, 0.2f)
            }
            Sensor.TYPE_GYROSCOPE -> {
                val (x, y, z) = e.values
                val m = sqrt(x * x + y * y + z * z)
                noteMotion(m)
                if (m > TURN_RAD_S) lastTurnAt = SystemClock.elapsedRealtime()
            }
            Sensor.TYPE_LIGHT -> lux = e.values[0]
            Sensor.TYPE_PROXIMITY -> proximityNear = e.values[0] < (proximity?.maximumRange ?: 5f).coerceAtMost(5f)
        }
    }

    // A hand trembles all the time; a desk only jolts now and then (typing, a bump, a fan). So "moving" means a good
    // share of the readings in a second are above the threshold, not a single spike.
    private var bucketStart = 0L
    private var bucketAbove = 0
    private var bucketTotal = 0

    private fun noteMotion(m: Float) {
        motion = motion * 0.8f + m * 0.2f
        val now = SystemClock.elapsedRealtime()
        if (m > threshold) bucketAbove++
        bucketTotal++
        if (now - bucketStart >= 1_000) {
            if (bucketTotal > 0 && bucketAbove >= bucketTotal * HELD_SHARE) lastMotionAt = now
            bucketStart = now; bucketAbove = 0; bucketTotal = 0
        }
    }

    private fun updateTilt(v: FloatArray, alpha: Float) {
        val a = if (primed) alpha else 1f
        for (i in 0..2) smooth[i] += a * (v[i] - smooth[i])
        primed = true
        val (x, y, z) = smooth
        val g = sqrt(x * x + y * y + z * z)
        if (g < 1f) return
        val deg = Math.toDegrees(acos((z / g).coerceIn(-1f, 1f).toDouble())).toInt()
        tilt = deg
        // Which edge points down, when the phone is upright enough for that to mean anything.
        if (deg !in 35..145) turnAngle = null
        if (deg in 35..145) {
            val a = Math.toDegrees(kotlin.math.atan2(x.toDouble(), y.toDouble())).let { if (it < 0) it + 360 else it }
            turnAngle = a.toFloat()
            val e = (((a + 45) % 360) / 90).toInt()
            val cur = downEdge
            // Change only once well past the 45° line (like Android's own auto-rotate): a phone held near a diagonal
            // doesn't flip back and forth with every tremble.
            val off = if (cur == null) 0.0 else abs(((a - cur * 90 + 540) % 360) - 180)
            if (cur == null || (e != cur && off > 45 + EDGE_MARGIN)) {
                if (cur != null) lastTurnAt = SystemClock.elapsedRealtime()
                downEdge = e
            }
        }
    }

    /** 0 = bottom edge down (upright portrait), 1, 2, 3 = the other edges; changes when you turn the phone or roll over. */
    @Volatile var downEdge: Int? = null; private set

    /** How far the phone is turned in its own plane, 0..360 (0 = bottom edge down), while upright enough to tell. */
    @Volatile var turnAngle: Float? = null; private set

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
