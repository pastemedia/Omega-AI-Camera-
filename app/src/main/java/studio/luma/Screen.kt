package studio.luma

import android.content.Intent
import android.net.Uri
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import kotlin.math.*
import java.util.Locale

@Composable
fun Chip(label: String, on: Boolean = false, action: () -> Unit) {
    Box(Modifier.heightIn(min=40.dp).clip(CircleShape).background(if(on) gold else panel)
        .clickable(onClick=action).padding(horizontal=12.dp,vertical=7.dp),contentAlignment=Alignment.Center) {
        Text(label,color=if(on) Color.Black else Color.White,fontWeight=FontWeight.SemiBold,fontSize=12.sp)
    }
}

@Composable
fun CameraScreen(l: Lens, level: Float, shoot: () -> Unit) {
    var grid by remember { mutableStateOf(false) }
    var horizon by remember { mutableStateOf(false) }
    var histogram by remember { mutableStateOf(false) }
    var tools by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf(false) }
    var tap by remember { mutableStateOf<Offset?>(null) }
    val cam = l.camera
    val ready = cam != null && !l.busy
    LaunchedEffect(tap) { delay(3500); tap = null }
    LaunchedEffect(cam) { tap = null }
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().height(50.dp).padding(horizontal=12.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                IconButton({ l.flash = !l.flash },enabled=ready && cam?.cameraInfo?.hasFlashUnit()==true && !l.deviceProcessing && (l.mode==Mode.AUTO || l.mode==Mode.PORTRAIT)) {
                    Canvas(Modifier.size(24.dp).semantics { contentDescription = if(l.flash) "Flash on" else "Flash off" }) {
                        val w = size.width
                        val p = Path().apply {
                            moveTo(.61f*w,0f); lineTo(.16f*w,.56f*w); lineTo(.46f*w,.56f*w)
                            lineTo(.36f*w,w); lineTo(.85f*w,.39f*w); lineTo(.55f*w,.39f*w); close()
                        }
                        drawPath(p,if(l.flash) gold else Color.Gray)
                        if(!l.flash) drawLine(Color.Gray,Offset.Zero,Offset(w,w),2.dp.toPx())
                    }
                }
                if (l.mode != Mode.PRO) LookButton(l,ready) else Text("L U M A",fontSize=15.sp,fontWeight=FontWeight.Bold,letterSpacing=2.sp)
                IconButton({tools=!tools}) { Icon(Icons.Default.Settings,"Camera settings",tint=if(tools) gold else Color.White) }
            }
            Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center) {
                Box(Modifier.aspectRatio(3f/4f)) {
                    AndroidView({ l.view },Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize()
                        .pointerInput(cam) { detectTapGestures { if (cam!=null && !l.busy) { tap=it; l.focus(it.x,it.y) } } }
                        .pointerInput(cam) {
                            var delta=0f
                            detectHorizontalDragGestures(onDragStart={delta=0f},onDragEnd={
                                if(abs(delta)>55.dp.toPx() && !l.busy) {
                                    val i = l.mode.ordinal + if(delta<0) 1 else -1
                                    Mode.entries.getOrNull(i)?.let { l.bind(it) }
                                }
                            }) { _,d -> delta+=d }
                        }) {
                        Guides(l,grid,horizon,histogram,level,tap)
                        if (l.coaching && ready && tap == null && (l.mode == Mode.AUTO || l.mode == Mode.PORTRAIT))
                            CoachOverlay(l.coach, level)
                        val hint = l.scene?.hint(l.mode).orEmpty().takeUnless { l.effect.startsWith("HDR") }.orEmpty()
                        val status = l.captureStatus.ifEmpty { listOf(l.effect,hint).filter { it.isNotEmpty() }.joinToString("  ·  ") }
                        if (status.isNotEmpty()) Text(status,Modifier.align(Alignment.TopCenter).padding(10.dp)
                            .background(panel,CircleShape).padding(10.dp,5.dp),color=gold,fontSize=12.sp)
                        if(cam!=null) Column(Modifier.align(Alignment.BottomCenter).padding(bottom=10.dp),
                            horizontalAlignment=Alignment.CenterHorizontally) {
                            if(ready && tap!=null && cam.cameraInfo.exposureState.isExposureCompensationSupported && l.iso==0) {
                                val state=cam.cameraInfo.exposureState
                                val range=state.exposureCompensationRange
                                Adjust("EV %.1f".format(l.ev*state.exposureCompensationStep.toFloat()),
                                    l.ev.toFloat(),range.lower.toFloat()..range.upper.toFloat()) {
                                    l.ev=it.roundToInt()
                                    cam.cameraControl.setExposureCompensationIndex(l.ev)
                                }
                            }
                            Zoom(l)
                        }
                    }
                    if(cam==null && l.error.isEmpty()) CircularProgressIndicator(Modifier.align(Alignment.Center))
                    if(l.error.isNotEmpty()) Column(Modifier.align(Alignment.Center),horizontalAlignment=Alignment.CenterHorizontally) {
                        Text(l.error)
                        Button({ l.open() }) { Text("Retry") }
                    }
                }
            }
            if (l.mode==Mode.PRO && cam!=null) Manual(l)
            if (l.mode==Mode.PORTRAIT && !l.deviceProcessing)
                Adjust("Blur ${(100*l.blur).roundToInt()}%",l.blur) { l.blur=it }
            Row(Modifier.fillMaxWidth().height(52.dp),horizontalArrangement=Arrangement.SpaceEvenly,
                verticalAlignment=Alignment.CenterVertically) {
                Mode.entries.forEach { m ->
                    val selected = l.mode==m
                    Text(m.title.uppercase(Locale.ROOT),Modifier.clickable(enabled=ready && !selected) { l.bind(m) }
                        .padding(vertical=14.dp,horizontal=4.dp),fontSize=12.sp,letterSpacing=1.sp,
                        fontWeight=FontWeight.Bold,color=if(selected) gold else Color.LightGray)
                }
            }
            Row(Modifier.fillMaxWidth().height(98.dp).padding(horizontal=30.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                Box(Modifier.size(50.dp).clip(RoundedCornerShape(14.dp)).background(panel)
                    .clickable(enabled=ready && l.shot!=null) { review=true }.semantics { contentDescription="Last photo" },
                    contentAlignment=Alignment.Center) {
                    val shot=l.shot
                    if (shot!=null) Photo(shot.result,128) else Icon(Icons.Default.AccountBox,null,tint=Color.Gray)
                }
                Box(Modifier.size(80.dp).border(3.dp,if(ready) Color.White else Color.Gray,CircleShape)
                    .padding(6.dp).clip(CircleShape).background(if(ready) Color.White else panel)
                    .clickable(enabled=ready,onClick=shoot).semantics { contentDescription="Take photo"; role=Role.Button },
                    contentAlignment=Alignment.Center) {
                    if (l.busy) CircularProgressIndicator()
                }
                IconButton({ l.front=!l.front; l.bind() },Modifier.size(50.dp).background(panel,CircleShape),
                    enabled=ready && l.flipAvailable) { Icon(Icons.Default.Refresh,"Switch camera",Modifier.size(29.dp)) }
            }
        }
        if(tools) {
            BackHandler { tools=false }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.42f)).clickable { tools=false })
            Column(Modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(24.dp))
                .background(Color(0xff1e2024)).verticalScroll(rememberScrollState()).padding(16.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("Camera settings",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    IconButton({tools=false}) { Icon(Icons.Default.Close,"Close settings") }
                }
                Toggle("Framing coach", l.coaching, l::setCoach)
                Toggle("Grid",grid) { grid=it }
                Toggle("Level",horizon) { horizon=it }
                Toggle("Histogram",histogram) { histogram=it }
                HorizontalDivider()
                if(l.mode==Mode.AUTO && l.extensionAvailable) Toggle("Device HDR",l.hdr) { if(ready) {l.hdr=it; l.bind()} }
                if (l.mode != Mode.PRO) Toggle(if (l.mode == Mode.AUTO) "Save enhanced copy" else "Apply photo style",l.enhance) { l.enhance=it }
                if (l.mode == Mode.AUTO && !l.deviceProcessing && l.enhance &&
                    cam?.cameraInfo?.exposureState?.isExposureCompensationSupported == true) {
                    Text("Luma HDR", modifier = Modifier.padding(vertical=8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HdrMode.entries.forEach { option ->
                            Chip(option.title, option == l.softwareHdr) { l.softwareHdr = option }
                        }
                    }
                    Text("Auto brackets steady, high-contrast scenes. On requests extra exposures for every shot. Flash pauses bracketing.",
                        color=Color.LightGray, fontSize=13.sp, lineHeight=18.sp, modifier=Modifier.padding(top=8.dp))
                }
                if (l.mode == Mode.NIGHT && l.extensionAvailable)
                    Toggle("Use device Night mode", l.deviceNight) { if (ready) { l.deviceNight = it; l.bind() } }
                if (l.mode == Mode.PORTRAIT) {
                    if (l.extensionAvailable) Toggle("Use device portrait", l.nativeBlur) {
                        if (ready) { l.nativeBlur = it; l.bind() }
                    }
                    if (!l.deviceProcessing) Toggle("Estimate depth with AI", l.depthEnabled) { l.depthEnabled = it }
                }
                if (l.mode == Mode.PRO && l.rawAvailable) {
                    Toggle("Save RAW + JPEG", l.rawEnabled) {
                        if (ready) { l.rawEnabled = it; l.bind() }
                    }
                    if (l.rawEnabled) Toggle("Develop an extra JPEG from DNG", l.developDng) { l.developDng = it }
                }
                val help = when {
                    l.deviceProcessing && l.enhance && l.look.strength > 0f -> "Luma keeps your camera’s processed JPEG and saves a styled copy."
                    l.deviceProcessing -> "Your camera supplies the processed JPEG."
                    l.mode == Mode.NIGHT -> "Hold steady for three exposures. Luma keeps the first JPEG and saves a processed copy using frames that align."
                    l.mode == Mode.PORTRAIT -> "Luma keeps the original and uses a person mask for blur. AI depth helps keep objects near the subject in focus on supported phones."
                    l.mode == Mode.PRO && l.rawAvailable -> "RAW keeps a DNG beside the camera JPEG. Changing the capture format resets manual controls. Development requires a compatible DNG decoder."
                    l.mode == Mode.PRO -> "This lens offers JPEG capture only."
                    l.enhance -> "Luma saves both the original JPEG and an enhanced copy."
                    else -> "Luma saves the original JPEG."
                }
                Text("$help Photos are saved in DCIM/Luma.", color=Color.LightGray, fontSize=13.sp,
                    modifier=Modifier.padding(vertical=12.dp))
                HorizontalDivider()
                AboutButton()
            }
        }
        if(review) l.shot?.let { Review(it) { review=false } }
    }
}

@Composable private fun Toggle(label:String, checked:Boolean, change:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Text(label,Modifier.weight(1f)); Switch(checked, change)
    }
}

@Composable private fun Guides(l:Lens, grid:Boolean, horizon:Boolean, histogram:Boolean, level:Float,tap:Offset?) {
    Canvas(Modifier.fillMaxSize()) {
        val w=size.width
        val h=size.height
        if(grid) for(i in 1..2) {
            drawLine(Color.White.copy(.44f),Offset(w*i/3,0f),Offset(w*i/3,h),1.dp.toPx())
            drawLine(Color.White.copy(.44f),Offset(0f,h*i/3),Offset(w,h*i/3),1.dp.toPx())
        }
        if(horizon) {
            drawLine(Color.White,Offset(w*.28f,h/2),Offset(w*.72f,h/2),1.dp.toPx())
            rotate(-level) { drawLine(if(abs(level)<2) gold else Color.White,Offset(w*.39f,h/2),Offset(w*.61f,h/2),3.dp.toPx()) }
        }
        l.face?.let { drawRoundRect(gold.copy(.82f),Offset(it.left*w,it.top*h),Size(it.width()*w,it.height()*h),
            CornerRadius(16f),style=Stroke(1.5.dp.toPx())) }
        tap?.let {
            val d=62.dp.toPx()
            drawRect(gold,it-Offset(d/2,d/2),Size(d,d),style=Stroke(2.dp.toPx()))
        }
        if(histogram) l.scene?.bins?.let { bins ->
            val bw=w*.29f/bins.size
            val base=h*.84f
            val peak=bins.max().coerceAtLeast(1)
            drawRect(panel,Offset(w*.03f,base-h*.1f),Size(w*.29f,h*.1f))
            bins.forEachIndexed { index,n ->
                val x=w*.03f+bw*(index+.5f)
                drawLine(Color.White,Offset(x,base),Offset(x,base-h*.1f*n/peak),bw)
            }
        }
    }
}

@Composable private fun Zoom(l: Lens) {
    val z=l.camera?.cameraInfo?.zoomState?.value ?: return
    val stops = (listOf(z.minZoomRatio,1f,2f,3f,5f,10f)+z.maxZoomRatio)
        .filter { it in z.minZoomRatio..z.maxZoomRatio }.distinct().take(5)
    if(stops.size>1) Row(Modifier.background(panel,CircleShape).horizontalScroll(rememberScrollState())) {
        stops.forEach { v ->
            val label=if(v%1f==0f) v.toInt().toString() else "%.1f".format(v)
            Chip("$label×",v==l.zoom) { if(!l.busy) l.setMagnification(v) }
        }
    }
}

@Composable private fun Adjust(label:String,value:Float,range:ClosedFloatingPointRange<Float> = 0f..1f,
                               change:(Float)->Unit) {
    if(range.endInclusive<=range.start) return
    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp).background(panel,CircleShape).padding(horizontal=16.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Text(label,color=gold,fontSize=13.sp,modifier=Modifier.padding(end=10.dp))
        Slider(value.coerceIn(range),change,Modifier.weight(1f),valueRange=range)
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
            Chip("Reset") { if(!l.busy) { selected=""; l.bind() } }
        }
    }
}

@Composable private fun Photo(uri:Uri,limit:Int) {
    val resolver=LocalContext.current.contentResolver
    var photo by remember(uri,limit) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(uri,limit) {
        photo=withContext(Dispatchers.IO) {
            runCatching {
                if(limit<=128) resolver.loadThumbnail(uri,Size(limit,limit),null).asImageBitmap()
                else android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(resolver,uri)) { decoder,info,_ ->
                    val size=info.size
                    val ratio=min(1f,limit.toFloat()/max(size.width,size.height))
                    decoder.setTargetSize((size.width*ratio).roundToInt(),(size.height*ratio).roundToInt())
                }.asImageBitmap()
            }.getOrNull()
        }
    }
    photo?.let { Image(it,"Captured photo",Modifier.fillMaxSize()) }
}

@Composable private fun Review(shot:Shot,close:()->Unit) {
    val context=LocalContext.current
    var original by remember { mutableStateOf(false) }
    val uri=if(original) shot.original else shot.result
    fun share(target: Uri) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = if (target == shot.raw) "image/x-adobe-dng" else "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, target)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share photo"))
    }
    BackHandler(onBack=close)
    Column(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit){ awaitPointerEventScope {
        while(true) awaitPointerEvent()
    } }) {
        Row(Modifier.fillMaxWidth().padding(10.dp),horizontalArrangement=Arrangement.SpaceBetween,
            verticalAlignment=Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Default.Close,"Back to camera") }
            Text(when {
                uri == shot.raw -> "RAW (DNG)"
                uri == shot.original -> "Original"
                shot.raw != null -> "Developed"
                else -> shot.label
            })
            IconButton({ share(uri) }) { Icon(Icons.Default.Share,"Share photo") }
        }
        Box(Modifier.weight(1f)) { Photo(uri,1800) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            if (shot.result != shot.original) TextButton({ original = !original }) {
                Text(if (!original) "View original" else if (shot.raw != null) "View developed" else "View ${shot.label}")
            }
            if (shot.raw != null && shot.raw != uri) TextButton({ share(shot.raw) }) { Text("Share DNG") }
        }
    }
}
