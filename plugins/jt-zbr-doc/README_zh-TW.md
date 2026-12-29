# jt-zbr-doc v1.0.3

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[jt-zimbra-plugins](../../README_zh-TW.md) 的一部分。

**網站：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-doc/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-doc/zh-TW.html)：功能介紹、畫面截圖與安裝指令。

**Zimbra 的線上文件**：在 **Classic 與 Modern 網頁版**中，直接檢視、編輯**公事包**與**郵件附件**裡的 Word、Excel、
PowerPoint 與 OpenDocument 檔案，由**你自己架設**的文件伺服器開啟。文件伺服器與 Zimbra 之間使用 WOPI 協定。
支援的文件伺服器：**OxOffice Online (OxOOL)**、**Collabora Online (COOL)** (包含 CODE) 與 **Nextcloud Office Document Server**
(以下簡稱 NCODS，由 Euro-Office DocumentServer 建置；可以單獨執行，不需要 Nextcloud)。可以同時設定多台文件伺服器，由切換策略決定每份文件開在哪一台。

## 功能

- **公事包**：工具列與右鍵選單有「線上檢視」與「線上編輯」。每次存檔都會成為公事包裡的**新版本** (Zimbra 保留舊版本)，
  不會不留痕跡地覆蓋。
- **多人同時編輯**：開啟同一份公事包文件的人 (包含分享資料夾裡的文件)，都會進入同一台文件伺服器上的同一個編輯工作階段。
  依照 Zimbra 的分享權限：唯讀分享只能檢視；分享被收回後，下一次存檔會被拒絕。
- **郵件附件**：「線上檢視」 (唯讀) 與「存到公事包並編輯」：選擇公事包資料夾 (自己的，或有寫入權限的分享資料夾)，
  複本存進去後以編輯模式開啟。檔名已存在時自動加上「 (2)」「 (3)」等。
- **轉換後編輯** (0.9.1)：設定中沒有任何文件伺服器能編輯某種檔案，但 NCODS 可以轉換時 (例如只有 NCODS 時的 .doc、.xls、.ppt)，
  「線上編輯」會詢問是否在同一個資料夾建立可編輯的 .docx、.xlsx 或 .pptx 副本並開啟，原檔保留。需要在資料夾新增檔案的權限。
  Collabora Online 或 OxOffice Online 能編輯這種格式時，直接在那裡開啟。
- **Classic 網頁版**：
  - 文件開在網頁版裡的 **Zimbra 分頁**，或開在**新的瀏覽器分頁**；預設位置由管理員設定，右鍵選單可以選另一種。
    可以同時開啟多份文件，每份各有自己的分頁。
  - **公事包閱讀窗格**以線上檢視器 (唯讀) 顯示支援的檔案，取代 Zimbra 內建的預覽；PDF (包含舊版本) 直接在窗格裡用 Zimbra 內建的 PDF 檢視器顯示，不再只有一個連結；圖片維持 Zimbra 的預覽。舊版本 (#1、#2…) 也以線上檢視器唯讀顯示；「線上檢視」會在分頁開啟，名稱像「名稱 (#2).docx」(舊版本的「線上編輯」維持灰色：要編輯請先還原該版本)。
  - 每次存檔後會短暫顯示「已儲存」(OxOffice Online 與 Collabora Online)。NCODS 要關閉編輯器才會存檔，所以改為顯示這項提示
    (見 [NCODS](#nextcloud-office-document-server-ncods))。
- **Modern 網頁版** (Network Edition)：附件旁的「線上檢視」、附件檢視器裡的「開啟線上檢視」與「存到公事包並編輯」，
  以及公事包選單與工具列的「線上檢視」、「線上編輯」。文件開在新的瀏覽器分頁。公事包**右側的預覽**以線上檢視器 (唯讀) 顯示支援的檔案，
  包含舊版本；PDF、圖片與其他檔案維持 Zimbra 內建的預覽，文件無法開啟時也會改回內建的預覽。在手機或寬度小於 1025 像素的視窗，於公事包
  點選文件後，會以「線上檢視」與「線上編輯」取代 Zimbra 的預覽。這時文件開在同一個分頁，用瀏覽器的「上一頁」回到網頁版。
- **隱藏 Zimbra Docs** (預設開啟)：外掛能開啟的檔案類型，Classic 公事包的工具列與右鍵選單不再顯示 Zimbra 原本的「編輯」
  (它只能編輯 Zimbra 自己的網頁文件，Office 檔案時是灰色的)，Modern 公事包也不顯示「用 Zimbra Docs 編輯」。
  Zimbra 自己的網頁文件與其他檔案類型維持 Zimbra 原本的行為。關閉這項設定即可兩者並列。
- **在 Network Edition 上與 Zimbra Docs 並存**：關閉「隱藏 Zimbra Docs」時，Modern 網頁版的公事包選單另外提供「用 Zimbra Docs 編輯」。
  設定「公事包讓給 Zimbra Docs」 (`zimbraDocs=yield`) 時，外掛不在 Modern 公事包加任何項目，也不隱藏 Zimbra 的項目。
- **多台文件伺服器** (最多 10 台，OxOOL、COOL 與 NCODS 可以混用)，每台可以啟用或停用，並提供**切換策略**：依排序優先，
  連不上或忙碌時改用下一台 (預設)；依負載平均分配；依檔案類型；只用勾選的伺服器。已經開啟中的文件一律回到原本那台，
  一起編輯的人才會在同一台。見[多台文件伺服器](#多台文件伺服器)。
- **多台信箱伺服器**：文件伺服器的請求可能送到任何一台信箱伺服器，會加上簽章後轉送到信箱所在的那一台 (見[限制](#限制))。
- **可用的檔案類型由文件伺服器回報** (WOPI discovery)，再限制在管理員允許的文書格式：預設為 doc、docx、docm、dot、dotx、
  odt、ott、rtf、xls、xlsx、xlsm、xlt、xltx、ods、ots、csv、ppt、pptx、pptm、pot、potx、odp、otp、odg。
- **管理主控台設定頁** (首頁 > 設定 > jt-zbr-doc，只有全域管理員能用)：文件伺服器 (種類、排序、啟用、同時開啟文件上限、
  檔案類型) 與「測試連線」 (產品名稱、版本、檔案類型、proof key；伺服器回報的產品與選擇的種類不同時會提醒)、切換策略、
  允許的檔案類型、只允許檢視、大小上限、存取權杖時效、預設開啟位置、Zimbra Docs、產生新金鑰；「最近的工作階段」與「異常使用」。命令列工具 `jt-zbr-doc-config` 也能設定相同的項目。
- **介面三種語言**：English、繁體中文、日本語。編輯器使用使用者在 Zimbra 偏好設定裡設定的語言 (沒有設定時為英文)。

## 畫面

測試環境 (Zimbra Open Source Edition 加上 OxOffice Online 與 Collabora Online)，只用虛構的文件與人名。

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

### 搭配 Collabora Online

已用 Collabora Online Development Edition (CODE) 26.04 測試。

**在 Zimbra 分頁以 Collabora Online 編輯公事包文件**

![在 Zimbra 分頁以 Collabora Online 編輯公事包文件](docs/screenshots/cool-edit-zh_TW.png)

**公事包閱讀窗格以 Collabora Online 顯示文件 (唯讀)**

![公事包閱讀窗格以 Collabora Online 顯示文件](docs/screenshots/cool-preview-zh_TW.png)

**以 Collabora Online 開啟郵件附件**

![以 Collabora Online 開啟郵件附件](docs/screenshots/cool-attachment-zh_TW.png)

### 搭配 NCODS

已用 Euro-Office DocumentServer 9.3.8 建置的 NCODS 測試。

**在 Zimbra 分頁以 NCODS 編輯公事包文件**

![在 Zimbra 分頁以 NCODS 編輯公事包文件](docs/screenshots/ncods-edit-zh_TW.png)

**公事包閱讀窗格以 NCODS 顯示文件 (唯讀)**

![公事包閱讀窗格以 NCODS 顯示文件](docs/screenshots/ncods-preview-zh_TW.png)

**舊格式 .doc 按「線上編輯」，而設定中沒有文件伺服器能編輯它：詢問是否在同一個資料夾建立可編輯的 .docx 副本 (0.9.1，由 NCODS 轉換)**

![舊格式 .doc 按「線上編輯」：詢問是否在同一個資料夾建立可編輯的 .docx 副本](docs/screenshots/ncods-convert-zh_TW.png)

### 管理主控台

**設定：依優先順序排列的兩台文件伺服器 (Collabora Online 與 OxOffice Online)、切換策略、每台的種類、上限與狀態**

![設定：兩台文件伺服器、切換策略、每台的種類、上限與狀態](docs/screenshots/admin-settings-zh_TW.png)

Modern 網頁版的畫面之後補上；Modern 網頁版屬於 Zimbra Network Edition，而這些畫面的測試環境是 Open Source Edition。

## 運作方式

```
 瀏覽器 (Classic / Modern)          Zimbra 信箱伺服器                  文件伺服器 (OxOOL / COOL)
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
  **NE 10.1.22** (Classic 網頁版，開啟公事包文件)、**NE 10.1.23** (Modern 網頁版，Modern UI 5.0.0)。Modern 網頁版的部分只裝在有 Modern 網頁版的伺服器上 (Network Edition)；
  見[限制](#限制)。
- **WOPI 文件伺服器**：**OxOffice Online (OxOOL)**，已用 OxOffice Online Community 5.0.1 測試；或 **Collabora Online (COOL)**，
  已用 Collabora Online Development Edition (CODE) 26.04 測試。文件伺服器的 discovery 必須提供 proof key (兩者預設都會提供)。
  CODE 適合測試與小型環境，使用人數較多時會出現提示；正式環境建議用 Collabora Online 訂閱版或 OxOffice Online。或是
  **Nextcloud Office Document Server (NCODS)**，已用 Euro-Office DocumentServer Docker 映像檔 v9.3.8 測試，需要開啟 WOPI
  (預設關閉)；見 [NCODS](#nextcloud-office-document-server-ncods)。
- **網路**：

  | 來源 | 目的 | 連接埠 | 用途 |
  |---|---|---|---|
  | 使用者的瀏覽器 | 文件伺服器 | 443/tcp (HTTPS) | 編輯器畫面與編輯連線 (WebSocket) |
  | 文件伺服器 | Zimbra 對外網址 | 443/tcp 或你的 Zimbra HTTPS 連接埠 | WOPI：讀檔與存檔 |
  | 每台信箱伺服器 | 文件伺服器 | 443/tcp (HTTPS) | discovery：檔案類型與 proof key；測試連線 |
  | 信箱伺服器 | 其他信箱伺服器 | Zimbra 信箱服務的 HTTPS 連接埠 | 只有多台信箱伺服器時：轉送 WOPI 請求 |

- 文件伺服器必須信任 Zimbra 的 HTTPS 憑證，**而且要驗證它** (見[文件伺服器端的設定](#文件伺服器端的設定))。

## 安裝

在**每一台信箱伺服器**上以 **root** 執行：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-doc-v1.0.3/jt-zbr-doc-install.sh
bash jt-zbr-doc-install.sh --cos default
```
安裝程式會下載同版本的安裝包並檢查 SHA-256，安裝擴充程式、管理主控台設定頁、命令列工具與 zimlet (Modern 只裝在
Network Edition)，重啟 mailboxd 前會先詢問 (網頁郵件、IMAP 與 ActiveSync 會中斷一到兩分鐘)。

`--cos <名稱>` (可重複) 或 `--all-cos` 決定誰可以使用 zimlet；不加的話 zimlet 會安裝但不對任何 COS 開放，方便先設定
文件伺服器。其他選項：`--yes` (不詢問直接重啟)、`--no-restart`、`--package <檔案>` (用已下載的安裝包安裝)、
`--no-modern` (只裝 Classic 網頁版)。`--help` 列出全部選項。

接著：
1. 在文件伺服器端完成 Zimbra 需要的設定 (下一節)。
2. **管理主控台 → 首頁 → 設定 → jt-zbr-doc**：新增文件伺服器 (ID、名稱、種類 OxOffice Online、Collabora Online 或 Nextcloud Office Document Server、網址例如
   `https://office.example.com`、文件伺服器的允許來源 IP 例如 `192.0.2.10/32`)，按「測試連線」，再按「儲存」。
   有多台時，依想要的順序排列，並選擇切換策略。
3. 確認「Zimbra 對外網址」：必須完全等於文件伺服器連到 Zimbra 時用的網址，例如 `https://mail.example.com`
   (空白表示由 Zimbra 伺服器設定推算)。
4. 使用者按 **F5 / Ctrl+R / Cmd+R** 重新整理網頁版。

## 設定

全部在管理主控台設定頁設定，或用命令列工具 `jt-zbr-doc-config` 設定 (見下方)；使用者無法修改。

| 設定 | 預設 | 說明 |
|---|---|---|
| 文件伺服器 | — | 最多 10 台，依優先順序排列；每台：啟用、ID (儲存後不能修改)、名稱、種類 (OxOffice Online、Collabora Online 或 Nextcloud Office Document Server，都是 WOPI)、網址 (只接受 `https://`)、**允許的來源 IP 位址** (必填：空白會拒絕所有請求)、同時開啟文件上限 (0 表示不限制)、「納入清單」與檔案類型 (給需要它們的策略) |
| 切換策略 | 依排序優先 | 有兩台以上時：依排序優先、依負載平均分配、依檔案類型、只用勾選的伺服器 (下一節)；只有一台時反灰 |
| 允許的檔案類型 | 內建的文書格式 | 見上方清單；在這裡填寫的清單會取代內建清單。只提供文件伺服器也支援的類型 |
| 只允許檢視 | 關閉 | 使用者只能檢視；在伺服器端強制，不只是隱藏按鈕 |
| 檔案大小上限 | 100 MB | 1 到 1024 MB |
| 存取權杖時效 | 600 分鐘 | 5 到 1440 分鐘：開啟的文件可以持續使用多久 |
| 預設開啟位置 | Zimbra 分頁 | 或新的瀏覽器分頁 (Classic 網頁版；Modern 網頁版一律開新的瀏覽器分頁) |
| Zimbra Docs (Network Edition) | 兩者都提供 | 或「公事包讓給 Zimbra Docs」 (`yield`) |
| 隱藏 Zimbra Docs | 開啟 | 外掛能開啟的檔案類型：Classic 公事包的工具列與右鍵選單不顯示 Zimbra 的「編輯」，Modern 公事包不顯示「用 Zimbra Docs 編輯」；Zimbra 自己的網頁文件與其他類型不變。公事包讓給 Zimbra Docs 時呈灰色 (不使用)。使用者重新載入網頁版後生效 |
| Zimbra 對外網址 | 由 Zimbra 推算 | WOPI 請求使用的網址；請求依這個網址驗證，所以必須完全相符 |
| 存取權杖金鑰 | — | 「產生新金鑰」會讓所有開啟中的文件與所有存取權杖失效：在這台信箱伺服器立即生效，其他信箱伺服器在一分鐘內生效 |

允許的來源 IP 是 Zimbra 看到的文件伺服器請求來源。Zimbra 自己的 proxy 已經考慮在內 (使用 proxy 轉送的來源位址)。
文件伺服器若經過另一台反向代理才連到 Zimbra，Zimbra 看到的是那台反向代理的位址；建議讓文件伺服器直接連到 Zimbra
(例如在內部 DNS 讓 Zimbra 對外網址指向內部位址)。

設定最多快取一分鐘，所以變更會在一分鐘內套用到每一台信箱伺服器，不需要重新啟動。設定另有一份副本存在
`/opt/zimbra/conf/jt-zbr-doc/settings.json` (只有 zimbra 能讀)，重新安裝後會自動還原。

### 多台文件伺服器

| 策略 | 新文件開在哪一台 |
|---|---|
| 依排序優先 (預設) | 清單中第一台啟用的伺服器；連不上或忙碌時改用下一台 |
| 依負載平均分配 | 負載最低的啟用伺服器 (開啟中的文件數除以上限；相同時用清單中較前面的那台) |
| 依檔案類型 | 只用勾選的檔案類型包含這份文件類型的伺服器，依清單排序，連不上或忙碌時改用下一台 (例如 odt 給 OxOOL、docx 給 COOL) |
| 只用勾選的伺服器 | 只用勾選「納入清單」的啟用伺服器，依清單排序，連不上或忙碌時改用下一台勾選的；沒有勾選的伺服器一律不用 (例如維護期間) |

- **已經開啟中的文件一律回到原本那台**，不管策略或負載，一起編輯的人才會在同一台。那台連不上時，要等它恢復才能開啟
  (不會在第二台編輯同一份文件)。管理員變更切換策略、排序、「啟用」、「納入清單」或檔案類型之後，只有正在編輯的文件會回到原本那台；
  只是閱讀中的文件，下次開啟時依新的設定選擇。
- **忙碌**：開啟中的文件數達到上限時視為忙碌。開啟中的文件數由 jt-zbr-doc 在每台信箱伺服器上各自計算：有人在編輯 (持有鎖)
  的文件，或文件伺服器最近 5 分鐘內用過的文件才計算。每個帳號最多只算一台伺服器上限的四分之一，少數帳號無法讓伺服器
  對所有人都顯示忙碌；這是估計值，只閱讀的文件載入 5 分鐘後就不再計算。
- **連不上**：用伺服器的 discovery 檢查 (逾時 3 秒，每 45 秒重新檢查，連不上的伺服器也一樣)。沒有任何伺服器能開啟文件時，
  使用者會看到「文件伺服器目前忙碌或無法連線，請過幾分鐘再試」。
- **停用伺服器**會讓開在那台的編輯階段立刻停止 (還沒存的內容會遺失)；要先把新文件導到別台，請用「只用勾選的伺服器」。
- **只有一台**時，切換策略、排序、「納入清單」、檔案類型與上限都不適用。
- 每台信箱伺服器必須執行相同版本的 jt-zbr-doc。讀不到設定的信箱伺服器 (例如由較新的版本寫入)，最多 10 分鐘內沿用上一份
  正確的設定，之後在能重新讀取前不開任何文件；設定頁會顯示警告。這段期間，新設定中還讀得出來的部分只會立刻縮小舊設定的範圍：
  停用或移除的伺服器、「產生新金鑰」、只允許檢視、減少的檔案類型或來源 IP。

### 文件伺服器端的設定

OxOffice Online (OxOOL) 的設定在 `oxoolwsd.xml` (通常是 `/etc/oxool/oxoolwsd.xml`)，Collabora Online (COOL) 的設定在 `coolwsd.xml`
(通常是 `/etc/coolwsd/coolwsd.xml`)；設定的鍵相同。修改後重新啟動文件伺服器。

1. **WOPI 主機允許清單只留 Zimbra。** 把 `storage.wopi.alias_groups` 設成 `mode="groups"`，每個 Zimbra 對外網址一個
   group (scheme、主機與連接埠要與「Zimbra 對外網址」設定完全相同)，並刪除下方預設的私有網段 `host` 項目：
   ```xml
   <alias_groups desc="..." mode="groups">
     <group>
       <host desc="Zimbra" allow="true">https://mail.example.com:443</host>
     </group>
   </alias_groups>
   ```
   預設的 `mode="first"` 只接受文件伺服器重新啟動後第一台連上的 WOPI 主機。另外清空 `net.lok_allow`，並讓
   `net.post_allow` 只留本機位址：列在這些清單的主機，文件內容 (連結的圖片、`=WEBSERVICE()`) 都可以去讀取。
2. **連到 Zimbra 的 TLS：憑證驗證要開啟。** 文件伺服器必須驗證 Zimbra 的憑證，否則能轉向它連線的人就能假冒 Zimbra。
   `ssl.ssl_verification` 設為 `true` (Collabora Online 的套件預設是 `false`；OxOffice Online 預設是 `true`)。Zimbra 的憑證不是公開
   憑證機構簽發時，把系統的 CA 加上你的 CA 放進同一個 PEM 檔，並把 `storage.ssl.ca_file_path` (或 `ssl.ca_file_path`)
   指向它。不要為了讓自簽憑證能用而關閉驗證。
3. **Proof key**：文件伺服器會對 WOPI 請求簽章，並在 discovery 公布金鑰。「測試連線」會顯示「簽章金鑰 (proof key)：已取得」；
   沒有 proof key 時，這台伺服器的所有請求都會被拒絕。
4. **內嵌**：文件伺服器允許自己的頁面與 WOPI 主機內嵌編輯器。不要加入其他網站 (`net.content_security_policy` 的
   `frame-ancestors`；舊版為 `net.frame_ancestors`)。
5. **Collabora Online**：CODE 在瀏覽器第一次開啟文件時會顯示「新功能」歡迎視窗，編輯時另有簡短導覽 (每種文件類型一次)。
   兩者在同一個瀏覽器只會出現一次，關閉或略過後就不會再出現。`welcome.enable` 設為 `false` 只對授權版 Collabora Online
   有效；CODE 只有在開啟 `home_mode.enable` 時才會採用，而這會把伺服器限制為 20 個連線與 10 份文件。

OxOffice Online 的浮水印模組需要檔案資訊裡的 `UserExtraInfo`；外掛一律會提供 (Collabora Online 與 NCODS 會忽略)。

### Nextcloud Office Document Server (NCODS)

Nextcloud Office Document Server 由 Euro-Office DocumentServer (ONLYOFFICE Docs 的分支) 建置，不需要 Nextcloud：
jt-zbr-doc 和其他文件伺服器一樣經由 WOPI 連線。它和使用 Collabora Online 的「Nextcloud Office」是不同的產品。已用 Docker
映像檔 `ghcr.io/euro-office/documentserver:v9.3.8` 測試 (請固定發行版本標籤或 digest，不要用 `latest`)。

1. **Docker 環境變數**：`WOPI_ENABLED=true` (WOPI 預設關閉)、`JWT_ENABLED=true` (不設 `JWT_SECRET`，映像檔會產生隨機密鑰)、
   `ADMINPANEL_ENABLED=false`、`EXAMPLE_ENABLED=false` (範例程式沒有存取控制)、`ALLOW_PRIVATE_IP_ADDRESS=false`、
   `ALLOW_META_IP_ADDRESS=false`。資料目錄 (`/var/www/euro-office/Data`：密鑰與 WOPI proof key) 要放在磁碟區保留。開啟 WOPI
   時映像檔會寫入兩組 proof key；discovery 只有在現行與舊的金鑰都有設定時才會提供。
2. **自己的設定檔**：容器每次啟動都會重寫 `local.json`。設定請放在 `/etc/euro-office/documentserver/local-production-linux.json`
   (唯讀掛載)，它在 `local.json` 之後讀取：
   ```json
   { "wopi": { "host": "https://office.example.com" },
     "services": { "CoAuthoring": {
       "ipfilter": { "rules": [
           { "address": "mail.example.com", "allowed": true },
           { "address": "*", "allowed": false } ],
         "useforrequest": false, "errorcode": 403 } } } }
   ```
   - `ipfilter.rules` 是 **WOPI 主機允許清單**。規則依序比對，第一條符合的生效；規則比對 WOPI 網址的主機名稱或它解析出的 IP。
     每個 Zimbra 對外主機名稱各寫一條，最後一條是 `"*": false`。映像檔的預設是 `*` 允許，任何 WOPI 主機都會被接受。
   - `wopi.host` 是 discovery 裡編輯器網址的位址，請設成伺服器的對外網址；沒有設定時由請求推算 (在反向代理後面時依
     `X-Forwarded-Proto` 與 `X-Forwarded-Host`)，不一致時「測試連線」會失敗並顯示網址不同。
3. **連到 Zimbra 的 TLS**：這些服務是 Node.js 程式，有自己的憑證機構清單，而且會驗證憑證 (請維持)。Zimbra 使用自己的 CA 時，
   把該 CA 以 PEM 檔掛載進容器，並把環境變數 `NODE_EXTRA_CA_CERTS` 設成它的路徑。
4. **存檔**：NCODS 要等**最後一位**編輯者關閉文件後，才把文件寫回公事包 (測試環境中約幾秒到一分鐘)，每次編輯產生一個新的
   公事包版本。它不會通知頁面已存檔，所以使用者開啟編輯器時會看到一次「關閉編輯器後，修改才會存回公事包。」編輯器自己顯示的
   已儲存狀態指的是文件伺服器，不是公事包。編輯期間公事包的檔案有了新版本時，這次的修改會另存成同一個資料夾裡的
   `名稱 (編輯衝突).docx`。Euro-Office 有編輯中定期存檔的設定 (`services.CoAuthoring.autoAssembly`：`enable`、`interval`，
   預設關閉)；開啟後版本會變多，尚未搭配 jt-zbr-doc 測試。
5. **jt-zbr-doc 不使用的部分**：ONLYOFFICE Docs API (`/coauthoring/CommandService.ashx`、`/converter` 等) 有 JWT 密鑰保護，
   仍請只限內部網路 (下一節)。
6. **轉換後編輯** (0.9.1)：NCODS 只能檢視、但可以轉換的格式 (discovery 的 `convert` 動作，目標為 docx、xlsx、pptx)，
   由信箱伺服器自己啟動 NCODS 的 WOPI 轉換 (`/hosting/wopi/convert-and-edit/...` 與其狀態查詢，瀏覽器不參與)，NCODS 用 WOPI PutRelativeFile
   送回結果。信箱伺服器要能連到伺服器網址下的這兩個路徑，其他人都不需要 (見下方「讓文件伺服器安全地對外開放」)。請維持 `JWT_ENABLED=true`：狀態查詢才會檢查 NCODS 自己的權杖。

### 命令列設定

安裝程式會加上 `/usr/local/sbin/jt-zbr-doc-config` (在信箱伺服器上以 root 執行)。它和管理主控台設定頁做相同的檢查，
每次變更都會寫入系統記錄 (標記 `jt-zbr-doc`)。設定由所有信箱伺服器共用。

```
jt-zbr-doc-config show                                             # 以 JSON 顯示全部設定
jt-zbr-doc-config set servers.office.url=https://office.example.com servers.office.name=OxOOL \
    servers.office.kind=oxool servers.office.allowIps=192.0.2.10/32
jt-zbr-doc-config set servers.cool.url=https://cool.example.com servers.cool.name="Collabora Online" \
    servers.cool.kind=collabora servers.cool.allowIps=192.0.2.11/32 servers.cool.maxDocs=40
jt-zbr-doc-config set servers.cool.default=true                    # 把一台伺服器移到清單第一位
jt-zbr-doc-config set strategy=format servers.office.formats=odt,ods,odp servers.cool.formats=docx,xlsx,pptx
jt-zbr-doc-config set servers.office.enabled=false                 # 停用一台伺服器
jt-zbr-doc-config set zimbraUrl=https://mail.example.com
jt-zbr-doc-config set allowedFormats=docx,xlsx,pptx,odt,ods,odp     # 值空白表示使用內建的文書格式
jt-zbr-doc-config set viewOnly=true maxSizeMB=50 tokenTtlMin=480 openIn=window zimbraDocs=yield
jt-zbr-doc-config set hideZimbraDocs=false                         # 再顯示 Zimbra 原本的「編輯」與 Zimbra Docs
jt-zbr-doc-config unset servers.office                             # 刪除一台伺服器
jt-zbr-doc-config regenerate                                       # 新的存取權杖金鑰
jt-zbr-doc-config show > settings.json; jt-zbr-doc-config import settings.json
```

| 鍵 | 值 |
|---|---|
| `servers.<id>.name` / `.kind` / `.url` / `.allowIps` | 名稱；`oxool`、`collabora` 或 `ncods`；`https://` 網址；以逗號分隔的 CIDR。新的 id 會新增一台伺服器 |
| `servers.<id>.enabled` / `.use` / `.maxDocs` / `.formats` | `true` / `false`；`true` / `false` (只用勾選的伺服器)；0 到 10000 (0 表示不限制)；以逗號分隔的副檔名，空白表示伺服器提供的所有類型 |
| `servers.<id>.default` | `true` 會把這台移到清單第一位 |
| `strategy` | `priority`、`balance`、`format` 或 `fixed` |
| `allowedFormats` | 以逗號分隔的副檔名，空白表示內建清單 |
| `viewOnly` | `true` / `false` |
| `maxSizeMB` / `tokenTtlMin` | 1 到 1024 / 5 到 1440 |
| `openIn` | `tab` (Zimbra 分頁) 或 `window` (新的瀏覽器分頁) |
| `zimbraDocs` | `offer` 或 `yield` |
| `hideZimbraDocs` | `true` (預設) 或 `false` |
| `zimbraUrl` | `https://主機[:連接埠]`，空白表示由 Zimbra 推算 |

`set` 會一次套用所有指定的值；只要有一個不合法就全部不儲存。設定在這段期間被變更過 (管理主控台或另一個指令) 就不儲存。
哪些 COS 看得到 zimlet，用安裝程式 (`--cos <名稱>`、`--all-cos`) 或 `zmprov mc <cos> +zimbraZimletAvailableZimlets +jt_zbr_doc` 設定。

## 讓文件伺服器安全地對外開放

在公司外的使用者，瀏覽器要連得到文件伺服器。照下面的方式開放，文件伺服器沒有 Zimbra 發出的存取權杖，仍然讀不到任何檔案：

1. **WOPI 主機允許清單只留 Zimbra 對外網址** (見上方)。這是最重要的一步：留著預設的私有網段項目時，任何人都可以讓
   文件伺服器去讀內部網路任何主機上的文件。
2. **只透過反向代理開放瀏覽器需要的路徑**：
   - 對外開放：`/browser/` (編輯器畫面；第一個請求是 POST)，以及以 **WebSocket** 進行的編輯連線、下載與插入圖片：
     `/oxool/` (OxOOL) 或 `/cool/` (COOL)。
   - 只限內部網路 (在反向代理封鎖)：轉檔服務 (`/oxool/convert-to`、`/cool/convert-to`)、管理介面 (`/oxool/adminws`、
     `/browser/dist/admin/`；COOL 為 `/cool/adminws`、`/browser/*/admin/`)、`/cool/getMetrics` (COOL)、
     `/hosting/discovery` (由信箱伺服器讀取)。
   - 在反向代理後面，文件伺服器看到的所有來源都是反向代理的位址，它自己的 `net.post_allow` 清單就保護不了轉檔服務；
     請在反向代理封鎖。
   - **NCODS**：對外開放 `/hosting/wopi/` (編輯器畫面，POST)、`/web-apps/`、`/sdkjs/`、`/sdkjs-plugins/`、`/fonts/`、
     `/dictionaries/`、`/cache/files/`、編輯連線 `/doc/` (WebSocket)，以及帶版本前置的 `/<版本>/...` (例如 `/9.3.8-.../`)。
     只限內部網路：`/hosting/discovery`、`/hosting/capabilities`、`/cool/convert-to` 與 `/lool/convert-to` (**不需要任何權杖**
     就能轉檔)、`/converter`、`/ConvertService.ashx`、`/coauthoring/CommandService.ashx`、`/command`、`/docbuilder`、
     `/healthcheck`、`/admin`、`/example`、`/info`、`/internal`。編輯器畫面依 `X-Forwarded-Proto` 與 `X-Forwarded-Host`
     組出自己的網址，反向代理兩個都要送。
   - **NCODS 的轉換後編輯** (0.9.1)：`/hosting/wopi/convert-and-edit/` 與 `/hosting/wopi/convert-and-edit-handler` 只由信箱伺服器呼叫。
     請只允許信箱伺服器的位址存取這兩個路徑，並且反向代理的存取記錄不要記下它們的查詢字串：狀態網址含有這次轉換的存取權杖，
     拿到這個網址的人在權杖到期前 (10 分鐘) 可以經由 NCODS 使用它 (讀取原檔、啟動轉換)。
3. **只允許 Zimbra 內嵌編輯器** (文件伺服器預設允許自己的頁面與 WOPI 主機；不要再加其他網站)。
4. **全程 TLS**：反向代理使用有效憑證的 HTTPS 並開啟 HSTS；文件伺服器要驗證 Zimbra 的憑證 (OxOOL 與 COOL 設
   `ssl.ssl_verification=true`；NCODS 用 `NODE_EXTRA_CA_CERTS`，TLS 驗證維持開啟；見上方)；文件伺服器自己的連接埠 (9980) 只讓反向代理連線
   (TLS 在反向代理結束時設定 `ssl.termination`)。
5. **限制**：反向代理對每個來源位址限制連線數與請求頻率；設定文件伺服器的檔案大小上限 (`storage.wopi.max_file_size`)
   與文件數上限。
6. **網站應用程式防火牆 (WAF)**：WebSocket 路徑必須能通過 (連線升級、長時間連線、不套用請求內容規則)；其他路徑維持原本的規則。
   Zimbra 本身也在 WAF 後面時，文件伺服器的 WOPI 請求也必須能通過：POST 內容最大到檔案大小上限，以及 `X-WOPI-*` 標頭。
7. **管理介面**：使用強密碼、只限內部網路；持續更新文件伺服器。

在 Zimbra 端，只接受文件伺服器允許來源 IP 送來的 WOPI 請求，而且每個請求都以 proof key 驗證。

## 升級

在每一台信箱伺服器執行新版的安裝程式：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-doc-v<新版本>/jt-zbr-doc-install.sh
bash jt-zbr-doc-install.sh
```
設定與 COS 選擇都會保留。只有擴充程式有變更時，才會 (先詢問後) 重啟 mailboxd。升級後使用者重新整理網頁版。

有多台信箱伺服器時，請一次升級全部。0.9.1 與舊版並存期間，信箱在 0.9.0 伺服器上的檔案轉換會失敗，而且 0.9.0 那台的異常使用清單會出現
「信箱伺服器之間的請求沒有有效簽章」(0.9.1 會簽章新的轉換標頭，0.9.0 不認得)。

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

### Modern 網頁版：Zimbra 10.1.23 上所有 Modern zimlet 都無法啟動

Zimbra 10.1.23 把 Modern 網頁版升級為 Modern UI 5.0.0。Zimbra 自己的一些舊版 Modern zimlet (`zimbra-zimlet-nextcloud`、
`zm-x-zimlet-undosend`、`zimbra-zimlet-webex`、`zimbra-zimlet-eml-export`、`zimbra-zimlet-anyframe`) 在這一版無法啟動。
伺服器會把所有 Modern zimlet 合成一包載入，所以這時**所有** Modern zimlet 都不會啟動：jt-zbr-doc 的不會，Zimbra 自己的 5.x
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

### 列印

文件開在獨立的瀏覽器分頁時可以列印。在 Zimbra 分頁裡，編輯器在沙箱 (sandbox) 框架中執行，瀏覽器會封鎖列印；
請用分頁工具列的「在新分頁開啟 (可列印)」，或在編輯器把文件下載成 PDF 再列印。

### 已知問題：編輯模式的檔名不易閱讀

編輯模式下，OxOffice Online (OxOOL) 在藍色標題列上以深色文字顯示檔名。這是 OxOOL 本身的樣式，外掛無法修改；OxOOL 的管理員可以在
OxOOL 伺服器上修正：

1. 把下面這條規則加到 `/usr/share/oxool/browser/dist/branding.css` 的最後面：

   ```css
   .main-nav[class*="-color-indicator"] #document-name-input:disabled,.main-nav[class*="-color-indicator"] #document-name-input:not(:focus):not(:hover){color:var(--nav-color-main-text,#fff) !important;-webkit-text-fill-color:var(--nav-color-main-text,#fff);opacity:1}
   ```

2. 重新啟動 OxOOL (`systemctl restart oxool`)。OxOOL 會快取瀏覽器端的檔案，重新啟動後才會套用。之後使用者重新載入編輯器。

`branding.css` 是 OxOOL 套件裡的檔案，升級 OxOOL 時會被換掉，規則也會跟著消失。請把規則另存在自己的檔案
(例如 `/etc/oxool/jt-branding-docname.css`)，每次升級 OxOOL 後再加回去：

```sh
cat /etc/oxool/jt-branding-docname.css >> /usr/share/oxool/browser/dist/branding.css
systemctl restart oxool
```

本文件的 OxOffice Online 截圖是加上這條規則後拍攝的。Collabora Online 沒有這個問題。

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
  「產生新金鑰」會讓所有權杖失效：在按下的那台信箱伺服器立即生效，其他信箱伺服器在一分鐘內生效 (見「[變更多久生效](#變更多久生效)」)。
- Zimbra 的登入權杖不會交給文件伺服器。
- 存取權杖以表單內容交給編輯器。之後依照 WOPI 協定，文件伺服器呼叫 Zimbra 時會把它放在網址的查詢字串，所以 Zimbra 自己的
  存取記錄 (`/opt/zimbra/log/access_log.*`，只有 zimbra 能讀) 與 Zimbra 前面任何 proxy 的記錄都會有它：這些記錄請只讓
  管理員讀取。一個權杖只能用在一個檔案、一位使用者，而且會到期。

### 來自文件伺服器的請求

每個 WOPI 請求依序檢查：權杖簽章與到期時間 → 權杖是否屬於請求的檔案 → 來源位址是否在該伺服器的允許清單 (空白則全部拒絕) →
**proof key** (以文件伺服器 discovery 公布的金鑰驗證 RSA SHA-256 簽章，接受現行與前一把金鑰，時間戳記在 20 分鐘內，
網址以設定的 Zimbra 對外網址組成；短於 2048 位元的金鑰一律拒絕) → 帳號仍是啟用狀態，而且仍開放 zimlet →
每個請求都以使用者身分重新檢查權限。

- **來源位址**：取自網路連線本身的位址，不採用請求標頭可以設定的值。這個位址是 Zimbra 信任的代理伺服器 (`zimbraMailTrustedIP`) 時，
  改用代理伺服器加在 `X-Forwarded-For` 的位址，從右邊開始讀，只越過信任的代理伺服器 (更左邊的項目可能由用戶端填寫)。
  讀不到連線的位址時，拒絕該請求。記錄也使用同一個位址。
- **存檔**：檢查 WOPI 鎖定；文件在這段期間已被修改時，以衝突拒絕存檔，不會蓋掉較新的版本；每次存檔都是新版本；
  套用大小上限。不支援透過 WOPI 建立、重新命名或刪除檔案。
- **鎖定**：唯讀權杖不能取得、更新、替換、釋放或讀取鎖定。鎖定屬於取得它的那台文件伺服器：另一台文件伺服器的請求一律得到衝突，
  鎖定編號相同也一樣。寫入權限被收回的編輯工作階段仍可釋放自己的鎖定，其他操作一律拒絕。
- **Discovery 與轉換**只使用設定的網址：不跟隨重新導向、逾時 10 秒，discovery 最多 5 MB。主機名稱只解析一次，並且只連線到檢查過的
  那些位址 (拒絕 link-local 與 multicast 位址)；憑證與主機名稱照樣檢查。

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
- **只用 HTTPS。** 這些請求帶著存取權杖與檔案，所以對方的憑證必須由 Zimbra 信任清單中的憑證機構簽發 (執行過
  `zmcertmgr deployca` 後，Zimbra 自己的 CA 就在清單中；mailboxd 只在啟動時讀取信任清單，加入 CA 後要重新啟動 mailboxd)，而且要包含那台伺服器的 `zimbraServiceHostname`，不受
  `ssl_allow_untrusted_certs` 與 `ssl_allow_mismatched_certs` 影響。`zimbraMailMode` 為 `http` 的伺服器不能使用。
  不符合時不會送出任何內容，文件不會開啟，`mailbox.log`、系統記錄 (`event=fwd status=failed reason=...`) 與「異常使用」
  會寫出是哪一台與原因：`https_required`、`tls_name` 或 `tls_untrusted`。檢查方式：在每台信箱伺服器以 zimbra 身分，對其他每一台執行
  `openssl s_client -connect mbox2.example.com:8443 -verify_hostname mbox2.example.com </dev/null | grep Verif`
  (連接埠為那台的 `zimbraMailSSLPort`；使用 Zimbra 自己的 CA 時加上 `-CAfile`)。

### 變更多久生效

| 變更 | 在進行變更的信箱伺服器 | 在其他信箱伺服器 |
|---|---|---|
| 設定：產生新金鑰、停用伺服器、來源位址、只允許檢視、檔案類型 | 立即 | 60 秒內 |
| 同上，但那台當時讀不到 LDAP | 立即 | LDAP 恢復後才生效；超過 10 分鐘讀不到 LDAP 時，不使用任何文件伺服器 |
| 資料夾分享 | 下一個請求 (在擁有者的信箱伺服器檢查) | 相同 |
| 帳號停用或鎖定、從帳號或 COS 移除 zimlet、群組成員 | 下一個請求 | Zimbra 自己的快取到期時：最多 15 分鐘 (`ldap_cache_account_maxage`、`ldap_cache_cos_maxage`、`ldap_cache_group_maxage`)，或執行 `zmprov flushCache -a account` (以及 `cos`、`group`) 立即生效 |

已經開啟的文件仍會顯示在編輯器中；停止的是文件伺服器之後的每個請求 (讀取、存檔、鎖定)。

### 設定

- 只有**全域管理員**能變更設定，而且只能從管理連接埠，並需要 CSRF token 與專用標頭；委派管理員一律拒絕。
  每次變更都寫入系統記錄 (`event=admin`)。
- **設定加上簽章** (0.9.2 起)。設定存在 LDAP，是管理 zimlet 的設定，而 Zimbra 的 ConfigureZimletRequest 允許任何委派管理員不經過
  設定頁就取代這份設定。因此到 0.9.1 為止，委派管理員可以變更設定，例如加入自己的文件伺服器 (存取權杖與檔案內容會送到那裡) 或放寬
  它允許的位址；建議升級。擴充套件現在儲存時加上簽章 (HMAC-SHA256，金鑰和權杖金鑰一樣由 `zimbraAuthTokenKey` 衍生)，只使用簽章
  正確、而且不比目前版本舊的設定。其他的設定不使用，也不會據此關閉功能：繼續使用上一份正確的設定 (每台信箱伺服器都保留本機副本)，
  記錄為異常使用 (`settings_rejected`，高)，設定頁也會顯示警告。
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

- **單元測試** (429 項)：存取權杖、proof key、位址清單、檔名與檔案編號、設定、discovery、轉送請求的簽章、各項上限，以及
  多台文件伺服器的選擇。
- **在測試主機分別搭配每一種文件伺服器的整合測試** (OxOOL 與 COOL 各 170 項，NCODS 183 項)：使用者與管理介面、主機頁的回應標頭、帶著偽造、
  過期或屬於其他檔案的權杖、來自允許清單以外位址、沒有 proof key 或 proof key 偽造、過期的 WOPI 請求、沒有有效簽章的轉送；
  編輯與存檔、衝突、唯讀分享與收回分享、附件、只允許檢視、產生新金鑰、讀不到設定，以及各項記錄。
- **同時使用兩台文件伺服器** (OxOOL 搭配 COOL 或 NCODS，34 項)：連不上時改用下一台與恢復、依負載平均分配、依檔案類型、
  只用勾選的伺服器、共用文件留在原本那台，以及只能檢視某種格式的伺服器。
- **信箱伺服器之間的請求** (12 項)：讀取內容之前的簽章、長度、內容雜湊、重送與大小檢查，以及在擁有者信箱伺服器上選擇文件伺服器。
- **Classic 網頁版與管理主控台**在實際瀏覽器中的畫面測試 (每種文件伺服器 62 到 63 項)。
- **原始碼掃描**：Semgrep (Java、JavaScript、機密資訊、資安稽核規則集)、SpotBugs 加 FindSecBugs、ShellCheck、所有正規表示式
  的特製長字串測試，以及 Zimbra 伺服器端編譯 zimlet 所需的 ES3 語法檢查；GitHub 上每次變更由 CodeQL 掃描。新發現的問題會讓
  發版檢查失敗。
- **安裝程式**：核對安裝包的 SHA-256；不跟隨符號連結；在 zimbra 擁有的目錄中只以 zimbra 身分寫入；擴充程式目錄屬於 root；
  從 LDAP 取得的 COS 名稱先驗證再使用。
- 發佈前先安裝在正式郵件伺服器上驗證。要回報問題請見 [SECURITY](../../SECURITY_zh-TW.md)。

## 限制

- 支援的文件伺服器：OxOffice Online (OxOOL)、Collabora Online (COOL) 與 Nextcloud Office Document Server (NCODS，經由 WOPI)。
  不支援經由 ONLYOFFICE Docs 自己 API 的連線方式。
- NCODS 要等最後一位編輯者關閉文件才會存檔 (見 [NCODS](#nextcloud-office-document-server-ncods))。編輯期間公事包的檔案有了
  新版本 (例如在 Zimbra 上傳) 時，這次的修改會另存成旁邊的 `名稱 (編輯衝突).docx`，新版本維持不變；編輯器裡不會告訴任何人，
  請留意這類副本。(OxOffice Online 與 Collabora Online 會在下次存檔時於編輯器中顯示衝突。)
- 不能新增空白文件，編輯器也不能「另存新檔」或重新命名。
- 郵件附件只能檢視；要編輯請先存到公事包。
- Modern 網頁版的部分已在執行中的 Network Edition 10.1.22 與 10.1.23 伺服器上檢查過 (公事包、窄視窗，以及兩人以 Collabora Online
  同時編輯一份文件)，但沒有測過每一種畫面與文件伺服器的組合。只要裝 Classic 網頁版的部分，請加上 `--no-modern`。Modern 網頁版在新的瀏覽器分頁
  開啟文件，窄視窗則開在同一個分頁。
- Zimbra NE 10.1.23 將 Modern 網頁版改為 Modern UI 5.0.0。Modern 部分已在 NE 10.1.23 (Modern UI 5.0.0) 測試，10.1.22 的
  Modern UI 4.x 也照常可用；Classic 網頁版不受影響。在 10.1.23 上，Zimbra 自己的一些舊版 Modern zimlet 會讓所有
  Modern zimlet 都無法啟動，請見[Modern 網頁版：Zimbra 10.1.23 上所有 Modern zimlet 都無法啟動](#modern-網頁版zimbra-10123-上所有-modern-zimlet-都無法啟動)。
- 多台信箱伺服器：轉送功能已內建，轉送的檢查也已測試，但還沒有在多台信箱伺服器的環境實際測試。
- 有多台文件伺服器時，開啟中的文件數由每台信箱伺服器各自計算 (有多台信箱伺服器時，上限請保留餘裕)，只閱讀的文件
  載入 5 分鐘後就不再計算。已經開在某台的文件，那台停機時要等它恢復才能開啟。
- 最近的工作階段與異常使用依信箱伺服器分別顯示 (管理主控台目前連線的那一台)。

## 從原始碼建置

只有開發時需要。`release.sh` 會把發行檔 (安裝包、安裝程式、SHA256SUMS) 建在 `dist/release/`。需要 JDK 17，
以及 Zimbra 伺服器上的這些 jar (`/opt/zimbra/lib/jars/`)，放在 `extension/lib-compile/`：`zimbrastore.jar`、
`zimbracommon.jar`、`zimbraclient.jar`、`zimbrasoap.jar`、`javax.servlet-api-3.1.0.jar`、`json.jar`、`mail-1.4.7.jar`、
`activation-1.1.1.jar`、`guava-28.1-jre.jar`、`commons-lang-2.6.jar`、`log4j-api-2.17.1.jar`、`log4j-core-2.17.1.jar`、
`httpclient-4.5.14.jar`、`httpcore-4.4.16.jar`、`commons-logging.jar`
(版本與 Zimbra 10.1 隨附的相同)。這些 jar 只用來編譯，不屬於本專案。

## 授權

[GNU Affero General Public License v3.0](../../LICENSE) (AGPL-3.0-only)。

## 免責聲明

本專案與 Synacor, Inc. (Zimbra) 及 OxOffice Online 的開發者無關，也未經其認可。Zimbra 與其他名稱是其各自所有者的商標。
使用風險自負，請先在非正式環境測試。
