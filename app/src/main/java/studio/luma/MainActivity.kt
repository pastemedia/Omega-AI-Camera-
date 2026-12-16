package studio.luma

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay

val gold = Color(0xffffcc00)
val panel = Color(0xc819191c)

class MainActivity: ComponentActivity() {
    internal var volumeShutter: (() -> Unit)? = null
    private val shutterKeys = mutableSetOf<Int>()

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.repeatCount > 0 && keyCode in shutterKeys) return true
            val fire = volumeShutter
            if (event.repeatCount == 0 && fire != null) {
                shutterKeys.add(keyCode)
                fire()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        shutterKeys.remove(keyCode) || super.onKeyUp(keyCode, event)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary=gold,onPrimary=Color.Black,background=Color.Black)) {
                Surface(Modifier.fillMaxSize(),color=Color.Black,contentColor=Color.White) {
                    PermissionGate()
                }
            }
        }
    }

    @Composable private fun PermissionGate() {
        val permission = Manifest.permission.CAMERA
        fun allowed() = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        var granted by remember { mutableStateOf(allowed()) }
        var active by remember { mutableStateOf(false) }
        var attempted by remember { mutableStateOf(false) }
        val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            granted = it
            attempted = true
        }
        DisposableEffect(Unit) {
            val observer = LifecycleEventObserver { _, event ->
                active = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                if (event == Lifecycle.Event.ON_RESUME) granted = allowed()
            }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer) }
        }
        if (!granted) {
            val openSettings = attempted && !shouldShowRequestPermissionRationale(permission)
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val wide = maxWidth >= 460.dp && maxWidth > maxHeight
                val page = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min=maxHeight)
                    .padding(horizontal=28.dp,vertical=if (wide) 10.dp else 20.dp)
                val brand: @Composable () -> Unit = {
                    Column(horizontalAlignment=Alignment.CenterHorizontally) {
                        Box(Modifier.size(if (wide) 126.dp else 172.dp).background(Brush.radialGradient(
                            listOf(Color(0x35ffcc00),Color.Transparent))),contentAlignment=Alignment.Center) {
                            Image(androidx.compose.ui.res.painterResource(R.drawable.lens),null,
                                Modifier.size(if (wide) 84.dp else 104.dp).clip(RoundedCornerShape(26.dp)))
                        }
                        Text("Luma",fontSize=if (wide) 32.sp else 40.sp,fontWeight=FontWeight.Bold,letterSpacing=(-1).sp)
                        Text(androidx.compose.ui.res.stringResource(R.string.company),
                            color = gold, fontSize=14.sp, textAlign = TextAlign.Center)
                    }
                }
                val message: @Composable () -> Unit = {
                    Text("Allow camera access for photos and video. Processing stays on your phone. The microphone is optional.",
                        if (wide) Modifier.padding(bottom=16.dp) else Modifier.padding(top=24.dp,bottom=32.dp),
                        color=Color(0xffc5c5c9),fontSize=16.sp,lineHeight=23.sp,textAlign=TextAlign.Center)
                }
                val actions: @Composable () -> Unit = {
                    Button(onClick={
                        if (openSettings)
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName")))
                        else request.launch(permission)
                    }, modifier=Modifier.fillMaxWidth().heightIn(min=54.dp)) {
                        Text(if (openSettings) "Open settings" else "Allow camera",fontSize=17.sp,fontWeight=FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(8.dp))
                    AboutButton()
                }
                if (wide) {
                    Row(page, verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.Center) {
                        Box(Modifier.weight(1f, fill=false).widthIn(max=280.dp)) { brand() }
                        Spacer(Modifier.width(24.dp))
                        Column(Modifier.weight(1.5f, fill=false).widthIn(max=420.dp),
                            horizontalAlignment=Alignment.CenterHorizontally) { message(); actions() }
                    }
                } else {
                    Column(page, verticalArrangement=Arrangement.SpaceBetween, horizontalAlignment=Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(2.dp))
                        Column(Modifier.widthIn(max=360.dp), horizontalAlignment=Alignment.CenterHorizontally) {
                            brand()
                            message()
                        }
                        Column(Modifier.widthIn(max=420.dp),horizontalAlignment=Alignment.CenterHorizontally) { actions() }
                    }
                }
            }
            return
        }
        val lens = remember { Lens(this).apply { restoreCameraSettings() } }
        // The preview follows the display. The shutter also follows the physical
        // device when Android's rotation lock keeps the UI in one orientation.
        var rotation by remember { mutableIntStateOf(lens.displayRotation) }
        var level by remember { mutableFloatStateOf(0f) }
        DisposableEffect(lens) {
            val displays = getSystemService(DisplayManager::class.java)
            fun refreshDisplay() {
                val current = window.decorView.display?.rotation ?: return
                if (current != lens.displayRotation) {
                    rotation = current
                    lens.rotatePreview(current)
                }
            }
            // A 180° turn can leave the screen dimensions and configuration unchanged.
            val listener = object : DisplayManager.DisplayListener {
                override fun onDisplayChanged(displayId: Int) = refreshDisplay()
                override fun onDisplayAdded(displayId: Int) = Unit
                override fun onDisplayRemoved(displayId: Int) = Unit
            }
            displays?.registerDisplayListener(listener, null)
            refreshDisplay()
            lens.open()
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) {
                    shutterKeys.clear()
                    lens.pauseCamera()
                }
                if (event == Lifecycle.Event.ON_RESUME) {
                    refreshDisplay()
                    lens.syncControls()
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                        lens.video.audio = false
                }
            }
            lifecycle.addObserver(observer)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose {
                displays?.unregisterDisplayListener(listener)
                lifecycle.removeObserver(observer)
                lens.close()
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        if (active) {
            DisposableEffect(Unit) {
                val sensor = object: OrientationEventListener(this@MainActivity) {
                    override fun onOrientationChanged(angle: Int) {
                        if (angle < 0) return
                        val quarter = (angle + 45)/90
                        level = (angle-quarter*90).toFloat()
                        rotation = (4-quarter)%4
                    }
                }
                sensor.enable()
                onDispose { sensor.disable() }
            }
            LaunchedEffect(lens, lens.mode) {
                if (lens.mode != Mode.VIDEO) while (true) {
                    // Keep the coach and burst cadence. Only motion needs the intervening frames.
                    if (lens.motionProtection && (lens.mode == Mode.AUTO || lens.mode == Mode.PORTRAIT)) {
                        repeat(2) { delay(200); lens.checkMotion() }
                        delay(200)
                    } else delay(600)
                    lens.analyse()
                }
            }
        }
        CameraScreen(lens,level,active,shoot = { lens.shoot(rotation) })
    }
}
