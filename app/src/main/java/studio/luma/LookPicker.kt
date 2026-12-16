package studio.luma

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LookPicker(initial: Look, source: Bitmap?, close: () -> Unit, apply: (Look) -> Unit) {
    val context = LocalContext.current.applicationContext
    var selection by remember { mutableStateOf(initial.style) }
    var intensity by remember { mutableFloatStateOf(initial.strength) }
    var previews by remember { mutableStateOf<Map<PhotoStyle,ImageBitmap>>(emptyMap()) }
    // Use a single frozen frame so small changes between previews are due to grading alone.
    LaunchedEffect(source) {
        if (source == null) return@LaunchedEffect
        val w = source.width
        val h = source.height
        val pixels = IntArray(w*h)
        source.getPixels(pixels,0,w,0,0,w,h)
        for (style in PhotoStyle.entries) {
            val preview = withContext(Dispatchers.Default) {
                val renderer = StyleRenderer(style, pixels, 1f, Retouch.predict(context, source, style), w, h)
                val rendered = IntArray(pixels.size) { i -> renderer.render(pixels[i], i%w, i/w) }
                Bitmap.createBitmap(rendered, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
            previews = previews + (style to preview)
        }
    }
    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xff111113), contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 5.dp).size(38.dp, 5.dp)
                .background(Color(0xff56565b), RoundedCornerShape(3.dp)))
        }
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Photo styles", Modifier.weight(1f).semantics { heading() }, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = close) { Icon(Icons.Default.Close, "Cancel") }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
            Text("Applies to a saved copy. The original stays unchanged.",
                color = Color.LightGray, fontSize = 13.sp, lineHeight = 18.sp)
            Spacer(Modifier.height(14.dp))
            for (group in PhotoStyle.entries.chunked(3)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (style in group) {
                        val selected = selection == style
                        val shape = RoundedCornerShape(14.dp)
                        Column(Modifier.weight(1f).clip(shape).clickable { selection = style }
                            .semantics { this.selected = selected },
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.fillMaxWidth().aspectRatio(.82f).clip(shape).background(panel)
                                .border(if (selected) 2.dp else 0.dp, if (selected) gold else Color.Transparent, shape),
                                contentAlignment = Alignment.Center) {
                                if (source != null) {
                                    Image(source.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                    previews[style]?.let {
                                        Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = intensity)
                                    } ?: CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else Text(style.title.take(1), color = gold, fontSize = 26.sp)
                            }
                            Text(style.title, Modifier.padding(vertical = 7.dp), color = if (selected) gold else Color.White,
                                fontWeight = FontWeight.Medium, fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Text("Strength   ${(intensity*100).roundToInt()}%", color = gold, fontSize = 13.sp)
            CameraSlider(intensity, { intensity = it }, Modifier.semantics { contentDescription = "Style strength" })
            Button(onClick = { apply(Look(selection, intensity)) }, modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = gold, contentColor = Color.Black)) {
                Text(if (intensity == 0f) "Turn off style" else "Use ${selection.title}")
            }
        }
    }
}
