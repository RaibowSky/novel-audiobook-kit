package io.github.raibowsky.audiobookkit

/** 同一段內的一組完整文字行。top、bottom 以段首為原點，y 以本頁為原點。 */
internal data class PagePart(
    val paragraph: Int,
    val start: Int,
    val end: Int,
    val top: Int,
    val bottom: Int,
    val y: Int = 0,
)

/** 以實際排好的行分頁，保留原本斷行及標點位置，換頁時省去段間空白。 */
internal fun paginate(lines: Sequence<PagePart>, height: Int, gap: Int): List<List<PagePart>> {
    val pages = mutableListOf<List<PagePart>>()
    var page = mutableListOf<PagePart>()
    var used = 0
    for (line in lines) {
        val previous = page.lastOrNull()
        val continuing = previous?.paragraph == line.paragraph
        val y = if (previous == null || continuing) used else used + gap
        val lineHeight = line.bottom - line.top
        when {
            previous != null && y + lineHeight > height -> {
                pages.add(page)
                page = mutableListOf(line)
                used = lineHeight
            }
            previous != null && continuing -> {
                page[page.lastIndex] = previous.copy(end = line.end, bottom = line.bottom)
                used += lineHeight
            }
            else -> {
                page.add(line.copy(y = y))
                used = y + lineHeight
            }
        }
    }
    if (page.isNotEmpty()) pages.add(page)
    return pages
}

/** 章節檔只有句子的起訖秒數。遇到跨頁的長句，按字元比例估計頁首的位置。 */
internal fun Paragraph.timeAtOffset(offset: Int): Double {
    var remaining = offset.coerceAtLeast(0)
    for ((entry, display) in sentences) {
        if (remaining < display.length) {
            return entry.begin + (entry.end - entry.begin) * remaining / display.length
        }
        remaining -= display.length
    }
    return sentences.lastOrNull()?.entry?.end ?: begin
}

/** 播放器只保留到毫秒。容許截去的尾數，避免暫停後重排時退回上一頁。 */
internal fun DoubleArray.pageAt(position: Double): Int =
    indexOfLast { it <= position + 0.001 }.coerceAtLeast(0)

/** 手動落頁和朗讀換頁同時發生時，保留手勢。跟讀造成的落頁不回寫閱讀進度。 */
internal class PageTurns(initial: Int) {
    private var expected = initial

    sealed interface Turn {
        data class Read(val page: Int) : Turn
        data class Follow(val page: Int) : Turn
    }

    fun settle(page: Int, audioPage: Int?): Turn? = when {
        page != expected -> {
            expected = page
            Turn.Read(page)
        }
        audioPage != null && audioPage != page -> {
            expected = audioPage
            Turn.Follow(audioPage)
        }
        else -> null
    }
}
