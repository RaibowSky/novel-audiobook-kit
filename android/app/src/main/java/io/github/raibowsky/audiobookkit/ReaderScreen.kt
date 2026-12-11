package io.github.raibowsky.audiobookkit

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

data class ReaderTheme(val key: String, val name: String, val bg: Color, val fg: Color, val highlight: Color, val bar: Color, val dark: Boolean)

val readerThemes = listOf(
    ReaderTheme("paper", "米黃", Color(0xFFF5EDD9), Color(0xFF33291C), Color(0x8CFAC76B), Color(0xFFFAF7F2), false),
    ReaderTheme("white", "純白", Color(0xFFFCFCFA), Color(0xFF212124), Color(0x8CFFD666), Color(0xFFFAF7F2), false),
    ReaderTheme("green", "護眼", Color(0xFFCCE8CF), Color(0xFF1F3321), Color(0x99FADB73), Color(0xFFFAF7F2), false),
    ReaderTheme("gray", "深灰", Color(0xFF2B2E33), Color(0xFFC7C9CC), Color(0x66D98C33), Color(0xFF1C1C21), true),
    ReaderTheme("black", "夜間", Color(0xFF0A0A0D), Color(0xFF8C8F94), Color(0x61BF7326), Color(0xFF1C1C21), true),
)

private const val INDENT = "　　"

/** 捲動相關的即時數值。放在一般物件裡，捲動途中更新才不會觸發重畫。 */
private class ReaderMetrics {
    var viewport = 0
    var padTop = 0f
    var manualUntil = 0L
    var ready = false
    val tops = HashMap<Int, Float>()
    val bottoms = HashMap<Int, Float>()
    /** 接在本章後面的下一章段落位置 */
    val nextTops = HashMap<Int, Float>()
    val nextBottoms = HashMap<Int, Float>()
    val prevTops = HashMap<Int, Float>()
    val prevBottoms = HashMap<Int, Float>()
    /** 讀者自己動過畫面（拖動或點擊捲動）之後，才把捲動位置當成閱讀進度 */
    var touched = false
    /** 每一段的排版結果，點兩下時用來找出點到的是哪一句 */
    val layouts = HashMap<String, TextLayoutResult>()
}

/** 找出畫面座標 (x, y) 落在哪一段的哪一句。 */
private fun findSentence(metrics: ReaderMetrics, list: List<Paragraph>, section: String, x: Float, y: Float): Sentence? {
    val tops = when (section) { "n" -> metrics.nextTops; "p" -> metrics.prevTops; else -> metrics.tops }
    val bottoms = when (section) { "n" -> metrics.nextBottoms; "p" -> metrics.prevBottoms; else -> metrics.bottoms }
    val id = tops.entries.firstOrNull { y >= it.value && y <= (bottoms[it.key] ?: 0f) }?.key ?: return null
    val paragraph = list.firstOrNull { it.id == id } ?: return null
    val layout = metrics.layouts[section + id] ?: return paragraph.sentences.firstOrNull()
    var offset = layout.getOffsetForPosition(Offset(x, y - tops.getValue(id))) - (if (paragraph.isTitle) 0 else INDENT.length)
    for (sentence in paragraph.sentences) {
        if (offset < sentence.display.length) return sentence
        offset -= sentence.display.length
    }
    return paragraph.sentences.lastOrNull()
}

/** 沉浸式閱讀器：點畫面中央叫出工具列，點下方／上方捲一頁；聽書時跟著朗讀位置高亮。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen() {
    val theme = readerThemes.firstOrNull { it.key == Prefs.theme } ?: readerThemes[0]
    var chrome by remember { mutableStateOf(false) }
    var sheet by remember { mutableIntStateOf(0) }   // 1 = 閱讀設定，2 = 目錄
    var menuParagraph by remember { mutableStateOf<Paragraph?>(null) }
    var reportTarget by remember { mutableStateOf<Sentence?>(null) }

    val view = LocalView.current
    val activity = view.context as? Activity
    val systemDark = isSystemInDarkTheme()
    DisposableEffect(theme.dark, Prefs.brightness) {
        val window = activity?.window
        if (window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            window.attributes = window.attributes.apply { screenBrightness = Prefs.brightness }
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !theme.dark
        }
        onDispose {
            if (window != null) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                window.attributes = window.attributes.apply { screenBrightness = -1f }
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !systemDark
            }
        }
    }

    val colors = if (theme.dark) darkColorScheme(primary = Color(0xFFE0A064), surface = theme.bar, surfaceContainerLow = theme.bar)
    else lightColorScheme(primary = Color(0xFF9A5A22), surface = theme.bar, surfaceContainerLow = theme.bar)
    MaterialTheme(colorScheme = colors) {
        Box(Modifier.fillMaxSize().background(theme.bg)) {
            when (Model.textState) {
                TextState.Loaded -> ReaderText(theme, onCenterTap = { chrome = !chrome }, onLongPress = { menuParagraph = it })
                TextState.Failed -> Column(Modifier.fillMaxSize().clickable { chrome = !chrome }, Arrangement.Center, Alignment.CenterHorizontally) {
                    Text(Model.textError, color = theme.fg)
                    OutlinedButton(onClick = { Model.reloadText() }, modifier = Modifier.padding(top = 14.dp)) { Text("重試") }
                }
                else -> Box(Modifier.fillMaxSize().clickable { chrome = !chrome }, Alignment.Center) { CircularProgressIndicator() }
            }
            AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter), enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) { ReaderTopBar(theme) }
            AnimatedVisibility(chrome, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
                ReaderBottomBar(theme, onContents = { sheet = 2 }, onSettings = { sheet = 1 })
            }
        }

        if (sheet == 1) {
            ModalBottomSheet(onDismissRequest = { sheet = 0 }) { ReaderSettings() }
        }
        if (sheet == 2) {
            val book = Model.book
            if (book != null) {
                ModalBottomSheet(onDismissRequest = { sheet = 0 }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                    ContentsTabs(book, Modifier.fillMaxHeight(0.85f),
                        onChapter = { sheet = 0; Model.open(book, num = it, autoplay = Playback.isPlaying) },
                        onBookmark = { sheet = 0; Model.open(book, num = it.num, position = it.pos, autoplay = Playback.isPlaying) })
                }
            }
        }
        menuParagraph?.let { paragraph -> ParagraphMenu(paragraph, onDismiss = { menuParagraph = null }, onReport = { reportTarget = it }) }
        reportTarget?.let { target ->
            var note by remember(target) { mutableStateOf("") }
            AlertDialog(onDismissRequest = { reportTarget = null }, title = { Text("回報這一句的問題") },
                text = {
                    Column {
                        Text(target.display, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        OutlinedTextField(note, { note = it }, placeholder = { Text("例如：唸錯、斷掉、雜音（可留空）") }, modifier = Modifier.padding(top = 10.dp))
                    }
                },
                confirmButton = { TextButton(onClick = { Model.toggleReport(target, note); reportTarget = null }) { Text("送出") } },
                dismissButton = { TextButton(onClick = { reportTarget = null }) { Text("取消") } })
        }
    }
}

@Composable
private fun ReaderText(theme: ReaderTheme, onCenterTap: () -> Unit, onLongPress: (Paragraph) -> Unit) {
    val token = Model.contentToken
    val paragraphs = Model.paragraphs
    val scroll = remember(token) { ScrollState(0) }
    val metrics = remember(token) { ReaderMetrics() }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val statusTop = WindowInsets.statusBars.getTop(density)
    metrics.padTop = statusTop + with(density) { 30.dp.toPx() }

    // 新的一章：先捲到上次的位置，定位完成後才開始把捲動當成閱讀進度
    // 定位好之前先不顯示，避免先閃一下章首再跳過去
    var shown by remember(token) { mutableStateOf(false) }
    LaunchedEffect(token) {
        val anchor = Model.anchor.also { Model.anchor = null }
        val start = anchor?.first ?: Model.resumeParagraph() ?: Model.startParagraph
        if (start != null) {
            var tries = 0
            while (metrics.tops[start] == null && tries < 90) { withFrameNanos { }; tries++ }
            metrics.tops[start]?.let {
                // 看書時換章：同一段、同一個段內位置，畫面完全不動
                val target = if (anchor != null) it + anchor.second - statusTop else it - metrics.padTop
                scroll.scrollTo(target.toInt().coerceIn(0, scroll.maxValue))
            }
            if (anchor != null) metrics.touched = true
        }
        shown = true
        delay(500)
        metrics.ready = true
    }
    // 讀者自己拖動之後，暫時不讓「跟讀」把畫面拉回朗讀位置
    LaunchedEffect(token) {
        scroll.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) { metrics.manualUntil = System.currentTimeMillis() + 8000; metrics.touched = true }
        }
    }
    // 捲動停下來半秒後才把「畫面最上面那一段」記成閱讀進度
    LaunchedEffect(token) {
        snapshotFlow { scroll.value }.collectLatest { y ->
            delay(500)
            if (!metrics.ready || !metrics.touched) return@collectLatest
            val inPrev = metrics.prevBottoms.filter { it.value > y + statusTop }.keys.minOrNull()
            if (inPrev != null) {
                val delta = y + statusTop - (metrics.prevTops[inPrev] ?: 0f)
                Model.prevParagraphs.firstOrNull { it.id == inPrev }?.let { Model.readIntoPrevious(it, delta) }
                return@collectLatest
            }
            val inNext = metrics.nextBottoms.filter { it.value > y + statusTop }.keys.minOrNull()
            val nextStart = metrics.nextTops.values.minOrNull()
            if (inNext != null && nextStart != null && y + statusTop >= nextStart) {
                val delta = y + statusTop - (metrics.nextTops[inNext] ?: 0f)
                Model.nextParagraphs.firstOrNull { it.id == inNext }?.let { Model.readIntoNext(it, delta) }
                return@collectLatest
            }
            metrics.bottoms.filter { it.value > y + statusTop }.keys.minOrNull()?.let { Model.readerMoved(it) }
        }
    }
    val active = Model.activeEntryId
    LaunchedEffect(active, token) {
        if (!Prefs.autoFollow || !Playback.isPlaying || System.currentTimeMillis() < metrics.manualUntil) return@LaunchedEffect
        val top = Model.paragraphId(active)?.let { metrics.tops[it] } ?: return@LaunchedEffect
        scroll.animateScrollTo((top - metrics.viewport * 0.4f).toInt().coerceIn(0, scroll.maxValue), tween(350))
    }

    val fontSize = Prefs.fontSize
    val spacing = Prefs.lineSpacing
    val nextParagraphs = Model.nextParagraphs
    val prevParagraphs = Model.prevParagraphs
    val sidePad = with(density) { 22.dp.toPx() }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = if (shown) 1f else 0f }.onSizeChanged { metrics.viewport = it.height }.verticalScroll(scroll)
        .pointerInput(token) {
            detectTapGestures(
                onDoubleTap = { at ->
                    val x = at.x - sidePad
                    findSentence(metrics, paragraphs, "c", x, at.y)?.let { Model.playEntry(it.entry, 0) }
                        ?: findSentence(metrics, nextParagraphs, "n", x, at.y)?.let { Model.playEntry(it.entry, 1) }
                        ?: findSentence(metrics, prevParagraphs, "p", x, at.y)?.let { Model.playEntry(it.entry, -1) }
                },
                onLongPress = { at ->
                    val id = metrics.tops.entries.firstOrNull { at.y >= it.value && at.y <= (metrics.bottoms[it.key] ?: 0f) }?.key
                    paragraphs.firstOrNull { it.id == id }?.let(onLongPress)
                },
                onTap = { at ->
                    val height = metrics.viewport.toFloat()
                    val y = at.y - scroll.value
                    val step = height * 0.85f   // 留一點重疊，接得上剛才讀到的那一行
                    when {
                        !Prefs.tapScroll || height <= 0 -> onCenterTap()
                        y > height * 0.6f -> { metrics.manualUntil = System.currentTimeMillis() + 8000; metrics.touched = true; scope.launch { scroll.animateScrollBy(step, tween(280)) } }
                        y < height * 0.25f -> { metrics.manualUntil = System.currentTimeMillis() + 8000; metrics.touched = true; scope.launch { scroll.animateScrollBy(-step, tween(280)) } }
                        else -> onCenterTap()
                    }
                })
        }) {
        Column(Modifier.fillMaxWidth().statusBarsPadding().navigationBarsPadding().padding(horizontal = 22.dp, vertical = 30.dp)) {
            // 上一章放在前面；往上捲進去之後（沒在播放時）會自動換成上一章
            for (paragraph in prevParagraphs) {
                key("p${paragraph.id}") {
                    ParagraphText(paragraph, theme, null, emptySet(), fontSize, spacing,
                        { metrics.layouts["p${paragraph.id}"] = it },
                        Modifier.onGloballyPositioned {
                            val top = it.positionInParent().y + metrics.padTop
                            metrics.prevTops[paragraph.id] = top
                            metrics.prevBottoms[paragraph.id] = top + it.size.height
                        })
                    Spacer(Modifier.height((spacing + fontSize * 0.55f).dp))
                }
            }
            if (prevParagraphs.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("— 上一章完 —", fontSize = 13.sp, color = theme.fg.copy(alpha = 0.5f))
                }
            }
            for (paragraph in paragraphs) {
                key(paragraph.id) {
                    ParagraphText(paragraph, theme, paragraph.own(active), paragraph.own(Model.reported), fontSize, spacing,
                        { metrics.layouts["c${paragraph.id}"] = it },
                        Modifier.onGloballyPositioned {
                            val top = it.positionInParent().y + metrics.padTop
                            metrics.tops[paragraph.id] = top
                            metrics.bottoms[paragraph.id] = top + it.size.height
                        })
                    Spacer(Modifier.height((spacing + fontSize * 0.55f).dp))
                }
            }
            Column(Modifier.fillMaxWidth().padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("— 本章完 —", fontSize = 13.sp, color = theme.fg.copy(alpha = 0.5f))
                if (Model.hasNext && nextParagraphs.isEmpty()) OutlinedButton(onClick = { Model.nextChapter() }, modifier = Modifier.padding(top = 12.dp)) { Text("下一章") }
            }
            // 下一章直接接在後面；讀進去之後（沒在播放時）會自動換成目前這一章
            for (paragraph in nextParagraphs) {
                key("n${paragraph.id}") {
                    ParagraphText(paragraph, theme, null, emptySet(), fontSize, spacing,
                        { metrics.layouts["n${paragraph.id}"] = it },
                        Modifier.onGloballyPositioned {
                            val top = it.positionInParent().y + metrics.padTop
                            metrics.nextTops[paragraph.id] = top
                            metrics.nextBottoms[paragraph.id] = top + it.size.height
                        })
                    Spacer(Modifier.height((spacing + fontSize * 0.55f).dp))
                }
            }
        }
    }
}

@Composable
private fun ParagraphText(paragraph: Paragraph, theme: ReaderTheme, activeId: String?, reported: Set<String>, fontSize: Float, spacing: Float,
                          onLayout: (TextLayoutResult) -> Unit, modifier: Modifier) {
    val text = remember(paragraph, activeId, reported, theme) {
        buildAnnotatedString {
            if (!paragraph.isTitle) append(INDENT)
            for (sentence in paragraph.sentences) {
                val id = sentence.entry.id
                val style = SpanStyle(
                    background = if (id == activeId) theme.highlight else Color.Unspecified,
                    color = if (reported.contains(id)) Color(0xFFD9483B) else Color.Unspecified)
                withStyle(style) { append(sentence.display) }
            }
        }
    }
    val size = if (paragraph.isTitle) fontSize * 1.3f else fontSize
    Text(text, color = theme.fg, fontSize = size.sp, lineHeight = (size * 1.25f + spacing).sp,
        fontWeight = if (paragraph.isTitle) FontWeight.Bold else FontWeight.Normal, onTextLayout = onLayout, modifier = modifier.fillMaxWidth())
}

@Composable
private fun ParagraphMenu(paragraph: Paragraph, onDismiss: () -> Unit, onReport: (Sentence) -> Unit) {
    val context = LocalContext.current
    val first = paragraph.sentences.firstOrNull() ?: return
    AlertDialog(onDismissRequest = onDismiss, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("關閉") } },
        text = {
            Column {
                TextButton(onClick = { Model.playFrom(paragraph); onDismiss() }) { Text("從這裡開始聽") }
                TextButton(onClick = { Model.addBookmark(first); onDismiss() }) { Text("加入書籤") }
                for (sentence in paragraph.sentences) {
                    val suffix = if (paragraph.sentences.size > 1) "：${sentence.display.take(8)}…" else ""
                    if (Model.reported.contains(sentence.entry.id)) {
                        TextButton(onClick = { Model.toggleReport(sentence, ""); onDismiss() }) { Text("取消回報$suffix") }
                    } else {
                        TextButton(onClick = { onReport(sentence); onDismiss() }) { Text("回報問題$suffix") }
                    }
                }
                TextButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("正文", paragraph.plainText))
                    onDismiss()
                }) { Text("複製") }
            }
        })
}

@Composable
private fun ReaderTopBar(theme: ReaderTheme) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(theme.bar).statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { Model.saveNow(); Model.showReader = false }) { Icon(Icons.Default.KeyboardArrowDown, "收起", tint = theme.fg) }
        Column(Modifier.weight(1f)) {
            Text(Model.display(Model.book?.title ?: ""), fontSize = 12.sp, color = theme.fg.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Model.display(Model.currentChapter?.title ?: ""), fontSize = 15.sp, color = theme.fg, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { Model.addBookmarkAtCurrentPosition() }) { Icon(Icons.Default.BookmarkAdd, "加入書籤", tint = theme.fg) }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "更多", tint = theme.fg) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("重新下載本章文字") }, { Model.reloadText(); menu = false })
                val book = Model.book
                val chapter = Model.currentChapter
                if (book != null && chapter != null) {
                    if (Model.isDownloaded(book, chapter.num)) {
                        DropdownMenuItem({ Text("刪除本章下載") }, { Model.deleteDownload(book, listOf(chapter.num)); menu = false })
                    } else {
                        DropdownMenuItem({ Text("下載本章") }, { Model.download(book, listOf(chapter.num)); menu = false })
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderBottomBar(theme: ReaderTheme, onContents: () -> Unit, onSettings: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(theme.bar).navigationBarsPadding().padding(horizontal = 14.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { Model.previousChapter() }, enabled = Model.hasPrevious) { Text("上一章") }
            Text("${Model.chapterIndex + 1} / ${Model.chapters.size}", fontSize = 12.sp, color = theme.fg.copy(alpha = 0.6f),
                modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            TextButton(onClick = { Model.nextChapter() }, enabled = Model.hasNext) { Text("下一章") }
        }
        PlayStrip(theme)
        Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
            BarButton("目錄", theme, Modifier.weight(1f), onContents) { Icon(Icons.Default.Menu, null, tint = theme.fg) }
            BarButton(if (theme.dark) "日間" else "夜間", theme, Modifier.weight(1f), { Prefs.theme = if (theme.dark) "paper" else "black"; Prefs.save() }) {
                Icon(if (theme.dark) Icons.Default.LightMode else Icons.Default.DarkMode, null, tint = theme.fg)
            }
            BarButton("設定", theme, Modifier.weight(1f), onSettings) { Icon(Icons.Default.TextFields, null, tint = theme.fg) }
        }
    }
}

@Composable
private fun BarButton(label: String, theme: ReaderTheme, modifier: Modifier, onClick: () -> Unit, icon: @Composable () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        icon()
        Text(label, fontSize = 11.sp, color = theme.fg)
    }
}

/** 進度條與播放控制。只有這一塊會跟著播放時間每秒重畫四次。 */
@Composable
private fun PlayStrip(theme: ReaderTheme) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    var rateMenu by remember { mutableStateOf(false) }
    var sleepMenu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(formatTime((dragging ?: Playback.position.toFloat()).toDouble()), fontSize = 11.sp, color = theme.fg.copy(alpha = 0.7f), modifier = Modifier.width(40.dp))
        Slider(value = dragging ?: Playback.position.toFloat(), onValueChange = { dragging = it },
            onValueChangeFinished = { dragging?.let { Model.seek(it.toDouble()) }; dragging = null },
            valueRange = 0f..Playback.duration.toFloat().coerceAtLeast(1f), modifier = Modifier.weight(1f))
        Text(formatTime(Playback.duration), fontSize = 11.sp, color = theme.fg.copy(alpha = 0.7f), modifier = Modifier.width(40.dp).padding(start = 6.dp))
        if (Playback.hasItem) IconButton(onClick = { Model.endListening() }, modifier = Modifier.size(36.dp)) {
            Icon(Icons.Default.Close, "結束播放", tint = theme.fg.copy(alpha = 0.7f))
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Box {
            TextButton(onClick = { rateMenu = true }) { Text(rateLabel(Prefs.rate)) }
            DropdownMenu(rateMenu, { rateMenu = false }) {
                for (rate in Playback.rates) {
                    DropdownMenuItem({ Text(rateLabel(rate) + if (rate == Prefs.rate) "  ✓" else "") }, { Playback.setRate(rate); rateMenu = false })
                }
            }
        }
        TextButton(onClick = { Playback.skip(-Playback.SKIP_SECONDS) }) { Text("−15 秒") }
        IconButton(onClick = { Model.togglePlay() }, modifier = Modifier.size(52.dp).background(MaterialTheme.colorScheme.primary, CircleShape)) {
            if (Playback.isBuffering && Playback.isPlaying) CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.dp)
            else Icon(if (Playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "播放", tint = Color.White)
        }
        TextButton(onClick = { Playback.skip(Playback.SKIP_SECONDS) }) { Text("+15 秒") }
        Box {
            TextButton(onClick = { sleepMenu = true }) { Text(Playback.sleepLabel ?: "定時") }
            DropdownMenu(sleepMenu, { sleepMenu = false }) {
                for (minutes in listOf(15, 30, 45, 60, 90)) {
                    DropdownMenuItem({ Text("$minutes 分鐘後") }, { Playback.setSleep(minutes); sleepMenu = false })
                }
                DropdownMenuItem({ Text("播完本章") }, { Playback.sleepAfterThisChapter(); sleepMenu = false })
                if (Playback.sleepLabel != null) DropdownMenuItem({ Text("關閉定時") }, { Playback.setSleep(null); sleepMenu = false })
            }
        }
    }
}

private fun rateLabel(rate: Float) = if (rate == rate.toInt().toFloat()) "%.1fx".format(rate) else "${rate}x"

/** 字級、行距、亮度、主題、點擊捲動、跟讀、繁體 */
@Composable
private fun ReaderSettings() {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 22.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("字級", Modifier.width(52.dp))
            OutlinedButton(onClick = { Prefs.fontSize = (Prefs.fontSize - 1).coerceAtLeast(14f); Prefs.save() }, modifier = Modifier.weight(1f)) { Text("A−") }
            Text("${Prefs.fontSize.toInt()}", Modifier.width(48.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            OutlinedButton(onClick = { Prefs.fontSize = (Prefs.fontSize + 1).coerceAtMost(36f); Prefs.save() }, modifier = Modifier.weight(1f)) { Text("A＋") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("行距", Modifier.width(52.dp))
            Slider(Prefs.lineSpacing, { Prefs.lineSpacing = it }, onValueChangeFinished = { Prefs.save() }, valueRange = 4f..24f, modifier = Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("亮度", Modifier.width(52.dp))
            Slider(if (Prefs.brightness < 0) 0.5f else Prefs.brightness, { Prefs.brightness = it }, onValueChangeFinished = { Prefs.save() }, valueRange = 0.02f..1f, modifier = Modifier.weight(1f))
            TextButton(onClick = { Prefs.brightness = -1f; Prefs.save() }) { Text("跟系統") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("主題", Modifier.width(52.dp))
            for (theme in readerThemes) {
                val selected = theme.key == Prefs.theme
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(theme.bg)
                        .border(if (selected) 2.5.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else Color.Gray.copy(alpha = 0.5f), CircleShape)
                        .clickable { Prefs.theme = theme.key; Prefs.save() })
                }
            }
        }
        ToggleRow("點畫面上下方捲動一頁", Prefs.tapScroll) { Prefs.tapScroll = it; Prefs.save() }
        ToggleRow("聽書時自動跟著朗讀位置", Prefs.autoFollow) { Prefs.autoFollow = it; Prefs.save() }
        ToggleRow("以繁體顯示", Prefs.traditional) { Model.setTraditional(it) }
    }
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, onChange)
    }
}
