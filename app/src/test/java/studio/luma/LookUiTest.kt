package studio.luma

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import java.io.File
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LookUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private var saved: Look? = null
    private var cancelled = false

    private fun open(initial: Look = Look(), editing: Boolean = false, source: Bitmap? = null) {
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    LookPicker(initial, source, editing, close = { cancelled = true }) { saved = it }
                }
            }
        }
    }

    private fun strength(label: String, value: Float) {
        compose.onNodeWithContentDescription(label).performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
    }

    @Test fun combineIndependentAdjustmentsWithoutPreview() {
        open()
        with(compose) {
            onNodeWithText("Natural").assertIsSelected()
            onNodeWithText("Film").performScrollTo().performClick()
            onNodeWithText("Film").assertIsSelected()
            strength("Style strength", .5f)
            onNodeWithText("Retouch").performClick()
            onAllNodesWithText("Off").assertCountEquals(2)
            strength("Auto balance", .6f)
            strength("Face retouch", .3f)
            onNodeWithText("Filters").performClick()
            onNodeWithText("Auto").performScrollTo().performClick()
            onNodeWithText("Auto").assertIsSelected()
            strength("Filter intensity", .8f)
            onNodeWithText("Styles").performClick()
            onNodeWithText("Film").assertIsSelected()
            onNodeWithText("Apply").performClick()
            assertEquals(Look(PhotoStyle.FILM, .5f, .3f, PhotoFilter.AUTO, .8f, balance = .6f), saved)
        }
    }

    @Test fun balanceOnlyCanSaveACopyAndDoesNotEnableRetouch() {
        open(Look(strength = 0f), editing = true)
        with(compose) {
            onNodeWithText("Retouch").performClick()
            onNodeWithText("Save copy").assertIsNotEnabled()
            strength("Auto balance", .4f)
            onNodeWithText("Save copy").assertIsEnabled()
            onNodeWithText("Turn off retouch").assertDoesNotExist()
            onNodeWithText("Off").assertExists()
            strength("Auto balance", 0f)
            onNodeWithText("Save copy").assertIsNotEnabled()
            strength("Auto balance", .7f)
            onNodeWithText("Save copy").performClick()
            assertEquals(Look(strength = 0f, balance = .7f), saved)
        }
    }

    @Test fun cameraRestoresAndClampsBalanceWithMissingValuesOff() {
        val prefs = compose.activity.getSharedPreferences("look-ui-test", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().putFloat("intensity", 0f).apply()
        val previous = Look.restore(prefs)
        assertFalse(previous.hasBalance)
        assertFalse(previous.hasEdits)
        previous.copy(balance = 1.4f).save(prefs)
        assertEquals(1f, Look.restore(prefs).balance, 0f)
        previous.copy(balance = Float.NaN).save(prefs)
        assertEquals(previous, Look.restore(prefs))
        previous.copy(balance = .25f).save(prefs)
        open(Look.restore(prefs))
        compose.onNodeWithText("Retouch").performClick()
        compose.onNodeWithText("25%").assertExists()
        compose.onNodeWithText("Apply").performClick()
        assertEquals(previous.copy(balance = .25f), saved)
    }

    @Test fun resetAllowsCameraToDisableEverything() {
        open(Look(retouch = .4f, filter = PhotoFilter.NOIR, balance = .3f))
        compose.onNodeWithText("Reset").performClick()
        compose.onNodeWithText("Apply").assertIsEnabled().performClick()
        assertEquals(Look(strength = 0f), saved)
    }

    @Test fun saveCopyRequiresAnEditAndRetouchCanBeTurnedOff() {
        open(Look(strength = 0f), editing = true)
        with(compose) {
            onNodeWithText("Save copy").assertIsNotEnabled()
            onNodeWithText("Retouch").performClick()
            strength("Face retouch", .4f)
            onNodeWithText("Save copy").assertIsEnabled()
            onNodeWithText("Turn off retouch").performScrollTo().performClick()
            onNodeWithText("Save copy").assertIsNotEnabled()
            onNodeWithText("Filters").performClick()
            onNodeWithText("Noir").performScrollTo().performClick()
            onNodeWithText("Save copy").performClick()
            assertEquals(Look(strength = 0f, filter = PhotoFilter.NOIR), saved)
        }
    }

    // Optional fixtures stay outside the application and repository.
    private val previewDir get() = System.getenv("LUMA_PREVIEW_DIR")?.let(::File)

    private fun previewFrame() = previewDir?.resolve("finderview.jpg")?.takeIf { it.isFile }?.readBytes()?.let {
        BitmapFactory.decodeByteArray(it, 0, it.size)
    } ?: Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff5989bc.toInt()) }

    private fun screenshot(name: String) {
        val directory = previewDir ?: return
        val image = compose.runOnIdle {
            val root = WindowInspector.getGlobalWindowViews().last { it !== compose.activity.window.decorView }
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        }
        directory.resolve(name).outputStream().use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun previewAndSaveAutoBalance() {
        open(Look(strength = 0f), editing = true, source = previewFrame())
        with(compose) {
            onNodeWithText("Retouch").performClick()
            strength("Auto balance", .6f)
            waitUntil(10_000) {
                onAllNodesWithContentDescription("Combined preview").fetchSemanticsNodes().isNotEmpty() &&
                    onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().isEmpty()
            }
            onNodeWithText("60%").assertIsDisplayed()
            onNodeWithText("Auto balance").assertIsDisplayed()
            screenshot("balance.png")
            onNodeWithText("Save copy").performClick()
            assertEquals(Look(strength = 0f, balance = .6f), saved)
        }
    }

    @Test fun previewAndSaveAManualFilter() {
        open(Look(strength = 0f), editing = true, source = previewFrame())
        with(compose) {
            onNodeWithText("Filters").performClick()
            onNodeWithText("Warm").performScrollTo().performClick()
            onNodeWithText("Warm").assertIsSelected()
            onNodeWithText("Filter intensity").assertExists()
            waitUntil(10_000) { onAllNodesWithContentDescription("Combined preview").fetchSemanticsNodes().isNotEmpty() }
            if (previewDir != null) {
                waitUntil(10_000) { onAllNodesWithText("S").fetchSemanticsNodes().isEmpty() }
                screenshot("editor.png")
            }
            onNodeWithText("Save copy").performClick()
            assertEquals(Look(strength = 0f, filter = PhotoFilter.WARM), saved)
        }
    }

    @Test @Config(qualifiers = "w568dp-h320dp-land-xhdpi")
    fun landscapeKeepsPreviewAndSaveBesideScrollableControls() {
        open(Look(strength = 0f), editing = true, source = previewFrame())
        with(compose) {
            onNodeWithText("Filters").performClick()
            onNodeWithText("Warm").performScrollTo().performClick()
            strength("Filter intensity", .8f)
            waitUntil(10_000) {
                onAllNodesWithContentDescription("Combined preview").fetchSemanticsNodes().isNotEmpty() &&
                    onAllNodes(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).fetchSemanticsNodes().isEmpty()
            }
            val preview = onNodeWithContentDescription("Combined preview").assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            val tabs = onNodeWithText("Styles").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("Preview should sit beside the controls", preview.right <= tabs.left)
            assertTrue("Preview should use most of the display height", preview.height > 320f)
            onNodeWithText("Save copy").assertIsDisplayed().assertIsEnabled()
            onNodeWithText("Reset").assertIsDisplayed()
            onNodeWithText("Cancel").assertIsDisplayed()
            if (previewDir != null) {
                waitUntil(10_000) { onAllNodesWithText("S").fetchSemanticsNodes().isEmpty() }
                screenshot("editor-landscape.png")
            }
            onNodeWithText("Original").performClick().assertIsOn()
            onNodeWithText("Retouch").performClick()
            strength("Auto balance", .4f)
            onNodeWithText("Original").assertIsOff()
            onNodeWithText("Save copy").performClick()
            assertEquals(Look(strength = 0f, filter = PhotoFilter.WARM, filterStrength = .8f, balance = .4f), saved)
        }
    }

    @Test fun compareOriginalAndCancelWithoutSaving() {
        open(Look(strength = 0f), editing = true,
            source = Bitmap.createBitmap(64, 80, Bitmap.Config.ARGB_8888))
        with(compose) {
            onNodeWithText("Original").assertIsOff().performClick()
            onNodeWithText("Original").assertIsOn()
            onNodeWithText("Retouch").performClick()
            onNodeWithText("Cancel").performClick()
            assertTrue(cancelled)
            assertNull(saved)
        }
    }
}
