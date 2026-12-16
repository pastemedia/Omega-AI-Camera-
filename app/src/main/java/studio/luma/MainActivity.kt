package studio.luma

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay

val gold = Color(0xffffd16d)
val panel = Color(0xca121318)

class MainActivity: ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary=gold,background=Color.Black)) {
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
            Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(32.dp),verticalArrangement=Arrangement.Center,
                horizontalAlignment=Alignment.CenterHorizontally) {
                Image(androidx.compose.ui.res.painterResource(R.drawable.lens),null,Modifier.size(96.dp))
                Text("L U M A",style=MaterialTheme.typography.headlineLarge)
                Text(androidx.compose.ui.res.stringResource(R.string.company), color = gold, textAlign = TextAlign.Center)
                Text("Allow camera access to take photos. Face detection and portrait processing run on your phone.",
                    Modifier.padding(vertical=24.dp),textAlign=TextAlign.Center)
                Button(onClick={
                    if (attempted && !shouldShowRequestPermissionRationale(permission))
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:$packageName")))
                    else request.launch(permission)
                }) { Text(if (attempted && !shouldShowRequestPermissionRationale(permission)) "Open settings" else "Allow camera") }
                AboutButton()
            }
            return
        }
        val lens = remember { Lens(this) }
        var rotation by remember { mutableIntStateOf(android.view.Surface.ROTATION_0) }
        var level by remember { mutableFloatStateOf(0f) }
        DisposableEffect(lens) {
            lens.open()
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { lens.close(); window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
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
            LaunchedEffect(lens) {
                while (true) { delay(600); lens.analyse() }
            }
        }
        CameraScreen(lens,level) { lens.shoot(rotation) }
    }
}
