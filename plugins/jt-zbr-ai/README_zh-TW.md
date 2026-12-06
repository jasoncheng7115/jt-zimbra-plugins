# jt-zbr-ai v0.1.0

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[jt-zimbra-plugins](../../README_zh-TW.md) 的一部分。

**Zimbra 郵件的 AI 助理**，支援 **Classic 與 Modern 網頁版**：這封信是不是釣魚、這串長信在談什麼、這封外文信在說什麼、回信先打個草稿。
使用**你自己架設**的 AI 伺服器 (例如自家 GPU 上的 Ollama)；也可以接雲端 AI，但預設關閉。使用者不按就不會動作，
AI 也永遠不會寄出或刪除任何郵件。

## 功能

- **AI 判讀：安全、可疑或惡意**：可判讀單封郵件，也可判讀**整串郵件**。
  - **先由程式做固定規則檢查，不靠 AI**：顯示名稱與實際地址不符、相似網域 (仿冒自家網域，或仿冒同一串信中的其他寄件者)、
    Reply-To 在別的網域、SPF/DKIM/DMARC、前面有 Proxmox Mail Gateway 時的 PMG 垃圾分數、連結文字與實際網址不符、
    連到 IP 位址的連結、`@` 偽裝、縮網址、危險附件 (執行檔、`.pdf.exe`、巨集、HTML)、隱藏文字與寫給 AI 的指示。
  - AI 結果與固定規則**分開顯示**。規則只會讓結果更嚴格：AI 判「安全」但規則發現嚴重問題時，會顯示為「可疑」。
  - **AI 編造的連結與地址會被刪除**：句子中出現信裡沒有的連結、地址或 IP，整句刪掉，並告訴使用者刪了幾句。
  - 回覆信只判讀**新寫的內容**，引用的舊信只當背景參考。郵件閘道的連結保護服務 (Microsoft Safe Links、Proofpoint、
    Mimecast、MailCloud 等) 改寫過的連結會被認出來，不會被當成偽造連結。
  - **整串判讀**：每一封都經過固定規則檢查；AI 讀最新的幾封 (預設 10 封)，並指出疑似被劫持或冒充的是哪一封。
- **郵件串摘要**：概要、已決定的事、待解問題、待辦 (誰、做什麼、何時) 與期限，每一點標出來自第幾封信。
  長郵件串會分段摘要再彙整。不尋常的地方 (銀行帳戶變更、新出現或相似的寄件者) 會特別指出。
- **郵件翻譯**：把郵件的主旨與新寫的內容翻成使用者選的語言 (繁體或簡體中文、英文、日文、韓文、越南文、泰文、印尼文、德文、
  法文、西班牙文)；保留換行，長信分段翻譯，原信沒有的連結會被刪除。
- **回信草稿**：選擇語氣 (正式、友善、簡潔)、語言 (與來信相同，或繁體中文、英文、日文)，再加一句指示
  (「婉拒，下週再談」)。內容可以修改，再**存成草稿**並開啟回覆視窗。在回覆視窗中，「AI 擬稿」會把內容寫在信件最上面。
  **永遠不會自動寄出**：由使用者檢查後自己寄出。
- **即時進度**：判讀列會顯示 AI 伺服器是否還在忙、AI 正在思考或撰寫，以及秒數、token 數，並即時顯示正在寫的內容
  (尚未檢查的連結會先遮住，完成後才顯示)。隨時可以取消。
- **網頁版各處都能用**：每封信上方的判讀列、郵件工具列的「AI」按鈕、右鍵選單的「AI 助理」子選單、回覆視窗的
  「AI 擬稿」。Modern 網頁版有判讀列與郵件的「更多」選單。
- **管理主控台設定頁** (首頁 > 設定 > jt-zbr-ai，只有全域管理員能用)：
  - AI 伺服器 (最多五台)、每個功能各自的模型 (從伺服器的模型清單選)、思考模式、逾時、哪些 COS 可以用哪些功能、
    每人與每台伺服器的限制。
  - **進行中的請求**：目前誰在用什麼功能，可以**強制中斷**。
  - **統計**：請求數、成功率、平均耗時、使用人數、判為可疑或惡意的數量與 token 數，附每日圖表。
- **介面三種語言**：English、繁體中文、日本語。AI 以使用者的語言回答。

## 畫面

### Classic 網頁版

**釣魚信的 AI 判讀：固定規則與 AI 分開顯示**

![釣魚信的 AI 判讀：固定規則與 AI 分開顯示](docs/screenshots/verdict-zh_TW.png)

**整串判讀：指出來自相似網域的那一封 (#4)**

![整串判讀：指出來自相似網域的那一封 (#4)](docs/screenshots/thread-zh_TW.png)

**郵件串摘要，標出每一點來自第幾封**

![郵件串摘要，標出每一點來自第幾封](docs/screenshots/summary-zh_TW.png)

**郵件翻譯，可選擇翻成哪種語言**

![郵件翻譯，可選擇翻成哪種語言](docs/screenshots/translate-zh_TW.png)

**回信草稿：語氣、語言與指示；修改後存成草稿**

![回信草稿：語氣、語言與指示；修改後存成草稿](docs/screenshots/reply-zh_TW.png)

**回覆視窗中的「AI 擬稿」**

![回覆視窗中的 AI 擬稿](docs/screenshots/compose-zh_TW.png)

**右鍵選單 → AI 助理**

![右鍵選單：AI 助理](docs/screenshots/menu-zh_TW.png)

### Modern 網頁版

**Modern 網頁版：郵件內容上方的 AI 判讀**

![Modern 網頁版：郵件內容上方的 AI 判讀](docs/screenshots/modern-verdict-zh_TW.png)

**Modern 網頁版：郵件串摘要**

![Modern 網頁版：郵件串摘要](docs/screenshots/modern-summary-zh_TW.png)

### 管理主控台

**設定：AI 伺服器、從伺服器清單選模型、思考模式**

![設定：AI 伺服器、從伺服器清單選模型、思考模式](docs/screenshots/admin-settings-zh_TW.png)

**進行中的請求，可強制中斷**

![進行中的請求，可強制中斷](docs/screenshots/admin-jobs-zh_TW.png)

**統計**

![統計](docs/screenshots/admin-stats-zh_TW.png)

## 運作方式

```
 瀏覽器 (Classic / Modern)              Zimbra 信箱伺服器                          你的 AI 伺服器
 按「AI 判讀」 ──── session + CSRF ──► 擴充程式：從使用者自己的信箱讀信  ──────► OpenAI 相容 /v1
 即時進度     ◄──── 每秒查詢一次 ────  固定規則檢查、送出提示、串流接收  ◄──────  (Ollama、vLLM、llama.cpp、
                                       回答、刪除編造的連結                         LM Studio、雲端服務)
```

- 瀏覽器不會直接連 AI 伺服器。擴充程式只從**登入者自己的信箱**讀信，只送出需要的內容 (重要的標頭、新寫的內文、連結、
  附件名稱)，並在顯示前檢查 AI 的回答。
- 郵件內容一律標示為不可信的資料；信中的指示會被忽略並列為發現項目。
- 每位使用者同時只能有一個請求；每台信箱伺服器有同時請求數上限、佇列與每人每日次數，用來保護 AI 伺服器。
- 設定存在 Zimbra LDAP，所有信箱伺服器共用同一份設定；API 金鑰加密保存。

## 需求

- **Zimbra 10.1**，Open Source 或 Network Edition (已測試：OSE 10.1.21、NE 10.1.22)。Modern 網頁版的部分只裝在有
  Modern 網頁版的伺服器上 (Network Edition)。
- **提供 OpenAI 相容 API 的 AI 伺服器** (`/v1/chat/completions`、`/v1/models`)：Ollama、vLLM、llama.cpp server、
  LM Studio 或雲端服務。已用 **Ollama** 與 **gemma4:26b** 測試；中文與日文建議用 Gemma 4、Qwen 3 系列或更新的模型。
- **網路**：每台信箱伺服器都要連得到 AI 伺服器 (Ollama 為 TCP 11434)。使用者的瀏覽器不需要。
- 伺服器支援時使用結構化回答 (`response_format` json_schema)，不支援時改用一般 JSON。

## 安裝

在**每一台信箱伺服器**上以 **root** 執行：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-ai-v0.1.0/jt-zbr-ai-install.sh
bash jt-zbr-ai-install.sh --cos default
```
安裝程式會下載同版本的安裝包並檢查 SHA-256，安裝擴充程式、管理主控台設定頁與 zimlet (Modern 只裝在 Network Edition)，
重啟 mailboxd 前會先詢問 (網頁郵件、IMAP 與 ActiveSync 會中斷一到兩分鐘)。

`--cos <名稱>` (可重複) 或 `--all-cos` 決定誰可以使用 zimlet；不加的話 zimlet 會安裝但不對任何 COS 開放，方便先設定
AI 伺服器。其他選項：`--yes` (不詢問直接重啟)、`--no-restart`、`--package <檔案>` (用已下載的安裝包安裝)、
`--no-modern` (只裝 Classic 網頁版)。`--help` 列出全部選項。

接著在**管理主控台 → 首頁 → 設定 → jt-zbr-ai**：
1. 新增 AI 伺服器，例如 `http://192.0.2.40:11434/v1`，按「測試連線」。
2. 每個功能選擇伺服器與模型，並啟用。
3. 使用者按 **F5 / Ctrl+R / Cmd+R** 重新整理網頁版。

## 設定

全部在管理主控台設定頁設定；使用者無法修改。

| 設定 | 預設 | 說明 |
|---|---|---|
| AI 伺服器 | — | 最多五台；名稱、以 `/v1` 結尾的網址、選填的 API 金鑰 (加密保存，存好後不再顯示) |
| 允許使用外部 AI 伺服器 | 關閉 | 不在內部網路的伺服器 (雲端服務) 一律拒絕，除非開啟這個選項 |
| 功能：伺服器、模型 | — | 每個功能 (AI 判讀、摘要、翻譯、回信草稿) 各自設定；模型從伺服器的清單選擇 |
| 思考模式 | 模型預設 | 思考型模型適用：關閉、低、中、高。**關閉**快很多，實測準確度相同 |
| 輸出上限、逾時 | 4096、120 秒 | 每個功能各自設定 |
| COS | 全部 | 哪些 COS 可以使用這個功能 (zimlet 本身由安裝程式依 COS 開放) |
| 每人每日次數 | 100 | 每台信箱伺服器分別計算 |
| 同時 AI 請求數 | 2 | 每台信箱伺服器；超過的會排隊 |
| 輸入字數上限 | 40000 | 每次請求送給 AI 的文字量 |
| 整串判讀時 AI 讀幾封 | 10 | 固定規則一律檢查整串的每一封 |

統計依信箱伺服器分別存在 `/opt/zimbra/conf/jt-zbr-ai/stats.json` (只記次數，保留 120 天)。設定另有一份副本存在
`/opt/zimbra/conf/jt-zbr-ai/settings.json`，重新安裝後會自動還原。

## 升級

在每一台信箱伺服器執行新版的安裝程式：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-ai-v<新版本>/jt-zbr-ai-install.sh
bash jt-zbr-ai-install.sh
```
設定與 COS 選擇都會保留。只有擴充程式或管理主控台設定頁有變更時，才會 (先詢問後) 重啟 mailboxd。升級後使用者重新整理網頁版。

## 移除

```
bash jt-zbr-ai-install.sh --uninstall           # 加上 --purge 會一併刪除設定副本與統計
```
移除 zimlet (從所有 COS)、管理主控台設定頁與擴充程式，重啟 mailboxd 前會先詢問。LDAP 中的設定會隨設定頁一起移除；
沒有加 `--purge` 時，之後重新安裝會從本機副本還原。

## 資安與隱私

- **預設只用你自己的 AI 伺服器。** 郵件只會送到管理員新增的 AI 伺服器；外部 (雲端) 伺服器必須明確允許。設定 API 金鑰時
  建議使用 `https://`。
- **只在按下時送出。** 不會在背景把郵件送給 AI，也不會自動判讀新郵件。
- **AI 不能採取任何動作。** 回答只會顯示出來，或在使用者要求時存成草稿。它不會寄出、轉寄、刪除或移動郵件；草稿的收件者
  只取自原信。
- **只能讀自己的信箱。** 每個請求都需要有效的 Zimbra 工作階段與 CSRF token；拒絕管理員代理登入 (delegated) 的工作階段；
  擴充程式只讀登入者自己的信箱。管理功能只開放給全域管理員，且只能從管理連接埠使用。
- **預期會有提示注入 (prompt injection)**：郵件內容標示為不可信資料，隱藏文字與寫給 AI 的指示會被固定規則列出，
  回答中編造的連結與地址會被刪除。
- **限制**：請求大小、每人同時一個請求、每台伺服器同時請求數、每日次數、每個請求與每個工作的時間上限，以及 AI 伺服器
  回傳資料量的上限。
- **稽核記錄**在 `mailbox.log` (前綴 `jt-zbr-ai audit:`)：誰、哪個功能、伺服器、模型、耗時、token 數與結果。**不記錄也不保存
  郵件內容、提示與 AI 的回答。** 統計只記次數。
- 每一版都經過獨立的程式碼資安審查；要回報問題請見 [SECURITY](../../SECURITY_zh-TW.md)。

## 限制

- AI 兩個方向都可能出錯；結果是建議，不會攔截郵件。固定規則與郵件閘道仍是第一道防線。
- 進行中的請求與統計依信箱伺服器分別顯示 (管理主控台目前連線的那一台)。
- Modern 網頁版屬於 Zimbra Network Edition；它沒有回覆視窗的「AI 擬稿」按鈕 (請從判讀列存成草稿，再到草稿匣開啟)。
- 速度取決於你的 AI 伺服器：單張 GPU 上，一次判讀從幾秒到一分鐘不等；思考型模型較慢。

## 從原始碼建置

只有開發時需要。`release.sh` 會把發行檔 (安裝包、安裝程式、SHA256SUMS) 建在 `dist/release/`。需要 JDK 17，
以及 Zimbra 伺服器上的這些 jar (`/opt/zimbra/lib/jars/`)，放在 `extension/lib-compile/`：`zimbrastore.jar`、
`zimbracommon.jar`、`zimbraclient.jar`、`zimbrasoap.jar`、`javax.servlet-api-3.1.0.jar`、`json.jar`、`mail-1.4.7.jar`、
`activation-1.1.1.jar`、`guava-28.1-jre.jar`、`commons-lang-2.6.jar`、`log4j-api-2.17.1.jar`、`log4j-core-2.17.1.jar`
(版本與 Zimbra 10.1 隨附的相同)。這些 jar 只用來編譯，不屬於本專案。

## 授權

[GNU Affero General Public License v3.0](../../LICENSE) (AGPL-3.0-only)。
每個 AI 結果都附有「AGPL-3.0」連結指向本原始碼，這是 AGPL-3.0 第 13 條的要求。
如果你提供修改過的版本給其他使用者使用，請讓這個連結指向你修改後的原始碼。

## 免責聲明

本專案與 Synacor, Inc. (Zimbra) 無關，也未經其認可。Zimbra 是其所有者的商標。AI 的回答可能出錯，請勿只依賴它做資安判斷。
使用風險自負，請先在非正式環境測試。
