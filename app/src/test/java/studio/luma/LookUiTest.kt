package studio.luma

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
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

    @Test fun chooseStyleAndStrengthWithoutPreview() {
        var saved: Look? = null
        with(compose) {
            runOnUiThread { activity.setContent { MaterialTheme { LookPicker(Look(),null,{}) { saved = it } } } }
            onNodeWithText("Natural").assertIsSelected()
            onNodeWithText("Film").performScrollTo().performClick()
            onNodeWithText("Film").assertIsSelected()
            onNode(hasProgressBarRangeInfo(androidx.compose.ui.semantics.ProgressBarRangeInfo(.75f,0f..1f)))
                .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(.5f) }
            onNodeWithText("Use Film").performScrollTo().performClick()
            assertEquals(Look(PhotoStyle.FILM,.5f),saved)
        }
    }
}
