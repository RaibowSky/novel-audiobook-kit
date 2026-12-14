package io.github.raibowsky.audiobookkit

import android.content.Context
import android.content.SharedPreferences
import android.icu.text.Transliterator
import android.util.AtomicFile
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** 一本書：base 是伺服器上放 index.json、chN.json、chN.mp3 的資料夾（相對路徑，結尾帶 /）。 */
data class Book(val id: String, val title: String, val base: String, val cover: String?)

data class ChapterMeta(val num: Int, val title: String, val duration: Double)

/** 一句正文與它在音檔裡的起訖秒數。p 是段落序號，-1 代表章節標題。 */
data class Entry(val id: String, val p: Int, val text: String, val begin: Double, val end: Double)

/** 與網頁版、iOS 版共用的進度格式：章號、秒數、最後更新時間（毫秒）。 */
data class Progress(val num: Int, val pos: Double, val at: Long)

data class Bookmark(
    val id: String, val book: String, val num: Int, val chapterTitle: String,
    val entryId: String, val text: String, val pos: Double, val created: Long,
)

data class Sentence(val entry: Entry, val display: String)

data class Paragraph(val id: Int, val sentences: List<Sentence>) {
    val isTitle get() = id == -1
    val begin get() = sentences.firstOrNull()?.entry?.begin ?: 0.0
    val plainText get() = sentences.joinToString("") { it.display }

    /** 只留下屬於這一段的句子 id，別段的變動就不會讓這一段重畫。 */
    fun own(id: String?): String? = id?.takeIf { wanted -> sentences.any { it.entry.id == wanted } }
    fun own(ids: Set<String>): Set<String> =
        if (ids.isEmpty()) emptySet() else ids.filterTo(HashSet()) { id -> sentences.any { it.entry.id == id } }.ifEmpty { emptySet() }
}

class AuthRequired : Exception("登入已過期，請重新登入")
class HttpError(val code: Int) : Exception("伺服器回應 $code")

/**
 * 對書庫網站的所有請求。網站若在 Cloudflare Access 後面：登入失效時 Access 會把請求
 * 轉址到登入頁，這裡不跟隨轉址，直接回報 AuthRequired。登入 cookie 由系統的 CookieManager 保管。
 */
object Api {
    const val DEFAULT_SERVER = "https://raibowsky.github.io/novel-audiobook-kit"   // 範例網站；在 App 的設定裡改成自己的網址
    const val COOKIE_NAME = "CF_Authorization"

    val base: String get() = Prefs.server.trim().trimEnd('/').ifEmpty { DEFAULT_SERVER }
    fun url(path: String) = "$base/$path"
    fun cookie(): String? = CookieManager.getInstance().getCookie(base)
    fun hasLogin() = cookie()?.contains("$COOKIE_NAME=") == true

    /** 用 Chrome 登入：帶一個隨機 state 出去，回來時要一樣才收下（擋掉別人塞來的登入連結） */
    fun newLoginState(): String {
        val bytes = ByteArray(18).also { java.security.SecureRandom().nextBytes(it) }
        val state = android.util.Base64.encodeToString(bytes, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
        Prefs.loginState = state; Prefs.save()
        return state
    }

    /** Chrome 登入帶回來的 Access 權杖：存成跟 App 內網頁登入一樣的 cookie，到期時間照權杖本身。 */
    fun acceptToken(token: String): Boolean {
        if (token.count { it == '.' } != 2) return false
        val exp = runCatching {
            val payload = android.util.Base64.decode(token.split('.')[1], android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
            JSONObject(String(payload)).optLong("exp", 0)
        }.getOrDefault(0L)
        val maxAge = if (exp > 0) (exp - System.currentTimeMillis() / 1000).coerceAtLeast(60) else 86400L * 30
        CookieManager.getInstance().apply {
            setCookie(base, "$COOKIE_NAME=$token; Path=/; Secure; HttpOnly; Max-Age=$maxAge")
            flush()
        }
        return hasLogin()
    }

    private fun open(path: String, body: String? = null): HttpURLConnection {
        val conn = URL(url(path)).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        cookie()?.let { conn.setRequestProperty("Cookie", it) }
        if (body != null) {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("content-type", "application/json")
            conn.outputStream.use { it.write(body.toByteArray()) }
        }
        when (val code = conn.responseCode) {
            in 200..299 -> return conn
            301, 302, 303, 307, 401, 403 -> { conn.disconnect(); throw AuthRequired() }
            else -> { conn.disconnect(); throw HttpError(code) }
        }
    }

    suspend fun get(path: String): ByteArray = withContext(Dispatchers.IO) {
        val conn = open(path)
        try { conn.inputStream.use { it.readBytes() } } finally { conn.disconnect() }
    }

    suspend fun getText(path: String) = String(get(path), Charsets.UTF_8)

    suspend fun post(path: String, json: JSONObject) = withContext(Dispatchers.IO) {
        open(path, json.toString()).disconnect()
    }

    suspend fun download(path: String, dest: File) = withContext(Dispatchers.IO) {
        val conn = open(path)
        val temp = File(dest.parentFile, dest.name + ".part")
        try {
            dest.parentFile?.mkdirs()
            conn.inputStream.use { input -> temp.outputStream().use { input.copyTo(it) } }
            if (!temp.renameTo(dest)) throw java.io.IOException("無法寫入 ${dest.name}")
        } finally {
            conn.disconnect()
            temp.delete()
        }
    }
}

object Parse {
    fun index(text: String): List<ChapterMeta> {
        val array = JSONArray(text)
        return List(array.length()) {
            val o = array.getJSONObject(it)
            ChapterMeta(o.getInt("num"), o.getString("title"), o.optDouble("duration", 0.0))
        }
    }

    fun entries(text: String): List<Entry> {
        val array = JSONObject(text).getJSONArray("entries")
        return List(array.length()) {
            val o = array.getJSONObject(it)
            Entry(o.getString("id"), o.getInt("p"), o.getString("text"), o.getDouble("begin"), o.getDouble("end"))
        }
    }

    fun progress(text: String): Map<String, Progress> {
        val o = JSONObject(text)
        return o.keys().asSequence().associateWith { key ->
            val p = o.getJSONObject(key)
            Progress(p.getInt("num"), p.optDouble("pos", 0.0), p.optLong("at", 0))
        }
    }

    fun progressJson(map: Map<String, Progress>) = JSONObject().apply {
        map.forEach { (key, p) -> put(key, JSONObject().put("num", p.num).put("pos", p.pos).put("at", p.at)) }
    }.toString()

    fun bookmarks(text: String): List<Bookmark> {
        val array = JSONArray(text)
        return List(array.length()) {
            val o = array.getJSONObject(it)
            Bookmark(o.getString("id"), o.getString("book"), o.getInt("num"), o.getString("chapterTitle"),
                o.getString("entryId"), o.getString("text"), o.getDouble("pos"), o.getLong("created"))
        }
    }

    fun bookmarksJson(list: List<Bookmark>) = JSONArray().apply {
        list.forEach {
            put(JSONObject().put("id", it.id).put("book", it.book).put("num", it.num).put("chapterTitle", it.chapterTitle)
                .put("entryId", it.entryId).put("text", it.text).put("pos", it.pos).put("created", it.created))
        }
    }.toString()

    fun reportIds(text: String): Set<String> {
        val array = JSONArray(text)
        return List(array.length()) { array.getJSONObject(it).getString("id") }.toSet()
    }
}

/** 本機檔案的位置。下載的章節放 files/，讀過的章節文字放 cache/。 */
object Store {
    lateinit var files: File
    lateinit var cache: File

    fun init(context: Context) {
        files = context.filesDir
        cache = File(context.cacheDir, "text").apply { mkdirs() }
    }

    val progressFile get() = File(files, "progress.json")
    val bookmarkFile get() = File(files, "bookmarks.json")
    fun indexFile(id: String) = File(files, "index-$id.json")
    val booksFile get() = File(files, "books.json")
    fun coverFile(id: String) = File(files, "cover-$id")
    fun cacheFile(id: String, num: Int) = File(cache, "$id/ch$num.json")
    val downloads get() = File(files, "downloads")
    fun downloadFile(id: String, num: Int, ext: String) = File(downloads, "$id/ch$num.$ext")

    fun read(file: File): String? = try { if (file.exists()) file.readText() else null } catch (e: Exception) { null }
    /** 進度不可先清空再寫入，否則程序中斷會連上一筆也遺失。 */
    fun writeAtomic(file: File, text: String): Boolean = runCatching {
        val target = AtomicFile(file)
        val stream = target.startWrite()
        try {
            stream.write(text.toByteArray())
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
            throw e
        }
    }.isSuccess

    fun write(file: File, text: String) {
        try { file.parentFile?.mkdirs(); file.writeText(text) } catch (e: Exception) { }
    }
    fun size(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}

/** 使用者設定，存在 SharedPreferences，同時是 Compose 的狀態。 */
object Prefs {
    private lateinit var sp: SharedPreferences

    var fontSize by mutableFloatStateOf(20f)
    var lineSpacing by mutableFloatStateOf(10f)
    var theme by mutableStateOf("paper")
    private var dayTheme = "paper"
    private var nightTheme = "black"
    var paged by mutableStateOf(false)
    var textOnly by mutableStateOf(true)
        private set
    var floatVisible by mutableStateOf(true)
        private set
    var toolbarFolded by mutableStateOf(false)
        private set
    internal var floatPosition by mutableStateOf(FloatPosition())
        private set

    fun updateFloatVisible(on: Boolean) {
        if (floatVisible == on) return
        floatVisible = on
        val edit = sp.edit().putBoolean("floatVisible", on)
        // 切換浮動鍵後展開底部工具列，讓設定入口保持可見。
        if (toolbarFolded) {
            toolbarFolded = false
            edit.putBoolean("toolbarFolded", false)
        }
        edit.apply()
    }

    fun updateToolbarFolded(folded: Boolean) {
        if (toolbarFolded == folded) return
        toolbarFolded = folded
        sp.edit().putBoolean("toolbarFolded", folded).apply()
    }

    private fun Float.safeRatio(fallback: Float): Float =
        if (isFinite()) coerceIn(0f, 1f) else fallback

    internal fun updateFloatPosition(position: FloatPosition) {
        val next = position.copy(
            x = position.x.safeRatio(floatPosition.x),
            y = position.y.safeRatio(floatPosition.y),
        )
        if (floatPosition == next) return
        floatPosition = next
        sp.edit().putFloat("floatX", next.x).putFloat("floatY", next.y)
            .putBoolean("floatDocked", next.docked).apply()
    }

    val playerBookId: String? get() = sp.getString("playerBookId", null)

    fun rememberPlayer(bookId: String?) {
        sp.edit().putString("playerBookId", bookId).apply()
    }

    fun updateTextOnly(on: Boolean) {
        textOnly = on
        val edit = sp.edit().putBoolean("textOnly", on)
        if (on) edit.remove("playerBookId")
        edit.apply()
    }
    var linkChapters by mutableStateOf(false)
    var brightness by mutableFloatStateOf(-1f)   // -1 = 跟隨系統
    var tapScroll by mutableStateOf(true)
    var autoFollow by mutableStateOf(true)
    var traditional by mutableStateOf(false)
    var rate by mutableFloatStateOf(1f)
    var loginState = ""
    var server by mutableStateOf("")

    fun init(context: Context) {
        sp = context.getSharedPreferences("prefs", Context.MODE_PRIVATE)
        fontSize = sp.getFloat("fontSize", 20f)
        lineSpacing = sp.getFloat("lineSpacing", 10f)
        theme = sp.getString("theme", "paper") ?: "paper"
        dayTheme = sp.getString("dayTheme", "paper") ?: "paper"
        nightTheme = sp.getString("nightTheme", "black") ?: "black"
        if (theme == "gray" || theme == "black") nightTheme = theme else dayTheme = theme
        paged = sp.getBoolean("paged", false)
        textOnly = sp.getBoolean("textOnly", true)
        val saved = sp.all
        floatVisible = saved["floatVisible"] as? Boolean ?: true
        toolbarFolded = saved["toolbarFolded"] as? Boolean ?: false
        floatPosition = FloatPosition(
            x = (saved["floatX"] as? Float)?.safeRatio(1f) ?: 1f,
            y = (saved["floatY"] as? Float)?.safeRatio(1f) ?: 1f,
            docked = saved["floatDocked"] as? Boolean ?: true,
        )
        linkChapters = sp.getBoolean("linkChapters", false)
        brightness = sp.getFloat("brightness", -1f)
        tapScroll = sp.getBoolean("tapScroll", true)
        autoFollow = sp.getBoolean("autoFollow", true)
        traditional = sp.getBoolean("traditional", false)
        rate = sp.getFloat("rate", 1f)
        loginState = sp.getString("loginState", "") ?: ""
        server = sp.getString("server", "") ?: ""
    }

    fun toggleNight() {
        theme = if (theme == "gray" || theme == "black") dayTheme else nightTheme
        save()
    }

    fun save() {
        if (theme == "gray" || theme == "black") nightTheme = theme else dayTheme = theme
        sp.edit().putFloat("fontSize", fontSize).putFloat("lineSpacing", lineSpacing).putString("theme", theme)
            .putString("dayTheme", dayTheme).putString("nightTheme", nightTheme).putBoolean("paged", paged)
            .putBoolean("linkChapters", linkChapters)
            .putFloat("brightness", brightness).putBoolean("tapScroll", tapScroll).putBoolean("autoFollow", autoFollow)
            .putBoolean("traditional", traditional).putFloat("rate", rate).putString("server", server)
            .putString("loginState", loginState).apply()
    }
}

object TextConvert {
    private val toTraditional by lazy { Transliterator.getInstance("Hans-Hant") }
    /** 逐字的簡轉繁（系統內建轉換，不做詞彙層級的修正）。 */
    fun traditional(text: String): String = try { toTraditional.transliterate(text) } catch (e: Exception) { text }
}

internal fun clampPosition(seconds: Double, duration: Double): Double {
    val limit = if (duration > 0) (duration - 0.2).coerceAtLeast(0.0) else Double.MAX_VALUE
    return if (seconds.isFinite()) seconds.coerceIn(0.0, limit) else 0.0
}

fun formatTime(seconds: Double): String {
    if (seconds.isNaN() || seconds < 0) return "0:00"
    val total = seconds.toInt()
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1 shl 30 -> "%.1f GB".format(bytes / 1073741824.0)
    bytes >= 1 shl 20 -> "%.1f MB".format(bytes / 1048576.0)
    else -> "%d KB".format(bytes / 1024)
}
