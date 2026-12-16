package studio.luma

import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CinemaGradeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val grade get() = checkNotNull(CinemaGrade.load(app))
    private val zero = FloatArray(4)
    private val period = 166_666_667L

    private fun frame(t: Int, flat: Int? = null): ByteBuffer {
        val pixels = ByteBuffer.allocateDirect(32*18*4)
        repeat(576) {
            val v = flat ?: (56+it*19%130)
            pixels.put((v+5*t).toByte()).put((v+3*t).toByte()).put((v+2*t).toByte()).put(-1)
        }
        pixels.rewind()
        return pixels
    }

    @Test fun corruptOrWrongAssetsAreRejected() {
        val bytes = app.assets.open(CinemaGrade.FILE).use { it.readBytes() }
        assertEquals(9076, bytes.size)
        assertThrows(IllegalArgumentException::class.java) { CinemaGrade.decode(bytes.copyOf(200)) }
        bytes[80] = (bytes[80].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { CinemaGrade.decode(bytes) }
        val photo = app.assets.open(BalanceModel.FILE).use { it.readBytes() }
        assertThrows(IllegalArgumentException::class.java) { CinemaGrade.decode(photo) }
        assertThrows(IllegalArgumentException::class.java) { grade.sample(ByteBuffer.allocate(8),0) }
    }

    @Test fun stationaryShadowsAndHighlightsDoNotAcquireAnAdaptiveCast() {
        val weights = grade
        for (v in listOf(0, 18, 72, 127, 178, 230, 255)) {
            val model = weights.fresh()
            val pixels = frame(0,v)
            repeat(12) { t ->
                model.sample(pixels,t*period)
                assertArrayEquals(zero,model.params(t*period+period),0f)
                assertEquals(0,pixels.position())
            }
        }
    }

    @Test fun exposureRampMatchesPythonAndSlewsAcrossFrames() {
        val model = grade
        repeat(4) { model.sample(frame(it),it*period) }
        val t = 3*period
        val previous = floatArrayOf(-.05844636f,-.0350254f,.00293593f,0f)
        val next = floatArrayOf(-.1323323f,-.05907453f,.01087218f,0f)
        assertArrayEquals(previous,model.params(t),1e-5f)
        assertArrayEquals(FloatArray(4) { (previous[it]+next[it])/2 },model.params(t+50_000_000L),1e-5f)
        assertArrayEquals(next,model.params(t+100_000_000L),1e-5f)
        assertArrayEquals(zero,model.fresh().params(t),0f)
    }

    @Test fun cutsGapsAndClockResetsClearTheCorrection() {
        for (time in listOf(0L, 6*period, 12*period)) {
            val model = grade
            repeat(6) { model.sample(frame(it),it*period) }
            assertTrue(model.params(6*period)[0] < -.1f)
            model.sample(if (time == 6*period) frame(0,0) else frame(5), time)
            assertArrayEquals(zero,model.params(time),0f)
            assertArrayEquals(zero,model.params(time+period),0f)
        }
    }

    @Test fun manualChangeFadesOutCorrectionAndEstablishesANewBaseline() {
        val model = grade
        repeat(4) { model.sample(frame(it),it*period) }
        val last = model.params(4*period).copyOf()
        assertTrue(last[0] < -.1f)
        model.reframe()
        for (i in 4..8) {
            model.sample(frame(minOf(i,7)),i*period)
            if (i == 4) assertArrayEquals(last,model.params(i*period),1e-6f)
            assertArrayEquals(zero,model.params(i*period+100_000_000L),1e-6f)
        }
        model.sample(frame(1),9*period)
        assertTrue(model.params(10*period)[0] > 0f)
    }

    @Test fun recordingCannotActivateStillPhotoProcessing() {
        val p = CapturePlan.evaluate(CaptureInputs(Mode.VIDEO, flash=true, rawBound=true,
            device=true, autoNight=true, look=Look(balance=1f), hdr=HdrMode.ON))
        assertFalse(p.makeCopy)
        assertFalse(p[Skill.DEVICE] || p[Skill.FLASH] || p[Skill.RAW] || p[Skill.HDR] || p[Skill.COACH])
        assertEquals(1,p.frames)
    }

    @Test fun exportedHeldOutVideoReplayMatchesThePhoneModel() {
        val path = System.getenv("LUMA_CINEMA_PARITY") ?: return
        val weights = grade
        val limits = floatArrayOf(.24f,.11f,.075f,.14f)
        DataInputStream(File(path).inputStream().buffered()).use { stream ->
            repeat(70) {
                val model = weights.fresh()
                val samples = Array(36) { ByteBuffer.wrap(ByteArray(576*4).also { stream.readFully(it) }) }
                repeat(144) { frame ->
                    val time = frame*1_000_000_000L/24
                    if (frame%4 == 0) model.sample(samples[frame/4],time)
                    val params = model.params(time)
                    for (i in params.indices) {
                        assertTrue(abs(params[i]) <= limits[i]+1e-6f)
                        assertEquals(stream.readFloat(),params[i],1e-5f)
                    }
                }
            }
            assertEquals(-1,stream.read())
        }
    }
}
