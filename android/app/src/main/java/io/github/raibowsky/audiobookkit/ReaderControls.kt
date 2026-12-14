package io.github.raibowsky.audiobookkit

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private val keyHeight = 52.dp
private val navHeight = 64.dp
private val dockGap = 6.dp
private val trackHeight = 48.dp

/** 底欄與浮動鍵共用同一個安全區。捲動、翻頁和跟讀都只使用底欄上方的空間。 */
@Composable
internal fun ReaderControls(
    theme: ReaderTheme,
    chrome: Boolean,
    onContents: () -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
    reading: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(theme.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val expanded = chrome || !Prefs.toolbarFolded
        val narrow = maxWidth < 368.dp
        val edge = if (narrow) 4.dp else 8.dp
        val compactPlay = !expanded && Model.hasAudio
        val pillWidth = (if (narrow) 96.dp else 106.dp) + if (compactPlay) 48.dp else 0.dp
        val position = Prefs.floatPosition
        val parked = Prefs.floatVisible && position.docked
        val timeline = expanded && !Prefs.textOnly
        val split = timeline && Model.hasAudio && !Model.followingAudio
        val dockHeight = (if (expanded) navHeight else 0.dp) +
            (if (timeline) trackHeight else 0.dp) + (if (split) trackHeight else 0.dp)
        // 暫時叫出的選單覆在正文上，收起時才不會重建分頁、吃掉第一次滑動。
        val reserved = when {
            !Prefs.toolbarFolded -> dockHeight
            parked -> navHeight
            else -> 0.dp
        }
        val density = LocalDensity.current
        val rowGap = if (narrow) 2.dp else 6.dp
        val slot = if (parked) pillWidth + rowGap else 0.dp
        val showDetails = chrome && maxHeight - dockHeight >= 160.dp

        Box(Modifier.fillMaxSize().padding(bottom = reserved)) { reading() }
        if (chrome) ReaderTopBar(theme)
        if (expanded) {
            Column(Modifier.align(Alignment.BottomCenter)) {
                if (showDetails) ReaderExtraTools(theme)
                Column(Modifier.fillMaxWidth().background(theme.bar)) {
                    if (split) {
                        Row(Modifier.fillMaxWidth().height(trackHeight), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { Model.goToAudio(); onDismiss() }, modifier = Modifier.weight(1f)) { Text("回到朗讀") }
                            TextButton(onClick = { Model.listenHere(); onDismiss() }, modifier = Modifier.weight(1f),
                                enabled = Model.textState == TextState.Loaded) { Text("從這裡聽") }
                        }
                    }
                    if (timeline) AudioTimeline(theme)
                    Row(Modifier.fillMaxWidth().height(navHeight).padding(
                        start = edge + if (position.x < 0.5f) slot else 0.dp,
                        end = edge + if (position.x >= 0.5f) slot else 0.dp
                    ), verticalAlignment = Alignment.CenterVertically) {
                        NavAction("目錄", theme, onContents) { Icon(Icons.Default.Menu, null) }
                        NavAction("上一章", theme, { Model.previousChapter() }, Model.hasPrevious) {
                            Icon(Icons.Default.ChevronLeft, null)
                        }
                        if (!Prefs.textOnly) {
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { PlayButton(theme) }
                        }
                        NavAction("下一章", theme, { Model.nextChapter() }, Model.hasNext) {
                            Icon(Icons.Default.ChevronRight, null)
                        }
                        NavAction("設定", theme, onSettings) { Icon(Icons.Default.Tune, null) }
                    }
                }
            }
        }

        if (Prefs.floatVisible) {
            val bounds = with(density) {
                FloatBounds(
                    constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(),
                    pillWidth.toPx(), keyHeight.toPx(), edge.toPx(), dockGap.toPx(), dockGap.toPx(),
                    constraints.maxHeight - (dockHeight + if (showDetails) 56.dp else 0.dp).toPx() - dockGap.toPx(),
                    (keyHeight / 2).toPx(), 76.dp.toPx(),
                )
            }
            FloatingSwitch(theme, bounds, expanded, compactPlay, chrome, onDismiss)
        }
    }
}

@Composable
private fun RowScope.NavAction(
    label: String, theme: ReaderTheme, onClick: () -> Unit, enabled: Boolean = true, icon: @Composable () -> Unit,
) {
    val color = theme.fg.copy(alpha = if (enabled) 1f else .36f)
    CompositionLocalProvider(LocalContentColor provides color) {
        Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            icon()
            Text(label, fontSize = 11.sp, lineHeight = 16.sp, maxLines = 1, color = color)
        }
    }
}

@Composable
private fun PlayButton(theme: ReaderTheme) {
    val enabled = Model.hasAudio || Model.textState == TextState.Loaded
    val accent = if (theme.dark) Color(0xFFFFB564) else Color(0xFF9C490A)
    IconButton(onClick = { Model.togglePlay() }, enabled = enabled) {
        Box(Modifier.size(42.dp).background(accent, CircleShape), contentAlignment = Alignment.Center) {
            if (Playback.isBuffering && Playback.isPlaying) {
                CircularProgressIndicator(Modifier.size(30.dp), color = theme.bg.copy(alpha = .5f), strokeWidth = 2.dp)
            }
            Icon(if (Playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                if (Playback.isPlaying) "暫停" else "播放", tint = theme.bg)
        }
    }
}

/** 瀏覽其他章時，這條進度列仍然控制正在朗讀的章節。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioTimeline(theme: ReaderTheme) {
    val audio = Model.hasAudio
    val book = Model.audioBook
    val duration = (if (audio) Model.audioDuration else Model.readingDuration).toFloat().coerceAtLeast(0f)
    val chapter = if (audio) Model.audioChapter else Model.currentChapter
    var preview by remember(audio, book?.id, chapter?.num) { mutableStateOf<Float?>(null) }
    val value = (preview ?: (if (audio) Model.audioPosition else Model.currentPosition).toFloat()).coerceIn(0f, duration)
    val accent = if (theme.dark) Color(0xFFFFB564) else Color(0xFF9C490A)
    Row(Modifier.fillMaxWidth().height(trackHeight).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (audio && book != null) {
            IconButton(onClick = Model::openPlayer, modifier = Modifier.semantics { contentDescription = "開啟聽書播放器" }) {
                if (Model.covers[book.id] != null) {
                    Box(Modifier.size(34.dp).clip(CircleShape)) { Cover(book, Modifier.fillMaxWidth()) }
                } else Icon(Icons.Default.Headphones, null, tint = theme.fg)
            }
        }
        Text(formatTime(value.toDouble()), fontSize = 11.sp, color = theme.fg)
        Slider(value = value, onValueChange = { preview = it },
            onValueChangeFinished = {
                preview?.let { if (audio) Model.seekAudio(it.toDouble()) else Model.seek(it.toDouble()) }
                preview = null
            },
            valueRange = 0f..duration.coerceAtLeast(0.1f), enabled = duration > 0f,
            thumb = { Box(Modifier.size(16.dp).background(accent, CircleShape)) },
            track = {
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape)
                    .background(theme.fg.copy(alpha = .14f))) {
                    Box(Modifier.fillMaxWidth(value / duration.coerceAtLeast(0.1f)).fillMaxHeight().background(accent))
                }
            },
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp))
        Text(formatTime(duration.toDouble()), fontSize = 11.sp, color = theme.fg)
        if (audio) IconButton(onClick = Model::endListening) {
            Icon(Icons.Default.Close, "結束聽書", tint = theme.fg)
        }
    }
}

/** 手指按住時只改畫面上的座標，放手才儲存。旋轉、收合和展開都不改寫原位置。 */
@Composable
private fun FloatingSwitch(
    theme: ReaderTheme,
    bounds: FloatBounds,
    expanded: Boolean,
    compactPlay: Boolean,
    chrome: Boolean,
    onDismiss: () -> Unit,
) {
    val position = Prefs.floatPosition
    // 停靠時位於工具列的保留格。自由移動時以整個安全區為基準，僅顯示時避開工具列。
    val target = if (position.docked) bounds.copy(dockTop = bounds.height - bounds.bottom).place(position)
    else {
        val point = bounds.place(position)
        val minTop = if (chrome) with(LocalDensity.current) { 60.dp.toPx() } else bounds.top
        point.copy(y = point.y.coerceAtLeast(minOf(minTop, (bounds.dockTop - bounds.pillHeight).coerceAtLeast(0f))))
    }
    var at by remember(bounds) { mutableStateOf(target) }
    var dragging by remember(bounds) { mutableStateOf(false) }
    LaunchedEffect(target, dragging, bounds) {
        if (dragging || at == target) return@LaunchedEffect
        val from = at
        animate(0f, 1f, animationSpec = tween(150)) { t, _ ->
            at = FloatPoint(from.x + (target.x - from.x) * t, from.y + (target.y - from.y) * t)
        }
    }
    val density = LocalDensity.current
    val accent = if (theme.dark) Color(0xFFFFBD75) else Color(0xFF944102)
    val surface = if (theme.dark) Color(0xFF303134) else Color(0xFFFFFCF5)
    val tint = if (theme.dark) Color(0xFF47372A) else Color(0xFFFFE5C5)
    Row(
        Modifier.absoluteOffset { IntOffset(at.x.roundToInt(), at.y.roundToInt()) }
            .size(with(density) { bounds.pillWidth.toDp() }, keyHeight)
            .shadow(if (dragging) 9.dp else 3.dp, CircleShape)
            .clip(CircleShape).background(surface).border(1.dp, theme.fg.copy(alpha = 0.14f), CircleShape)
            .pointerInput(bounds) {
                detectDragGestures(
                    onDragStart = { dragging = true },
                    onDragCancel = { dragging = false },
                    onDragEnd = {
                        Prefs.updateFloatPosition(bounds.drop(at.x, at.y))
                        dragging = false
                    }
                ) { change, delta ->
                    change.consume()
                    at = bounds.clamp(at.x + delta.x, at.y + delta.y)
                }
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        val pure = Prefs.textOnly
        Column(Modifier.weight(1f).fillMaxHeight().clip(CircleShape).background(tint)
            .clickable(role = Role.Button, onClickLabel = if (pure) "切換到聽書" else "停止朗讀並切換到純閱讀") {
                Model.setTextOnly(!pure)
                onDismiss()
            }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(if (pure) Icons.Default.Headphones else Icons.AutoMirrored.Filled.MenuBook, null,
                modifier = Modifier.size(21.dp), tint = accent)
            Text(if (pure) "聽書" else "純閱讀", maxLines = 1, fontSize = 11.sp, lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold, color = accent)
        }
        if (compactPlay) PlayButton(theme)
        IconButton(onClick = {
            Prefs.updateToolbarFolded(expanded)
            onDismiss()
        }) {
            Icon(if (expanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                if (expanded) "收起工具列" else "展開工具列", tint = theme.fg)
        }
    }
}
