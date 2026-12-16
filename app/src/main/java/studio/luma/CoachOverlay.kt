package studio.luma

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class CompositionCoach {
    private val frame = SteadyFrame()
    internal var steady by mutableStateOf(false)
        private set
    internal var tip by mutableStateOf<CoachTip?>(null)
        private set

    fun update(pixels: IntArray, scene: Scene, face: RectF?) {
        tip = frame.update(pixels, scene, face?.let { FaceBox(it.left, it.top, it.right, it.bottom) })
        steady = frame.steady
    }

    fun reset() {
        frame.reset()
        steady = false
        tip = null
    }
}

@Composable
fun CoachOverlay(coach: CompositionCoach, level: Float, modifier: Modifier = Modifier) {
    val advice = chooseCoachTip(coach.steady, coach.tip, level) ?: return
    Box(modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            if (advice.x != null && advice.y != null) {
                val target = Offset(size.width * advice.x, size.height * advice.y)
                drawCircle(panel, 10.dp.toPx(), target, style = Stroke(4.dp.toPx()))
                drawCircle(gold, 10.dp.toPx(), target, style = Stroke(2.dp.toPx()))
                drawCircle(gold, 2.dp.toPx(), target)
            } else if (coach.tip == null) {
                val arm = Offset(30.dp.toPx(), 0f)
                drawLine(panel, center - arm, center + arm, 4.dp.toPx())
                drawLine(Color.White, center - arm, center + arm, 1.dp.toPx())
                rotate(-level) { drawLine(gold, center - arm, center + arm, 2.dp.toPx()) }
            }
        }
        Text(advice.text, Modifier.align(Alignment.TopCenter)
            .padding(start = 12.dp, end = 12.dp, top = 54.dp)
            .background(panel, RoundedCornerShape(15.dp)).padding(horizontal = 12.dp, vertical = 5.dp),
            color = Color.White, fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
    }
}
