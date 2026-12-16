package studio.luma

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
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
            Section("Composition") {
                if (l.mode != Mode.VIDEO) {
                    Setting("Framing coach", Mark.COACH, l.coaching, change = l::setCoach)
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
            if (l.mode == Mode.VIDEO) {
                Section("Video") { SoftLightSetting(l) }
                Note(if (l.video.graded) "Soft light lifts shadows, softens contrast and reduces grain in CINE video. It also adjusts enhanced photos."
                    else "To use Soft light for video, tap STD in the viewfinder to switch to CINE.")
                Note("CINE applies a film look and AI colour and exposure smoothing to the preview and saved video. Choose STD for the camera’s original colours. Each take saves one clip.")
                Note("Steady requests stabilization and may crop the edges. CINE requests 24 fps and STD requests 30 fps where available. Actual results depend on the lens and light.")
                Note("Sound starts off. Tap the microphone before recording to enable it. Either volume button starts or stops the recording.")
            } else {
                Note("The coach suggests framing and tilt adjustments in Photo and Portrait. In Photo, exposure hints can also suggest a slide up or down.")
                ModeSettings(l)
                Note("Swipe to change modes. Tap to focus, slide vertically for exposure and pinch to zoom. Either volume key takes a photo.")
            }
            Note("Hold a subject to lock focus on supported lenses. Tap the viewfinder to release. Leave focus unlocked for subjects moving toward or away from you.")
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
private fun SoftLightSetting(l: Lens) {
    val available = l.mode != Mode.VIDEO || l.video.graded
    Setting("Soft light", Mark.SOFT_LIGHT, available && l.softLight,
        available && !l.busy && !l.video.active, l::chooseSoftLight)
}

@Composable
private fun ModeSettings(l: Lens) {
    val ready = l.camera != null && !l.busy
    val autoNightVisible = showAutoNight(l.mode, l.softwareCopyAvailable, l.softwareHdr)
    val showNoise = showPhotoNoise(l.mode, l.deviceProcessing, l.enhance, l.softLight)
    val exposure = l.camera?.cameraInfo?.exposureState
    val bracket = l.mode == Mode.AUTO && !l.deviceProcessing && l.enhance &&
        exposure?.isExposureCompensationSupported == true
    fun save(rebind: Boolean = false) {
        l.persistCameraSettings()
        if (rebind) l.bind()
    }
    Section(l.mode.title) {
        if (l.mode == Mode.PRO) {
            if (l.rawAvailable) {
                Setting("Save RAW + JPEG", Mark.RAW, l.rawEnabled, ready) {
                    l.rawEnabled = it
                    save(true)
                }
                if (l.rawEnabled) {
                    InsetLine()
                    Setting("Develop an extra JPEG from DNG", Mark.COPY, l.developDng, ready) {
                        l.developDng = it
                        save()
                    }
                }
            } else {
                Text("JPEG only on this lens", Modifier.padding(16.dp))
            }
        } else {
            Setting(if (l.mode == Mode.AUTO) "Save enhanced copy" else "Apply Soft light and edits",
                Mark.COPY, l.enhance, !l.busy) { l.enhance = it; save() }
            if (l.extensionAvailable) {
                InsetLine()
                when (l.mode) {
                    Mode.AUTO -> Setting("Device HDR", Mark.HDR, l.hdr, ready) { l.hdr = it; save(true) }
                    Mode.NIGHT -> Setting("Use device Night mode", Mark.NIGHT, l.deviceNight, ready) {
                        l.deviceNight = it
                        save(true)
                    }
                    Mode.PORTRAIT -> Setting("Use device portrait", Mark.FACE, l.nativeBlur, ready) {
                        l.nativeBlur = it
                        save(true)
                    }
                    Mode.PRO, Mode.VIDEO -> Unit
                }
            }
            if (l.enhance) {
                InsetLine()
                SoftLightSetting(l)
            }
            if (!l.deviceProcessing && (l.mode == Mode.AUTO || l.mode == Mode.PORTRAIT)) {
                InsetLine()
                Setting("Motion protection", Mark.MOTION, l.motionProtection, !l.busy) {
                    l.motionProtection = it
                    save(true)
                }
            }
            if (showNoise) {
                InsetLine()
                Setting("AI noise reduction", Mark.DENOISE, l.denoiseEnabled, !l.busy) {
                    l.denoiseEnabled = it
                    save()
                }
            }
            if (l.mode == Mode.PORTRAIT && !l.deviceProcessing) {
                InsetLine()
                Setting("Estimate depth with AI", Mark.DEPTH, l.depthEnabled, !l.busy) {
                    l.depthEnabled = it
                    save()
                }
            }
            if (bracket) {
                InsetLine()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text("Luma HDR", fontWeight = FontWeight.Medium)
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp).selectableGroup()
                        .background(Color(0xff38383b), RoundedCornerShape(12.dp)).padding(3.dp)) {
                        HdrMode.entries.forEach { option ->
                            val selected = option == l.softwareHdr
                            Box(Modifier.weight(1f).heightIn(min = 42.dp).clip(RoundedCornerShape(10.dp))
                                .background(if (selected) gold else Color.Transparent)
                                .selectable(selected, ready, Role.RadioButton) {
                                    l.softwareHdr = option
                                    save()
                                }, contentAlignment = Alignment.Center) {
                                Text(option.title, fontWeight = FontWeight.SemiBold,
                                    color = if (selected) Color.Black else Color.White)
                            }
                        }
                    }
                }
            }
            if (autoNightVisible) {
                InsetLine()
                Setting("Auto Night", Mark.NIGHT, l.autoNight, !l.busy) {
                    l.autoNight = it
                    save()
                }
            }
        }
    }
    if (l.mode != Mode.PRO) {
        if (l.mode == Mode.AUTO || l.mode == Mode.PORTRAIT) {
            if (l.deviceProcessing) Note("Your phone controls exposure in this mode. Turn off device processing to use Motion protection.")
            else if (l.motionProtection) Note("Motion protection detects camera shake and subject movement. A faster shutter can add grain in low light.")
        }
        if (l.enhance) Note("Soft light lifts shadows and softens contrast on enhanced photos and CINE video.")
        Note("Tap the three circles above the viewfinder for styles, face retouch and filters. Edit the latest JPEG from photo review.")
    }
    if (autoNightVisible) {
        Note("In low light, hold steady for three equal exposures to reduce grain. Flash or detected faces " +
            "pause Auto Night. Luma HDR takes priority. See “Why this shot” in review.")
    }
    if (showNoise && l.denoiseEnabled) {
        Note(if (bracket && !l.softLight) "AI noise reduction skips combined HDR exposures when Soft light is off."
            else "AI noise reduction smooths grain in the photo copy and keeps the original intact.")
    }
    Note(when {
        l.deviceProcessing && l.enhance && (l.softLight || l.look.hasEdits) -> "Keep the camera JPEG and an enhanced copy."
        l.deviceProcessing -> "Your phone processes the JPEG."
        l.mode == Mode.NIGHT -> "Hold steady for three shots. Luma keeps the first JPEG and combines aligned frames."
        l.mode == Mode.PORTRAIT -> "Luma keeps the original. AI depth helps keep nearby objects in focus."
        l.mode == Mode.PRO && l.rawAvailable -> "RAW saves a DNG beside the JPEG. Switching formats resets manual controls. Development needs a DNG decoder."
        l.mode == Mode.PRO -> "Select a RAW-compatible camera to save DNG files."
        bracket -> "Auto combines exposures in steady, high-contrast scenes. On tries every shot. Flash pauses HDR. The original is kept."
        l.enhance -> "Keep the original JPEG and an enhanced copy."
        else -> "Save the original JPEG only."
    })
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
private fun Setting(label: String, mark: Mark, checked: Boolean, enabled: Boolean = true,
                    change: (Boolean) -> Unit) {
    val slide by animateFloatAsState(if (checked) 1f else 0f, label = "Switch")
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).alpha(if (enabled) 1f else .45f)
        .toggleable(checked, enabled, Role.Switch, change)
        .padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Symbol(mark)
        Text(label, Modifier.weight(1f).padding(start = 14.dp, end = 10.dp), fontSize = 16.sp, lineHeight = 21.sp)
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
