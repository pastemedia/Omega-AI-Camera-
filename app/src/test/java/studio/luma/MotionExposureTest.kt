package studio.luma

import android.os.Looper
import android.util.Range
import androidx.concurrent.futures.CallbackToFutureAdapter
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import studio.luma.Skill.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class MotionExposureTest {
    private val speeds = Range(100_000L, 200_000_000L)
    private val iso = Range(50, 6400)
    private val metered = MeteredExposure(16_000_000, 200, 980)
    private val moving = SceneEvidence(fresh=true, motion=true, face=true, facesChecked=true)
    private val input = CaptureInputs(Mode.AUTO, scene=moving, supportsMotionShutter=true, autoNight=true)

    @Test fun aShorterShutterPreservesTheMeasuredExposureWithinTheNoiseBudget() {
        fun request(m: MeteredExposure = metered, zoom: Float = 1f, shaking: Boolean = false) =
            shorterExposure(m,1000,speeds,iso,zoom,shaking)
        assertEquals(MotionShutter(8_000_000,400),request())
        assertEquals(MotionShutter(4_000_000,800),request(shaking=true))
        assertEquals(MotionShutter(4_000_000,800),request(zoom=2f))
        assertEquals(MotionShutter(12_000_000,1600),request(metered.copy(iso=1200)))
        assertNull(request(metered.copy(iso=1500)))
        assertNull(request(metered.copy(timeNs=4_000_000)))
        for (ms in 1..100) for (s in 50..1600 step 17) {
            val old = metered.copy(timeNs=ms*1_000_000L,iso=s)
            val value = request(old,shaking=true) ?: continue
            assertTrue(value.iso in s..minOf(s*4,1600))
            assertTrue(value.timeNs <= old.timeNs*.8 && speeds.contains(value.timeNs))
            assertEquals(old.timeNs.toDouble()*s,value.timeNs.toDouble()*value.iso,value.timeNs*.5)
        }
    }

    @Test fun onlyCompareSensorTimestampsFromTheRealtimeClock() {
        val old = meterTimeMs(true, 670_123_456L, 990L)!!
        assertEquals(670L, old)
        assertNull(shorterExposure(metered.copy(atMs=old), 1000L, speeds, iso, 1f, true))
        assertEquals(990L, meterTimeMs(false, 670_123_456L, 990L))
        assertEquals(990L, meterTimeMs(false, null, 990L))
        assertNull(meterTimeMs(true, null, 990L))
        assertNull(meterTimeMs(true, 1_500_000_000L, 990L))
    }

    @Test fun noOverrideWithMissingHardwareStaleOrInvalidMeterOrInadequateHeadroom() {
        for (invalid in listOf(null, metered.copy(atMs=749), metered.copy(atMs=1001),
            metered.copy(timeNs=0), metered.copy(timeNs=200_000_000), metered.copy(iso=49))) {
            assertNull(shorterExposure(invalid,1000,speeds,iso,1f,true))
        }
        assertNull(shorterExposure(metered,1000,null,iso,1f,true))
        assertNull(shorterExposure(metered,1000,speeds,null,1f,true))
        assertNull(shorterExposure(metered,1000,speeds,Range(100,210),1f,true))
        assertNull(shorterExposure(metered,1000,Range(15_000_000L,20_000_000L),iso,1f,true))
    }

    @Test fun motionProtectsSinglePhotosAndPortraitsWithoutOverridingManualChoices() {
        for (mode in Mode.entries) {
            val p = CapturePlan.evaluate(input.copy(mode=mode))
            assertEquals(mode == Mode.AUTO || mode == Mode.PORTRAIT,p[MOTION])
            assertFalse(p[METER])
        }
        for (i in listOf(input.copy(device=true),input.copy(flash=true),
            input.copy(baseEv=2),input.copy(supportsMotionShutter=false),input.copy(scene=SceneEvidence()))) {
            assertFalse(CapturePlan.evaluate(i)[MOTION])
        }
        val normal = input.copy(scene=moving.copy(motion=false,steady=true))
        assertTrue(CapturePlan.evaluate(normal)[METER])
        assertFalse(CapturePlan.evaluate(normal.copy(focusLocked=true))[METER])
        val locked = CapturePlan.evaluate(input.copy(focusLocked=true,motionShutter=MotionShutter(4_000_000,800)))
        assertTrue(locked[MOTION])
        assertFalse(locked[METER])
        val notes = locked.afterFusion(0).notes("Saved")
        assertTrue(notes.any { it.title == "Focus" && "locked" in it.detail })
        assertTrue(notes.any { "1/250" in it.detail && "ISO 800" in it.detail })
    }

    @Test fun forcedHdrOnlyDisablesMotionProtectionWhenItCanTakeABracket() {
        val forced = input.copy(hdr=HdrMode.ON, evRange=-6..6, evStep=1f/3f)
        val bracket = CapturePlan.evaluate(forced)
        assertTrue(bracket[HDR])
        assertFalse(bracket[MOTION])
        assertTrue(HDR in bracket.decisions.single { it.skill == MOTION }.parents)

        for (single in listOf(forced.copy(enhance=false), forced.copy(evRange=0..0),
            forced.copy(evStep=0f), forced.copy(evRange=-1..1))) {
            val plan = CapturePlan.evaluate(single)
            assertEquals(1, plan.frames)
            assertFalse(plan[HDR])
            assertTrue(plan[MOTION])
            assertFalse(CapturePlan.evaluate(single.copy(flash=true))[MOTION])
        }
    }

    @Test fun gyroVetoesAutomaticBurstsBetweenFramesAndKeepsManualModes() {
        val stable = SceneEvidence(fresh=true, steady=true, contrast=true, dark=true,
            facesChecked=true,meterAdvice=-1)
        val base = input.copy(scene=stable,evRange=-6..6,evStep=1f/3f)
        assertTrue(CapturePlan.evaluate(base)[HDR])
        assertTrue(CapturePlan.evaluate(base.copy(hdr=HdrMode.OFF))[NIGHT])
        val shaken = base.copy(scene=stable.withShake(true))
        val plan = CapturePlan.evaluate(shaken)
        assertTrue(plan[MOTION])
        assertFalse(plan[EXPOSURE] || plan[STEADY] || plan[NIGHT] || plan[HDR])
        assertTrue(CapturePlan.evaluate(shaken.copy(hdr=HdrMode.ON))[HDR])
        assertTrue(CapturePlan.evaluate(shaken.copy(mode=Mode.NIGHT))[NIGHT])
        assertSame(stable, stable.withShake(false))
        assertTrue(CapturePlan.evaluate(base.copy(scene=SceneEvidence().withShake(true)))[MOTION])
    }

    @Test fun interopFailureTimeoutOrPauseDeliversOneResultAndLateCallbacksCannotAffectAnotherShot() {
        val gate = ShutterGate { it.run() }
        val outcomes = mutableListOf<Boolean>()
        val replies = mutableListOf<CallbackToFutureAdapter.Completer<Void>>()
        fun start() = gate.await(CallbackToFutureAdapter.getFuture { replies.add(it); "interop" }) {
            outcomes.add(it)
        }
        start()
        shadowOf(Looper.getMainLooper()).idleFor(250,TimeUnit.MILLISECONDS)
        assertEquals(listOf(false),outcomes)
        start()
        replies[0].set(null)
        assertEquals(1,outcomes.size)
        replies[1].set(null)
        start()
        replies[2].setException(IllegalArgumentException())
        start()
        gate.cancel()
        replies[3].set(null)
        shadowOf(Looper.getMainLooper()).idleFor(1,TimeUnit.SECONDS)
        assertEquals(listOf(false,true,false,false),outcomes)
    }
}
