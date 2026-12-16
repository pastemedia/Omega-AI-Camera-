package studio.luma

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlin.math.*
import java.util.Locale

internal enum class CameraIcon { FLASH, TIMER, FILTERS, CONTROLS, FLIP, IRIS }

@Composable
internal fun Glyph(icon: CameraIcon, tint: Color = Color.White, on: Boolean = false, modifier: Modifier = Modifier.size(24.dp)) {
    Canvas(modifier) {
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            val pen = Stroke(1.6f, cap=StrokeCap.Round, join=StrokeJoin.Round)
            fun line(x: Float, y: Float, endX: Float, endY: Float, width: Float = 1.6f) =
                drawLine(tint, Offset(x,y), Offset(endX,endY), width, StrokeCap.Round)
            fun ring(x: Float, y: Float, r: Float) = drawCircle(tint,r,Offset(x,y),style=pen)
            when (icon) {
                CameraIcon.FLASH -> {
                    val bolt = Path().apply {
                        moveTo(13.9f,1.8f); lineTo(4.7f,13.4f); lineTo(11.1f,13.4f)
                        lineTo(9.8f,22.2f); lineTo(19.3f,10.6f); lineTo(12.6f,10.6f); close()
                    }
                    drawPath(bolt,tint,style=if(on) Fill else pen)
                    if (!on) {
                        drawLine(Color.Black, Offset(3f,3f), Offset(21f,21f), 4.6f)
                        line(3f,3f,21f,21f)
                    }
                }
                CameraIcon.TIMER -> {
                    ring(12f,13.5f,8.5f)
                    line(10f,1.8f,14f,1.8f); line(12f,2f,12f,5f)
                    line(18f,7.5f,20f,5.5f); line(12f,13.5f,15.6f,9f)
                    drawCircle(tint,1.3f,Offset(12f,13.5f))
                }
                CameraIcon.FILTERS -> {
                    ring(12f,8f,5.8f); ring(7.8f,15.5f,5.8f); ring(16.2f,15.5f,5.8f)
                }
                CameraIcon.CONTROLS -> {
                    for ((y,x) in listOf(5f to 15f,12f to 8f,19f to 15f)) {
                        line(2.5f,y,x-2.2f,y); line(x+2.2f,y,21.5f,y); ring(x,y,2.15f)
                    }
                }
                CameraIcon.FLIP -> {
                    for (angle in listOf(0f,180f)) rotate(angle,Offset(12f,12f)) {
                        val arrow = Path().apply {
                            moveTo(3f,10f); cubicTo(6.7f,2.1f,17.3f,2.1f,21f,10f)
                            lineTo(21f,5f); moveTo(21f,10f); lineTo(16f,10f)
                        }
                        drawPath(arrow,tint,style=pen)
                    }
                }
                CameraIcon.IRIS -> {
                    ring(12f,12f,10f)
                    repeat(6) { rotate(60f*it,Offset(12f,12f)) { line(12f,2f,19.2f,14.5f,1.3f) } }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CameraSlider(value: Float, change: (Float) -> Unit, modifier: Modifier = Modifier,
                          range: ClosedFloatingPointRange<Float> = 0f..1f) {
    val bounded = value.coerceIn(range)
    val fraction = (bounded - range.start) / (range.endInclusive - range.start)
    Slider(bounded, change, modifier.heightIn(min=48.dp), valueRange=range,
        thumb = {
            Box(Modifier.size(24.dp).shadow(3.dp,CircleShape).background(Color.White,CircleShape))
        },
        track = {
            Box(Modifier.fillMaxWidth().height(4.dp).background(Color.White.copy(.32f),CircleShape)) {
                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(gold,CircleShape))
            }
        })
}

@Composable
internal fun ActionIcon(label: String, enabled: Boolean, action: () -> Unit, content: @Composable () -> Unit) {
    IconButton(onClick = action, enabled = enabled,
        modifier = Modifier.size(48.dp).alpha(if (enabled) 1f else .43f)
            .semantics { contentDescription = label }) { content() }
}

@Composable
private fun ToolGroup(vertical: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    if (vertical) Column(modifier) { content() } else Row(modifier) { content() }
}

@Composable
internal fun CameraBar(
    lens: Lens, enabled: Boolean, counting: Boolean, timer: Int, onTimer: () -> Unit,
    onStyle: () -> Unit, onSettings: () -> Unit, onPortrait: () -> Unit, blurOpen: Boolean, vertical: Boolean
) {
    val flashAllowed = enabled && lens.camera?.cameraInfo?.hasFlashUnit() == true &&
        !lens.deviceProcessing && (lens.mode == Mode.AUTO || lens.mode == Mode.PORTRAIT)
    val bar = if (vertical) Modifier.width(64.dp).fillMaxHeight()
        .verticalScroll(rememberScrollState()).heightIn(min=248.dp).padding(vertical = 4.dp)
        else Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 10.dp)
    Box(bar, contentAlignment = Alignment.Center) {
        ToolGroup(vertical, Modifier.align(if (vertical) Alignment.TopCenter else Alignment.CenterStart)) {
            ActionIcon(if (lens.flash) "Flash on" else "Flash off",flashAllowed,{ lens.flash = !lens.flash }) {
                Glyph(CameraIcon.FLASH,if(lens.flash) gold else Color.White,lens.flash)
            }
            ActionIcon(if(timer == 0) "Self-timer off" else "Self-timer $timer seconds", enabled, onTimer) {
                if(timer == 0) Glyph(CameraIcon.TIMER)
                else Text("${timer}s",color=gold,fontWeight=FontWeight.SemiBold)
            }
        }
        if (lens.mode == Mode.PORTRAIT && !lens.deviceProcessing) {
            ActionIcon("Portrait blur", enabled, onPortrait) {
                Glyph(CameraIcon.IRIS,if (blurOpen) gold else Color.White)
            }
        } else {
            val size = if (vertical) with(LocalDensity.current) { 11.dp.toSp() } else 13.sp
            Text("LUMA", fontSize=size, letterSpacing=if (vertical) 2.sp else 3.sp,
                fontWeight=FontWeight.SemiBold, maxLines=1,
                color = Color.White, modifier=Modifier.widthIn(max=88.dp))
        }
        ToolGroup(vertical, Modifier.align(if (vertical) Alignment.BottomCenter else Alignment.CenterEnd)) {
            if (lens.mode != Mode.PRO) {
                val look = lens.look
                val selected = lens.enhance && (look.hasFilter || look.hasBalance || look.hasRetouch ||
                    (look.hasStyle && look.style != PhotoStyle.NATURAL))
                val label = buildList {
                    add("Styles, retouch and filters")
                    if (lens.enhance) {
                        if (look.hasStyle) add(look.style.title)
                        if (look.hasRetouch) add("Face retouch")
                        if (look.hasBalance) add("Auto balance")
                        if (look.hasFilter) add("${look.filter.title} filter")
                    }
                }.joinToString()
                ActionIcon(label, enabled, onStyle) {
                    Glyph(CameraIcon.FILTERS, if (selected) gold else Color.White)
                }
            }
            ActionIcon("Camera settings", !lens.busy && !counting, onSettings) { Glyph(CameraIcon.CONTROLS) }
        }
    }
}

internal val Mode.caption get() = title.uppercase(Locale.ROOT)

internal fun Mode.adjacent(direction: Int): Mode? = Mode.entries.getOrNull(ordinal + direction)

@Composable
internal fun ModeStrip(mode: Mode, enabled: Boolean, select: (Mode) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = ((maxWidth - 240.dp) / 10f / LocalDensity.current.fontScale).coerceIn(7.dp,13.dp)
        ModeLabels(mode,enabled,select,gap)
    }
}

/** Keep the labels upright and within reach of the shutter on a wide display. */
@Composable
internal fun ModeRail(mode: Mode, enabled: Boolean, select: (Mode) -> Unit) {
    val density = LocalDensity.current
    val width = (86.dp * density.fontScale).coerceIn(86.dp, 108.dp)
    val labelSize = with(density) { minOf(12f, (width * .15f).toSp().value).sp }
    Box(Modifier.width(width).fillMaxHeight(), contentAlignment = Alignment.Center) {
        Column(Modifier.verticalScroll(rememberScrollState()).semantics { isTraversalGroup = true }) {
            Mode.entries.forEach { next ->
                val selected = mode == next
                Box(Modifier.fillMaxWidth().height(48.dp)
                    .selectable(selected, enabled, role = Role.Tab) { if (!selected) select(next) },
                    contentAlignment = Alignment.Center) {
                    Text(next.caption, color = if (selected) gold else Color.White,
                        fontSize = labelSize, letterSpacing = .7.sp, maxLines = 1, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ModeLabels(mode: Mode, enabled: Boolean, select: (Mode) -> Unit, gap: Dp) {
    val position by animateFloatAsState(mode.ordinal.toFloat(), tween(205), label="Mode position")
    // Center the chosen label regardless of its length, locale or font scale.
    Layout(
        modifier = Modifier.fillMaxWidth().clipToBounds().pointerInput(mode,enabled) {
            if (!enabled) return@pointerInput
            var delta = 0f
            detectHorizontalDragGestures(onDragStart = { delta = 0f }, onDragEnd = {
                if (abs(delta) > 30.dp.toPx()) mode.adjacent(if (delta < 0) 1 else -1)?.let(select)
            }) { _, dx -> delta += dx }
        },
        content = {
            Mode.entries.forEach { next ->
                val current = mode == next
                Box(Modifier.selectable(current,enabled,role=Role.Tab) { if(!current) select(next) }
                    .sizeIn(minWidth=48.dp,minHeight=50.dp).padding(horizontal=gap),contentAlignment=Alignment.Center) {
                    Text(next.caption, color=if(current) gold else Color.White, fontSize=12.sp, letterSpacing=.7.sp,
                        maxLines=1, fontWeight=FontWeight.SemiBold)
                }
            }
        }
    ) { measurables, constraints ->
        val items = measurables.map { it.measure(constraints.copy(minWidth = 0)) }
        val height = items.maxOf { it.height }
        layout(constraints.maxWidth, height) {
            val centers = IntArray(items.size)
            var x = 0
            items.forEachIndexed { i,item -> centers[i] = x + item.width / 2; x += item.width }
            val lower = position.toInt().coerceIn(0,items.lastIndex)
            val upper = (lower + 1).coerceAtMost(items.lastIndex)
            val selected = centers[lower] + (centers[upper] - centers[lower]) * (position - lower)
            x = constraints.maxWidth / 2 - selected.roundToInt()
            for (item in items) {
                // At rest, avoid showing sliced letters at large system font scales.
                val inset = gap.roundToPx()
                val fits = x + inset >= 0 && x + item.width - inset <= constraints.maxWidth
                if (fits || position != mode.ordinal.toFloat() || item === items[mode.ordinal])
                    item.place(x, (height - item.height)/2)
                x += item.width
            }
        }
    }
}

@Composable
internal fun CaptureRow(
    lens: Lens, ready: Boolean, canSelect: Boolean, counting: Boolean, compact: Boolean, vertical: Boolean, onReview: () -> Unit,
    trigger: () -> Unit, flip: () -> Unit
) {
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val shrink by animateFloatAsState(if (pressed || lens.busy) .84f else 1f, tween(120), label="Shutter")
    val rotation by animateFloatAsState(if (lens.front) 180f else 0f, tween(310), label="Flip")
    val video = lens.mode == Mode.VIDEO
    val recording = video && lens.video.active
    val saving = video && lens.video.stopping
    val bar = if (vertical) Modifier.width(if (compact) 90.dp else 108.dp).fillMaxHeight()
        .padding(vertical = if (compact) 8.dp else 22.dp)
        else Modifier.fillMaxWidth().height(if (compact) 88.dp else 100.dp).padding(horizontal=27.dp)
    Box(bar, contentAlignment=Alignment.Center) {
        if (!recording) Box(Modifier.align(if (vertical) Alignment.BottomCenter else Alignment.CenterStart)) {
            if (video) {
                val clip = lens.video.latest
                MediaThumbnail(clip, true, !lens.busy) {
                    if (clip != null && !lens.video.active) lens.playClip(clip)
                }
            } else LastPhoto(lens.shot, !counting && !lens.busy, onReview)
        }
        Box(Modifier.size(80.dp).clip(CircleShape)
            .border(3.5.dp, if (counting) gold else Color.White, CircleShape)
            .clickable(interactionSource=press,indication=null,enabled=ready || counting,role=Role.Button,onClick=trigger)
            .semantics {
                contentDescription = when {
                    saving -> "Saving video"
                    recording -> "Stop recording"
                    video -> "Record video"
                    counting -> "Cancel timer"
                    lens.busy -> "Saving photo"
                    else -> "Take photo"
                }
            },
            contentAlignment=Alignment.Center) {
            when {
                counting -> Box(Modifier.size(29.dp).background(gold, androidx.compose.foundation.shape.RoundedCornerShape(7.dp)))
                saving || lens.busy -> CircularProgressIndicator(Modifier.size(56.dp), color=Color.White,strokeWidth=3.dp)
                video -> RecordButton(recording,ready,shrink)
                else -> Box(Modifier.size(66.dp).scale(shrink).background(if(ready) Color.White else Color.DarkGray,CircleShape))
            }
        }
        if (!recording) Box(Modifier.align(if (vertical) Alignment.TopCenter else Alignment.CenterEnd)
            .size(52.dp).background(Color(0xff282829),CircleShape),
            contentAlignment=Alignment.Center) {
            ActionIcon("Switch camera",canSelect && lens.flipAvailable,flip) {
                Glyph(CameraIcon.FLIP, modifier = Modifier.size(31.dp).rotate(rotation))
            }
        }
    }
}
