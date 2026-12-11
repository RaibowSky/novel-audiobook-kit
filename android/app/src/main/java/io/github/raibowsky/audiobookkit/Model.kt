package io.github.raibowsky.audiobookkit

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs
import kotlin.math.floor

enum class TextState { Idle, Loading, Loaded, Failed }

/**
 * App 的全部狀態：書架、章節目錄、進度、書籤、下載，以及「目前正在讀／聽的那一章」。
 * 閱讀與聽書共用同一章、同一個位置（章號 + 秒數），與網頁版、iOS 版的進度互通。
 */
object Model {
    /** 書架：啟動時用上次抓到的 books.json，連上伺服器後以伺服器的 books.json 為準（網站加新書，App 不用改版） */
    val books = mutableStateListOf<Book>()

    private fun parseBooks(text: String): List<Book> {
        val array = org.json.JSONArray(text)
        return List(array.length()) {
            val o = array.getJSONObject(it)
            Book(o.getString("id"), o.getString("title"), o.getString("base"), o.optString("cover").takeIf { c -> c.isNotEmpty() && c != "null" })
        }
    }

    private fun setBooks(list: List<Book>) {
        if (list.isEmpty() || list == books.toList()) return
        books.clear()
        books.addAll(list)
    }

    val indexes = mutableStateMapOf<String, List<ChapterMeta>>()
    val progress = mutableStateMapOf<String, Progress>()
    val bookmarks = mutableStateListOf<Bookmark>()
    val downloaded = mutableStateMapOf<String, Set<Int>>()
    val downloadQueue = mutableStateListOf<Pair<Book, Int>>()
    val covers = mutableStateMapOf<String, ImageBitmap>()
    var needsLogin by mutableStateOf(false)
    var toast by mutableStateOf<String?>(null)

    // 目前這一章
    var book by mutableStateOf<Book?>(null)
    var chapterIndex by mutableIntStateOf(0)
    var paragraphs by mutableStateOf<List<Paragraph>>(emptyList())
    /** 下一章的正文，接在本章後面顯示，讀過去就不用按「下一章」 */
    var nextParagraphs by mutableStateOf<List<Paragraph>>(emptyList())
    private var nextEntries: List<Entry> = emptyList()
    /** 上一章的正文，放在本章前面，往上捲就接得上 */
    var prevParagraphs by mutableStateOf<List<Paragraph>>(emptyList())
    private var prevEntries: List<Entry> = emptyList()
    private var nextJob: Job? = null
    var textState by mutableStateOf(TextState.Idle)
    var textError by mutableStateOf("")
    var activeEntryId by mutableStateOf<String?>(null)
    var reported by mutableStateOf<Set<String>>(emptySet())
    var contentToken by mutableIntStateOf(0)
    var showReader by mutableStateOf(false)

    private var entries: List<Entry> = emptyList()
    /** 新的一章顯示出來時，閱讀器應該捲到的段落 */
    var startParagraph: Int? = null
        private set
    /** 暫停時讀者自己翻到別處：下次按播放從那裡開始 */
    private var pendingReadSeek: Double? = null
    private var textJob: Job? = null
    private var downloadJob: Job? = null
    private var toastJob: Job? = null
    private var lastSave = 0L
    private var lastPush = 0L
    private val scope get() = Playback.scope

    val chapters: List<ChapterMeta> get() = book?.let { indexes[it.id] } ?: emptyList()
    val currentChapter: ChapterMeta? get() = chapters.getOrNull(chapterIndex)
    val hasNext get() = chapterIndex + 1 < chapters.size
    val hasPrevious get() = chapterIndex > 0

    /** 進度相關的事件，只寫到 logcat（adb logcat -s Reader），方便查「為什麼跳回章首」 */
    fun dbg(message: String) { android.util.Log.d("Reader", message) }

    /** 網站沒有後端（GitHub Pages 這類純靜態空間）：進度只存在這台手機，不送伺服器 */
    var noSync = false

    fun display(text: String) = if (Prefs.traditional) TextConvert.traditional(text) else text

    // ---- 啟動與同步 ----

    fun start() {
        Store.read(Store.progressFile)?.let { runCatching { progress.putAll(Parse.progress(it)) } }
        Store.read(Store.booksFile)?.let { runCatching { setBooks(parseBooks(it)) } }
        dbg("start local=" + progress.entries.joinToString { "${it.key}:${it.value.num}@${it.value.pos.toInt()}" })
        Store.read(Store.bookmarkFile)?.let { runCatching { bookmarks.addAll(Parse.bookmarks(it)) } }
        for (b in books) {
            Store.read(Store.indexFile(b.id))?.let { runCatching { indexes[b.id] = Parse.index(it) } }
            loadCover(b)
        }
        scanDownloads()
        scope.launch { refresh() }
    }

    private fun loadCover(b: Book) {
        val file = Store.coverFile(b.id)
        if (!file.exists()) return
        runCatching { BitmapFactory.decodeFile(file.path)?.let { covers[b.id] = it.asImageBitmap() } }
    }

    /** 重新向伺服器要進度、目錄、封面。登入失效時改為要求登入。 */
    suspend fun refresh() {
        try {
            syncProgress()
        } catch (e: AuthRequired) {
            needsLogin = true
            return
        } catch (e: HttpError) {
            if (e.code != 404) { show("連不上伺服器，先用本機資料"); return }
            noSync = true   // 靜態網站：沒有 api/progress
        } catch (e: org.json.JSONException) {
            noSync = true   // 有些靜態空間對任何路徑都回首頁
        } catch (e: Exception) {
            show("連不上伺服器，先用本機資料")
            return
        }
        runCatching {
            val text = Api.getText("books.json")
            setBooks(parseBooks(text))
            Store.write(Store.booksFile, text)
        }
        for (b in books.toList()) {
            loadIndex(b)
            if (covers[b.id] == null && b.cover != null) {
                runCatching {
                    Store.coverFile(b.id).writeBytes(Api.get(b.cover))
                    loadCover(b)
                }
            }
        }
    }

    fun loginSucceeded() {
        needsLogin = false
        scope.launch {
            refresh()
            if (textState == TextState.Failed && book != null) loadChapter(chapterIndex, Playback.position, false)
        }
    }

    fun logout() {
        saveNow()
        Playback.stop()
        android.webkit.CookieManager.getInstance().apply { removeAllCookies(null); flush() }
        needsLogin = true
    }

    private suspend fun loadIndex(b: Book) {
        try {
            val text = Api.getText(b.base + "index.json")
            indexes[b.id] = Parse.index(text)
            Store.write(Store.indexFile(b.id), text)
        } catch (e: AuthRequired) {
            needsLogin = true
        } catch (e: Exception) {
            // 這本還沒上架（404）或暫時離線：保留本機的目錄
        }
    }

    /** 每本書各自比較：時間較新的一方勝出（跟網頁版同一套規則）。 */
    private suspend fun syncProgress() {
        val remote = Parse.progress(Api.getText("api/progress"))
        noSync = false
        for ((id, theirs) in remote) {
            val mine = progress[id]
            if (mine == null || theirs.at > mine.at) {
                if (mine != null && (mine.num != theirs.num || abs(mine.pos - theirs.pos) > 5)) dbg("sync $id server wins ${mine.num}@${mine.pos.toInt()} -> ${theirs.num}@${theirs.pos.toInt()}")
                progress[id] = theirs
            }
        }
        Store.write(Store.progressFile, Parse.progressJson(progress))
        for ((id, mine) in progress.toMap()) {
            val theirs = remote[id]
            if (theirs == null || theirs.at < mine.at) push(id)
        }
    }

    // ---- 進度 ----

    private fun setProgress(id: String, num: Int, pos: Double) {
        val old = progress[id]
        if (old != null && old.num == num && abs(old.pos - pos) < 2) return   // 沒變就不更新時間，舊裝置才不會蓋掉新進度
        progress[id] = Progress(num, floor(pos), System.currentTimeMillis())
        Store.write(Store.progressFile, Parse.progressJson(progress))
    }

    private fun push(id: String) {
        val p = progress[id] ?: return
        if (noSync) return
        lastPush = System.currentTimeMillis()
        scope.launch {
            try {
                Api.post("api/progress", JSONObject().put("book", id).put("num", p.num).put("pos", p.pos.toInt()).put("at", p.at))
            } catch (e: AuthRequired) {
                needsLogin = true
            } catch (e: Exception) { }
        }
    }

    /** 立刻把目前位置存到本機並送上伺服器（暫停、換章、App 退到背景時）。 */
    fun saveNow() {
        val b = book ?: return
        val chapter = currentChapter ?: return
        if (textState != TextState.Loaded && Playback.position <= 0) return
        setProgress(b.id, chapter.num, pendingReadSeek ?: Playback.position)
        push(b.id)
    }

    fun tick(time: Double) {
        updateActive(time)
        val b = book ?: return
        val chapter = currentChapter ?: return
        if (!Playback.exo.isPlaying) return
        pendingReadSeek = null
        val now = System.currentTimeMillis()
        if (now - lastSave > 5000) {
            lastSave = now
            setProgress(b.id, chapter.num, time)
            if (now - lastPush > 15000) push(b.id)
        }
    }

    private fun updateActive(time: Double) {
        val found = entries.firstOrNull { time >= it.begin && time <= it.end + 0.15 }?.id
        if (found != null && found != activeEntryId) activeEntryId = found
    }

    // ---- 開書與換章 ----

    /** 開一本書。沒指定章節就回到上次的位置；已經是目前這一章時不重新載入（不會打斷播放）。 */
    fun open(target: Book, num: Int? = null, position: Double? = null, autoplay: Boolean = false) {
        scope.launch {
            if (indexes[target.id] == null) loadIndex(target)
            val list = indexes[target.id]
            if (list.isNullOrEmpty()) {
                if (!needsLogin) show("這本還沒有章節")
                return@launch
            }
            val current = book
            if (current != null && current != target) {
                saveNow()
                Playback.pause()
            }
            val saved = progress[target.id]
            val wanted = num ?: saved?.num ?: list[0].num
            val index = list.indexOfFirst { it.num == wanted }.coerceAtLeast(0)
            if (book == target && index == chapterIndex && position == null && (textState == TextState.Loaded || textState == TextState.Loading)) {
                if (autoplay) togglePlay(forcePlay = true)
                showReader = true
                return@launch
            }
            book = target
            val start = position ?: if (num == null && saved?.num == list[index].num) saved.pos else 0.0
            dbg("open ${target.id} num=$num saved=${saved?.num}@${saved?.pos?.toInt()} -> ${list[index].num}@${start.toInt()}")
            loadChapter(index, start, autoplay)
            showReader = true
        }
    }

    /** 看書時換章用：已經在畫面上的文字直接沿用，不清空、不重新下載 */
    private class Swap(val prev: List<Entry>?, val cur: List<Entry>, val next: List<Entry>?)
    /** 換章後要對準的段落和段內位移（像素），畫面才不會跳 */
    var anchor: Pair<Int, Float>? = null
    private var switching = false

    fun loadChapter(index: Int, startAt: Double = 0.0, autoplay: Boolean) = loadChapter(index, startAt, autoplay, null)

    private fun loadChapter(index: Int, startAt: Double, autoplay: Boolean, swap: Swap?) {
        val b = book ?: return
        val chapter = chapters.getOrNull(index) ?: return
        chapterIndex = index
        activeEntryId = null
        pendingReadSeek = null
        setProgress(b.id, chapter.num, startAt)
        push(b.id)

        loadAudio(b, chapter, startAt, autoplay)

        textJob?.cancel()
        switching = swap != null
        textJob = scope.launch {
            try { if (swap != null) swapText(b, chapter, startAt, swap) else loadText(b, chapter, startAt, false) } finally { switching = false }
        }
    }

    private fun loadAudio(b: Book, chapter: ChapterMeta, startAt: Double, autoplay: Boolean) {
        val local = Store.downloadFile(b.id, chapter.num, "mp3")
        val uri = if (local.exists()) Uri.fromFile(local) else Uri.parse(Api.url(b.base + "ch${chapter.num}.mp3"))
        val art = Store.coverFile(b.id).takeIf { it.exists() }?.let { runCatching { it.readBytes() }.getOrNull() }
        Playback.load(uri, startAt, autoplay, display(chapter.title), display(b.title), chapter.duration, art)
    }

    /** ✕：結束聽書（不只是暫停）：記下位置、卸掉音檔，通知列和鎖定畫面的播放器就會消失，只剩閱讀 */
    fun endListening() {
        val b = book ?: return
        val chapter = currentChapter ?: return
        val pos = pendingReadSeek ?: Playback.position
        setProgress(b.id, chapter.num, pos)
        push(b.id)
        val length = Playback.duration
        Playback.stop()
        Playback.position = pos; Playback.duration = length   // 進度條停在原處
        pendingReadSeek = pos   // 之後存進度、按播放，都從這裡算
        activeEntryId = null
    }

    /** 進度條拖動：結束聽書後沒有音檔，先記下位置，按播放時從這裡開始 */
    fun seek(seconds: Double) {
        if (Playback.hasItem) Playback.seek(seconds)
        else { pendingReadSeek = seconds; Playback.position = seconds }
    }

    /** 結束聽書之後再播：重新載入這一章的音檔，從指定位置開始 */
    private fun resumeAt(seconds: Double): Boolean {
        if (Playback.hasItem) return false
        val b = book ?: return true
        val chapter = currentChapter ?: return true
        pendingReadSeek = null
        loadAudio(b, chapter, seconds, true)
        return true
    }

    private suspend fun swapText(b: Book, chapter: ChapterMeta, startAt: Double, swap: Swap) {
        nextJob?.cancel()
        val before = chapters.getOrNull(chapterIndex - 1)
        val prev = swap.prev ?: if (before == null) emptyList() else try {
            withTimeout(5000) { fetchEntries(b, before.num, false) }
        } catch (e: TimeoutCancellationException) { emptyList() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        if (!isCurrent(b, chapter)) return
        entries = swap.cur
        prevEntries = prev
        nextEntries = swap.next ?: emptyList()
        reported = emptySet()
        rebuildParagraphs()
        startParagraph = entries.lastOrNull { it.begin <= startAt + 0.2 }?.p ?: paragraphs.firstOrNull()?.id
        textState = TextState.Loaded
        contentToken++
        updateActive(Playback.position)
        if (swap.next == null) loadNextPreview(b)
        runCatching { Parse.reportIds(Api.getText("api/reports?ch=${chapter.num}&book=${b.id}")) }
            .onSuccess { if (isCurrent(b, chapter)) reported = it }
    }

    fun nextChapter() { if (hasNext) loadChapter(chapterIndex + 1, 0.0, Playback.exo.playWhenReady) }
    fun previousChapter() { if (hasPrevious) loadChapter(chapterIndex - 1, 0.0, Playback.exo.playWhenReady) }

    fun reloadText() {
        val b = book ?: return
        val chapter = currentChapter ?: return
        textJob?.cancel()
        textJob = scope.launch { loadText(b, chapter, Playback.position, true) }
    }

    fun chapterEnded() {
        if (Playback.sleepAtChapterEnd) {
            Playback.sleepAtChapterEnd = false
            Playback.pause()
            saveNow()
            return
        }
        if (hasNext) loadChapter(chapterIndex + 1, 0.0, true) else show("已經是最後一章")
    }

    fun playbackFailed() {
        scope.launch {
            try {
                Api.get("api/progress")
                show("音檔載入失敗")
            } catch (e: AuthRequired) {
                needsLogin = true
            } catch (e: Exception) {
                show("沒有網路，這一章還沒下載")
            }
        }
    }

    // ---- 正文 ----

    private fun isCurrent(b: Book, chapter: ChapterMeta) = book == b && currentChapter?.num == chapter.num

    private suspend fun loadText(b: Book, chapter: ChapterMeta, startAt: Double, forceNetwork: Boolean) {
        textState = TextState.Loading
        paragraphs = emptyList()
        nextJob?.cancel()
        nextParagraphs = emptyList()
        nextEntries = emptyList()
        prevParagraphs = emptyList()
        prevEntries = emptyList()
        entries = emptyList()
        reported = emptySet()
        try {
            val loaded = fetchEntries(b, chapter.num, forceNetwork)
            if (!isCurrent(b, chapter)) return
            val before = chapters.getOrNull(chapterIndex - 1)
            val prevLoaded = if (before == null) emptyList() else try {
                withTimeout(5000) { fetchEntries(b, before.num, false) }
            } catch (e: TimeoutCancellationException) { emptyList() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
            if (!isCurrent(b, chapter)) return
            entries = loaded
            prevEntries = prevLoaded
            rebuildParagraphs()
            startParagraph = entries.lastOrNull { it.begin <= startAt + 0.2 }?.p ?: paragraphs.firstOrNull()?.id
            textState = TextState.Loaded
            contentToken++
            updateActive(Playback.position)
            loadNextPreview(b)
            runCatching { Parse.reportIds(Api.getText("api/reports?ch=${chapter.num}&book=${b.id}")) }
                .onSuccess { if (isCurrent(b, chapter)) reported = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AuthRequired) {
            if (!isCurrent(b, chapter)) return
            needsLogin = true
            textError = "需要重新登入"
            textState = TextState.Failed
        } catch (e: Exception) {
            if (!isCurrent(b, chapter)) return
            textError = "正文載入失敗：${e.message ?: e.javaClass.simpleName}"
            textState = TextState.Failed
        }
    }

    /** 已下載 → 讀過的快取 → 網路。讀過的章節離線也能看字。 */
    private suspend fun fetchEntries(b: Book, num: Int, forceNetwork: Boolean): List<Entry> {
        val cache = Store.cacheFile(b.id, num)
        if (!forceNetwork) {
            for (file in listOf(Store.downloadFile(b.id, num, "json"), cache)) {
                val text = Store.read(file) ?: continue
                runCatching { Parse.entries(text) }.getOrNull()?.let { return it }
            }
        }
        val text = Api.getText(b.base + "ch$num.json")
        val parsed = Parse.entries(text)
        Store.write(cache, text)
        return parsed
    }

    private fun group(list: List<Entry>) = list.groupBy { it.p }.toSortedMap().map { (p, items) ->
        Paragraph(p, items.map { Sentence(it, display(it.text)) })
    }

    private fun rebuildParagraphs() {
        paragraphs = group(entries)
        nextParagraphs = group(nextEntries)
        prevParagraphs = group(prevEntries)
    }

    /** 閱讀器重新顯示時該捲到的段落：以目前的播放／閱讀位置為準（背景聽書後回來才不會跳回舊位置） */
    fun resumeParagraph(): Int? {
        val time = pendingReadSeek ?: Playback.position
        return entries.lastOrNull { it.begin <= time + 0.2 }?.p ?: paragraphs.firstOrNull()?.id
    }

    /** 讀者往上捲進了上一章：沒在播放時，直接換成上一章，停在同一段。 */
    fun readIntoPrevious(paragraph: Paragraph, delta: Float) {
        if (Playback.exo.playWhenReady || !hasPrevious || switching) return
        if (prevEntries.isEmpty()) { loadChapter(chapterIndex - 1, paragraph.begin, false); return }
        anchor = paragraph.id to delta
        loadChapter(chapterIndex - 1, paragraph.begin, false, Swap(null, prevEntries, entries))
    }

    /** 背景先抓下一章的文字（只有文字，不動音檔） */
    private fun loadNextPreview(b: Book) {
        val next = chapters.getOrNull(chapterIndex + 1) ?: return
        val current = currentChapter ?: return
        nextJob?.cancel()
        nextJob = scope.launch {
            val loaded = try { fetchEntries(b, next.num, false) } catch (e: CancellationException) { throw e } catch (e: Exception) { return@launch }
            if (!isCurrent(b, current)) return@launch
            nextEntries = loaded
            nextParagraphs = group(loaded)
        }
    }

    /** 讀者捲進了下一章：沒在播放時，直接把下一章變成目前這一章，停在同一段。 */
    fun readIntoNext(paragraph: Paragraph, delta: Float) {
        if (Playback.exo.playWhenReady || !hasNext || switching) return
        if (nextEntries.isEmpty()) { loadChapter(chapterIndex + 1, paragraph.begin, false); return }
        anchor = paragraph.id to delta
        loadChapter(chapterIndex + 1, paragraph.begin, false, Swap(entries, nextEntries, null))
    }

    /** 點兩下：從這一句開始聽（下一章的句子會先換章） */
    fun playEntry(entry: Entry, offset: Int) {
        if (offset > 0) {
            if (hasNext) loadChapter(chapterIndex + 1, entry.begin + 0.01, true)
            return
        }
        if (offset < 0) {
            if (hasPrevious) loadChapter(chapterIndex - 1, entry.begin + 0.01, true)
            return
        }
        if (resumeAt(entry.begin + 0.01)) return
        pendingReadSeek = null
        Playback.seek(entry.begin + 0.01)
        Playback.play()
    }

    fun setTraditional(on: Boolean) {
        Prefs.traditional = on
        Prefs.save()
        if (textState != TextState.Loaded) return
        startParagraph = paragraphId(activeEntryId) ?: startParagraph
        rebuildParagraphs()
        contentToken++
    }

    fun paragraphId(entryId: String?): Int? = entryId?.let { id -> entries.firstOrNull { it.id == id }?.p }

    // ---- 閱讀與聽書的銜接 ----

    /** 閱讀器回報「現在畫面最上面是哪一段」。沒在播放時，閱讀位置就是進度。 */
    fun readerMoved(paragraphId: Int) {
        if (Playback.exo.playWhenReady) return
        dbg("readerMoved p=$paragraphId")
        val b = book ?: return
        val chapter = currentChapter ?: return
        val paragraph = paragraphs.firstOrNull { it.id == paragraphId } ?: return
        pendingReadSeek = paragraph.begin
        setProgress(b.id, chapter.num, paragraph.begin)
        if (System.currentTimeMillis() - lastPush > 15000) push(b.id)
    }

    fun togglePlay(forcePlay: Boolean = false) {
        if (resumeAt(pendingReadSeek ?: progress[book?.id]?.pos ?: 0.0)) return   // 按過 ✕：重新載入音檔
        if (Playback.exo.playWhenReady && Playback.exo.playbackState != androidx.media3.common.Player.STATE_ENDED) {
            if (!forcePlay) Playback.pause()
            return
        }
        pendingReadSeek?.let { if (abs(it - Playback.position) > 1) { dbg("play seeks to reading pos ${it.toInt()} (was ${Playback.position.toInt()})"); Playback.seek(it) } }
        pendingReadSeek = null
        Playback.play()
    }

    fun playFrom(paragraph: Paragraph) {
        if (resumeAt(paragraph.begin + 0.01)) return
        pendingReadSeek = null
        Playback.seek(paragraph.begin + 0.01)
        Playback.play()
    }

    // ---- 書籤 ----

    fun addBookmark(sentence: Sentence) {
        val b = book ?: return
        val chapter = currentChapter ?: return
        if (bookmarks.any { it.book == b.id && it.num == chapter.num && it.entryId == sentence.entry.id }) {
            show("這一句已經有書籤")
            return
        }
        bookmarks.add(0, Bookmark(UUID.randomUUID().toString(), b.id, chapter.num, chapter.title, sentence.entry.id,
            sentence.entry.text.take(80), sentence.entry.begin, System.currentTimeMillis()))
        Store.write(Store.bookmarkFile, Parse.bookmarksJson(bookmarks))
        show("已加入書籤")
    }

    /** 沒指定句子時，取正在朗讀或畫面上的第一句。 */
    fun addBookmarkAtCurrentPosition() {
        val time = pendingReadSeek ?: Playback.position
        val entry = entries.lastOrNull { it.begin <= time + 0.2 } ?: entries.firstOrNull() ?: return
        addBookmark(Sentence(entry, entry.text))
    }

    fun removeBookmark(mark: Bookmark) {
        bookmarks.removeAll { it.id == mark.id }
        Store.write(Store.bookmarkFile, Parse.bookmarksJson(bookmarks))
    }

    // ---- 回報問題（唸錯、斷句、雜音），寫到伺服器的 reports ----

    fun toggleReport(sentence: Sentence, note: String) {
        val b = book ?: return
        val chapter = currentChapter ?: return
        val id = sentence.entry.id
        val remove = reported.contains(id)
        scope.launch {
            try {
                Api.post("api/reports", JSONObject().put("book", b.id).put("ch", chapter.num).put("id", id)
                    .put("text", sentence.entry.text).put("note", note).put("remove", remove))
                reported = if (remove) reported - id else reported + id
                show(if (remove) "已取消回報" else "已回報")
            } catch (e: AuthRequired) {
                needsLogin = true
            } catch (e: Exception) {
                show("送出失敗，請再試一次")
            }
        }
    }

    // ---- 離線下載 ----

    private fun scanDownloads() {
        for (b in books) {
            val names = java.io.File(Store.downloads, b.id).list()?.toList() ?: emptyList()
            val audio = names.filter { it.endsWith(".mp3") }.mapNotNull { it.removePrefix("ch").removeSuffix(".mp3").toIntOrNull() }.toSet()
            val text = names.filter { it.endsWith(".json") }.mapNotNull { it.removePrefix("ch").removeSuffix(".json").toIntOrNull() }.toSet()
            downloaded[b.id] = audio intersect text
        }
    }

    fun isDownloaded(b: Book, num: Int) = downloaded[b.id]?.contains(num) == true
    fun isQueued(b: Book, num: Int) = downloadQueue.any { it.first.id == b.id && it.second == num }

    fun download(b: Book, nums: List<Int>) {
        val fresh = nums.filter { !isDownloaded(b, it) && !isQueued(b, it) }
        if (fresh.isEmpty()) return
        downloadQueue.addAll(fresh.map { b to it })
        if (downloadJob?.isActive == true) return
        downloadJob = scope.launch {
            while (downloadQueue.isNotEmpty()) {
                val (target, num) = downloadQueue.first()
                try {
                    Api.download(target.base + "ch$num.json", Store.downloadFile(target.id, num, "json"))
                    Api.download(target.base + "ch$num.mp3", Store.downloadFile(target.id, num, "mp3"))
                    downloaded[target.id] = (downloaded[target.id] ?: emptySet()) + num
                    if (downloadQueue.isNotEmpty()) downloadQueue.removeAt(0)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AuthRequired) {
                    downloadQueue.clear()
                    needsLogin = true
                } catch (e: Exception) {
                    show("下載中斷：${e.message ?: "網路錯誤"}")
                    downloadQueue.clear()
                }
            }
        }
    }

    fun cancelDownloads() {
        downloadJob?.cancel()
        downloadQueue.clear()
    }

    fun deleteDownload(b: Book, nums: Collection<Int>) {
        for (num in nums) {
            Store.downloadFile(b.id, num, "mp3").delete()
            Store.downloadFile(b.id, num, "json").delete()
        }
        downloaded[b.id] = (downloaded[b.id] ?: emptySet()) - nums.toSet()
    }

    fun clearTextCache() {
        Store.cache.deleteRecursively()
        Store.cache.mkdirs()
    }

    // ---- 提示訊息 ----

    fun show(message: String) {
        toast = message
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(2200)
            toast = null
        }
    }
}
