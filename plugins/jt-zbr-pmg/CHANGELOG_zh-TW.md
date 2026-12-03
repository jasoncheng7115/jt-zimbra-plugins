# 變更紀錄 — jt-zbr-pmg

[English](CHANGELOG.md) | **繁體中文** | [日本語](CHANGELOG_ja.md)

## 0.4.7

### 安裝
- 兩台主機共用的**一行安裝程式** `jt-zbr-pmg-install.sh`：下載預先建置的安裝包並核對 SHA-256，不需要自行建置。
- 新的 Zimbra 伺服器以 **一次性 token**（1 小時內有效）向 PMG 登記；PMG 端安裝程式會直接印出 Zimbra 上要執行的完整指令。
- 升級使用同一個指令；設定、金鑰與 COS 啟用狀態都會保留。只有 extension 本身有變更時才會重新啟動 mailboxd（extension 改為獨立版本號）。
- 新增 `--uninstall`（Zimbra 伺服器會自行在 PMG 註銷金鑰）與 `--purge`。
- PMG：`jt-zbr-pmg check` 檢查前提條件並說明修正方式；`jt-zbr-pmg version`。

### 啟用 antispam 的 Zimbra 伺服器上的判定資訊列
- Zimbra 本身的 antispam（amavis）會刪除所有 `X-Spam-*` 標頭，包括 PMG 的 `X-SPAM-LEVEL`，導致這類伺服器無法顯示判定資訊列。安裝程式現在會在 PMG 的 **Modify Header** 規則加上 `X-PMG-Spam-Info` 標頭（`jt-zbr-pmg add-header`，可用 `--no-header` 略過），zimlet 會優先讀取它。只有修改之後收到的郵件才會顯示資訊列。

### 其他
- 工具列按鈕改為「**外掛專案網站**」（含圖示），取代「原始碼」。
- 觸發頻率限制的登記嘗試也會寫入稽核紀錄。

## 0.4.5 — 首次公開版本

### Proxmox MG 頁籤（Classic 網頁版）
- 在 Zimbra 內以單一登入開啟使用者自己的 PMG 原生垃圾郵件隔離區，不必再登入一次。
- PMG 隔離區認證可維持 `ldap`；垃圾郵件報告信中不含登入憑證。
- 登入 Zimbra 後在背景載入；認證期間顯示進度畫面；發生錯誤時可重試。
- PMG 頁面跟隨 Zimbra 的介面語言（英文、繁體中文、日文）與 skin 的明暗。
- 頁籤上顯示隔離區的新郵件數量。
- 在此頁籤隱藏 Zimbra 左側欄；工具列提供「重新載入」與「原始碼」按鈕。

### 讀信畫面
- PMG 判定資訊列：垃圾郵件分數與等級、SPF 結果、寄件伺服器、PMG 主旨標記，並可展開查看所有命中的規則。
- 信任寄件者、封鎖寄件者、封鎖寄件網域；畫面較窄時按鈕會自動縮成圖示。

### 其他操作入口
- 郵件清單右鍵選單 **Proxmox MG ▸**（信任／封鎖寄件者或網域，可一次選多封）。
- Zimlet 面板的「Proxmox MG」：開啟隔離區、重新載入、原始碼；把郵件拖曳到這裡即可封鎖寄件者。

### 伺服器端
- Zimbra extension 提供 zimlet 使用的 JSON API（需要 Zimbra 工作階段與 CSRF token）。
- PMG 端元件：只有一支由 socket 啟動的程式，以 systemd 隔離執行，不常駐、不新增系統帳號。
- 伺服器間 API 採用雙向 TLS；用戶端金鑰在 Zimbra 伺服器上產生、在 PMG 以指紋固定，並在到期前自動輪替。
- 允許名單／封鎖清單的修改與隔離區數量，都以使用者自己的 ticket 透過 PMG REST API 進行。
