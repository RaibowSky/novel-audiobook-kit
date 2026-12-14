package io.github.raibowsky.audiobookkit

import androidx.compose.material3.SliderDefaults
import androidx.compose.ui.draw.shadow
import kotlin.math.roundToInt
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.FilterChip

data class ReaderTheme(val key: String, val name: String, val bg: Color, val fg: Color, val highlight: Color, val bar: Color, val dark: Boolean)

val readerThemes = listOf(
    ReaderTheme("paper", "米黃", Color(0xFFF5EDD9), Color(0xFF33291C), Color(0x8CFAC76B), Color(0xFFFAF7F2), false),
    ReaderTheme("white", "純白", Color(0xFFFCFCFA), Color(0xFF212124), Color(0x8CFFD666), Color(0xFFFAF7F2), false),
    ReaderTheme("green", "護眼", Color(0xFFCCE8CF), Color(0xFF1F3321), Color(0x99FADB73), Color(0xFFFAF7F2), false),
    ReaderTheme("gray", "深灰", Color(0xFF2B2E33), Color(0xFFC7C9CC), Color(0x66D98C33), Color(0xFF1C1C21), true),
    ReaderTheme("black", "夜間", Color(0xFF0A0A0D), Color(0xFF8C8F94), Color(0x61BF7326), Color(0xFF1C1C21), true),
)

private const val INDENT = "　　"

/** 點畫面中央叫出選單，分開閱讀時可選擇回到朗讀或從這裡聽。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen() {
    val theme = readerThemes.firstOrNull { it.key == Prefs.theme } ?: readerThemes[0]
    var chrome by remember { mutableStateOf(false) }
    var sheet by remember { mutableIntStateOf(0) }   // 1 = 閱讀設定，2 = 目錄
    BackHandler(enabled = chrome && sheet == 0) { chrome = false }
    var menuParagraph by remember(Model.currentChapter?.num) { mutableStateOf<Paragraph?>(null) }
    var reportTarget by remember(Model.currentChapter?.num) { mutableStateOf<Sentence?>(null) }

    val centerTap = { chrome = !chrome }
    val longPress: (Paragraph) -> Unit = { menuParagraph = it }
    LaunchedEffect(Model.textState) {
        if (Model.textState == TextState.Failed) chrome = true
    }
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
    else lightColorScheme(primary = Color(0xFFB8421E), surface = theme.bar, surfaceContainerLow = theme.bar)
    MaterialTheme(colorScheme = colors) {
        ReaderControls(
            theme, chrome,
            onContents = { sheet = 2 },
            onSettings = { sheet = 1 },
            onDismiss = { chrome = false }
        ) {
            when (Model.textState) {
                TextState.Loaded -> if (Prefs.paged) PagedReader(theme, chrome, centerTap, longPress)
                    else ScrollReader(theme, chrome, centerTap, longPress)
                TextState.Failed -> Column(Modifier.fillMaxSize().clickable { chrome = !chrome }, Arrangement.Center, Alignment.CenterHorizontally) {
                    Text(Model.textError, color = theme.fg)
                    OutlinedButton(onClick = { Model.reloadText() }, modifier = Modifier.padding(top = 14.dp)) { Text("重試") }
                }
                else -> Box(Modifier.fillMaxSize().clickable { chrome = !chrome }, Alignment.Center) { CircularProgressIndicator() }
            }
        }

        if (sheet == 1) {
            ModalBottomSheet(onDismissRequest = { sheet = 0; chrome = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { ReaderSettings() }
        }
        if (sheet == 2) {
            val book = Model.book
            if (book != null) {
                ModalBottomSheet(onDismissRequest = { sheet = 0 }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
                    ContentsTabs(book, Modifier.fillMaxHeight(0.85f),
                        onChapter = { sheet = 0; chrome = false; Model.open(book, num = it) },
                        onBookmark = { sheet = 0; chrome = false; Model.open(book, num = it.num, position = it.pos) })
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
                        OutlinedTextField(note, { note = it }, placeholder = {
                            Text(if (Prefs.textOnly) "錯字、漏字或其他問題（可留空）" else "唸錯、斷掉或雜音（可留空）")
                        }, modifier = Modifier.padding(top = 10.dp))
                    }
                },
                confirmButton = { TextButton(onClick = { Model.toggleReport(target, note); reportTarget = null }) { Text("送出") } },
                dismissButton = { TextButton(onClick = { reportTarget = null }) { Text("取消") } })
        }
    }
}

@Composable
internal fun ParagraphText(paragraph: Paragraph, theme: ReaderTheme, activeId: String?, reported: Set<String>, fontSize: Float, spacing: Float,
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
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (!Prefs.textOnly) {
                    TextButton(onClick = { Model.playFrom(paragraph); onDismiss() }) { Text("從這裡開始聽") }
                }
                TextButton(onClick = { Model.addBookmark(first); onDismiss() }) { Text("加入書籤") }
                if (!Model.noSync) {
                    for (sentence in paragraph.sentences) {
                        val suffix = if (paragraph.sentences.size > 1) "：${sentence.display.take(8)}…" else ""
                        if (Model.reported.contains(sentence.entry.id)) {
                            TextButton(onClick = { Model.toggleReport(sentence, ""); onDismiss() }) { Text("取消回報$suffix") }
                        } else {
                            TextButton(onClick = { onReport(sentence); onDismiss() }) { Text("回報問題$suffix") }
                        }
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
internal fun ReaderTopBar(theme: ReaderTheme) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(theme.bar).statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { Model.saveNow(); Model.showReader = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = theme.fg) }
        Column(Modifier.weight(1f)) {
            Text(Model.display(Model.book?.title ?: ""), fontSize = 12.sp, color = theme.fg.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Model.display(Model.currentChapter?.title ?: ""), fontSize = 15.sp, color = theme.fg, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!Prefs.floatVisible) FilterChip(selected = Prefs.textOnly, onClick = { Model.setTextOnly(!Prefs.textOnly) },
            label = { Text(if (Prefs.textOnly) "純閱讀 · 開" else "純閱讀 · 關", fontSize = 13.sp) })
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
internal fun ReaderExtraTools(theme: ReaderTheme) {
    var within by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(theme.bar).padding(horizontal = 8.dp).height(56.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { Prefs.toggleNight() }) {
            Icon(if (theme.dark) Icons.Default.LightMode else Icons.Default.DarkMode,
                if (theme.dark) "日間" else "夜間", tint = theme.fg)
        }
        Box(Modifier.weight(1f)) {
            if (within) ChapterTimeline(theme) else ChapterSlider(theme)
        }
        TextButton(onClick = { within = !within }) { Text(if (within) "切章" else "章內進度", fontSize = 12.sp) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChapterSlider(theme: ReaderTheme) {
    val chapters = Model.chapters
    var preview by remember(Model.book?.id, Model.chapterIndex) { mutableStateOf<Int?>(null) }
    preview?.let { index ->
        chapters.getOrNull(index)?.let { chapter ->
            Text(Model.display(chapter.title), Modifier.fillMaxWidth().offset(y = (-40).dp)
                .background(theme.bar, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 6.dp),
                color = theme.fg, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("第 ${Model.currentChapter?.num ?: 1} 章", fontSize = 12.sp, color = theme.fg)
        Slider(value = (preview ?: Model.chapterIndex).toFloat(), onValueChange = { preview = it.roundToInt() },
            onValueChangeFinished = { preview?.let { Model.jumpToChapter(it) }; preview = null },
            valueRange = 0f..chapters.lastIndex.coerceAtLeast(1).toFloat(), enabled = chapters.size > 1,
            colors = SliderDefaults.colors(inactiveTrackColor = theme.fg.copy(alpha = 0.1f),
                activeTrackColor = theme.fg.copy(alpha = 0.32f)),
            thumb = { Box(Modifier.size(25.dp).shadow(3.dp, CircleShape).background(theme.bar, CircleShape)) },
            modifier = Modifier.weight(1f))
        Text("/ ${chapters.size}", fontSize = 12.sp, color = theme.fg)
    }
}

/** 純閱讀時也能拖曳章內進度，放手才定位。 */
@Composable
private fun ChapterTimeline(theme: ReaderTheme) {
    val duration = Model.readingDuration
    if (duration <= 0.0) {
        Text("暫時無法調整本章進度", Modifier.padding(12.dp), color = theme.fg)
        return
    }
    var dragging by remember(Model.currentChapter?.num) { mutableStateOf<Float?>(null) }
    val position = (dragging ?: Model.currentPosition.toFloat()).coerceIn(0f, duration.toFloat())
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (Prefs.textOnly) "本章" else formatTime(position.toDouble()), fontSize = 12.sp, color = theme.fg)
        Slider(value = position, onValueChange = { dragging = it },
            onValueChangeFinished = { dragging?.let { Model.seek(it.toDouble()) }; dragging = null },
            valueRange = 0f..duration.toFloat(), modifier = Modifier.weight(1f))
        Text(if (Prefs.textOnly) "${(position / duration * 100).roundToInt()}%" else formatTime(duration),
            fontSize = 12.sp, color = theme.fg)
    }
}

@Composable
internal fun AudioRateButton() {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text(rateLabel(Prefs.rate)) }
        DropdownMenu(expanded, { expanded = false }) {
            for (rate in Playback.rates) {
                DropdownMenuItem({ Text(rateLabel(rate) + if (rate == Prefs.rate) "  ✓" else "") },
                    { Playback.setRate(rate); expanded = false })
            }
        }
    }
}

@Composable
internal fun AudioSleepButton() {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text(Playback.sleepLabel ?: "定時") }
        DropdownMenu(expanded, { expanded = false }) {
            for (minutes in listOf(15, 30, 45, 60, 90)) {
                DropdownMenuItem({ Text("$minutes 分鐘後") }, { Playback.setSleep(minutes); expanded = false })
            }
            DropdownMenuItem({ Text("播完本章") }, { Playback.sleepAfterThisChapter(); expanded = false })
            if (Playback.sleepLabel != null) DropdownMenuItem({ Text("關閉定時") }, { Playback.setSleep(null); expanded = false })
        }
    }
}

private fun rateLabel(rate: Float) = if (rate == rate.toInt().toFloat()) "%.1fx".format(rate) else "${rate}x"

/** 字級、行距、亮度、主題、點擊捲動、跟讀、繁體 */
@Composable
private fun ReaderSettings() {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextOnlySetting()
        FloatSettings()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("翻頁", Modifier.width(52.dp))
            FilterChip(Prefs.paged, { Model.setPaged(true) }, label = { Text("左右翻頁") })
            Spacer(Modifier.width(12.dp))
            FilterChip(!Prefs.paged, { Model.setPaged(false) }, label = { Text("上下捲動") })
        }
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
        ToggleRow(if (Prefs.paged) "點畫面左右兩側翻頁" else "點畫面上下方捲動一頁", Prefs.tapScroll) { Prefs.tapScroll = it; Prefs.save() }
        if (!Prefs.textOnly) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("朗讀速度", Modifier.weight(1f))
                AudioRateButton()
                if (Model.hasAudio) AudioSleepButton()
            }
            ToggleRow("看書換章時，聽書也跟著換章", Prefs.linkChapters) { Prefs.linkChapters = it; Prefs.save() }
            ToggleRow("聽書時文字跟著朗讀位置", Prefs.autoFollow) { Prefs.autoFollow = it; Prefs.save() }
        }
        ToggleRow("以繁體顯示", Prefs.traditional) { Model.setTraditional(it) }
    }
}

@Composable
internal fun TextOnlySetting() {
    Row(Modifier.fillMaxWidth().toggleable(value = Prefs.textOnly, role = Role.Switch, onValueChange = Model::setTextOnly),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("純閱讀", fontWeight = FontWeight.Medium)
            Text(if (Prefs.textOnly) "點正文不會朗讀。切換至聽書後，按播放才會出聲。"
                 else "開啟後會停止聽書、隱藏播放按鈕並關閉雙擊朗讀。",
                fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = Prefs.textOnly, onCheckedChange = null)
    }
}

@Composable
internal fun FloatSettings() {
    Row(Modifier.fillMaxWidth().toggleable(value = Prefs.floatVisible, role = Role.Switch,
        onValueChange = Prefs::updateFloatVisible), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("顯示浮動鍵", fontWeight = FontWeight.Medium)
            Text("點一下切換聽讀，按住可自由拖曳。拖到底部可收回，箭頭可收合工具列。",
                fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = Prefs.floatVisible, onCheckedChange = null)
    }
    if (Prefs.floatVisible && Prefs.floatPosition != FloatPosition()) {
        TextButton(onClick = { Prefs.updateFloatPosition(FloatPosition()) }) { Text("將浮動鍵放回右下角") }
    }
}

@Composable
private fun ToggleRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, onChange)
    }
}
