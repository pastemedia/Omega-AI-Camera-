package studio.luma

import android.content.ClipData
import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Size as AndroidSize
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import kotlin.math.*

@Composable
fun LastPhoto(shot: Shot?, enabled: Boolean, onClick: () -> Unit) {
    MediaThumbnail(shot?.result, false, enabled, onClick)
}

@Composable
internal fun MediaThumbnail(uri: Uri?, video: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    var thumbnail by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(uri) {
        if (uri != null) thumbnail = withContext(Dispatchers.IO) {
            runCatching { resolver.loadThumbnail(uri, AndroidSize(192,192), null).asImageBitmap() }.getOrNull()
        }
    }
    val frame = RoundedCornerShape(12.dp)
    Box(
        Modifier.size(50.dp).clip(frame).background(Color(0xff202022))
            .border(1.dp,Color.White.copy(alpha=.18f),frame)
            .clickable(enabled=enabled && uri!=null,role=Role.Button,onClick=onClick)
            .semantics {
                contentDescription = if (video) {
                    if (uri == null) "No videos yet" else "Play last video"
                } else if (uri == null) "No photos yet" else "Last photo"
            },
        contentAlignment = Alignment.Center
    ) {
        val photo = thumbnail
        if (photo != null) Image(photo,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        if (video) {
            Icon(Icons.Default.PlayArrow,null,
                Modifier.size(28.dp).background(Color.Black.copy(.5f),CircleShape),
                tint=if (uri == null) Color.Gray else Color.White)
        } else if (photo == null) GalleryOutline()
    }
}

@Composable private fun GalleryOutline() {
    Canvas(Modifier.size(26.dp)) {
        val u = size.width / 26f
        val ink = Color.White
        val stroke = Stroke(1.6f*u,cap=StrokeCap.Round,join=StrokeJoin.Round)
        drawRoundRect(ink, Offset(1.5f*u,3.5f*u), Size(23f*u,19f*u), CornerRadius(4f*u), stroke)
        drawCircle(ink,2.0f*u,Offset(8f*u,9.5f*u))
        drawPath(Path().apply {
            moveTo(2.5f*u,20f*u)
            lineTo(8f*u,15f*u)
            lineTo(11.5f*u,18f*u)
            lineTo(18f*u,11f*u)
            lineTo(24f*u,17f*u)
        },ink,style=stroke)
    }
}

private data class ReviewImage(val image: ImageBitmap?, val dimensions: String = "")

private fun decodeReview(resolver: ContentResolver, uri: Uri): ReviewImage {
    var dimensions = ""
    val bitmap = runCatching {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver,uri)) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            dimensions = "$w × $h"
            // Keep both previews available for instant comparison, with room for the live camera.
            val pixels = min(5_000_000L, Runtime.getRuntime().maxMemory()/48)
            val scale = minOf(1.0, 3000.0/max(w,h), sqrt(pixels.toDouble()/w/h))
            decoder.setTargetSize(max(1,(w*scale).roundToInt()),max(1,(h*scale).roundToInt()))
        }.asImageBitmap()
    }.recoverCatching {
        // Some phones can supply a RAW thumbnail even without a full DNG decoder.
        dimensions = "Preview"
        resolver.loadThumbnail(uri, AndroidSize(1280,1280), null).asImageBitmap()
    }.getOrNull()
    return ReviewImage(bitmap, dimensions)
}

private val IntSize.hasArea get() = width > 0 && height > 0

internal data class ReviewTransform(val zoom: Float = 1f, val pan: Offset = Offset.Zero) {
    // Keep the same subject at the centre after a resize, within the new pan limits.
    fun resized(previous: IntSize, view: IntSize, photo: IntSize): ReviewTransform {
        if (zoom == 1f || previous == view || !previous.hasArea || !view.hasArea || !photo.hasArea) return this
        fun fit(size: IntSize) = min(size.width.toFloat()/photo.width, size.height.toFloat()/photo.height)
        val scaled = copy(pan = pan * (fit(view) / fit(previous)))
        return scaled.move(view, photo, Offset.Zero, Offset.Zero, 1f)
    }

    fun move(view: IntSize, photo: IntSize, focus: Offset, drag: Offset, factor: Float): ReviewTransform {
        if (!view.hasArea || !photo.hasArea ||
            !factor.isFinite() || !focus.isFinite || !drag.isFinite) return this
        val next = (zoom*factor).coerceIn(1f,6f)
        if (next == 1f) return ReviewTransform()
        val fit = min(view.width.toFloat()/photo.width, view.height.toFloat()/photo.height)
        val dx = max(0f, (photo.width*fit*next - view.width)/2f)
        val dy = max(0f, (photo.height*fit*next - view.height)/2f)
        val anchor = focus - Offset(view.width*.5f,view.height*.5f)
        val shifted = anchor + (pan-anchor)*(next/zoom) + drag
        return ReviewTransform(next,Offset(shifted.x.coerceIn(-dx,dx),shifted.y.coerceIn(-dy,dy)))
    }
}

private data class EditRequest(val source: Uri, val preview: ImageBitmap)

internal fun editorSample(image: ImageBitmap): Bitmap {
    val bitmap = image.asAndroidBitmap()
    val ratio = min(1f, 440f / max(bitmap.width, bitmap.height))
    val scaled = Bitmap.createScaledBitmap(bitmap, max(1, (bitmap.width * ratio).roundToInt()),
        max(1, (bitmap.height * ratio).roundToInt()), true)
    // A platform thumbnail can still be hardware-backed. The picker reads pixels on the CPU.
    return if (scaled.config == Bitmap.Config.ARGB_8888) scaled
        else checkNotNull(scaled.copy(Bitmap.Config.ARGB_8888, false))
}

@Composable
fun Review(shot: Shot, onEdited: (Shot) -> Unit = {}, close: () -> Unit) {
    var displayed by remember(shot) { mutableStateOf(shot) }
    key(displayed) {
        ReviewContent(displayed, { edited ->
            displayed = edited
            onEdited(edited)
        }, close)
    }
}

@Composable
private fun ReviewContent(shot: Shot, onEdited: (Shot) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    var original by remember(shot) { mutableStateOf(false) }
    var controls by remember(shot) { mutableStateOf(true) }
    var showNotes by remember(shot) { mutableStateOf(false) }
    var editor by remember { mutableStateOf<EditRequest?>(null) }
    var saving by remember { mutableStateOf<Look?>(null) }
    var retry by remember(shot) { mutableIntStateOf(0) }
    val previews = remember(shot) { mutableStateMapOf<Uri,ReviewImage>() }
    val comparison = shot.result != shot.original
    val uri = if (original) shot.original else shot.result
    val extraRaw = shot.raw?.takeUnless { it == uri }
    val hasNotes = shot.decisions.isNotEmpty()
    val processedTitle = if (shot.raw != null && shot.label == "Enhanced") "Developed" else shot.label
    val title = when (uri) {
        shot.raw -> "RAW"
        shot.original -> "Original"
        else -> processedTitle
    }
    val current = previews[uri]
    val bitmap = current?.image
    LaunchedEffect(shot,retry) {
        for (target in listOf(uri,shot.result,shot.original).distinct()) {
            if (previews[target]?.image != null) continue
            previews.remove(target)
            previews[target] = withContext(Dispatchers.IO) { decodeReview(context.contentResolver,target) }
        }
    }

    fun share(target: Uri) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = if (target == shot.raw) "image/x-adobe-dng" else "image/jpeg"
            putExtra(Intent.EXTRA_STREAM,target)
            clipData = ClipData.newRawUri("Luma",target)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(Intent.createChooser(send,"Share photo")) }.onFailure {
            Toast.makeText(context,"Unable to share this photo",Toast.LENGTH_SHORT).show()
        }
    }
    BackHandler {
        when {
            saving != null -> Unit
            editor != null -> editor = null
            showNotes -> showNotes = false
            else -> close()
        }
    }
    var bounds by remember { mutableStateOf(IntSize.Zero) }
    var transform by remember(shot) { mutableStateOf(ReviewTransform()) }
    val wide = bounds.width > bounds.height && with(LocalDensity.current) { bounds.width.toDp() >= 420.dp }
    val scope = rememberCoroutineScope()
    var animation by remember { mutableStateOf<Job?>(null) }
    Box(
        Modifier.fillMaxSize().background(Color.Black).clipToBounds()
            .onSizeChanged { size ->
                if (size.hasArea && bounds != size) {
                    animation?.cancel()
                    // A second version can still be decoding when the display rotates.
                    val reference = bitmap ?: previews.values.firstNotNullOfOrNull { it.image }
                    if (reference != null)
                        transform = transform.resized(bounds, size, IntSize(reference.width, reference.height))
                    bounds = size
                }
            }
            .then(if (showNotes || editor != null) Modifier.clearAndSetSemantics {} else Modifier)
            .semantics { paneTitle = "Photo review" }
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
        contentAlignment=Alignment.Center
    ) {
        if (bitmap != null) {
            val photoSize = IntSize(bitmap.width,bitmap.height)
            val centre = Offset(bounds.width*.5f,bounds.height*.5f)
            // Preserve the crop while comparing. Clamp again if the variants differ in aspect.
            val position = transform.move(bounds,photoSize,centre,Offset.Zero,1f)
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(bounds,photoSize) {
                        detectTapGestures(
                            onTap = { controls = !controls },
                            onDoubleTap = { focus ->
                                animation?.cancel()
                                val start = transform
                                val end = if (start.zoom > 1f) ReviewTransform()
                                    else start.move(bounds,photoSize,focus,Offset.Zero,2.5f)
                                animation = scope.launch {
                                    animate(0f,1f,animationSpec=tween(210)) { t,_ ->
                                        transform = ReviewTransform(start.zoom + (end.zoom-start.zoom)*t,
                                            start.pan + (end.pan-start.pan)*t)
                                    }
                                }
                            }
                        )
                    }.pointerInput(bounds,photoSize) {
                        detectTransformGestures { focus, drag, factor, _ ->
                            animation?.cancel()
                            transform = transform.move(bounds,photoSize,focus,drag,factor)
                        }
                    }
            ) {
                Image(bitmap,"$title photo",Modifier.fillMaxSize().graphicsLayer {
                    scaleX = position.zoom
                    scaleY = position.zoom
                    translationX = position.pan.x
                    translationY = position.pan.y
                },contentScale=ContentScale.Fit)
            }
        } else if (current == null) {
            CircularProgressIndicator(Modifier.size(28.dp),color=gold,strokeWidth=2.dp)
        } else {
            Column(horizontalAlignment=Alignment.CenterHorizontally) {
                GalleryOutline()
                Text("Preview unavailable",Modifier.padding(top=14.dp),color=Color.White)
                TextButton({retry++}) { Text("Try again",color=gold) }
            }
        }
        AnimatedVisibility(visible=controls || bitmap == null,modifier=Modifier.align(Alignment.TopCenter),
            enter=fadeIn(tween(150)),exit=fadeOut(tween(150))) {
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black,Color.Transparent)))
                    .padding(horizontal = 14.dp).padding(top = if (wide) 2.dp else 8.dp,
                        bottom = if (wide) 12.dp else 28.dp),
                verticalAlignment=Alignment.CenterVertically
            ) {
                ReviewAction(false,"Back to camera",close)
                Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(title,color=Color.White,fontSize=17.sp,fontWeight=FontWeight.SemiBold,
                        maxLines=1,overflow=TextOverflow.Ellipsis)
                    val format = if (uri == shot.raw) "DNG" else "JPEG"
                    val details = current?.dimensions?.takeIf { bitmap != null && it.isNotBlank() }
                    Text(if (details != null) "$format  ·  $details" else format,
                        color=Color.White.copy(.76f),fontSize=12.sp,maxLines=1)
                }
                if (uri != shot.raw) {
                    TextButton(
                        enabled = bitmap != null && editor == null,
                        onClick = {
                            if (bitmap != null && editor == null) {
                                animation?.cancel()
                                editor = EditRequest(uri, bitmap)
                            }
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = gold,
                            disabledContentColor = Color.White.copy(.38f)),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Text("Edit", fontWeight = FontWeight.SemiBold)
                    }
                }
                ReviewAction(true,"Share photo") { share(uri) }
            }
        }
        AnimatedVisibility(visible=(controls || bitmap == null) && (comparison || extraRaw != null || hasNotes),
            modifier=Modifier.align(Alignment.BottomCenter),enter=fadeIn(tween(150)),exit=fadeOut(tween(150))) {
            val bar = Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black)))
                .padding(horizontal = 16.dp).padding(bottom = if (wide) 6.dp else 18.dp, top = if (wide) 14.dp else 36.dp)
            val tabs: @Composable (Modifier) -> Unit = { modifier ->
                if (comparison) {
                    Row(modifier.widthIn(max=300.dp).fillMaxWidth().clip(CircleShape)
                        .background(Color(0xe629292d)).padding(4.dp).selectableGroup()) {
                        for (isOriginal in listOf(true,false)) {
                            val selected = original == isOriginal
                            val label = if (isOriginal) "Original" else processedTitle
                            Box(Modifier.weight(1f).heightIn(min=44.dp).clip(CircleShape)
                                .background(if (selected) gold else Color.Transparent)
                                .selectable(selected, role=Role.Tab,onClick={ original=isOriginal }),
                                contentAlignment=Alignment.Center) {
                                Text(label,color=if (selected) Color.Black else Color.White,fontSize=14.sp,
                                    fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            val actions: @Composable RowScope.() -> Unit = {
                val button = if (wide) Modifier else Modifier.weight(1f, fill = false)
                if (hasNotes) {
                    if (wide && extraRaw != null) {
                        IconButton(onClick = { showNotes = true }) {
                            Icon(Icons.Default.Info, "Why this shot", tint = gold)
                        }
                    } else {
                        TextButton(onClick = { showNotes = true },
                            modifier = button.heightIn(min = 48.dp).semantics { contentDescription = "Why this shot" },
                            colors = ButtonDefaults.textButtonColors(contentColor = gold)) {
                            Icon(Icons.Default.Info, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Why this shot", textAlign = TextAlign.Center)
                        }
                    }
                }
                if (extraRaw != null) {
                    TextButton({ share(extraRaw) }, button) {
                        Text("Share DNG", color = gold, textAlign = TextAlign.Center)
                    }
                }
            }
            val spacing = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
            if (wide) {
                Row(bar, horizontalArrangement = spacing, verticalAlignment = Alignment.CenterVertically) {
                    tabs(Modifier.weight(1f, fill = false))
                    actions()
                }
            } else {
                Column(bar, horizontalAlignment = Alignment.CenterHorizontally) {
                    tabs(Modifier)
                    if (hasNotes || extraRaw != null) {
                        Row(Modifier.fillMaxWidth().padding(top = if (comparison) 6.dp else 0.dp),
                            horizontalArrangement = spacing, verticalAlignment = Alignment.CenterVertically,
                            content = actions)
                    }
                }
            }
        }
    }
    if (showNotes) DecisionSheet(shot.decisions) { showNotes = false }
    editor?.let { request ->
        val app = context.applicationContext
        val notifyEdited by rememberUpdatedState(onEdited)
        var sample by remember(request) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(request) {
            sample = withContext(Dispatchers.Default) {
                runCatching { editorSample(request.preview) }.getOrNull()
            }
            if (sample == null) {
                editor = null
                Toast.makeText(app, "Unable to prepare this photo for editing.", Toast.LENGTH_SHORT).show()
            }
        }
        val choice = saving
        when {
            choice != null -> {
                EditProgress("Saving a copy…", cancel = null)
                LaunchedEffect(request, choice) {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { saveEditedCopy(app, shot, request.source, choice) }
                    }
                    val updated = result.getOrNull()
                    Toast.makeText(app, updated?.message ?: "Unable to save the copy. Check available storage.",
                        Toast.LENGTH_LONG).show()
                    saving = null
                    editor = null
                    if (updated != null && updated.result != shot.result) notifyEdited(updated)
                }
            }
            sample == null -> EditProgress("Preparing photo…") { editor = null }
            else -> LookPicker(
                initial = Look(strength = 0f),
                source = sample,
                editing = true,
                close = { if (saving == null) editor = null }
            ) { look ->
                if (look.hasEdits && editor === request && saving == null) saving = look
            }
        }
    }
}

@Composable
private fun EditProgress(label: String, cancel: (() -> Unit)?) {
    Dialog(onDismissRequest = { cancel?.invoke() },
        properties = DialogProperties(dismissOnBackPress = cancel != null, dismissOnClickOutside = false)) {
        Surface(shape = RoundedCornerShape(22.dp), color = Color(0xff242426), contentColor = Color.White) {
            Row(Modifier.padding(22.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), color = gold, strokeWidth = 2.dp)
                Text(label, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DecisionSheet(notes: List<CaptureNote>, dismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xff111113),
        contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 5.dp).size(38.dp, 5.dp)
                .background(Color(0xff56565b), CircleShape))
        }
    ) {
        Column(Modifier.fillMaxWidth().safeDrawingPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Why this shot", Modifier.weight(1f).semantics { heading() },
                    fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = dismiss) { Icon(Icons.Default.Close, "Close shot details") }
            }
            Column(
                Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 20.dp)
            ) {
                Column(Modifier.fillMaxWidth().background(Color(0xff242426), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 4.dp)) {
                    notes.forEachIndexed { index, note ->
                        if (index > 0) HorizontalDivider(Modifier.padding(start = 42.dp), color = Color(0xff3c3c40))
                        Row(Modifier.fillMaxWidth().padding(vertical = 16.dp)
                            .semantics(mergeDescendants = true) {}) {
                            Box(
                                Modifier.sizeIn(minWidth = 30.dp, minHeight = 30.dp)
                                    .background(gold.copy(alpha = .12f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Text((index + 1).toString(), color = gold, fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(note.title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
                                Text(note.detail, Modifier.padding(top = 4.dp), color = Color(0xffc7c7cc),
                                    fontSize = 14.sp, lineHeight = 20.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun ReviewAction(share: Boolean, description: String, click: () -> Unit) {
    IconButton(onClick=click,modifier=Modifier.size(48.dp).background(Color(0xb32b2b2f),CircleShape)) {
        Canvas(Modifier.size(24.dp).semantics { contentDescription=description }) {
            val u = size.width / 24f
            val icon = Path().apply {
                if (share) {
                    moveTo(7.5f*u,9f*u); lineTo(4f*u,9f*u); lineTo(4f*u,19.5f*u)
                    quadraticTo(4f*u,22f*u,6.5f*u,22f*u)
                    lineTo(17.5f*u,22f*u); quadraticTo(20f*u,22f*u,20f*u,19.5f*u)
                    lineTo(20f*u,9f*u); lineTo(16.5f*u,9f*u)
                    moveTo(12f*u,15f*u); lineTo(12f*u,1.5f*u)
                    moveTo(7.5f*u,6f*u); lineTo(12f*u,1.5f*u); lineTo(16.5f*u,6f*u)
                } else {
                    moveTo(15.5f*u,3.5f*u); lineTo(7f*u,12f*u); lineTo(15.5f*u,20.5f*u)
                }
            }
            drawPath(icon,Color.White,style=Stroke(if (share) 1.8f*u else 2.3f*u,cap=StrokeCap.Round,join=StrokeJoin.Round))
        }
    }
}
