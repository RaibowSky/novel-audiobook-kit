package io.github.raibowsky.audiobookkit

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 在 App 內的網頁完成 Cloudflare Access 登入。密碼與驗證碼只在網頁裡輸入；
 * Access 發下來的 cookie 由系統的 CookieManager 保管，App 的請求與音檔串流都帶它。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen() {
    val target = Api.url("api/progress")
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        TopBar("登入書庫") { TextButton(onClick = { Model.needsLogin = false }) { Text("稍後") } }
        val context = androidx.compose.ui.platform.LocalContext.current
        androidx.compose.material3.Button(onClick = {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(Api.url("app-login?state=" + Api.newLoginState()))))
        }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) { Text("用 Chrome 登入（建議）") }
        Text("或在下面的網頁直接登入：", modifier = Modifier.padding(horizontal = 16.dp), fontSize = 12.sp)
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webViewClient = object : WebViewClient() {
                    private var done = false
                    /** 回到書庫網域而且拿到登入 cookie，代表 Access 放行了。 */
                    override fun onPageFinished(view: WebView, url: String) {
                        if (done || Uri.parse(url).host != Uri.parse(target).host || !Api.hasLogin()) return
                        done = true
                        CookieManager.getInstance().flush()
                        Model.loginSucceeded()
                    }
                }
                loadUrl(target)
            }
        })
    }
}
