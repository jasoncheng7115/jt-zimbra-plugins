# jt-zbr-pmg v0.8.3

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[jt-zimbra-plugins](../../README_zh-TW.md) 的外掛之一。

**網站：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-pmg/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-pmg/zh-TW.html)：功能介紹、畫面截圖與安裝指令。

把 **Proxmox Mail Gateway (PMG)** 整合進 **Zimbra 網頁版 (Classic 與 Modern)**。使用者不必離開 Zimbra、也不必再登入一次 PMG，就能管理自己的垃圾郵件隔離區、查看郵件被判定的原因，並信任或封鎖寄件者。

## 功能

- **「Proxmox MG」頁籤**：在 Zimbra 內嵌 PMG 原生的隔離區頁面，單一登入。
  - 不必再登入一次。PMG 隔離區的認證方式可以維持 `ldap`，垃圾郵件報告信中不含任何登入憑證。
  - 登入 Zimbra 後即在背景載入，切換到頁籤時立即可用；認證期間會顯示進度畫面。
  - **PMG 自動帶入使用者的語言與主題**：Zimbra 的介面語言 (英文、繁體中文、日文) 與淺色/深色外觀會傳給 PMG；在 Modern 網頁版切換淺色/深色時，PMG 也會跟著切換。
  - 頁籤上會顯示自上次開啟後，隔離區新增的郵件數量。
- **讀信時顯示判定資訊列**：經過 PMG 的郵件會顯示垃圾郵件分數與等級、SPF 結果、寄件伺服器 (只顯示名稱，點一下顯示完整寄件路徑：每一站的寄件主機、反解名稱、IP、收件主機、協定、時間與延遲)、PMG 加上的主旨標記，並可展開查看所有命中的規則。在新視窗開啟的郵件也會顯示。
- **信任/封鎖寄件者**：可將寄件者或整個網域加入使用者自己在 PMG 的允許名單或封鎖清單。操作方式有三種：判定資訊列上的按鈕、郵件清單右鍵選單 (**Proxmox MG**)，或把郵件拖曳到 Zimlet 面板的「Proxmox MG」。
  - 每個動作都會先確認，預設停在「取消」，誤按也不會變更。
  - 判定資訊列會顯示寄件者或其網域是否已信任或已封鎖，按鈕也會變成「**取消信任**」、「**解除封鎖**」。地址要從一份清單移到另一份時，確認視窗會說明。
- **Classic 與 Modern 網頁版**：同一支安裝程式。在 Modern 網頁版，「Proxmox MG」頁籤在「郵件」旁邊，判定資訊列在信件內文上方，信件「更多」選單裡有 **Proxmox MG**。Modern 的部分只會安裝在有 Modern 網頁版的伺服器 (Network Edition)；Open Source Edition 只裝 Classic 的部分。
- **介面支援三種語言**：English、繁體中文、日本語。

## 畫面截圖

### Classic 網頁版

**「Proxmox MG」頁籤：已登入狀態的個人 PMG 隔離區**

![「Proxmox MG」頁籤：已登入狀態的個人 PMG 隔離區](docs/screenshots/quarantine-tab-zh_TW.png)

**正常郵件的判定資訊列，右側為信任/封鎖/封鎖網域**

![正常郵件的判定資訊列，右側為信任/封鎖/封鎖網域](docs/screenshots/verdict-clean-zh_TW.png)

**判定資訊列，已展開詳細規則：這封仿冒國稅局的信 PMG 給 0 分，PMG 規則在主旨加上的「疑似詐騙」標記也會顯示**

![判定資訊列，已展開詳細規則：這封仿冒國稅局的信 PMG 給 0 分，PMG 規則在主旨加上的「疑似詐騙」標記也會顯示](docs/screenshots/verdict-details-zh_TW.png)

**郵件清單右鍵選單 → Proxmox MG**

![郵件清單右鍵選單 → Proxmox MG](docs/screenshots/context-menu-zh_TW.png)

### Modern 網頁版

**Modern 網頁版：「郵件」旁的「Proxmox MG」頁籤，已登入**

![Modern 網頁版：「郵件」旁的「Proxmox MG」頁籤，已登入](docs/screenshots/modern-quarantine-tab-zh_TW.png)

**Modern 網頁版：信件內文上方的判定資訊列**

![Modern 網頁版：信件內文上方的判定資訊列](docs/screenshots/modern-verdict-clean-zh_TW.png)

**Modern 網頁版：可疑郵件，已展開詳細規則**

![Modern 網頁版：可疑郵件，已展開詳細規則](docs/screenshots/modern-verdict-details-zh_TW.png)

**Modern 網頁版：每次信任/封鎖都會先確認**

![Modern 網頁版：每次信任/封鎖都會先確認](docs/screenshots/modern-confirm-zh_TW.png)

**Modern 網頁版：信件選單中的信任/封鎖**

![Modern 網頁版：信件選單中的信任/封鎖](docs/screenshots/modern-menu-zh_TW.png)


## 運作方式

```
瀏覽器 ─▶ Zimbra extension   POST /service/extension/jt-zbr-pmg   （Zimbra 工作階段 ＋ CSRF token）
             │
             ├─ 雙向 TLS ─▶ PMG :8008  jt-zbr-pmg  → 為目前登入的使用者簽發 quser ticket，或一次性 SSO 代碼
             │
             └─ PMG REST API :8006，使用該使用者自己的 ticket → 隔離區數量、允許名單／封鎖清單
iframe ─▶ PMG :8007 /sso?c=<一次性代碼> → PMG 設定登入 cookie → 已登入狀態的原生隔離區頁面
```

這個整合在 PMG 中的權限不超過使用者本人：它只能簽發隔離區使用者 (`quser`) 的 ticket，所有名單與隔離區操作都透過 PMG REST API、以使用者自己的 ticket 進行。

## 系統需求

| 元件 | 版本 |
|---|---|
| Zimbra Collaboration | 10.1 (Classic 網頁版；Network Edition 另有 Modern 網頁版)。已在 Open Source Edition (OSE) 10.1.21 與 Network Edition (NE) 10.1.21、10.1.22 測試。 |
| Proxmox Mail Gateway | 9.x。已在 9.1.4、9.1.9 測試。 |

- Zimbra 可以自行驗證使用者，也可以接外部的 **Active Directory/LDAP**；PMG 的 LDAP 設定檔可有可無。各種組合的差異見[認證組合](#認證組合)。
- 網域必須是 PMG 的**轉送網域 (relay domain)**。
- PMG 的 HTTPS 憑證必須**被使用者的瀏覽器信任** (在 PMG 管理介面使用 ACME/Let's Encrypt，或使用已部署到瀏覽器的公司內部 CA)。Zimbra 伺服器本身則不需要：安裝程式會以 PMG 安裝程式印出的憑證指紋 (`--pmg-fp`) 核對 PMG 的憑證，之後信任該憑證或其簽發 CA。PMG 預設的自簽憑證 (連 PMG 的主機名稱都沒有) 也適用。
- 瀏覽器必須以**同一個網站**的網址存取 Zimbra 與 PMG (例如 `mail.example.com` 與 `pmg.example.com`)，PMG 的登入 cookie 才能在 Zimbra 頁面中運作。

### 網路

| 來源 | 目的 | 連接埠 | 用途 |
|---|---|---|---|
| Zimbra 郵件伺服器 | PMG | 8008/tcp | 整合 API (雙向 TLS) |
| Zimbra 郵件伺服器 | PMG | 8006/tcp | PMG REST API |
| 瀏覽器 | PMG | 8007/tcp | 一次性 SSO 轉址 |
| 瀏覽器 | PMG | 8006/tcp | PMG 隔離區頁面 |

## 安裝

每台主機兩行指令：下載安裝程式、執行。安裝程式會自動判斷是在 PMG 還是 Zimbra 上執行，下載同版本的預先建置安裝包，並在安裝前核對 SHA-256。
請以 **root** 執行。範例：Zimbra `mail.example.com` (192.0.2.10)、PMG `pmg.example.com`。

**1. 在 PMG 主機上**
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v0.8.3/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --zimbra 192.0.2.10
```
安裝 PMG 端元件、執行 `jt-zbr-pmg check` (見 [PMG 上的前提條件](#pmg-上的前提條件))，並印出第 2 步要執行的完整指令，其中含一次性 token (1 小時內有效)。

**2. 在 Zimbra 伺服器上**：貼上第 1 步印出的指令，例如：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v0.8.3/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --pmg pmg.example.com --token <token> --pmg-fp <指紋> --all-cos
```
會先以指紋 (`--pmg-fp`) 核對 PMG 的憑證，再產生這台伺服器的金鑰 (私鑰不會離開這台伺服器)、以 token 向 PMG 登記、安裝 extension 與 zimlet、在所有 COS 啟用 zimlet (或只啟用 `--cos <名稱>`)，並在重新啟動 mailboxd 前先詢問 (webmail、IMAP 與 ActiveSync 會中斷一到兩分鐘)。

**3. 使用者**以 **F5/Ctrl+R/Cmd+R** 重新整理網頁版 (或登出再登入) 後，就會看到「**Proxmox MG**」頁籤。強制重新載入 (Ctrl+Shift+R) 可能仍顯示舊頁面。

選項：`--clients <網段,...>` (PMG：允許使用瀏覽器登入的網段，預設為私有網段)、`--url <隔離區網址>` (PMG)、`--pmg-fp <sha256>` (Zimbra：PMG 憑證指紋)、`--cos <名稱>` (可重複)、`--yes` (不詢問直接重新啟動)、`--no-restart`、`--package <檔案>` (使用已下載的安裝包，例如無法連上網際網路時)、`--no-modern` (Zimbra：只裝 Classic 網頁版)。

**多台 Zimbra 伺服器**：在 PMG 上用 `--zimbra 192.0.2.10,192.0.2.11`，會為每台伺服器各印出一行指令，各有自己的一次性 token。之後再加的伺服器：用 `--zimbra <位址>` 再執行一次 PMG 端安裝程式 (會加入位址並印出新的指令)。

**PMG 叢集**：安裝在主節點，PMG 在主節點處理隔離區與名單。切換到其他節點的情況尚未測試。`--help` 可查看所有選項。

### 為什麼安裝程式要在 PMG 加一個標頭

Zimbra 的判定資訊列顯示的是 PMG 對這封信的判定結果。PMG 可以把這些資訊寫進信件標頭 (PMG 預設規則 **Modify Header** 寫成 `X-SPAM-LEVEL`)，zimlet 再從標頭讀出來。

但很多 Zimbra 伺服器本身也有啟用 antispam (amavis 搭配 SpamAssassin，預設就是開啟的)。amavis 在加上自己的垃圾郵件標頭之前，會**先刪除信件中所有既有的 `X-Spam-*` 標頭**，PMG 的 `X-SPAM-LEVEL` 也會一起被刪掉。在這種伺服器上，判定資訊就不見了，資訊列也無法顯示。

因此安裝程式會在 PMG 的 **Modify Header** 規則多加一個動作：把同樣的資訊再寫一次，名稱改為 amavis 不會處理的 `X-PMG-Spam-Info`。這只是多加一個標頭，不會改變 PMG 的篩選、隔離或放行方式。如果沒有這條規則，PMG 原本就不會加任何垃圾郵件資訊，安裝程式會另外建立一條只加這個標頭的收信規則。若想自行處理，安裝時加上 `--no-header`；之後可以執行 `jt-zbr-pmg add-header` 補上，或在 PMG 管理介面 (Mail Filter → Rules) 刪除這個動作。只有加上標頭之後收到的郵件才會顯示資訊列。

### PMG 上的前提條件

`jt-zbr-pmg check` (安裝時會自動執行，之後也可隨時執行) 會檢查下列項目，有問題時會說明如何修正：

| 檢查項目 | 原因 |
|---|---|
| LDAP 設定檔 (選用) | 把使用者的別名合併到同一個隔離區，並讓使用者可以直接開啟 PMG 隔離區。見[認證組合](#認證組合) |
| 轉送網域 | 只有 PMG 轉送網域的帳號可以登入 |
| 有啟用中、會加上 `X-PMG-Spam-Info` 標頭的收信規則：安裝程式會把它加到 PMG 預設規則 **Modify Header** (`jt-zbr-pmg add-header`；不要的話加 `--no-header`) | 判定資訊列只會出現在帶有 PMG 垃圾郵件資訊的郵件上。如果 Zimbra 伺服器本身也啟用了 antispam (amavis)，只靠 PMG 預設的 `X-SPAM-LEVEL` 不夠：amavis 會刪除所有 `X-Spam-*` 標頭 |
| 已啟用 SPF 檢查 | 判定資訊列會顯示 `Received-SPF` 的結果 |
| 使用者瀏覽器信任的憑證 (PMG 管理介面 → Certificates：ACME/Let's Encrypt，或公司內部 CA) | 瀏覽器會在 Proxmox MG 頁籤中開啟 PMG 的隔離區頁面與登入轉址；若是自簽憑證，該處會出現憑證錯誤 |

判定資訊列只會出現在加上標頭之後、**經過 PMG** 的郵件：外部寄來的信，以及從隔離區放行的信。內部信與寄件備份沒有 PMG 標頭，不會顯示。

## 認證組合

**Zimbra 用 Active Directory 或 LDAP 登入，外掛能用嗎？可以。** 外掛不經手任何密碼：使用者登入 Zimbra 之後，外掛就知道是誰，不論密碼是 Zimbra 自己驗證、交給 AD/LDAP，還是透過 preauth/SAML 登入。您只需要決定一件事：**PMG** 要不要也讀取帳號資料 (PMG 管理介面 → Configuration → LDAP)：

| Zimbra 的登入方式 | PMG 要怎麼設 | 寄到使用者別名的垃圾信 | 直接開啟 PMG 隔離區 |
|---|---|---|---|
| Zimbra 自己管理密碼 | **建議：** LDAP 設定檔指向 Zimbra 的帳號資料 ([設定值](#pmg-ldap-設定檔)) | 在本人的隔離區 | 用 Zimbra 密碼 |
| 公司的 AD/LDAP | **建議：** LDAP 設定檔指向同一台 AD/LDAP ([設定值](#pmg-ldap-設定檔)) | 在本人的隔離區 (別名要登記在 AD) | 用 AD 密碼，到處同一組密碼 |
| 都可以 | **最簡單：** 不設定 | 每個地址各有自己的隔離區 | 不行，隔離區只能從 Zimbra 開啟 |

不論哪一種，Proxmox MG 頁籤、新郵件數量、信任/封鎖都照常使用。

- *別名*：送到同一個信箱的其他地址，例如業務人員的 `sales@example.com`。
- *直接開啟 PMG*：不經過 Zimbra，例如點 PMG 每天寄出的垃圾郵件報告信裡的連結。

**要避免的兩種設定**

- **Zimbra 用 AD 登入，PMG 卻讀 Zimbra 的帳號資料。** 使用者直接開啟 PMG 時，AD 密碼不能用，反而是 Zimbra 裡殘留的舊密碼可以登入。如果一定要這樣設，請清掉舊密碼：`zmprov ma user@example.com userPassword ""` (實測：AD 登入與外掛照常運作)。
- **同一個地址同時在兩筆 LDAP 設定檔裡** (例如 Zimbra 與 AD)。使用者直接開啟 PMG 時，PMG 每次登入隨機挑一筆設定檔驗密碼，所以有時要用這組密碼、有時要用另一組。`jt-zbr-pmg check` 會提醒。

### 實測組合

jt-zbr-pmg 對應登入中 Zimbra 帳號的方式：PMG 的 LDAP 設定檔有這個地址時，用該帳號的主要地址；否則直接用這個地址 (`user_lookup = auto`，預設；設為 `user_lookup = ldap` 時，所有 LDAP 設定檔都查不到的地址會被拒絕)。

實測過的組合 (Zimbra 10.1.21、PMG 9.1，以 Samba 擔任 Active Directory 與外部 LDAP 伺服器)：

| Zimbra 認證 | PMG LDAP 設定檔 | Proxmox MG 頁籤、數字、信任/封鎖 | 合併別名 | 直接登入 PMG (不經 Zimbra) |
|---|---|---|---|---|
| 內建 | 無 | 可用 (看自己地址的隔離區) | 否 | 無法登入 |
| 內建 | Zimbra LDAP | 可用 | 是 | Zimbra 密碼 |
| 外部 AD/LDAP | 無 | 可用 (自己的地址) | 否 | 無法登入 |
| 外部 AD/LDAP | 同一台 AD/LDAP | 可用 | 是 (別名需在 AD 的 `proxyAddresses`/`mail`) | AD 密碼 |
| 外部 AD/LDAP | 同一台 AD，但該使用者在 AD 沒有 `mail` 屬性 | `user_lookup = auto` 可用 (自己的地址)；`ldap` 會拒絕 | 否 | 無法登入 |
| 外部 AD/LDAP | Zimbra LDAP | 可用 | 是 | ⚠️ AD 密碼**不行**，但仍留在 Zimbra LDAP 的**舊本機密碼可以** |
| 任何 | Zimbra LDAP **和** AD，地址重疊 | 可用 (jt-zbr-pmg 依固定順序) | 是 | ⚠️ PMG 每次登入隨機挑一個設定檔驗密碼；`jt-zbr-pmg check` 會警告 |

PMG 隔離區的驗證模式 (`ticket`、`ldap`、`ldapticket`) 不影響外掛，三種都測過。另外，它也不影響經由 PMG API 的 LDAP 密碼登入。

### PMG LDAP 設定檔

**接 Zimbra LDAP 的 PMG LDAP 設定檔** (唯讀帳號，讀不到密碼雜湊)：

| 欄位 | 值 |
|---|---|
| 伺服器/連接埠 | Zimbra LDAP 伺服器，389 (或 LDAPS) |
| Base DN | `ou=people,dc=example,dc=com` (Zimbra 網域；每個網域一個設定檔) |
| Bind 帳號 | `uid=zmpostfix,cn=appaccts,cn=zimbra`；密碼：在 Zimbra 上執行 `zmlocalconfig -s ldap_postfix_password` |
| 篩選條件 | `(&(objectClass=zimbraAccount)(zimbraMailStatus=enabled))`，會排除已關閉的帳號。這個帳號讀不到 `zimbraAccountStatus`，用該屬性篩選會一個都查不到 |
| 帳號屬性/郵件屬性 | `uid`/`mail` (包含主要地址與別名) |

**接 Active Directory 的 PMG LDAP 設定檔**：帳號屬性 `sAMAccountName`、郵件屬性 `mail, proxyAddresses`、篩選條件 `(objectClass=user)`、以一般網域使用者 bind、Base DN 為使用者所在的 OU。網域控制站通常要求 LDAPS 或 StartTLS (模式 `ldaps`/`ldap+starttls`)。

新增或修改 LDAP 設定檔後，請同步 (PMG 管理介面 → Configuration → LDAP → Sync)，並重新載入篩選程式：`systemctl reload pmg-smtp-filter`。PMG 在信件進來的當下，依篩選程式上次啟動時載入的設定檔決定信件屬於哪個帳號；之前收到的信仍歸在原本的地址。

## 升級

在兩台主機上執行新版本的安裝程式：先 PMG，再到每一台 Zimbra 伺服器。不需要 token：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v<新版本>/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh
```
設定、金鑰與 COS 的啟用狀態都會保留。只有 extension 有變更時，才會 (先詢問) 重新啟動 mailboxd。

## 移除

先在每一台 Zimbra 伺服器上執行，最後在 PMG 主機上執行：
```
bash jt-zbr-pmg-install.sh --uninstall           # 加上 --purge 會一併刪除設定與金鑰
```
在 Zimbra 上會移除 zimlet (所有 COS) 與 extension、在 PMG 註銷這台伺服器的金鑰，並在重新啟動 mailboxd 前詢問。在 PMG 上會移除程式與 systemd unit；PMG 本身的設定不受影響。

## 設定

### PMG：`/etc/jt-zbr-pmg/jt-zbr-pmg.conf`

| 設定 | 預設值 | 說明 |
|---|---|---|
| `sso_port` | `8007` | 瀏覽器 SSO 連接埠 |
| `sso_allow` | 無 | 允許使用 SSO 連接埠的使用者端網段 (IPv4 CIDR) |
| `api_port` | `8008` | 整合 API 連接埠 (雙向 TLS) |
| `api_allow` | 無 | 允許呼叫 API 的 Zimbra 伺服器 (IPv4 CIDR) |
| `redirect_url` | 無 | 瀏覽器最後前往的 PMG 隔離區網址，例如 `https://pmg.example.com:8006/quarantine` |
| `tls_pem` | `/etc/pmg/pmg-api.pem` | TLS 憑證與金鑰 (使用 PMG 自己的憑證，由 PMG 自動更新) |
| `code_ttl` | `30` | 一次性 SSO 代碼的有效秒數 |
| `rate_ticket` / `rate_sso` | `30` / `10` | 每個帳號每分鐘的請求上限 |
| `rate_rotate` | `5` | 每個用戶端每天的金鑰輪替上限 |
| `rotate_overlap` | `7` | 金鑰輪替後，舊金鑰繼續有效的天數 |
| `max_cert_days` | `400` | 輪替時接受的用戶端憑證最長效期 |
| `allowed_domains` | 空白 | 限定這些網域；空白表示 PMG 的所有轉送網域 |
| `user_lookup` | `auto` | `auto`：PMG 的 LDAP 設定檔有這個地址時用該帳號的主要地址，否則直接用這個地址；`ldap`：只用 LDAP 設定檔 |
| `ldap_profiles` | 空白 | 要使用的 LDAP 設定檔及順序；空白表示所有啟用的設定檔，依名稱排序 |

### Zimbra：`/opt/zimbra/conf/jt-zbr-pmg/config.properties`

| 設定 | 範例 | 說明 |
|---|---|---|
| `pmg.api.url` | `https://pmg.example.com:8008/api/v1` | 整合 API |
| `pmg.rest.url` | `https://pmg.example.com:8006/api2/json` | PMG REST API |
| `sso.baseUrl` | `https://pmg.example.com:8007/sso` | 瀏覽器 SSO 端點 |
| `pmg.timeoutMs` | `10000` | 請求逾時 (毫秒) |
| `client.keystore` / `client.passwordFile` | `/opt/zimbra/conf/jt-zbr-pmg/client.p12` / `.pass` | 用戶端金鑰 |
| `client.name` | `mail.example.com` | 新產生的用戶端憑證中的名稱 |
| `client.validityDays` / `client.rotateDaysBefore` | `365` / `30` | 用戶端憑證效期，以及到期前幾天輪替 |
| `zimlet.name` | `jt_zbr_pmg` | 只有啟用此 zimlet 的帳號才能使用整合功能 |

### 指令列

安裝程式設定的項目，都可以用 root 在指令列查看與變更。

**PMG 主機**：程式 `jt-zbr-pmg` (位於 `/usr/local/sbin`)

| 指令 | 用途 |
|---|---|
| `jt-zbr-pmg check` | 檢查安裝狀態：socket、允許清單、已登記的 Zimbra 伺服器與金鑰效期、轉送網域、LDAP 設定檔、判定資訊列需要的標頭規則、TLS 憑證、SPF。有必須修正的問題時結束代碼為 1 |
| `jt-zbr-pmg list` | 已登記的 Zimbra 伺服器：名稱、金鑰指紋 (SHA-256)、有效期限、舊金鑰何時停用 |
| `jt-zbr-pmg token [--ttl=秒數]` | 產生給另一台 Zimbra 伺服器使用的一次性登記代碼 (預設一小時)，搭配安裝程式的 `--token` |
| `jt-zbr-pmg revoke <指紋\|名稱>` | 移除某台 Zimbra 伺服器的金鑰，該伺服器之後無法再呼叫 PMG |
| `jt-zbr-pmg add-header` | 在 PMG 設定 `X-SPAM-LEVEL` 的進站規則加上 `X-PMG-Spam-Info` (沒有這種規則時會新增一條)，只會新增、不會刪除。Zimbra 的防垃圾郵件功能會移除 `X-Spam-*` 標頭時需要 |
| `jt-zbr-pmg version` | 程式版本 |

會變更設定的指令都會記錄到 syslog (tag `jt-zbr-pmg`)。

`/etc/jt-zbr-pmg/jt-zbr-pmg.conf` 在每個連線都會重新讀取 (systemd 每個連線啟動一個短暫的程序)，所以修改後從下一個請求開始生效，不需要重新啟動。改完請執行 `jt-zbr-pmg check`。兩個連接埠也設定在 systemd 的 socket 單元裡，程式以 `api_port` 分辨 API 與 SSO 連線。要變更 `sso_port` 或 `api_port` 時，設定檔與 socket 要一起改：
```
systemctl edit jt-zbr-pmg.socket        # [Socket]  ListenStream=  ListenStream=9007  ListenStream=9008
systemctl restart jt-zbr-pmg.socket
```
接著再修改每台 Zimbra 伺服器的 `sso.baseUrl` 與 `pmg.api.url`。

**Zimbra 伺服器**

- `/opt/zimbra/conf/jt-zbr-pmg/config.properties` 屬於 zimbra 使用者，請以 zimbra 身分編輯，例如 `su - zimbra -c 'vi /opt/zimbra/conf/jt-zbr-pmg/config.properties'`。檔案變更後 extension 會自動重新讀取，不需要重新啟動 mailboxd。
- 哪些使用者可以用這個外掛，依 COS 設定。可以再執行一次安裝程式並加上 `--cos <名稱>` (可重複) 或 `--all-cos`，指定的 COS 會取代原本的選擇。也可以用 `zmprov`：
  ```
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets +jt_zbr_pmg"           # Classic 網頁版
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets +jt_zbr_pmg_modern"    # Modern 網頁版 (Network Edition)
  su - zimbra -c "zmprov mc sales -zimbraZimletAvailableZimlets +jt_zbr_pmg"           # 從 COS 移除
  su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_pmg" # 單一帳號
  ```
  使用者重新載入網頁版後生效。

## 安全性

- **防火牆**：PMG 上的 8007、8008 埠只給您的 Zimbra 伺服器與使用者網段使用，請在防火牆封鎖來自網際網路的連線。程式本身也會檢查允許清單，但防火牆能更早攔住不該來的連線。
- Zimbra 與 PMG 之間**不使用 SSH，也不儲存任何密碼**。兩台伺服器以雙向 TLS 的 HTTPS 溝通。
- PMG 以**指紋固定**用戶端金鑰，並限制來源位址。過程中不使用憑證機構 (CA)，因此也不存在可能被濫用的 CA 金鑰。
- **自動輪替金鑰**：用戶端憑證到期前 30 天，extension 會在 Zimbra 伺服器上產生新金鑰，並以目前的金鑰向 PMG 登記；舊金鑰在 PMG 上繼續有效 7 天。隨時可以用 `jt-zbr-pmg revoke <名稱>` 撤銷某台伺服器。
- **最小權限**：只能簽發隔離區使用者的 ticket，地址必須屬於 PMG 的轉送網域，而且只能是已登記的 Zimbra 伺服器上目前登入的帳號。PMG 的 ticket 簽章金鑰不會離開 PMG。
- **瀏覽器**：只會拿到 30 秒內有效、只能使用一次的代碼。每次呼叫 extension 都需要有效的 Zimbra 工作階段與 CSRF token；管理員代登入 (「檢視郵件」) 的工作階段一律拒絕。
- **PMG 上的執行隔離**：每個連線一個短暫的程序，不具任何 Linux capability，除了自己的狀態目錄外檔案系統皆為唯讀，並限制系統呼叫。
- **稽核記錄**：PMG 會把每一次請求、拒絕、登記與金鑰輪替記錄到 syslog (tag `jt-zbr-pmg`)；Zimbra 則記錄在 `mailbox.log` (前綴 `jt-zbr-pmg:`)。
- **安裝程式**：核對安裝包的 SHA-256；在 zimbra 擁有的目錄中只以 zimbra 身分寫入，並拒絕符號連結；擴充程式目錄屬於 root；從 LDAP 取得的 COS 名稱與設定檔中的值先驗證再使用。
- **每一版的驗證與測試**：測試主機 (Zimbra、PMG、Samba AD) 上的認證組合測試 (Zimbra 內建、外部 LDAP、AD 與 PMG LDAP 設定檔的各種組合)；惡意郵件標頭的 XSS 測試；原始碼掃描 (Semgrep、SpotBugs 加 FindSecBugs、ShellCheck、Zimbra 伺服器端編譯所需的 ES3 語法檢查)；正規表示式壓力測試；GitHub 上每次變更由 CodeQL 掃描；每一版都經過獨立的資安審查，並先安裝在正式環境驗證後才發佈。

## 限制

- Modern 網頁版是 Zimbra Network Edition 的功能；Open Source Edition 只使用 Classic 網頁版。
- Modern 網頁版沒有 Zimlet 面板，所以「把郵件拖曳到 Proxmox MG」只有 Classic 網頁版有。

## 從原始碼建置

只有開發時需要。`release.sh` 會把發行檔案建置到 `dist/release/` (安裝包、安裝程式、SHA256SUMS)。
需要 JDK 17，以及從 Zimbra 伺服器 (`/opt/zimbra/lib/jars/`) 複製到 `extension/lib-compile/` 的下列 jar；或直接在 Zimbra 伺服器上執行，此時 `extension/build.sh` 與 `zimlet-classic/build.sh` 會使用 Zimbra 內建的 JDK 與 jar：
`zimbrastore.jar`、`zimbracommon.jar`、`zimbrasoap.jar`、`zimbraclient.jar`、`javax.servlet-api-3.1.0.jar`、`json.jar`。
這些 jar 只用於編譯，不屬於本專案。

## 授權

[GNU Affero General Public License v3.0](../../LICENSE)(AGPL-3.0-only)。
依 AGPL-3.0 第 13 條的要求，「Proxmox MG」頁籤與 Zimlet 面板項目都附有連到本原始碼的連結。若您修改後提供給其他使用者使用，請讓這個連結指向您修改後的原始碼。

## 免責聲明

本專案與 Synacor, Inc.(Zimbra) 及 Proxmox Server Solutions GmbH 無任何關聯，亦未獲其背書。Zimbra 與 Proxmox 為各自所有者的商標。使用風險請自行承擔，並請先在非正式環境測試。
