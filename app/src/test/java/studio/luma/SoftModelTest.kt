package studio.luma

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SoftModelTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val model get() = checkNotNull(SoftModel.load(app))
    private val period = 166_666_667L

    private fun flat(value: Int) = ByteBuffer.wrap(ByteArray(576*4) {
        if (it%4 == 3) 0 else value.toByte()
    })

    @Test fun sharedWeightsAndInputsAreValidated() {
        val raw = app.assets.open(SoftModel.FILE).use { it.readBytes() }
        assertEquals(6832,raw.size)
        assertThrows(IllegalArgumentException::class.java) { SoftModel.decode(raw.copyOf(100)) }
        raw[50] = (raw[50].toInt() xor 16).toByte()
        assertThrows(IllegalArgumentException::class.java) { SoftModel.decode(raw) }
        assertThrows(IllegalArgumentException::class.java) { model.predict(ByteBuffer.allocate(4)) }
        for (grey in 0..255) {
            val values = model.predict(flat(grey))
            assertEquals(0f,values.strength,0f)
            assertTrue(values.lift in 0f..0.49f && values.sigma in 0f..22f)
            if (grey >= 191 || grey <= 3) assertEquals(0f,values.lift,0f)
        }
        assertTrue(model.predict(flat(90)).lift > .08f)
    }

    @Test fun filmControlsSlewBetweenMeasurementsAndResetOnCutsAndGaps() {
        val net = model
        val film = SoftVideo(net)
        val a = flat(99)
        val b = flat(135)
        val lift = net.predict(a).lift
        film.sample(a,0)
        assertEquals(lift,film.params(0)[0],1e-6f)
        film.sample(b,period)
        assertEquals(lift,film.params(period)[0],1e-6f)
        val halfway = film.params(period+50_000_000L)[0]
        val result = film.params(period+100_000_000L)[0]
        assertEquals((lift+result)*.5f,halfway,1e-6f)
        assertTrue(abs(lift-result) < abs(lift-net.predict(b).lift))
        film.sample(flat(228),2*period)
        assertEquals(0f,film.params(2*period)[0],0f)
        film.sample(a,9*period)
        assertEquals(lift,film.params(9*period)[0],0f)
        film.reframe()
        for (n in 10..13) {
            film.sample(b,n*period)
            assertEquals(lift,film.params((n+1)*period)[0],0f)
        }
        film.sample(b,14*period)
        assertNotEquals(lift,film.params(15*period)[0],1e-6f)
    }

    @Test fun oneAutomaticPassPerCopyAndNoProcessingOfOriginals() {
        for (mode in Mode.entries) for (bits in 0..15) {
            fun flag(bit: Int) = bits and (1 shl bit) != 0
            val input = CaptureInputs(mode,softLight=flag(0),enhance=flag(1),device=flag(2),denoise=flag(3))
            val plan = CapturePlan.evaluate(input).afterFusion(0)
            val active = flag(0) && flag(1) && mode != Mode.PRO && mode != Mode.VIDEO
            assertEquals(active,plan[Skill.SOFT])
            if (active) {
                assertTrue(plan.makeCopy)
                assertFalse(plan[Skill.TONE] || plan[Skill.DENOISE])
            }
        }
        assertFalse(CapturePlan.forEdit(Look())[Skill.SOFT])
    }

    @Test fun replayTrainingFixturesUsingThePackagedModelAndVideoController() {
        val file = System.getenv("LUMA_SOFT_PARITY") ?: return
        val net = model
        var photos = 0
        var frames = 0
        DataInputStream(File(file).inputStream().buffered()).use { stream ->
            while (stream.available() > 0) {
                val video = stream.readInt() == 1
                val n = stream.readInt()
                val film = SoftVideo(net)
                val inputs = Array(n) { ByteBuffer.wrap(ByteArray(576*4).also { stream.readFully(it) }) }
                for (input in inputs) {
                    val actual = net.predict(input)
                    assertEquals(0,input.position())
                    assertEquals(stream.readFloat(),actual.lift,1e-5f)
                    assertEquals(stream.readFloat(),actual.sigma,1e-4f)
                    assertEquals(stream.readFloat(),actual.strength,1e-5f)
                }
                for ((i,input) in inputs.withIndex()) {
                    val expected = FloatArray(3) { stream.readFloat() }
                    if (video) {
                        film.sample(input,i*period)
                        assertArrayEquals(expected,film.params(i*period+100_000_000L),1e-4f)
                        frames++
                    } else photos++
                }
            }
        }
        assertEquals(848,photos)
        assertEquals(864,frames)
    }
}
