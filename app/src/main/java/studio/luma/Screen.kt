package studio.luma

import android.graphics.Bitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.core.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlin.math.*
import java.util.Locale

@Composable
fun Chip(label: String, on: Boolean = false, action: () -> Unit) {
    Box(Modifier.heightIn(min=48.dp).clip(CircleShape).background(if(on) gold else panel)
        .clickable(onClick=action).padding(horizontal=12.dp,vertical=7.dp),contentAlignment=Alignment.Center) {
        Text(label,color=if(on) Color.Black else Color.White,fontWeight=FontWeight.SemiBold,fontSize=12.sp)
    }
}

@Composable private fun Adjust(label:String,value:Float,range:ClosedFloatingPointRange<Float> = 0f..1f,
                               change:(Float)->Unit) {
    if(range.endInclusive<=range.start) return
    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp).background(panel,CircleShape).padding(horizontal=16.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Text(label,color=gold,fontSize=13.sp,modifier=Modifier.padding(end=10.dp))
        CameraSlider(value,change,Modifier.weight(1f).semantics { contentDescription=label },range)
    }
}

@Composable private fun Manual(l:Lens) {
    val sensitivity=l.isoRange
    val speed=l.speedRange
    var selected by remember(l.camera) { mutableStateOf("") }
    if(selected=="ISO" || selected=="Time") {
        if(sensitivity!=null && speed!=null) {
            val isIso=selected=="ISO"
            val lo=if(isIso) sensitivity.lower.toFloat() else speed.lower.toFloat()
            val hi=if(isIso) sensitivity.upper.toFloat() else speed.upper.toFloat()
            val label=when {
                l.iso==0 -> "Auto"
                isIso -> "ISO ${l.iso}"
                l.shutter>=1000000000 -> "%.1fs".format(l.shutter/1e9)
                else -> "1/${(1e9/l.shutter).roundToInt()}s"
            }
            val current=if(isIso) l.iso.toFloat() else l.shutter.toFloat()
            Adjust(label,ln(max(lo,current)),ln(lo)..ln(hi)) {
                if (l.busy) return@Adjust
                l.iso=sensitivity.clamp(if(isIso) exp(it).roundToInt() else l.iso.takeIf { it>0 } ?: 100)
                l.shutter=speed.clamp(if(!isIso) exp(it).roundToLong() else l.shutter.takeIf { it>0 } ?: 10000000L)
                l.applyPro()
            }
        }
    }
    if(selected=="Focus") Adjust(if(l.distance<0) "AF" else "%.1f D".format(l.distance),
        max(0f,l.distance),0f..l.near) { if(!l.busy) {l.distance=it; l.applyPro()} }
    if(selected=="WB") Row(Modifier.horizontalScroll(rememberScrollState())) {
        l.whites.forEach { w -> Chip(wbNames.getValue(w),l.wb==w) { if(!l.busy) {l.wb=w;l.applyPro()} } }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top=4.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
        val options=buildList {
            if (sensitivity!=null && speed!=null) { add("ISO"); add("Time") }
            if(l.near>0) add("Focus")
            if(l.whites.size>1) add("WB")
        }
        if(options.isEmpty()) Text("Manual controls unavailable on this lens",fontSize=12.sp)
        else {
            options.forEach { name -> Chip(name,selected==name) { selected=if(selected==name) "" else name } }
            Chip("Reset") { if(!l.busy) { selected=""; l.iso=0; l.shutter=0; l.wb=1; l.distance=-1f; l.applyPro() } }
        }
    }
}

@Composable private fun Guides(l:Lens, grid:Boolean, horizon:Boolean, histogram:Boolean, level:Float) {
    Canvas(Modifier.fillMaxSize()) {
        val w=size.width
        val h=size.height
        if(grid) for(i in 1..2) {
            drawLine(Color.White.copy(.36f),Offset(w*i/3,0f),Offset(w*i/3,h),.65.dp.toPx())
            drawLine(Color.White.copy(.36f),Offset(0f,h*i/3),Offset(w,h*i/3),.65.dp.toPx())
        }
        if(horizon) {
            drawLine(Color.White,Offset(w*.28f,h/2),Offset(w*.72f,h/2),.65.dp.toPx())
            rotate(-level) { drawLine(if(abs(level)<2) gold else Color.White,Offset(w*.39f,h/2),Offset(w*.61f,h/2),3.dp.toPx()) }
        }
        l.face?.let { drawRoundRect(gold.copy(.82f),Offset(it.left*w,it.top*h),Size(it.width()*w,it.height()*h),
            CornerRadius(16f),style=Stroke(1.5.dp.toPx())) }
        if(histogram) l.scene?.bins?.let { bins ->
            val bw=w*.26f/bins.size
            val base=h*.68f
            val peak=bins.max().coerceAtLeast(1)
            drawRect(panel,Offset(w*.03f,base-h*.1f),Size(w*.26f,h*.1f))
            bins.forEachIndexed { index,n ->
                val x=w*.03f+bw*(index+.5f)
                drawLine(Color.White,Offset(x,base),Offset(x,base-h*.1f*n/peak),bw)
            }
        }
    }
}


private enum class Overlay { SETTINGS, REVIEW, LOOKS }

@Composable
fun CameraScreen(
    l: Lens, level: Float, active: Boolean, shoot: () -> Unit,
    viewfinder: @Composable () -> Unit = { AndroidView({ l.view }, Modifier.fillMaxSize()) }
) {
    val guides = rememberGuidePrefs()
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    var blurOpen by remember(l.mode) { mutableStateOf(false) }
    var timer by remember { mutableIntStateOf(0) }
    var left by remember { mutableIntStateOf(0) }
    var countdown by remember { mutableStateOf(false) }
    val cam = l.camera
    val video = l.mode == Mode.VIDEO
    val available = active && !l.busy && !l.video.stopping && !countdown && overlay == null
    val ready = available && cam != null
    val failure = l.error
    // Even when one stream cannot start, another mode or lens may work.
    val canSelect = available && !l.video.active && (cam != null || failure == CameraFailure.STREAM)
    val haptics = LocalHapticFeedback.current
    val take by rememberUpdatedState(shoot)
    val trigger: () -> Unit = {
        when {
            countdown -> countdown = false
            ready && !l.busy && !l.video.stopping -> {
                if (!video) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                if (video || timer == 0) take() else countdown = true
            }
        }
    }
    val currentTrigger by rememberUpdatedState(trigger)
    DisposableEffect(l, active, overlay, cam) {
        if (active && overlay == null && cam != null) l.activity.volumeShutter = { currentTrigger() }
        onDispose { l.activity.volumeShutter = null }
    }
    SideEffect { l.analysisPaused = !active || overlay != null }
    BackHandler(enabled=countdown || blurOpen || l.video.active) {
        when {
            l.video.active -> l.video.stop()
            countdown -> countdown = false
            else -> blurOpen = false
        }
    }
    LaunchedEffect(countdown, cam, active) {
        if (!countdown || cam == null || !active) {
            countdown = false
            left = 0
            return@LaunchedEffect
        }
        for (second in timer downTo 1) {
            left = second
            delay(1000)
        }
        left = 0
        countdown = false
        if (l.camera === cam && !l.busy) take()
    }
    fun select(mode: Mode) {
        if (!canSelect || l.busy || l.video.active || mode == l.mode) return
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        l.bind(mode)
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        val wide = maxWidth > maxHeight
        val ratio = if (video) 16f / 9f else 4f / 3f
        val aspect = if (wide) ratio else 1f / ratio
        val surplus = maxHeight - maxWidth / aspect - if (video) 110.dp else 216.dp
        val edge = if (wide) 0.dp else (surplus / 3f).coerceIn(0.dp,36.dp)
        val compact = if (wide) maxHeight < 330.dp || maxWidth < 660.dp else surplus < (-16).dp
        val tools: @Composable () -> Unit = {
            CameraBar(l,ready,countdown,timer, {
                timer = when(timer) { 0 -> 3; 3 -> 10; else -> 0 }
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }, { overlay=Overlay.LOOKS }, { if(!countdown) overlay=Overlay.SETTINGS },
                { blurOpen=!blurOpen },blurOpen,vertical=wide)
        }
        val capture: @Composable () -> Unit = {
            CaptureRow(l,ready,canSelect,countdown,compact,wide,{ overlay=Overlay.REVIEW },trigger) {
                if (!l.video.active && !l.busy) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    l.front=!l.front
                    l.bind()
                }
            }
        }
        Column(Modifier.fillMaxSize().then(if (overlay != null) Modifier.clearAndSetSemantics { } else Modifier),
            horizontalAlignment=Alignment.CenterHorizontally) {
            Spacer(Modifier.height(edge))
            if (!wide && !video) tools()
            // Keep the same AndroidView attached throughout rotation, including during a take.
            Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (wide && !video) tools()
                Box(Modifier.fillMaxHeight().weight(1f),contentAlignment=Alignment.Center) {
                    Box(Modifier.aspectRatio(aspect).clipToBounds().background(Color(0xff0d0d0e))) {
                        viewfinder()
                        if (cam != null) {
                            FinderOverlay(l, guides, level, ready, blurOpen, left, wide, ::select)
                        } else if(failure == null) {
                            CircularProgressIndicator(Modifier.align(Alignment.Center), color=Color.White, strokeWidth=2.dp)
                        } else {
                            Column(Modifier.align(Alignment.Center),horizontalAlignment=Alignment.CenterHorizontally) {
                                Text(failure.message)
                                if (failure == CameraFailure.STREAM)
                                    Text(if (l.flipAvailable) "Try another mode or lens" else "Try another mode",
                                        color=Color.LightGray, fontSize=14.sp)
                                TextButton(onClick=l::open, enabled=available) { Text("Try again",color=gold) }
                            }
                        }
                    }
                    if (video) {
                        Box(Modifier.align(Alignment.TopCenter)) {
                            VideoBar(l,ready) { if (!l.video.active) overlay=Overlay.SETTINGS }
                        }
                        if (!wide && !l.video.active) {
                            Box(Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(.35f))) {
                                ModeStrip(l.mode,canSelect,::select)
                            }
                        }
                    }
                }
                if (wide) {
                    if (!l.video.active) ModeRail(l.mode,canSelect,::select)
                    capture()
                }
            }
            if (!wide) {
                if (!video) ModeStrip(l.mode,canSelect,::select)
                capture()
                Spacer(Modifier.height(if(compact) 4.dp else edge + 10.dp))
            }
        }
        when (overlay) {
            Overlay.SETTINGS -> CameraSettings(l,guides) { overlay=null }
            Overlay.REVIEW -> l.shot?.let { shot ->
                Review(shot, onEdited = { l.shot = it }) { overlay=null }
            }
            Overlay.LOOKS -> {
                val snapshot = remember {
                    runCatching {
                        l.view.bitmap?.let { frame ->
                            val scale = 480f / max(frame.width, frame.height)
                            Bitmap.createScaledBitmap(frame, (frame.width * scale).roundToInt().coerceAtLeast(1),
                                (frame.height * scale).roundToInt().coerceAtLeast(1),true).also {
                                if (it !== frame) frame.recycle()
                            }
                        }
                    }.getOrNull()
                }
                LookPicker(if (l.enhance) l.look else Look(strength = 0f), snapshot,
                    soft = if (l.softLight) SoftPreview(l.denoiseEnabled, l.enhance) else null,
                    close = { overlay=null }) { choice ->
                    l.chooseLook(choice)
                    overlay=null
                }
            }
            null -> Unit
        }
    }
}

@Composable
private fun BoxScope.FinderOverlay(
    l: Lens, guides: GuidePrefs, level: Float, ready: Boolean, blurOpen: Boolean,
    left: Int, wide: Boolean, select: (Mode) -> Unit
) {
    val cam = l.camera ?: return
    val exposure = cam.cameraInfo.exposureState
    val supportsEv = l.iso == 0 && exposure.isExposureCompensationSupported
    val limits = exposure.exposureCompensationRange
    val latestMode by rememberUpdatedState(select)
    val haptics = LocalHapticFeedback.current
    val lock = l.focusLock
    var tap by remember(cam, l.mode, l.distance) { mutableStateOf<Offset?>(null) }
    LaunchedEffect(l.zoom, l.displayRotation, wide) { tap = null }
    var tick by remember(cam) { mutableIntStateOf(0) }
    var dragging by remember(cam) { mutableStateOf(false) }
    LaunchedEffect(tick, ready, dragging) {
        if (dragging) return@LaunchedEffect
        if (ready) delay(3200)
        tap = null
    }
    fun tapAt(point: Offset) {
        if (l.focusLock != null) {
            l.unlockFocus()
        } else if (l.distance < 0f) {
            tap = point
            tick++
            l.focus(point.x,point.y)
        }
    }
    fun lockAt(point: Offset) {
        if (l.focusLock != null) return
        tap = null
        // Avoid introducing a vibration into the recording.
        if (l.canLockFocus && !l.video.active) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        l.lockFocus(point.x,point.y)
    }
    val action = when (lock?.locked) {
        true -> "Unlock focus"
        false -> "Cancel focus lock"
        null -> "Focus at center"
    }
    Box(Modifier.fillMaxSize().semantics {
        contentDescription = "Viewfinder"
        val focusState = when (lock?.locked) {
            true -> "Focus locked"
            false -> "Focusing"
            null -> null
        }
        if (focusState != null) stateDescription = focusState
        if (ready && supportsEv) {
            val ev = "%+.1f EV".format(l.ev * exposure.exposureCompensationStep.toFloat())
            stateDescription = if (focusState == null) ev else "$focusState, $ev"
            progressBarRangeInfo = ProgressBarRangeInfo(l.ev.toFloat(),limits.lower.toFloat()..limits.upper.toFloat(),
                (limits.upper - limits.lower - 1).coerceAtLeast(0))
            setProgress { l.adjustExposure(it.roundToInt()); true }
        }
        if (ready && (lock != null || l.distance < 0f)) onClick(action) {
            tapAt(Offset(l.view.width / 2f,l.view.height / 2f))
            true
        }
        if (ready && lock == null && l.canLockFocus) onLongClick("Lock focus at center") {
            lockAt(Offset(l.view.width / 2f,l.view.height / 2f))
            true
        }
    }.pointerInput(cam,ready,supportsEv,l.mode,l.distance,l.displayRotation,wide) {
        if (!ready) return@pointerInput
        var initial = 0
        finderGestures(
            onTap = ::tapAt,
            onHold = ::lockAt,
            onZoom = { factor ->
                tap = null
                if (factor != 1f) l.setMagnification(l.zoom * factor)
            },
            onSwipe = { direction -> l.mode.adjacent(direction)?.let { latestMode(it) } },
            onExposure = { point, fraction ->
                if (supportsEv) {
                    if (!dragging) initial = l.ev
                    dragging = true
                    if (tap == null && l.focusLock == null) tap = point
                    l.adjustExposure(initial + (fraction * (limits.upper - limits.lower)).roundToInt())
                    tick++
                }
            },
            onEnd = { dragging = false }
        )
    })
    val video = l.mode == Mode.VIDEO
    Guides(l,guides.grid,guides.horizon,guides.histogram && !video,level)
    val evLabel = if (supportsEv && (l.ev != 0 || dragging)) "%+.1f EV".format(l.ev*exposure.exposureCompensationStep.toFloat()) else ""
    val status = if (video) {
        if (evLabel.isNotEmpty() || l.video.active) evLabel else
            listOfNotNull(l.video.label.takeIf { it.isNotBlank() }, "Steady".takeIf { l.video.stabilized })
                .joinToString("  ·  ")
    } else {
        val plan = l.previewPlan
        if (plan[Skill.COACH] && !plan.input.scene.motion && ready && tap == null && lock == null)
            CoachOverlay(l.coach, if (guides.horizon) 0f else level)
        val hint = when {
            lock != null || plan.input.scene.motion -> ""
            plan[Skill.EXPOSURE] && ready && tap == null && !dragging -> plan.reason(Skill.EXPOSURE)
            plan.frames > 1 || plan[Skill.DEVICE] -> ""
            else -> l.scene?.hint(l.mode).orEmpty()
        }
        l.captureStatus.ifEmpty {
            listOf(plan.effect,evLabel.ifEmpty { hint }).filter(String::isNotEmpty).joinToString("  ·  ")
        }
    }
    val point = lock?.position(l.displayRotation) ?: tap
    if (point != null) {
        FocusReticle(point, if (supportsEv) l.ev.toFloat() / max(1,max(limits.upper, -limits.lower)) else null,
            locked = lock?.locked == true, normalized = lock != null)
    }
    if (left == 0 && (status.isNotEmpty() || lock != null)) {
        val top = when {
            lock != null && video -> 52.dp
            lock != null -> 1.dp
            video -> 58.dp
            else -> 12.dp
        }
        val badges: @Composable () -> Unit = {
            if (lock != null) FocusBadge(lock.locked, ready, compact=wide && status.isNotEmpty(), release=l::unlockFocus)
            if (status.isNotEmpty()) {
                val reset = evLabel.isNotEmpty() && l.ev != 0 && ready && !dragging
                val target = if (reset) Modifier.clip(CircleShape).clickable(
                    role=Role.Button, onClickLabel="Reset exposure") { l.adjustExposure(0) }
                    .sizeIn(minHeight=48.dp, minWidth=48.dp) else Modifier
                Box(target, contentAlignment=Alignment.Center) {
                    Text(if (reset) "$status  ×" else status,
                        Modifier.background(panel, RoundedCornerShape(8.dp)).padding(horizontal=10.dp,vertical=5.dp),
                        color=gold,fontSize=12.sp,lineHeight=15.sp,fontWeight=FontWeight.SemiBold)
                }
            }
        }
        val placement = Modifier.align(Alignment.TopCenter).padding(top=top)
        if (wide) Row(placement, verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)) { badges() }
        else Column(placement, horizontalAlignment=Alignment.CenterHorizontally) { badges() }
    }
    if (left > 0) {
        Text(left.toString(), Modifier.align(Alignment.Center).semantics { liveRegion=LiveRegionMode.Polite },
            style=MaterialTheme.typography.displayLarge.copy(fontSize=92.sp, shadow=Shadow(Color.Black, blurRadius=18f)))
    }
    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
        .background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(.42f))))
        .padding(top=12.dp,bottom=if (video && !wide && !l.video.active) 60.dp else 10.dp),
        horizontalAlignment=Alignment.CenterHorizontally) {
        if (l.mode==Mode.PRO && ready) Manual(l)
        if (l.mode==Mode.PORTRAIT && !l.deviceProcessing && blurOpen && ready) {
            Adjust("Blur ${(100*l.blur).roundToInt()}%",l.blur) { l.blur=it }
        }
        ZoomRail(l,ready)
    }
}

private enum class Gesture { TAP, SWIPE, EXPOSURE, PINCH }

/** One owner for the preview. A hold, drag or pinch must never turn into a tap on lift. */
internal suspend fun PointerInputScope.finderGestures(
    onTap: (Offset) -> Unit, onHold: (Offset) -> Unit, onZoom: (Float) -> Unit,
    onSwipe: (Int) -> Unit, onExposure: (Offset,Float) -> Unit, onEnd: () -> Unit
) {
    awaitEachGesture {
        val down = awaitFirstDown()
        val deadline = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
        var gesture = Gesture.TAP
        var dx: Float
        try {
            do {
                val event = if (gesture == Gesture.TAP) {
                    // Do not restart the long-press clock on small finger movements.
                    val remaining = deadline - currentEvent.changes.first().uptimeMillis
                    withTimeoutOrNull(remaining) { awaitPointerEvent() } ?: run {
                        onHold(down.position)
                        return@awaitEachGesture
                    }
                } else awaitPointerEvent()
                if (event.changes.any { it.isConsumed }) return@awaitEachGesture
                val p = event.changes.first()
                val delta = p.position - down.position
                dx = delta.x
                if (event.changes.size > 1) {
                    gesture = Gesture.PINCH
                    onZoom(event.calculateZoom())
                } else if (gesture == Gesture.TAP) {
                    if (delta.getDistance() > viewConfiguration.touchSlop) {
                        gesture = if (abs(dx)>abs(delta.y)) Gesture.SWIPE else Gesture.EXPOSURE
                    } else if (p.uptimeMillis >= deadline) {
                        // Coalesced input can deliver the final UP before the timer is dispatched.
                        p.consume()
                        onHold(down.position)
                        return@awaitEachGesture
                    }
                }
                if (gesture == Gesture.EXPOSURE) onExposure(down.position,-delta.y / (size.height*.67f))
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            when (gesture) {
                Gesture.TAP -> onTap(down.position)
                Gesture.SWIPE -> if (abs(dx)>44.dp.toPx()) onSwipe(if (dx<0) 1 else -1)
                else -> Unit
            }
        } finally { onEnd() }
    }
}

@Composable
internal fun FocusBadge(locked: Boolean, enabled: Boolean, compact: Boolean = false, release: () -> Unit) {
    val color = if (locked) Color.Black else gold
    val action = if (locked) "Unlock focus" else "Cancel focus lock"
    Box(Modifier.heightIn(min=48.dp).semantics { liveRegion=LiveRegionMode.Polite }
        .clickable(enabled=enabled, onClickLabel=action, role=Role.Button, onClick=release),
        contentAlignment=Alignment.Center) {
        Row(Modifier.background(if (locked) gold else panel, RoundedCornerShape(7.dp))
            .padding(horizontal=10.dp, vertical=5.dp), verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(5.dp)) {
            if (locked) Icon(Icons.Default.Lock,null,Modifier.size(14.dp),tint=color)
            else CircularProgressIndicator(Modifier.size(12.dp),color=color,strokeWidth=1.5.dp)
            Text(if (locked) "AF LOCK" else "Focusing…", color=color, fontSize=12.sp,
                lineHeight=15.sp,fontWeight=FontWeight.Bold)
            if (enabled && !compact) Text(if (locked) "Tap to unlock" else "Tap to cancel",
                color=color.copy(alpha=.85f),fontSize=12.sp,lineHeight=15.sp)
        }
    }
}

@Composable
private fun FocusReticle(point: Offset, exposure: Float?, locked: Boolean, normalized: Boolean) {
    val entry = remember(point) { Animatable(1.24f) }
    LaunchedEffect(point,locked) { entry.animateTo(if (locked) .76f else 1f,tween(180)) }
    Canvas(Modifier.fillMaxSize()) {
        if (size.minDimension < 10f) return@Canvas
        val r = min(33.dp.toPx(), size.minDimension*.16f)*entry.value
        val anchor = if (normalized) Offset(point.x * size.width, point.y * size.height) else point
        val center = Offset(anchor.x.coerceIn(r+2,size.width-r-2),anchor.y.coerceIn(r+2,size.height-r-2))
        if (locked) drawRect(Color.Black.copy(.35f),center-Offset(r,r),Size(2*r,2*r),style=Stroke(2.5.dp.toPx()))
        drawRect(gold,center-Offset(r,r),Size(2*r,2*r),style=Stroke(1.dp.toPx()))
        if (exposure != null) {
            val side = if(center.x + r + 36.dp.toPx() > size.width) -1 else 1
            val sun = center + Offset(side*(r+17.dp.toPx()),-exposure*r*.9f)
            drawCircle(gold,5.dp.toPx(),sun)
            repeat(8) { rotate(45f*it,sun) {
                drawLine(gold, sun-Offset(0f,7.dp.toPx()),sun-Offset(0f,10.dp.toPx()),1.3.dp.toPx())
            } }
        }
    }
}

internal fun zoomStops(low: Float, high: Float): List<Float> {
    if (low >= high || low <= 0f) return emptyList()
    val stops = listOf(low,1f,2f,3f,5f,high).filter { it in low..high }.distinct().sorted()
    return stops.fold(emptyList<Float>()) { kept, v ->
        if (kept.isEmpty() || v-kept.last() > .09f) kept + v else kept
    }.take(5)
}

private fun ratioText(ratio: Float) =
    if(abs(ratio - ratio.roundToInt()) < .05f) ratio.roundToInt().toString() else "%.1f".format(Locale.ROOT, ratio)

@Composable
private fun ZoomRail(l: Lens, enabled: Boolean) {
    val state = l.camera?.cameraInfo?.zoomState?.value ?: return
    val stops = remember(state.minZoomRatio,state.maxZoomRatio) { zoomStops(state.minZoomRatio,state.maxZoomRatio) }
    if (stops.size < 2) return
    val closest = stops.minBy { abs(ln(l.zoom / it)) }
    Row(Modifier.background(Color.Black.copy(alpha=.38f), CircleShape).horizontalScroll(rememberScrollState())) {
        stops.forEach { zoom ->
            val selected = zoom == closest
            val label = if (selected) ratioText(l.zoom)+"×" else ratioText(zoom)
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(enabled=enabled) { l.setMagnification(zoom) }
                .semantics {
                    contentDescription = "Zoom ${ratioText(zoom)} times"
                    this.selected = selected
                    if (selected) stateDescription = label
                },contentAlignment=Alignment.Center) {
                Box(Modifier.size(if(selected) 41.dp else 33.dp)
                    .background(Color.Black.copy(if(selected) .72f else .35f),CircleShape),
                    contentAlignment=Alignment.Center) {
                    Text(label, color=if(selected) gold else Color.White, fontWeight=FontWeight.SemiBold,
                        fontSize=if (label.length>4) 11.sp else 13.sp, maxLines=1)
                }
            }
        }
    }
}
