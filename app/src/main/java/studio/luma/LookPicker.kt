package studio.luma

import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

private enum class EditTab(val label: String) { STYLES("Styles"), RETOUCH("Retouch"), FILTERS("Filters") }

private data class RenderedLook(
    val look: Look, val image: ImageBitmap, val face: String, val filter: String, val balance: String
)

private fun Bitmap.scaledTo(limit: Int): Bitmap {
    val longest = maxOf(width, height)
    if (longest <= limit) return this
    val ratio = limit.toFloat() / longest
    return Bitmap.createScaledBitmap(this, (width * ratio).roundToInt().coerceAtLeast(1),
        (height * ratio).roundToInt().coerceAtLeast(1), true)
}

private class LookFrames {
    var original by mutableStateOf<ImageBitmap?>(null)
    var current by mutableStateOf<RenderedLook?>(null)
    var failed by mutableStateOf(false)
    val thumbnails = mutableStateMapOf<Look, ImageBitmap>()
}

private fun EditTab.previews(): List<Look> = when (this) {
    EditTab.STYLES -> PhotoStyle.entries.map { Look(style = it, strength = 1f) }
    EditTab.FILTERS -> PhotoFilter.entries.map { Look(strength = 0f, filter = it, filterStrength = 1f) }
    EditTab.RETOUCH -> emptyList()
}

// One frozen source and one engine per editor. A queued slider update runs
// between thumbnails. Conflation drops stale slider values during a drag.
@Composable
private fun rememberFrames(source: Bitmap?, soft: SoftPreview?, choice: () -> Look, page: () -> EditTab): LookFrames {
    val context = LocalContext.current.applicationContext
    val frames = remember(source, soft) { LookFrames() }
    val currentChoice by rememberUpdatedState(choice)
    val currentPage by rememberUpdatedState(page)
    LaunchedEffect(source, soft) {
        if (source == null) return@LaunchedEffect
        try {
            val original = withContext(Dispatchers.Default) {
                val small = source.scaledTo(640)
                if (small.config == Bitmap.Config.HARDWARE)
                    checkNotNull(small.copy(Bitmap.Config.ARGB_8888, false)) else small
            }
            frames.original = original.asImageBitmap()
            val bitmap = withContext(Dispatchers.Default) { soft?.prepare(context, original) ?: original }
            // A new edit enables enhanced copies. Reset alone preserves the previous setting.
            val unstyled = if (soft?.enhanced == false) original else bitmap
            val engine = withContext(Dispatchers.Default) { EditPreview(context, bitmap) }
            val lock = Mutex()
            coroutineScope {
                launch {
                    snapshotFlow { currentChoice() }.conflate().collect { look ->
                        frames.current = lock.withLock {
                            withContext(Dispatchers.Default) {
                                val output = if (look.hasEdits) engine.render(look) else unstyled
                                RenderedLook(look, output.asImageBitmap(),
                                    face = if (look.hasRetouch) engine.faceStatus() else "",
                                    filter = if (look.filter == PhotoFilter.AUTO && look.hasFilter)
                                        engine.filterStatus() else "",
                                    balance = if (look.hasBalance) engine.balanceStatus() else "")
                            }
                        }
                    }
                }
                snapshotFlow {
                    currentPage() to currentChoice().let { it.filter == PhotoFilter.AUTO && it.hasFilter }
                }.collectLatest { (tab, autoEnabled) ->
                    for (preset in tab.previews()) {
                        // Auto checks for faces. Simply browsing the grid should not start detection.
                        if (preset.filter == PhotoFilter.AUTO && !autoEnabled) continue
                        if (preset in frames.thumbnails) continue
                        frames.thumbnails[preset] = lock.withLock {
                            withContext(Dispatchers.Default) {
                                val rendered = if (preset.hasEdits) engine.render(preset) else unstyled
                                val thumb = rendered.scaledTo(160)
                                if (preset.hasEdits && thumb !== rendered) rendered.recycle()
                                thumb.asImageBitmap()
                            }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            if (failure !is Exception && failure !is OutOfMemoryError && failure !is LinkageError) throw failure
            frames.failed = true
        }
    }
    return frames
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LookPicker(
    initial: Look, source: Bitmap?, editing: Boolean = false, soft: SoftPreview? = null,
    close: () -> Unit, apply: (Look) -> Unit
) {
    var choice by remember(initial) { mutableStateOf(initial.normalized()) }
    var page by remember { mutableStateOf(EditTab.STYLES) }
    var compare by remember { mutableStateOf(false) }
    val scroll = key(page) { rememberScrollState() }
    val frames = rememberFrames(source, if (editing) null else soft, { choice }, { page })
    fun change(next: Look) {
        compare = false
        choice = next
    }
    val window = LocalConfiguration.current
    ModalBottomSheet(
        onDismissRequest = close,
        sheetMaxWidth = if (window.screenWidthDp > window.screenHeightDp) 960.dp else 640.dp,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xff111113), contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(Modifier.padding(top = 10.dp, bottom = 4.dp).size(38.dp, 5.dp)
                .background(Color(0xff56565b), CircleShape))
        }
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().fillMaxHeight(.97f).safeDrawingPadding()
            .padding(horizontal = 16.dp)) {
            val wide = maxWidth >= 420.dp && maxWidth > maxHeight
            val title = if (editing) "Edit photo" else "Camera looks"
            val save: @Composable (Modifier) -> Unit = { modifier ->
                Button(onClick = { apply(choice) }, enabled = !editing || choice.hasEdits,
                    modifier = modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = gold, contentColor = Color.Black,
                        disabledContainerColor = Color(0xff353537), disabledContentColor = Color.LightGray)) {
                    Text(if (editing) "Save copy" else "Apply", fontWeight = FontWeight.SemiBold)
                }
            }
            // Keep every action reachable without scrolling past the preview on short screens.
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f).semantics { heading() }, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { change(Look(strength = 0f)) }) { Text("Reset", color = gold) }
                    if (wide) {
                        TextButton(onClick = close) { Text("Cancel", color = Color.White) }
                        save(Modifier.padding(start = 8.dp))
                    }
                }
                if (wide && source != null) {
                    Row(Modifier.fillMaxWidth().weight(1f).padding(top = 4.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Comparison(frames, choice, compare, { compare = it }, Modifier.weight(1f).fillMaxHeight())
                        EditControls(page, { page = it }, choice, ::change, frames, scroll,
                            Modifier.weight(1.1f).fillMaxHeight())
                    }
                } else {
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                        val previewHeight = (maxHeight * .42f).coerceAtMost(372.dp)
                        Column(Modifier.fillMaxSize()) {
                            if (source != null) {
                                Comparison(frames, choice, compare, { compare = it },
                                    Modifier.fillMaxWidth().height(previewHeight))
                            } else {
                                Text("Preview unavailable", color = Color.LightGray, fontSize = 13.sp)
                            }
                            EditControls(page, { page = it }, choice, ::change, frames, scroll,
                                Modifier.fillMaxWidth().weight(1f))
                        }
                    }
                }
                if (!wide) {
                    HorizontalDivider(color = Color(0xff343438))
                    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(onClick = close) { Text("Cancel", color = Color.White) }
                        save(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun Comparison(
    frames: LookFrames, choice: Look, original: Boolean, toggle: (Boolean) -> Unit, modifier: Modifier
) {
    val current = frames.current
    val picture = if (original || frames.failed) frames.original else current?.image ?: frames.original
    Box(modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xff050506)), contentAlignment = Alignment.Center) {
        if (picture != null) {
            Image(picture, if (original) "Original preview" else "Combined preview",
                Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
        if (frames.failed) {
            Text("Preview unavailable", Modifier.background(panel, CircleShape).padding(10.dp),
                color = Color.White, fontSize = 13.sp)
        } else {
            if (!original && current?.look != choice) {
                CircularProgressIndicator(Modifier.align(Alignment.TopStart).padding(12.dp).size(19.dp),
                    color = gold, strokeWidth = 2.dp)
            }
            Box(Modifier.align(Alignment.BottomEnd).padding(4.dp).heightIn(min = 48.dp)
                .toggleable(original, role = Role.Checkbox, onValueChange = toggle), contentAlignment = Alignment.Center) {
                Text("Original", Modifier.padding(horizontal = 5.dp).background(
                    if (original) gold else Color(0xd6222225), CircleShape).padding(horizontal = 14.dp, vertical = 7.dp),
                    color = if (original) Color.Black else Color.White, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun EditControls(
    page: EditTab, selectPage: (EditTab) -> Unit, choice: Look, change: (Look) -> Unit,
    frames: LookFrames, scroll: ScrollState, modifier: Modifier
) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(vertical = 7.dp)
            .background(Color(0xff27272b), CircleShape).padding(3.dp).selectableGroup()) {
            for (tab in EditTab.entries) {
                val selected = tab == page
                Box(Modifier.weight(1f).heightIn(min = 44.dp).clip(CircleShape)
                    .background(if (selected) gold else Color.Transparent)
                    .selectable(selected, role = Role.Tab) { selectPage(tab) }, contentAlignment = Alignment.Center) {
                    Text(tab.label, color = if (selected) Color.Black else Color.White,
                        fontWeight = FontWeight.SemiBold, fontSize = 14.sp, textAlign = TextAlign.Center)
                }
            }
        }
        val status = frames.current?.takeIf { it.look == choice }
        key(page) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(bottom = 10.dp)) {
                when (page) {
                    EditTab.STYLES -> {
                        Strength("Style strength", choice.strength) { change(choice.copy(strength = it)) }
                        Presets(page, choice, frames) { preset ->
                            change(choice.copy(style = preset.style, strength = choice.strength.takeIf { it > 0f } ?: .75f))
                        }
                    }
                    EditTab.RETOUCH -> {
                        Strength("Auto balance", choice.balance) { change(choice.copy(balance = it)) }
                        CorrectionNote(status?.balance, "Adjusts light and white balance on device without scanning faces.")
                        HorizontalDivider(Modifier.padding(vertical = 9.dp), color = Color(0xff343438))
                        Strength("Face retouch", choice.retouch) { change(choice.copy(retouch = it)) }
                        CorrectionNote(status?.face, "Softens skin while preserving texture. Face detection runs offline.")
                        if (choice.hasRetouch) {
                            TextButton(onClick = { change(choice.copy(retouch = 0f)) }) {
                                Text("Turn off retouch", color = gold)
                            }
                        }
                    }
                    EditTab.FILTERS -> {
                        if (choice.filter != PhotoFilter.NONE) {
                            Strength("Filter intensity", choice.filterStrength) { change(choice.copy(filterStrength = it)) }
                            status?.filter?.takeIf(String::isNotBlank)?.let { Notice(it) }
                        } else {
                            Text("Auto picks a filter for the scene.", Modifier.padding(vertical = 8.dp),
                                color = Color.LightGray, fontSize = 13.sp)
                        }
                        Presets(page, choice, frames) { preset ->
                            change(choice.copy(filter = preset.filter,
                                filterStrength = choice.filterStrength.takeIf { it > 0f } ?: .65f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CorrectionNote(status: String?, hint: String) {
    val active = !status.isNullOrBlank()
    Text(if (active) status.orEmpty() else hint,
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = if (active) gold else Color.LightGray, fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable
private fun Notice(text: String) {
    Text(text, Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = gold, fontSize = 13.sp, lineHeight = 18.sp)
}

@Composable
private fun Strength(label: String, value: Float, change: (Float) -> Unit) {
    val amount = if (value == 0f) "Off" else "${(value * 100).roundToInt().coerceAtLeast(1)}%"
    Row(Modifier.fillMaxWidth().padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium, fontSize = 14.sp)
        Text(amount, color = gold, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
    CameraSlider(value, change, Modifier.semantics { contentDescription = label; stateDescription = amount })
}

@Composable
private fun Presets(tab: EditTab, choice: Look, frames: LookFrames, select: (Look) -> Unit) {
    val styles = tab == EditTab.STYLES
    val presets = remember(tab) { tab.previews() }
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (group in presets.chunked(3)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (preset in group) {
                    val selected = if (styles) choice.hasStyle && choice.style == preset.style
                        else if (choice.hasFilter) choice.filter == preset.filter else preset.filter == PhotoFilter.NONE
                    val title = if (styles) preset.style.title else preset.filter.title
                    val auto = preset.filter == PhotoFilter.AUTO
                    val thumb = frames.thumbnails[preset] ?: if (auto) frames.thumbnails[presets.first()] else null
                    Column(Modifier.weight(1f).clip(shape)
                        .selectable(selected, role = Role.RadioButton) { select(preset) },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().aspectRatio(if (styles) 1.45f else 1.85f).clip(shape)
                            .background(Color(0xff27272b))
                            .then(if (selected) Modifier.border(2.dp, gold, shape) else Modifier),
                            contentAlignment = Alignment.Center) {
                            if (thumb != null) {
                                Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            } else {
                                Text(title.take(1), color = if (selected) gold else Color.LightGray,
                                    fontSize = 22.sp, fontWeight = FontWeight.Medium)
                            }
                            if (auto) {
                                Text("✦", Modifier.align(Alignment.TopEnd).padding(5.dp)
                                    .background(panel, CircleShape).padding(horizontal = 6.dp),
                                    color = gold, fontSize = 15.sp)
                            }
                        }
                        Text(title, Modifier.padding(vertical = 5.dp), textAlign = TextAlign.Center,
                            color = if (selected) gold else Color.White, fontWeight = FontWeight.Medium,
                            fontSize = 13.sp, lineHeight = 16.sp)
                    }
                }
            }
        }
    }
}
