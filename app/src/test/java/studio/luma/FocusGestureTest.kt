package studio.luma

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h568dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FocusGestureTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val taps = mutableListOf<Offset>()
    private val holds = mutableListOf<Offset>()
    private val swipes = mutableListOf<Int>()
    private var zoom = 1f
    private var ev = 0f

    private fun finder(): SemanticsNodeInteraction {
        compose.runOnUiThread {
            compose.activity.setContent {
                Box(Modifier.fillMaxSize().testTag("finder").pointerInput(Unit) {
                    finderGestures(
                        onTap = { taps.add(it) },
                        onHold = { holds.add(it) },
                        onZoom = { zoom *= it },
                        onSwipe = { swipes.add(it) },
                        onExposure = { _, value -> ev = value },
                        onEnd = {}
                    )
                })
            }
        }
        return compose.onNodeWithTag("finder")
    }

    @Test fun pressUsesOriginalPointAndNeverTurnsIntoATapOnRelease() {
        val view = finder()
        val point = Offset(180f,245f)
        view.performTouchInput {
            click(point)
            down(point)
            moveBy(Offset(1f,2f))
            advanceEventTime(900)
            up()
        }
        compose.runOnIdle {
            assertEquals(listOf(point),taps)
            assertEquals(listOf(point),holds)
        }
    }

    @Test fun stationaryPressFiresBeforeFingerLifts() = with(compose) {
        val view = finder()
        view.performTouchInput { down(center) }
        mainClock.advanceTimeBy(1000)
        runOnIdle { assertEquals(1,holds.size) }
        view.performTouchInput { up() }
        runOnIdle {
            assertTrue(taps.isEmpty())
            assertEquals(1,holds.size)
        }
    }

    @Test fun swipesPinchesAndCancelledPressesNeverFocus() {
        finder().performTouchInput {
            down(center)
            cancel()
            swipeLeft()
            down(center)
            moveBy(Offset(0f,-100f))
            advanceEventTime(900)
            up()
            down(0,center - Offset(50f,0f))
            down(1,center + Offset(50f,0f))
            moveTo(0,center - Offset(100f,0f))
            moveTo(1,center + Offset(100f,0f))
            up(1)
            advanceEventTime(900)
            up(0)
        }
        compose.runOnIdle {
            assertTrue(taps.isEmpty())
            assertTrue(holds.isEmpty())
            assertEquals(listOf(1),swipes)
            assertTrue(ev > 0)
            assertEquals(2f,zoom,.05f)
        }
    }

    @Test fun badgeOnlyReportsLockAfterConfirmationAndLetsTheUserRelease() = with(compose) {
        val locked = mutableStateOf(false)
        val enabled = mutableStateOf(true)
        var releases = 0
        runOnUiThread {
            activity.setContent { FocusBadge(locked.value,enabled.value) { releases++ } }
        }
        onNodeWithText("AF LOCK").assertDoesNotExist()
        onNodeWithText("Tap to cancel").assertHasClickAction().performClick()
        runOnIdle { assertEquals(1,releases); locked.value = true }
        onNodeWithText("Focusing…").assertDoesNotExist()
        onNodeWithText("AF LOCK").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        onNodeWithText("Tap to unlock").performClick()
        runOnIdle { assertEquals(2,releases); enabled.value = false }
        onNodeWithText("Tap to unlock").assertDoesNotExist()
        onNodeWithText("AF LOCK").assertIsNotEnabled()
        Unit
    }
}
