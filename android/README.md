# 有聲書 · Android 2.0

「有聲書」支援 Android 10 以上（minSdk 29），使用 Kotlin、Jetpack Compose 和 Media3。
套件名稱為 `io.github.raibowsky.audiobookkit`。

## 開始閱讀

點書封就能開始閱讀或接續上次的位置。長按書封或點「⋯」查看目錄、書籤與下載。
App 啟動時會向網站取得 `books.json` 和章節目錄，網站新增書籍或章節後不必重裝 App。

- **翻頁**　預設上下連續捲動，往上或往下都能跨章閱讀。在閱讀設定可改用左右滑動翻頁，也可開關點擊翻頁。
- **底欄**　可用單手開啟目錄、切換上一章或下一章，以及調整字級、行距、主題、亮度和繁體顯示。
- **點正文中央**　叫出書籤、夜間模式和進度工具。拖曳章節滑桿可預覽章名，放手才換章。點「章內進度」可在本章內跳轉。
- **長按段落**　可加書籤、複製文字。網站提供回報功能時，也可選擇有問題的句子送出回報。
- **離線閱讀**　從目錄下載單章，或從書籍頁批次下載。離線下載包含文字與音檔。

## 浮動鍵與聽書

預設開啟**純閱讀**。浮動鍵顯示的是點下去會切換到的模式。點「聽書」叫出播放控制，再按底欄的播放鍵開始朗讀。
點「純閱讀」會停止播放、收起播放控制，並關閉雙擊朗讀。

按住浮動鍵可自由拖曳，放在中間就停在原處，靠近左右邊緣會吸附，拖到最底部可停靠左側或右側。
點箭頭收合或展開底欄。收合後仍可從浮動鍵暫停或繼續播放。App 會記住位置和收合狀態。
閱讀設定與書架設定都能隱藏浮動鍵或將它放回右下角。

點時間軸旁的封面、耳機圖示，或書架上的迷你播放列，可開啟全螢幕播放器。
播放器提供聽書目錄、同步字幕、前後跳轉 15 秒、語速與定時。點字幕可跳到該句，手動捲動後可按「回到目前句」恢復跟讀。
收起播放器會回到原畫面，點「邊聽邊讀」會將正文定位到朗讀位置。

App 使用 Android 前景媒體服務，切到其他 App 或關閉螢幕後仍可接續播放。可用鎖定畫面、通知列或耳機按鍵控制。
暫停後若系統回收程序，重新開啟 App 可從迷你播放列手動續播。按 ✕ 會結束聽書並保留進度。

## 閱讀與聽書共用進度

每本書共用一個續讀位置。播放時以聲音為準，暫停後再捲動或切章，進度就會更新到新的閱讀位置。

| 想做的事 | 操作 |
|---|---|
| 聽書時翻看其他章節 | 直接捲動或換章。「看書換章時，聽書也跟著換章」預設關閉 |
| 回到正在朗讀的位置 | 點「回到朗讀」 |
| 改從眼前的文字開始聽 | 在聽書模式點「從這裡聽」，或雙擊指定句子 |
| 調整文字是否自動跟讀 | 在閱讀設定切換「聽書時文字跟著朗讀位置」 |

暫停或切到背景時，App 會立即儲存進度。連到同一個有後端的網站時，App 和網頁透過 `/api/progress` 同步，以較新的紀錄為準。
使用 GitHub Pages 等純靜態網站時，進度只保存在手機上。

## 連到自己的網站

App 預設連到 GitHub Pages 上的[《燈塔郵差》範例網站](https://raibowsky.github.io/novel-audiobook-kit/)。
在書架右上角開啟設定，將「書庫伺服器」改成自己的 HTTPS 網址，例如 `https://audiobook.<你的帳號>.workers.dev`。
按「套用並更新書庫」即可重新載入書單。想回到範例網站時，清空網址再按一次即可。

網站有 Cloudflare Access 保護時，App 會要求登入。可選擇下列兩種方式。

- **用 Chrome 登入（建議）**　在 Chrome 完成登入後，網站的 `/app-login` 頁面會把登入資訊交回 App。
  App 每次都會產生隨機的 `state`，只接受與這次請求相符的回傳值。
- **在 App 內的網頁登入**　若網站啟用了信箱驗證碼（One-time PIN），可在內嵌網頁輸入。使用 Google 帳號時建議選 Chrome。

## 建置

用 [Android Studio](https://developer.android.com/studio) 開啟 `android/` 資料夾，按 Run，
就會裝到接在電腦上的手機（要先開啟 USB 偵錯）或模擬器。

使用命令列建置需要 JDK 17 和 Android SDK 35。在專案根目錄執行下列指令即可跑完 21 個本機單元測試並建置除錯版。

```bash
cd android
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug      # 產出 app/build/outputs/apk/debug/app-debug.apk
```

沒有本機開發環境時，可以使用 GitHub Actions 的 **android** 工作。推送到 GitHub 後，
到該次執行的頁面下載 `app-debug` 壓縮檔，把裡面的 APK 傳到手機安裝（要允許「安裝不明來源的應用程式」）。

除錯版使用建置電腦或該次 Actions 的除錯金鑰簽章。若新舊 APK 的簽章不同，
須先移除舊版才能安裝，手機上的下載和本機進度也會一併清除。
長期使用時，建議建立自己的簽章金鑰並建置正式版。

```bash
keytool -genkeypair -v -keystore my-release.jks -alias reader -keyalg RSA -keysize 2048 -validity 10000
```

在 `android/` 建立 `keystore.properties` 並填入簽章設定。此檔案已列入 `.gitignore`，**不要提交金鑰或密碼**。

```properties
storeFile=my-release.jks
storePassword=...
keyAlias=reader
keyPassword=...
```

然後 `./gradlew :app:assembleRelease`，產出在 `app/build/outputs/apk/release/`。金鑰遺失就無法覆蓋安裝，記得備份。

## 改名

在 `app/src/main/res/values/strings.xml` 修改 App 顯示名稱。
若要更改套件名稱，請一併修改 `app/build.gradle.kts` 的 `namespace`／`applicationId`、
`AndroidManifest.xml` 的登入網址 scheme、`MainActivity.kt` 的 scheme 檢查，以及網站 `site/src/index.js` 的 `APP_SCHEME`。
