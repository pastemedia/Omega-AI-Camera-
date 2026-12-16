package studio.luma

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.util.Locale

private val recordRed = Color(0xffff3b30)

internal fun videoTimecode(seconds: Long): String {
    val t = seconds.coerceAtLeast(0L)
    return String.format(Locale.ROOT, "%02d:%02d:%02d", t/3600, t/60%60, t%60)
}

@Composable
internal fun VideoBar(lens: Lens, enabled: Boolean, onSettings: () -> Unit) {
    val video = lens.video
    val unlocked = enabled && !video.active
    Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(.8f),Color.Transparent)))
        .padding(start=8.dp,end=8.dp,top=4.dp,bottom=12.dp), verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.width(96.dp)) {
            val cine = video.graded
            val shape = RoundedCornerShape(7.dp)
            Box(Modifier.height(48.dp).clip(shape)
                .toggleable(value=cine, enabled=unlocked, role=Role.Switch) {
                    if (!video.active) lens.bindVideo(it)
                }
                .semantics { contentDescription = "Cinematic grade" }.padding(horizontal=10.dp),
                contentAlignment=Alignment.Center) {
                Text(if (cine) "CINE" else "STD",
                    Modifier.background(if (cine) gold else panel,shape)
                        .border(1.dp,if (cine) gold else Color.White.copy(.7f),shape)
                        .padding(horizontal=8.dp, vertical=4.dp),
                    fontSize=12.sp, letterSpacing=.8.sp, fontWeight=FontWeight.Bold, maxLines=1,
                    color=if (cine) Color.Black else Color.White)
            }
        }
        BoxWithConstraints(Modifier.weight(1f), contentAlignment=Alignment.Center) {
            // Keep all eight digits visible when the user enlarges system text.
            val limit = with(LocalDensity.current) { ((maxWidth - 18.dp) / 4.5f).coerceAtLeast(9.dp).toSp() }
            VideoClock(video, limit.value.coerceAtMost(16f).sp)
        }
        Row(Modifier.width(96.dp), horizontalArrangement=Arrangement.End) {
            Microphone(lens,unlocked)
            if (!video.active) ActionIcon("Camera settings",enabled,onSettings) { Glyph(CameraIcon.CONTROLS) }
        }
    }
}

@Composable
private fun VideoClock(video: VideoSession, size: TextUnit) {
    // Recorder emits more often than the seconds display needs to redraw.
    val seconds by remember(video) { derivedStateOf { if (video.active) video.elapsedMs / 1000L else 0L } }
    val text = when {
        video.stopping -> "Saving…"
        video.starting -> "Starting…"
        else -> videoTimecode(seconds)
    }
    val recording = video.active && !video.starting && !video.stopping
    Text(text, Modifier.background(if (recording) Color(0xffcd231f) else panel,RoundedCornerShape(8.dp))
        .padding(horizontal=9.dp,vertical=4.dp),
        color=if (video.starting || video.stopping) gold else Color.White,
        fontWeight=FontWeight.SemiBold, fontSize=size, maxLines=1,
        style=TextStyle(fontFeatureSettings="tnum"))
}

@Composable
private fun Microphone(lens: Lens, enabled: Boolean) {
    val video = lens.video
    val permission = Manifest.permission.RECORD_AUDIO
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (lens.mode == Mode.VIDEO && !video.active) {
            video.audio = granted
            if (!granted) lens.message("Sound off. Allow microphone access in Settings to record audio.")
        }
    }
    val sound = video.audio
    ActionIcon(if (sound) "Microphone on" else "Microphone off",enabled,{
        if (!video.active) {
            if (sound) video.audio = false
            else if (lens.activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED)
                video.audio = true
            else request.launch(permission)
        }
    }) {
        Canvas(Modifier.size(24.dp)) {
            scale(size.minDimension / 24f, pivot = Offset.Zero) {
                val tint = if (sound) gold else Color.White
                val pen = Stroke(1.7f, cap=StrokeCap.Round)
                drawRoundRect(tint,Offset(9f,2f),Size(6f,12f),CornerRadius(3f),style=pen)
                drawArc(tint,0f,180f,false,Offset(5f,4f),Size(14f,14f),style=pen)
                drawLine(tint,Offset(12f,18f),Offset(12f,22f),1.7f)
                drawLine(tint,Offset(9f,22f),Offset(15f,22f),1.7f,StrokeCap.Round)
                if (!sound) {
                    drawLine(Color.Black,Offset(3f,3f),Offset(21f,21f),4.5f)
                    drawLine(tint,Offset(3f,3f),Offset(21f,21f),1.7f,StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
internal fun RecordButton(active: Boolean, ready: Boolean, shrink: Float) {
    val size by animateDpAsState(if (active) 32.dp else 66.dp, tween(170), label="Record size")
    val corner by animateDpAsState(if (active) 7.dp else 33.dp, tween(170), label="Record corners")
    Box(Modifier.size(size).scale(shrink)
        .background(if (ready) recordRed else recordRed.copy(.38f),RoundedCornerShape(corner)))
}

internal fun Lens.playClip(uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        activity.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        message("No video player available")
    } catch (_: SecurityException) {
        message("Video unavailable")
    }
}
