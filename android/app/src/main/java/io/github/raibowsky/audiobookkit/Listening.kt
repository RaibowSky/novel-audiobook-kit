package io.github.raibowsky.audiobookkit

/** 只描述這次播放器載入哪一章，秒數與斷點一律取自共用進度。 */
internal data class Listening(val bookId: String, val num: Int, val linked: Boolean) {
    fun matches(book: Book?, chapter: ChapterMeta?) = book?.id == bookId && chapter?.num == num

    fun controlsProgress(targetId: String, playing: Boolean) = bookId == targetId && playing

    fun afterReading(targetId: String, chapter: Int, linkChapters: Boolean): Listening =
        if (linkChapters && targetId == bookId) copy(num = chapter, linked = true)
        else copy(linked = false)
}

/** 程序重建時只記住哪本書開著播放器，位置一律以最新的共用進度為準。 */
internal fun restorePlayer(textOnly: Boolean, bookId: String?, progress: Map<String, Progress>): Listening? {
    if (textOnly || bookId == null) return null
    return progress[bookId]?.let { Listening(bookId, it.num, linked = true) }
}
