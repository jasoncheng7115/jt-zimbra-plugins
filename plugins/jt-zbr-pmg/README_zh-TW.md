# jt-zbr-pmg v0.4.5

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

**可疑郵件的判定資訊列，已展開詳細規則**

![可疑郵件的判定資訊列，已展開詳細規則](docs/screenshots/verdict-details-zh_TW.png)

**正常郵件的判定資訊列，右側為信任／封鎖／封鎖網域**

![正常郵件的判定資訊列，右側為信任／封鎖／封鎖網域](docs/screenshots/verdict-clean-zh_TW.png)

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
| 建置環境 | JDK 17、`zip`，以及[建置](#建置)一節列出的 Zimbra jar。 |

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

## 建置

1. 從 Zimbra 伺服器的 `/opt/zimbra/lib/jars/` 複製下列 jar 到 `extension/lib-compile/`。這些檔案只用於編譯，**不屬於**本專案：
   `zimbrastore.jar`、`zimbracommon.jar`、`zimbrasoap.jar`、`zimbraclient.jar`、`javax.servlet-api-3.1.0.jar`、`json.jar`。
2. 建置：
   ```
   extension/build.sh        # → dist/jt-zbr-pmg.jar
   zimlet-classic/build.sh   # → dist/jt_zbr_pmg.zip
   ```

## 安裝

範例使用 `mail.example.com`（Zimbra，192.0.2.10）與 `pmg.example.com`（PMG，192.0.2.20）。

### 1. PMG

在 PMG 主機上以 root 執行：
```
cd pmg && ./install.sh
```
只會安裝下列四個檔案，不會修改 PMG 本身的任何設定：

| 檔案 | 用途 |
|---|---|
| `/usr/local/sbin/jt-zbr-pmg` | 主程式（每個連線各自啟動），以及管理指令 `jt-zbr-pmg enroll / list / revoke` |
| `/etc/systemd/system/jt-zbr-pmg.socket` | 監聽 8007 與 8008 |
| `/etc/systemd/system/jt-zbr-pmg@.service` | 每個連線一個服務，套用嚴格的 systemd 隔離設定 |
| `/etc/jt-zbr-pmg/jt-zbr-pmg.conf` | 設定（見[設定](#設定)） |

編輯 `/etc/jt-zbr-pmg/jt-zbr-pmg.conf`：`api_allow` 設為 Zimbra 伺服器的位址，`sso_allow` 設為使用者端的網段，`redirect_url` 設為 PMG 隔離區的網址。未設定時預設一律拒絕。

### 2. Zimbra 用戶端金鑰

在 Zimbra 郵件伺服器上以 root 執行。私鑰在這台主機上產生，而且永遠不會離開它：
```
extension/client-keygen.sh mail.example.com
```
**只把**顯示出來的憑證 `/opt/zimbra/conf/jt-zbr-pmg/client.pem` 複製到 PMG 主機並登記：
```
jt-zbr-pmg enroll mail.example.com client.pem
jt-zbr-pmg list
```

### 3. Zimbra extension

```
install -d -o zimbra -g zimbra /opt/zimbra/lib/ext/jt-zbr-pmg
install -o zimbra -g zimbra -m 644 dist/jt-zbr-pmg.jar /opt/zimbra/lib/ext/jt-zbr-pmg/
install -o zimbra -g zimbra -m 640 extension/config.properties /opt/zimbra/conf/jt-zbr-pmg/
```
編輯 `/opt/zimbra/conf/jt-zbr-pmg/config.properties`（PMG 網址、`client.name`），然後重新啟動 mailboxd：
```
su - zimbra -c "zmmailboxdctl restart"
```

### 4. Zimlet

```
su - zimbra -c "zmzimletctl deploy /path/to/jt_zbr_pmg.zip"
```
`zmzimletctl deploy` 會自動在 `default` COS 啟用 zimlet。若只要開放給特定使用者：
```
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +jt_zbr_pmg"
su - zimbra -c "zmprov mc <cos> +zimbraZimletAvailableZimlets +jt_zbr_pmg"
su - zimbra -c "zmprov fc zimlet"
```
未啟用此 zimlet 的帳號，extension 會拒絕其請求。

## 升級

- **PMG**：再執行一次 `pmg/install.sh`。設定檔與已登記的金鑰會保留。
- **Extension**：替換 jar 後重新啟動 mailboxd。設定檔的修改不需要重新啟動即可生效。
- **Zimlet**：以 `zmzimletctl deploy` 部署新的 zip，然後再執行一次上面的 COS 指令（部署時會再次於 `default` COS 啟用）。

## 移除

- Zimbra：`zmzimletctl undeploy jt_zbr_pmg`，刪除 `/opt/zimbra/lib/ext/jt-zbr-pmg/` 後重新啟動 mailboxd。
- PMG：`pmg/uninstall.sh`。`/etc/jt-zbr-pmg/` 與 `/var/lib/jt-zbr-pmg/` 會保留，不需要時請自行刪除。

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

## 授權

[GNU Affero General Public License v3.0](../../LICENSE)（AGPL-3.0-only）。
依 AGPL-3.0 第 13 條的要求，「Proxmox MG」頁籤與 Zimlet 面板項目都附有連到本原始碼的連結。若您修改後提供給其他使用者使用，請讓這個連結指向您修改後的原始碼。

## 免責聲明

本專案與 Synacor, Inc.（Zimbra）及 Proxmox Server Solutions GmbH 無任何關聯，亦未獲其背書。Zimbra 與 Proxmox 為各自所有者的商標。使用風險請自行承擔，並請先在非正式環境測試。
