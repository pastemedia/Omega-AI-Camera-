package studio.luma

import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowSensor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ShakeMonitorTest {
    private val app = RuntimeEnvironment.getApplication()
    private val sensors = shadowOf(checkNotNull(app.getSystemService(SensorManager::class.java)))
    private val gyro = ShadowSensor.newInstance(Sensor.TYPE_GYROSCOPE)
    private val transitions = mutableListOf<Boolean>()
    private val monitor = ShakeMonitor(app) { transitions.add(it) }

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
    private fun start() {
        sensors.addSensor(gyro)
        monitor.start()
        advance(200)
    }

    private fun event(x: Float = .2f, y: Float = 0f, z: Float = 0f, ageMs: Long = 0L) =
        SensorEventBuilder.newBuilder().setSensor(gyro)
            .setTimestamp(SystemClock.elapsedRealtimeNanos() - ageMs * 1_000_000L)
            .setValues(floatArrayOf(x,y,z)).build()

    private fun sample(x: Float = .2f, y: Float = 0f, z: Float = 0f, ageMs: Long = 0L) {
        sensors.sendSensorEventToListeners(event(x,y,z,ageMs), gyro)
    }

    @After fun release() = monitor.stop()

    @Test fun missingOrRejectedGyroDoesNotBlockTheCameraAndCanBeRetried() {
        monitor.start()
        assertTrue(sensors.listeners.isEmpty())
        sensors.setForceListenersToFail(true)
        start()
        assertTrue(sensors.listeners.isEmpty())
        assertFalse(monitor.isMoving())
        assertTrue(transitions.isEmpty())
        sensors.setForceListenersToFail(false)
        monitor.start()
        monitor.start()
        assertEquals(1, sensors.listeners.size)
    }

    @Test fun movementInAnyDirectionIsDetectedPromptlyAndExpiresEvenWithoutMoreEvents() {
        start()
        sample(.07f, .07f, .04f)
        assertFalse(monitor.isMoving())
        advance(20)
        sample(0f, 0f, -.12f)
        assertTrue(monitor.isMoving())
        repeat(30) { i ->
            advance(20)
            sample(0f, if (i%2 == 0) .15f else -.15f)
        }
        advance(649)
        assertTrue(monitor.isMoving())
        assertEquals(listOf(true), transitions)
        advance(1)
        assertFalse(monitor.isMoving())
        assertEquals(listOf(true, false), transitions)
    }

    @Test fun noiseIsolatedSpikesCloselySpacedDuplicatesAndInvalidValuesStayQuiet() {
        start()
        for (x in listOf(.03f, 4f, .03f, Float.NaN, Float.POSITIVE_INFINITY, 100f, -100f, .02f)) {
            sample(x)
            advance(20)
        }
        sample()
        advance(5)
        sample()
        advance(20)
        sample(0f)
        advance(20)
        sample()
        advance(100)
        sample()
        assertFalse(monitor.isMoving())
        assertTrue(transitions.isEmpty())
    }

    @Test fun lateSamplesCannotInventMotionOrExtendTheDeadline() {
        start()
        sample(ageMs=150)
        sample(ageMs=120)
        sample(ageMs=-50)
        sample(ageMs=-70)
        assertTrue(transitions.isEmpty())
        sample(ageMs=65)
        sample(ageMs=85)
        assertFalse(monitor.isMoving())
        sample(ageMs=45)
        assertTrue(monitor.isMoving())
        advance(200)
        sample(ageMs=150)
        sample(ageMs=120)
        advance(405)
        assertFalse(monitor.isMoving())
        assertEquals(listOf(true, false), transitions)
    }

    @Test fun stopClearsPendingWorkAndRestartIgnoresOldCallbacks() {
        start()
        val old = sensors.listeners.single()
        sample()
        advance(20)
        sample()
        monitor.stop()
        monitor.stop()
        assertFalse(monitor.isMoving())
        assertTrue(sensors.listeners.isEmpty())
        assertEquals(listOf(true, false), transitions)
        monitor.start()
        advance(20)
        old.onSensorChanged(event())
        advance(20)
        sample()
        assertFalse(monitor.isMoving())
        advance(20)
        sample()
        advance(20)
        sample(0f)
        advance(600)
        assertTrue(monitor.isMoving())
        advance(30)
        assertEquals(listOf(true, false, true, false), transitions)
    }
}
