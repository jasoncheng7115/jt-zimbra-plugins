# 變更記錄 — jt-zbr-dir

[English](CHANGELOG.md) | **繁體中文** | [日本語](CHANGELOG_ja.md)

## 0.1.0

第一個公開版本：透過另一個唯讀閘道 (由 Zimbra 推送資料)，讓 Outlook 與 Thunderbird 以 LDAPS 查詢公司通訊錄。

- **閘道 `jt-zbr-dir-gw`** (Go，單一靜態執行檔，systemd 服務)：唯讀的 LDAPS 伺服器 (Bind、Search、Unbind、Abandon、
  Root DSE)；只提供 LDAPS，不開 389，也不提供 StartTLS。可以裝在另一台主機 (A 模式，建議)，或和 Zimbra 裝在同一台 (B 模式)。
- **只推送**：Zimbra 擴充元件以 TLS 1.3 推送發布的項目與密碼雜湊，兩端都以固定指紋驗證憑證，每個請求都有簽章與序號；
  每分鐘也向閘道取回事件與統計。閘道不會連到 Zimbra 或 AD，也沒有 Zimbra 或 AD 的帳號密碼。
- **LDAP 通訊錄連接密碼**，和信箱密碼分開：每人最多 3 組，每台裝置一組；由系統產生 (24 字元，只顯示一次)，或在複雜度規則下
  自設；建立前要再輸入一次 Zimbra 密碼；有效期限 (預設 365 天)；撤銷立即生效，已連線的連線也會中斷。
- **使用者 zimlet**：Classic 網頁版 (Zimlet 面板) 與 Modern 網頁版 (整合)：密碼清單、建立與撤銷、Outlook 與 Thunderbird
  的設定步驟、最近 30 天的登入。只限使用者自己登入時使用 (從管理主控台以「檢視郵件」開啟的信箱不能使用)。
- **管理主控台頁面**：總覽 (狀態燈號與告警)、圖表、設定 (發布的網域與欄位附預覽、可見群組、排除、限制、安全、密碼規則、
  安全閥、通知信)、使用者與密碼、**瀏覽通訊錄**、AD 匯出工具、記錄與健康狀態、LDAPS 憑證 (閘道產生的 CSR、上傳簽好的憑證)。
- **防止整份抓取**：拒絕「列出全部」的條件、最少搜尋字數、每次最多 50 筆、每個帳號與每個 IP 位址的每日上限；沒有發布的
  欄位不能拿來搜尋。
- **在 GAL 中隱藏的帳號**也可以建立 LDAP 通訊錄連接密碼、登入並搜尋其他人，但任何搜尋或讀取 (包括本人) 都找不到他們；
  管理員可以關閉 (預設開啟)。
- 支援 Thunderbird 的快速搜尋與自動完成：email 條件中間的部分只比對 @ 前面，無法列出整個網域。連線後可以等 60 秒再登入
  (Thunderbird 連線後才詢問密碼)。Thunderbird 153 的預設查詢 (要求約 110 個屬性、從「帳號中心」建立的通訊錄以 base 範圍查詢)
  也能正確回應。
- **登入保護**：拒絕匿名、空白密碼與 SASL 登入；所有失敗都回應同一個錯誤、做相同的工作量；登入失敗會暫時封鎖 IP 位址並延遲
  該帳號的回應，但不會鎖住帳號；緊急模式。
- **AD 匯出工具**：Windows Server AD (PowerShell、gMSA、不存放密碼)、Samba AD DC 與 Univention Corporate Server (UCS)
  (Linux 版)；唯讀讀取 OU 樹與人員，快照有簽章，以一次性登記碼登記；大幅變動時由安全閥保留。
- **記錄**：閘道登入寫入 Zimbra 的 `audit.log` (`protocol=jt-zbr-dir`)，管理員操作 (`cmd=JtZbrDirAdmin`)，摘要寫入
  `mailbox.log`；寄給使用者的通知信與寄給管理員的告警信。
- 多台信箱伺服器：由一台推送伺服器負責，其他伺服器把 zimlet 的請求轉送給它。
- 一支安裝程式涵蓋 Zimbra 端、閘道 (`--gateway`、`--gateway --local`) 與 Linux 版 AD 匯出工具 (`--adexport`)，並核對安裝包的
  SHA-256。Zimbra 端需要重新啟動 mailboxd。
- 已在 Zimbra OSE 10.1.21 與 Zimbra NE 10.1.23 (Ubuntu 22.04；Classic 與 Modern zimlet，Modern UI 5.0.0) 搭配 Thunderbird 153 ESR
  測試；匯出工具已在 Windows Server 2016、Samba 4 AD DC 與 UCS 5.2 測試。Outlook 還沒有測試。
- 三種語言：English、繁體中文、日本語。
