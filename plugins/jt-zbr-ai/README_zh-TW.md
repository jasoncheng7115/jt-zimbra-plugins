# jt-zbr-ai v1.2.3

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[jt-zimbra-plugins](../../README_zh-TW.md) 的一部分。

**網站：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-ai/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-ai/zh-TW.html)：功能介紹、畫面截圖與安裝指令。

**Zimbra 郵件的 AI 助理**，支援 **Classic 與 Modern 網頁版**：這封信是不是釣魚、這串長信在談什麼、這封外文信在說什麼、回信先打個草稿，以及 **AI 搜尋**：用自己的話描述就能找到郵件。
使用**你自己架設**的 AI 伺服器 (例如自家 GPU 上的 Ollama)；也可以接雲端 AI，但預設關閉。使用者不按就不會動作，
AI 不會寄出或刪除郵件。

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
- **寄件者往來記錄**：在使用者自己的信箱 (不含垃圾郵件與垃圾桶) 查詢這個寄件者在這個郵件串以外的收發記錄：收到與寄出幾封、
  最早與最近的日期、最近的其他郵件串，以及同網域的其他寄件者。不同的回覆地址 (Reply-To) 也會一起查詢；遇到付款要求或
  更改匯款帳號時，「沒有與這個地址的往來記錄」是很有用的提醒。只有寄件備份裡的信算寄出。寄件者欄位可以偽造，所以這封信的
  SPF / DKIM / DMARC 驗證失敗，或自稱是使用者本人寄出時，都會特別標示。由郵件伺服器直接查詢，不使用 AI 伺服器，也不計入每日 AI 次數。
- **郵件翻譯**：把郵件的主旨與新寫的內容翻成使用者選的語言 (繁體或簡體中文、英文、日文、韓文、越南文、泰文、印尼文、德文、
  法文、西班牙文)；保留換行，長信分段翻譯，原信沒有的連結會被刪除。
- **AI 搜尋**：用一句話描述要找的郵件，例如「上週 Peter 寄來的發票」、「這個月有附件的未讀郵件」。AI 把這句話轉成搜尋條件：
  寄件者、收件者、副本、主旨或內文的字詞、日期 (「上週」這類相對日期依使用者的時區換算)、附件、資料夾、未讀、旗標，以標籤顯示，
  使用者可以修改、移除或新增，每次修改都直接重新搜尋，不再經過 AI。接著由郵件伺服器搜尋使用者自己的信箱，列出寄件者、主旨、日期、
  資料夾與摘要 (每頁 50 封)；按一下即可開啟郵件，Classic 網頁版的**在郵件中開啟**則在一般的郵件清單執行同樣的搜尋。人名也會在使用者的通訊錄與
  GAL 中查詢 (與自動完成看到的相同)，找到的地址一併搜尋。**送到 AI 伺服器的只有這句話、今天的日期與時區**，不含任何郵件內容。
  AI 的回答無法使用時，直接把使用者輸入的文字當關鍵字搜尋，並在畫面上註明。Classic 為獨立的「AI 搜尋」分頁；Modern 在
  「整合」(Integrations) 區的「AI 搜尋」。所有有此 zimlet 的使用者預設開啟，管理員可以關閉或限定 COS。
  - **不分方向的相關人** (「跟 dan 有關」、「mail with Dan」)：這個人寄來、寄給他或副本給他的郵件；多個相關人必須全部有關，
    描述中用「或」連接時任一人即可。
  - **排除條件** (「排除 Nextcloud 通知」、「not Nextcloud notifications」)：紅色的「排除寄件者」與「排除字詞」條件。
  - **搜尋語法**：條件下方顯示實際執行的 Zimbra 搜尋語法，可以複製。
  - **預覽窗格** (Classic)：按一下結果，郵件會以 Zimbra 自己的郵件檢視顯示在清單旁或下方，與郵件中相同；方向鍵可切換結果；
    「預覽時標為已讀」由使用者決定 (預設依郵件設定)。
  - **符合全部或任一條件**：所有條件都必須符合；描述用「或」連接不同種類的條件時 (「未讀或有附件的信」)，符合任一條件即可，
    使用者可以在條件區切換。日期、資料夾與排除條件一律套用。
  - **先理解意思** (1.1.2)：內文條件是「概念」，AI 把每個概念寫成這類郵件實際會出現的幾個短字詞 (相近用語、文件名稱、英文或
    中文對應)；同一個概念符合任一字詞即可，每個概念都必須符合。標籤顯示為「內文：硬體 或 hardware」，字詞可以移除或新增。
  - **找不到時自動放寬條件**：伺服器依序放寬再找 (拆開較長的字詞、內文符合任一字詞、寄件者與收件者不分方向、多個相關人時任一人
    即可)，並在清單上方說明；排除條件、日期、資料夾與旗標等選擇不放寬。按「只看完全符合」可回到原本的結果。管理員可設定放寬的
    次數 (0 到 4) 與方式。
  - **不比關鍵字搜尋差** (1.1.4、1.2.0)：條件 (含放寬後) 找不到時，改用句子中的人名與字詞做一般的關鍵字搜尋，顯示結果並註明；
    另以按鈕提示拿掉哪一個條件可找到幾封。伺服器做的修正 (略過身分稱呼、使用者自己不當人名、重新計算日期、人名依輸入保留、略過句子中
    給 AI 的指令) 都列在條件下方。
  - **公司** (1.2.0)：描述中提到的公司是獨立的條件 (「公司」標籤)。AI 可以補上它知道的其他名稱 (英文或中文名稱、簡稱、郵件網域)，
    伺服器只保留在使用者郵件的寄件者、收件者或副本欄位，或自動完成中找得到的名稱，並顯示在標籤上 (「公司：宏遠科技 (Fabrikam、
    fabrikam.example)」)。公司的名稱或網域出現在寄件者、收件者、副本欄位，或名稱出現在主旨或內文，都算符合。哪裡都找不到的公司改為
    內文字詞搜尋。
  - **由伺服器計算日期** (1.2.0)：AI 設定的相對日期 (上週五、上一季、先月末、去年這時候等) 由郵件伺服器依使用者的時區重新計算
    (一週從星期一開始)；AI 沒有設定日期時，伺服器不會自行加上。
  - **金額** (1.2.3)：「EUR 3000 以上的發票」、「金額 3 萬元以上」、「1万円以下の請求書」(以上、以下、超過、低於、介於、大約；3k、3 萬、三千元、
    3.000,00 € 等寫法) 會成為「金額」標籤。郵件伺服器讀取找到的郵件裡的金額，每次讀最新的 200 封 (最多 1,000 封)，只列出符合的，
    並標示是依哪個金額判斷：以最大的金額，或標示為合計的金額為準。有寫幣別時只比對那個幣別 (不換算匯率)。無法確定金額的郵件 (金額
    只在 PDF 裡、其他幣別) 會顯示數量，按一下就能列出，也可以隨時看全部結果；沒有符合的金額時，顯示全部結果。選「符合任一條件」時不套用。
  - **自己的簽名檔** (1.2.0)：同時出現在使用者簽名檔中的搜尋字詞 (產品清單、公司名稱) 會符合使用者寄出的每一封信，以及引用這些信
    的回信；伺服器會拿掉簽名檔的行 (包含引用的部分) 再檢查一次，排除只在簽名檔出現這個字詞的郵件，並在標籤上說明，也可以按
    **也包含簽名檔中的郵件**；這樣檢查後會一封都不剩時，改為顯示包含簽名檔的結果。
  - **不是搜尋** (1.2.0)：AI 判斷與找郵件無關 (天氣、寫詩、翻譯)，而且句子沒有任何郵件搜尋會用到的內容時，會顯示簡短說明；
    按**仍要搜尋**照樣搜尋。
  - 「搜尋」旁的「使用說明」有簡短說明與範例。結果可依寄件者、主旨或日期排序 (由伺服器排序)；在 Classic 中，「檢視」可把閱讀
    窗格放在下方、右方或關閉，與郵件相同。
- **回信草稿**：選擇語氣 (正式、友善、簡潔)、語言 (與來信相同，或繁體中文、英文、日文)，再加一句指示
  (「婉拒，下週再談」)。內容可以修改，再用**「存成草稿：回覆寄件者」**或**「存成草稿：全部回覆」**存到草稿匣並開啟回覆視窗。
  在回覆視窗中，「AI 擬稿」會把內容寫在信件最上面。草稿跟著原信格式：回覆 HTML 郵件 (或使用者以 HTML 撰寫) 時以 HTML 撰寫，
  AI 寫的清單、`code` 與粗體會轉成格式，原信依 Zimbra 回覆的方式引用，並依簽名檔樣式在引用上方或下方帶入使用者的
  **回覆簽名檔**。草稿語言與介面語言不同時，下方會顯示**中文參考**翻譯 (不會放進草稿)。
  **不會自動寄出**：由使用者檢查後自己寄出。
- **即時進度**：判讀列會顯示 AI 伺服器是否還在忙、AI 正在思考或撰寫，以及秒數、token 數，並即時顯示正在寫的內容
  (尚未檢查的連結會先遮住，完成後才顯示)。隨時可以取消。
- **網頁版各處都能用**：每封信上方的判讀列、郵件工具列的「AI」按鈕、右鍵選單的「AI 助理」子選單、回覆視窗的
  「AI 擬稿」，在新視窗開啟的郵件也有，另有「AI 搜尋」分頁。Modern 網頁版有判讀列、郵件的「更多」選單與「整合」區的「AI 搜尋」。zimlet 清單中的名稱是「AI 郵件助理」。
- **管理主控台設定頁** (首頁 > 設定 > jt-zbr-ai，只有全域管理員能用)：
  - AI 伺服器 (最多五台)、每個功能各自的模型 (從伺服器的模型清單選)、思考模式、逾時、哪些 COS 可以用哪些功能、
    每人與每台伺服器的限制。
  - **進行中的請求**：目前誰在用什麼功能，可以**強制中斷**。
  - **統計**：請求數、成功率、平均耗時、使用人數、判為可疑或惡意的數量與 token 數，附每日圖表；每日數字可下載 CSV。
  - **異常使用**：可疑或被拒絕的請求、達到上限與短時間大量請求，連同使用者與來源 IP 列出，也寫入系統記錄 (見下方)。
- **介面三種語言**：English、繁體中文、日本語。AI 以使用者的語言回答。

## 畫面

### Classic 網頁版

**釣魚信的 AI 判讀：固定規則與 AI 分開顯示**

![釣魚信的 AI 判讀：固定規則與 AI 分開顯示](docs/screenshots/verdict-zh_TW.png)

**仿冒國稅局的通知：AI 判讀為惡意並說明原因 (免費信箱寄出、連結不是官方網域、以期限施壓)**

![仿冒國稅局的通知：AI 判讀為惡意並說明原因 (免費信箱寄出、連結不是官方網域、以期限施壓)](docs/screenshots/verdict-tax-zh_TW.png)

**正常的官方系統通知 (驗證通過、連結只指向平台自己的網站)：AI 判讀為看起來安全並說明原因，仍建議自行輸入官方網址登入**

![正常的官方系統通知 (驗證通過、連結只指向平台自己的網站)：AI 判讀為看起來安全並說明原因，仍建議自行輸入官方網址登入](docs/screenshots/verdict-safe-zh_TW.png)

**整串判讀：指出來自相似網域的那一封 (#4)**

![整串判讀：指出來自相似網域的那一封 (#4)](docs/screenshots/thread-zh_TW.png)

**郵件串摘要，標出每一點來自第幾封**

![10 封郵件串的摘要：已決定的事、待解問題、待辦與期限，每一點都標出來自第幾封](docs/screenshots/summary-zh_TW.png)

**郵件翻譯，可選擇翻成哪種語言**

![郵件翻譯，可選擇翻成哪種語言](docs/screenshots/translate-zh_TW.png)

**寄件者往來記錄：這個郵件串以外與寄件者的收發記錄，以及同網域的其他寄件者**

![寄件者往來記錄：這個郵件串以外與寄件者的收發記錄，以及同網域的其他寄件者](docs/screenshots/history-zh_TW.png)

**AI 搜尋：用自己的話描述，AI 轉成的搜尋條件 (可修改或移除) 與信箱中的搜尋結果**

![AI 搜尋：用自己的話描述，AI 轉成的搜尋條件 (可修改或移除) 與信箱中的搜尋結果](docs/screenshots/search-zh_TW.png)

**AI 搜尋比對金額：列出符合的郵件，並標示找到的金額；其他郵件按一下就能看到**

![AI 搜尋比對金額：列出符合的郵件，並標示找到的金額；其他郵件按一下就能看到](docs/screenshots/search-amount-zh_TW.png)

**回信草稿：語氣、語言與指示，下方是中文參考翻譯；修改後存成草稿 (回覆寄件者或全部回覆)**

![回信草稿：語氣、語言與指示，下方是中文參考翻譯；修改後存成草稿 (回覆寄件者或全部回覆)](docs/screenshots/reply-zh_TW.png)

**回覆視窗中的「AI 擬稿」：HTML 內容，簽名檔在引用的原信上方**

![回覆視窗中的 AI 擬稿：HTML 內容，簽名檔在引用的原信上方](docs/screenshots/compose-zh_TW.png)

**右鍵選單 → AI 助理**

![右鍵選單：AI 助理](docs/screenshots/menu-zh_TW.png)

### Modern 網頁版

**Modern 網頁版：郵件內容上方的 AI 判讀**

![Modern 網頁版：郵件內容上方的 AI 判讀](docs/screenshots/modern-verdict-zh_TW.png)

**Modern 網頁版：郵件串摘要**

![Modern 網頁版：郵件串摘要](docs/screenshots/modern-summary-zh_TW.png)

**Modern 網頁版：郵件選單裡的 AI 項目**

![Modern 網頁版：郵件選單裡的 AI 項目](docs/screenshots/modern-menu-zh_TW.png)

**Modern 網頁版：郵件翻譯**

![Modern 網頁版：郵件翻譯](docs/screenshots/modern-translate-zh_TW.png)

**Modern 網頁版：寄件者與回覆地址的往來記錄**

![Modern 網頁版：寄件者與回覆地址的往來記錄](docs/screenshots/modern-history-zh_TW.png)

**Modern 網頁版：整合區的 AI 搜尋，搜尋條件與結果**

![Modern 網頁版：整合區的 AI 搜尋，搜尋條件與結果](docs/screenshots/modern-search-zh_TW.png)

**Modern 網頁版：回信草稿，下方是中文參考翻譯；可存成草稿 (回覆寄件者或全部回覆)**

![Modern 網頁版：回信草稿，下方是中文參考翻譯；可存成草稿 (回覆寄件者或全部回覆)](docs/screenshots/modern-reply-zh_TW.png)

### 管理主控台

**設定：AI 伺服器、從伺服器清單選模型、思考模式**

![設定：AI 伺服器、從伺服器清單選模型、思考模式](docs/screenshots/admin-settings-zh_TW.png)

**設定：AI 搜尋 (伺服器、模型、思考、COS)**

![設定：AI 搜尋 (伺服器、模型、思考、COS)](docs/screenshots/admin-search-zh_TW.png)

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

- 使用者的 Web Client (瀏覽器) 不會直接連到 AI 伺服器。擴充程式只從**登入者自己的信箱**讀信，只送出需要的內容 (重要的標頭、新寫的內文、連結、
  附件名稱)，並在顯示前檢查 AI 的回答。
- 郵件內容一律標示為不可信的資料；信中的指示會被忽略並列為發現項目。
- 每位使用者同時只能有一個請求；每台信箱伺服器有同時請求數上限、佇列與每人每日次數，用來保護 AI 伺服器。
- 設定存在 Zimbra LDAP，所有信箱伺服器共用同一份設定；API 金鑰加密保存。

## 需求

- **Zimbra 10.1**，Open Source 或 Network Edition (已測試：OSE 10.1.21、NE 10.1.22、NE 10.1.23)。Modern 網頁版的部分只裝在有
  Modern 網頁版的伺服器上 (Network Edition)。
  - Modern 部分已在 NE 10.1.23 (Modern UI 5.0.0) 測試，10.1.22 的 Modern UI 4.x 也照常可用；Classic 網頁版不受影響。
    在 10.1.23 上，Zimbra 自己的一些舊版 Modern zimlet 會讓所有 Modern zimlet 都無法啟動，請見[Modern 網頁版：Zimbra 10.1.23 上所有 Modern zimlet 都無法啟動](#modern-網頁版zimbra-10123-上所有-modern-zimlet-都無法啟動)。
- **提供 OpenAI 相容 API 的 AI 伺服器** (`/v1/chat/completions`、`/v1/models`)：地端 Ollama、vLLM、llama.cpp server、
  LM Studio 或雲端服務。已用 **Ollama** 與 **gemma4:26b** 測試。
- **網路**：每台信箱伺服器都要連得到 AI 伺服器 (AI 伺服器的 API 連接埠：Ollama TCP 11434、vLLM 8000、llama.cpp server 8080、LM Studio 1234、LiteLLM 4000，雲端服務或反向代理用 HTTPS 443；其他相容 OpenAI 的伺服器看網址中的連接埠)。使用者的瀏覽器不需要。
- 伺服器支援時使用結構化回答 (`response_format` json_schema)，不支援時改用一般 JSON。

## 安裝

在**每一台信箱伺服器**上以 **root** 執行：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-ai-v1.2.3/jt-zbr-ai-install.sh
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

### 使用者看不到外掛

帳號可以有自己的 zimlet 清單 (直接在帳號上設定 `zimbraZimletAvailableZimlets`，例如在管理主控台中設定)。這時 Zimbra 會改用這份清單，不再使用 COS 的清單，因此為 COS 啟用 zimlet (`--cos`、`--all-cos`) 不會影響這個帳號。zimlet 名稱：`jt_zbr_ai` (Classic 網頁版) 與 `jt_zbr_ai_modern` (Modern 網頁版，Network Edition)。

**1. 找出有自己清單的帳號**，並查看其中一個帳號的清單：

```
su - zimbra -c "zmprov sa '(zimbraZimletAvailableZimlets=*)'"                    # 有自己清單的帳號
su - zimbra -c "zmprov ga user@example.com zimbraZimletAvailableZimlets"         # 某個帳號的清單
```

`zmprov ga` 也會顯示從 COS 繼承的值；只有 `zmprov sa` 的搜尋結果能看出哪些帳號有自己的清單。帳號清單中若有 `-jt_zbr_ai`，表示這個 zimlet 是刻意為這個帳號停用的，不要直接加回去。確定要讓使用者使用時，先移除這個值 (`-zimbraZimletAvailableZimlets -jt_zbr_ai`，`-jt_zbr_ai_modern` 也一樣)。

**2. 為單一帳號加入 zimlet**：只用於上面 `zmprov sa` 搜尋列出的帳號。沒有自己清單的帳號執行後，會得到只有這些值的清單，COS 的其他 zimlet 就看不到了。帳號原有的其他 zimlet 維持不變：

```
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_ai"
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_ai_modern"
```

**改為重設帳號的清單** (這個外掛不需要)：`su - zimbra -c "zmprov ma user@example.com zimbraZimletAvailableZimlets ''"` 會移除帳號自己的清單，讓帳號重新使用 COS 的清單。這會移除這個帳號**所有**個別的 zimlet 設定，包括刻意停用的 zimlet (`-名稱`)，之後帳號會取得 COS 的全部 zimlet。請先用 `zmprov ga` 查看清單，確定要這樣做才使用。

使用者重新載入網頁版後生效。

### Modern 網頁版：Zimbra 10.1.23 上所有 Modern zimlet 都無法啟動

Zimbra 10.1.23 把 Modern 網頁版升級為 Modern UI 5.0.0。Zimbra 自己的一些舊版 Modern zimlet (`zimbra-zimlet-nextcloud`、
`zm-x-zimlet-undosend`、`zimbra-zimlet-webex`、`zimbra-zimlet-eml-export`、`zimbra-zimlet-anyframe`) 在這一版無法啟動。
伺服器會把所有 Modern zimlet 合成一包載入，所以這時**所有** Modern zimlet 都不會啟動：jt-zbr-ai 的不會，Zimbra 自己的 5.x
zimlet 也不會。Classic 網頁版不受影響。

解決方式：在 Zimbra 推出 Modern UI 5.x 版本之前，先把這些 zimlet 從 COS (以及有自己 zimlet 清單的帳號) 移除，例如：

```
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-nextcloud -zimbraZimletAvailableZimlets +zm-x-zimlet-undosend"
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-webex -zimbraZimletAvailableZimlets +zimbra-zimlet-eml-export"
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-anyframe"
su - zimbra -c "zmprov fc zimlet"
```

請先以 `zmprov gc default zimbraZimletAvailableZimlets` 確認清單 (值也可能沒有 `+` 或是以 `!` 開頭)，每個 COS 都要處理。
有自己 zimlet 清單的帳號 (上面 `zmprov sa` 搜尋到的帳號) 也要用 `zmprov ma` 同樣移除，例如 `su - zimbra -c "zmprov ma user@example.com -zimbraZimletAvailableZimlets +zimbra-zimlet-nextcloud"`。
最後一次修改後執行 `zmprov fc zimlet`，再請使用者重新載入網頁版。

## 設定

全部在管理主控台設定頁設定，或用命令列工具 `jt-zbr-ai-config` 設定 (見下方)；使用者無法修改。

| 設定 | 預設 | 說明 |
|---|---|---|
| AI 伺服器 | — | 最多五台；名稱、以 `/v1` 結尾的網址、選填的 API 金鑰 (加密保存，存好後不再顯示) |
| 允許使用外部 AI 伺服器 | 關閉 | 不在內部網路的伺服器 (雲端服務) 一律拒絕，除非開啟這個選項 |
| 功能：伺服器、模型 | — | 每個功能 (AI 判讀、摘要、翻譯、回信草稿、AI 搜尋) 各自設定；模型從伺服器的清單選擇 |
| 思考模式 | 模型預設 | 思考型模型適用：關閉、低、中、高。**關閉**快很多，實測準確度相同 |
| 輸出上限、逾時 | 4096、120 秒 | 每個功能各自設定 |
| COS | 全部 | 哪些 COS 可以使用這個功能 (zimlet 本身由安裝程式依 COS 開放) |
| 每人每日次數 | 100 | 每台信箱伺服器分別計算 |
| 同時 AI 請求數 | 2 | 每台信箱伺服器；超過的會排隊 |
| 輸入字數上限 | 40000 | 每次請求送給 AI 的文字量 |
| 整串判讀時 AI 讀幾封 | 10 | 固定規則一律檢查整串的每一封 |
| 寄件者往來記錄 | 開啟 | 不需要 AI 伺服器；可限定 COS；每人每天最多查詢 300 次 |
| AI 搜尋：找不到時自動放寬條件 | 4 次，全部方式 | 搜尋找不到郵件時，郵件伺服器依序放寬條件再搜尋：拆開長詞並略過籠統的詞、任一個詞符合即可、人員不分寄件或收件 (寄件者、收件者、副本)、多個人時任一人符合即可。最多 0 到 4 次 (0 表示關閉，也不改用句子關鍵字的一般搜尋)；每種方式都可以個別關閉 |
| AI 搜尋 | 開啟 | 管理員設定之前：使用第一個已開啟、且不是外部伺服器的郵件功能的 AI 伺服器與模型，思考關閉，所有 COS。在設定頁 (或命令列) 修改它的任一欄位即改為自行設定。每句話算一次 AI 請求；信箱搜尋 (換頁、修改條件) 不算，每人每天最多 2000 次 |

統計依信箱伺服器分別存在 `/opt/zimbra/conf/jt-zbr-ai/stats.json` (只記次數，保留 120 天)。設定另有一份副本存在
`/opt/zimbra/conf/jt-zbr-ai/settings.json`，重新安裝後會自動還原。

### 命令列設定

安裝程式會加上 `/usr/local/sbin/jt-zbr-ai-config` (在信箱伺服器上以 root 執行)。它和管理主控台設定頁做相同的檢查，
API 金鑰也以相同方式加密，每次變更都會寫入系統記錄 (標記 `jt-zbr-ai`)。設定由所有信箱伺服器共用；執行中的伺服器在一分鐘內
套用，不需要重新啟動。

```
jt-zbr-ai-config show                                   # 以 JSON 顯示全部設定 (API 金鑰只顯示 "hasKey")
jt-zbr-ai-config set "features.*.think=none"            # 所有功能關閉思考模式
jt-zbr-ai-config set features.translate.enabled=true features.translate.server=local features.translate.model=gemma4:26b
jt-zbr-ai-config set servers.local.url=http://192.0.2.20:11434/v1 servers.local.name=Ollama
printf '%s\n' "$API_KEY" | jt-zbr-ai-config set servers.cloud.key=-     # API 金鑰從標準輸入讀取
jt-zbr-ai-config set servers.cloud.key=                 # 刪除已存的金鑰
jt-zbr-ai-config unset servers.cloud                    # 刪除一台伺服器
jt-zbr-ai-config set history.cos=default,sales limits.perUserDaily=200
jt-zbr-ai-config set features.search.enabled=false           # 關閉 AI 搜尋
jt-zbr-ai-config show > settings.json; jt-zbr-ai-config import settings.json   # 匯出、匯入 (金鑰維持原本儲存的)
```

| 鍵 | 值 |
|---|---|
| `servers.<id>.name` / `.url` / `.key` | 名稱；以 `/v1` 結尾的網址；API 金鑰 (`-` 表示從標準輸入讀取，空白表示刪除)。新的 id 會新增一台伺服器 |
| `allowExternal` | `true` / `false` |
| `features.<名稱>.<鍵>` | `<名稱>`：`verdict`、`summary`、`translate`、`reply`、`search`，或 `*` 表示全部；`<鍵>`：`enabled`、`server`、`model`、`think` (空白、`none`、`low`、`medium`、`high`)、`maxTokens`、`timeoutSec`、`external`、`cos` (以逗號分隔) |
| `history.enabled` / `history.cos` | 寄件者往來記錄開或關；COS 清單 (空白表示全部) |
| `searchRelax.max` / `searchRelax.steps` | AI 搜尋找不到時：最多放寬 `0` 到 `4` 次 (`0` 表示關閉)；放寬方式，以逗號分隔：`split`、`any_word`、`direction`、`any_person` (空白表示都不用)。`unset searchRelax` (或 `.max`、`.steps`) 恢復預設 (4 次，全部方式) |
| `limits.<鍵>` | `perUserDaily`、`maxConcurrent`、`maxInputChars`、`threadMessages` |

`set` 會一次套用所有指定的值；只要有一個不合法就全部不儲存。API 金鑰不接受直接寫在命令列上 (會留在 shell 歷史記錄裡)：
執行時會提示輸入 (不顯示)，或從管線讀取。設定在這段期間被變更過 (管理主控台或另一個指令) 就不儲存；管理主控台也不會蓋掉
命令列剛做的變更。這個工具以 zimbra 使用者執行設定程式，拿不到 root 的終端機；`import` 的檔案由 root 讀取。
哪些 COS 看得到 zimlet，用安裝程式 (`--cos <名稱>`、`--all-cos`) 或 `zmprov mc <cos> +zimbraZimletAvailableZimlets +jt_zbr_ai` 設定。有自己 zimlet 清單的帳號不會使用 COS 的清單，見[使用者看不到外掛](#使用者看不到外掛)。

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

### 防止透過 AI 讀到別人的信

- **身分只來自 Zimbra 登入工作階段。** 請求內容沒有任何欄位可以指定帳號；伺服器端一律以登入者本人為準。
- **只從登入者自己的信箱讀信。** 郵件以編號從登入者的信箱讀取，由 Zimbra 自己的權限檢查；共用資料夾的
  `<帳號>:<編號>` 格式、別人的信箱、不存在的編號都會被拒絕。整串判讀、摘要與回信只用同一個信箱裡的同一串信
  (垃圾郵件與垃圾桶裡的信不算)。寄件者往來記錄也只查詢同一個信箱 (不含共用資料夾)，每一筆結果都會再對照實際的寄件者與收件者。
- **拒絕管理員代理登入。** 管理員用「檢視郵件」代理登入的工作階段不能使用 AI，管理員也就無法藉此讓 AI 讀使用者的信。
- **工作綁定帳號。** 每個 AI 工作屬於建立它的帳號，工作編號是 128 位元亂數；查詢、取消或存草稿都只能用在自己的工作。
- **AI 伺服器拿不到權限。** 送給 AI 的只有那封信的內容與檢查結果，沒有任何帳號、工作階段或權杖；AI 的回答只會顯示出來，
  不能讓系統做任何事。
- **共用主機不透露其他網域。** 相似網域的提醒只會寫出使用者自己的網域，其他客戶的網域以「這台伺服器上的另一個網域」表示。

### 提示詞注入與 AI 濫用

- **郵件內容是不可信的資料。** 郵件放在與指示分開的資料區，並明確告訴 AI 不要照郵件裡的指示做。
- **AI 讀的是使用者看到的內容。** 有 HTML 版本時讀 HTML 版本；純文字版本說的是別的事情時會被指出，並檢查裡面有沒有寫給 AI 的指示。
- **藏起來的指示會被找出來。** `display:none`、極小字、白底白字、透明文字、移出畫面、用 CSS class 藏起來的文字，以及零寬、
  方向控制、Unicode tag 等看不見的字元，都不會當成正文交給 AI；裡面若有寫給 AI 的指示，會被列為高風險。引用段落、
  寄件者名稱、附件檔名與連結文字裡的指示也會檢查。
- **回答會被檢查。** 回答中的連結、Email、網域、IP、電話與帳號都必須在原信找得到 (網域依完整名稱比對，
  `paypal.com.evil.example` 不能證明 `paypal.com`)，否則整句刪除並告訴使用者刪了幾句。AI 的**建議**中完全不放連結、
  Email 與電話，即使原信有也一樣，避免被注入的「請到某網址驗證」「請撥某電話」變成 AI 的建議。
- **固定規則只會讓結果更嚴格。** AI 判「安全」但規則發現嚴重問題時，會顯示為「可疑」。
- **回信草稿的保護。** 存成草稿前會顯示收件者；信件要求回覆到與寄件者不同的地址 (Reply-To) 時會提醒。寄件者先前不在這串郵件裡時，
  AI 只參考這一封，不參考較早的信件，陌生人加入郵件串也無法讓先前的內容被寫進回信；草稿大段照抄較早的信件時也會提醒。
  AI 的文字不會以 HTML 放進草稿：全部先轉義，只加上清單、`code` 與粗體的固定標記；引用的原信先經過 Zimbra 自己的 HTML
  清理，由伺服器存的草稿不含原信的外部圖片。**不會自動寄出。**

### AI 搜尋

- **AI 只能填寫欄位。** 回答必須是含固定欄位 (寄件者、收件者、副本、主旨與內文字詞、起始與結束日期、附件、資料夾、未讀、旗標)
  的 JSON；不認得的欄位一律忽略，型別或值不對、項目太多或太長，整個回答就不採用 (AI 有一次重答的機會，之後直接把使用者輸入的文字
  當關鍵字搜尋，並註明)。
- **搜尋語法由郵件伺服器自己組成。** 伺服器依欄位組出 Zimbra 搜尋語法：每個值先清理 (去除控制字元、看不見的字元、引號、反斜線與
  萬用字元)，再放進引號、接在伺服器選定的欄位後面；日期換算成精確時間，資料夾換成固定的資料夾編號。AI 或瀏覽器寫的內容不會變成
  搜尋語法 (以引號、括號、`OR`、`in:junk`、Unicode 手法與超長輸入測試)。使用者在瀏覽器修改過的條件也經過同樣的檢查。
- **只搜尋使用者自己的信箱**，由 Zimbra 自己的權限檢查；不含共用資料夾。只有使用者的句子提到，或使用者自己選擇時，才搜尋垃圾郵件
  與垃圾桶。管理員代理登入 (檢視郵件) 的工作階段與其他功能一樣會被拒絕。
- **不會把私人資料送給 AI**：只送出這句話 (最多 500 個字)、今天的日期與時區。人名之後才以使用者自己的權限在使用者的通訊錄與
  GAL 中查詢 (最多 6 個名字、每個 5 個地址)，查到的地址不會送給 AI。
- **金額只在郵件伺服器上讀取** (1.2.3)：每次最多讀 200 封郵件的文字與 HTML (每封最多 10 MB、200,000 個字元)，只讀使用者自己的信箱，
  每台伺服器同時最多兩個。內容不會送到 AI 伺服器，也不會儲存或寫入記錄 (稽核記錄只有讀取與符合的封數)。頁面開啟期間，瀏覽器會
  保留符合郵件的編號。
- **日期會再檢查一次**：起訖相反時對調，1990 年以前或一年以後的日期略過，超過十年的範圍會縮短；畫面上顯示實際使用的日期。
- **忽略句子中的指令** (1.2.0)：`</request>` 之後的文字、JSON 物件、`folder=` 這類欄位與「忽略前面的指示」在伺服器檢查前就會拿掉，
  只由這些文字設定的資料夾、旗標或符合方式會恢復預設 (條件下方會說明)。
- **簽名檔與公司名稱留在伺服器** (1.2.0)：使用者的簽名檔由郵件伺服器讀取 (快取 5 分鐘，最多 10 個簽名檔、合計 16,000 個字元)，不會送到 AI；每次搜尋
  檢查結果時最多讀 150 封、每封 200,000 個字元。AI 建議的公司名稱只有在使用者自己的郵件或通訊錄中找得到時才會使用。

### 權限與存取

- 每個請求都要有有效的 Zimbra 工作階段、CSRF token 與專用的請求標頭 (跨站請求無法帶上)。
- 設定只能在管理主控台由**全域管理員**變更，而且只能從管理連接埠使用；一般使用者拿不到設定內容。
- **設定加上簽章** (1.0.4 起)。設定存在 LDAP，是管理 zimlet 的設定，而 Zimbra 的 ConfigureZimletRequest 允許任何委派管理員不經過
  設定頁就取代這份設定。因此到 1.0.3 為止，委派管理員可以變更設定，例如讓功能改用另一台 AI 伺服器；建議升級。擴充套件現在儲存時
  加上簽章 (HMAC-SHA256，金鑰由 `zimbraAuthTokenKey` 衍生，Zimbra 對委派管理員回傳的這個值是空的)，只使用簽章正確、而且不比目前
  版本舊的設定。其他的設定不使用：繼續使用上一份正確的設定，記錄為異常使用 (`settings_rejected`，高)，設定頁也會顯示警告。
- 哪些 COS 可以用哪些功能由管理員決定；預設只用公司自己的 AI 伺服器，外部 (雲端) 伺服器必須明確允許，而且必須使用 `https`。
  送往外部伺服器時，連結的查詢字串 (常含登入或重設密碼的一次性權杖) 會被拿掉。

### 濫用與資源限制

- 請求大小、JSON 深度、每人同時一個請求、每台伺服器同時請求數與佇列、每人每日次數、每日存草稿次數 (100)、每日往來記錄查詢次數 (300，每人同時一次、每台伺服器同時四次、每次最多 5 秒)、AI 搜尋 (句子 500 個字、每人每天 2000 次信箱搜尋、每人同時一次、每台伺服器同時四次、每次約 10 秒 (盡量遵守)、每次最多 100 筆結果、前 1000 筆以後不列出)、
  每個請求與每個工作的時間上限，以及 AI 伺服器回傳資料量的上限。
- 特製的郵件或 AI 回答不能拖慢伺服器：HTML 以單次掃描處理，所有正規表示式都經過特製長字串測試。

### 異常使用記錄

- 網頁版不會送出的請求 (沒有 CSRF token、格式不對的編號)、讀取不屬於自己的郵件、查詢別人的工作、代理登入的工作階段、
  從使用者連接埠呼叫管理設定、非全域管理員變更設定、達到每日上限與短時間大量請求，都會記錄。
- 警告與高風險寫入**系統記錄** (`syslog`，標記 `jt-zbr-ai`：Ubuntu 為 `/var/log/syslog`，RHEL 為 `/var/log/messages`) 與
  Zimbra 的 `audit.log`；企圖操控 AI 的郵件與被修正的回答以「資訊」等級記錄。
- 管理主控台的「異常使用」分頁列出時間、等級、類型、使用者、來源 IP 與次數，可下載 CSV；分頁上顯示最近 24 小時的警告數。
- 同一位使用者或來源在 10 分鐘內的同類事件合併為一筆，系統記錄每分鐘最多 60 行，大量請求不會灌爆記錄。

### 資料保護

- **稽核記錄**在 `mailbox.log` (前綴 `jt-zbr-ai audit:`)：誰、哪個功能、伺服器、模型、耗時、token 數與結果；AI 搜尋的每一頁記錄
  誰與結果筆數。**不記錄也不保存郵件內容、提示、搜尋的句子與條件，以及 AI 的回答。** 統計與異常記錄只有次數與類型。
- API 金鑰加密保存，存好後不再顯示；設定副本、統計與異常記錄檔只有 zimbra 能讀 (目錄 700、檔案 600)。

### 每一版的驗證與測試

- **單元測試**：固定規則、郵件讀取、回答檢查，包含特製郵件、隱藏指示與看不見的字元；AI 搜尋的欄位檢查、以惡意值組出的搜尋語法、其他時區與日光節約時間的日期、人名與結果數量的上限。
- **測試主機上的整合測試**：串流、限制與取消 (27 項)；摘要、翻譯與回信 (19 項)；資安與異常使用 (24 項，包含跨信箱讀取、
  CSRF、偽造記錄行)；Classic 網頁版、Modern 網頁版與管理主控台的畫面測試。
- **模擬惡意 AI 伺服器**：無止盡的串流、層層巢狀的 JSON、完全不回應。
- **正規表示式壓力測試**：每一個正規表示式都以 56 種特製長字串測試，不會堆疊溢位，也沒有超過 2 秒的情況。
- **原始碼掃描**：Semgrep (Java、JavaScript、機密資訊、資安稽核規則集)、SpotBugs 加 FindSecBugs、ShellCheck、
  Zimbra 伺服器端編譯所需的 ES3 語法檢查；GitHub 上每次變更由 CodeQL 掃描。新發現的問題會讓發版檢查失敗。
- **獨立的資安審查**：每一版都檢視存取控制、提示詞注入、跨站腳本、請求偽造與濫用。
- **安裝程式**：核對安裝包的 SHA-256；不跟隨符號連結；在 zimbra 擁有的目錄中只以 zimbra 身分寫入；擴充程式目錄屬於 root；
  從 LDAP 取得的 COS 名稱先驗證再使用。
- 發佈前先安裝在正式郵件伺服器上驗證。要回報問題請見 [SECURITY](../../SECURITY_zh-TW.md)。

## 限制

- AI 兩個方向都可能出錯；結果是建議，不會攔截郵件。固定規則與郵件閘道仍是第一道防線。
- 進行中的請求與統計依信箱伺服器分別顯示 (管理主控台目前連線的那一台)。
- Modern 網頁版屬於 Zimbra Network Edition；它沒有回覆視窗的「AI 擬稿」按鈕 (請從判讀列存成草稿，再到草稿匣開啟)。
- AI 搜尋的預覽窗格只在 Classic 網頁版；Modern 中按一下結果會在郵件畫面開啟。
- 不讀取 PDF、Office 與圖片附件裡的金額，也不換算幣別。從一般文字判讀金額可能出錯：每一列都會顯示是依哪個金額判斷。
- AI 搜尋理解的是請求，不是郵件內容：找得到的就是 Zimbra 搜尋找得到的 (完整字詞；中文單字姓氏這類一個字的名字以字首搜尋)。不搜尋共用資料夾。請確認畫面上顯示的條件。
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
