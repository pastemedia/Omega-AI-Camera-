package studio.luma

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Context.capturePrefs: SharedPreferences
    get() = getSharedPreferences("capture", Context.MODE_PRIVATE)

class GuidePrefs(context: Context) {
    private val prefs = context.capturePrefs
    private var gridState by mutableStateOf(prefs.getBoolean("grid", false))
    private var levelState by mutableStateOf(prefs.getBoolean("horizon", false))
    private var histogramState by mutableStateOf(prefs.getBoolean("histogram", false))

    var grid: Boolean
        get() = gridState
        set(value) { gridState = value; prefs.edit().putBoolean("grid", value).apply() }
    var horizon: Boolean
        get() = levelState
        set(value) { levelState = value; prefs.edit().putBoolean("horizon", value).apply() }
    var histogram: Boolean
        get() = histogramState
        set(value) { histogramState = value; prefs.edit().putBoolean("histogram", value).apply() }
}

@Composable
fun rememberGuidePrefs(): GuidePrefs {
    val context = LocalContext.current.applicationContext
    return remember(context) { GuidePrefs(context) }
}

fun Lens.restoreCameraSettings() {
    val prefs = activity.capturePrefs
    softwareHdr = HdrMode.entries.find { it.name == prefs.getString("softwareHdr", null) } ?: HdrMode.AUTO
    autoNight = prefs.getBoolean("autoNight", false)
    hdr = prefs.getBoolean("hdr", true)
    deviceNight = prefs.getBoolean("deviceNight", true)
    nativeBlur = prefs.getBoolean("nativeBlur", false)
    depthEnabled = prefs.getBoolean("depthEnabled", true)
    softLight = prefs.getBoolean("softLight", true)
    motionProtection = prefs.getBoolean("motionProtection", true)
    denoiseEnabled = prefs.getBoolean("denoiseEnabled", true)
    developDng = prefs.getBoolean("developDng", false)
    enhance = prefs.getBoolean("enhance", true)
    restoreRawPreference()
}

// Call after querying the selected lens. Switching to JPEG-only hardware
// must not erase the photographer's RAW choice for a compatible lens.
fun Lens.restoreRawPreference() {
    rawEnabled = rawAvailable && activity.capturePrefs.getBoolean("rawEnabled", false)
}

fun Lens.persistCameraSettings() {
    val editor = activity.capturePrefs.edit()
        .putString("softwareHdr", softwareHdr.name)
        .putBoolean("autoNight", autoNight)
        .putBoolean("hdr", hdr)
        .putBoolean("deviceNight", deviceNight)
        .putBoolean("nativeBlur", nativeBlur)
        .putBoolean("depthEnabled", depthEnabled)
        .putBoolean("softLight", softLight)
        .putBoolean("motionProtection", motionProtection)
        .putBoolean("denoiseEnabled", denoiseEnabled)
        .putBoolean("developDng", developDng)
        .putBoolean("enhance", enhance)
    if (rawAvailable) editor.putBoolean("rawEnabled", rawEnabled)
    editor.apply()
}

private val card = Color(0xff242426)
private val caption = Color(0xffb3b3b8)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraSettings(l: Lens, guides: GuidePrefs, dismiss: () -> Unit) {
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
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Camera settings", Modifier.weight(1f).semantics { heading() },
                fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = dismiss) { Text("Done", fontSize = 16.sp, color = gold) }
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(bottom = 20.dp)) {
            if (l.mode == Mode.VIDEO) {
                val cine = l.video.graded
                Section(if (cine) "Video · CINE" else "Video · STD") { SoftLightSetting(l) }
                if (!cine) Note("For Soft light, tap STD in the viewfinder to switch to CINE.")
                if (l.video.stabilized) Note("Stabilization requested. The camera may crop the edges.")
            } else ModeSettings(l)

            Section("Composition") {
                if (l.mode == Mode.AUTO || l.mode == Mode.PORTRAIT) {
                    Setting("Framing coach", Mark.COACH, l.coaching,
                        tip = "Get suggestions when the scene is steady.", change = l::setCoach)
                    InsetLine()
                }
                Setting("Grid", Mark.GRID, guides.grid) { guides.grid = it }
                InsetLine()
                Setting("Level", Mark.LEVEL, guides.horizon) { guides.horizon = it }
                if (l.mode != Mode.VIDEO) {
                    InsetLine()
                    Setting("Histogram", Mark.HISTOGRAM, guides.histogram) { guides.histogram = it }
                }
            }
            CameraTips(l.mode)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                AboutButton()
                Spacer(Modifier.weight(1f))
                Text(if (l.mode == Mode.VIDEO) "Movies/Luma" else "DCIM/Luma",
                    color = caption, fontSize = 13.sp, modifier = Modifier.padding(end = 8.dp))
            }
        }
    }
}

internal fun showAutoNight(mode: Mode, softwareCopy: Boolean, hdr: HdrMode) =
    mode == Mode.AUTO && softwareCopy && hdr != HdrMode.ON

internal fun showPhotoNoise(mode: Mode, deviceProcessing: Boolean, enhance: Boolean, softLight: Boolean) =
    if (deviceProcessing) mode != Mode.PRO && mode != Mode.VIDEO && enhance && softLight
    else softwareCopy(mode, false, enhance)

@Composable
private fun CameraTips(mode: Mode) {
    var expanded by remember(mode) { mutableStateOf(false) }
    Column(Modifier.padding(top = 18.dp).fillMaxWidth().background(card, RoundedCornerShape(18.dp))) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClickLabel = if (expanded) "Hide tips" else "Show tips") {
                expanded = !expanded
            }.heightIn(min = 52.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Camera tips", Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null, tint = gold)
        }
        if (expanded) {
            HorizontalDivider(thickness = .5.dp, color = Color(0xff434346))
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Tip("Focus", "Tap a subject to focus. Hold to lock the distance on supported lenses. Tap again to unlock. Leave focus unlocked as a subject approaches.")
                Tip("Exposure", "Slide up or down to adjust brightness. Tap the EV reading to reset.")
                Tip("Gestures", "Pinch to zoom. Swipe sideways to switch modes.")
                if (mode == Mode.VIDEO) {
                    Tip("Recording", "Tap the microphone before recording to include sound. Either volume button starts or stops a take.")
                    Tip("Video styles", "CINE smooths colour and exposure changes and requests 24 fps. STD keeps the camera colours and requests 30 fps. Frame rates depend on the lens and light.")
                } else {
                    Tip("Shutter", "Press either volume button to take a photo.")
                    if (mode != Mode.PRO) Tip("Looks", "Tap the three circles for styles, face retouch and filters. Tap the thumbnail to edit the latest photo.")
                }
            }
        }
    }
}

@Composable
private fun Tip(title: String, text: String) {
    Column {
        Text(title, fontWeight = FontWeight.Medium, fontSize = 15.sp)
        Caption(text)
    }
}

@Composable
private fun SoftLightSetting(l: Lens) {
    val video = l.mode == Mode.VIDEO
    val available = !video || l.video.graded
    Setting("Soft light", Mark.SOFT_LIGHT, available && l.softLight,
        available && !l.busy && !l.video.active,
        tip = if (video) "Lift shadows and soften grain in CINE and enhanced photos."
            else "Lift shadows and soften contrast in photos and CINE video.",
        change = l::chooseSoftLight)
}

@Composable
private fun ModeSettings(l: Lens) {
    val ready = (l.camera != null || l.error == CameraFailure.STREAM) && !l.busy
    fun save(rebind: Boolean = false) {
        l.persistCameraSettings()
        if (rebind) l.bind()
    }
    if (l.mode == Mode.PRO) {
        Section(l.mode.title) {
            if (l.rawAvailable) {
                Setting("Save RAW + JPEG", Mark.RAW, l.rawEnabled, ready,
                    tip = "Changing formats resets manual controls.") {
                    l.rawEnabled = it
                    save(true)
                }
                if (l.rawEnabled) {
                    InsetLine()
                    Setting("Develop an extra JPEG from DNG", Mark.COPY, l.developDng, ready,
                        tip = "Requires a DNG decoder on this phone.") {
                        l.developDng = it
                        save()
                    }
                }
            } else Text("JPEG only on this lens", Modifier.padding(16.dp))
        }
        return
    }

    val photo = l.mode == Mode.AUTO
    val showNoise = showPhotoNoise(l.mode, l.deviceProcessing, l.enhance, l.softLight)
    val bracket = photo && !l.deviceProcessing && l.enhance &&
        l.camera?.cameraInfo?.exposureState?.isExposureCompensationSupported == true
    val autoNight = showAutoNight(l.mode, l.softwareCopyAvailable, l.softwareHdr)
    Section(l.mode.title) {
        if (l.extensionAvailable) {
            when (l.mode) {
                Mode.AUTO -> Setting("Device HDR", Mark.HDR, l.hdr, ready,
                    tip = "Turn off for Luma’s motion and exposure controls.") { l.hdr = it; save(true) }
                Mode.NIGHT -> Setting("Use device Night mode", Mark.NIGHT, l.deviceNight, ready,
                    tip = "Turn off to combine three shots with Luma.") { l.deviceNight = it; save(true) }
                Mode.PORTRAIT -> Setting("Use device portrait", Mark.FACE, l.nativeBlur, ready,
                    tip = "Turn off for Luma blur and motion protection.") { l.nativeBlur = it; save(true) }
                else -> Unit
            }
            InsetLine()
        }
        val copyTip = when {
            photo -> "Save a processed photo and keep the original JPEG."
            l.deviceProcessing -> "Apply your look to a copy of the camera JPEG."
            l.mode == Mode.NIGHT -> "Hold steady for three shots. Luma keeps the first JPEG."
            else -> "Keep the original JPEG alongside the portrait."
        }
        Setting(if (photo) "Save enhanced copy" else "Apply Soft light and edits",
            Mark.COPY, l.enhance, !l.busy, tip = copyTip) { l.enhance = it; save() }
        if (!l.deviceProcessing && (photo || l.mode == Mode.PORTRAIT)) {
            InsetLine()
            val tip = when {
                bracket && l.softwareHdr == HdrMode.ON -> "Switch Luma HDR to Auto or Off to protect against motion."
                else -> "Request a faster shutter during motion. Low light can add grain."
            }
            Setting("Motion protection", Mark.MOTION, l.motionProtection, !l.busy, tip = tip) {
                l.motionProtection = it
                save(true)
            }
        }
        if (bracket) {
            InsetLine()
            HdrPicker(l.softwareHdr, ready) { l.softwareHdr = it; save() }
        }
        if (autoNight) {
            InsetLine()
            Setting("Auto Night", Mark.NIGHT, l.autoNight, !l.busy,
                tip = "Combine three shots in steady, dark scenes without faces.") {
                l.autoNight = it
                save()
            }
        }
    }
    if (l.enhance || showNoise) {
        Section("Processing") {
            if (l.enhance) SoftLightSetting(l)
            if (showNoise) {
                if (l.enhance) InsetLine()
                Setting("AI noise reduction", Mark.DENOISE, l.denoiseEnabled, !l.busy,
                    tip = if (bracket && !l.softLight) "Smooth grain in single shots. Merged HDR photos skip this step."
                        else "Smooth grain while preserving edges.") {
                    l.denoiseEnabled = it
                    save()
                }
            }
            if (l.mode == Mode.PORTRAIT && !l.deviceProcessing) {
                InsetLine()
                Setting("Estimate depth with AI", Mark.DEPTH, l.depthEnabled, !l.busy,
                    tip = "Keep objects near your subject in focus.") { l.depthEnabled = it; save() }
            }
        }
        Note("Open “Why this shot” in photo review to see which adjustments ran.")
    }
}

@Composable
private fun HdrPicker(hdr: HdrMode, ready: Boolean, select: (HdrMode) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Symbol(Mark.HDR)
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text("Luma HDR", fontSize = 16.sp, lineHeight = 21.sp)
                Caption(when (hdr) {
                    HdrMode.AUTO -> "Blend exposures in steady, high-contrast scenes."
                    HdrMode.ON -> "Try multiple exposures unless flash is on. Auto Night is paused."
                    HdrMode.OFF -> "Use a single exposure unless Auto Night runs."
                })
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp).selectableGroup()
            .background(Color(0xff38383b), RoundedCornerShape(12.dp)).padding(3.dp)) {
            HdrMode.entries.forEach { option ->
                val selected = option == hdr
                Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (selected) gold else Color.Transparent)
                    .selectable(selected, ready, Role.RadioButton) { select(option) },
                    contentAlignment = Alignment.Center) {
                    Text(option.title, fontWeight = FontWeight.SemiBold,
                        color = if (selected) Color.Black else Color.White)
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title.uppercase(), color = caption, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        letterSpacing = 1.sp, modifier = Modifier.padding(start = 12.dp, top = 16.dp, bottom = 7.dp)
            .semantics { heading() })
    Column(Modifier.fillMaxWidth().background(card, RoundedCornerShape(18.dp)), content = content)
}

@Composable
private fun InsetLine() = HorizontalDivider(Modifier.padding(start = 52.dp), 0.5.dp, Color(0xff434346))

@Composable
private fun Note(note: String) {
    Text(note, color = caption, fontSize = 13.sp, lineHeight = 18.sp,
        modifier = Modifier.padding(horizontal = 12.dp).padding(top = 8.dp))
}

@Composable
private fun Caption(text: String) {
    Text(text, color = caption, fontSize = 13.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
}

@Composable
private fun Setting(label: String, mark: Mark, checked: Boolean, enabled: Boolean = true,
                    tip: String? = null, change: (Boolean) -> Unit) {
    val slide by animateFloatAsState(if (checked) 1f else 0f, label = "Switch")
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).alpha(if (enabled) 1f else .45f)
        .toggleable(checked, enabled, Role.Switch, change)
        .padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Symbol(mark)
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 12.dp)) {
            Text(label, fontSize = 16.sp, lineHeight = 21.sp)
            if (tip != null) Caption(tip)
        }
        Box(Modifier.size(49.dp, 29.dp).background(if (checked) gold else Color(0xff515157), CircleShape)) {
            Box(Modifier.offset { IntOffset((2 + 20 * slide).dp.roundToPx(), 2.dp.roundToPx()) }
                .size(25.dp).background(Color.White, CircleShape))
        }
    }
}

private enum class Mark { COACH, GRID, LEVEL, HISTOGRAM, COPY, HDR, NIGHT, FACE, DEPTH, SOFT_LIGHT, MOTION, DENOISE, RAW }

@Composable
private fun Symbol(mark: Mark) {
    Canvas(Modifier.size(22.dp)) {
        val unit = size.width / 24
        val pen = Stroke(1.6f * unit)
        fun point(x: Int, y: Int) = Offset(x * unit, y * unit)
        fun line(x: Int, y: Int, u: Int, v: Int, width: Float = 1.6f) {
            drawLine(Color.White, point(x,y), point(u,v), width * unit, StrokeCap.Round)
        }
        fun ring(x: Int, y: Int, radius: Int) {
            drawCircle(Color.White, radius * unit, point(x, y), style = pen)
        }
        when (mark) {
            Mark.COACH -> repeat(4) {
                rotate(it * 90f) { line(3,8,3,3); line(3,3,8,3); ring(12,12,4) }
            }
            Mark.GRID -> for (i in listOf(8,16)) { line(i,2,i,22); line(2,i,22,i) }
            Mark.LEVEL -> { line(1,12,7,12); ring(12,12,5); line(17,12,23,12); line(11,12,13,12) }
            Mark.HISTOGRAM -> listOf(14,8,4,11,15).forEachIndexed { i,y -> line(4+i*4,y,4+i*4,20,2.4f) }
            Mark.COPY -> { ring(12,8,6); ring(8,15,6); ring(16,15,6) }
            Mark.HDR -> { ring(12,12,9); drawArc(Color.White, 90f, 180f, true, point(3,3),
                androidx.compose.ui.geometry.Size(18*unit,18*unit)) }
            Mark.NIGHT -> { drawCircle(Color.White, 9*unit); drawCircle(card, 8*unit, point(16,8)) }
            Mark.FACE -> { ring(12,7,4); drawArc(Color.White, 180f, 180f, false, point(4,14),
                androidx.compose.ui.geometry.Size(16*unit,14*unit), style = pen) }
            Mark.MOTION -> {
                ring(15,12,6)
                line(3,7,6,7)
                line(1,12,6,12)
                line(3,17,6,17)
            }
            Mark.SOFT_LIGHT -> {
                ring(12,12,5)
                repeat(8) { rotate(it * 45f) { line(12,2,12,4) } }
            }
            Mark.DENOISE -> {
                for (y in listOf(5,12,19)) drawCircle(Color.White, unit, point(3,y))
                for (y in listOf(8,16)) drawCircle(Color.White, unit, point(7,y))
                line(10,12,21,12); line(15,6,15,18); ring(15,12,3)
            }
            Mark.DEPTH -> { ring(12,12,9); ring(12,12,5); drawCircle(Color.White, 1.6f * unit) }
            Mark.RAW -> { line(3,7,3,20); line(3,20,17,20); line(7,4,21,4); line(7,4,7,16)
                line(7,16,21,16); line(21,4,21,16); line(8,14,12,10); line(12,10,16,14) }
        }
    }
}
