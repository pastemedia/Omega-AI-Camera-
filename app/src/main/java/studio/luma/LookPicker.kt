package studio.luma

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.*
import kotlin.math.roundToInt

@Composable
internal fun LookButton(lens: Lens, ready: Boolean) {
    var show by remember { mutableStateOf(false) }
    val active = lens.enhance && lens.look.strength > 0f
    TextButton(onClick = { show = true }, enabled = ready) {
        Canvas(Modifier.size(22.dp)) {
            val r = size.width * .26f
            drawCircle(Color(0xff8edac7),r,Offset(r, size.height-r))
            drawCircle(Color(0xffe58071),r,Offset(size.width-r, size.height-r))
            drawCircle(gold,r,Offset(center.x, r))
        }
        Spacer(Modifier.width(8.dp))
        Text(if (active) lens.look.style.title else "Styles", color = Color.White)
        Icon(Icons.Default.ArrowDropDown, "Photographic styles")
    }
    if (show) {
        val source = remember {
            runCatching {
                lens.view.bitmap?.let { snapshot ->
                    Bitmap.createScaledBitmap(snapshot, 192, 256, true).also {
                        if (it !== snapshot) snapshot.recycle()
                    }
                }
            }.getOrNull()
        }
        LookPicker(lens.look, source, { show = false }) { choice ->
            lens.chooseLook(choice)
            show = false
        }
    }
}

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
    Dialog(onDismissRequest = close) {
        Surface(shape = RoundedCornerShape(26.dp), color = Color(0xff18191d)) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Photo styles", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = close) { Icon(Icons.Default.Close, "Cancel") }
                }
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
                Slider(value = intensity, onValueChange = { intensity = it })
                Button(onClick = { apply(Look(selection, intensity)) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (intensity == 0f) "Turn off style" else "Use ${selection.title}")
                }
            }
        }
    }
}
