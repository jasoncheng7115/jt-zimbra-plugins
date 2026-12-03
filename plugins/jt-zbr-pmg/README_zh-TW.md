# jt-zbr-pmg v0.4.7

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[jt-zimbra-plugins](../../README_zh-TW.md) 的外掛之一。

把 **Proxmox Mail Gateway（PMG）** 整合進 **Zimbra Classic 網頁版**。使用者不必離開 Zimbra、也不必再登入一次 PMG，就能管理自己的垃圾郵件隔離區、查看郵件被判定的原因，並信任或封鎖寄件者。

## 功能

- **「Proxmox MG」頁籤**：在 Zimbra 內嵌 PMG 原生的隔離區頁面，單一登入。
  - 不必再登入一次。PMG 隔離區的認證方式可以維持 `ldap`，垃圾郵件報告信中不含任何登入憑證。
  - 登入 Zimbra 後即在背景載入，切換到頁籤時立即可用；認證期間會顯示進度畫面。
  - PMG 頁面跟隨 Zimbra 的介面語言（英文、繁體中文、日文）與淺色／深色外觀。
  - 頁籤上會顯示自上次開啟後，隔離區新增的郵件數量。
- **讀信時顯示判定資訊列**：經過 PMG 的郵件會顯示垃圾郵件分數與等級、SPF 結果、寄件伺服器、PMG 加上的主旨標記，並可展開查看所有命中的規則。
- **信任／封鎖寄件者**：可將寄件者或整個網域加入使用者自己在 PMG 的允許名單或封鎖清單。操作方式有三種：判定資訊列上的按鈕、郵件清單右鍵選單（**Proxmox MG ▸**），或把郵件拖曳到 Zimlet 面板的「Proxmox MG」。
- **介面支援三種語言**：English、繁體中文、日本語。

## 畫面截圖

**「Proxmox MG」頁籤：已登入狀態的個人 PMG 隔離區**

![「Proxmox MG」頁籤：已登入狀態的個人 PMG 隔離區](docs/screenshots/quarantine-tab-zh_TW.png)

**正常郵件的判定資訊列，右側為信任／封鎖／封鎖網域**

![正常郵件的判定資訊列，右側為信任／封鎖／封鎖網域](docs/screenshots/verdict-clean-zh_TW.png)

**可疑郵件的判定資訊列，已展開詳細規則**

![可疑郵件的判定資訊列，已展開詳細規則](docs/screenshots/verdict-details-zh_TW.png)

**郵件清單右鍵選單 → Proxmox MG**

![郵件清單右鍵選單 → Proxmox MG](docs/screenshots/context-menu-zh_TW.png)


## 運作方式

```
瀏覽器 ─▶ Zimbra extension   POST /service/extension/jt-zbr-pmg   （Zimbra 工作階段 ＋ CSRF token）
             │
             ├─ 雙向 TLS ─▶ PMG :8008  jt-zbr-pmg  → 為目前登入的使用者簽發 quser ticket，或一次性 SSO 代碼
             │
             └─ PMG REST API :8006，使用該使用者自己的 ticket → 隔離區數量、允許名單／封鎖清單
iframe ─▶ PMG :8007 /sso?c=<一次性代碼> → PMG 設定登入 cookie → 已登入狀態的原生隔離區頁面
```

這個整合在 PMG 中的權限永遠不會超過使用者本人：它只能簽發隔離區使用者（`quser`）的 ticket，所有名單與隔離區操作都透過 PMG REST API、以使用者自己的 ticket 進行。

## 系統需求

| 元件 | 版本 |
|---|---|
| Zimbra Collaboration | 10.1（Classic 網頁版）。已在 10.1.21 Open Source Edition 測試。 |
| Proxmox Mail Gateway | 9.x。已在 9.1.4 測試。 |

- PMG 必須設定指向 Zimbra LDAP 的 **LDAP 設定檔**，使用者必須存在於 PMG 的 LDAP 快取中（與 PMG 本身的 LDAP 隔離區登入要求相同）。
- 網域必須是 PMG 的**轉送網域（relay domain）**。
- 瀏覽器必須以**同一個網站**的網址存取 Zimbra 與 PMG（例如 `mail.example.com` 與 `pmg.example.com`），PMG 的登入 cookie 才能在 Zimbra 頁面中運作。

### 網路

| 來源 | 目的 | 連接埠 | 用途 |
|---|---|---|---|
| Zimbra 郵件伺服器 | PMG | 8008/tcp | 整合 API（雙向 TLS） |
| Zimbra 郵件伺服器 | PMG | 8006/tcp | PMG REST API |
| 瀏覽器 | PMG | 8007/tcp | 一次性 SSO 轉址 |
| 瀏覽器 | PMG | 8006/tcp | PMG 隔離區頁面 |

## 安裝

每台主機兩行指令：下載安裝程式、執行。安裝程式會自動判斷是在 PMG 還是 Zimbra 上執行，下載同版本的預先建置安裝包，並在安裝前核對 SHA-256。
請以 **root** 執行。範例：Zimbra `mail.example.com`（192.0.2.10）、PMG `pmg.example.com`。

**1. 在 PMG 主機上**
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v0.4.7/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --zimbra 192.0.2.10
```
安裝 PMG 端元件、執行 `jt-zbr-pmg check`（見 [PMG 上的前提條件](#pmg-上的前提條件)），並印出第 2 步要執行的完整指令，其中含一次性 token（1 小時內有效）。

**2. 在 Zimbra 伺服器上**：貼上第 1 步印出的指令，例如：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v0.4.7/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --pmg pmg.example.com --token <token> --all-cos
```
會產生這台伺服器的金鑰（私鑰不會離開這台伺服器）、以 token 向 PMG 登記、安裝 extension 與 zimlet、在所有 COS 啟用 zimlet（或只啟用 `--cos <名稱>`），並在重新啟動 mailboxd 前先詢問（webmail、IMAP 與 ActiveSync 會中斷一到兩分鐘）。

**3. 使用者**以 **F5／Ctrl+R／Cmd+R** 重新整理網頁版（或登出再登入）後，就會看到「**Proxmox MG**」頁籤。強制重新載入（Ctrl+Shift+R）可能仍顯示舊頁面。

選項：`--clients <網段,...>`（PMG：允許使用瀏覽器登入的網段，預設為私有網段）、`--url <隔離區網址>`（PMG）、`--cos <名稱>`（可重複）、`--yes`（不詢問直接重新啟動）、`--no-restart`、`--package <檔案>`（使用已下載的安裝包，例如無法連上網際網路時）。`--help` 可查看所有選項。

### 為什麼安裝程式要在 PMG 加一個標頭

Zimbra 的判定資訊列顯示的是 PMG 對這封信的判定結果。PMG 可以把這些資訊寫進信件標頭（PMG 預設規則 **Modify Header** 寫成 `X-SPAM-LEVEL`），zimlet 再從標頭讀出來。

但很多 Zimbra 伺服器本身也有啟用 antispam（amavis 搭配 SpamAssassin，預設就是開啟的）。amavis 在加上自己的垃圾郵件標頭之前，會**先刪除信件中所有既有的 `X-Spam-*` 標頭**，PMG 的 `X-SPAM-LEVEL` 也會一起被刪掉。在這種伺服器上，判定資訊就不見了，資訊列也無法顯示。

因此安裝程式會在 PMG 的 **Modify Header** 規則多加一個動作：把同樣的資訊再寫一次，名稱改為 amavis 不會處理的 `X-PMG-Spam-Info`。這只是多加一個標頭，不會改變 PMG 的過濾、隔離或放行方式。如果沒有這條規則，PMG 原本就不會加任何垃圾郵件資訊，安裝程式會另外建立一條只加這個標頭的收信規則。若想自行處理，安裝時加上 `--no-header`；之後可以執行 `jt-zbr-pmg add-header` 補上，或在 PMG 管理介面（Mail Filter → Rules）刪除這個動作。只有加上標頭之後收到的郵件才會顯示資訊列。

### PMG 上的前提條件

`jt-zbr-pmg check`（安裝時會自動執行，之後也可隨時執行）會檢查下列項目，有問題時會說明如何修正：

| 檢查項目 | 原因 |
|---|---|
| 有指向 Zimbra LDAP 的 LDAP 設定檔；使用者在 PMG 的 LDAP 快取中 | 使用者的對應方式與 PMG 本身的 LDAP 隔離區登入相同。新使用者要等 PMG 下次同步 LDAP（`pmgsh create /config/ldap/<設定檔>/sync`）後才會出現 |
| 轉送網域 | 只有 PMG 轉送網域的帳號可以登入 |
| 有啟用中、會加上 `X-PMG-Spam-Info` 標頭的收信規則：安裝程式會把它加到 PMG 預設規則 **Modify Header**（`jt-zbr-pmg add-header`；不要的話加 `--no-header`） | 判定資訊列只會出現在帶有 PMG 垃圾郵件資訊的郵件上。如果 Zimbra 伺服器本身也啟用了 antispam（amavis），只靠 PMG 預設的 `X-SPAM-LEVEL` 不夠：amavis 會刪除所有 `X-Spam-*` 標頭 |
| 已啟用 SPF 檢查 | 判定資訊列會顯示 `Received-SPF` 的結果 |

判定資訊列只會出現在加上標頭之後、**經過 PMG** 的郵件：外部寄來的信，以及從隔離區放行的信。內部信與寄件備份沒有 PMG 標頭，不會顯示。

## 升級

在兩台主機上執行新版本的安裝程式：先 PMG，再到每一台 Zimbra 伺服器。不需要 token：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v<新版本>/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh
```
設定、金鑰與 COS 的啟用狀態都會保留。只有 extension 有變更時，才會（先詢問）重新啟動 mailboxd。

## 移除

先在每一台 Zimbra 伺服器上執行，最後在 PMG 主機上執行：
```
bash jt-zbr-pmg-install.sh --uninstall           # 加上 --purge 會一併刪除設定與金鑰
```
在 Zimbra 上會移除 zimlet（所有 COS）與 extension、在 PMG 註銷這台伺服器的金鑰，並在重新啟動 mailboxd 前詢問。在 PMG 上會移除程式與 systemd unit；PMG 本身的設定不受影響。

## 設定

### PMG：`/etc/jt-zbr-pmg/jt-zbr-pmg.conf`

| 設定 | 預設值 | 說明 |
|---|---|---|
| `sso_port` | `8007` | 瀏覽器 SSO 連接埠 |
| `sso_allow` | 無 | 允許使用 SSO 連接埠的使用者端網段（IPv4 CIDR） |
| `api_port` | `8008` | 整合 API 連接埠（雙向 TLS） |
| `api_allow` | 無 | 允許呼叫 API 的 Zimbra 伺服器（IPv4 CIDR） |
| `redirect_url` | 無 | 瀏覽器最後前往的 PMG 隔離區網址，例如 `https://pmg.example.com:8006/quarantine` |
| `tls_pem` | `/etc/pmg/pmg-api.pem` | TLS 憑證與金鑰（使用 PMG 自己的憑證，由 PMG 自動更新） |
| `code_ttl` | `30` | 一次性 SSO 代碼的有效秒數 |
| `rate_ticket` ／ `rate_sso` | `30` ／ `10` | 每個帳號每分鐘的請求上限 |
| `rate_rotate` | `5` | 每個用戶端每天的金鑰輪替上限 |
| `rotate_overlap` | `7` | 金鑰輪替後，舊金鑰繼續有效的天數 |
| `max_cert_days` | `400` | 輪替時接受的用戶端憑證最長效期 |
| `allowed_domains` | 空白 | 限定這些網域；空白表示 PMG 的所有轉送網域 |

### Zimbra：`/opt/zimbra/conf/jt-zbr-pmg/config.properties`

| 設定 | 範例 | 說明 |
|---|---|---|
| `pmg.api.url` | `https://pmg.example.com:8008/api/v1` | 整合 API |
| `pmg.rest.url` | `https://pmg.example.com:8006/api2/json` | PMG REST API |
| `sso.baseUrl` | `https://pmg.example.com:8007/sso` | 瀏覽器 SSO 端點 |
| `pmg.timeoutMs` | `10000` | 請求逾時（毫秒） |
| `client.keystore` ／ `client.passwordFile` | `/opt/zimbra/conf/jt-zbr-pmg/client.p12` ／ `.pass` | 用戶端金鑰 |
| `client.name` | `mail.example.com` | 新產生的用戶端憑證中的名稱 |
| `client.validityDays` ／ `client.rotateDaysBefore` | `365` ／ `30` | 用戶端憑證效期，以及到期前幾天輪替 |
| `zimlet.name` | `jt_zbr_pmg` | 只有啟用此 zimlet 的帳號才能使用整合功能 |

## 安全性

- Zimbra 與 PMG 之間**不使用 SSH，也不儲存任何密碼**。兩台伺服器以雙向 TLS 的 HTTPS 溝通。
- PMG 以**指紋固定**用戶端金鑰，並限制來源位址。過程中不使用憑證機構（CA），因此也不存在可能被濫用的 CA 金鑰。
- **自動輪替金鑰**：用戶端憑證到期前 30 天，extension 會在 Zimbra 伺服器上產生新金鑰，並以目前的金鑰向 PMG 登記；舊金鑰在 PMG 上繼續有效 7 天。隨時可以用 `jt-zbr-pmg revoke <名稱>` 撤銷某台伺服器。
- **最小權限**：只能簽發隔離區使用者的 ticket，而且帳號必須屬於 PMG 的轉送網域、並存在於 PMG 的 LDAP 快取中。PMG 的 ticket 簽章金鑰永遠不會離開 PMG。
- **瀏覽器**：只會拿到 30 秒內有效、只能使用一次的代碼。每次呼叫 extension 都需要有效的 Zimbra 工作階段與 CSRF token；管理員代登入（「檢視郵件」）的工作階段一律拒絕。
- **PMG 上的執行隔離**：每個連線一個短暫的程序，不具任何 Linux capability，除了自己的狀態目錄外檔案系統皆為唯讀，並限制系統呼叫。
- **稽核紀錄**：PMG 會把每一次請求、拒絕、登記與金鑰輪替記錄到 syslog（tag `jt-zbr-pmg`）；Zimbra 則記錄在 `mailbox.log`（前綴 `jt-zbr-pmg:`）。

## 限制

- 僅支援 Zimbra **Classic** 網頁版。Modern 網頁版的支援已在規劃中。
- Zimlet 面板項目、右鍵選單與判定資訊列都是 Classic 介面的功能。

## 從原始碼建置

只有開發時需要。`release.sh` 會把發行檔案建置到 `dist/release/`（安裝包、安裝程式、SHA256SUMS）。
需要 JDK 17，以及從 Zimbra 伺服器（`/opt/zimbra/lib/jars/`）複製到 `extension/lib-compile/` 的下列 jar；或直接在 Zimbra 伺服器上執行，此時 `extension/build.sh` 與 `zimlet-classic/build.sh` 會使用 Zimbra 內建的 JDK 與 jar：
`zimbrastore.jar`、`zimbracommon.jar`、`zimbrasoap.jar`、`zimbraclient.jar`、`javax.servlet-api-3.1.0.jar`、`json.jar`。
這些 jar 只用於編譯，不屬於本專案。

## 授權

[GNU Affero General Public License v3.0](../../LICENSE)（AGPL-3.0-only）。
依 AGPL-3.0 第 13 條的要求，「Proxmox MG」頁籤與 Zimlet 面板項目都附有連到本原始碼的連結。若您修改後提供給其他使用者使用，請讓這個連結指向您修改後的原始碼。

## 免責聲明

本專案與 Synacor, Inc.（Zimbra）及 Proxmox Server Solutions GmbH 無任何關聯，亦未獲其背書。Zimbra 與 Proxmox 為各自所有者的商標。使用風險請自行承擔，並請先在非正式環境測試。
