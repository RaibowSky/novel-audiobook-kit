# 有聲書工作流範本

把一本小說（txt / md）做成**逐句同步**的有聲書網站：播放時目前這句會高亮，點任何一句就跳過去聽，
聽到唸錯的句子可以直接在網頁上標記，再只重生那幾句、拼回原本的章節。

適合長篇連載（上千章）：每句單獨生成，任何一句都能單獨重做，不必整章重來。

**線上範例：https://raibowsky.github.io/novel-audiobook-kit/** （GitHub Pages 純靜態模式）

範例：`site/public/media/demo/` 是一篇原創短篇《燈塔郵差》，用 Fish Audio S3 的預設聲音生成，
`npx wrangler dev` 打開就能聽（見「本機預覽」）。

## 流程

```
novel.txt ──split.py──▶ 每章的句子表 (work/<書>/tags/chN.json)
                │
                ├─tag.py（選用）── LLM 幫對白加上情緒標記 [whisper, nervous]
                │
                └─gen.py──▶ 每句一個 wav ──拼接──▶ site/public/media/<書>/chN.mp3 + chN.json（每句的起訖時間）
                                                         │
                                            網站播放、逐句高亮、報錯模式
                                                         │
          reports.py 下載被標記的句子 ─▶ fix.py 只重生那幾句並拼回 ─▶ 重新部署
          asr_scan.py 用語音辨識找出「一直被唸錯的字」─▶ fixes.txt 加同音字 ─▶ fix.py
```

## 需求

- Python 3.10+、ffmpeg（要在 PATH 裡）
- `pip install -r requirements.txt`
- 網站：Node.js 18+（用 `npx wrangler`），Cloudflare 帳號（免費方案就夠）
- 語音辨識檢查（選用）：NVIDIA GPU，`pip install faster-whisper pypinyin cn2an zhconv`

## 一步一步

### 1. 切章

```bash
python tools/split.py mybook novel.txt --title=書名
```

`mybook` 是書的代號（小寫英數字，最多 20 字）。預設用「第N章 / 第N回 / 第N節 / Chapter N」切章（前面可以有 Markdown 的 `#`），
格式不同就加 `--pattern=正規表示式`。每個非空行是一段，標題是 `p = -1`。

### 2. 加情緒標記（選用）

```bash
export LLM_BASE_URL=https://api.deepseek.com/v1 LLM_API_KEY=... LLM_MODEL=deepseek-chat
python tools/tag.py mybook 1-20
```

任何 OpenAI 相容的聊天 API 都可以。原文不會被改動（程式會檢查），標記只加在 `tts` 欄位裡。
注意不要讓模型用 sigh、laugh 這類「聲音」當標記：表現力強的 TTS 會真的發出嘆氣聲、笑聲，程式會自動濾掉。

### 3. 生成語音

三種後端，用 `TTS_BACKEND` 選：

| 後端 | 說明 | 要設定的環境變數 |
|---|---|---|
| `sglang` | 自己架 Fish S2-Pro（見下方「自架 S2」） | `TTS_URL`（預設 `http://localhost:8000`）、`REF_WAV`、`REF_TEXT` |
| `fish` | Fish Audio 官方 API（付費） | `FISH_API_KEY`、`FISH_MODEL`（模型名稱見 Fish 文件） |
| `openai` | 任何 OpenAI 相容的 `/v1/audio/speech` | `TTS_URL`、`TTS_API_KEY`、`TTS_MODEL`、`TTS_VOICE` |

```bash
TTS_BACKEND=fish FISH_API_KEY=... PAR=4 python tools/gen.py mybook 1-20
```

- **聲音**：`REF_WAV` + `REF_TEXT` 是一段 10–30 秒的錄音和它一字不差的逐字稿，用來複製聲音。
  請用你自己的聲音，或你有權使用的聲音；不給就用後端的預設聲音（`sglang` 一定要給）。
- **固定聲音**：不給參考音時，Fish 每次請求都會換一個說話人，整章聽起來像好幾個人在唸。
  先生成一章，挑一句喜歡的（10 秒以上的旁白最好），鎖定成這本書的聲音，再整本重生：
  ```bash
  python tools/gen.py mybook --lock-voice 1:s1     # 第 1 章的 s1 存成 work/mybook/voice.wav + voice.txt
  rm -r work/mybook/raw && python tools/gen.py mybook
  ```
  之後 `gen.py` 和 `fix.py` 都會自動用這個聲音。範例書就是這樣做的。
  用 sglang 時會自動複製到伺服器資料夾的 `voices/`（預設 `~/s2`，不同的話設 `S2_DIR`）。
- 已經生成的句子會保留在 `work/mybook/raw/chN/`，中斷了重跑只會補缺的。刪掉某句的 wav 再跑，就只重生那句。
- 生成失敗三次以上的句子會放 0.6 秒靜音，並記在 `work/mybook/silenced.txt`。
- 超過 24 MiB 的章節會自動降低位元率（Cloudflare 靜態檔案單檔上限 25 MiB）。

### 4. 網站

**一鍵部署（建議）**：先登入兩個 Cloudflare 工具（各跳一次瀏覽器授權頁），再跑腳本：

```bash
npx wrangler login
npx -y cf@1 auth login
python tools/deploy_site.py                       # 或 --emails a@x.com,b@y.com 指定誰能登入
```

它會建好資料庫和資料表、部署網站，並用 Cloudflare Access 把**整個 Worker** 鎖在登入後面。
過程是「先關門再開放」：新網站先以不對外的狀態上傳，登入保護設好後才開網址，最後實際連一次確認會被要求登入；
中途任何一步失敗，網站都不會在沒保護的情況下公開。兩個工具要登入**同一個** Cloudflare 帳號。

不管從 workers.dev 還是之後綁的自己網域連進來都要登入，預設只有你的 Cloudflare 帳號 email 能進。
可以重複執行，已經建好的會沿用。**不需要買網域**，網址是 `https://audiobook.<你的子網域>.workers.dev`。

這個腳本也適合交給 AI 助手代跑：登入那兩步要你本人在瀏覽器按授權，其他它都能自己完成。

第一次用 Access 的帳號要先有 Zero Trust 組織：打開 https://one.dash.cloudflare.com ，取一個團隊名稱、選 Free 方案，
再重跑腳本。之後要加人，到 Zero Trust → Access → Applications 編輯名單。

**順序沒有規定**：可以先生成書再部署，也可以先部署（裡面只有範例書）把登入設好，之後再加書。
書的音檔和文字都是網站的一部分（`site/public/media/<書>/`），所以**每次生成新書或新章節、修完句子後，都要再部署一次**，
直接重跑 `python tools/deploy_site.py` 就好：它會沿用既有設定，只上傳有變動的檔案，最後再確認一次網站仍需要登入。
不想放範例書的話，把 `site/public/books.json` 裡的 `demo` 那筆和 `site/public/media/demo/` 刪掉。

容量：每個檔案上限 25 MiB（`gen.py` 會自動降低位元率），每次部署的檔案數有上限（免費方案 2 萬個，每章 2 個檔）。
書多到超過時，要把音檔改放 R2 儲存空間。

<details><summary>手動部署</summary>

```bash
cd site
cp wrangler.example.jsonc wrangler.jsonc
npx wrangler d1 create audiobook          # 把印出來的 database_id 貼進 wrangler.jsonc
npx wrangler d1 migrations apply audiobook --remote
npx wrangler deploy
```

部署完**馬上**開登入保護：Cloudflare 後台 → Workers & Pages → audiobook → 設定裡的 Access，
選「保護整個 Worker」並填可以登入的 email。沒開之前，知道網址的人都看得到。

</details>

**請一定要開 [Cloudflare Access](https://developers.cloudflare.com/workers/configuration/cloudflare-access/)**（Zero Trust 免費方案 50 人內免費）：
- 有聲書不要公開散布（版權，見下方）。
- 每個人的收聽進度是靠 Access 的登入信箱分開的；沒有 Access 時所有人共用同一份進度。

播放頁功能（手機版會把設定收進「⋯」）：書和章節選單、語速、逐句高亮與自動捲動、點句子跳播、深淺色、字級、
鎖定畫面控制（Media Session）、多裝置進度同步、預先下載後面兩章（手機關螢幕後網路常被切斷）、
報錯模式（點句子標記唸錯的地方）。

> **手機關螢幕聽的限制**：網頁在背景可以把「這一章」播完，但**換章不一定接得上**，Android Chrome 特別明顯
> （Samsung 等手機的省電機制會在章節之間那一瞬間把背景的瀏覽器凍住；預先下載的章節播完後，網路也要等回到前景才會恢復）。
> 這是瀏覽器的限制，網頁本身沒辦法完全解決。
> - 要連續聽很多章：讓網頁留在前景、螢幕開著（可以調暗），或用 iPhone Safari（表現較好，但也不保證）。
> - 想長時間關螢幕聽：需要原生 App（用系統的前景媒體服務播放，不會被凍住）。本專案目前沒有附 App；
>   要自己做的話，App 只需讀 `books.json`、`media/<書>/index.json`、`chN.json`、`chN.mp3`（格式見下方），
>   再接上同一套 `/api/progress` 進度同步即可。

### 只想要一個網頁：GitHub Pages（免費、不用 Cloudflare）

`site/public/` 本身就是完整的靜態網站，直接丟到 GitHub Pages、Netlify 或任何靜態空間就能聽。
偵測到沒有後端 API 時，播放頁自動切換成純靜態模式：

- 逐句高亮、點句跳播、語速、預先下載、鎖定畫面控制都正常
- 收聽進度只存在這台裝置（不跨裝置同步），報錯模式隱藏

GitHub Pages 的限制：**公開 repo 的網頁任何人都看得到**（私人 repo 的 Pages 要付費方案），單檔上限 100 MB、整站建議 1 GB 內。

**請注意：書籍屬於智慧財產，請尊重作者的版權。** 公開的網頁只適合放範例、自己的作品或公有領域作品；
自己購買、只供個人收聽的書，請用上面的 Cloudflare + Access，不要公開放上網。

### 本機預覽

```bash
cd site && cp wrangler.example.jsonc wrangler.jsonc
npx wrangler d1 migrations apply audiobook --local
npx wrangler dev
```

打開 http://localhost:8787 就能聽範例書。

### 5. 修正唸錯的句子

**聽眾標記的句子**（網頁上開「報錯模式」點句子）：

```bash
python tools/reports.py mybook reports_mybook.json     # 從 D1 下載標記
python tools/fix.py mybook --ids reports_mybook.json    # 只重生這些句子（隨機換 seed 再唸一次）並拼回
python tools/reports.py --clear mybook                  # 修完清掉標記
npx wrangler deploy                                     # 在 site/ 裡
```

**一直唸錯的字**（例如罕見的人名、多音字）：在 `work/mybook/fixes.txt` 加一行 `原文=同音字`，
網頁上顯示的還是原文，只有送給 TTS 的字會換掉：

```
旼炡=民征
乾脆=干脆
```

```bash
python tools/fix.py mybook --word 旼炡      # 只重生含這個字的句子
```

**用語音辨識找出唸錯的字**：

```bash
python tools/asr_scan.py mybook
```

它會把每章轉成文字、用拼音逐字對齊原文，列出「同一個字一再被聽成別的音」的清單。
TTS 唸錯字通常是系統性的（同一個字每次都錯），所以真正的問題會排在最前面；
Whisper 自己也會聽錯（in/ing、zh/z 之類），這些已經合併掉，但修之前還是看一下例句。

經驗：表現力強的模型常把**繁體罕用字**唸錯（乾→qián、藉口、嘴脣、櫃檯、親暱、颳風），
在 `fixes.txt` 換成簡體或同音字就好。

## 自架 S2

`server/run_s2_server.sh` 在任何有 NVIDIA GPU（24 GB 以上）的 Linux 機器上安裝 SGLang-Omni 並啟動 Fish S2-Pro：
自己的電腦、租的 GPU（RunPod、Vast、Modal…）、或你自己打開的 Colab notebook 都可以。

```bash
bash server/run_s2_server.sh ~/s2
# 參考聲音要放在 ~/s2 底下（伺服器只讀得到那裡的檔案）
TTS_BACKEND=sglang REF_WAV=~/s2/voice.wav REF_TEXT="錄音的逐字稿" PAR=16 python tools/gen.py mybook
```

第一次啟動會編譯 GPU kernel，要 10–20 分鐘。L4 跑 16 句並行大約是即時速度的 20 倍以上。

**S2-Pro 權重是 Fish Audio Research License：只能研究和非商業使用**，商用要另外向 Fish Audio 取得授權。
使用前請讀 [LICENSE](https://huggingface.co/fishaudio/s2-pro/blob/main/LICENSE.md)。

## 檔案格式

`work/<書>/tags/chN.json`（每章的句子表）：

```json
[{"id": "title", "p": -1, "text": "第1章 最後一封信", "tts": "[calm, storytelling] 第1章 最後一封信"},
 {"id": "s0", "p": 0, "text": "港口的霧……", "tts": "港口的霧……"}]
```

`site/public/media/<書>/chN.json`（播放器用）：每句加上 `begin` / `end`（秒），以及整章 `duration`。
播放器會比對這個長度和 mp3 的實際長度，對不上（例如瀏覽器快取了修正前的舊 mp3）就自動重新下載。

`site/public/books.json` 是書單，`split.py` 會自動加入新書。

## 版權與使用

- 這個範本只提供工具。**請只為你有權使用的文本製作有聲書**：自己寫的、公有領域的、或你買了正版、只供自己收聽的。
  不要散布受版權保護的作品的有聲版本，網站請放在 Access 後面、只給自己人用。
- 參考聲音請用自己的，或已取得同意的聲音。不要複製別人的聲音。
- 使用 `tag.py` 或雲端 TTS 時，文字會傳到第三方服務，請自行確認其服務條款與資料政策（部分服務會用輸入內容訓練模型）；
  想完全不外傳，請用自架 S2。使用者須自行確保符合著作權法與各模型、API 的授權條款。
- 範例《燈塔郵差》是為這個範本寫的原創短篇，可以自由使用。

程式碼以 MIT 授權釋出（見 `LICENSE`）。模型與 API 依各自的授權與服務條款。
