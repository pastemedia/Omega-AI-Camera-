package studio.luma

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class PhotoFilterTest {
    private fun channel(pixel: Int, shift: Int) = pixel ushr shift and 255
    private val ramp = IntArray(256) { it * 0x010101 }
    private val colours = Random(5150).let { random -> IntArray(1024) { random.nextInt() } }

    @Test fun zeroInvalidAndUnresolvedGradesKeepTheExactInput() {
        for (filter in PhotoFilter.entries) {
            for (strength in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
                val renderer = FilterRenderer(filter, strength)
                for (pixel in colours) assertEquals(pixel, renderer.render(pixel))
            }
        }
        for (filter in listOf(PhotoFilter.NONE, PhotoFilter.AUTO)) {
            val renderer = FilterRenderer(filter, 1f)
            for (pixel in colours) assertEquals(pixel, renderer.render(pixel))
        }
    }

    @Test fun blendIsIndependentPerChannelAndRetainsAlpha() {
        for (filter in PhotoFilter.entries) {
            val full = FilterRenderer(filter, 1f)
            val capped = FilterRenderer(filter, 1.3f)
            val part = FilterRenderer(filter, .375f)
            for (pixel in colours) {
                val target = full.render(pixel)
                val mixed = part.render(pixel)
                assertEquals(target, capped.render(pixel))
                assertEquals(channel(pixel, 24), channel(target, 24))
                assertEquals(channel(pixel, 24), channel(mixed, 24))
                for (shift in 0..16 step 8) {
                    val expected = (5 * channel(pixel, shift) + 3 * channel(target, shift) + 4) / 8
                    assertEquals(expected, channel(mixed, shift))
                }
            }
        }
    }

    @Test fun continuousMonotonicRampsAndDistinctLooks() {
        val treatments = PhotoFilter.entries.filterNot { it == PhotoFilter.AUTO }.map { filter ->
            val renderer = FilterRenderer(filter, 1f)
            val gray = ramp.map(renderer::render)
            for (shift in 0..16 step 8) {
                assertTrue(filter.title, gray.zipWithNext().all { (a,b) ->
                    channel(b, shift) - channel(a, shift) in 0..2
                })
            }
            if (filter != PhotoFilter.FADE) {
                assertEquals(0, gray.first())
                assertEquals(0xffffff, gray.last())
            }
            colours.take(12).map(renderer::render)
        }
        assertEquals(treatments.size, treatments.distinct().size)
    }

    @Test fun monochromeFiltersRemoveColourAndNoirDeepensShadows() {
        for (filter in listOf(PhotoFilter.MONO, PhotoFilter.NOIR)) {
            val renderer = FilterRenderer(filter, 1f)
            for (pixel in colours) {
                val result = renderer.render(pixel)
                assertEquals(channel(result, 0), channel(result, 8))
                assertEquals(channel(result, 0), channel(result, 16))
            }
        }
        val mono = FilterRenderer(PhotoFilter.MONO, 1f)
        val noir = FilterRenderer(PhotoFilter.NOIR, 1f)
        assertTrue(noir.render(ramp[70]) < mono.render(ramp[70]))
        assertTrue(noir.render(ramp[195]) > mono.render(ramp[195]))
        val sepia = FilterRenderer(PhotoFilter.SEPIA, 1f).render(0x5699af)
        assertTrue(channel(sepia, 16) > channel(sepia, 8))
        assertTrue(channel(sepia, 8) > channel(sepia, 0))
    }

    @Test fun autoBalancesCoherentCastsWithoutFollowingDominantColours() {
        fun cast(shift: Int) = IntArray(120) { ramp[65 + it] + shift * 0x10000 - shift }
        for (shift in listOf(-11, 11)) {
            val source = cast(shift)
            val choice = recommendFilter(source, false)
            assertEquals(if (shift < 0) PhotoFilter.WARM else PhotoFilter.COOL, choice)
            val target = FilterRenderer(choice, 1f).render(source[60])
            assertTrue(abs(channel(target, 16) - channel(target, 0)) < 2 * abs(shift))
        }
        assertEquals(PhotoFilter.NONE, recommendFilter(intArrayOf(), false))
        assertEquals(PhotoFilter.NONE, recommendFilter(IntArray(100) { 0x9020ea }, false))
        assertEquals(PhotoFilter.NONE, recommendFilter(IntArray(100) { 0x909090 }, false))
        assertEquals(PhotoFilter.NONE, recommendFilter(IntArray(100) { if (it < 50) 0x807060 else 0x607080 }, false))
    }

    @Test fun autoProtectsFacesAndAvoidsStrongUnrequestedLooks() {
        val flat = IntArray(100) { ramp[70 + it] }
        val harsh = IntArray(100) { if (it < 25) ramp[25] else if (it < 75) ramp[135] else ramp[245] }
        assertEquals(PhotoFilter.CHROME, recommendFilter(flat, false))
        assertEquals(PhotoFilter.FADE, recommendFilter(harsh, false))
        assertEquals(PhotoFilter.NONE, recommendFilter(ramp.copyOfRange(40, 215), false))
        for (frame in listOf(flat, harsh, IntArray(100) { 0x9e8062 })) {
            assertEquals(PhotoFilter.NONE, recommendFilter(frame, true))
        }
        val coolPortrait = IntArray(100) { if (it < 30) 0xa0afbe else 0x9e8062 }
        assertEquals(PhotoFilter.WARM, recommendFilter(coolPortrait, true))
        assertTrue(filterRationale(PhotoFilter.WARM, true).contains("cool"))
        assertTrue(filterRationale(PhotoFilter.COOL, false).contains("warm"))
        assertTrue(filterRationale(PhotoFilter.NONE, true).contains("skin"))
    }

    @Test fun sparseExtremePixelsDoNotCallForFade() {
        val scattered = IntArray(100) { when (it) {
            in 0..6 -> 0xffffff
            in 7..13 -> 0
            else -> 0x808080
        } }
        assertEquals(PhotoFilter.NONE, recommendFilter(scattered, false))
        assertEquals(recommendFilter(scattered, false), recommendFilter(scattered.reversedArray(), false))
    }
}
