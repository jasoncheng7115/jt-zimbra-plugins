# jt-zbr-doc v0.1.1

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[jt-zimbra-plugins](../../README_zh-TW.md) 的一部分。

**網站：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-doc/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-doc/zh-TW.html)：功能介紹、畫面截圖與安裝指令。

**Zimbra 的線上文件**：在 **Classic 與 Modern 網頁版**中，直接檢視、編輯**公事包**與**郵件附件**裡的 Word、Excel、
PowerPoint 與 OpenDocument 檔案，由**你自己架設**的文件伺服器開啟。文件伺服器與 Zimbra 之間使用 WOPI 協定。
第一版支援 **OxOffice Online (OxOOL)**；連接文件伺服器的部分是獨立的一層，之後要加入其他文件伺服器時不必改動其他部分。

## 功能

- **公事包**：工具列與右鍵選單有「線上檢視」與「線上編輯」。每次存檔都會成為公事包裡的**新版本** (Zimbra 保留舊版本)，
  不會不留痕跡地覆蓋。
- **多人同時編輯**：開啟同一份公事包文件的人 (包含分享資料夾裡的文件)，都會進入同一台文件伺服器上的同一個編輯工作階段。
  依照 Zimbra 的分享權限：唯讀分享只能檢視；分享被收回後，下一次存檔會被拒絕。
- **郵件附件**：「線上檢視」 (唯讀) 與「存到公事包並編輯」：選擇公事包資料夾 (自己的，或有寫入權限的分享資料夾)，
  複本存進去後以編輯模式開啟。檔名已存在時自動加上「 (2)」「 (3)」等。
- **Classic 網頁版**：
  - 文件開在網頁版裡的 **Zimbra 分頁**，或開在**新的瀏覽器分頁**；預設位置由管理員設定，右鍵選單可以選另一種。
    可以同時開啟多份文件，每份各有自己的分頁。
  - **公事包閱讀窗格**以線上檢視器 (唯讀) 顯示支援的檔案，取代 Zimbra 內建的預覽；PDF (包含舊版本) 直接在窗格裡用 Zimbra 內建的 PDF 檢視器顯示，不再只有一個連結；圖片維持 Zimbra 的預覽。舊版本 (#1、#2…) 也以線上檢視器唯讀顯示；「線上檢視」會在分頁開啟，名稱像「名稱 (#2).docx」(舊版本的「線上編輯」維持灰色：要編輯請先還原該版本)。
  - 每次存檔後會短暫顯示「已儲存」。
- **Modern 網頁版** (Network Edition)：附件旁的「線上檢視」、附件檢視器裡的「開啟線上檢視」與「存到公事包並編輯」，
  以及公事包選單與工具列的「線上檢視」、「線上編輯」。文件開在新的瀏覽器分頁。
- **在 Network Edition 上與 Zimbra Docs 並存**：預設兩者都能用，Modern 網頁版的公事包選單另外提供「用 Zimbra Docs 編輯」。
  設定「公事包讓給 Zimbra Docs」 (`zimbraDocs=yield`) 時，外掛不在 Modern 公事包加任何項目。
- **多台信箱伺服器**：文件伺服器的請求可能送到任何一台信箱伺服器，會加上簽章後轉送到信箱所在的那一台 (見[限制](#限制))。
- **可用的檔案類型由文件伺服器回報** (WOPI discovery)，再限制在管理員允許的文書格式：預設為 doc、docx、docm、dot、dotx、
  odt、ott、rtf、xls、xlsx、xlsm、xlt、xltx、ods、ots、csv、ppt、pptx、pptm、pot、potx、odp、otp、odg。
- **管理主控台設定頁** (首頁 > 設定 > jt-zbr-doc，只有全域管理員能用)：文件伺服器與「測試連線」 (產品名稱、版本、
  檔案類型、proof key)、檔案類型對應伺服器、允許的檔案類型、只允許檢視、大小上限、存取權杖時效、預設開啟位置、
  Zimbra Docs、產生新金鑰；「最近的工作階段」與「異常使用」。命令列工具 `jt-zbr-doc-config` 也能設定相同的項目。
- **介面三種語言**：English、繁體中文、日本語。編輯器使用使用者在 Zimbra 偏好設定裡設定的語言 (沒有設定時為英文)。

## 畫面

測試環境 (Zimbra Open Source Edition 加上 OxOOL)，只用虛構的文件與人名。

### Classic 網頁版

**郵件附件：「線上檢視」與「存到公事包並編輯」**

![郵件附件：線上檢視與存到公事包並編輯](docs/screenshots/attachments-zh_TW.png)

**存到公事包並編輯：選擇公事包資料夾**

![存到公事包並編輯：選擇公事包資料夾](docs/screenshots/save-to-briefcase-zh_TW.png)

**公事包：工具列的「線上檢視」與「線上編輯」，閱讀窗格顯示文件**

![公事包：工具列的線上檢視與線上編輯，閱讀窗格顯示文件](docs/screenshots/briefcase-zh_TW.png)

**公事包的右鍵選單**

![公事包的右鍵選單](docs/screenshots/briefcase-menu-zh_TW.png)

**在 Zimbra 分頁以唯讀開啟的試算表**

![在 Zimbra 分頁以唯讀開啟的試算表](docs/screenshots/view-tab-zh_TW.png)

**在 Zimbra 分頁編輯文件；每次存檔都是公事包的新版本**

![在 Zimbra 分頁編輯文件；每次存檔都是公事包的新版本](docs/screenshots/edit-tab-zh_TW.png)

### 管理主控台

**設定：文件伺服器與狀態、檔案類型與限制**

![設定：文件伺服器與狀態、檔案類型與限制](docs/screenshots/admin-settings-zh_TW.png)

Modern 網頁版的畫面之後補上；Modern 網頁版屬於 Zimbra Network Edition，而這些畫面的測試環境是 Open Source Edition。

## 運作方式

```
 瀏覽器 (Classic / Modern)          Zimbra 信箱伺服器                          文件伺服器 (OxOOL)
 「線上編輯」 ── session + CSRF ──► 擴充程式：檢查格式、大小、權限
 一次性票證   ◄──────────────────   → 票證 (60 秒，只能用一次)
 主機頁       ── 票證 (表單 POST) ─► 存取權杖 (簽章，10 小時)
 編輯器框架   ── 存取權杖 (表單 POST，不放在網址) ──────────────────────────► 編輯器 (/browser/)
                                    WOPI：檔案資訊、讀檔、存檔        ◄────── WOPI 請求，有簽章 (proof key)
                                    每個請求都重新檢查；
                                    存檔 = 公事包新版本
```

- 文件伺服器拿不到任何 Zimbra 登入權杖：它拿到的是只限一個檔案、一位使用者、一種模式 (檢視或編輯) 的存取權杖。
- 擴充程式**以開啟檔案的使用者身分**讀檔與存檔，由 Zimbra 自己做權限檢查。
- 設定存在 Zimbra LDAP，所有信箱伺服器共用同一份設定。金鑰由 Zimbra 自己的伺服器金鑰衍生而來；設定裡不存任何機密。

## 需求

- **Zimbra 10.1**，Open Source 或 Network Edition。已測試 **OSE 10.1.21** (Classic 網頁版與管理主控台，完整測試) 與
  **NE 10.1.22** (Classic 網頁版，開啟公事包文件)。Modern 網頁版的部分只裝在有 Modern 網頁版的伺服器上 (Network Edition)；
  見[限制](#限制)。
- **WOPI 文件伺服器**：0.1.1 版支援 **OxOffice Online (OxOOL)**，已用 OxOffice Online Community 5.0.1 測試。
  文件伺服器的 discovery 必須提供 proof key (OxOOL 預設會提供)。
- **網路**：

  | 來源 | 目的 | 連接埠 | 用途 |
  |---|---|---|---|
  | 使用者的瀏覽器 | 文件伺服器 | 443/tcp (HTTPS) | 編輯器畫面與編輯連線 (WebSocket) |
  | 文件伺服器 | Zimbra 對外網址 | 443/tcp 或你的 Zimbra HTTPS 連接埠 | WOPI：讀檔與存檔 |
  | 每台信箱伺服器 | 文件伺服器 | 443/tcp (HTTPS) | discovery：檔案類型與 proof key；測試連線 |
  | 信箱伺服器 | 其他信箱伺服器 | Zimbra 信箱服務的 HTTPS 連接埠 | 只有多台信箱伺服器時：轉送 WOPI 請求 |

- 文件伺服器必須信任 Zimbra 的 HTTPS 憑證 (見[文件伺服器端的設定](#文件伺服器端的設定))。

## 安裝

在**每一台信箱伺服器**上以 **root** 執行：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-doc-v0.1.1/jt-zbr-doc-install.sh
bash jt-zbr-doc-install.sh --cos default
```
安裝程式會下載同版本的安裝包並檢查 SHA-256，安裝擴充程式、管理主控台設定頁、命令列工具與 zimlet (Modern 只裝在
Network Edition)，重啟 mailboxd 前會先詢問 (網頁郵件、IMAP 與 ActiveSync 會中斷一到兩分鐘)。

`--cos <名稱>` (可重複) 或 `--all-cos` 決定誰可以使用 zimlet；不加的話 zimlet 會安裝但不對任何 COS 開放，方便先設定
文件伺服器。其他選項：`--yes` (不詢問直接重啟)、`--no-restart`、`--package <檔案>` (用已下載的安裝包安裝)、
`--no-modern` (只裝 Classic 網頁版)。`--help` 列出全部選項。

接著：
1. 在文件伺服器端完成 Zimbra 需要的設定 (下一節)。
2. **管理主控台 → 首頁 → 設定 → jt-zbr-doc**：新增文件伺服器 (ID、名稱、網址例如 `https://office.example.com`、
   文件伺服器的允許來源 IP 例如 `192.0.2.10/32`)，設為預設伺服器，按「測試連線」，再按「儲存」。
3. 確認「Zimbra 對外網址」：必須完全等於文件伺服器連到 Zimbra 時用的網址，例如 `https://mail.example.com`
   (空白表示由 Zimbra 伺服器設定推算)。
4. 使用者按 **F5 / Ctrl+R / Cmd+R** 重新整理網頁版。

## 設定

全部在管理主控台設定頁設定，或用命令列工具 `jt-zbr-doc-config` 設定 (見下方)；使用者無法修改。

| 設定 | 預設 | 說明 |
|---|---|---|
| 文件伺服器 | — | 最多 10 台；ID (儲存後不能修改)、名稱、類型 (WOPI，OxOOL)、網址 (只接受 `https://`)、**允許的來源 IP 位址** (必填：空白會拒絕所有請求)、預設伺服器 |
| 檔案類型對應伺服器 | 空白 | 列在表上的檔案類型開在指定的伺服器，其他類型開在預設伺服器；同一個檔案固定交給同一台，一起編輯的人才會在同一台 |
| 允許的檔案類型 | 內建的文書格式 | 見上方清單；在這裡填寫的清單會取代內建清單。只提供文件伺服器也支援的類型 |
| 只允許檢視 | 關閉 | 使用者只能檢視；在伺服器端強制，不只是隱藏按鈕 |
| 檔案大小上限 | 100 MB | 1 到 1024 MB |
| 存取權杖時效 | 600 分鐘 | 5 到 1440 分鐘：開啟的文件可以持續使用多久 |
| 預設開啟位置 | Zimbra 分頁 | 或新的瀏覽器分頁 (Classic 網頁版；Modern 網頁版一律開新的瀏覽器分頁) |
| Zimbra Docs (Network Edition) | 兩者都提供 | 或「公事包讓給 Zimbra Docs」 (`yield`) |
| Zimbra 對外網址 | 由 Zimbra 推算 | WOPI 請求使用的網址；請求依這個網址驗證，所以必須完全相符 |
| 存取權杖金鑰 | — | 「產生新金鑰」會讓所有開啟中的文件與所有存取權杖立即失效，所有信箱伺服器都一樣 |

允許的來源 IP 是 Zimbra 看到的文件伺服器請求來源。Zimbra 自己的 proxy 已經考慮在內 (使用 proxy 轉送的來源位址)。
文件伺服器若經過另一台反向代理才連到 Zimbra，Zimbra 看到的是那台反向代理的位址；建議讓文件伺服器直接連到 Zimbra
(例如在內部 DNS 讓 Zimbra 對外網址指向內部位址)。

設定最多快取一分鐘，所以變更會在一分鐘內套用到每一台信箱伺服器，不需要重新啟動。設定另有一份副本存在
`/opt/zimbra/conf/jt-zbr-doc/settings.json` (只有 zimbra 能讀)，重新安裝後會自動還原。

### 文件伺服器端的設定

OxOOL 的設定在 `oxoolwsd.xml` (通常是 `/etc/oxool/oxoolwsd.xml`；修改後重新啟動 OxOOL)：

1. **WOPI 主機允許清單只留 Zimbra。** 把 `storage.wopi.alias_groups` 設成 `mode="groups"`，每個 Zimbra 對外網址一個
   group (scheme、主機與連接埠要與「Zimbra 對外網址」設定完全相同)，並刪除下方預設的私有網段 `host` 項目：
   ```xml
   <alias_groups desc="..." mode="groups">
     <group>
       <host desc="Zimbra" allow="true">https://mail.example.com:443</host>
     </group>
   </alias_groups>
   ```
   預設的 `mode="first"` 只接受 OxOOL 重新啟動後第一台連上的 WOPI 主機。
2. **連到 Zimbra 的 TLS**：Zimbra 的憑證不是公開憑證機構簽發時，把系統的 CA 加上你的 CA 放進同一個 PEM 檔，並把
   `storage.ssl.ca_file_path` 指向它。
3. **Proof key**：OxOOL 會對 WOPI 請求簽章，並在 discovery 公布金鑰。「測試連線」會顯示「簽章金鑰 (proof key)：已取得」；沒有 proof key
   時，這台伺服器的所有請求都會被拒絕。
4. **內嵌**：OxOOL 允許自己的頁面與 WOPI 主機內嵌編輯器。不要加入其他網站 (`net.content_security_policy` 的
   `frame-ancestors`；舊版為 `net.frame_ancestors`)。

OxOOL 的浮水印模組需要檔案資訊裡的 `UserExtraInfo`；外掛一律會提供。

### 命令列設定

安裝程式會加上 `/usr/local/sbin/jt-zbr-doc-config` (在信箱伺服器上以 root 執行)。它和管理主控台設定頁做相同的檢查，
每次變更都會寫入系統記錄 (標記 `jt-zbr-doc`)。設定由所有信箱伺服器共用。

```
jt-zbr-doc-config show                                             # 以 JSON 顯示全部設定
jt-zbr-doc-config set servers.office.url=https://office.example.com servers.office.name=OxOOL \
    servers.office.allowIps=192.0.2.10/32 servers.office.default=true
jt-zbr-doc-config set zimbraUrl=https://mail.example.com
jt-zbr-doc-config set formatMap.odt=office                         # 值空白表示刪除這一列
jt-zbr-doc-config set allowedFormats=docx,xlsx,pptx,odt,ods,odp     # 值空白表示使用內建的文書格式
jt-zbr-doc-config set viewOnly=true maxSizeMB=50 tokenTtlMin=480 openIn=window zimbraDocs=yield
jt-zbr-doc-config unset servers.office                             # 刪除一台伺服器與它在對照表的列
jt-zbr-doc-config regenerate                                       # 新的存取權杖金鑰
jt-zbr-doc-config show > settings.json; jt-zbr-doc-config import settings.json
```

| 鍵 | 值 |
|---|---|
| `servers.<id>.name` / `.type` / `.url` / `.default` / `.allowIps` | 名稱；`wopi`；`https://` 網址；`true` / `false`；以逗號分隔的 CIDR。新的 id 會新增一台伺服器 |
| `formatMap.<副檔名>` | 伺服器 id，空白表示刪除 |
| `allowedFormats` | 以逗號分隔的副檔名，空白表示內建清單 |
| `viewOnly` | `true` / `false` |
| `maxSizeMB` / `tokenTtlMin` | 1 到 1024 / 5 到 1440 |
| `openIn` | `tab` (Zimbra 分頁) 或 `window` (新的瀏覽器分頁) |
| `zimbraDocs` | `offer` 或 `yield` |
| `zimbraUrl` | `https://主機[:連接埠]`，空白表示由 Zimbra 推算 |

`set` 會一次套用所有指定的值；只要有一個不合法就全部不儲存。設定在這段期間被變更過 (管理主控台或另一個指令) 就不儲存。
哪些 COS 看得到 zimlet，用安裝程式 (`--cos <名稱>`、`--all-cos`) 或 `zmprov mc <cos> +zimbraZimletAvailableZimlets +jt_zbr_doc` 設定。

## 讓文件伺服器安全地對外開放

在公司外的使用者，瀏覽器要連得到文件伺服器。照下面的方式開放，文件伺服器沒有 Zimbra 發出的存取權杖，仍然讀不到任何檔案：

1. **WOPI 主機允許清單只留 Zimbra 對外網址** (見上方)。這是最重要的一步：留著預設的私有網段項目時，任何人都可以讓
   文件伺服器去讀內部網路任何主機上的文件。
2. **只透過反向代理開放瀏覽器需要的路徑**：
   - 對外開放：`/browser/` (編輯器畫面；第一個請求是 POST) 與 `/oxool/` (以 **WebSocket** 進行的編輯連線，以及下載、
     插入圖片)。
   - 只限內部網路 (在反向代理封鎖)：`/oxool/convert-to` (轉檔服務)、`/oxool/adminws` 與 `/browser/dist/admin/`
     (管理介面)、`/hosting/discovery` (由信箱伺服器讀取)。
   - 在反向代理後面，OxOOL 看到的所有來源都是反向代理的位址，它自己的 `net.post_allow` 清單就保護不了轉檔服務；
     請在反向代理封鎖。
3. **只允許 Zimbra 內嵌編輯器** (OxOOL 預設允許自己的頁面與 WOPI 主機；不要再加其他網站)。
4. **全程 TLS**：反向代理使用有效憑證的 HTTPS 並開啟 HSTS；OxOOL 自己的連接埠 (9980) 只讓反向代理連線
   (TLS 在反向代理結束時設定 `ssl.termination`)。
5. **限制**：反向代理對每個來源位址限制連線數與請求頻率；設定 OxOOL 的檔案大小上限與文件數上限。
6. **網站應用程式防火牆 (WAF)**：WebSocket 路徑必須能通過 (連線升級、長時間連線、不套用請求內容規則)；其他路徑維持原本的規則。
   Zimbra 本身也在 WAF 後面時，文件伺服器的 WOPI 請求也必須能通過：POST 內容最大到檔案大小上限，以及 `X-WOPI-*` 標頭。
7. **管理介面**：使用強密碼、只限內部網路；持續更新 OxOOL。

在 Zimbra 端，只接受文件伺服器允許來源 IP 送來的 WOPI 請求，而且每個請求都以 proof key 驗證。

## 升級

在每一台信箱伺服器執行新版的安裝程式：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-doc-v<新版本>/jt-zbr-doc-install.sh
bash jt-zbr-doc-install.sh
```
設定與 COS 選擇都會保留。只有擴充程式有變更時，才會 (先詢問後) 重啟 mailboxd。升級後使用者重新整理網頁版。

## 移除

```
bash jt-zbr-doc-install.sh --uninstall          # 加上 --purge 會一併刪除設定副本與異常使用清單
```
移除 zimlet (從所有 COS)、管理主控台設定頁、命令列工具與擴充程式，重啟 mailboxd 前會先詢問。LDAP 中的設定會隨設定頁
一起移除；沒有加 `--purge` 時，之後重新安裝會從本機副本還原。公事包裡的文件不受影響。

## 疑難排解

### 使用者看不到外掛

安裝程式會在你指定的 COS 開放 zimlet。帳號若有**自己的** `zimbraZimletAvailableZimlets` 清單，就不會套用 COS 的清單。伺服器端也檢查同一份清單，所以這些使用者會看到「您的帳號沒有啟用線上文件。」。`jt_zbr_doc` 是 Classic 網頁版的 zimlet，`jt_zbr_doc_modern` 是 Modern 網頁版的 (Network Edition)。

**1. 找出有自己清單的帳號**，並查看其中一個帳號的清單：

```
su - zimbra -c "zmprov sa '(zimbraZimletAvailableZimlets=*)'"                    # 有自己清單的帳號
su - zimbra -c "zmprov ga user@example.com zimbraZimletAvailableZimlets"         # 某個帳號的清單
```

`zmprov ga` 也會顯示從 COS 繼承的值；只有 `zmprov sa` 的搜尋結果能看出哪些帳號有自己的清單。帳號清單中若有 `-jt_zbr_doc`，表示這個 zimlet 是刻意為這個帳號停用的，不要直接加回去。確定要讓使用者使用時，先移除這個值 (`-zimbraZimletAvailableZimlets -jt_zbr_doc`，`-jt_zbr_doc_modern` 也一樣)。

**2. 為單一帳號加入 zimlet**：只用於上面 `zmprov sa` 搜尋列出的帳號。沒有自己清單的帳號執行後，會得到只有這些值的清單，COS 的其他 zimlet 就看不到了。帳號原有的其他 zimlet 維持不變：

```
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_doc"
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_doc_modern"
```

**改為重設帳號的清單** (這個外掛不需要)：`su - zimbra -c "zmprov ma user@example.com zimbraZimletAvailableZimlets ''"` 會移除帳號自己的清單，讓帳號重新使用 COS 的清單。這會移除這個帳號**所有**個別的 zimlet 設定，包括刻意停用的 zimlet (`-名稱`)，之後帳號會取得 COS 的全部 zimlet。請先用 `zmprov ga` 查看清單，確定要這樣做才使用。

之後使用者重新整理網頁版。

### 列印

文件開在獨立的瀏覽器分頁時可以列印。在 Zimbra 分頁裡，編輯器在沙箱 (sandbox) 框架中執行，瀏覽器會封鎖列印；
請用分頁工具列的「在新分頁開啟 (可列印)」，或在編輯器把文件下載成 PDF 再列印。

### 已知問題：編輯模式的檔名不易閱讀

編輯模式下，OxOOL 在藍色標題列上以深色文字顯示檔名。這是 OxOOL 的樣式，外掛無法修改。

## 資安與隱私

### 誰可以開啟哪些檔案

- **身分只來自 Zimbra 登入工作階段。** 請求內容沒有任何欄位可以指定帳號。管理員代理登入 (「檢視郵件」) 的工作階段一律拒絕；
  帳號必須是啟用狀態，而且有開放這個 zimlet。以上都在伺服器端檢查。
- **以 Zimbra 自己的權限為準。** 以開啟檔案的使用者身分，在擁有者的信箱讀檔與存檔，經過 Zimbra 的權限檢查：
  唯讀分享只能檢視，分享收回後就不能再存檔。「沒有這個檔案」與「沒有權限」的回應相同，無法用來探測檔案編號。
- **編輯需要同時符合**：有寫入權限、文件伺服器能編輯這種格式、沒有開啟「只允許檢視」。郵件附件一律唯讀；伺服器拒絕任何寫入。
- 使用者的每個請求都需要 CSRF token 與專用的請求標頭 (跨站請求無法帶上)。

### 一次性票證與存取權杖

- **開啟**時取得**一次性票證**：32 位元組亂數，60 秒內有效、只能用一次、綁定帳號，只存在那台信箱伺服器的記憶體裡。
  網頁版以表單內容送出，不放在網址。每個帳號每分鐘最多開啟 60 份文件、存 20 個附件，未使用的票證最多 30 張。
- 主機頁確認登入的帳號就是票證的帳號，再產生給文件伺服器的**存取權杖**：以 HMAC-SHA256 簽章，綁定使用者、
  檔案 (公事包項目，或郵件與附件部分)、模式 (檢視或編輯)、文件伺服器與到期時間 (預設 10 小時，最多 24 小時)，並有亂數編號。
- 權杖金鑰由 Zimbra 自己的伺服器金鑰 (`zimbraAuthTokenKey`) 與世代編號衍生而來，設定裡不存任何機密。
  「產生新金鑰」會讓所有信箱伺服器上的所有權杖立即失效。
- Zimbra 的登入權杖不會交給文件伺服器。
- 存取權杖以表單內容交給編輯器。之後依照 WOPI 協定，文件伺服器呼叫 Zimbra 時會把它放在網址的查詢字串，所以 Zimbra 自己的
  存取記錄 (`/opt/zimbra/log/access_log.*`，只有 zimbra 能讀) 與 Zimbra 前面任何 proxy 的記錄都會有它：這些記錄請只讓
  管理員讀取。一個權杖只能用在一個檔案、一位使用者，而且會到期。

### 來自文件伺服器的請求

每個 WOPI 請求依序檢查：權杖簽章與到期時間 → 權杖是否屬於請求的檔案 → 來源位址是否在該伺服器的允許清單 (空白則全部拒絕) →
**proof key** (以文件伺服器 discovery 公布的金鑰驗證 RSA SHA-256 簽章，接受現行與前一把金鑰，時間戳記在 20 分鐘內，
網址以設定的 Zimbra 對外網址組成；短於 2048 位元的金鑰一律拒絕) → 帳號仍是啟用狀態，而且仍開放 zimlet →
每個請求都以使用者身分重新檢查權限。

- **存檔**：檢查 WOPI 鎖定；文件在這段期間已被修改時，以衝突拒絕存檔，不會蓋掉較新的版本；每次存檔都是新版本；
  套用大小上限。不支援透過 WOPI 建立、重新命名或刪除檔案。
- **Discovery** 只從設定的網址讀取：不跟隨重新導向、逾時 10 秒、最多 5 MB，拒絕 link-local 與 multicast 位址。

### 主機頁

- 只接受 POST，需要 Zimbra 工作階段與票證。回應標頭：`Cache-Control: no-store`、`Referrer-Policy: no-referrer`、
  `X-Content-Type-Options: nosniff`、`X-Frame-Options: SAMEORIGIN`、`Cross-Origin-Opener-Policy: same-origin`，以及
  Content Security Policy：`default-src 'none'`、框架與表單目標只能是文件伺服器、`frame-ancestors 'self'`、腳本與樣式
  只能帶每次回應不同的 nonce。
- 頁面會清除 `window.opener`，編輯器無法讓開啟它的 Zimbra 分頁跳到別的網址。在 Zimbra 分頁裡，編輯器在沙箱框架中執行，
  無法改變 Zimbra 頁面的網址。檔名經過 HTML 轉義。只接受來自文件伺服器來源與編輯器框架的訊息。

### 多台信箱伺服器

- 信箱在另一台伺服器時，WOPI 請求在通過上述檢查後轉送，並以 HMAC-SHA256 (金鑰由 Zimbra 的伺服器金鑰衍生) 對方法、路徑、
  查詢字串、時間、長度、內容雜湊、一併轉送的 WOPI 標頭與一次性亂數簽章；最多 60 秒內有效，每個亂數只接受一次。
- 轉送目標只取自 Zimbra 的伺服器清單，不接受請求指定。接收的伺服器先驗證簽章才讀取內容，再重新檢查權杖與權限。

### 設定

- 只有**全域管理員**能變更設定，而且只能從管理連接埠，並需要 CSRF token 與專用標頭；委派管理員一律拒絕。
  每次變更都寫入系統記錄 (`event=admin`)。
- 命令列工具只能以 root 執行；設定程式以 zimbra 使用者執行。使用者拿不到設定內容，只拿得到網頁版需要的檔案類型與選項。

### 記錄與異常使用

- **系統記錄** (`syslog`，facility user，標記 `jt-zbr-doc`：Ubuntu 為 `/var/log/syslog`，RHEL 為 `/var/log/messages`) 與
  `mailbox.log`：開啟、存檔、衝突、被拒絕與原因 (`deny`、`proof_fail`、`ip_deny`、`token_bad`)、轉送的請求與設定變更，
  附使用者、檔名與來源位址。這些記錄**不含檔案內容、權杖與網址的查詢字串**。每分鐘最多 120 行，高風險事件另有額度，
  大量的其他事件不會把它們蓋掉。
- **異常使用**：沒有有效 CSRF token 的請求、無效或不屬於該檔案的權杖、proof key 驗證失敗、來自允許清單以外位址的請求、
  代理登入的工作階段、已使用或過期的票證、從錯誤連接埠或由非全域管理員呼叫設定，以及短時間大量開啟文件。這些事件寫入
  系統記錄、Zimbra 的 `audit.log`，並列在管理主控台的「異常使用」分頁 (保留 30 天，只有 zimbra 能讀)。同一位使用者或來源
  在 10 分鐘內的同類事件合併為一筆。
- 管理主控台的**最近的工作階段**：最近 200 次開啟與存檔的帳號、檔名、時間與文件伺服器 (只在記憶體，不含內容)。

### 每一版的驗證與測試

- **單元測試**：存取權杖、proof key、位址清單、檔名與檔案編號、設定、discovery、轉送請求的簽章與各項上限。
- **在測試主機搭配 OxOOL 的整合測試** (113 項)：使用者與管理介面、主機頁的回應標頭、帶著偽造、過期或屬於其他檔案的權杖、
  來自允許清單以外位址、沒有 proof key 或 proof key 偽造、過期的 WOPI 請求、沒有有效簽章的轉送；編輯與存檔、衝突、
  唯讀分享與收回分享、附件、只允許檢視、產生新金鑰，以及各項記錄。
- **Classic 網頁版與管理主控台**在實際瀏覽器中的畫面測試 (42 項)。
- **原始碼掃描**：Semgrep (Java、JavaScript、機密資訊、資安稽核規則集)、SpotBugs 加 FindSecBugs、ShellCheck、所有正規表示式
  的特製長字串測試，以及 Zimbra 伺服器端編譯 zimlet 所需的 ES3 語法檢查；GitHub 上每次變更由 CodeQL 掃描。新發現的問題會讓
  發版檢查失敗。
- **安裝程式**：核對安裝包的 SHA-256；不跟隨符號連結；在 zimbra 擁有的目錄中只以 zimbra 身分寫入；擴充程式目錄屬於 root；
  從 LDAP 取得的 COS 名稱先驗證再使用。
- 發佈前先安裝在正式郵件伺服器上驗證。要回報問題請見 [SECURITY](../../SECURITY_zh-TW.md)。

## 限制

- 0.1.1 版只支援 OxOffice Online (OxOOL)。Collabora Online、ONLYOFFICE Docs 與 Euro-Office 規劃在之後的版本。
- 不能新增空白文件，編輯器也不能「另存新檔」或重新命名。
- 郵件附件只能檢視；要編輯請先存到公事包。
- Modern 網頁版的部分是這一版新加入的：已通過離線測試，也在執行中的 Network Edition 10.1.22 伺服器上檢查過 (公事包的按鈕、
  在新分頁開啟文件)，但還沒有試過 Modern 的每一個畫面。只要裝 Classic 網頁版的部分，請加上 `--no-modern`。Modern 網頁版一律在新的瀏覽器分頁開啟文件。
- 多台信箱伺服器：轉送功能已內建，轉送的檢查也已測試，但還沒有在多台信箱伺服器的環境實際測試。
- 預設的文件伺服器連不上時，文件無法開啟；不會自動改用其他伺服器 (避免同一份文件分散在兩台伺服器)。
- 最近的工作階段與異常使用依信箱伺服器分別顯示 (管理主控台目前連線的那一台)。

## 從原始碼建置

只有開發時需要。`release.sh` 會把發行檔 (安裝包、安裝程式、SHA256SUMS) 建在 `dist/release/`。需要 JDK 17，
以及 Zimbra 伺服器上的這些 jar (`/opt/zimbra/lib/jars/`)，放在 `extension/lib-compile/`：`zimbrastore.jar`、
`zimbracommon.jar`、`zimbraclient.jar`、`zimbrasoap.jar`、`javax.servlet-api-3.1.0.jar`、`json.jar`、`mail-1.4.7.jar`、
`activation-1.1.1.jar`、`guava-28.1-jre.jar`、`commons-lang-2.6.jar`、`log4j-api-2.17.1.jar`、`log4j-core-2.17.1.jar`
(版本與 Zimbra 10.1 隨附的相同)。這些 jar 只用來編譯，不屬於本專案。

## 授權

[GNU Affero General Public License v3.0](../../LICENSE) (AGPL-3.0-only)。

## 免責聲明

本專案與 Synacor, Inc. (Zimbra) 及 OxOffice Online 的開發者無關，也未經其認可。Zimbra 與其他名稱是其各自所有者的商標。
使用風險自負，請先在非正式環境測試。
