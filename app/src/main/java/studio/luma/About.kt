package studio.luma

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

@Composable
fun AboutButton() {
    var show by remember { mutableStateOf(false) }
    TextButton(onClick = { show = true }) {
        Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text("About Luma")
    }
    if (show) AboutLuma { show = false }
}

@Composable
private fun AboutLuma(dismiss: () -> Unit) {
    val context = LocalContext.current
    val website = stringResource(R.string.website)
    var license by remember { mutableStateOf<String?>(null) }
    val text = remember(license) {
        license?.let { choice ->
            val files = if (choice == "depth") listOf("Depth-LICENSE.txt")
                else listOf("Retouch-NOTICE.txt", "ORT-LICENSE.txt", "Retouch-LICENSE.txt")
            files.joinToString("\n\n") { file -> context.assets.open(file).bufferedReader().use { it.readText() } }
        }
    }
    Dialog(onDismissRequest = { if (license != null) license = null else dismiss() }) {
        Surface(color = Color(0xff18191d), shape = RoundedCornerShape(28.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(remember(license) { androidx.compose.foundation.ScrollState(0) }),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    if (text != null) {
                        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
                    } else {
                        Spacer(Modifier.height(12.dp))
                        Image(painterResource(R.drawable.lens), null, Modifier.size(76.dp))
                        Text(stringResource(R.string.app_title), style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                        Text("Version ${BuildConfig.VERSION_NAME}", color = Color.LightGray,
                            style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider(Modifier.padding(vertical = 20.dp))
                        Credit("Author", stringResource(R.string.author))
                        Credit("Company", stringResource(R.string.company))
                        Text("Website", color = Color.LightGray, style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = {
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://$website")))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, "No browser available", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("$website ↗", textAlign = TextAlign.Center) }
                        HorizontalDivider()
                        TextButton(onClick = { license = "depth" }) {
                            Text("MiDaS v2.1 Small · Intel ISL · MIT License",
                                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                        }
                        TextButton(onClick = { license = "retouch" }) {
                            Text("Adaptive Retouch · ONNX Runtime",
                                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                        }
                    }
                }
                Button(onClick = { if (license != null) license = null else dismiss() },
                    modifier = Modifier.fillMaxWidth()) { Text(if (license != null) "Back" else "Done") }
            }
        }
    }
}

@Composable
private fun Credit(label: String, value: String) {
    Text(label, color = Color.LightGray, style = MaterialTheme.typography.labelMedium)
    SelectionContainer {
        Text(value, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
    Spacer(Modifier.height(16.dp))
}
