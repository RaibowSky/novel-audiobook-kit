package io.github.raibowsky.audiobookkit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val sideMargin = 22.dp
private val headerHeight = 32.dp
private val Paragraph.indent get() = if (isTitle) "" else "　　"

private class ChapterPages(
    val paragraphs: List<Paragraph>,
    val layouts: List<TextLayoutResult>,
    val pages: List<List<PagePart>>,
) {
    val starts = DoubleArray(pages.size) { index ->
        val part = pages[index].first()
        val paragraph = paragraphs[part.paragraph]
        paragraph.timeAtOffset(part.start - paragraph.indent.length)
    }

    fun sentenceAt(part: PagePart, point: Offset): Sentence? {
        val paragraph = paragraphs[part.paragraph]
        val local = Offset(point.x, point.y - part.y + part.top)
        val layout = layouts[part.paragraph]
        val line = layout.getLineForVerticalPosition(local.y)
        if (local.x !in layout.getLineLeft(line)..layout.getLineRight(line)) return null
        var offset = layout.getOffsetForPosition(local) - paragraph.indent.length
        for (sentence in paragraph.sentences) {
            if (offset < sentence.display.length) return sentence
            offset -= sentence.display.length
        }
        return paragraph.sentences.lastOrNull()
    }
}

private suspend fun TextMeasurer.layoutChapter(
    paragraphs: List<Paragraph>, width: Int, height: Int, size: Float, spacing: Float, gap: Int,
): ChapterPages = withContext(Dispatchers.Default) {
    val layouts = paragraphs.map { paragraph ->
        currentCoroutineContext().ensureActive()
        val font = if (paragraph.isTitle) size * 1.3f else size
        measure(
            AnnotatedString(paragraph.indent + paragraph.plainText),
            style = TextStyle(
                fontSize = font.sp, lineHeight = (font * 1.25f + spacing).sp,
                fontWeight = if (paragraph.isTitle) FontWeight.Bold else FontWeight.Normal,
            ),
            constraints = Constraints(maxWidth = width),
        )
    }
    val lines = sequence {
        layouts.forEachIndexed { index, layout ->
            for (line in 0 until layout.lineCount) {
                yield(PagePart(index, layout.getLineStart(line), layout.getLineEnd(line),
                    layout.getLineTop(line).roundToInt(), layout.getLineBottom(line).roundToInt()))
            }
        }
    }
    ChapterPages(paragraphs, layouts, paginate(lines, height, gap))
}

@Composable
internal fun PagedReader(
    theme: ReaderTheme, chrome: Boolean, onCenterTap: () -> Unit, onLongPress: (Paragraph) -> Unit,
) {
    val token = Model.contentToken
    val paragraphs = Model.paragraphs
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val size = Prefs.fontSize
    val spacing = Prefs.lineSpacing
    val density = LocalDensity.current
    val gap = with(density) { (spacing + size * 0.55f).dp.roundToPx() }
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.Center) {
        val width = constraints.maxWidth - 2 * with(density) { sideMargin.roundToPx() }
        val height = constraints.maxHeight - 2 * with(density) { headerHeight.roundToPx() }
        if (width <= 0 || height <= 0) return@BoxWithConstraints
        key(token, width, height, size, spacing, measurer) {
            var result by remember { mutableStateOf<ChapterPages?>(null) }
            LaunchedEffect(Unit) {
                result = measurer.layoutChapter(paragraphs, width, height, size, spacing, gap)
            }
            val chapter = result
            when {
                chapter == null -> CircularProgressIndicator()
                chapter.pages.isEmpty() -> Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures { onCenterTap() }
                }, Alignment.Center) { Text("本章暫無正文", color = theme.fg) }
                else -> key(Model.locateToken, Model.hasPrevious, Model.hasNext) {
                    ChapterPager(chapter, theme, chrome, onCenterTap, onLongPress)
                }
            }
        }
    }
}

@Composable
private fun ChapterPager(
    chapter: ChapterPages, theme: ReaderTheme, chrome: Boolean,
    onCenterTap: () -> Unit, onLongPress: (Paragraph) -> Unit,
) {
    // 頭尾各保留一頁給相鄰章節，手指放開、確定翻過去才真正切換章節。
    val first = if (Model.hasPrevious) 1 else 0
    val count = first + chapter.pages.size + if (Model.hasNext) 1 else 0
    val pager = remember {
        val start = if (Model.openLastPage) chapter.pages.lastIndex else chapter.starts.pageAt(Model.currentPosition)
        PagerState(currentPage = first + start) { count }
    }
    val scope = rememberCoroutineScope()
    val dragged by pager.interactionSource.collectIsDraggedAsState()

    LaunchedEffect(pager) {
        if (Model.openLastPage) Model.commitLastPage(chapter.starts.last())
        val turns = PageTurns(pager.currentPage)
        snapshotFlow {
            if (pager.isScrollInProgress) null
            else {
                val follow = !Prefs.textOnly && Playback.isPlaying && Prefs.autoFollow && Model.followingAudio
                pager.settledPage to if (follow) first + chapter.starts.pageAt(Model.currentPosition) else null
            }
        }.collect { state ->
            val (page, target) = state ?: return@collect
            when (val turn = turns.settle(page, target)) {
                null -> Unit
                is PageTurns.Turn.Follow -> pager.requestScrollToPage(turn.page)
                is PageTurns.Turn.Read -> {
                    val index = turn.page - first
                    when {
                        index < 0 -> Model.previousChapter(lastPage = true)
                        index >= chapter.pages.size -> Model.nextChapter()
                        else -> Model.readerMovedTo(chapter.starts[index])
                    }
                }
            }
        }
    }
    LaunchedEffect(dragged) {
        if (dragged && chrome) onCenterTap()
    }

    val caption = theme.fg.copy(alpha = 0.58f)
    HorizontalPager(pager, modifier = Modifier.fillMaxSize()) { page ->
        val index = page - first
        val parts = chapter.pages.getOrNull(index)
        if (parts == null) {
            val target = Model.chapterIndex + if (index < 0) -1 else 1
            Box(Modifier.fillMaxSize().padding(horizontal = sideMargin), Alignment.Center) {
                Text(Model.display(Model.chapters.getOrNull(target)?.title.orEmpty()), color = caption)
            }
            return@HorizontalPager
        }
        val textOnly = Prefs.textOnly
        Box(Modifier.fillMaxSize().pointerInput(chrome, page, textOnly) {
            val origin = Offset(sideMargin.roundToPx().toFloat(), headerHeight.roundToPx().toFloat())
            fun partAt(point: Offset) = parts.firstOrNull {
                point.y >= it.y && point.y < it.y + it.bottom - it.top
            }
            detectTapGestures(
                onLongPress = { at ->
                    if (chrome) onCenterTap()
                    else partAt(at - origin)?.let { onLongPress(chapter.paragraphs[it.paragraph]) }
                },
                onDoubleTap = if (textOnly) null else { at ->
                    if (chrome) onCenterTap()
                    else partAt(at - origin)?.let { chapter.sentenceAt(it, at - origin) }?.let {
                        Model.playEntry(it.entry, 0)
                    }
                },
                onTap = { at ->
                    val target = if (at.x < size.width * 0.33f) page - 1 else page + 1
                    when {
                        chrome || !Prefs.tapScroll || at.x in size.width * 0.33f..size.width * 0.67f -> onCenterTap()
                        target < 0 -> Model.show("已經是第一頁")
                        target >= count -> Model.show("已經是最後一頁")
                        !pager.isScrollInProgress -> {
                            scope.launch { pager.animateScrollToPage(target) }
                        }
                    }
                },
            )
        }.padding(horizontal = sideMargin)) {
            Row(Modifier.height(headerHeight), verticalAlignment = Alignment.CenterVertically) {
                Text(Model.display(Model.currentChapter?.title.orEmpty()), fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, color = caption)
            }
            PageText(chapter, parts, theme, onCenterTap)
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(headerHeight),
                verticalAlignment = Alignment.CenterVertically) {
                Text("第 ${Model.chapterIndex + 1} / ${Model.chapters.size} 章",
                    Modifier.weight(1f), fontSize = 12.sp, color = caption)
                Text("${index + 1} / ${chapter.pages.size} 頁", fontSize = 12.sp, color = caption)
            }
        }
    }
}

/** 直接裁切原先排好的段落，避免取子字串重新排版後，多一行或漏掉頁尾。 */
@Composable
private fun PageText(chapter: ChapterPages, parts: List<PagePart>, theme: ReaderTheme, onCenterTap: () -> Unit) {
    val content = remember(parts) {
        AnnotatedString(parts.joinToString("\n") {
            chapter.layouts[it.paragraph].layoutInput.text.text.substring(it.start, it.end)
        })
    }
    Canvas(Modifier.fillMaxSize().padding(vertical = headerHeight).semantics {
        text = content
        onClick("閱讀選單") { onCenterTap(); true }
    }) {
        val active = if (Prefs.textOnly) null else Model.activeEntryId
        val reported = Model.reported
        for (part in parts) {
            val layout = chapter.layouts[part.paragraph]
            val paragraph = chapter.paragraphs[part.paragraph]
            clipRect(top = part.y.toFloat(), bottom = (part.y + part.bottom - part.top).toFloat()) {
                translate(top = (part.y - part.top).toFloat()) {
                    drawText(layout, color = theme.fg)
                    var start = paragraph.indent.length
                    for (sentence in paragraph.sentences) {
                        val end = start + sentence.display.length
                        val id = sentence.entry.id
                        if ((id == active || id in reported) && end > start && end > part.start && start < part.end) {
                            val path = layout.getPathForRange(start, end)
                            if (id == active) drawPath(path, theme.highlight)
                            clipPath(path) { drawText(layout, color = if (id in reported) Color(0xFFD9483B) else theme.fg) }
                        }
                        start = end
                    }
                }
            }
        }
    }
}
