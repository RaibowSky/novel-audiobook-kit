package io.github.raibowsky.audiobookkit

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private data class ScrollRow(val chapter: Int, val relative: Int, val paragraph: Paragraph) {
    val key = "$chapter:${paragraph.id}"
    val indent = if (paragraph.isTitle) "" else "　　"
}

/** timeAtOffset 的反向換算，在長段落中也能直接回到讀到的那一行。 */
private fun ScrollRow.offsetAt(seconds: Double): Int {
    var offset = indent.length
    for ((entry, text) in paragraph.sentences) {
        if (seconds <= entry.begin) return offset
        if (seconds < entry.end) {
            return offset + (text.length * (seconds - entry.begin) / (entry.end - entry.begin)).roundToInt()
        }
        offset += text.length
    }
    return offset
}

@Composable
internal fun ScrollReader(
    theme: ReaderTheme, chrome: Boolean, onCenterTap: () -> Unit, onLongPress: (Paragraph) -> Unit,
) {
    val token = Model.contentToken
    val chapter = Model.currentChapter ?: return
    val before = Model.prevParagraphs
    val after = Model.nextParagraphs
    val current = Model.paragraphs
    val rows = remember(token, before, after) {
        buildList {
            Model.chapters.getOrNull(Model.chapterIndex - 1)?.let { prev ->
                before.forEach { add(ScrollRow(prev.num, -1, it)) }
            }
            current.forEach { add(ScrollRow(chapter.num, 0, it)) }
            Model.chapters.getOrNull(Model.chapterIndex + 1)?.let { next ->
                after.forEach { add(ScrollRow(next.num, 1, it)) }
            }
        }
    }
    if (rows.isEmpty()) return
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Text(Model.display(chapter.title), fontSize = 12.sp, color = theme.fg.copy(alpha = 0.58f),
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 22.dp)) {
            val width = constraints.maxWidth
            val viewport = maxHeight
            if (width <= 0) return@BoxWithConstraints
            val font = Prefs.fontSize
            val spacing = Prefs.lineSpacing
            val measurer = rememberTextMeasurer()
            val style = LocalTextStyle.current
            val locate = Model.locateToken
            fun measure(row: ScrollRow): TextLayoutResult {
                val size = if (row.paragraph.isTitle) font * 1.3f else font
                return measurer.measure(AnnotatedString(row.indent + row.paragraph.plainText),
                    style = style.copy(fontSize = size.sp, lineHeight = (size * 1.25f + spacing).sp,
                        fontWeight = if (row.paragraph.isTitle) FontWeight.Bold else FontWeight.Normal),
                    constraints = Constraints(maxWidth = width))
            }
            key(token, locate, width, font, spacing, measurer) {
                // 僅在開章、調整排版或明確指定位置時建立。非同步插入上一章靠段落 key 保持位置。
                val anchor = remember { Model.anchor }
                SideEffect { if (anchor != null && Model.anchor == anchor) Model.anchor = null }
                val list = remember {
                    val id = anchor?.first ?: Model.resumeParagraph()
                    val index = rows.indexOfFirst { it.relative == 0 && it.paragraph.id == id }
                        .takeIf { it >= 0 } ?: before.size
                    val row = rows[index]
                    val offset = row.offsetAt(Model.currentPosition)
                    val y = when {
                        anchor != null -> anchor.second.roundToInt()
                        offset <= row.indent.length -> 0
                        else -> {
                            val layout = measure(row)
                            layout.getLineTop(layout.getLineForOffset(offset)).roundToInt()
                        }
                    }
                    LazyListState(index, y.coerceAtLeast(0))
                }
                val layouts = remember { mutableMapOf<String, TextLayoutResult>() }
                val latestRows by rememberUpdatedState(rows)
                val menuOpen by rememberUpdatedState(chrome)
                val scope = rememberCoroutineScope()
                var manual by remember { mutableStateOf(false) }

                fun commitScroll() {
                    if (!manual || token != Model.contentToken || locate != Model.locateToken ||
                        Model.textState != TextState.Loaded || Model.currentChapter?.num != chapter.num) return
                    manual = false
                    val first = list.layoutInfo.visibleItemsInfo.firstOrNull() ?: return
                    val row = latestRows.firstOrNull { it.key == first.key } ?: return
                    val delta = (-first.offset).coerceAtLeast(0).toFloat()
                    val layout = layouts[row.key]
                    val start = layout?.getLineStart(layout.getLineForVerticalPosition(delta)) ?: 0
                    val seconds = row.paragraph.timeAtOffset(start - row.indent.length)
                    when (row.relative) {
                        -1 -> Model.readIntoPrevious(row.paragraph, delta, seconds)
                        1 -> Model.readIntoNext(row.paragraph, delta, seconds)
                        else -> Model.readerMovedTo(seconds)
                    }
                }
                val connection = remember {
                    object : NestedScrollConnection {
                        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                            if (source == NestedScrollSource.UserInput && consumed.y != 0f && !manual) {
                                manual = true
                                if (menuOpen) onCenterTap()
                            }
                            return Offset.Zero
                        }
                    }
                }
                LaunchedEffect(list) {
                    snapshotFlow { manual && !list.isScrollInProgress }.collect { if (it) commitScroll() }
                }
                DisposableEffect(list) { onDispose { commitScroll() } }

                // 跟讀只在朗讀句子離開舒適區時直接定位，避免回到前景時逐段快轉。
                val textOnly = Prefs.textOnly
                val active = if (textOnly) null else Model.activeEntryId
                val follow = !textOnly && Model.followingAudio && Playback.isPlaying && Prefs.autoFollow
                LaunchedEffect(active, follow, manual) {
                    if (!follow || manual || list.isScrollInProgress || active == null) return@LaunchedEffect
                    val id = Model.paragraphId(active) ?: return@LaunchedEffect
                    val index = latestRows.indexOfFirst { it.relative == 0 && it.paragraph.id == id }
                    if (index < 0) return@LaunchedEffect
                    val row = latestRows[index]
                    val visible = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == row.key }
                    val height = list.layoutInfo.viewportEndOffset
                    val layout = layouts[row.key] ?: measure(row)
                    val sentence = row.paragraph.sentences.firstOrNull { it.entry.id == active } ?: return@LaunchedEffect
                    val line = layout.getLineForOffset(row.offsetAt(sentence.entry.begin))
                    val top = layout.getLineTop(line).roundToInt()
                    // 重開時可能正位於長句中間，這時不必倒回句首。
                    val end = layout.getLineForOffset((row.offsetAt(sentence.entry.end) - 1).coerceAtLeast(0))
                    val bottom = layout.getLineBottom(end).roundToInt()
                    if (visible == null || visible.offset + bottom <= 0 || visible.offset + top > height * 0.8f) {
                        list.scrollToItem(index, top - height / 3)
                    }
                }

                LazyColumn(state = list, modifier = Modifier.fillMaxSize().nestedScroll(connection).pointerInput(chrome, textOnly) {
                    fun hit(point: Offset): Pair<ScrollRow, Offset>? {
                        val item = list.layoutInfo.visibleItemsInfo.firstOrNull {
                            point.y >= it.offset && point.y < it.offset + it.size
                        } ?: return null
                        val row = latestRows.firstOrNull { it.key == item.key } ?: return null
                        val local = Offset(point.x, point.y - item.offset)
                        if (local.y >= (layouts[row.key]?.size?.height ?: 0)) return null
                        return row to local
                    }
                    detectTapGestures(
                        onLongPress = { point ->
                            if (chrome) onCenterTap()
                            else hit(point)?.first?.let {
                                if (it.relative == 0) onLongPress(it.paragraph)
                                else Model.show("捲到這一章後即可長按操作")
                            }
                        },
                        onDoubleTap = if (textOnly) null else { point ->
                            if (chrome) onCenterTap()
                            else hit(point)?.let { (row, local) ->
                                val layout = layouts[row.key] ?: return@let
                                var offset = layout.getOffsetForPosition(local) - row.indent.length
                                val sentences = row.paragraph.sentences
                                val target = sentences.firstOrNull {
                                    val found = offset < it.display.length
                                    offset -= it.display.length
                                    found
                                } ?: sentences.lastOrNull()
                                target?.let { Model.playEntry(it.entry, row.relative) }
                            }
                        },
                        onTap = { point ->
                            val h = size.height
                            if (chrome || !Prefs.tapScroll || point.y in h * 0.25f..h * 0.6f) onCenterTap()
                            else scope.launch {
                                if (list.isScrollInProgress) return@launch
                                val step = h * if (point.y < h * 0.25f) -0.85f else 0.85f
                                if (list.animateScrollBy(step, tween(250)) != 0f) manual = true
                            }
                        },
                    )
                }) {
                    items(rows, key = { it.key }) { row ->
                        val p = row.paragraph
                        val isCurrent = row.relative == 0
                        val last = row.key == rows.last().key
                        DisposableEffect(row.key) { onDispose { layouts.remove(row.key) } }
                        // 預載未完成時也允許本章最後一段留在畫面上方，不被迫倒退一頁。
                        Column(if (last) Modifier.fillMaxWidth().heightIn(min = viewport) else Modifier.fillMaxWidth()) {
                            ParagraphText(p, theme, if (isCurrent) p.own(active) else null,
                                if (isCurrent) p.own(Model.reported) else emptySet(), font, spacing,
                                { layouts[row.key] = it }, Modifier.padding(bottom = (spacing + font * 0.55f).dp))
                            if (p === before.lastOrNull() || p === current.lastOrNull()) {
                                Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                                    if (last && Model.hasNext) {
                                        OutlinedButton(onClick = { Model.nextChapter() }) { Text("下一章") }
                                    } else {
                                        Text(if (last) "— 已讀完最後一章 —" else "— 本章完 —",
                                            color = theme.fg.copy(alpha = 0.5f), fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
