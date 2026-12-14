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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID
import kotlin.math.abs


enum class TextState { Idle, Loading, Loaded, Failed }

/**
 * App 的全部狀態：書架、章節目錄、進度、書籤、下載，以及「目前正在讀／聽的那一章」。
 * 每本書只有一個續讀位置。朗讀中的手動翻閱只改畫面，暫停後再翻閱才更新共用進度。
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
        if (list == books.toList()) return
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
    private var previewJob: Job? = null
    private var reportJob: Job? = null
    private var openJob: Job? = null
    var locateToken by mutableIntStateOf(0)
        private set
    var openLastPage = false
    var textState by mutableStateOf(TextState.Idle)
    var textError by mutableStateOf("")
    var activeEntryId by mutableStateOf<String?>(null)
    var reported by mutableStateOf<Set<String>>(emptySet())
    var contentToken by mutableIntStateOf(0)
    var showReader by mutableStateOf(false)
    var showPlayer by mutableStateOf(false)

    private var entries: List<Entry> = emptyList()
    private var readingPosition by mutableStateOf(0.0)
    private var listening by mutableStateOf<Listening?>(null)
    private var foreground by mutableStateOf(false)
    val audioBook get() = listening?.let { point -> books.firstOrNull { it.id == point.bookId } }
    private val audioChapters get() = listening?.let { indexes[it.bookId] }.orEmpty()
    private val audioIndex get() = audioChapters.indexOfFirst { it.num == listening?.num }
    val audioChapter get() = audioChapters.getOrNull(audioIndex)
    val hasAudio get() = !Prefs.textOnly && audioChapter != null && audioBook != null
    var audioEntries by mutableStateOf<List<Entry>>(emptyList())
        private set

    /** 字幕跟著音檔取，不能為了查字幕切換閱讀章節或寫入閱讀進度。 */
    suspend fun loadAudioEntries() {
        val b = audioBook ?: return
        val ch = audioChapter ?: return
        if (audioEntries.isNotEmpty()) return
        val subtitles = when {
            isCurrent(b, ch) && entries.isNotEmpty() -> entries
            else -> try { fetchEntries(b, ch.num, false) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { return }
        }
        if (listening?.matches(b, ch) == true) audioEntries = subtitles
    }
    val audioPosition get() = if (Playback.hasItem) Playback.position
        else listening?.let { progress[it.bookId]?.pos } ?: 0.0
    val audioDuration get() = if (Playback.hasItem && Playback.duration > 0) Playback.duration else audioChapter?.duration ?: 0.0
    val hasPreviousAudio get() = audioIndex > 0
    val hasNextAudio get() = audioIndex >= 0 && audioIndex + 1 < audioChapters.size
    private val linked get() = listening?.let { it.linked && it.matches(book, currentChapter) } == true
    val followingAudio get() = foreground && linked
    val currentPosition get() = if (linked) audioPosition else readingPosition
    val readingDuration get() = currentChapter?.duration?.takeIf { it > 0 } ?: entries.lastOrNull()?.end ?: 0.0
    private var lastRecorded: Progress? = null
    private var openedDuringPlayback = false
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

    // GitHub Pages 或尚未確認進度 API 的網站只在本機記錄。
    var noSync by mutableStateOf(true)
        private set

    private var refreshJob: Job? = null

    fun reloadLibrary(server: String = Prefs.server) {
        refreshJob?.cancel()
        if (server != Prefs.server) {
            noSync = true
            if (listening != null) endListening()
            Prefs.loginState = ""
            Prefs.server = server
            Prefs.save()
        }
        refreshJob = scope.launch {
            refresh()
            if (textState == TextState.Failed && book != null && !needsLogin) reloadText()
        }
    }

    fun display(text: String) = if (Prefs.traditional) TextConvert.traditional(text) else text

    // ---- 啟動與同步 ----

    fun start() {
        runCatching {
            val data = android.util.AtomicFile(Store.progressFile).readFully()
            progress.putAll(Parse.progress(data.toString(Charsets.UTF_8)))
        }
        Store.read(Store.booksFile)?.let { runCatching { setBooks(parseBooks(it)) } }
        Store.read(Store.bookmarkFile)?.let { runCatching { bookmarks.addAll(Parse.bookmarks(it)) } }
        for (b in books) {
            Store.read(Store.indexFile(b.id))?.let { runCatching { indexes[b.id] = Parse.index(it) } }
            loadCover(b)
        }
        // 播放器也從每本書共用的進度恢復。
        listening = restorePlayer(Prefs.textOnly, Prefs.playerBookId, progress)
        scanDownloads()
        reloadLibrary()
    }

    private fun loadCover(b: Book) {
        val file = Store.coverFile(b.id)
        if (!file.exists()) return
        runCatching { BitmapFactory.decodeFile(file.path)?.let { covers[b.id] = it.asImageBitmap() } }
    }

    /** 重新向伺服器要進度、目錄、封面。登入失效時改為要求登入。 */
    private suspend fun refresh() {
        noSync = true
        try {
            val text = Api.getText("books.json")
            setBooks(parseBooks(text))
            Store.write(Store.booksFile, text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AuthRequired) {
            needsLogin = true
            return
        } catch (e: Exception) {
            show("書單載入失敗，先用本機資料")
            return
        }
        try {
            syncProgress()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AuthRequired) {
            needsLogin = true
            return
        } catch (e: HttpError) {
            if (e.code != 404) show("暫時無法同步，先用本機進度")
        } catch (e: org.json.JSONException) {
            // 部分靜態空間對不存在的 API 路徑回傳首頁。
        } catch (e: Exception) {
            show("暫時無法同步，先用本機進度")
        }
        for (b in books.toList()) {
            if (!kotlin.coroutines.coroutineContext.isActive) return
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
        reloadLibrary()
    }

    fun logout() {
        saveNow()
        refreshJob?.cancel()
        noSync = true
        Playback.stop()
        checkpoint(null)
        openJob?.cancel()
        textJob?.cancel()
        previewJob?.cancel()
        reportJob?.cancel()
        book = null
        showReader = false
        showPlayer = false
        textState = TextState.Idle
        android.webkit.CookieManager.getInstance().apply { removeAllCookies(null); flush() }
        needsLogin = true
    }

    private suspend fun loadIndex(b: Book) {
        try {
            val text = Api.getText(b.base + "index.json")
            val list = Parse.index(text)
            val current = currentChapter?.takeIf { book?.id == b.id }
            if (current != null) {
                val newIndex = list.indexOfFirst { it.num == current.num }
                if (newIndex < 0) return // 目錄更新時不能把正在播放的章節對到別章
                chapterIndex = newIndex
            }
            indexes[b.id] = list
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
        val catalog = books.mapTo(mutableSetOf()) { it.id }
        noSync = false
        for ((id, theirs) in remote) {
            if (id !in catalog) continue
            val mine = progress[id]
            if (mine == null || theirs.at > mine.at) {
                if (listening?.controlsProgress(id, Playback.exo.playWhenReady) == true) continue
                if (listening?.bookId == id) {
                    // 閒置播放器不得用過期的音源回寫遠端剛同步的位置。
                    detach()
                    Playback.stop()
                    checkpoint(Listening(id, theirs.num, linked = false))
                }
                progress[id] = theirs
            }
        }
        saveProgressFile()
        for ((id, mine) in progress.toMap()) {
            if (id !in catalog) continue
            val theirs = remote[id]
            if (theirs == null || theirs.at < mine.at) push(id)
        }
    }

    // ---- 進度 ----

    private fun recordPosition(seconds: Double = currentPosition) {
        val id = book?.id ?: return
        val num = currentChapter?.num ?: return
        val point = listening
        if (point?.controlsProgress(id, Playback.exo.playWhenReady) == true) return
        if (point?.bookId == id && !linked) {
            // 暫停後繼續閱讀：卸載舊音源，播放鍵從新的共用進度開始。
            if (Playback.hasItem) Playback.stop()
            checkpoint(point.copy(num = num, linked = false))
        }
        writeProgress(id, num, seconds)
    }

    private fun writeProgress(id: String, num: Int, seconds: Double) {
        val old = progress[id]
        if (old != null && old.num == num && abs(old.pos - seconds) < 0.001) {
            if (book?.id == id) lastRecorded = old
            return
        }
        val updated = Progress(num, seconds, System.currentTimeMillis())
        progress[id] = updated
        if (book?.id == id) lastRecorded = updated
        saveProgressFile()
    }

    private fun saveProgressFile() {
        if (!Store.writeAtomic(Store.progressFile, Parse.progressJson(progress))) show("閱讀進度儲存失敗")
    }

    private fun push(id: String) {
        if (noSync || books.none { it.id == id }) return
        val p = progress[id] ?: return
        lastPush = System.currentTimeMillis()
        scope.launch {
            try {
                Api.post("api/progress", JSONObject().put("book", id).put("num", p.num).put("pos", p.pos).put("at", p.at))
            } catch (e: AuthRequired) {
                needsLogin = true
            } catch (e: Exception) { }
        }
    }

    private fun checkpoint(value: Listening?) {
        if (listening == value) return
        if (value?.bookId != listening?.bookId || value?.num != listening?.num) audioEntries = emptyList()
        listening = value
        if (Prefs.playerBookId != value?.bookId) Prefs.rememberPlayer(value?.bookId)
    }

    private fun saveAudio(seconds: Double) {
        val point = listening ?: return
        writeProgress(point.bookId, point.num, seconds)
    }

    fun onBackground() {
        foreground = false
        saveNow()
    }

    fun onForeground() {
        foreground = true
        if (showReader && listening?.linked == true && Prefs.autoFollow) goToAudio()
    }

    /** 暫停／離開時先完成本機寫入，不等待網路，也不依賴程序的結束回呼。 */
    fun saveNow() {
        if (Playback.hasItem) {
            if (Playback.exo.isPlaying) Playback.position = Playback.exo.currentPosition / 1000.0
            saveAudio(Playback.position)
        }
        val audioId = listening?.bookId
        if (audioId != null) push(audioId)
        val readerId = book?.id ?: return
        if (readerId != audioId && textState == TextState.Loaded && lastRecorded == progress[readerId]) push(readerId)
    }

    fun tick(time: Double) {
        if (!Playback.exo.isPlaying) return
        if (followingAudio) updateActive(time)
        val now = System.currentTimeMillis()
        if (now - lastSave > 5000) {
            lastSave = now
            saveAudio(time)
            val point = listening ?: return
            if (now - lastPush > 15000) push(point.bookId)
        }
    }

    private fun updateActive(time: Double) {
        activeEntryId = if (linked)
            entries.lastOrNull { it.begin <= time }?.takeIf { time <= it.end + 0.15 }?.id
        else null
    }

    private fun detach() {
        val point = listening ?: return
        if (!point.linked) return
        readingPosition = currentPosition
        checkpoint(point.copy(linked = false))
        activeEntryId = null
    }

    // ---- 開書與換章 ----

    /** 開一本書。沒指定章節就回到上次的位置；已經是目前這一章時不重新載入（不會打斷播放）。 */
    fun open(target: Book, num: Int? = null, position: Double? = null, autoplay: Boolean = false) {
        openJob?.cancel()
        openJob = scope.launch {
            if (indexes[target.id] == null) loadIndex(target)
            val list = indexes[target.id]
            if (list.isNullOrEmpty()) {
                if (!needsLogin) show("這本還沒有章節")
                return@launch
            }
            if (autoplay && Prefs.textOnly) return@launch
            if (autoplay && hasAudio && audioBook?.id == target.id && num == null) {
                showPlayer = true
                togglePlay(forcePlay = true)
                return@launch
            }
            val saved = progress[target.id]
            val wanted = num ?: saved?.num ?: list[0].num
            val index = list.indexOfFirst { it.num == wanted }.coerceAtLeast(0)
            val start = position ?: if (saved?.num == list[index].num) saved.pos else 0.0
            if (autoplay) {
                if (book != null) saveNow()
                startAudio(target, list[index], start, true, true)
                showPlayer = true
                return@launch
            }
            val sameBook = book?.id == target.id
            if (sameBook && index == chapterIndex && position == null &&
                (linked || textState == TextState.Loading ||
                    (saved == lastRecorded && saved?.num == wanted && abs(saved.pos - readingPosition) < 0.001)) &&
                (textState == TextState.Loaded || textState == TextState.Loading)) {
                showReader = true
                return@launch
            }
            if (book != null && !sameBook) saveNow()
            val point = listening
            val resumeLinked = num == null && point != null && point.matches(target, list[index]) &&
                (Playback.isPlaying || abs(start - audioPosition) < 1)
            if (resumeLinked) checkpoint(point!!.copy(linked = true)) else detach()
            book = target
            if (!resumeLinked && num != null) handleReadingJump(list[index], start)
            loadChapter(index, start)
            showReader = true
        }
    }

    /** 看書時換章用：已經在畫面上的文字直接沿用，不清空、不重新下載 */
    private class Swap(val prev: List<Entry>?, val cur: List<Entry>, val next: List<Entry>?)
    /** 換章後要對準的段落和段內位移（像素），畫面才不會跳 */
    var anchor: Pair<Int, Float>? = null
    private fun handleReadingJump(chapter: ChapterMeta, start: Double) {
        val b = book ?: return
        val old = listening ?: return
        val target = old.afterReading(b.id, chapter.num, Prefs.linkChapters && Playback.exo.playWhenReady)
        if (target.linked) startAudio(b, chapter, start, true, true)
        else detach()
    }

    private fun loadChapter(index: Int, startAt: Double, swap: Swap? = null, lastPage: Boolean = false) {
        val b = book ?: return
        val chapter = chapters.getOrNull(index) ?: return
        textJob?.cancel()
        previewJob?.cancel()
        reportJob?.cancel()
        if (swap == null) anchor = null
        openLastPage = lastPage
        chapterIndex = index
        activeEntryId = null
        lastRecorded = progress[b.id]
        openedDuringPlayback = !linked && listening?.controlsProgress(b.id, Playback.exo.playWhenReady) == true
        readingPosition = startAt

        if (swap != null) {
            displayText(b, chapter, swap)
        } else {
            textJob = scope.launch { loadText(b, chapter, false) }
        }
    }

    private fun startAudio(b: Book, chapter: ChapterMeta, startAt: Double, autoplay: Boolean, follow: Boolean) {
        if (Prefs.textOnly) return
        if (audioBook?.id != b.id) {
            if (Playback.hasItem) saveNow()
            Playback.setSleep(null)
        }
        writeProgress(b.id, chapter.num, startAt)
        checkpoint(Listening(b.id, chapter.num, follow))
        val local = Store.downloadFile(b.id, chapter.num, "mp3")
        val uri = if (local.exists()) Uri.fromFile(local) else Uri.parse(Api.url(b.base + "ch${chapter.num}.mp3"))
        val art = Store.coverFile(b.id).takeIf { it.exists() }?.let { runCatching { it.readBytes() }.getOrNull() }
        Playback.load(uri, startAt, autoplay, display(chapter.title), display(b.title), chapter.duration, art)
    }

    fun openPlayer() {
        if (Prefs.textOnly) return
        if (!hasAudio) listenHere()
        showPlayer = hasAudio
    }

    fun setTextOnly(on: Boolean) {
        if (on == Prefs.textOnly) return
        if (on) {
            openJob?.cancel()
            endListening()
        }
        Prefs.updateTextOnly(on)
        if (!on) Prefs.updateToolbarFolded(false)
        show(if (on) "已切回純閱讀" else "已切換聽書，按播放開始朗讀")
    }

    fun endListening() {
        val keepReading = showReader && !showPlayer && !linked && listening != null &&
            listening?.bookId == book?.id && lastRecorded == book?.let { progress[it.id] }
        showPlayer = false
        saveNow()
        if (linked) readingPosition = audioPosition
        Playback.stop()
        checkpoint(null)
        activeEntryId = null
        if (keepReading && textState == TextState.Loaded) {
            recordPosition()
            book?.let { push(it.id) }
        }
    }

    /** 跳到音訊斷點，不經過中間各章，也不重新載入播放器。 */
    fun goToAudio() {
        val b = audioBook ?: return
        val index = audioIndex
        if (index < 0) return
        val seconds = audioPosition
        val point = listening ?: return
        checkpoint(point.copy(linked = true))
        if (book?.id != b.id || chapterIndex != index || textState != TextState.Loaded) {
            book = b
            loadChapter(index, seconds)
        } else {
            anchor = null
            updateActive(seconds)
            recordPosition(seconds)
            locateToken++
        }
        showReader = true
    }

    fun seek(seconds: Double) {
        if (linked) seekAudio(seconds) else {
            readingPosition = clampPosition(seconds, readingDuration)
            locateToken++
            if (textState == TextState.Loaded) recordPosition()
        }
    }

    fun seekAudio(seconds: Double) {
        val target = clampPosition(seconds, audioDuration)
        if (Playback.hasItem) Playback.seek(target)
        externalSeek(target)
    }

    fun externalSeek(seconds: Double) {
        saveAudio(seconds)
        if (linked) {
            updateActive(seconds)
            locateToken++
        }
    }

    /** 本章先顯示，鄰章和問題回報都在背景取得。 */
    private fun displayText(b: Book, chapter: ChapterMeta, swap: Swap) {
        entries = swap.cur
        prevEntries = swap.prev.orEmpty()
        nextEntries = swap.next.orEmpty()
        reported = emptySet()
        rebuildParagraphs()
        textState = TextState.Loaded
        contentToken++
        updateActive(currentPosition)
        // 載入期間可能有背景聽書換章或較新的遠端進度，這時不能回寫過時的起點。
        val stillCurrent = progress[b.id] == lastRecorded || linked
        // 播放中翻看的章節若較晚載入，不能因使用者剛好按了暫停就變成新進度。
        val preview = openedDuringPlayback && listening?.bookId == b.id && !linked
        if (!openLastPage && stillCurrent && !preview) {
            recordPosition()
            push(b.id)
        }
        loadPreviews()
        if (noSync) return
        reportJob = scope.launch {
            runCatching { Parse.reportIds(Api.getText("api/reports?ch=${chapter.num}&book=${b.id}")) }
                .onSuccess { if (isCurrent(b, chapter)) reported = it }
        }
    }

    fun nextChapter() {
        jumpToChapter(chapterIndex + 1)
    }

    fun jumpToChapter(index: Int) {
        if (index == chapterIndex || index !in chapters.indices) return
        handleReadingJump(chapters[index], 0.0)
        loadChapter(index, 0.0)
    }

    fun previousChapter(lastPage: Boolean = false) {
        if (!hasPrevious) return
        if (!lastPage) return jumpToChapter(chapterIndex - 1)
        detach()
        loadChapter(chapterIndex - 1, 0.0, lastPage = true)
    }

    fun commitLastPage(seconds: Double) {
        openLastPage = false
        readingPosition = seconds
        currentChapter?.let { handleReadingJump(it, seconds) }
        recordPosition()
    }

    fun nextAudioChapter() = changeAudio(1, Playback.isPlaying)
    fun previousAudioChapter() = changeAudio(-1, Playback.isPlaying)

    fun selectAudioChapter(num: Int) {
        val index = audioChapters.indexOfFirst { it.num == num }
        if (index < 0) return
        if (index == audioIndex) togglePlay(forcePlay = true)
        else changeAudio(index - audioIndex, true)
    }

    private fun changeAudio(offset: Int, autoplay: Boolean) {
        val b = audioBook ?: return
        val index = audioIndex + offset
        val chapter = audioChapters.getOrNull(index) ?: return
        val follow = listening?.linked == true && Prefs.autoFollow
        if (!follow) detach()
        if (Playback.hasItem || autoplay) startAudio(b, chapter, 0.0, autoplay, follow)
        else {
            writeProgress(b.id, chapter.num, 0.0)
            checkpoint(Listening(b.id, chapter.num, follow))
        }
        if (follow && foreground && showReader) goToAudio()
    }

    fun reloadText() {
        val b = book ?: return
        val chapter = currentChapter ?: return
        textJob?.cancel()
        previewJob?.cancel()
        reportJob?.cancel()
        textJob = scope.launch { loadText(b, chapter, true) }
    }

    fun chapterEnded() {
        if (Playback.sleepAtChapterEnd || !hasNextAudio) {
            if (!hasNextAudio) show("已經是最後一章")
            Playback.sleepAtChapterEnd = false
            Playback.pause()
            saveNow()
            return
        }
        changeAudio(1, true)
    }

    fun playbackFailed() {
        scope.launch {
            try {
                Api.get("books.json")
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

    private suspend fun loadText(b: Book, chapter: ChapterMeta, forceNetwork: Boolean) {
        textState = TextState.Loading
        paragraphs = emptyList()
        nextParagraphs = emptyList()
        nextEntries = emptyList()
        prevParagraphs = emptyList()
        prevEntries = emptyList()
        entries = emptyList()
        reported = emptySet()
        try {
            val loaded = fetchEntries(b, chapter.num, forceNetwork)
            if (!isCurrent(b, chapter)) return
            displayText(b, chapter, Swap(null, loaded, null))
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
    private suspend fun fetchEntries(b: Book, num: Int, forceNetwork: Boolean): List<Entry> = withContext(Dispatchers.IO) {
        val cache = Store.cacheFile(b.id, num)
        if (!forceNetwork) {
            for (file in listOf(Store.downloadFile(b.id, num, "json"), cache)) {
                val text = Store.read(file) ?: continue
                runCatching { Parse.entries(text) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
            }
        }
        val text = Api.getText(b.base + "ch$num.json")
        val parsed = Parse.entries(text)
        require(parsed.isNotEmpty()) { "這一章沒有正文" }
        Store.write(cache, text)
        parsed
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
        val time = currentPosition
        return entries.lastOrNull { it.begin <= time + 0.001 }?.p ?: paragraphs.firstOrNull()?.id
    }

    fun readIntoPrevious(paragraph: Paragraph, delta: Float, seconds: Double) {
        if (!hasPrevious || prevEntries.isEmpty()) return
        anchor = paragraph.id to delta
        handleReadingJump(chapters[chapterIndex - 1], seconds)
        loadChapter(chapterIndex - 1, seconds, Swap(null, prevEntries, entries))
    }

    fun setPaged(paged: Boolean) {
        if (Prefs.paged == paged) return
        Prefs.paged = paged
        Prefs.save()
        anchor = null
        loadPreviews()
    }

    private fun loadPreviews() {
        previewJob?.cancel()
        if (Prefs.paged || textState != TextState.Loaded) return
        val b = book ?: return
        val current = currentChapter ?: return
        previewJob = scope.launch {
            if (nextEntries.isEmpty()) launch { loadPreview(b, current, 1) }
            if (prevEntries.isEmpty()) launch { loadPreview(b, current, -1) }
        }
    }

    private suspend fun loadPreview(b: Book, current: ChapterMeta, offset: Int) {
        val chapter = chapters.getOrNull(chapterIndex + offset) ?: return
        val loaded = try { fetchEntries(b, chapter.num, false) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { return }
        if (!isCurrent(b, current) || chapters.getOrNull(chapterIndex + offset) != chapter) return
        if (offset > 0) {
            nextEntries = loaded
            nextParagraphs = group(loaded)
        } else {
            prevEntries = loaded
            prevParagraphs = group(loaded)
        }
    }

    fun readIntoNext(paragraph: Paragraph, delta: Float, seconds: Double) {
        if (!hasNext || nextEntries.isEmpty()) return
        anchor = paragraph.id to delta
        handleReadingJump(chapters[chapterIndex + 1], seconds)
        loadChapter(chapterIndex + 1, seconds, Swap(entries, nextEntries, null))
    }

    /** 雙擊和「從這裡聽」才主動把聲音帶到文字所在位置。 */
    fun playEntry(entry: Entry, offset: Int) {
        if (Prefs.textOnly) return
        val b = book ?: return
        val index = chapterIndex + offset
        val chapter = chapters.getOrNull(index) ?: return
        val seconds = entry.begin + 0.01
        startAudio(b, chapter, seconds, true, true)
        if (offset != 0) loadChapter(index, seconds)
        else {
            updateActive(seconds)
            locateToken++
        }
    }

    fun setTraditional(on: Boolean) {
        Prefs.traditional = on
        Prefs.save()
        if (textState != TextState.Loaded) return
        rebuildParagraphs()
        contentToken++
    }

    fun paragraphId(entryId: String?): Int? = entryId?.let { id -> entries.firstOrNull { it.id == id }?.p }

    // ---- 閱讀與聽書的銜接 ----

    /** 只在手動捲停或翻頁後呼叫。跟讀產生的畫面位移不能回寫播放器。 */
    fun readerMovedTo(seconds: Double) {
        if (textState != TextState.Loaded) return
        val b = book ?: return
        detach()
        readingPosition = seconds
        recordPosition(seconds)
        if (System.currentTimeMillis() - lastPush > 15000) push(b.id)
    }

    fun listenHere() {
        if (Prefs.textOnly) return
        val b = book ?: return
        val chapter = currentChapter ?: return
        startAudio(b, chapter, currentPosition, true, true)
        updateActive(audioPosition)
    }

    fun togglePlay(forcePlay: Boolean = false) {
        if (Prefs.textOnly) return
        val b = audioBook ?: return listenHere()
        val chapter = audioChapter ?: return listenHere()
        if (!Playback.hasItem) {
            val follow = listening?.linked == true || (book?.id == b.id && currentChapter?.num == chapter.num &&
                abs(readingPosition - audioPosition) < 0.001)
            startAudio(b, chapter, audioPosition, true, follow)
        } else if (Playback.exo.playbackState == androidx.media3.common.Player.STATE_ENDED && hasNextAudio) {
            changeAudio(1, true)
        } else if (Playback.exo.playWhenReady) {
            if (!forcePlay) Playback.pause()
        } else Playback.play()
    }

    fun playFrom(paragraph: Paragraph) {
        paragraph.sentences.firstOrNull()?.let { playEntry(it.entry, 0) }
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
        val time = currentPosition
        val entry = entries.lastOrNull { it.begin <= time + 0.001 } ?: entries.firstOrNull() ?: return
        addBookmark(Sentence(entry, entry.text))
    }

    fun removeBookmark(mark: Bookmark) {
        bookmarks.removeAll { it.id == mark.id }
        Store.write(Store.bookmarkFile, Parse.bookmarksJson(bookmarks))
    }

    // ---- 回報問題（唸錯、斷句、雜音），寫到伺服器的 reports ----

    fun toggleReport(sentence: Sentence, note: String) {
        if (noSync) return
        val b = book ?: return
        val chapter = currentChapter ?: return
        val id = sentence.entry.id
        val remove = reported.contains(id)
        scope.launch {
            try {
                Api.post("api/reports", JSONObject().put("book", b.id).put("ch", chapter.num).put("id", id)
                    .put("text", sentence.entry.text).put("note", note).put("remove", remove))
                if (isCurrent(b, chapter)) reported = if (remove) reported - id else reported + id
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
