# 變更記錄 — jt-zbr-pmg

[English](CHANGELOG.md) | **繁體中文** | [日本語](CHANGELOG_ja.md)

## 1.1.4

- Modern 網頁版：網頁版的 Content Security Policy 不允許在 Proxmox MG 頁籤內顯示 PMG 隔離區頁面時 (Zimbra 10.1.23
  以後的版本使用預設的 `frame-src 'self'`)，頁籤現在會說明原因，不再顯示空白或錯誤的頁面，並提供「**在新分頁開啟隔離區**」按鈕。
  新分頁會開啟由擴充元件在 Modern 網頁版之外提供的一個小頁面 (`/service/extension/jt-zbr-pmg/tab`，使用嚴格的
  Content Security Policy)，以和頁籤相同的方式、用新的一次性登入碼登入 PMG。這個頁面只有從這個按鈕開啟時才會執行
  (一次性的交接資料；網址中沒有登入碼或權杖)，Zimbra 的登入工作階段結束時，也會一併登出 PMG。另有一行給管理員的說明，
  連到 README 中在 `frame-src` 允許 PMG 位址的段落，設定後隔離區就會再次顯示在頁籤內。PMG 頁面在 30 秒內既沒有載入
  也沒有被封鎖時，頁籤也會在「重試」旁提供新分頁的選項。Classic 網頁版不受影響。
- 服務類別 (COS) 只有 Modern zimlet 的帳號，現在也能使用 Proxmox MG 頁籤 (原本擴充元件登入時要求要有 Classic zimlet)。
  在帳號自己的清單或它的 COS 清單中，Classic zimlet 已啟用 (`+` 或 `!`)，或 Modern zimlet 已啟用且 Classic zimlet 沒有設為 `-`，
  而且該 zimlet 在伺服器上已啟用時，才允許登入。要撤銷這個外掛，請移除兩個 zimlet，或設定 `-jt_zbr_pmg` (見 README)。
  安裝程式現在會處理 COS 中兩個 zimlet 的 `+`、`!` 與 `-` 形式。
- 安裝程式：擴充元件、PMG 程式 (每個 PMG 連線都會啟動它) 與它的 systemd 單元檔，現在以不可分割的方式替換 (先寫到旁邊的暫存檔，
  再改名蓋過舊檔)，升級期間不會執行到寫到一半的檔案；目的地是符號連結時會拒絕。
- PMG 端只有版本號變更。照常先升級 PMG，再升級每一台 Zimbra 伺服器。
- 擴充元件有變更 (新分頁的頁面)，所以安裝程式會重新啟動 mailboxd (會先詢問；加上 `--yes` 則直接重新啟動)。

## 1.1.3

- Modern 網頁版：Modern zimlet 可以在 Zimbra 10.1.23 以後的版本 (Modern UI 5.0.0) 載入。原本只宣告相容 Modern UI 4.x，
  Modern UI 5.0.0 的伺服器會把它排除，畫面上完全不會出現；現在改為宣告相容 4.0.0 以後的版本。已在 Zimbra Network Edition
  10.1.23 實測。Classic 網頁版不受影響。
- 在 10.1.23 上，Zimbra 本身的幾個舊版 Modern zimlet (zimbra-zimlet-nextcloud、zm-x-zimlet-undosend、zimbra-zimlet-webex、
  zimbra-zimlet-eml-export、zimbra-zimlet-anyframe) 會啟動失敗；所有 Modern zimlet 是一起載入的，只要它們還開著，所有
  Modern zimlet 都不會啟動。在 Zimbra 提供新版之前，請從服務類別 (COS) 或帳號的 zimlet 清單移除它們。
- 在 10.1.23 上，Zimbra 為 Modern 網頁版設定的 Content Security Policy (`zimbraReverseProxyModernCSPPolicy`，預設
  `frame-src 'self'`) 會封鎖 Proxmox MG 頁籤內的 PMG 隔離區頁面 (頁籤與判定資訊列仍可使用)。請把頁籤用到的兩個 PMG 位址
  都加到 `frame-src`，例如 `frame-src 'self' https://pmg.example.com:8007 https://pmg.example.com:8006`，政策的其他部分
  維持不變，再重新啟動 proxy (`zmproxyctl restart`)；詳見 README (系統需求、網路)。Classic 網頁版不受影響。
- Zimbra 端只更新 zimlet，不需要重啟 mailboxd。PMG 端沒有變更。

## 1.1.2

- 「Proxmox MG」分頁會在背景自動保持 PMG 的登入。PMG 的登入在電腦睡眠、瀏覽器凍結分頁或網路中斷後可能過期，
  原本切回分頁時會看到 PMG 的登入畫面；現在 zimlet 會在背景重新登入 (與「重新載入」按鈕相同的單次登入)：
  - 電腦睡眠或分頁被凍結 30 分鐘以上之後；
  - 網路中斷 1 分鐘以上、恢復連線之後；
  - 分頁沒有開著時，每 60 分鐘一次。
  背景登入失敗時，每 30 秒重試一次，最多 5 次；之後切到分頁時也會再試一次。分頁開著時不會自動重新載入
  (睡眠或網路中斷之後除外)。Classic 與 Modern 網頁版都適用。
- PMG 端只有版本號變更。照常先升級 PMG，再升級每一台 Zimbra 伺服器。
- Zimbra 端只更新 zimlet，不需要重啟 mailboxd。

## 1.1.1

- Modern 網頁版：Modern zimlet 為 Zimbra NE 10.1.23 預作準備 (10.1.23 將 Modern 網頁版改為 Modern UI 5.0.0，
  Content Security Policy 更嚴格、zimlet 工具更新)：
  - 網頁版缺少 zimlet 需要的介面時，zimlet 不載入，網頁版其他部分照常運作；
  - 某個部分出錯時只隱藏該部分，不會讓整個網頁版出錯；
  - 樣式一律由 zimlet 自己加入，不會再被其他 zimlet 的樣式取代。
- Modern 部分與 10.1.23 的相容性仍在測試中。確認之前，請將 Modern UI 套件維持在 10.1.22 (依 Zimbra 的三步驟修補方式)
  或改用 Classic 網頁版。Classic 網頁版沒有變更。
- Modern 網頁版：確認對話框 (封鎖、信任、移除) 改為不使用 HTML 標記建立，地址一律以純文字顯示。外觀與操作不變。
- PMG 端只有版本號變更。照常先升級 PMG，再升級每一台 Zimbra 伺服器。
- Zimbra 端只更新 zimlet，不需要重啟 mailboxd。

## 1.1.0

先升級 PMG，再升級每一台 Zimbra 伺服器。從這一版起，每一版都會一起升級 PMG，兩端的版本號相同。

- **管理主控台頁面** (首頁 > 設定 > jt-zbr-pmg，只限全域管理員，English、繁體中文、日本語)：
  - **狀態**：從這台信箱伺服器看到的檢查清單，每個問題都附修正方式：PMG 整合 API 與 REST API 是否連得到、登入連接埠、
    PMG 端版本、用戶端憑證 (剩幾天、下次自動更換的時間、PMG 是否接受它的有效期)、PMG 為這台伺服器登入的網域
    (以及那裡缺少的 Zimbra 網域)、判定資訊列需要的 PMG 標頭規則、SPF、PMG 的憑證、LXC 防火牆提醒、啟用 zimlet 的
    服務類別 (COS)，以及主控台儲存的設定是否已套用到這台伺服器。PMG 本身的安全設定 (允許清單、頻率限制、網域、
    LDAP 設定檔、金鑰) 只以唯讀顯示，並附上在 PMG 變更它們的 `jt-zbr-pmg` 指令；無法從 Zimbra 變更。
  - **設定**：config.properties 中 Zimbra 端的設定 (PMG 網址、逾時、用戶端憑證有效期與更換時間、PMG 寄出郵件的主機、
    Zimbra 主機名稱、上游 Zimbra MTA、amavis 連接埠)。每個值都嚴格檢查 (只接受 https 與 PMG 固定的路徑、主機名稱或位址、
    連接埠、範圍)，儲存前先測試連線；測試失敗就不儲存，除非確認「仍要儲存」。共用的值存在 LDAP，每一台信箱伺服器
    在一分鐘內寫進自己的 config.properties；上游 MTA 與 amavis 連接埠只套用到主控台所在的伺服器。檔案以 zimbra 身分
    原子性寫入，保留原本的權限。誰改了什麼會寫入系統記錄 (標記 jt-zbr-pmg)。
  - **最近活動**：誰登入隔離區，誰信任、封鎖、取消信任或解除封鎖了哪個寄件者 (這台伺服器最近 200 筆動作，保存在
    記憶體中；不記錄郵件內容)。
  - **異常使用**：被拒絕的請求 (沒有 CSRF 權杖、代理登入的工作階段、未啟用 zimlet 的帳號、格式不正確的請求、
    想信任自己的網域)、達到頻率限制，以及 PMG 拒絕的登入；也寫入系統記錄，與 jt-zbr-ai、jt-zbr-doc 相同。
- **主控台設定加上簽章**：共用設定存在 LDAP，是管理 zimlet jt_zbr_pmg_admin 的設定。Zimbra 的 ConfigureZimletRequest
  允許任何委派管理員寫入這份設定，連沒有任何授權的網域管理員也可以，不經過主控台頁面 (只限全域管理員)。若沒有簽章，
  委派管理員就能讓每台信箱伺服器改用自己的 PMG 位址 (隔離區登入、偽造的判定、註冊)。這是 1.1.0 發布前的安全審查發現的，
  已在測試伺服器確認；已發布的版本都沒有存放這些設定。
  - 主控台儲存時加上簽章 (HMAC-SHA256，金鑰由 zimbraAuthTokenKey 衍生，Zimbra 對委派管理員回傳的這個值是空的)。
    信箱伺服器只套用簽章正確的設定，不會套用比已套用版本更低的版本 (不論 id)，同一版本也必須是相同的設定 (無法讀取的設定也一樣)；否則 config.properties 維持原樣，記錄一筆高嚴重度事件
    (「異常使用」與系統記錄，settings_rejected)，狀態與設定頁也會顯示。重新儲存設定頁後，會以有簽章的設定取代。
  - 每次連線測試 (主控台的測試與儲存) 都寫入系統記錄，包含管理員與連線的 PMG 主機 (connection_test)。
  - 對 PMG 的每個請求整體都有時間上限 (連線、狀態列、標頭與回應合計：連線逾時加上逾時時間)，回應最多讀取 1 MB；更大的回應讀到上限為止，更慢的請求視為失敗。
  - 寫入 config.properties：在以反斜線結尾 (值接到下一行) 的項目之後新增的設定會放在獨立的一行，取代的項目也會一併移除接續的行。
- PMG：主控台使用的新唯讀呼叫 `/api/v1/status` (雙向 TLS，只回傳呼叫端伺服器自己的金鑰與網域清單，允許清單 api_allow、
  sso_allow 與允許的網域清單只給數量，不含機密，每台伺服器每小時 120 次)。`jt-zbr-pmg check` 不變。
- 版本號全部一致：Zimbra 伺服器擴充套件回報外掛的版本 (網頁版讀取的資訊、系統記錄中的「loaded」一行)，不再顯示擴充套件的內部編號 (例如安裝 1.0.3 卻顯示 0.6.1)。安裝程式每次安裝與升級都會把版本寫入 /opt/zimbra/conf/jt-zbr-pmg/installed-version，擴充套件在檔案變更時重新讀取，沒有變更擴充套件的升級不必重新啟動 mailboxd 也會顯示新版本號。安裝程式的輸出也不再顯示擴充套件的內部編號。
- 伺服器擴充套件有變更，mailboxd 會重新啟動一次。

## 1.0.3

Zimbra 伺服器與 PMG 都要升級 (PMG 端只有 `jt-zbr-pmg check` 的輸出變更)。

- Classic 網頁版：郵件在新視窗開啟時，PMG 判定資訊列的底色和在閱讀窗格裡相同 (先前 Zimbra 佈景主題的規則讓它變成白色)。
- `jt-zbr-pmg check`：同一個位址出現在多個 LDAP 設定檔時，改為提示 [INFO]，不再列為警告。帳號同時存在於多台 Zimbra 伺服器 (例如郵件先經過一台再轉到另一台) 時這是正常的；jt-zbr-pmg 依固定順序讀取設定檔，只有在 Zimbra 之外直接登入 PMG 隔離區時，密碼會隨機比對其中一個設定檔。
- 不需要重新啟動 mailboxd。

## 1.0.2

只需要升級 Zimbra 伺服器：擴充程式與 PMG 端都沒有變更。

- Modern 網頁版：PMG 判定資訊列與 jt-zbr-ai 資訊列的高度一致 (兩條資訊列的按鈕與標籤使用相同的行高)。
- Modern 網頁版：zimlet 說明和 Classic 一樣以專案名稱開頭 (「jt-zbr-pmg：…」)。
- README 與 Pages：新增「使用者看不到外掛」一節。帳號有自己的 zimlet 清單 (直接在帳號上設定 `zimbraZimletAvailableZimlets`) 時，不會使用 COS 的清單；這一節說明如何找出這些帳號並加入 zimlet。「設定」一節移除單一帳號的 `zmprov ma` 範例：對沒有自己清單的帳號執行時，會產生只有這個 zimlet 的清單，帳號就看不到 COS 的其他 zimlet。
- 只更新 zimlet，不需要重新啟動 mailboxd。

## 1.0.1

先升級 PMG，再升級每一台 Zimbra 伺服器。擴充程式有變更：需要重新啟動 mailboxd (安裝程式會詢問)。

- **判定依 PMG 的實際規則**：「正常、可疑、垃圾郵件」的分界和說明文字，改從 PMG 規則庫讀取，依據是啟用中、套用到所有外來郵件的垃圾郵件等級規則 (標示、隔離、封鎖)；只讀取，不會更改 PMG 設定。每台 Zimbra 伺服器每 10 分鐘讀一次。讀不到時 (例如 PMG 端還是舊版) 沿用 PMG 預設的 3 與 5，說明會註明「依 PMG 預設」。
- **可疑以上顯示分數**：判定標籤顯示垃圾郵件分數，例如「可疑 4.2 分」。
- 「來源」按鈕改名為「寄件來源」並加上圖示。
- Classic 網頁版：判定資訊列與 jt-zbr-ai 的資訊列右側對齊；在主視窗和新視窗開啟郵件時，順序都是 PMG 在上。

## 1.0.0

**資安更新，建議升級。** 先升級 PMG，再升級每一台 Zimbra 伺服器。擴充程式有變更：需要重新啟動 mailboxd (安裝程式會詢問)。

- **資安修正** (發版前的獨立審查發現)：
  - 安裝程式：具有 `zimbra` 使用者權限的本機帳號，原本可以經由用戶端金鑰的密碼檔，讓以 root 執行的安裝程式寫入它指定的檔案。現在安裝程式會檢查該檔案的格式、傳給 curl 的每個值都加上引號、不再把任何機密交給 `zimbra` 使用者的程序，並在使用前檢查從 Zimbra 讀到的每個值 (主機名稱、設定、網域)。一次性 token 只從標準輸入讀取 (`--token -`)。
  - 判定資訊列只對真的經過 PMG 的郵件顯示：最新的 `Received` 標頭必須符合 Zimbra 自己寫入的格式並連到 PMG 的位址，PMG 的標頭必須剛好出現一次。寄件者無法再偽造出「正常」的資訊列。經由另一台 Zimbra 伺服器收信的 Zimbra 伺服器，請在 `zimbra.relays` 設定那一台。
  - 遇到惡意標頭時解析仍然很快 (先截到固定長度，正規表示式有上限)。
  - 擴充程式：每個帳號的次數上限 (登入每分鐘 10 次、其他 PMG 呼叫 60 次)，超過 4 KB 的請求內容會被拒絕，格式錯誤的 JSON 會被正確拒絕；不能信任整個自己的網域。
  - PMG：每個連接埠 (8007、8008) 各一個 socket 並有連線上限，所有連線合計的 CPU、記憶體與程序數有上限，允許清單也設成 systemd 的位址篩選 (LXC 之外)，加強 systemd 隔離設定；輸入檢查更嚴格。
- **每台 Zimbra 伺服器綁定自己的郵件網域。** 安裝程式會把伺服器的網域登記到 PMG；PMG 只為這些網域中的地址登入 (LDAP 別名指向其他網域時也一樣)。PMG 只接受自己會把該網域郵件送到這台伺服器的網域，其他網域需要一次性 token。在 Zimbra 新增網域後：`bash jt-zbr-pmg-install.sh --sync-domains`。管理指令：`jt-zbr-pmg domains`。以 0.x 登記的伺服器在執行 1.0 安裝程式登記清單之前，仍可用於所有轉送網域；升級前請先在 PMG 確認每個網域都轉送到它的 Zimbra 伺服器 (Transports)。
- **登出 Zimbra 時一併登出 PMG** (關閉或重新整理瀏覽器分頁時也是)。
- **判定資訊列改成一行**：判定與 SPF 以標籤顯示，點一下開啟小視窗看詳細內容 (分數與意義、SPF 結果與 `Received-SPF` 內容)。「**來源**」開啟寄件路徑，「**判定 [n]**」顯示規則。所有檢視左右都有 8 px 間距。
- 內嵌的 PMG 頁面在 sandbox 中執行 (PMG 自己的程式、表單、彈出視窗與下載都可用，但不能讓 Zimbra 頁面跳轉)。
- PMG 上的 `--uninstall --purge` 也會移除 `X-PMG-Spam-Info` 標頭動作；文件列出沒有 `--purge` 時會保留的項目。
- zimlet 說明以專案名稱開頭；繁體中文的 Collapse 改為「收合」。
- Classic 與 Modern 網頁版功能相同。

## 0.8.3

- 寄件路徑視窗的說明改寫：上方用白話說明郵件經過的每一站與怎麼看這張表；欄位名稱加上專業用語 (寄出主機 (自稱名稱，HELO)、
  來源 IP、反向 DNS)；下方逐項說明寄出主機、來源 IP 與反向 DNS、協定 (ESMTPS、ESMTP、ESMTPSA、LMTP)、延遲，
  以及哪些記錄可能被偽造。Classic 與 Modern 網頁版都有。
- 只更新 zimlet，不需要重新啟動 mailboxd。

## 0.8.2

- 判定資訊列的「詳細判定 (n 條規則)」改成有外框和箭頭的按鈕，放在右側按鈕群，和 jt-zbr-ai 資訊列的「展開」「收合」相同；
  展開後顯示「收合」。Classic 與 Modern 網頁版都有。
- Proxmox MG 分頁：頁面載入之後才進入隔離區的郵件 (分頁上的數字)，要按「重新載入」才看得到。現在開啟分頁時，
  如果有新的隔離郵件，會自動載入最新的清單。Classic 與 Modern 網頁版都有。
- Modern 網頁版英文介面：判定資訊列的「Sent from:」後面少一個空格。
- README 與 Pages：詳細規則與寄件路徑改用仿冒國稅局通知的範例截圖。
- 只更新 zimlet，不需要重新啟動 mailboxd。

## 0.8.1

- **寄件伺服器只顯示 FQDN**：判定資訊列預設只顯示寄件伺服器的名稱，不顯示 IP。點一下會開啟**完整的寄件路徑**：每一站的寄出主機、
  反解名稱、IP、收件主機、協定、時間與延遲；同一台伺服器內部的轉交以灰色顯示，把郵件送到郵件閘道的那一站會標示出來。
  Classic 與 Modern 網頁版都有。
- **新視窗**：在新視窗開啟的郵件也會顯示 PMG 判定資訊列。
- 頁面或閱讀窗格變窄時，資訊列會跟著縮到看得見的寬度 (有些 HTML 信 Zimbra 會固定寬度)。
- **資安**：
  - 安裝程式在 zimbra 擁有的設定目錄 (`/opt/zimbra/conf/jt-zbr-pmg`) 中改為只以 zimbra 身分寫入，並拒絕符號連結
    (先前以 root 寫入，已被入侵的 zimbra 帳號可藉符號連結讓安裝時覆寫系統檔案)；擴充程式目錄改由 root 擁有；
    從 LDAP 取得的 COS 名稱先驗證再使用；設定檔中的 PMG 位址與用戶端名稱先檢查格式。
  - 與 PMG 的連線明確只用 TLS 1.3 與 1.2；寄件者格式檢查限制長度與重複次數。
  - 發版檢查加入 Semgrep、SpotBugs + FindSecBugs、ShellCheck、ES3 語法檢查與正規表示式壓力測試。
- 版本號從 0.5.4 直接跳到 0.8.1。

需要重新啟動 mailboxd (擴充程式更新，安裝程式會處理)。

## 0.5.4

- Modern 網頁版：背景預先登入的隔離區會顯示「No data」，要重新載入才有資料 (PMG 介面在隱藏時不會載入清單)。現在改在畫面外以正常大小載入，開啟頁籤時就會列出郵件。
- README 與 Pages：加上 Modern 網頁版的畫面截圖。
- 只更新 zimlet，不需要重新啟動 mailboxd。

## 0.5.3

**安全性** (對整個外掛做了獨立的資安審查，請升級)：
- Classic 網頁版：特製的郵件標頭 (寄件伺服器名稱) 可以在判定資訊列注入標記並在 Zimbra 中執行程式 (XSS)。現在所有值放進屬性時也會編碼，寄件伺服器名稱只接受主機名稱可用的字元。每次發版檢查都會跑新增的測試。
- 安裝程式：一次性 token 與用戶端金鑰密碼不再出現在指令列 (`--token -` 從標準輸入讀取 token，印出的指令也改成這樣)；PMG 的憑證鏈必須能以保存的錨點驗證 (防止中間人附上自己的 CA)；所有選項的值使用前都會檢查；本機的 `--package` 會先複製再核對。
- PMG 端元件：已登記的伺服器不能接管其他伺服器的名稱或金鑰；SSO 連結只能在 Zimbra 頁籤內使用 (把代碼當連結傳給別人不會讓對方登入)；大量連線不會再讓服務停止；沙箱更嚴格 (看不到其他程序與核心記錄，不能讀 /etc/shadow)。
- README：請在防火牆限制 8007、8008 埠。

- Modern 網頁版：確認視窗、提示訊息與淺色/深色偵測改為作用在使用者看到的頁面 (Modern 網頁版把 zimlet 的程式放在另一個沙箱中執行)。
- Modern 網頁版：Proxmox MG 頁籤保持登入狀態。登入後即在背景登入 PMG，切換頁籤時也會保留，開啟頁籤時立即顯示，不必每次重新認證。
- PMG 端安裝程式：多台 Zimbra 伺服器 (`--zimbra ip1,ip2`) 時，為每台各印出一行指令，各有自己的一次性 token。
- 只更新 zimlet，不需要重新啟動 mailboxd。升級後請使用者重新整理網頁。

## 0.5.2

- 修正：0.5.1 在 Modern 網頁版的判定資訊列失去樣式。只更新 zimlet，不需要重新啟動 mailboxd。

## 0.5.1

- 修正：「**取消信任**」、「**解除封鎖**」會出現「無法更新 PMG 名單」(擴充從 PMG 名單移除地址的方式錯誤)。
- 修正：在 Modern 網頁版，確認視窗與提示訊息不會顯示 (Modern 網頁版把 zimlet 的樣式限制在 zimlet 自己的區塊內)。
- Classic 網頁版：確認視窗中按 Enter 改為「否」，焦點也停在「否」。
- 確認按鈕會寫出動作名稱 (取消信任、解除封鎖)。
- 中文用語統一為「篩選」。
- 擴充 0.5.1，升級時會重新啟動一次 mailboxd。升級後請使用者重新整理網頁。

## 0.5.0

- **Modern 網頁版** (Zimbra Network Edition)：功能與 Classic 網頁版相同。
  - 「郵件」旁的「Proxmox MG」頁籤：使用者自己的 PMG 隔離區，不必再登入一次，並顯示隔離區的新郵件數量。
  - 信件內文上方的判定資訊列，以及信件「更多」選單裡的 **Proxmox MG**。
  - PMG 以使用者的語言開啟，淺色/深色也跟著 Zimbra；頁籤開著時切換主題，PMG 也會跟著切換。
  - 直接使用 Modern 網頁版提供給 zimlet 的元件撰寫，不需要建置工具，也不用任何 npm 套件。
- **兩種網頁版共用同一支安裝程式**：Modern 版 zimlet 只裝在有 Modern 網頁版的伺服器上，啟用的 COS 與 Classic 版相同；在 Open Source Edition 上，安裝程式會說明並只裝 Classic 的部分。Modern 部分出問題只會顯示警告，不會中斷安裝。新增選項 `--no-modern`。
- **信任/封鎖都會先確認**：信任、封鎖、封鎖網域都會先顯示確認視窗，預設停在「取消」 (之前信任單一寄件者會直接生效)。
- **清單狀態**：判定資訊列會顯示寄件者或其網域是否已信任或已封鎖，按鈕也會變成「**取消信任**」、「**解除封鎖**」、「**解除封鎖網域**」。已信任的地址再按信任不會變更，並會提示；地址要從封鎖清單移到允許名單 (或反過來) 時，確認視窗會說明。
- 頁籤工具列的「外掛專案網站」旁會顯示外掛版本。
- 擴充 0.5.0 (新增動作：查詢清單狀態、從清單移除)，升級時會重新啟動一次 mailboxd。

## 0.4.8

- **PMG 使用自簽或公司內部 CA 憑證**：Zimbra 伺服器不再需要 Java 本身就信任 PMG 的憑證。PMG 端安裝程式會在給 Zimbra 的指令中印出憑證的 SHA-256 指紋 (`--pmg-fp`)；Zimbra 端安裝程式核對後，信任該憑證或其簽發 CA (PMG 換發憑證後仍可使用)。公開憑證 (Let's Encrypt) 照舊運作。
- `jt-zbr-pmg check` 會在 PMG 使用自簽憑證 (使用者瀏覽器會在 Proxmox MG 頁籤顯示憑證錯誤) 或憑證即將到期時提出警告。
- 若憑證列有該 IP，extension 也接受以 IP 位址連線 PMG。
- 支援 PMG **預設的自簽憑證** (CN 只有短主機名稱、沒有任何主機名稱 SAN)：信任錨點就是這張憑證本身時，Zimbra 伺服器直接釘選它，不再比對主機名稱；公司 CA 錨點仍會比對主機名稱。
- 支援 **Zimbra 接外部 AD/LDAP 認證**，以及 **PMG 沒有 LDAP profile**。PMG 對應登入中 Zimbra 帳號的方式：PMG 的 LDAP profile 有此地址時，用該帳號的主要地址 (合併別名)；否則直接用此地址 (`user_lookup = auto`，預設；設為 `ldap` 則拒絕 LDAP 查不到的地址)。所有實測過的組合見 README 的「認證組合」。
- PMG LDAP profile 以固定順序查詢 (依名稱，或 `ldap_profiles` 指定)；PMG 本身是隨機順序。
- `jt-zbr-pmg check` 新增：同一地址出現在多個 LDAP profile 時警告 (PMG 自己的隔離區登入會隨機挑一個 profile 驗密碼)、說明使用者在 Zimbra 以外能否開啟隔離區、CA 簽發的憑證未包含 PMG 主機名稱時警告。
- Extension 0.4.8 (升級時會重新啟動一次 mailboxd)。

## 0.4.7

### 安裝
- 兩台主機共用的**一行安裝程式** `jt-zbr-pmg-install.sh`：下載預先建置的安裝包並核對 SHA-256，不需要自行建置。
- 新的 Zimbra 伺服器以 **一次性 token** (1 小時內有效) 向 PMG 登記；PMG 端安裝程式會直接印出 Zimbra 上要執行的完整指令。
- 升級使用同一個指令；設定、金鑰與 COS 啟用狀態都會保留。只有 extension 本身有變更時才會重新啟動 mailboxd (extension 改為獨立版本號)。
- 新增 `--uninstall` (Zimbra 伺服器會自行在 PMG 註銷金鑰) 與 `--purge`。
- PMG：`jt-zbr-pmg check` 檢查前提條件並說明修正方式；`jt-zbr-pmg version`。

### 啟用 antispam 的 Zimbra 伺服器上的判定資訊列
- Zimbra 本身的 antispam (amavis) 會刪除所有 `X-Spam-*` 標頭，包括 PMG 的 `X-SPAM-LEVEL`，導致這類伺服器無法顯示判定資訊列。安裝程式現在會在 PMG 的 **Modify Header** 規則加上 `X-PMG-Spam-Info` 標頭 (`jt-zbr-pmg add-header`，可用 `--no-header` 略過)，zimlet 會優先讀取它。只有修改之後收到的郵件才會顯示資訊列。

### 其他
- 工具列按鈕改為「**外掛專案網站**」(含圖示)，取代「原始碼」。
- 觸發頻率限制的登記嘗試也會寫入稽核記錄。

## 0.4.5 — 首次公開版本

### Proxmox MG 頁籤 (Classic 網頁版)
- 在 Zimbra 內以單一登入開啟使用者自己的 PMG 原生垃圾郵件隔離區，不必再登入一次。
- PMG 隔離區認證可維持 `ldap`；垃圾郵件報告信中不含登入憑證。
- 登入 Zimbra 後在背景載入；認證期間顯示進度畫面；發生錯誤時可重試。
- PMG 頁面跟隨 Zimbra 的介面語言 (英文、繁體中文、日文) 與 skin 的明暗。
- 頁籤上顯示隔離區的新郵件數量。
- 在此頁籤隱藏 Zimbra 左側欄；工具列提供「重新載入」與「原始碼」按鈕。

### 讀信畫面
- PMG 判定資訊列：垃圾郵件分數與等級、SPF 結果、寄件伺服器、PMG 主旨標記，並可展開查看所有命中的規則。
- 信任寄件者、封鎖寄件者、封鎖寄件網域；畫面較窄時按鈕會自動縮成圖示。

### 其他操作入口
- 郵件清單右鍵選單 **Proxmox MG** (信任/封鎖寄件者或網域，可一次選多封)。
- Zimlet 面板的「Proxmox MG」：開啟隔離區、重新載入、原始碼；把郵件拖曳到這裡即可封鎖寄件者。

### 伺服器端
- Zimbra extension 提供 zimlet 使用的 JSON API (需要 Zimbra 工作階段與 CSRF token)。
- PMG 端元件：只有一支由 socket 啟動的程式，以 systemd 隔離執行，不常駐、不新增系統帳號。
- 伺服器間 API 採用雙向 TLS；用戶端金鑰在 Zimbra 伺服器上產生、在 PMG 以指紋固定，並在到期前自動輪替。
- 允許名單/封鎖清單的修改與隔離區數量，都以使用者自己的 ticket 透過 PMG REST API 進行。
