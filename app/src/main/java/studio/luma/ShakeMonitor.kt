package studio.luma

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.MainThread

/** Brief motion veto between preview samples. A missing gyro leaves preview analysis in charge. */
@MainThread
internal class ShakeMonitor(context: Context, private val onChange: (Boolean) -> Unit) {
    private val sensors = context.applicationContext.getSystemService(SensorManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var listener: SensorEventListener? = null
    private var previous = 0L
    private var onset = 0L
    private var until = 0L
    private var reported = false

    fun start() {
        if (listener != null) return
        val manager = sensors ?: return
        val next = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                if (listener === this) sample(event.timestamp, event.values)
            }
        }
        try {
            val gyro = manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return
            if (manager.registerListener(next, gyro, SensorManager.SENSOR_DELAY_GAME, main))
                listener = next
        } catch (_: RuntimeException) {
            // Sensor access can be restricted by the device.
        }
    }

    fun stop() {
        val old = listener ?: return
        listener = null
        sensors?.unregisterListener(old)
        main.removeCallbacks(expire)
        previous = 0L
        onset = 0L
        until = 0L
        report(false)
    }

    fun isMoving() = SystemClock.elapsedRealtimeNanos() < until

    private fun sample(time: Long, axis: FloatArray) {
        val now = SystemClock.elapsedRealtimeNanos()
        if (time <= previous || time > now || now - time > MAX_AGE_NS || axis.size < 3) return
        // Magnitude is invariant under phone rotation and survives rapid changes of direction.
        val speed2 = axis[0]*axis[0] + axis[1]*axis[1] + axis[2]*axis[2]
        val moving = speed2 >= .10f*.10f && speed2 <= 40f*40f
        if (!moving) onset = 0L
        else if (onset == 0L || time - previous > MAX_GAP_NS) onset = time
        previous = time
        if (onset == 0L || time - onset < CONFIRM_NS) return

        until = time + HOLD_NS
        if (!reported) {
            // Only one timer, even during a long pan. It also clears a silent sensor.
            main.postDelayed(expire, ceilMillis(until - now))
            report(true)
        }
    }

    private val expire = object : Runnable {
        override fun run() {
            val left = until - SystemClock.elapsedRealtimeNanos()
            if (left > 0) main.postDelayed(this, ceilMillis(left)) else report(false)
        }
    }

    private fun report(moving: Boolean) {
        if (reported == moving) return
        reported = moving
        onChange(moving)
    }

    private fun ceilMillis(ns: Long) = (ns + 999_999L) / 1_000_000L

    private companion object {
        // At ~50 Hz two consecutive readings above 0.10 rad/s confirm movement.
        const val CONFIRM_NS = 12_000_000L
        const val MAX_GAP_NS = 80_000_000L
        const val MAX_AGE_NS = 100_000_000L
        const val HOLD_NS = 650_000_000L
    }
}
