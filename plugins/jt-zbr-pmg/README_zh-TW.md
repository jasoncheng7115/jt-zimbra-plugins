# jt-zbr-pmg v1.1.10

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[jt-zimbra-plugins](../../README_zh-TW.md) 的外掛之一。

**網站：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-pmg/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-pmg/zh-TW.html)：功能介紹、畫面截圖與安裝指令。

把 **Proxmox Mail Gateway (PMG)** 整合進 **Zimbra 網頁版 (Classic 與 Modern)**。使用者不必離開 Zimbra、也不必再登入一次 PMG，就能管理自己的垃圾郵件隔離區、查看郵件被判定的原因，並信任或封鎖寄件者。

## 功能

- **「Proxmox MG」分頁**：在 Zimbra 內嵌 PMG 原生的隔離區頁面，單一登入。
  - 不必再登入一次。PMG 隔離區的認證方式可以維持 `ldap`，垃圾郵件報告信中不含任何登入憑證。
  - 登入 Zimbra 後即在背景載入，切換到分頁時立即可用；認證期間會顯示進度畫面。
  - **PMG 自動帶入使用者的語言與主題**：Zimbra 的介面語言 (英文、繁體中文、日文) 與淺色/深色外觀會傳給 PMG；在 Modern 網頁版切換淺色/深色時，PMG 也會跟著切換。
  - 分頁上會顯示自上次開啟後，隔離區新增的郵件數量。
  - 登出 Zimbra 時也會一併登出 PMG (關閉或重新整理瀏覽器分頁時也是)。
- **讀信時顯示判定資訊列**：經過 PMG 的郵件會顯示垃圾郵件等級 (可疑以上一併顯示分數；正常、可疑、垃圾郵件的分界依 PMG 實際啟用的規則)、SPF 結果、寄件伺服器 (只顯示名稱，點一下顯示完整寄件路徑：每一站的寄件主機、反解名稱、IP、收件主機、協定、時間與延遲)、PMG 加上的主旨標記，並可展開查看所有命中的規則。在新視窗開啟的郵件也會顯示。
  只有真的經過 PMG 的郵件才會顯示 (Zimbra 之外第一台交信過來的伺服器必須是 PMG)，而且每個 PMG 標頭在郵件中只能出現一次；寄件者自行寫進郵件的標頭不會產生資訊列。
- **信任/封鎖寄件者**：可將寄件者或整個網域加入使用者自己在 PMG 的允許名單或封鎖清單。操作方式有三種：判定資訊列上的按鈕、郵件清單右鍵選單 (**Proxmox MG**)，或把郵件拖曳到 Zimlet 面板的「Proxmox MG」。
  - 每個動作都會先確認，預設停在「取消」，誤按也不會變更。
  - 判定資訊列會顯示寄件者或其網域是否已信任或已封鎖，按鈕也會變成「**取消信任**」、「**解除封鎖**」。地址要從一份清單移到另一份時，確認視窗會說明。
- **Classic 與 Modern 網頁版**：同一支安裝程式。在 Modern 網頁版，「Proxmox MG」分頁在「郵件」旁邊，判定資訊列在信件內文上方，信件「更多」選單裡有 **Proxmox MG**。Modern 的部分只會安裝在有 Modern 網頁版的伺服器 (Network Edition)；Open Source Edition 只裝 Classic 的部分。
- **管理主控台頁面** (首頁 > 設定 > jt-zbr-pmg，全域管理員)：狀態檢查清單 (每個問題都附修正方式)、Zimbra 端設定 (儲存前測試連線)、
  最近活動 (誰開啟了隔離區、誰信任或封鎖了哪個寄件者) 與異常使用。PMG 本身的安全設定只以唯讀顯示。
- **介面支援三種語言**：English、繁體中文、日本語。

## 畫面截圖

### Classic 網頁版

**「Proxmox MG」分頁：已登入狀態的個人 PMG 隔離區**

![「Proxmox MG」分頁：已登入狀態的個人 PMG 隔離區](docs/screenshots/quarantine-tab-zh_TW.png)

**正常郵件的判定資訊列，右側為信任/封鎖/封鎖網域**

![正常郵件的判定資訊列，右側為信任/封鎖/封鎖網域](docs/screenshots/verdict-clean-zh_TW.png)

**判定資訊列，已展開詳細規則：這封仿冒國稅局的信 PMG 給 0 分，PMG 規則在主旨加上的「疑似詐騙」標記也會顯示**

![判定資訊列，已展開詳細規則：這封仿冒國稅局的信 PMG 給 0 分，PMG 規則在主旨加上的「疑似詐騙」標記也會顯示](docs/screenshots/verdict-details-zh_TW.png)

**郵件清單右鍵選單 → Proxmox MG**

![郵件清單右鍵選單 → Proxmox MG](docs/screenshots/context-menu-zh_TW.png)

### Modern 網頁版

**Modern 網頁版：「郵件」旁的「Proxmox MG」分頁，已登入**

![Modern 網頁版：「郵件」旁的「Proxmox MG」分頁，已登入](docs/screenshots/modern-quarantine-tab-zh_TW.png)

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
             └─ PMG REST API :8006，使用該使用者自己的 ticket → 隔離區數量、允許清單/封鎖清單
iframe ─▶ PMG :8007 /sso?c=<一次性代碼> → PMG 設定登入 cookie → 已登入狀態的原生隔離區頁面
```

這個整合在 PMG 中的權限不超過使用者本人：它只能簽發隔離區使用者 (`quser`) 的 ticket，所有名單與隔離區操作都透過 PMG REST API、以使用者自己的 ticket 進行。
每台 Zimbra 伺服器都綁定自己的郵件網域：PMG 只為該伺服器登記過的網域中的地址登入 (見 [各台 Zimbra 伺服器的網域](#各台-zimbra-伺服器的網域))。

## 系統需求

| 元件 | 版本 |
|---|---|
| Zimbra Collaboration | 10.1 (Classic 網頁版；Network Edition 另有 Modern 網頁版)。已在 Open Source Edition (OSE) 10.1.21 與 Network Edition (NE) 10.1.21、10.1.22、10.1.23 (Modern UI 5.0.0) 測試。 |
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

#### Zimbra 10.1.23 的 Modern 網頁版：Content Security Policy

Zimbra 10.1.23 的 Modern 網頁版會送出 Content Security Policy (全域設定 `zimbraReverseProxyModernCSP` = `enforce`，政策內容在 `zimbraReverseProxyModernCSPPolicy`)。預設的 `frame-src 'self'` 會封鎖 **Proxmox MG** 分頁內的 PMG 隔離區頁面；分頁本身與閱讀窗格的判定資訊列仍可正常使用。Classic 網頁版不受影響。從 1.1.4 起，分頁會偵測到這種情況，改為提供「在新分頁開啟隔離區」按鈕 (在 Modern 網頁版之外的 `/service/extension/jt-zbr-pmg/tab` 登入 PMG)；依下列方式設定後，隔離區會再次直接顯示在分頁內。

請把分頁用到的**兩個** PMG 位址都加到 `frame-src`：連接埠 8007 的一次性登入轉址 (`sso.baseUrl`) 與連接埠 8006 的隔離區頁面 (PMG 的 `redirect_url`)。另外把連接埠 8007 的位址也加到 `connect-src`，離開 Zimbra 時才會在該瀏覽器一併登出 PMG。政策的其他部分維持不變。以 zimbra 使用者 (`su - zimbra`) 執行：

```
zmprov gcf zimbraReverseProxyModernCSPPolicy               # 讀取目前的政策
zmprov mcf zimbraReverseProxyModernCSPPolicy "<政策>"      # 設定修改後的完整政策
zmproxyctl restart                                         # 每台 proxy 伺服器都要執行
```

政策中只改這兩個部分，其他部分原樣保留：

- `frame-src 'self'` 改成 `frame-src 'self' https://pmg.example.com:8007 https://pmg.example.com:8006`
- `connect-src 'self'` 改成 `connect-src 'self' https://pmg.example.com:8007`

這個政策也可以依網域設定 (讀取：`zmprov gd example.com zimbraReverseProxyModernCSPPolicy`，設定：`zmprov md example.com zimbraReverseProxyModernCSPPolicy "<政策>"`)；有自己政策的網域也要做同樣的修改。之後請使用者重新載入網頁版。從 1.1.10 起，缺少位址時，管理主控台中本外掛的狀態頁會提出警告。

## 安裝

每台主機兩行指令：下載安裝程式、執行。安裝程式會自動判斷是在 PMG 還是 Zimbra 上執行，下載同版本的預先建置安裝包，並在安裝前核對 SHA-256。
請以 **root** 執行。範例：Zimbra `mail.example.com` (192.0.2.10)、PMG `pmg.example.com`。

**1. 在 PMG 主機上**
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v1.1.10/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --zimbra 192.0.2.10
```
安裝 PMG 端元件、執行 `jt-zbr-pmg check` (見 [PMG 上的前提條件](#pmg-上的前提條件))，並印出第 2 步要執行的完整指令，其中含一次性 token (1 小時內有效)。

**2. 在 Zimbra 伺服器上**：貼上第 1 步印出的指令，例如：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v1.1.10/jt-zbr-pmg-install.sh
printf '%s\n' <token> | bash jt-zbr-pmg-install.sh --pmg pmg.example.com --token - --pmg-fp <指紋> --all-cos
```
會先以指紋 (`--pmg-fp`) 核對 PMG 的憑證，再產生這台伺服器的金鑰 (私鑰不會離開這台伺服器)、以 token 向 PMG 登記 (連同這台伺服器的郵件網域)、安裝 extension 與 zimlet、在所有 COS 啟用 zimlet (或只啟用 `--cos <名稱>`)，並在重新啟動 mailboxd 前先詢問 (webmail、IMAP 與 ActiveSync 會中斷一到兩分鐘)。

**3. 使用者**以 **F5/Ctrl+R/Cmd+R** 重新整理網頁版 (或登出再登入) 後，就會看到「**Proxmox MG**」分頁。強制重新載入 (Ctrl+Shift+R) 可能仍顯示舊頁面。某些帳號看不到分頁時，見[使用者看不到外掛](#使用者看不到外掛)。

選項：`--clients <網段,...>` (PMG：允許使用瀏覽器登入的網段，預設為私有網段)、`--url <隔離區網址>` (PMG)、`--pmg-fp <sha256>` (Zimbra：PMG 憑證指紋)、`--cos <名稱>` (可重複)、`--yes` (不詢問直接重新啟動)、`--no-restart`、`--package <檔案>` (使用已下載的安裝包，例如無法連上網際網路時)、`--no-modern` (Zimbra：只裝 Classic 網頁版)、`--domains <網域,...>` (Zimbra：要向 PMG 登記的網域，見下方說明)。
一次性 token 只從標準輸入讀取 (`--token -`，與印出的指令相同)，因此不會出現在程序清單或 shell 歷史記錄中。

**多台 Zimbra 伺服器**：在 PMG 上用 `--zimbra 192.0.2.10,192.0.2.11`，會為每台伺服器各印出一行指令，各有自己的一次性 token。之後再加的伺服器：用 `--zimbra <位址>` 再執行一次 PMG 端安裝程式 (會加入位址並印出新的指令)。

### 各台 Zimbra 伺服器的網域

只有地址，以及它在 PMG LDAP 設定檔中所屬的隔離區地址，都屬於 PMG 的轉送網域，**而且**在提出要求的那台 Zimbra 伺服器的網域清單中，PMG 才會讓使用者登入。安裝程式會送出這份清單：Zimbra 伺服器上的所有網域 (`zmprov gad`，包含別名網域)，或以 `--domains a.example,b.example` 指定的網域。之後每次執行安裝程式 (升級、重新執行) 都會再送一次目前的清單。

PMG 不會直接相信這份清單。只有 PMG 自己會把該網域的郵件送到這台伺服器的位址時 (PMG 管理介面 → Mail Proxy → Transports，或預設的轉送主機)，**而且**沒有其他已登記的伺服器擁有該網域，才會只憑伺服器金鑰加入：多台伺服器共用位址時，只看轉送路徑無法判斷網域屬於誰。其他網域都需要 PMG 管理員給的一次性 token 或管理指令，登記時的 token 則涵蓋當時送出的網域。使用 token 時，PMG 會送到這台伺服器的網域會與原本擁有它的伺服器共用；PMG 不會送到這台伺服器的網域，則會從其他伺服器的清單中移除。目前已經共用的網域維持共用。沒有清單的伺服器沒有任何網域 (例外：1.0 之前登記的伺服器，見[升級](#升級))。

- **之後在 Zimbra 新增網域**：在那台 Zimbra 伺服器上以 root 執行 (不需下載、不需重新啟動)：
  ```
  bash jt-zbr-pmg-install.sh --sync-domains
  ```
  在這之前，該網域的使用者在 Proxmox MG 分頁會看到「此 Zimbra 伺服器尚未在 Proxmox Mail Gateway 登記您的郵件網域」，`mailbox.log` 也會寫出要執行的指令。
- **其他伺服器已擁有，或 PMG 不會送到這台伺服器的網域** (例如多台信箱伺服器共用一台 Zimbra MTA，或 Transport 設定的主機名稱解析到其他位址)，要有管理員同意才會加入：在 PMG 執行 `jt-zbr-pmg token`，再於 Zimbra 執行 `printf '%s\n' <token> | bash jt-zbr-pmg-install.sh --sync-domains --token -`。安裝程式會列出 PMG 沒有接受的網域。需要共用網域的信箱伺服器：在 PMG 執行 `jt-zbr-pmg domains <伺服器> add <網域>` (管理指令不會從其他伺服器移除網域)。
- 在 PMG 上，`jt-zbr-pmg domains` 列出所有清單；`jt-zbr-pmg domains <伺服器> set|add|remove <網域,...>` 修改其中一份。在 `/etc/jt-zbr-pmg/jt-zbr-pmg.conf` 設定 `domain_sync = token` 時，清單的任何變更都需要 token。
- 這份清單只限制登入 (隔離區 ticket)。哪些 Zimbra 伺服器可以連線，仍由 `api_allow` 與已登記的金鑰決定。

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
| 使用者瀏覽器信任的憑證 (PMG 管理介面 → Certificates：ACME/Let's Encrypt，或公司內部 CA) | 瀏覽器會在 Proxmox MG 分頁中開啟 PMG 的隔離區頁面與登入轉址；若是自簽憑證，該處會出現憑證錯誤 |

判定資訊列只會出現在加上標頭之後、**經過 PMG** 的郵件：外部寄來的信，以及從隔離區放行的信。內部信與寄件備份沒有 PMG 標頭，不會顯示。

### 使用者看不到外掛

帳號可以有自己的 zimlet 清單 (直接在帳號上設定 `zimbraZimletAvailableZimlets`，例如在管理主控台中設定)。這時 Zimbra 會改用這份清單，不再使用 COS 的清單，因此為 COS 啟用 zimlet (`--cos`、`--all-cos`) 不會影響這個帳號。zimlet 名稱：`jt_zbr_pmg` (Classic 網頁版) 與 `jt_zbr_pmg_modern` (Modern 網頁版，Network Edition)。

**1. 找出有自己清單的帳號**，並查看其中一個帳號的清單：

```
su - zimbra -c "zmprov sa '(zimbraZimletAvailableZimlets=*)'"                    # 有自己清單的帳號
su - zimbra -c "zmprov ga user@example.com zimbraZimletAvailableZimlets"         # 某個帳號的清單
```

`zmprov ga` 也會顯示從 COS 繼承的值；只有 `zmprov sa` 的搜尋結果能看出哪些帳號有自己的清單。帳號清單中若有 `-jt_zbr_pmg`，表示這個 zimlet 是刻意為這個帳號停用的，不要直接加回去。確定要讓使用者使用時，先移除這個值 (`-zimbraZimletAvailableZimlets -jt_zbr_pmg`，`-jt_zbr_pmg_modern` 也一樣)。

**2. 為單一帳號加入 zimlet**：只用於上面 `zmprov sa` 搜尋列出的帳號。沒有自己清單的帳號執行後，會得到只有這些值的清單，COS 的其他 zimlet 就看不到了。帳號原有的其他 zimlet 維持不變：

```
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_pmg"
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_pmg_modern"
```

**改為重設帳號的清單** (這個外掛不需要)：`su - zimbra -c "zmprov ma user@example.com zimbraZimletAvailableZimlets ''"` 會移除帳號自己的清單，讓帳號重新使用 COS 的清單。這會移除這個帳號**所有**個別的 zimlet 設定，包括刻意停用的 zimlet (`-名稱`)，之後帳號會取得 COS 的全部 zimlet。請先用 `zmprov ga` 查看清單，確定要這樣做才使用。

使用者重新載入網頁版後生效。

### Modern 網頁版：Zimbra 10.1.23 上所有 Modern zimlet 都無法啟動

Zimbra 10.1.23 把 Modern 網頁版升級為 Modern UI 5.0.0。Zimbra 自己的一些舊版 Modern zimlet (`zimbra-zimlet-nextcloud`、
`zm-x-zimlet-undosend`、`zimbra-zimlet-webex`、`zimbra-zimlet-eml-export`、`zimbra-zimlet-anyframe`) 在這一版無法啟動。
伺服器會把所有 Modern zimlet 合成一包載入，所以這時**所有** Modern zimlet 都不會啟動：jt-zbr-pmg 的不會，Zimbra 自己的 5.x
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

## 認證組合

**Zimbra 用 Active Directory 或 LDAP 登入，外掛能用嗎？可以。** 外掛不經手任何密碼：使用者登入 Zimbra 之後，外掛就知道是誰，不論密碼是 Zimbra 自己驗證、交給 AD/LDAP，還是透過 preauth/SAML 登入。您只需要決定一件事：**PMG** 要不要也讀取帳號資料 (PMG 管理介面 → Configuration → LDAP)：

| Zimbra 的登入方式 | PMG 要怎麼設 | 寄到使用者別名的垃圾信 | 直接開啟 PMG 隔離區 |
|---|---|---|---|
| Zimbra 自己管理密碼 | **建議：** LDAP 設定檔指向 Zimbra 的帳號資料 ([設定值](#pmg-ldap-設定檔)) | 在本人的隔離區 | 用 Zimbra 密碼 |
| 公司的 AD/LDAP | **建議：** LDAP 設定檔指向同一台 AD/LDAP ([設定值](#pmg-ldap-設定檔)) | 在本人的隔離區 (別名要登記在 AD) | 用 AD 密碼，到處同一組密碼 |
| 都可以 | **最簡單：** 不設定 | 每個地址各有自己的隔離區 | 不行，隔離區只能從 Zimbra 開啟 |

不論哪一種，Proxmox MG 分頁、新郵件數量、信任/封鎖都照常使用。

- *別名*：送到同一個信箱的其他地址，例如業務人員的 `sales@example.com`。
- *直接開啟 PMG*：不經過 Zimbra，例如點 PMG 每天寄出的垃圾郵件報告信裡的連結。

**要避免的兩種設定**

- **Zimbra 用 AD 登入，PMG 卻讀 Zimbra 的帳號資料。** 使用者直接開啟 PMG 時，AD 密碼不能用，反而是 Zimbra 裡殘留的舊密碼可以登入。如果一定要這樣設，請清掉舊密碼：`zmprov ma user@example.com userPassword ""` (實測：AD 登入與外掛照常運作)。
- **同一個地址同時在兩筆 LDAP 設定檔裡** (例如 Zimbra 與 AD)。使用者直接開啟 PMG 時，PMG 每次登入隨機挑一筆設定檔驗密碼，所以有時要用這組密碼、有時要用另一組。`jt-zbr-pmg check` 會以 [INFO] 提示 (帳號同時存在於多台 Zimbra 伺服器時這是正常的)。

### 實測組合

jt-zbr-pmg 對應登入中 Zimbra 帳號的方式：PMG 的 LDAP 設定檔有這個地址時，用該帳號的主要地址；否則直接用這個地址 (`user_lookup = auto`，預設；設為 `user_lookup = ldap` 時，所有 LDAP 設定檔都查不到的地址會被拒絕)。

實測過的組合 (Zimbra 10.1.21、PMG 9.1，以 Samba 擔任 Active Directory 與外部 LDAP 伺服器)：

| Zimbra 認證 | PMG LDAP 設定檔 | Proxmox MG 分頁、數字、信任/封鎖 | 合併別名 | 直接登入 PMG (不經 Zimbra) |
|---|---|---|---|---|
| 內建 | 無 | 可用 (看自己地址的隔離區) | 否 | 無法登入 |
| 內建 | Zimbra LDAP | 可用 | 是 | Zimbra 密碼 |
| 外部 AD/LDAP | 無 | 可用 (自己的地址) | 否 | 無法登入 |
| 外部 AD/LDAP | 同一台 AD/LDAP | 可用 | 是 (別名需在 AD 的 `proxyAddresses`/`mail`) | AD 密碼 |
| 外部 AD/LDAP | 同一台 AD，但該使用者在 AD 沒有 `mail` 屬性 | `user_lookup = auto` 可用 (自己的地址)；`ldap` 會拒絕 | 否 | 無法登入 |
| 外部 AD/LDAP | Zimbra LDAP | 可用 | 是 | ⚠️ AD 密碼**不行**，但仍留在 Zimbra LDAP 的**舊本機密碼可以** |
| 任何 | Zimbra LDAP **和** AD，地址重疊 | 可用 (jt-zbr-pmg 依固定順序) | 是 | ⚠️ PMG 每次登入隨機挑一個設定檔驗密碼；`jt-zbr-pmg check` 會以 [INFO] 提示 |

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
每次在 Zimbra 伺服器上執行，也會把網域清單再送給 PMG 一次。

**從 0.x 升級到 1.0**
- 先升級 PMG。安裝程式會把 0.x 共用的 socket 換成每個連接埠各一個 (`jt-zbr-pmg-sso.socket` 8007、`jt-zbr-pmg-api.socket` 8008)。
- 升級後，請在 PMG 執行 `jt-zbr-pmg list`，查看是否有顯示為「legacy」的伺服器 (見下一項)，並為每一台建立清單：在該 Zimbra 伺服器以 `--sync-domains` 執行安裝程式，或在 PMG 執行 `jt-zbr-pmg domains <伺服器> set <網域,...>`。
- 以 0.x 登記的 Zimbra 伺服器還沒有網域清單。之後的版本會在 PMG 端升級時將它們標記一次為「legacy」(`jt-zbr-pmg list`、`domains` 與 `check` 都會顯示)；之後才登記的伺服器，或清單遺失的伺服器不會被標記，也就沒有任何網域。在有標記的伺服器執行 1.0 安裝程式之前，它們仍可用於所有轉送網域 (PMG 會在 syslog 寫入警告，`jt-zbr-pmg check` 也會顯示；設定 `legacy_all_domains = no` 可關閉)。1.0 安裝程式執行時會送出該伺服器的網域，PMG 接受會送到該伺服器位址的網域，之後清單就開始生效。升級 Zimbra 伺服器之前，請先在 PMG 確認每個網域都轉送到它的 Zimbra 伺服器 (管理介面 → Mail Proxy → Transports)；轉送到其他位址的網域，請以 token 執行 Zimbra 安裝程式 (`printf '%s\n' <token> | bash jt-zbr-pmg-install.sh --token -`)，或之後以 `jt-zbr-pmg domains <伺服器> add <網域>` 加入。最後用 `jt-zbr-pmg domains` 確認結果。
- 1.0 的 extension 需要重新啟動 mailboxd (安裝程式會詢問)。在那之前不會顯示判定資訊列，因為 zimlet 要向 extension 取得 PMG 的位址。

## 移除

先在每一台 Zimbra 伺服器上執行，最後在 PMG 主機上執行：
```
bash jt-zbr-pmg-install.sh --uninstall           # 加上 --purge 會一併刪除設定與金鑰
```
在 Zimbra 上會移除 zimlet (所有 COS) 與 extension、在 PMG 註銷這台伺服器的金鑰，並在重新啟動 mailboxd 前詢問。在 PMG 上會移除程式與 systemd unit。

沒有加 `--purge` 時，下列項目會保留，供日後重新安裝：Zimbra 上的 `/opt/zimbra/conf/jt-zbr-pmg` (設定與金鑰)；PMG 上的 `/etc/jt-zbr-pmg` (設定)、`/var/lib/jt-zbr-pmg` (沒有先移除的 Zimbra 伺服器所登記的金鑰與網域清單)，以及 PMG 規則中的 `X-PMG-Spam-Info` 標頭動作。在 PMG 加上 `--purge` 會一併刪除這些項目，包括標頭動作 (以及安裝程式建立的「jt-zbr-pmg Spam Info」規則)；PMG 的其他設定不受影響。

## 設定

### 管理主控台

首頁 > 設定 > **jt-zbr-pmg** (只限全域管理員；安裝後重新載入主控台)。四個分頁：

| 分頁 | 內容 |
|---|---|
| 狀態 | 這台信箱伺服器看到的情況，每一行都附修正方式：PMG 整合 API (8008) 與 REST API (8006) 是否連得到、登入連接埠、PMG 端版本、用戶端憑證 (剩幾天、下次自動更換、PMG 是否接受它的有效期)、PMG 為這台伺服器登入的網域與那裡缺少的 Zimbra 網域、判定資訊列需要的 PMG 標頭規則、SPF、PMG 的憑證、啟用 zimlet 的服務類別 (COS)、設定同步。下方：PMG 本身的設定 (唯讀) |
| 設定 | `config.properties` 中 Zimbra 端的設定 (見下表)，嚴格檢查，儲存前先對 PMG 測試連線 |
| 最近活動 | 這台伺服器最近 200 筆動作：誰登入隔離區、誰信任、封鎖、取消信任或解除封鎖了哪個寄件者。不記錄郵件內容。保存在記憶體中 |
| 異常使用 | 被拒絕的請求、達到頻率限制、PMG 拒絕的登入、被拒絕的主控台呼叫 (也寫入系統記錄) |

**設定存放在哪裡。** 每台信箱伺服器的 `config.properties` 仍是擴充套件實際讀取的檔案。主控台把共用的值 (PMG 網址、逾時、
用戶端憑證有效期與更換時間、`pmg.relays`、`zimbra.hosts`) 存在 LDAP，與 jt-zbr-ai、jt-zbr-doc 相同；每一台裝了 jt-zbr-pmg
的信箱伺服器會在一分鐘內寫進自己的檔案 (以 zimbra 身分原子性寫入，保留權限)，並寫一行系統記錄。`zimbra.relays` 與
`zimbra.amavisPorts` 描述郵件如何送到某一台伺服器，只儲存在你使用的主控台所在的伺服器 (其他伺服器請開啟那台伺服器的
管理主控台)。手動修改檔案的值會保留到下次在主控台儲存。用戶端金鑰、它的密碼檔與 `zimlet.name` 無法在主控台變更。

**PMG 的安全設定留在 PMG。** 允許清單、頻率限制、網域清單、LDAP 設定檔與金鑰只能在 PMG 上以 root 用 `jt-zbr-pmg` 或
`/etc/jt-zbr-pmg/jt-zbr-pmg.conf` 變更。主控台透過唯讀呼叫 (`/api/v1/status`，雙向 TLS，只有呼叫端伺服器自己的金鑰與網域，
不含機密) 顯示它們，所以 Zimbra 管理員無法放寬 PMG 的安全設定。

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
| `rate_refused` | `120` | 每台 Zimbra 伺服器每分鐘因地址或網域而被拒絕的請求中，逐筆記錄的上限；超過時只記錄一行說明。這些請求不計入帳號的次數 |
| `rate_rotate` | `5` | 每個用戶端每天的金鑰輪替上限 |
| `rotate_overlap` | `7` | 金鑰輪替後，舊金鑰繼續有效的天數 |
| `max_cert_days` | `400` | 輪替時接受的用戶端憑證最長效期 |
| `allowed_domains` | 空白 | 限定這些網域；空白表示 PMG 的所有轉送網域 |
| `user_lookup` | `auto` | `auto`：PMG 的 LDAP 設定檔有這個地址時用該帳號的主要地址，否則直接用這個地址；`ldap`：只用 LDAP 設定檔 |
| `ldap_profiles` | 空白 | 要使用的 LDAP 設定檔及順序；空白表示所有啟用的設定檔，依名稱排序 |
| `domain_sync` | `auto` | `auto`：PMG 會把該網域送到伺服器的位址，而且沒有其他伺服器擁有該網域時，Zimbra 伺服器可以只憑金鑰加入該網域，其他網域需要一次性 token；`token`：清單的任何變更都需要一次性 token 或管理指令 |
| `legacy_all_domains` | `yes` | 標記為「legacy」的伺服器 (1.0 之前登記、沒有網域清單)：`yes` 在第一份清單之前可用所有轉送網域，`no` 不可用任何網域。其他沒有清單的伺服器不可用任何網域 |

修改 `sso_allow` 或 `api_allow` 後，請執行 `jt-zbr-pmg apply-allow`：它會把允許清單也寫進兩個 systemd socket (`IPAddressDeny=any` 與 `IPAddressAllow=`)。在 LXC 容器中 systemd 無法套用這些設定，此時由程式本身的檢查與防火牆負責。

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
| `pmg.relays` | 空白 | PMG 送信給 Zimbra 時使用的位址 (判定資訊列的檢查)；空白表示 `pmg.api.url` 的主機。PMG 叢集或 PMG 從其他位址送信時請設定 |
| `zimbra.hosts` | 空白 | 其他會寫入 `Received` 標頭的 Zimbra 伺服器主機名稱 (判定資訊列的檢查)；這台伺服器與所有 Zimbra MTA 伺服器已自動包含 |
| `zimbra.relays` | 空白 | 受信任的上游 Zimbra MTA 主機名稱 (這台伺服器的郵件經由另一台 Zimbra 伺服器轉來時)，與 `Received` 標頭中的寫法相同 |
| `zimbra.amavisPorts` | `10026,10032` | `Received` 標頭中 Zimbra 的 amavis 連接埠；第一個是接收外部郵件的連接埠 |

### 指令列

安裝程式設定的項目，都可以用 root 在指令列查看與變更。

**PMG 主機**：程式 `jt-zbr-pmg` (位於 `/usr/local/sbin`)

| 指令 | 用途 |
|---|---|
| `jt-zbr-pmg check` | 檢查安裝狀態：socket、允許清單、已登記的 Zimbra 伺服器與其金鑰效期及網域清單、轉送網域、LDAP 設定檔、判定資訊列需要的標頭規則、TLS 憑證、SPF。有必須修正的問題時結束代碼為 1 |
| `jt-zbr-pmg list` | 已登記的 Zimbra 伺服器：名稱、金鑰指紋 (SHA-256)、有效期限、舊金鑰何時停用、網域數量 |
| `jt-zbr-pmg token [--ttl=秒數]` | 產生一次性代碼 (預設一小時)，用於登記另一台 Zimbra 伺服器，或加入已屬於另一台伺服器的網域；搭配安裝程式的 `--token -` |
| `jt-zbr-pmg domains [<伺服器> [set\|add\|remove <網域,...>]]` | 列出已登記 Zimbra 伺服器的網域清單，或修改其中一份 |
| `jt-zbr-pmg revoke <指紋\|名稱>` | 移除某台 Zimbra 伺服器的金鑰 (沒有剩下金鑰時也刪除其網域清單)，該伺服器之後無法再呼叫 PMG。它尚未使用的一次性代碼會失效；PMG 已簽發的 ticket 在到期 (2 小時) 之前仍然有效 |
| `jt-zbr-pmg apply-allow` | 把 `sso_allow`、`api_allow` 寫進 systemd socket，作為位址篩選 |
| `jt-zbr-pmg add-header` | 在 PMG 設定 `X-SPAM-LEVEL` 的進站規則加上 `X-PMG-Spam-Info` (沒有這種規則時會新增一條)，只會新增、不會刪除。Zimbra 的防垃圾郵件功能會移除 `X-Spam-*` 標頭時需要 |
| `jt-zbr-pmg remove-header` | 移除 `add-header` 建立的項目 (安裝程式的 `--uninstall --purge` 會執行) |
| `jt-zbr-pmg version` | 程式版本 |

會變更設定的指令都會記錄到 syslog (tag `jt-zbr-pmg`)。

`/etc/jt-zbr-pmg/jt-zbr-pmg.conf` 在每個連線都會重新讀取 (systemd 每個連線啟動一個短暫的程序)，所以修改後從下一個請求開始生效，不需要重新啟動 (修改允許清單後，還要執行 `jt-zbr-pmg apply-allow`)。改完請執行 `jt-zbr-pmg check`。兩個連接埠也設定在 systemd 的 socket 單元裡，程式以 `api_port` 分辨 API 與 SSO 連線。要變更 `sso_port` 或 `api_port` 時，設定檔與 socket 要一起改：
```
systemctl edit jt-zbr-pmg-sso.socket    # [Socket]  ListenStream=  ListenStream=9007
systemctl edit jt-zbr-pmg-api.socket    # [Socket]  ListenStream=  ListenStream=9008
systemctl restart jt-zbr-pmg-sso.socket jt-zbr-pmg-api.socket
```
接著再修改每台 Zimbra 伺服器的 `sso.baseUrl` 與 `pmg.api.url`。

**Zimbra 伺服器**

- `/opt/zimbra/conf/jt-zbr-pmg/config.properties` 屬於 zimbra 使用者，請以 zimbra 身分編輯，例如 `su - zimbra -c 'vi /opt/zimbra/conf/jt-zbr-pmg/config.properties'`。檔案變更後 extension 會自動重新讀取，不需要重新啟動 mailboxd。
- 哪些使用者可以用這個外掛，依 COS 設定。可以再執行一次安裝程式並加上 `--cos <名稱>` (可重複) 或 `--all-cos`，指定的 COS 會取代原本的選擇。也可以用 `zmprov`：
  ```
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets +jt_zbr_pmg"           # Classic 網頁版
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets +jt_zbr_pmg_modern"    # Modern 網頁版 (Network Edition)
  su - zimbra -c "zmprov mc sales -zimbraZimletAvailableZimlets +jt_zbr_pmg"           # 從 COS 移除：兩個 zimlet
  su - zimbra -c "zmprov mc sales -zimbraZimletAvailableZimlets +jt_zbr_pmg_modern"    #   都要移除 (或它們的 ! 形式)
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets -jt_zbr_pmg"           # 或直接封鎖：「-jt_zbr_pmg」兩者都撤銷
  ```
  要撤銷這個外掛，請移除**兩個** zimlet，或設定 `-jt_zbr_pmg`：Classic zimlet 已啟用 (`+` 或 `!`) 時，或 Modern zimlet 已啟用、
  且 Classic zimlet 沒有設為 `-` 時，擴充元件就會讓使用者登入 PMG。帳號自己的清單也適用相同的規則。使用者重新載入網頁版後生效。有自己 zimlet 清單的帳號不會使用 COS 的清單，見[使用者看不到外掛](#使用者看不到外掛)。

## 安全性

- **防火牆**：PMG 上的 8007、8008 埠只給您的 Zimbra 伺服器與使用者網段使用，請在防火牆封鎖來自網際網路的連線。程式本身也會檢查允許清單，但防火牆能更早攔住不該來的連線。
- Zimbra 與 PMG 之間**不使用 SSH，也不儲存任何密碼**。兩台伺服器以雙向 TLS 的 HTTPS 溝通。
- PMG 以**指紋固定**用戶端金鑰，並限制來源位址。過程中不使用憑證機構 (CA)，因此也不存在可能被濫用的 CA 金鑰。
- **自動輪替金鑰**：用戶端憑證到期前 30 天，extension 會在 Zimbra 伺服器上產生新金鑰，並以目前的金鑰向 PMG 登記；舊金鑰在 PMG 上繼續有效 7 天。隨時可以用 `jt-zbr-pmg revoke <名稱>` 撤銷某台伺服器；同時進行中的輪替不會讓它恢復。
- **撤銷無法做到的事**：PMG 的隔離區 ticket 是簽章而不是儲存的，因此 PMG 無法收回單一 ticket。伺服器被撤銷或失去某個網域之後，拿不到新的 ticket，尚未使用的一次性代碼也會被拒絕；但已經簽發的 ticket (包括已登入的瀏覽器中的登入 cookie) 在到期之前仍然有效，也就是簽發後 2 小時。Zimbra 端會在設定或金鑰變更時，以及 PMG 回應伺服器未登記或網域不被接受時，捨棄自己保留的 ticket。
- **最小權限**：只能簽發隔離區使用者的 ticket，地址必須屬於 PMG 的轉送網域，而且在提出要求的 Zimbra 伺服器的網域清單中，並且只能是該伺服器上目前登入的帳號。沒有 PMG 管理員給的一次性 token，Zimbra 伺服器無法加入已屬於另一台已登記伺服器的網域。PMG 的 ticket 簽章金鑰不會離開 PMG。
- **瀏覽器**：只會拿到 30 秒內有效、只能使用一次的代碼。每次呼叫 extension 都需要有效的 Zimbra 工作階段與 CSRF token；管理員代登入 (「檢視郵件」) 的工作階段會被拒絕。會連到 PMG 的呼叫有每個帳號的次數上限 (登入每分鐘 10 次、其他 60 次；zimlet 每次載入頁面時讀取一次的頁面資訊為 30 次)；超過 4 KB 的請求內容會被拒絕。
- **登出**：登出 Zimbra 時，瀏覽器中 PMG 的登入 cookie 會被清除 (8007 埠的 `POST /logout`；一般的連結無法讓人登出)。
- **內嵌的 PMG 頁面**：框架內可以執行 PMG 自己的程式、表單、彈出視窗與下載，但不能讓 Zimbra 頁面跳轉。
- **判定資訊列**：只對經過 PMG 的郵件顯示。最新的幾個 `Received` 標頭必須符合 Zimbra 自己寫入的格式：LMTP 投遞，接著是 Zimbra MTA 自己的幾站 (來自 127.0.0.1 的 Postfix、`zimbra.amavisPorts` 中連接埠的 amavis，每個連接埠一次)，在收信用的 amavis 那一站正下方，必須是 PMG 位址送到 Zimbra MTA 的那一站，或是受信任的上游 Zimbra MTA (`zimbra.relays`) 送來的那一站，之後再以同樣規則檢查上游伺服器自己的幾站。`X-PMG-Spam-Info` 必須剛好出現一次 (有這個標頭時不使用 `X-SPAM-LEVEL`)。標頭內容以文字顯示，解析前先截到固定長度。無法從標頭分辨的情況：信箱擁有者，或對擁有者共用資料夾有寫入權限的人，直接放進去的郵件 (IMAP 上傳、匯入) 若複製了這些標頭；以及本機寄出的郵件不經過收信用 amavis 連接埠的伺服器上，在本機送出的那一站下方偽造的收信站。
- **PMG 上的執行隔離**：每個連線一個短暫的程序，不具任何 Linux capability，除了自己的狀態目錄外檔案系統皆為唯讀，並限制系統呼叫；每個連接埠各有一個 socket 與自己的連線上限，所有連線合計的 CPU、記憶體與程序數也有上限，在 LXC 容器之外還會把允許清單設成 systemd 的位址篩選。
- **稽核記錄**：PMG 會把每一次請求、拒絕、登記與金鑰輪替記錄到 syslog (tag `jt-zbr-pmg`；拒絕次數每分鐘超過 `rate_refused` 時，超過的部分只記錄摘要)；Zimbra 則記錄在 `mailbox.log` (前綴 `jt-zbr-pmg:`)，設定變更 (管理員、變更前後的值) 與異常使用也會寫入系統記錄 (tag `jt-zbr-pmg`)。
- **管理主控台頁面**：只限管理連接埠、只限全域管理員 (拒絕委派管理員與代理登入的工作階段)，需要 CSRF 權杖與標記標頭，伺服器會再檢查每個值；資料一律以文字顯示。它無法變更 PMG 的設定。
- **主控台設定加上簽章**：共用設定存在 LDAP，是管理 zimlet 的設定，而 Zimbra 的 ConfigureZimletRequest 允許任何委派管理員不經過主控台頁面就取代這份設定。因此主控台儲存時加上簽章 (HMAC-SHA256，金鑰由 `zimbraAuthTokenKey` 衍生，Zimbra 對委派管理員回傳的這個值是空的)；信箱伺服器只套用簽章正確、而且不比已套用版本舊的設定，否則維持自己的 `config.properties`，並記錄為異常使用 (`settings_rejected`，高)。儲存的內容在解析之前會先限制大小與巢狀深度。每次連線測試都寫入系統記錄 (`connection_test`)。
- **安裝程式**：核對安裝包的 SHA-256；在 zimbra 擁有的目錄中只以 zimbra 身分寫入，並拒絕符號連結；擴充程式目錄屬於 root；從 LDAP 取得的 COS 名稱與網域、主機名稱及設定檔中的值先驗證再使用；用伺服器金鑰呼叫 PMG 時，金鑰與密碼以 zimbra 身分讀進只有 root 能存取的暫存目錄 (先檢查密碼格式)，curl 以 root 執行，任何機密都不會交給 zimbra 的程序；伺服器回應印出前會去除控制字元；一次性 token 只從標準輸入讀取。
- **每一版的驗證與測試**：測試主機 (Zimbra、PMG、Samba AD) 上的認證組合測試 (Zimbra 內建、外部 LDAP、AD 與 PMG LDAP 設定檔的各種組合)；惡意郵件標頭的 XSS 測試；原始碼掃描 (Semgrep、SpotBugs 加 FindSecBugs、ShellCheck、Zimbra 伺服器端編譯所需的 ES3 語法檢查)；正規表示式壓力測試；GitHub 上每次變更由 CodeQL 掃描；每一版都經過獨立的資安審查，並先安裝在正式環境驗證後才發佈。

## 限制

- Modern 網頁版是 Zimbra Network Edition 的功能；Open Source Edition 只使用 Classic 網頁版。
- Zimbra NE 10.1.23 將 Modern 網頁版改為 Modern UI 5.0.0。Modern 部分已在 NE 10.1.23 (Modern UI 5.0.0) 測試，10.1.22 的 Modern UI 4.x 也照常可用；Classic 網頁版不受影響。在 10.1.23 上有兩件事需要管理員處理：Zimbra 的 Content Security Policy 會封鎖 Proxmox MG 分頁內的 PMG 隔離區頁面，要把兩個 PMG 位址都加進去才會顯示 (見[Zimbra 10.1.23 的 Modern 網頁版：Content Security Policy](#zimbra-10123-的-modern-網頁版content-security-policy))；Zimbra 自己的一些舊版 Modern zimlet 會讓所有 Modern zimlet 都無法啟動 (見[Modern 網頁版：Zimbra 10.1.23 上所有 Modern zimlet 都無法啟動](#modern-網頁版zimbra-10123-上所有-modern-zimlet-都無法啟動))。
- Modern 網頁版沒有 Zimlet 面板，所以「把郵件拖曳到 Proxmox MG」只有 Classic 網頁版有。

## 從原始碼建置

只有開發時需要。`release.sh` 會把發行檔案建置到 `dist/release/` (安裝包、安裝程式、SHA256SUMS)。
需要 JDK 17，以及從 Zimbra 伺服器 (`/opt/zimbra/lib/jars/`) 複製到 `extension/lib-compile/` 的下列 jar；或直接在 Zimbra 伺服器上執行，此時 `extension/build.sh` 與 `zimlet-classic/build.sh` 會使用 Zimbra 內建的 JDK 與 jar：
`zimbrastore.jar`、`zimbracommon.jar`、`zimbrasoap.jar`、`zimbraclient.jar`、`javax.servlet-api-3.1.0.jar`、`json.jar`。
這些 jar 只用於編譯，不屬於本專案。

## 授權

[GNU Affero General Public License v3.0](../../LICENSE)(AGPL-3.0-only)。
依 AGPL-3.0 第 13 條的要求，「Proxmox MG」分頁與 Zimlet 面板項目都附有連到本原始碼的連結。若您修改後提供給其他使用者使用，請讓這個連結指向您修改後的原始碼。

## 免責聲明

本專案與 Synacor, Inc.(Zimbra) 及 Proxmox Server Solutions GmbH 無任何關聯，亦未獲其背書。Zimbra 與 Proxmox 為各自所有者的商標。使用風險請自行承擔，並請先在非正式環境測試。
