package io.github.raibowsky.audiobookkit

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlin.math.abs

private val playerColors = darkColorScheme(
    primary = Color(0xFFFFA577),
    onPrimary = Color(0xFF361406),
    background = Color(0xFF18181A),
    onBackground = Color(0xFFFFF9F3),
    surface = Color(0xFF202023),
    surfaceContainerLow = Color(0xFF252527),
    onSurface = Color(0xFFFFF9F3),
    onSurfaceVariant = Color(0xFFD1CCC8),
)

@Composable
internal fun AudioPlayerScreen(onCollapse: () -> Unit, onRead: () -> Unit) {
    val book = Model.audioBook
    val chapter = Model.audioChapter
    if (book == null || chapter == null) {
        LaunchedEffect(Unit) { onCollapse() }
        return
    }
    val view = LocalView.current
    DisposableEffect(view) {
        val bars = (view.context as? Activity)?.window?.let { WindowCompat.getInsetsController(it, view) }
        val lightStatus = bars?.isAppearanceLightStatusBars == true
        val lightNavigation = bars?.isAppearanceLightNavigationBars == true
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            bars?.isAppearanceLightStatusBars = lightStatus
            bars?.isAppearanceLightNavigationBars = lightNavigation
        }
    }
    MaterialTheme(colorScheme = playerColors) {
        Surface(Modifier.fillMaxSize(), color = playerColors.background, contentColor = playerColors.onBackground) {
            AudioPlayerBody(book, chapter, onCollapse, onRead)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioPlayerBody(book: Book, chapter: ChapterMeta, onCollapse: () -> Unit, onRead: () -> Unit) {
    var contents by remember(book.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCollapse) {
                Icon(Icons.Default.KeyboardArrowDown, "收起播放器", Modifier.size(30.dp))
            }
            Text(Model.display(book.title), Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = { Model.endListening(); onCollapse() }) {
                Text("結束聽書")
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            val wide = maxWidth >= 600.dp && maxWidth > maxHeight
            val body = Modifier.widthIn(max = if (wide) 1000.dp else 580.dp).fillMaxSize()
                .padding(horizontal = if (maxWidth < 360.dp) 14.dp else 22.dp)
            val gap = (maxHeight * 0.02f).coerceIn(6.dp, 16.dp)
            val maxControls = maxHeight * 0.72f
            if (wide) {
                Row(body, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Transcript(book, chapter, Modifier.weight(1f).fillMaxHeight())
                    PlayerControls(book, chapter, gap, { contents = true }, onRead, Modifier.weight(1f))
                }
            } else {
                Column(body, horizontalAlignment = Alignment.CenterHorizontally) {
                    Transcript(book, chapter, Modifier.weight(1f).fillMaxWidth())
                    PlayerControls(book, chapter, gap, { contents = true }, onRead, Modifier.heightIn(max = maxControls))
                }
            }
        }
    }
    if (contents) {
        ModalBottomSheet(onDismissRequest = { contents = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxHeight(0.85f)) {
                Text("聽書目錄", Modifier.padding(horizontal = 20.dp), fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                ChapterList(book, onSelect = {
                    contents = false
                    Model.selectAudioChapter(it)
                }, current = Model.audioChapter?.num)
            }
        }
    }
}

@Composable
private fun Transcript(book: Book, chapter: ChapterMeta, modifier: Modifier) {
    val source = Model.audioEntries
    val entries = remember(source) { source.filter { it.text.isNotBlank() } }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        if (entries.isEmpty()) {
            val width = minOf(maxWidth * 0.44f, maxHeight * 0.62f, 152.dp)
            Cover(book, Modifier.width(width).shadow(14.dp, RoundedCornerShape(8.dp)), shelf = true)
        } else {
            val inset = maxHeight * 0.33f
            key(book.id, chapter.num) {
                TranscriptLines(entries, inset)
            }
        }
    }
}

@Composable
private fun TranscriptLines(entries: List<Entry>, inset: Dp) {
    // 在兩句之間保留前一句的高亮，拖曳時間軸或跨章時直接定位到目標。
    val active by remember(entries) {
        derivedStateOf {
            val index = entries.binarySearchBy(Model.audioPosition + 0.001) { it.begin }
            if (index >= 0) index else (-index - 2).coerceAtLeast(0)
        }
    }
    val state = rememberLazyListState(initialFirstVisibleItemIndex = active)
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(state) {
        state.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) follow = false
        }
    }
    LaunchedEffect(active, follow) {
        if (!follow) return@LaunchedEffect
        if (active == state.firstVisibleItemIndex + 1) state.animateScrollToItem(active)
        else state.scrollToItem(active)
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = state, modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = inset, bottom = inset * 2f)
        ) {
            itemsIndexed(entries) { index, entry ->
                val current = index == active
                val text = remember(entry.text, Prefs.traditional) { Model.display(entry.text) }
                Text(text,
                    modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "跳到這一句") {
                        Model.seekAudio(entry.begin)
                        follow = true
                    }.padding(horizontal = 4.dp, vertical = 9.dp),
                    fontSize = 19.sp, lineHeight = 31.sp,
                    color = if (current) playerColors.primary else playerColors.onSurfaceVariant,
                    fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
        if (!follow) {
            Button(onClick = { follow = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 6.dp)) {
                Text("回到目前句")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerControls(
    book: Book, chapter: ChapterMeta, gap: Dp, onContents: () -> Unit, onRead: () -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(gap)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(Model.display(chapter.title), fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("第 ${Model.indexes[book.id].orEmpty().indexOfFirst { it.num == chapter.num } + 1} / ${Model.indexes[book.id].orEmpty().size} 章",
                fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // 自動換章時銷毀上一章的拖曳手勢，避免把舊時間套進新章節。
        key(book.id, chapter.num) { AudioTimeline() }
        TransportButtons()
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = onContents) { Text("目錄") }
            AudioRateButton()
            AudioSleepButton()
            TextButton(onClick = onRead) { Text("邊聽邊讀") }
        }
    }
}

@Composable
private fun AudioTimeline() {
    val duration = Model.audioDuration.takeIf { it.isFinite() && it > 0 } ?: 0.0
    var preview by remember { mutableStateOf<Float?>(null) }
    val position = Model.audioPosition
    val shown = preview?.toDouble() ?: position
    val elapsed = formatTime(shown)
    val total = if (duration > 0.0) formatTime(duration) else "--:--"
    val limit = if (duration > 0.0) duration.toFloat() else 1f
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Slider(
            value = shown.toFloat().coerceIn(0f, limit), enabled = duration > 0,
            onValueChange = { preview = it }, valueRange = 0f..limit,
            onValueChangeFinished = {
                preview?.let { Model.seekAudio(it.toDouble()) }
                preview = null
            },
            colors = SliderDefaults.colors(inactiveTrackColor = colors.primary.copy(alpha = 0.32f)),
            modifier = Modifier.semantics {
                contentDescription = "本章播放進度"
                stateDescription = "$elapsed / $total"
            }
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(elapsed, color = if (preview != null) colors.primary else colors.onSurfaceVariant, fontSize = 13.sp)
            if (preview != null) {
                val delta = shown - position
                Text((if (delta < 0) "倒退 " else "快進 ") + formatTime(abs(delta)), color = colors.primary, fontSize = 13.sp)
            }
            Text(total, color = colors.onSurfaceVariant, fontSize = 13.sp)
        }
    }
}

@Composable
private fun TransportButtons() {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { Model.previousAudioChapter() }, enabled = Model.hasPreviousAudio) {
            Icon(Icons.Default.SkipPrevious, "上一章", Modifier.size(32.dp))
        }
        SkipSeconds(forward = false)
        IconButton(onClick = { Model.togglePlay() }, modifier = Modifier.size(72.dp).background(colors.primary, CircleShape)) {
            if (Playback.isBuffering && Playback.isPlaying) {
                CircularProgressIndicator(Modifier.size(64.dp), color = colors.onPrimary, strokeWidth = 2.dp)
            }
            if (Playback.isPlaying) Icon(Icons.Default.Pause, "暫停", Modifier.size(40.dp), tint = colors.onPrimary)
            else Icon(Icons.Default.PlayArrow, "播放", Modifier.size(40.dp), tint = colors.onPrimary)
        }
        SkipSeconds(forward = true)
        IconButton(onClick = { Model.nextAudioChapter() }, enabled = Model.hasNextAudio) {
            Icon(Icons.Default.SkipNext, "下一章", Modifier.size(32.dp))
        }
    }
}

@Composable
private fun SkipSeconds(forward: Boolean) {
    val seconds = Playback.SKIP_SECONDS
    val label = (if (forward) "快進" else "倒退") + " ${seconds.toInt()} 秒"
    IconButton(onClick = { Playback.skip(if (forward) seconds else -seconds) }) {
        Box(Modifier.clearAndSetSemantics { contentDescription = label }, contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Replay, null, Modifier.size(36.dp).scale(if (forward) -1f else 1f, 1f))
            Text(seconds.toInt().toString(), Modifier.offset(y = 3.dp), fontSize = 10.sp, lineHeight = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
}
