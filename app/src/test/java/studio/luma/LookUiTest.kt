package studio.luma

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import java.io.File
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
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
            onNodeWithText("Off").assertExists()
            strength("Face retouch", .3f)
            onNodeWithText("Filters").performClick()
            onNodeWithText("Auto").performScrollTo().performClick()
            onNodeWithText("Auto").assertIsSelected()
            strength("Filter intensity", .8f)
            onNodeWithText("Styles").performClick()
            onNodeWithText("Film").assertIsSelected()
            onNodeWithText("Apply").performClick()
            assertEquals(Look(PhotoStyle.FILM, .5f, .3f, PhotoFilter.AUTO, .8f), saved)
        }
    }

    @Test fun resetAllowsCameraToDisableEverything() {
        open(Look(retouch = .4f, filter = PhotoFilter.NOIR))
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

    @Test fun previewAndSaveAManualFilter() {
        // The optional screenshot fixture stays outside the application and repository.
        val directory = System.getenv("LUMA_PREVIEW_DIR")?.let(::File)
        val frame = directory?.resolve("finderview.jpg")?.takeIf { it.isFile }?.readBytes()?.let {
            BitmapFactory.decodeByteArray(it, 0, it.size)
        } ?: Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff5989bc.toInt()) }
        open(Look(strength = 0f), editing = true, source = frame)
        with(compose) {
            onNodeWithText("Filters").performClick()
            onNodeWithText("Warm").performScrollTo().performClick()
            onNodeWithText("Warm").assertIsSelected()
            onNodeWithText("Filter intensity").assertExists()
            waitUntil(10_000) { onAllNodesWithContentDescription("Combined preview").fetchSemanticsNodes().isNotEmpty() }
            if (directory != null) {
                waitUntil(10_000) { onAllNodesWithText("S").fetchSemanticsNodes().isEmpty() }
                val screenshot = runOnIdle {
                    val root = WindowInspector.getGlobalWindowViews().last { it !== activity.window.decorView }
                    Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
                }
                directory.resolve("editor.png").outputStream().use {
                    check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            onNodeWithText("Save copy").performClick()
            assertEquals(Look(strength = 0f, filter = PhotoFilter.WARM), saved)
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
