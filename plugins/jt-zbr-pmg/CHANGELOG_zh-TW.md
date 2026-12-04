# 變更記錄 — jt-zbr-pmg

[English](CHANGELOG.md) | **繁體中文** | [日本語](CHANGELOG_ja.md)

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
