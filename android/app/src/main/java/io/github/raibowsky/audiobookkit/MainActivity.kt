package io.github.raibowsky.audiobookkit

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken

class MainActivity : ComponentActivity() {
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            var asked by rememberSaveable { mutableStateOf(false) }
            if (!Prefs.textOnly) {
                DisposableEffect(Unit) {
                    val token = SessionToken(this@MainActivity, ComponentName(this@MainActivity, PlaybackService::class.java))
                    val controller = MediaController.Builder(this@MainActivity, token).buildAsync()
                    onDispose {
                        MediaController.releaseFuture(controller)
                        // 放開控制器只會解除綁定，曾經在背景播放的服務仍可能留在系統媒體列。
                        if (Prefs.textOnly) stopService(android.content.Intent(this@MainActivity, PlaybackService::class.java))
                    }
                }
                // 等使用者真正開始聽書，避免閱讀或切換模式時跳出權限視窗。
                LaunchedEffect(Playback.isPlaying) {
                    if (Build.VERSION.SDK_INT >= 33 && Playback.isPlaying && !asked &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        asked = true
                        askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
            AppRoot()
        }
        handleLogin(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleLogin(intent)
    }

    /** io.github.raibowsky.audiobookkit://login#token=…（Chrome 登入完成後的回呼） */
    private fun handleLogin(intent: android.content.Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "io.github.raibowsky.audiobookkit" || data.host != "login") return
        val params = (data.fragment ?: return).split('&').mapNotNull { kv ->
            kv.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to android.net.Uri.decode(it[1]) }
        }.toMap()
        val token = params["token"] ?: return
        val expected = Prefs.loginState
        Prefs.loginState = ""; Prefs.save()
        setIntent(android.content.Intent(intent).setData(null))
        if (expected.isEmpty() || params["state"] != expected) { Model.show("登入連結不是這支 App 發出的，已忽略"); return }
        if (Api.acceptToken(token)) { Model.loginSucceeded(); Model.show("已登入") } else Model.show("登入失敗，請再試一次")
    }

    override fun onStart() {
        super.onStart()
        Model.onForeground()
    }

    override fun onStop() {
        super.onStop()
        Model.onBackground()
    }

}

private val Accent = Color(0xFFB8421E)

@Composable
fun AppRoot() {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) darkColorScheme(primary = Color(0xFFFFA284), primaryContainer = Color(0xFF482A23), onPrimary = Color(0xFF4A1708))
    else lightColorScheme(primary = Accent, primaryContainer = Color(0xFFFFEDE5))
    MaterialTheme(colorScheme = colors) {
        var detailId by rememberSaveable { mutableStateOf<String?>(null) }
        val detail = Model.books.firstOrNull { it.id == detailId }
        var settings by rememberSaveable { mutableStateOf(false) }
        val screens = rememberSaveableStateHolder()
        fun closeDetail() {
            detailId = null
            screens.removeState("detail")
        }
        // 讓閱讀器內的工具列、選單先處理返回鍵。
        BackHandler(enabled = Model.needsLogin || Model.showPlayer || Model.showReader || settings || detail != null) {
            when {
                Model.needsLogin -> Model.needsLogin = false
                Model.showPlayer -> Model.showPlayer = false
                Model.showReader -> { Model.saveNow(); Model.showReader = false }
                settings -> settings = false
                else -> closeDetail()
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
                when {
                    Model.needsLogin -> LoginScreen()
                    !Prefs.textOnly && Model.showPlayer && Model.hasAudio -> {
                        LaunchedEffect(Model.audioBook?.id, Model.audioChapter?.num) { Model.loadAudioEntries() }
                        AudioPlayerScreen(
                            onCollapse = { Model.showPlayer = false },
                            onRead = { Model.goToAudio(); Model.showPlayer = false },
                        )
                    }
                    Model.showReader -> ReaderScreen()
                    settings -> SettingsScreen { settings = false }
                    detail != null -> screens.SaveableStateProvider("detail") {
                        BookDetailScreen(detail, ::closeDetail)
                    }
                    else -> screens.SaveableStateProvider("library") {
                        LibraryScreen(onOpen = { detailId = it.id }, onSettings = { settings = true })
                    }
                }
                Model.toast?.let { message ->
                    Text(message, color = Color.White, fontSize = 14.sp,
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 56.dp)
                            .background(Color(0xDD333333), RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 9.dp))
                }
            }
        }
    }
}

@Composable
fun TopBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        } else {
            Spacer(Modifier.width(16.dp))
        }
        Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}

@Composable
fun Cover(book: Book, modifier: Modifier = Modifier, shelf: Boolean = false) {
    val image = Model.covers[book.id]
    val shape = RoundedCornerShape(8.dp)
    if (image != null) {
        Image(image, null, contentScale = ContentScale.Crop, modifier = modifier.aspectRatio(0.75f).clip(shape))
    } else {
        val hue = Math.floorMod(book.id.hashCode(), 360).toFloat()
        val gradient = Brush.linearGradient(listOf(Color.hsv(hue, 0.45f, 0.58f), Color.hsv(hue, 0.6f, 0.28f)))
        Box(modifier.aspectRatio(0.75f).clip(shape).background(gradient), contentAlignment = Alignment.Center) {
            Text(Model.display(book.title), color = Color.White, fontSize = if (shelf) 16.sp else 12.sp,
                lineHeight = if (shelf) 22.sp else 16.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = if (shelf) 10.dp else 5.dp)
                    .padding(top = if (shelf) 38.dp else 4.dp, bottom = 6.dp))
        }
    }
}

private fun progressLabel(book: Book): String {
    val chapters = Model.indexes[book.id]
    val saved = Model.progress[book.id]
    if (saved == null) return when {
        chapters == null -> "尚無目錄"
        chapters.isEmpty() -> "尚未上架"
        else -> "未讀 · 共 ${chapters.size} 章"
    }
    val index = chapters?.indexOfFirst { it.num == saved.num } ?: -1
    if (index < 0 || chapters == null) return "讀到第 ${saved.num} 章"
    val duration = chapters[index].duration
    val fraction = if (duration > 0) (saved.pos / duration).coerceIn(0.0, 1.0) else 0.0
    val percent = ((index + fraction) * 100 / chapters.size).toInt()
    return if (percent == 0) "讀到第 ${saved.num} 章" else "已讀 $percent%"
}

@Composable
private fun ContinueReading(book: Book) {
    val saved = Model.progress[book.id] ?: return
    val chapter = Model.indexes[book.id]?.firstOrNull { it.num == saved.num }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .background(MaterialTheme.colorScheme.primaryContainer)
        .clickable(onClickLabel = "繼續閱讀") { Model.open(book) }.padding(14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Cover(book, Modifier.width(64.dp))
        Column(Modifier.padding(horizontal = 12.dp).weight(1f)) {
            Text(Model.display(book.title), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Model.display(chapter?.title ?: "第 ${saved.num} 章"), fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("繼續閱讀  ›", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 6.dp))
        }
        if (!Prefs.textOnly && (!Model.hasAudio || Model.audioBook?.id != book.id)) {
            IconButton(onClick = { Model.open(book, autoplay = true) }) {
                Icon(Icons.Default.Headphones, "接著聽書", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(onOpen: (Book) -> Unit, onSettings: () -> Unit) {
    var recentFirst by rememberSaveable { mutableStateOf(true) }
    var sortMenu by remember { mutableStateOf(false) }
    val state = rememberLazyGridState()
    val recent = Model.books.sortedByDescending { Model.progress[it.id]?.at }
    val last = recent.firstOrNull { Model.progress[it.id] != null }
    Column(Modifier.fillMaxSize()) {
        TopBar("我的書架") {
            Box {
                TextButton(onClick = { sortMenu = true }) {
                    Text(if (recentFirst) "最近閱讀" else "書庫順序")
                    Icon(Icons.Default.KeyboardArrowDown, "排序", Modifier.size(18.dp))
                }
                DropdownMenu(sortMenu, { sortMenu = false }) {
                    fun applyOrder(recent: Boolean) {
                        if (recent != recentFirst) state.requestScrollToItem(0)
                        recentFirst = recent
                        sortMenu = false
                    }
                    DropdownMenuItem({ Text("最近閱讀") }, { applyOrder(true) })
                    DropdownMenuItem({ Text("書庫順序") }, { applyOrder(false) })
                }
            }
            IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "設定") }
        }
        LazyVerticalGrid(GridCells.Adaptive(94.dp), Modifier.weight(1f), state = state,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (last != null) {
                item(span = { GridItemSpan(maxLineSpan) }) { ContinueReading(last) }
            }
            items(if (recentFirst) recent else Model.books, key = { it.id }) { book ->
                val title = Model.display(book.title)
                Column(Modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(
                    onClickLabel = "閱讀$title", onLongClickLabel = "查看目錄與下載",
                    onClick = { if (Model.indexes[book.id]?.isEmpty() == true) onOpen(book) else Model.open(book) },
                    onLongClick = { onOpen(book) })) {
                    Box {
                        Cover(book, Modifier.fillMaxWidth(), shelf = true)
                        IconButton(onClick = { onOpen(book) }, modifier = Modifier.align(Alignment.TopEnd)) {
                            Icon(Icons.Default.MoreHoriz, "$title 的目錄與下載", tint = Color.White,
                                modifier = Modifier.background(Color(0x99000000), RoundedCornerShape(16.dp)).padding(horizontal = 4.dp))
                        }
                    }
                    Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                    Text(progressLabel(book), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        MiniPlayerBar()
    }
}

/** 迷你播放列只讀取聽書狀態，重新啟動後也能顯示上次暫停的位置。 */
@Composable
fun MiniPlayerBar() {
    val book = Model.audioBook
    val chapter = Model.audioChapter
    if (Prefs.textOnly || book == null || chapter == null || !Model.hasAudio) {
        Spacer(Modifier.navigationBarsPadding())
        return
    }
    Surface(tonalElevation = 3.dp) {
        Row(Modifier.fillMaxWidth().clickable(onClickLabel = "開啟聽書播放器") { Model.showPlayer = true }.navigationBarsPadding().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Cover(book, Modifier.width(34.dp))
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(Model.display(book.title), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(Model.display(chapter.title), fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                MiniPlayerTime()
            }
            IconButton(onClick = { Model.togglePlay() }) { Icon(if (Playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, if (Playback.isPlaying) "暫停" else "播放") }
            IconButton(onClick = { Model.nextAudioChapter() }, enabled = Model.hasNextAudio) { Icon(Icons.Default.SkipNext, "聽下一章") }
            IconButton(onClick = { Model.endListening() }) { Icon(Icons.Default.Close, "結束播放") }
        }
    }
}

@Composable
private fun MiniPlayerTime() {
    Text("${formatTime(Model.audioPosition)} / ${formatTime(Model.audioDuration)}", fontSize = 11.sp,
        lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun BookDetailScreen(book: Book, onBack: () -> Unit) {
    val chapters = Model.indexes[book.id] ?: emptyList()
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val done = Model.downloaded[book.id] ?: emptySet()
    if (confirmDelete) {
        AlertDialog(onDismissRequest = { confirmDelete = false },
            title = { Text("刪除本書已下載的 ${done.size} 章？") },
            text = { Text("這會移除已下載的文字與音檔。書籤和閱讀進度會保留。") },
            confirmButton = { TextButton(onClick = { Model.deleteDownload(book, done); confirmDelete = false }) { Text("刪除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } })
    }
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        TopBar(Model.display(book.title), onBack) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.Download, "下載") }
                DropdownMenu(menu, { menu = false }) {
                    val current = Model.progress[book.id]?.num
                    val start = chapters.indexOfFirst { it.num == current }.coerceAtLeast(0)
                    val available = chapters.asSequence().drop(start).map { it.num }
                        .filterNot { it in done || Model.isQueued(book, it) }.take(50).toList()
                    if (available.isEmpty()) {
                        DropdownMenuItem({ Text("目前進度之後沒有待下載章節") }, {}, enabled = false)
                    } else {
                        for (count in listOf(20, 50).map { it.coerceAtMost(available.size) }.distinct()) {
                            DropdownMenuItem({ Text("從目前進度起下載 $count 章") }, {
                                Model.download(book, available.take(count))
                                menu = false
                            })
                        }
                    }
                    if (Model.downloadQueue.isNotEmpty()) {
                        DropdownMenuItem({ Text("停止全部下載（剩 ${Model.downloadQueue.size} 章）") }, { Model.cancelDownloads(); menu = false })
                    }
                    if (done.isNotEmpty()) {
                        DropdownMenuItem({ Text("刪除本書已下載的 ${done.size} 章") }, { confirmDelete = true; menu = false })
                    }
                }
            }
        }
        Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            Cover(book, Modifier.width(84.dp))
            Column(Modifier.padding(start = 16.dp)) {
                Text(Model.display(book.title), fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val duration = remember(chapters) { chapters.sumOf { it.duration } }
                val length = when {
                    duration >= 3600 -> " · 約 %.1f 小時".format(duration / 3600)
                    duration > 0 -> " · 約 ${(duration / 60).toInt().coerceAtLeast(1)} 分鐘"
                    else -> ""
                }
                Text(if (chapters.isEmpty()) progressLabel(book) else "共 ${chapters.size} 章$length",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                if (done.isNotEmpty()) Text("已下載 ${done.size} 章", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { Model.open(book) }, enabled = chapters.isNotEmpty(), contentPadding = PaddingValues(horizontal = 12.dp)) {
                        Text(if (Model.progress[book.id] == null) "開始閱讀" else "繼續閱讀")
                    }
                    if (!Prefs.textOnly) {
                        OutlinedButton(onClick = { Model.open(book, autoplay = true) }, enabled = chapters.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 12.dp)) { Text("聽書") }
                    }
                }
            }
        }
        ContentsTabs(book, Modifier.weight(1f),
            onChapter = { Model.open(book, num = it) },
            onBookmark = { Model.open(book, num = it.num, position = it.pos) })
    }
}

/** 目錄與書籤：書籍頁與閱讀器裡共用。 */
@Composable
fun ContentsTabs(book: Book, modifier: Modifier = Modifier, onChapter: (Int) -> Unit, onBookmark: (Bookmark) -> Unit) {
    var tab by rememberSaveable(book.id) { mutableIntStateOf(0) }
    val tabs = rememberSaveableStateHolder()
    Column(modifier) {
        TabRow(tab) {
            Tab(tab == 0, { tab = 0 }, text = { Text("目錄") })
            Tab(tab == 1, { tab = 1 }, text = { Text("書籤") })
        }
        tabs.SaveableStateProvider(tab) {
            if (tab == 0) ChapterList(book, onChapter) else BookmarkList(book, onBookmark)
        }
    }
}

@Composable
fun ChapterList(book: Book, onSelect: (Int) -> Unit, current: Int? = Model.progress[book.id]?.num) {
    var reversed by rememberSaveable(book.id) { mutableStateOf(false) }
    val all = Model.indexes[book.id] ?: emptyList()
    if (all.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(if (book.id in Model.indexes) "尚未上架" else "尚未取得目錄", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val chapters = if (reversed) all.asReversed() else all
    val index = remember(all, reversed, current) { chapters.indexOfFirst { it.num == current } }
    val target = (index - 1).coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = target)
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = {
                reversed = !reversed
                state.requestScrollToItem(0)
            }) {
                Icon(Icons.Default.SwapVert, "切換排序", Modifier.size(18.dp))
                Text(if (reversed) "最新在前" else "最早在前")
            }
            TextButton(onClick = { state.requestScrollToItem(target) }, enabled = index >= 0) { Text("回到目前章節") }
        }
        LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
            items(chapters, key = { it.num }) { chapter ->
                var menu by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clickable { onSelect(chapter.num) }.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(Model.display(chapter.title), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (chapter.num == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f).padding(vertical = 14.dp))
                    Text(formatTime(chapter.duration), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Box {
                        IconButton(onClick = { menu = true }, enabled = !Model.isQueued(book, chapter.num)) {
                            when {
                                Model.isQueued(book, chapter.num) -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Model.isDownloaded(book, chapter.num) -> Icon(Icons.Default.DownloadDone, "已下載", tint = Color(0xFF3C9A5F), modifier = Modifier.size(20.dp))
                                else -> Icon(Icons.Default.Download, "下載", tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f), modifier = Modifier.size(20.dp))
                            }
                        }
                        DropdownMenu(menu, { menu = false }) {
                            if (Model.isDownloaded(book, chapter.num)) {
                                DropdownMenuItem({ Text("刪除下載") }, { Model.deleteDownload(book, listOf(chapter.num)); menu = false })
                            } else {
                                DropdownMenuItem({ Text("下載這一章") }, { Model.download(book, listOf(chapter.num)); menu = false })
                            }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(start = 20.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
        }
    }
}

@Composable
fun BookmarkList(book: Book, onSelect: (Bookmark) -> Unit) {
    val marks = Model.bookmarks.filter { it.book == book.id }
    if (marks.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("還沒有書籤\n閱讀時長按一段文字，就能加入書籤。", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 22.sp)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(marks, key = { it.id }) { mark ->
            Row(Modifier.fillMaxWidth().clickable { onSelect(mark) }.padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(Model.display(mark.text), fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(Model.display(mark.chapterTitle), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { Model.removeBookmark(mark) }) { Text("刪除") }
            }
            HorizontalDivider(Modifier.padding(start = 20.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        }
    }
}

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    var server by rememberSaveable(Prefs.server) { mutableStateOf(Prefs.server) }
    var downloadSize by remember { mutableLongStateOf(0L) }
    var cacheSize by remember { mutableLongStateOf(0L) }
    var confirm by remember { mutableStateOf(false) }
    fun measure() { downloadSize = Store.size(Store.downloads); cacheSize = Store.size(Store.cache) }
    LaunchedEffect(Unit) { measure() }
    Column(Modifier.fillMaxSize()) {
        TopBar("設定", onBack)
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("閱讀操作", fontWeight = FontWeight.SemiBold)
            Text("點書封直接閱讀，長按可查看目錄和下載。閱讀時點畫面中央開啟工具列，在閱讀設定切換上下捲動或左右翻頁。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextOnlySetting()
            FloatSettings()
            if (!Prefs.textOnly) {
                Text("點書架底部的播放列可回到聽書位置。想稍後接著聽，請按暫停。按 × 會結束聽書並收起播放列。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("以繁體顯示", Modifier.weight(1f))
                Switch(Prefs.traditional, { Model.setTraditional(it) })
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Text("書庫伺服器", fontWeight = FontWeight.SemiBold)
            OutlinedTextField(server, { server = it }, singleLine = true, placeholder = { Text(Api.DEFAULT_SERVER) }, modifier = Modifier.fillMaxWidth())
            Text("留空使用範例網站 ${Api.DEFAULT_SERVER}。網站若有 Cloudflare Access 保護，連線時會要求登入。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = {
                val value = server.trim().trimEnd('/')
                val uri = android.net.Uri.parse(value)
                if (value.isNotEmpty() && (uri.scheme != "https" || uri.host.isNullOrBlank())) {
                    Model.show("請輸入完整的 HTTPS 網址，或留空使用範例網站")
                } else {
                    Model.reloadLibrary(value)
                    onBack()
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("套用並更新書庫") }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(enabled = server == Prefs.server, onClick = { Model.needsLogin = true }) { Text("重新登入") }
                OutlinedButton(onClick = { Model.logout() }) { Text("登出") }
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Text("儲存空間", fontWeight = FontWeight.SemiBold)
            Text("已下載的章節：${formatBytes(downloadSize)}\n文字快取：${formatBytes(cacheSize)}", lineHeight = 24.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { Model.clearTextCache(); measure() }) { Text("清除文字快取") }
                OutlinedButton(onClick = { confirm = true }) { Text("刪除全部下載") }
            }
            Text("閱讀時會自動快取文字。離線下載包含文字與音檔。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (confirm) {
        AlertDialog(onDismissRequest = { confirm = false }, title = { Text("刪除所有已下載的章節？") },
            confirmButton = { TextButton(onClick = {
                for (b in Model.books) Model.deleteDownload(b, Model.downloaded[b.id] ?: emptySet())
                measure(); confirm = false
            }) { Text("刪除") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
    }
}
