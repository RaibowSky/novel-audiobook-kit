package io.github.raibowsky.audiobookkit

import android.Manifest
import android.content.ComponentName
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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    private var controller: ListenableFuture<MediaController>? = null
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // 連上播放服務，播放時系統才會顯示媒體通知並讓 App 在背景繼續播
        controller = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent { AppRoot() }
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

    override fun onStop() {
        super.onStop()
        Model.saveNow()
    }

    override fun onDestroy() {
        controller?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }
}

private val Accent = Color(0xFFB86E2D)

@Composable
fun AppRoot() {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) darkColorScheme(primary = Color(0xFFE0A064)) else lightColorScheme(primary = Accent)
    MaterialTheme(colorScheme = colors) {
        var detail by remember { mutableStateOf<Book?>(null) }
        var settings by remember { mutableStateOf(false) }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize()) {
                when {
                    Model.needsLogin -> LoginScreen()
                    Model.showReader -> ReaderScreen()
                    settings -> SettingsScreen { settings = false }
                    detail != null -> BookDetailScreen(detail!!) { detail = null }
                    else -> LibraryScreen(onOpen = { detail = it }, onSettings = { settings = true })
                }
                Model.toast?.let { message ->
                    Text(message, color = Color.White, fontSize = 14.sp,
                        modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 56.dp)
                            .background(Color(0xDD333333), RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 9.dp))
                }
            }
        }
        BackHandler(enabled = !Model.needsLogin && (Model.showReader || settings || detail != null)) {
            when {
                Model.showReader -> { Model.saveNow(); Model.showReader = false }
                settings -> settings = false
                else -> detail = null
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
fun Cover(book: Book, modifier: Modifier = Modifier) {
    val image = Model.covers[book.id]
    val shape = RoundedCornerShape(8.dp)
    if (image != null) {
        Image(image, null, contentScale = ContentScale.Crop, modifier = modifier.aspectRatio(0.75f).clip(shape))
    } else {
        val hue = (abs(book.id.hashCode()) % 360).toFloat()
        Box(modifier.aspectRatio(0.75f).clip(shape).background(Brush.linearGradient(listOf(Color.hsv(hue, 0.45f, 0.62f), Color.hsv(hue, 0.6f, 0.34f))))) {
            Text(Model.display(book.title), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(10.dp))
        }
    }
}

private fun subtitle(book: Book): String {
    val list = Model.indexes[book.id] ?: emptyList()
    val p = Model.progress[book.id] ?: return if (list.isEmpty()) "尚未上架" else "共 ${list.size} 章"
    return "讀到 " + Model.display(list.firstOrNull { it.num == p.num }?.title ?: "第 ${p.num} 章")
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(onOpen: (Book) -> Unit, onSettings: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopBar("書庫") { IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "設定") } }
        val last = Model.books.filter { Model.progress[it.id] != null }.maxByOrNull { Model.progress[it.id]!!.at }
        if (last != null) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)).clickable { Model.open(last) }.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Cover(last, Modifier.width(60.dp))
                Column(Modifier.padding(start = 14.dp).weight(1f)) {
                    Text("繼續閱讀", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(Model.display(last.title), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle(last), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp, end = 20.dp), verticalAlignment = Alignment.Bottom) {
            Text("書架", fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text("長按書本可看目錄、下載", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp, bottom = 2.dp))
        }
        LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.weight(1f).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(Model.books) { book ->
                // 讀過的書直接接著讀；還沒讀過的、或長按，才進書籍頁（目錄、下載）
                Column(Modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(
                    onClick = { if (Model.progress[book.id] != null) Model.open(book) else onOpen(book) },
                    onLongClick = { onOpen(book) }).padding(8.dp)) {
                    Cover(book, Modifier.fillMaxWidth())
                    Text(Model.display(book.title), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                    Text(subtitle(book), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        MiniPlayerBar()
    }
}

/** 首頁底部的迷你播放列：點一下回到正在讀的那一章。 */
@Composable
fun MiniPlayerBar() {
    val book = Model.book
    val chapter = Model.currentChapter
    if (book == null || chapter == null || !Playback.hasItem) {   // 按 ✕ 結束聽書後就收起來
        Spacer(Modifier.navigationBarsPadding())
        return
    }
    Surface(tonalElevation = 3.dp) {
        Row(Modifier.fillMaxWidth().clickable { Model.showReader = true }.navigationBarsPadding().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Cover(book, Modifier.width(34.dp))
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(Model.display(chapter.title), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${formatTime(Playback.position)} / ${formatTime(Playback.duration)}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { Model.togglePlay() }) { Icon(if (Playback.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "播放") }
            IconButton(onClick = { Model.nextChapter() }, enabled = Model.hasNext) { Icon(Icons.Default.SkipNext, "下一章") }
            IconButton(onClick = { Model.endListening() }) { Icon(Icons.Default.Close, "結束播放") }
        }
    }
}

@Composable
fun BookDetailScreen(book: Book, onBack: () -> Unit) {
    val chapters = Model.indexes[book.id] ?: emptyList()
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        TopBar(Model.display(book.title), onBack) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.Download, "下載") }
                DropdownMenu(menu, { menu = false }) {
                    fun next(count: Int) {
                        val current = Model.progress[book.id]?.num ?: chapters.firstOrNull()?.num ?: 1
                        val start = chapters.indexOfFirst { it.num == current }.coerceAtLeast(0)
                        Model.download(book, chapters.drop(start).take(count).map { it.num })
                        menu = false
                    }
                    DropdownMenuItem({ Text("下載接下來 20 章") }, { next(20) })
                    DropdownMenuItem({ Text("下載接下來 50 章") }, { next(50) })
                    if (Model.downloadQueue.isNotEmpty()) {
                        DropdownMenuItem({ Text("停止下載（剩 ${Model.downloadQueue.size} 章）") }, { Model.cancelDownloads(); menu = false })
                    }
                    val done = Model.downloaded[book.id] ?: emptySet()
                    if (done.isNotEmpty()) {
                        DropdownMenuItem({ Text("刪除本書已下載的 ${done.size} 章") }, { Model.deleteDownload(book, done); menu = false })
                    }
                }
            }
        }
        Row(Modifier.padding(20.dp)) {
            Cover(book, Modifier.width(96.dp))
            Column(Modifier.padding(start = 16.dp)) {
                Text(Model.display(book.title), fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val hours = chapters.sumOf { it.duration } / 3600
                Text(if (chapters.isEmpty()) "尚未上架" else "共 %d 章・約 %.0f 小時".format(chapters.size, hours),
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                val count = Model.downloaded[book.id]?.size ?: 0
                if (count > 0) Text("已下載 $count 章", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { Model.open(book) }, enabled = chapters.isNotEmpty()) { Text(if (Model.progress[book.id] == null) "開始閱讀" else "繼續閱讀") }
                    OutlinedButton(onClick = { Model.open(book, autoplay = true) }, enabled = chapters.isNotEmpty()) { Text("聽書") }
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
    var tab by remember { mutableIntStateOf(0) }
    Column(modifier) {
        TabRow(tab) {
            Tab(tab == 0, { tab = 0 }, text = { Text("目錄") })
            Tab(tab == 1, { tab = 1 }, text = { Text("書籤") })
        }
        if (tab == 0) ChapterList(book, onChapter) else BookmarkList(book, onBookmark)
    }
}

@Composable
fun ChapterList(book: Book, onSelect: (Int) -> Unit) {
    var reversed by remember { mutableStateOf(false) }
    val all = Model.indexes[book.id] ?: emptyList()
    val chapters = if (reversed) all.reversed() else all
    val current = Model.progress[book.id]?.num
    val state = rememberLazyListState()
    var jump by remember { mutableLongStateOf(0L) }
    LaunchedEffect(jump, reversed, all.size) {
        val index = chapters.indexOfFirst { it.num == current }
        if (index >= 0) state.scrollToItem((index - 3).coerceAtLeast(0))
    }
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { reversed = !reversed }) { Text(if (reversed) "倒序" else "正序") }
            TextButton(onClick = { jump++ }, enabled = current != null) { Text("回到目前章節") }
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
                        IconButton(onClick = { menu = true }) {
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
    var downloadSize by remember { mutableLongStateOf(0L) }
    var cacheSize by remember { mutableLongStateOf(0L) }
    var confirm by remember { mutableStateOf(false) }
    fun measure() { downloadSize = Store.size(Store.downloads); cacheSize = Store.size(Store.cache) }
    LaunchedEffect(Unit) { measure() }
    Column(Modifier.fillMaxSize()) {
        TopBar("設定", onBack)
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("書庫伺服器", fontWeight = FontWeight.SemiBold)
            OutlinedTextField(Prefs.server, { Prefs.server = it; Prefs.save() }, singleLine = true, placeholder = { Text(Api.DEFAULT_SERVER) }, modifier = Modifier.fillMaxWidth())
            Text("留空使用範例網站 ${Api.DEFAULT_SERVER}。網站若有 Cloudflare Access 保護，連線時會要求登入。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { Model.needsLogin = true }) { Text("重新登入") }
                OutlinedButton(onClick = { Model.logout() }) { Text("登出") }
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("以繁體顯示", Modifier.weight(1f))
                Switch(Prefs.traditional, { Model.setTraditional(it) })
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Text("儲存空間", fontWeight = FontWeight.SemiBold)
            Text("已下載的章節：${formatBytes(downloadSize)}\n文字快取：${formatBytes(cacheSize)}", lineHeight = 24.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { Model.clearTextCache(); measure() }) { Text("清除文字快取") }
                OutlinedButton(onClick = { confirm = true }) { Text("刪除全部下載") }
            }
            Text("下載的章節不需要網路也能讀和聽。讀過的章節文字會自動留在快取裡。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
