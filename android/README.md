# Android App

網頁版在手機關螢幕時，換章常常接不上（見主 README「手機關螢幕聽的限制」）。
這個 App 用 Android 的前景媒體服務播放，關螢幕、切到別的 App 都會照常一章接一章播下去。

Kotlin + Jetpack Compose + Media3，Android 10 以上（minSdk 29）。

## 功能

- 書架、目錄、逐句高亮的閱讀畫面；閱讀和聽書共用同一個位置
- **點兩下句子**就從那句開始播（點到接在前後的上一章／下一章也可以）；點畫面下方／上方翻頁，點中間叫出工具列，長按段落開選單
- **無限下滑**：上一章、下一章直接接在本章前後，沒在播放時讀進去就自動換章
- **書單自動同步**：每次啟動都會讀網站的 `books.json`，網站加新書、新章，App 不用改版
- 背景播放、鎖定畫面／通知列控制、耳機按鍵；按 ✕ 結束聽書（記住位置、收起通知），按播放或點兩下句子再接著聽
- 整本或單章下載，沒網路也能聽
- 書籤、字級、行距、主題、亮度、語速、簡轉繁
- 報錯模式（同網頁版，標記唸錯的句子）
- 進度和網頁版互通（`/api/progress`）；網站沒有後端（GitHub Pages）時，進度只存在手機上

## 連到自己的網站

App 預設連到範例網站（GitHub Pages 上的《燈塔郵差》）。
到 App 右上角的設定，把「伺服器」改成你自己的網址，例如 `https://audiobook.<你的帳號>.workers.dev`。

網站有 Cloudflare Access 保護時，App 會要求登入：

- **用 Chrome 登入（建議）**：在 Chrome 完成登入後，網站的 `/app-login` 頁面會把登入資訊交回 App。
  App 每次會帶一個隨機的 state 出去，回來的 state 不一樣就不收，別人塞來的登入連結不會生效。
- **在 App 內的網頁登入**：Google 帳號通常不允許在 App 內嵌網頁登入；用信箱驗證碼（One-time PIN）的話沒問題。

## 建置

最簡單的方式：用 [Android Studio](https://developer.android.com/studio) 開啟 `android/` 資料夾，按 Run，
就會裝到接在電腦上的手機（要先開啟 USB 偵錯）或模擬器。

命令列（需要 JDK 17 和 Android SDK 35）：

```bash
cd android
./gradlew :app:assembleDebug      # 產出 app/build/outputs/apk/debug/app-debug.apk
```

沒有開發環境也可以：推到 GitHub 後，Actions 的 **android** 工作會自動建置，
到該次執行的頁面下載 `app-debug` 壓縮檔，把裡面的 APK 傳到手機安裝（要允許「安裝不明來源的應用程式」）。

debug 版是用建置它的那台電腦（或那次 Actions）的除錯金鑰簽章的。
換一台電腦或換一次 Actions 建置的 APK，簽章不同，要先移除舊的 App 才能裝（手機上的下載和進度會跟著清掉）。
要長期自己用，建議做一把自己的金鑰並建置正式版：

```bash
keytool -genkeypair -v -keystore my-release.jks -alias reader -keyalg RSA -keysize 2048 -validity 10000
```

在 `android/` 放一個 `keystore.properties`（已列在 `.gitignore`，**不要提交**，金鑰和密碼也不要外流）：

```properties
storeFile=my-release.jks
storePassword=...
keyAlias=reader
keyPassword=...
```

然後 `./gradlew :app:assembleRelease`，產出在 `app/build/outputs/apk/release/`。金鑰遺失就無法覆蓋安裝，記得備份。

## 改名

要改 App 名稱：`app/src/main/res/values/strings.xml`。
要改套件名稱（applicationId）：同時改 `app/build.gradle.kts` 的 `namespace`／`applicationId`、
`AndroidManifest.xml` 的登入網址 scheme、`MainActivity.kt` 的 scheme 檢查，以及網站 `site/src/index.js` 的 `APP_SCHEME`。
