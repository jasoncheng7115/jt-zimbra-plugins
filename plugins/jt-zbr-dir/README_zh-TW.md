# jt-zbr-dir v0.8.1

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[jt-zimbra-plugins](../../README_zh-TW.md) 的一部分。

**網站：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-dir/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-dir/zh-TW.html)：功能介紹、畫面截圖與安裝指令。

**在公司網路外，讓 Outlook 與 Thunderbird 透過 LDAPS 查詢公司通訊錄。** 許多 Zimbra 伺服器對外只開放 IMAP、POP3 與 SMTP：
Outlook、Thunderbird 能收發信，卻查不到同事的地址。jt-zbr-dir 加上一個小型、唯讀的 **LDAPS 通訊錄閘道** (`jt-zbr-dir-gw`)。
由 Zimbra 把要發布的項目**推送**給閘道；閘道不會連線到 Zimbra 或 Active Directory (AD)，也沒有任何 Zimbra 或 AD 的密碼。
使用者以自己在 Zimbra 建立的 **LDAP 通訊錄連接密碼**登入閘道，這組密碼和信箱密碼是分開的。這組密碼和 Zimbra、Active Directory
以及其他 LDAP 驗證伺服器完全獨立：由閘道自行驗證，不會把登入轉送給這些伺服器，所以在閘道上猜密碼不會鎖住 Zimbra 或 AD 帳號，
也不會洩漏 Zimbra 或 AD 的密碼。搜尋要輸入幾個字，每次回傳的人數有上限，閘道也限制每個人、每個來源位址每天能讀取的筆數。
管理員開啟後 (預設關閉)，登入的郵件軟體也可以下載整份清單供離線使用 (Thunderbird 的「立刻下載」)，每天有次數限制並會記錄。

## 功能

- **給郵件軟體用的 LDAPS 通訊錄**：Outlook (Windows 傳統版桌面應用程式) 與 Thunderbird 可以用姓名或地址搜尋公司通訊錄；
  Thunderbird 寫信時也會自動帶出地址。只提供 LDAPS (連線一開始就是 TLS)：不開放未加密的 LDAP 389 連接埠，也不提供 StartTLS。
- **離線副本** (預設關閉，管理員可以開啟)：Thunderbird 的「立刻下載」(通訊錄「內容」的「離線模式」分頁) 會下載使用者看得到的
  整份通訊錄，離線時可以瀏覽。每個帳號與每個網段每天有次數限制，兩次之間有最短間隔，每次下載都會記錄。搜尋的限制不變。
- **LDAP 通訊錄連接密碼** (Classic 與 Modern 網頁版的 zimlet)：
  - 每位使用者最多建立 3 組，每台裝置一組 (例如「公司筆電 Outlook」)，也可以隨時撤銷；
  - 由伺服器產生 24 字元的高強度密碼 (只顯示一次，附複製按鈕)，或在管理員允許時自設密碼：至少 12 個字元、3 類字元、
    不含帳號名稱與姓名、不是常見密碼、不能和信箱密碼相同 (使用 Zimbra 密碼的帳號會實際比對)；
  - 建立密碼前要再輸入一次 Zimbra 密碼；輸錯 5 次後，建立密碼的功能鎖住 15 分鐘 (信箱本身不受影響)；
  - 密碼預設有效 365 天 (0 表示不限)；
  - **設定方式**分頁：Outlook 與 Thunderbird 的設定值與步驟，內容依管理員的設定帶入；
  - **使用記錄**分頁：最近 30 天的登入與通訊錄下載，包含時間、IP 位址與結果。
- **寄給使用者本人的通知信** (可以關閉)：建立了新密碼、某組密碼第一次從新的 IP 位址使用、一小時內大量登入失敗、
  密碼將在 14 天內到期。
- **管理主控台頁面** (首頁 > 設定 > jt-zbr-dir，只限全域管理員)，分頁：
  - **總覽**：數字卡片、狀態燈號 (閘道、推送、AD 匯入、記錄取回、憑證)、未解除的告警，以及被安全閥保留的推送的確認；
  - **圖表**：登入、失敗原因、搜尋次數、被拒的搜尋、通訊錄下載、封鎖的 IP 位址、回應時間、通訊錄人數、推送與匯入結果、密碼數量；
    可選 24 小時到 13 個月，有表格檢視與 CSV；
  - **設定**：與閘道的連線、顯示給使用者的值、發布的網域與欄位 (附「會發布哪些資料」的預覽)、排除、限制、安全、
    密碼規則、安全閥、通知信與告警收件人；
  - **使用者與密碼**：搜尋使用者，查看並撤銷他的密碼 (全部撤銷要輸入確認文字)；
  - **瀏覽通訊錄**：以管理員身分瀏覽已發布的通訊錄 (項目與組織樹)，確認使用者看到的內容；
  - **AD 匯出工具**：登記碼、已登記的工具、最後匯入時間、撤銷、放行被保留的匯入；
  - **記錄與健康狀態**：可篩選的閘道與 Zimbra 端事件、閘道版本、連線數、磁碟、記憶體、被封鎖的位址 (可解除)，以及
    **LDAPS 憑證**：使用中的憑證 (Zimbra 的或閘道自己的，名稱、簽發者、到期日、是否受信任)、Zimbra 的憑證與「立即檢查並
    推送」，或閘道產生的憑證簽署要求與上傳簽好的憑證。
- **LDAPS 憑證沿用 Zimbra 的憑證** (0.1.2)：閘道可以使用 Zimbra 本身的 SSL 憑證 (用 `zmcertmgr` 部署的商用憑證)，Zimbra
  更新或更換憑證後自動跟著換上，只要管理一張憑證。閘道在 Zimbra 主機上 (B 模式) 時預設如此；閘道在另一台主機 (A 模式) 時
  預設並建議使用閘道專用的憑證 (見[資安](#ldaps-憑證與-zimbra-的私鑰))。
- **通訊錄來源**：要發布的網域裡的 Zimbra 帳號 (GAL)；也可以加上 **Active Directory**，由內部網路裡的匯出工具推送 OU 樹與人員：
  - **Windows Server AD**：PowerShell 版匯出工具，以群組受管理服務帳戶 (gMSA) 執行，不存放任何密碼；
  - **Samba AD DC** 與 **Univention Corporate Server (UCS)**：Linux 版匯出工具 (也可以用在 Windows Server AD)。
  - 兩種來源並用時，同一個地址以 AD 的資料為準，GAL 補上其他項目 (例如郵寄群組)。
- **中日韓姓名的順序** (0.8.0，預設開啟，可以關閉)：姓與名都是中文、日文或韓文時，郵件軟體看到的名稱是「姓 + 名」，
  不加空格 (例如 UCS 的「大王 鄭」顯示為「鄭大王」)。顯示名稱另有其他內容 (例如部門或英文名) 時保留原樣；西式姓名不變。
  Zimbra 帳號與 AD、Samba AD、UCS 匯出的人員都適用。
- **組織樹**：不分層 (一份清單)、依帳號欄位組成「公司 > 部門」，或使用 Active Directory 的 OU。Outlook 與 Thunderbird
  不會畫出樹狀結構；路徑會出現在項目的 DN，搜尋也可以限定在某個 OU。
- **多個網域**：使用者預設只查得到自己網域的人；以「可見群組」讓指定的網域互相查得到。
- **記錄寫進 Zimbra**：閘道的登入事件寫入 `audit.log`，格式和 Zimbra 其他登入記錄相同 (`protocol=jt-zbr-dir`)，
  既有的記錄分析工具與規則可以直接使用。
- 閘道有兩種部署方式：裝在另一台主機，例如放在 DMZ (**A 模式**，建議)，或和 Zimbra 裝在同一台 (**B 模式**)。
- 三種語言：English、繁體中文 (台灣)、日本語。

## 畫面

> 截圖取自使用虛構資料的測試環境。

### Classic 網頁版

**LDAP 通訊錄連接密碼：每台裝置一組，顯示到期日與最後使用時間**

![LDAP 通訊錄連接密碼：每台裝置一組，顯示到期日與最後使用時間](docs/screenshots/passwords-zh_TW.png)

**建立密碼：再輸入一次 Zimbra 密碼；系統產生的密碼只顯示一次**

![建立密碼：再輸入一次 Zimbra 密碼；系統產生的密碼只顯示一次](docs/screenshots/create-zh_TW.png)

**設定方式分頁：Outlook 與 Thunderbird 的設定值與步驟**

![設定方式分頁：Outlook 與 Thunderbird 的設定值與步驟](docs/screenshots/setup-zh_TW.png)

**使用記錄：最近 30 天的登入**

![使用記錄：最近 30 天的登入](docs/screenshots/usage-zh_TW.png)

### Modern 網頁版

**「整合」底下的 LDAP 通訊錄連接密碼頁面**

![「整合」底下的 LDAP 通訊錄連接密碼頁面](docs/screenshots/modern-zh_TW.png)

### 管理主控台

**總覽：數字卡片、狀態燈號與未解除的告警**

![總覽：數字卡片、狀態燈號與未解除的告警](docs/screenshots/admin-overview-zh_TW.png)

**圖表：登入、搜尋與被拒的搜尋**

![圖表：登入、搜尋與被拒的搜尋](docs/screenshots/admin-charts-zh_TW.png)

**設定：發布的欄位，附「會發布哪些資料」的預覽**

![設定：發布的欄位，附「會發布哪些資料」的預覽](docs/screenshots/admin-fields-zh_TW.png)

**瀏覽通訊錄：已發布的項目與組織樹**

![瀏覽通訊錄：已發布的項目與組織樹](docs/screenshots/admin-browse-zh_TW.png)

**AD 匯出工具：登記碼與已登記的工具**

![AD 匯出工具：登記碼與已登記的工具](docs/screenshots/admin-adexport-zh_TW.png)

### 郵件軟體

郵件軟體是到閘道上搜尋公司通訊錄。管理員允許時 (預設關閉；每天有次數限制並會記錄)，Thunderbird 也可以下載整份清單供離線使用。

**Thunderbird：用姓氏搜尋公司通訊錄，詳細資料顯示職稱、部門、公司、電話與電子郵件**

![Thunderbird：用姓氏搜尋公司通訊錄，詳細資料顯示職稱、部門、公司、電話與電子郵件](docs/screenshots/tb-search-zh_TW.png)

**Thunderbird：用名字搜尋；同名的人可以從職稱與部門分辨**

![Thunderbird：用名字搜尋；同名的人可以從職稱與部門分辨](docs/screenshots/tb-search-name-zh_TW.png)

**Thunderbird：LDAP 通訊錄設定 (主機名稱、埠並打開 SSL、Base DN、Bind DN)**

![Thunderbird：LDAP 通訊錄設定 (主機名稱、埠並打開 SSL、Base DN、Bind DN)](docs/screenshots/tb-setup-zh_TW.png)

**Thunderbird：寫信時從公司通訊錄帶出地址**

![Thunderbird：寫信時從公司通訊錄帶出地址](docs/screenshots/thunderbird-zh_TW.png)

## 運作方式

```
 內部網路                                               DMZ (A 模式) 或 Zimbra 主機 (B 模式)          網際網路
 ┌──────────────────────────────┐   只推送 (HTTPS、     ┌──────────────────────┐   LDAPS 50636   ┌─────────────┐
 │ Zimbra 信箱伺服器            │   雙向憑證、簽章)     │ jt-zbr-dir-gw        │ <────────────── │ Outlook     │
 │  擴充元件  ──────────────────┼─────────────────────> │  唯讀 LDAPS          │   搜尋、下載    │ Thunderbird │
 │  zimlet、管理主控台頁面      │ <── 事件 (回應) ───── │  沒有管理介面        │                 └─────────────┘
 └──────────────▲───────────────┘                       └──────────────────────┘
                │ 簽章的匯入 (HTTPS)
 ┌──────────────┴───────────────┐
 │ AD 匯出工具 (選用)           │ <── 唯讀讀取 Windows Server AD、Samba AD 或 UCS
 └──────────────────────────────┘
```

1. **Zimbra 擴充元件**讀取要發布的網域裡的帳號 (有使用時再加上匯入的 AD 資料)，只保留管理員勾選的欄位，去除控制字元與
   看不見的字元，再把整份快照推送給閘道。有變動時一分鐘內推送；預設每 15 分鐘做一次完整比對。
2. 使用者建立 LDAP 通訊錄連接密碼時，推送給閘道的只有雜湊 (系統產生的密碼用加鹽的 SHA-256，自設密碼用 Argon2id)。
   撤銷密碼，或帳號被關閉、鎖定、不再發布時，這組密碼立即失效，已連線的連線也會中斷。在 GAL 隱藏的帳號仍可登入 (任何搜尋都找不到)，
   除非管理員關閉這個功能。
3. **閘道**檢查每一次推送 (簽章、序號、時間、格式、大小)，全部通過才換上新資料。閘道回應郵件軟體的 LDAPS 登入與搜尋。
4. 擴充元件每分鐘經由同一條通道，向閘道取回事件與統計，寫入 Zimbra 的記錄。連線一律由 Zimbra 連到閘道，不會反向。
5. 選用的 **AD 匯出工具**在內部網路每 30 分鐘執行一次，唯讀讀取指定的 OU，把簽章過的完整快照送給 Zimbra 擴充元件。
   匯出工具不會連到閘道。

有多台信箱伺服器時，其中一台是**推送伺服器**：金鑰、密碼與設定都放在這台，也由它和閘道通訊；其他信箱伺服器把 zimlet 的
請求轉送給它。

## 需求

- **Zimbra 10.1**。已測試：Zimbra Open Source Edition (OSE) 10.1.21 (Ubuntu 22.04)；Zimbra Network Edition (NE) 10.1.23
  (Ubuntu 22.04，Modern UI 5.0.0)，含 Classic 與 Modern zimlet。Modern 網頁版的 zimlet 只用於 NE (安裝程式只在有 Modern
  網頁版的伺服器上安裝它)，宣告相容 Modern UI 4.0.0 以上 (4.x 與 5.x)。10.1.23 請見下方「疑難排解」。
- **閘道主機** (A 模式)：Linux x86_64，需要 systemd、bash 與 python3 (安裝程式使用)。閘道是單一靜態執行檔，沒有其他相依套件。
  記憶體：通訊錄最多 10 萬筆；服務的記憶體上限是 2 GB，大型通訊錄請準備至少 3 GB 記憶體與 2 顆 CPU。B 模式使用 Zimbra 主機
  (已在 Ubuntu 22.04 測試)。
- **LDAPS 主機名稱的憑證**，要被使用者的電腦信任 (公開 CA 或公司內部 CA)：名稱涵蓋 LDAPS 主機名稱的 Zimbra 商用憑證
  (B 模式的預設)，或是簽給閘道自己金鑰的憑證 (閘道自己產生金鑰與憑證簽署要求，簽好的憑證在管理主控台上傳)。
- **郵件軟體**：支援 LDAP over SSL 與簡單登入 (simple bind) 的軟體。已測試 Thunderbird 153 ESR (Linux, macOS)。zimlet 的「設定方式」
  分頁有步驟、尚未實測：Outlook (Windows 傳統版桌面應用程式，使用相同的標準 LDAPS 簡單登入)、Apple Mail (macOS 的「聯絡人」)、
  GNOME Evolution、KDE KMail 與 KAddressBook。不支援：Becky! Internet Mail (它的 LDAP 通訊錄沒有 SSL 選項)、Mailspring (不支援
  LDAP 通訊錄)、新版 Outlook (Windows) 與 Outlook for Mac。
- **AD 匯出工具** (選用)：Windows Server 2016 到 2025，Windows PowerShell 5.1 (已在 Windows Server 2016 測試)；或是在有
  systemd 的 Linux 主機上執行 Linux 版 (已在 Samba 4 AD DC 與 UCS 5.2 測試)。

網路連線：

| 來源 | 目的 | 連接埠 | 用途 |
|---|---|---|---|
| 郵件軟體 (網際網路) | 閘道 | 50636/tcp (LDAPS，可以修改) | 搜尋通訊錄 |
| Zimbra 推送伺服器 | 閘道 (A 模式) | 8636/tcp (可以修改) | 推送與取回事件；B 模式只在 127.0.0.1 |
| 其他信箱伺服器 | 推送伺服器 | 7071/tcp | 轉送 zimlet 的請求 (只在有多台信箱伺服器時) |
| AD 匯出工具 | Zimbra 推送伺服器 | mailboxd 的 HTTPS，例如 8443/tcp | 簽章的匯入，直接連線 (不經過代理) |
| Linux 版 AD 匯出工具 | 網域控制站 | 636/tcp (LDAPS) | 讀取目錄 |
| Windows 版 AD 匯出工具 | 網域控制站 | 389/tcp (Kerberos，簽署加密) | 讀取目錄 |

閘道不需要任何連到內部網路的連線；對外只需要 DNS 與 NTP。

## 安裝

每個發行版本只有一支安裝程式，所有元件都用它。它會下載同一版本的安裝包、核對 SHA-256，再以你指定的選項執行安裝包裡的
安裝程式。請以 **root** 執行。

```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-dir-v0.8.1/jt-zbr-dir-install.sh
```

### 1. Zimbra 端 (每一台信箱伺服器)

```
bash jt-zbr-dir-install.sh --cos default        # 擴充元件、金鑰、zimlet；對 COS「default」開放 zimlet
```

- 安裝伺服器擴充元件、建立推送用的金鑰 (在 `/opt/zimbra/conf/jt-zbr-dir/keys/`)，部署 Classic zimlet `jt_zbr_dir`、
  Modern zimlet `jt_zbr_dir_modern` (只在有 Modern 網頁版的伺服器) 與管理主控台頁面 `jt_zbr_dir_admin`，並重新啟動 mailboxd
  (會先詢問；`--yes` 不詢問，`--no-restart` 由你稍後自行重新啟動)。重新啟動 mailboxd 時，網頁信箱、IMAP 與 ActiveSync
  會中斷一到兩分鐘。
- `--cos <名稱>` (可以重複) 或 `--all-cos`：哪些 COS 可以使用 zimlet。沒有指定時，第一次安裝不對任何 COS 開放；升級時維持
  原本的 COS。`--no-modern`：只裝 Classic 網頁版。
- **多台信箱伺服器**：每一台都要安裝。推送伺服器以外的每一台，再執行
  `bash jt-zbr-dir-install.sh --set-push-server <推送伺服器名稱>`。

### 2. 閘道

**A 模式，另一台主機 (建議)**，在閘道主機上執行：

```
bash jt-zbr-dir-install.sh --gateway --cn ldap.example.com --push-listen 198.51.100.10:8636 --push-allow 198.51.100.20
```

- `--cn`：郵件軟體使用的主機名稱 (LDAPS 憑證依這個名稱建立)。
- `--push-listen`：推送通道監聽的內部位址與連接埠 (單一位址，不能是所有位址)。
- `--push-allow`：Zimbra 推送伺服器的 IP 位址；只有它能連到推送連接埠。
- `--ldaps-port`：不使用預設的 50636 時指定其他連接埠 (0.1.1 起；之前是 636)。升級時沿用現有閘道設定
  (`/etc/jt-zbr-dir-gw/gw.json`) 與設定裡的連接埠。

接著配對兩端：在 Zimbra 推送伺服器上執行 `bash jt-zbr-dir-install.sh --pairing-info`，把它印出的指令拿到閘道主機上執行。
再到管理主控台 (設定 > 與閘道的連線)，填入閘道位址 (例如 `https://198.51.100.10:8636`) 與閘道安裝程式印出的指紋 (pin)。

**B 模式，和 Zimbra 同一台**：

```
bash jt-zbr-dir-install.sh --gateway --local --cn mail.example.com
bash jt-zbr-dir-install.sh --pair-local
```

推送通道只監聽 127.0.0.1。預設的 LDAPS 連接埠 50636 不會和 Zimbra 本身的 LDAP 伺服器 (slapd) 衝突，有些主機的 slapd 監聽 636，
例如測試過的 Network Edition 10.1.23 主機；`--pair-local` 也會把閘道的連接埠寫進設定，使用者在 zimlet 裡看得到。B 模式下閘道一旦被攻破，
攻擊者就在 Zimbra 主機上；安裝程式會提示這一點，建議使用 A 模式。

閘道以 systemd 服務 `jt-zbr-dir-gw` 執行，使用專用帳號 `jtzbrdir` (不是 `zimbra`)，開機自動啟動，異常時自動重新啟動。
安裝程式會列出建議的防火牆規則，但不會修改防火牆。

### 3. LDAPS 憑證

閘道一開始使用暫用的自簽憑證。之後選擇其中一種：

- **Zimbra 的憑證** (設定 > 顯示給使用者 > LDAPS 憑證；B 模式的預設)：Zimbra 用 `zmcertmgr deploycrt comm` 部署了商用憑證
  時，擴充元件會在一分鐘內把它連同私鑰送到閘道，每次更新憑證後也會再送一次。LDAPS 主機名稱要是這張憑證涵蓋的名稱 (例如
  `mail.example.com`，或萬用字元憑證底下的名稱)。Zimbra 只有自簽憑證時，閘道沿用自己的憑證，健康狀態分頁會說明。
- **閘道自己的憑證**：管理主控台的 LDAPS 憑證區 (健康狀態分頁) 會顯示閘道產生的憑證簽署要求 (CSR)；交給你的 CA 簽署後，
  把簽好的憑證 (含中繼憑證) 貼上即可。私鑰不會離開閘道。閘道在另一台主機 (A 模式) 時建議用這種方式：請不要把其他伺服器的
  萬用憑證複製到那裡。

### 4. 設定與開放給使用者

1. 管理主控台 > 首頁 > 設定 > jt-zbr-dir > **設定**：顯示給使用者的值 (LDAPS 主機名稱、連接埠、Base DN)；在**發布的資料**
   勾選要發布的網域 (預設都不發布) 與發布的欄位 (手機預設不發布)。預覽會列出將發布的資料。
2. 開放 zimlet 給使用者：上面的 `--cos`，或針對單一帳號：
   `su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_dir"` (Modern 網頁版再加上
   `+jt_zbr_dir_modern`)。
3. 使用者要能建立 LDAP 通訊錄連接密碼，需要**同時**符合：他的 COS 或帳號已開放這個 zimlet，而且他的網域已發布。使用者必須
   自己登入網頁版：從管理主控台以「檢視郵件」開啟的信箱不能建立 LDAP 通訊錄連接密碼 (刻意的設計)。
4. 使用者重新載入網頁版後，就能找到 zimlet：
   - Classic：左側 Zimlet 面板裡的 **LDAP 通訊錄連接密碼**；
   - Modern：**整合 > LDAP 通訊錄連接密碼**。

在 Outlook 與 Thunderbird 裡，使用者以**電子郵件地址**與 **LDAP 通訊錄連接密碼**登入 (zimlet 的「設定方式」分頁列出所有設定值)。

### 5. AD 匯出工具 (選用)

見下方「Active Directory、Samba AD 與 UCS」一節。

## 升級

依序升級：先升級閘道，再升級 Zimbra 端，最後升級 AD 匯出工具 (閘道接受目前與前一個版本的通訊協定)。以相同的模式執行新版本的
安裝程式：

```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-dir-v<新版本>/jt-zbr-dir-install.sh
bash jt-zbr-dir-install.sh --gateway --cn ldap.example.com --push-listen 198.51.100.10:8636 --push-allow 198.51.100.20   # 閘道主機 (A 模式)
bash jt-zbr-dir-install.sh --gateway --local --cn mail.example.com   # 和 Zimbra 同一台的閘道 (B 模式)
bash jt-zbr-dir-install.sh                     # 每一台信箱伺服器：維持原本的 COS
bash jt-zbr-dir-install.sh --adexport          # Linux 版 AD 匯出工具
```

- 閘道保留設定 (`/etc/jt-zbr-dir-gw/gw.json`)、金鑰、配對與資料。新的程式要先接受既有的設定，才會停止執行中的閘道；不接受時
  什麼都不變更。
- Zimbra 端的金鑰、密碼、設定與記錄保留在 `/opt/zimbra/conf/jt-zbr-dir/`。只有擴充元件有變更時才重新啟動 mailboxd。升級後
  使用者要重新載入網頁版。
- LDAP 通訊錄連接密碼繼續有效，使用者不需要修改 Outlook 或 Thunderbird 的設定。
- **升級到 0.1.1 會開啟「下載整份通訊錄」** (0.8.0 會再關閉，見下面；「允許郵件軟體下載整份通訊錄」預設開啟，升級的系統也一樣)：登入的 Thunderbird
  可以下載使用者看得到的所有人，每個帳號每天最多 4 次、每個 /24 或 /48 網段每天最多 100 次，兩次之間至少 5 分鐘。只想提供
  搜尋時，在管理主控台 > jt-zbr-dir > 設定 >「下載整份通訊錄」取消勾選 (升級前或升級後立即)。閘道早於 0.1.1 時仍然拒絕下載，
  總覽會顯示警告，直到閘道升級為止。
- **閘道在 Zimbra 主機上 (B 模式) 時，升級到 0.1.2 會讓 LDAPS 連接埠改用 Zimbra 本身的憑證** (Zimbra 有商用憑證時)：
  這個設定是新的，B 模式的預設是 Zimbra 的憑證。郵件程式之後看到的是 Zimbra 的憑證，不是閘道的憑證；電腦信任的憑證不需要
  安全例外，但使用者填的 LDAPS 主機名稱必須是憑證上的名稱之一。想保留閘道自己的憑證時，在設定 > 顯示給使用者 > LDAPS 憑證
  選「閘道自己的憑證」。閘道在另一台主機 (A 模式) 時沿用閘道自己的憑證。閘道也要升級：早於 0.1.2 的閘道無法使用 Zimbra 的
  憑證 (總覽會顯示警告)。
- **從 0.1.x 升級到 0.8.0 會關閉「下載整份通訊錄」。** 現在預設關閉；升級時會關閉一次 (以「upgrade」的設定變更記錄)，
  之後 Thunderbird 的「立刻下載」會失敗。要再允許時，在設定 >「下載整份通訊錄」勾選「允許郵件軟體下載整份通訊錄」，之後會
  保留這個選擇。搜尋不受影響。
- **從 0.1.x 升級到 0.8.0 後，中日韓姓名改以「姓 + 名」發布**：姓與名都是中日韓文字時，`cn` 與 `displayName` 改為姓 + 名，
  不加空格 (例如「大王 鄭」變成「鄭大王」；顯示名稱另有其他內容時保留原樣)。想維持原來的名稱，在設定 > 發布的資料取消勾選
  「中日韓姓名以『姓 + 名』顯示」。使用者的密碼與郵件軟體設定都不需要變更。
- Windows 版 AD 匯出工具：比照第一次安裝，核對並簽章新版腳本，再取代舊的腳本。

## 移除

**閘道** (在閘道主機上)：刪除程式、資料、金鑰、服務與專用帳號：

```
bash jt-zbr-dir-install.sh --uninstall-gateway
```

LDAPS 連接埠的 DNS 記錄與防火牆規則請自行移除。

**Zimbra 端** (每一台信箱伺服器；這一版的安裝程式沒有提供這個選項)：

```
su - zimbra -c "zmzimletctl undeploy jt_zbr_dir"
su - zimbra -c "zmzimletctl undeploy jt_zbr_dir_modern"     # 只在有部署的伺服器
su - zimbra -c "zmzimletctl undeploy jt_zbr_dir_admin"
rm -rf /opt/zimbra/lib/ext/jt-zbr-dir
su - zimbra -c "zmmailboxdctl restart"
```

`/opt/zimbra/conf/jt-zbr-dir/` (金鑰、LDAP 通訊錄連接密碼的雜湊、設定、記錄) 會保留；確定不再安裝時再刪除。

**Linux 版 AD 匯出工具**：

```
systemctl disable --now jt-zbr-dir-adexport.timer
rm -f /etc/systemd/system/jt-zbr-dir-adexport.service /etc/systemd/system/jt-zbr-dir-adexport.timer
systemctl daemon-reload
rm -rf /opt/jt-zbr-dir-adexport /etc/jt-zbr-dir-adexport /var/lib/jt-zbr-dir-adexport
userdel jtzbrdirad
```

**Windows 版 AD 匯出工具**：刪除排程工作 `jt-zbr-dir-adexport` 與 `C:\ProgramData\jt-zbr-dir-adexport`。
並在管理主控台的「AD 匯出工具」撤銷這個匯出工具。

## 設定

所有設定都在管理主控台頁面完成；閘道沒有自己的設定畫面，設定隨推送送到閘道。設定存在推送伺服器的
`/opt/zimbra/conf/jt-zbr-dir/config.json`，在頁面上與伺服器端各檢查一次。主要的預設值：

| 設定 | 預設值 |
|---|---|
| 發布的網域 | 無 |
| 發布的欄位 | 顯示名稱、姓、名、email (必選)；電話、職稱、部門、公司、辦公室可以勾選；手機預設不發布 |
| 郵寄群組 | 可以發布成項目 (只有名稱與地址，沒有成員清單) |
| 中日韓姓名以「姓 + 名」顯示 | 開啟：姓與名都是中日韓文字時，名稱為姓 + 名，不加空格 (例如「大王 鄭」顯示為「鄭大王」)；顯示名稱另有其他內容時保留原樣 |
| 可見範圍 | 每個網域只看得到自己；以可見群組連結網域 |
| 每次搜尋的筆數上限 | 50 (1 到 500) |
| 每天回傳的筆數 | 每個帳號 500 筆，每個 IP 位址 1,000 筆 |
| 最少搜尋字數 | 英數字 2 個，或中日韓文字 1 個 |
| 允許郵件軟體下載整份通訊錄 | 關閉 (0.8.0；從 0.1.x 升級時會關閉一次)：只能搜尋，「立刻下載」會失敗。開啟：每個帳號每天最多 4 次、每個 /24 (IPv4) 或 /48 (IPv6) 網段每天最多 100 次，兩次之間至少 5 分鐘 (都可以調整) |
| 封鎖 IP 位址前允許的登入失敗次數 | 10 分鐘內 10 次；封鎖 30 分鐘，再犯時加倍，最長 24 小時 |
| 每位使用者的密碼數 | 3 |
| 在 GAL 中隱藏的帳號也可以建立密碼並登入 | 開啟：只能登入，任何搜尋 (包括本人) 都查不到他們；登入時要使用完整的電子郵件地址。關閉：他們的密碼在下一次推送後失效 |
| 密碼效期 | 365 天 (0 表示不限) |
| 自設密碼的最短長度 | 12 個字元 |
| 安全閥 | 通訊錄減少超過 20 %，或增加超過 20 筆或 5 % (取較大者) 時，保留這次推送 |
| 推送變動 | 一分鐘內；每 15 分鐘完整比對一次 |
| LDAPS 憑證 | 閘道在 Zimbra 主機上 (B 模式) 時用 Zimbra 的憑證，其他情況 (A 模式) 用閘道自己的憑證；Zimbra 有部署商用憑證時才會使用它 |

使用者在 Outlook 裡填的值 (zimlet 的「設定方式」分頁)：

| Outlook、Thunderbird | 值 |
|---|---|
| 伺服器 | LDAPS 主機名稱，例如 `ldap.example.com` |
| 連接埠 | 50636 (或以 `--ldaps-port` 指定的連接埠)，使用 SSL |
| Base DN (搜尋基準) | 設定裡的 Base DN，例如 `ou=people,dc=directory` |
| 使用者名稱 (Bind DN) | 使用者的電子郵件地址 |
| 密碼 | LDAP 通訊錄連接密碼 |

## Active Directory、Samba AD 與 UCS

匯出工具唯讀讀取指定根 OU 底下的 OU 樹與人員，略過停用、過期、沒有電子郵件地址與排除 OU 裡的帳號，以自己的金鑰簽章完整快照，
每 30 分鐘送到 Zimbra 推送伺服器。它只讀允許清單裡的欄位 (姓名、email、電話、手機、職稱、部門、公司、辦公室)，不讀任何
密碼或金鑰類的屬性。

| 目錄服務 | 匯出工具 | `directory` | 已測試 |
|---|---|---|---|
| Windows Server AD | Windows 版 (PowerShell)，或 Linux 版 | `ad` | Windows 版：Windows Server 2016 |
| Samba AD DC | Linux 版 | `ad` | Samba 4 AD DC |
| Univention Corporate Server | Linux 版 | `ucs` (UCS 的 OpenLDAP)；安裝了 Samba AD 元件時也可以用 `ad` | UCS 5.2-8 |

**開始之前** (管理主控台)：在「設定 > 發布的資料」把通訊錄來源設為 Active Directory 或兩者，並把匯出工具的 IP 位址加入
**匯出工具的位址** (空白表示匯入端點關閉)。在 **AD 匯出工具**分頁產生登記碼：15 分鐘內有效、只能用一次、只顯示一次。

### Windows Server AD (PowerShell)

- 由排程工作以**群組受管理服務帳戶 (gMSA)** 執行；用排程工作本身的 Kerberos 身分讀 AD (簽署加密)，不存放任何密碼，也不需要
  連 DC 的 LDAPS。
- 簽章金鑰 (ECDSA P-256) 建立在 gMSA 的金鑰存放區，標成不可匯出。
- 需要 Windows PowerShell 5.1 (`powershell.exe`；不支援 PowerShell 7)；不需要 RSAT 或 ActiveDirectory 模組。

步驟 (每個指令的詳細說明：[adexport/windows/README_zh-TW.md](adexport/windows/README_zh-TW.md))：

1. 在網域控制站建立 gMSA (`New-ADServiceAccount`，第一次需要 KDS 根金鑰)。
2. 在匯出主機上：以 `SHA256SUMS` 核對腳本，再用公司內部 CA 的程式碼簽章憑證**自行簽章** (排程工作以
   `-ExecutionPolicy AllSigned` 執行；發布的腳本目前還沒有發行者簽章)。
3. 建立 `C:\ProgramData\jt-zbr-dir-adexport`，只讓 SYSTEM 與 Administrators 能寫入，把腳本與 `adexport.json` 複製進去；gMSA
   只能讀取，只有 `data` 子目錄可以寫入；再登記事件來源：

   ```json
   {
     "name": "dc1-adexport",
     "dc": "",
     "base_ous": ["OU=Staff,DC=example,DC=com"],
     "exclude_ous": ["OU=Disabled,OU=Staff,DC=example,DC=com"],
     "zimbra_url": "https://mail.example.com:8443",
     "zimbra_pin": "",
     "data_dir": "C:\\ProgramData\\jt-zbr-dir-adexport\\data"
   }
   ```

   `zimbra_pin`：Zimbra 使用自簽或內部 CA 憑證時，填 Zimbra 憑證的 SHA-256 指紋。
4. 建立排程工作 (每 30 分鐘)，以 gMSA 執行
   `powershell.exe -NoProfile -NonInteractive -ExecutionPolicy AllSigned -File C:\ProgramData\jt-zbr-dir-adexport\jt-zbr-dir-adexport.ps1`。
5. 以 gMSA 身分登記一次 (例如暫時在排程工作的參數加上 `-Enroll <登記碼>` 執行一次)。匯出工具被撤銷後，以
   `-Enroll <登記碼> -NewKey` 重新登記。
6. 結果寫在 Windows 事件檢視器 (應用程式，來源 `jt-zbr-dir-adexport`)：1000、1001 開始與結束，1002 權限不安全，1100 讀取 AD
   失敗，1200 已送出並被接受，1201 被 Zimbra 拒絕，1300、1301 登記結果，1900 其他錯誤。

### 以 Linux 版匯出工具讀取 Samba AD、UCS (以及 Windows Server AD)

詳細說明：[adexport/linux/README_zh-TW.md](adexport/linux/README_zh-TW.md)。

1. 在內部網路的 Linux 主機上安裝：

   ```
   bash jt-zbr-dir-install.sh --adexport
   ```

   安裝程式會建立專用帳號 `jtzbrdirad`、程式 `/opt/jt-zbr-dir-adexport`、設定範本 `/etc/jt-zbr-dir-adexport/adexport.json`
   與空白的密碼檔 `bind.pw` (權限 600)。
2. 在目錄服務建立唯讀帳號，把密碼寫進 `bind.pw`：
   - Windows Server AD：一般的網域使用者；DC 需要有 LDAPS 憑證。
   - Samba AD DC：`samba-tool user create svc-jtzbrdir --random-password`，再設定一組密碼。Samba 預設提供 LDAPS (636)，
     自動產生的憑證是自簽的：填 `ldap_ca_file` (它的 `ca.pem`) 或 `ldap_pin`。
   - UCS：建立一個專用的一般使用者 (例如放在 `cn=users`)。沒有安裝 Samba AD 元件時，UCS 的 OpenLDAP 在 636 與 7636；
     安裝了 Samba AD 元件時，636 是 Samba AD，UCS 的 OpenLDAP 在 7636。`ldap_ca_file` 使用 UCS 的 CA 憑證
     (`/etc/univention/ssl/ucsCA/CAcert.pem`)。UCS 的對應：`mailPrimaryAddress` (沒有時用 `mail`)、`departmentNumber`、
     `o`、`roomNumber`、`entryUUID`；停用或過期的帳號 (`sambaAcctFlags`、`krb5KDCFlags`、`shadowExpire`) 不會送出，
     讀不到 `sambaAcctFlags` 時整次匯出停止。
3. 編輯 `adexport.json`：

   ```json
   {
     "name": "ucs-adexport",
     "directory": "ucs",
     "ldap_url": "ldaps://ucs-primary.example.com:636",
     "ldap_ca_file": "/etc/jt-zbr-dir-adexport/ucs-ca.pem",
     "ldap_pin": "",
     "bind_dn": "uid=jtdir-bind,cn=users,dc=example,dc=com",
     "password_file": "/etc/jt-zbr-dir-adexport/bind.pw",
     "base_ous": ["ou=Staff,dc=example,dc=com", "cn=users,dc=example,dc=com"],
     "exclude_ous": ["ou=Former,ou=Staff,dc=example,dc=com"],
     "zimbra_url": "https://mail.example.com:8443",
     "zimbra_ca_file": "",
     "zimbra_pin": "",
     "data_dir": "/var/lib/jt-zbr-dir-adexport"
   }
   ```

   Windows Server AD 或 Samba AD 使用 `"directory": "ad"`，登入名稱例如 `svc-jtzbrdir@example.com`。`base_ous` 的根節點
   可以是 OU，也可以是容器 (`CN=Users`、`cn=users`)，它就是樹的最上層。
4. 檢查、登記、啟動排程：

   ```
   runuser -u jtzbrdirad -- /opt/jt-zbr-dir-adexport/bin/jt-zbr-dir-adexport check -c /etc/jt-zbr-dir-adexport/adexport.json
   runuser -u jtzbrdirad -- /opt/jt-zbr-dir-adexport/bin/jt-zbr-dir-adexport enroll -c /etc/jt-zbr-dir-adexport/adexport.json
   systemctl enable --now jt-zbr-dir-adexport.timer
   ```

   `check` 只讀目錄、不送出，顯示人數與略過的原因。`enroll` 從終端機讀取登記碼。匯出工具被撤銷後，以 `enroll --new-key`
   重新登記。記錄：`journalctl -u jt-zbr-dir-adexport`。

第一次匯入或人數大幅變動時，安全閥會保留這次匯入，等管理員在「總覽」分頁確認。這是正常的保護。

## 資安

以下是客戶最常詢問的保護措施。數字是預設值，大多可以在管理主控台調整 (設定 > 安全、限制)。

### 防止猜密碼

- **不給攻擊者線索**：所有失敗的登入都在至少 1.5 秒後 (較慢的硬體會更久，和最耗時的真正檢查一樣久)、做完相同的工作量後回應同
  一個錯誤，看不出帳號是否存在，也看不出有幾組密碼。拒絕匿名登入、空白密碼的登入與 SASL。
- **封鎖 IP**：同一個位址 (IPv6 以 /64 計算) 在 10 分鐘內失敗 10 次就封鎖 30 分鐘；一天內再被封鎖時時間加倍，最長 24 小時。
  同一個 /24 (IPv4) 或 /48 (IPv6) 中至少 3 個位址合計失敗 50 次時，封鎖整個網段。管理員可以在「健康狀態」分頁解除封鎖。
- **不會鎖住使用者**：帳號不會被鎖住，攻擊者無法藉此讓使用者無法登入。一小時內第 3 次失敗起，該帳號的回應會變慢：0.5 秒起每
  次加倍，最長 5 秒。
- **和 Zimbra、AD 分開**：猜測的密碼只和閘道自己的雜湊比對，不會送到 Zimbra、Active Directory 或其他驗證伺服器，所以不會鎖住
  或洩漏這些密碼。
- **通知相關的人**：一小時內被猜錯 10 次以上時，寄一封彙整信給使用者 (6 小時內最多一封)，zimlet 的「使用記錄」分頁也會列出每
  次登入與失敗。每分鐘 60 次失敗，或同一個 /24 或 /48 每小時 50 次失敗時告警管理員；登入與失敗都寫入 `audit.log`。
- **密碼可能被盜用的跡象**：某組密碼第一次從新的 IP 位址使用時寄信通知使用者。同一組密碼在一小時內從超過 3 個網段 (IPv4 /24、
  IPv6 /64) 使用時發出嚴重告警；開啟「暫停在多處使用的密碼」時，這組密碼會暫停，直到使用者建立新的密碼。
- **緊急模式**：只有過去 30 天內曾成功登入的位址 (IPv6 以 /64 計算) 可以連線，其他連線在 TLS 開始前就被拒絕。
- **慢速連線**：連線後 60 秒內要登入，TLS 交握要在 5 秒內完成；每個位址 (IPv6 /64) 最多 3 條、每個 /24 或 /48 最多 10 條尚未
  登入的連線。

### 網際網路上的攻擊者能到哪裡

```
 網際網路                         DMZ 或 Zimbra 主機 (B 模式)                內部網路
 ┌────────────────────┐  LDAPS    ┌──────────────────────────────┐          ┌────────────────────────┐
 │ 攻擊者：           │ ────────> │ jt-zbr-dir-gw                │ ──✕──    │ Zimbra                 │
 │ 猜密碼、撞庫、     │ 只有閘道  │ 自己以雜湊檢查 LDAP 通訊錄   │ 沒有連線 │ Active Directory、     │
 │ 利用漏洞           │ 連接埠    │ 連接密碼；延遲回應、封鎖 IP；│ 沒有路徑 │ Samba AD、UCS          │
 └────────────────────┘           │ 沒有 Zimbra 或 AD 的密碼     │          └────────────────────────┘
                                  └──────────────────────────────┘
```

- 登入由閘道以推送來的雜湊自己檢查，不會轉送給 Zimbra、AD、Samba AD 或 UCS：在閘道上猜密碼，測不到真正的 Zimbra 或 AD
  密碼，也不會鎖住任何 Zimbra 或 AD 帳號。
- 閘道沒有 Zimbra 或 AD 的帳號密碼，也不會往內建立連線。閘道即使被完全攻破，外洩的也只有已發布的欄位與密碼雜湊 (系統產生的
  密碼用加鹽的 SHA-256，自設密碼用 Argon2id)。B 模式的閘道和 Zimbra 在同一台主機 (專用帳號，看不到 `/opt/zimbra`)，
  因此 A 模式的隔離較好。

### 資料流向

```
 目錄服務 (AD、Samba AD、UCS) ──唯讀──> 匯出工具 ──簽章的快照，HTTPS──> Zimbra 推送伺服器   [內部網路]
 Zimbra 推送伺服器 ──發布的項目、密碼雜湊、設定 (TLS 1.3、固定指紋、簽章)──> 閘道
 Zimbra 推送伺服器 ──選用：Zimbra 的 LDAPS 憑證與私鑰，有變更時才送 (同一條通道)──> 閘道
 Zimbra 推送伺服器 <──事件、統計、健康狀態 (Zimbra 每分鐘取回)── 閘道
 閘道 <──LDAPS 登入 (電子郵件地址 + LDAP 通訊錄連接密碼)、搜尋── 郵件軟體
 閘道 ──只有發布的欄位──> 郵件軟體
 不會流動：Zimbra、AD 的密碼不會送到閘道；閘道不會往內連線，也不會連到 AD、Samba AD、UCS。
```

### LDAPS 憑證與 Zimbra 的私鑰

選「Zimbra 的憑證」 (0.1.2) 時，Zimbra 憑證的私鑰會經由同一條固定指紋、有簽章的推送通道複製到閘道，存在閘道的資料目錄
(`zimbra.pem`，權限 0600，閘道自己的帳號)。取捨如下：

- **B 模式** (閘道在 Zimbra 主機上，這個設定的預設)：私鑰沒有離開這台主機。閘道仍然讀不到 `/opt/zimbra`，只拿到擴充元件
  送來的已部署憑證與私鑰。
- **A 模式** (閘道在另一台主機)：私鑰 (常是整個網域的萬用字元憑證) 也會存在閘道主機上。那台主機被攻破時私鑰就會外洩，在憑證
  撤銷之前，別人可以冒充這裡的郵件與網站伺服器。這種情況請替閘道使用專用的憑證 (預設)；遠端閘道選 Zimbra 的憑證時，管理
  主控台會顯示警告。

兩端使用前都會檢查：沒有加密的 RSA (2048 到 8192 位元) 或 ECDSA 私鑰、和憑證相符、目前有效且不是自簽的伺服器憑證、憑證鏈
順序正確、大小上限。被拒的憑證不會取代目前的憑證，並發出告警。憑證也必須包含給使用者的 LDAPS 主機名稱，否則不會使用
(告警)。私鑰不寫進任何記錄；擴充元件只在要送出時讀取私鑰，用完盡量把緩衝區清為 0 (Java 與 Go 函式庫內部的副本無法清除)；
閘道不產生 core dump。改回「閘道自己的憑證」時，閘道上的副本會刪除。閘道不需要重新啟動就換上憑證，已建立的連線沿用原來的
憑證。

- **怎樣算「在 Zimbra 主機上」**：預設值依設定裡的閘道位址判斷，`127.0.0.1` 或 `::1` 視為 B 模式。透過本機通道連到另一台
  主機的閘道 (例如轉送到 `127.0.0.1` 的 SSH 連接埠) 也會被當成本機；這種情況請自行選「閘道自己的憑證」。
- **重新配對閘道或停用閘道之前**，先改選「閘道自己的憑證」 (閘道會刪除 Zimbra 私鑰的副本)，或用 `--uninstall-gateway`
  移除閘道 (含資料與金鑰)。

### 細節

- **只推送**：由 Zimbra 端連到閘道；閘道不會連到 Zimbra、AD 或內部網路的任何主機，也沒有任何 Zimbra 或 AD 的帳號密碼。閘道
  被攻破時，攻擊者拿到的是已發布的欄位與密碼雜湊，而不是進入內部網路的途徑。推送通道使用 TLS 1.3，兩端都以固定指紋驗證憑證；
  每個請求都有 Ed25519 簽章、遞增序號與時間檢查；閘道只接受列出的推送來源位址。
- **分開的密碼**：LDAP 通訊錄連接密碼不是 Zimbra 或 AD 的密碼，和 Zimbra、AD 以及其他 LDAP 驗證伺服器完全獨立。閘道以自己的
  雜湊驗證，不會把登入轉送給這些伺服器，所以在閘道上猜密碼不會鎖住 Zimbra 或 AD 帳號，也不會洩漏它們的密碼。Zimbra 端只存雜湊，放在
  外掛自己的檔案 (不寫進 Zimbra LDAP)；閘道也只收到雜湊。系統產生的密碼只在瀏覽器出現一次，不寫入記錄。
- **只允許 LDAPS**：連線一開始就是 TLS 1.2 以上；沒有 389、沒有 StartTLS，也沒有任何設定能開啟未加密的 LDAP。未加密的連線在
  TLS 交握階段就失敗，不會讀到任何帳號或密碼。
- **登入規則**：拒絕匿名登入、空白密碼的登入與 SASL。不論名稱是否存在，所有失敗都在做完相同工作量後回應同一個錯誤
  (至少 1.5 秒)。登入失敗會暫時封鎖該 IP 位址 (IPv6 以 /64 計算，另有 /24 與 /48 的上限)，並延遲該帳號的回應，但不會鎖住
  帳號。緊急模式只接受過去 30 天內曾成功登入的位址。數字見上面的「防止猜密碼」。
- **防止整份抓取**：搜尋有最少字數，每次最多 50 筆；每個帳號與每個 IP 位址都有每日上限；不能翻到第一頁以後；拒絕 NOT、
  近似比對、擴充比對與過於複雜的條件。沒有發布的欄位也不能拿來當搜尋條件。「列出全部」的條件 (例如 `(objectClass=*)`、
  `(mail=*)`) 會被拒絕；只有在管理員允許下載時 (設定 >「下載整份通訊錄」，預設關閉) 改為下載整份通訊錄。
- **下載整份通訊錄**：登入的使用者的郵件軟體會取得這個人看得到的所有人 (網域範圍與發布的欄位和搜尋相同；只能登入的帳號不會
  包含在內)。預設每個帳號每天最多 4 次、每個 /24 或 /48 網段每天最多 100 次、兩次之間至少 5 分鐘；閘道同時只處理少數幾個下載，
  每個最多 10 分鐘。每次下載都會記錄 (`directory_downloaded`，被拒時 `directory_download_refused`)，帳號或網段用完當天的次數
  時發出警告。**風險**：LDAP 通訊錄連接密碼外洩時，取得密碼的人可以在這些次數內下載整份清單。只想提供搜尋時，關閉「允許
  郵件軟體下載整份通訊錄」；密碼在不認得的地方被使用時，撤銷該組密碼。
- **資料最少化**：只有管理員勾選的網域與欄位會離開 Zimbra。除非以可見群組連結，不同網域的使用者看不到彼此。不屬於發布網域的
  地址會被拒絕，相似的名稱會標示給管理員確認。在 GAL 中隱藏的帳號可以登入，但任何搜尋都查不到他們。
- **安全閥**：推送時刪除超過 20 % 的項目、新增超過 20 筆 (或 5 %，取較大者)，或有新增或改名的項目名稱和別人相似 (冒充，也包括
  混用拉丁與西里爾字母)，都會保留到管理員確認；刪除太多人的 AD 匯入也一樣。來源故障或遭到冒用時，通訊錄不會被清空或灌入大量
  假資料。
- **AD 匯出工具**：唯讀、只讀允許清單內的欄位；每份快照都以自己的金鑰簽章 (以一次性登記碼登記)；匯入端點只接受列出的
  IP 位址，並拒絕經過代理的請求。
- **閘道主機的強化**：專用帳號、預設連接埠 50636 不需要任何 capability (選擇 1024 以下的連接埠時才保留 `CAP_NET_BIND_SERVICE`)、`ProtectSystem=strict`、`NoNewPrivileges`、系統呼叫篩選、
  記憶體與 CPU 上限、看不到 `/opt/zimbra`；資料目錄權限 700，SQLite 檔案權限 600；沒有管理介面。
- **安裝程式**：核對安裝包的 SHA-256，拒絕 root 以外的帳號可寫入的安裝包目錄，並以 `zimbra` 帳號寫入 `/opt/zimbra/conf`。
- **管理員的操作** (設定、撤銷、確認、登記、憑證、緊急模式) 寫入 `audit.log` (`cmd=JtZbrDirAdmin`)，包含變更前後的值，但不含
  任何秘密。

每個版本發布前都經過獨立的資安審查，並在 Zimbra 伺服器上安裝驗證。發現問題請依 [SECURITY](../../SECURITY_zh-TW.md) 回報。

## 記錄

| 位置 | 內容 |
|---|---|
| `/opt/zimbra/log/audit.log` | 閘道登入：`cmd=Auth; account=...; protocol=jt-zbr-dir; device=...; ip=...;`，失敗時加上 `error=...` (郵件軟體收到的錯誤一律相同)；管理員操作 `cmd=JtZbrDirAdmin`；使用者操作 `cmd=JtZbrDir` |
| `/opt/zimbra/log/mailbox.log` | 每個事件、推送、匯入與告警各一行摘要 |
| 管理主控台 > 記錄與健康狀態 | 可篩選的閘道與 Zimbra 端事件 (例如「通訊錄下載」)；統計在「圖表」 |
| 閘道主機 | `journalctl -u jt-zbr-dir-gw` (每個事件一行 `key=value`) |
| Linux 版 AD 匯出工具 | `journalctl -u jt-zbr-dir-adexport` |
| Windows 版 AD 匯出工具 | 事件檢視器，應用程式記錄，來源 `jt-zbr-dir-adexport` |

事件大約一分鐘內寫入 Zimbra；Zimbra 連不到閘道時，閘道最多保留 7 天的事件。來自外部的值 (登入名稱、裝置名稱) 寫入記錄前
會去除控制字元並限制長度。

## 疑難排解

### Modern 網頁版：Zimbra 10.1.23 上所有 Modern zimlet 都無法啟動

Zimbra 10.1.23 把 Modern 網頁版升級為 Modern UI 5.0.0。Zimbra 自己的一些舊版 Modern zimlet (`zimbra-zimlet-nextcloud`、
`zm-x-zimlet-undosend`、`zimbra-zimlet-webex`、`zimbra-zimlet-eml-export`、`zimbra-zimlet-anyframe`) 在這一版無法啟動。
伺服器會把所有 Modern zimlet 合成一包載入，所以這時**所有** Modern zimlet 都不會啟動：jt-zbr-dir 的不會，Zimbra 自己的 5.x
zimlet 也不會。Classic 網頁版不受影響。

解決方式：在 Zimbra 推出 Modern UI 5.x 版本之前，先把這些 zimlet 從 COS (以及有自己 zimlet 清單的帳號) 移除，例如：

```
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-nextcloud -zimbraZimletAvailableZimlets +zm-x-zimlet-undosend"
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-webex -zimbraZimletAvailableZimlets +zimbra-zimlet-eml-export"
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-anyframe"
su - zimbra -c "zmprov fc zimlet"
```

請先以 `zmprov gc default zimbraZimletAvailableZimlets` 確認清單 (值也可能沒有 `+` 或是以 `!` 開頭)，每個 COS 都要處理，
再請使用者重新載入網頁版。

### Thunderbird

- **設定**：通訊錄的「內容」沒有密碼欄位，Thunderbird 第一次搜尋時才會詢問密碼 (LDAP 通訊錄連接密碼)。Bind DN 要填完整的
  電子郵件地址；留空時 Thunderbird 以匿名方式連線，閘道會拒絕。
- **寫信時自動帶出地址**預設沒有開啟：「設定」>「編輯」>「地址」 (英文版 Settings > Composition > Addressing)，勾選
  「目錄伺服器」並在旁邊的選單選擇這個通訊錄。每個帳號的自動完成只能使用一個 LDAP 通訊錄：這是所有帳號共用的設定，個別帳號
  可以在「帳號設定」>「撰寫與定址」>「定址」改用不同的 LDAP 伺服器。設定後請關閉撰寫視窗再重新開啟。
- 搜尋至少要輸入 2 個英文字母或數字，或 1 個中日韓文字 (預設值，管理員可以調整)；字數不夠時不會列出結果。
- 收件者欄位出現「輸入的字 >> 姓名 <email>」，表示符合的是 email 地址而不是姓名，這是正常的。
- 線上的 LDAP 通訊錄顯示「聯絡人總數：0」是正常的：聯絡人不會存在電腦上，搜尋時才向伺服器查詢。
- **瀏覽整份通訊錄**：管理員允許下載時 (預設關閉)，在通訊錄「內容」的「離線模式」分頁按「立刻下載」，再把 Thunderbird 切換為
  離線 (左下角的連線狀態圖示，或「檔案」>「離線」)，就能在下載的副本中瀏覽所有人。副本不會自動更新，要取得最新資料請再下載
  一次；每天的次數限制寫在 zimlet 的「設定方式」分頁。不允許下載時，「立刻下載」會失敗 (刻意的設計，Thunderbird 顯示
  「複製失敗」)。被拒的下載會連同原因列在使用者的「使用記錄」分頁。
- 閘道使用自簽或其他不受信任的憑證時，第一次搜尋會先詢問密碼，再顯示**新增安全例外**；確認憑證後再搜尋一次。使用電腦
  信任的憑證就不會出現 (閘道使用郵件程式信任的憑證時，例如 Zimbra 的商用憑證，zimlet 的「設定方式」分頁不會提這個步驟)。
- 閘道改用受信任的憑證後，之前加入的安全例外可以刪除：「設定」>「隱私權與安全性」>「管理憑證…」>「伺服器」分頁，刪除這個
  主機與連接埠的項目。
- 新的連線建立後，閘道等待登入的時間是 60 秒。輸入密碼與確認憑證超過這個時間時，再搜尋一次即可。

### 使用者無法建立 LDAP 通訊錄連接密碼

- 使用者的 COS 或帳號必須已開放這個 zimlet (`jt_zbr_dir`；Modern 網頁版另需 `jt_zbr_dir_modern`)，而且他的網域已發布
  (設定 > 發布的資料)。
- 使用者必須自己登入網頁版；從管理主控台以「檢視郵件」開啟的信箱不能建立密碼。
- 在 GAL 中隱藏的帳號，只有在開啟「在 GAL 中隱藏的帳號也可以建立密碼並登入」時才能建立密碼 (設定 > 通訊錄密碼)；
  登入時要使用完整的電子郵件地址。

## 限制

- Outlook 不能瀏覽整份通訊錄 (不支援 VLV)，只能搜尋。Thunderbird 只能在離線副本中瀏覽 (管理員允許下載時的「立刻下載」)，
  連線時是搜尋。
- Outlook 與 Thunderbird 不會顯示 OU 樹；OU 路徑是每個項目 DN 的一部分。
- Outlook 打字時的自動完成使用它自己的快取，不查 LDAP；LDAP 用在通訊錄搜尋與「檢查名稱」。
- 沒有國家 (GeoIP) 判斷。
- Zimbra 以外部目錄 (AD) 驗證時，無法比對自設密碼是否和信箱密碼相同，zimlet 會改為提醒使用者。這類帳號建立密碼前的再驗證，
  會經過 Zimbra 的一般登入。

## 從原始碼建置

只有開發時需要。`build.sh` 建置 `dist/pkg/` (以 Go 建置靜態的閘道與 Linux 版匯出工具；以 JDK 17 與從 Zimbra 伺服器複製到
`extension/lib-compile/` 的 jar 建置擴充元件；以 Python 3 打包 zimlet) 與它的 `SHA256SUMS`；`release.sh` 再由它產生
`dist/release/` 裡的發行檔案 (安裝包、安裝程式、Windows 版匯出工具腳本、SHA256SUMS)。

`extension/lib-compile/` 需要的 jar (從 Zimbra 10.1 伺服器的 `/opt/zimbra/lib/jars/` 複製；在 Zimbra 伺服器上，
`extension/build.sh` 會直接使用那個目錄)：`zimbrastore.jar`, `zimbracommon.jar`, `zimbraclient.jar`, `zimbrasoap.jar`, `json.jar`, `bcprov-jdk15on-1.64.jar`, `mail-1.4.7.jar`, `javax.servlet-api-3.1.0.jar`, `guava-28.1-jre.jar`, `commons-lang-2.6.jar`, `log4j-api-2.17.1.jar`, `log4j-core-2.17.1.jar`。

## 授權

[GNU Affero General Public License v3.0](../../LICENSE) (AGPL-3.0-only)。

## 免責聲明

本專案與 Synacor, Inc. (Zimbra)、Microsoft、Samba 專案、Univention GmbH 及 Mozilla 無關，也未經其認可。所有名稱是其各自
所有者的商標。使用風險自負，請先在非正式環境測試。
