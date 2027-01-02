# jt-zimbra-plugins

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[![贊助](https://img.shields.io/badge/%E8%B4%8A%E5%8A%A9-Sponsor-e57000)](https://p.ecpay.com.tw/4CADF26)

**Zimbra Collaboration** 的外掛集：包含網頁版使用的 zimlet，以及把 Zimbra 與其他系統串接起來的伺服器 extension。每個外掛都有自己的資料夾、說明文件、變更記錄與版本號。

**網站：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/](https://jasoncheng7115.github.io/jt-zimbra-plugins/zh-TW.html)：所有外掛的介紹、畫面截圖與安裝指令。

## 外掛一覽

| 外掛 | 說明 | 網頁版 | 版本 |
|---|---|---|---|
| [jt-zbr-pmg](plugins/jt-zbr-pmg/README_zh-TW.md) | 整合 Proxmox Mail Gateway：在 Zimbra 內以單一登入開啟自己的垃圾郵件隔離區、讀信時顯示 PMG 判定資訊、信任/封鎖寄件者 | Classic、Modern | 1.1.10 |
| [jt-zbr-ai](plugins/jt-zbr-ai/README_zh-TW.md) | AI 助理：判讀是否為釣魚信 (固定規則加上你自己的 AI 伺服器)、郵件串摘要、翻譯、回信草稿、用一句話搜尋自己的信箱 (AI 搜尋)；不會自動寄出 | Classic、Modern | 1.2.8 |
| [jt-zbr-kanban](plugins/jt-zbr-kanban/README_zh-TW.md) | Zimbra 工作的看板、甘特圖與標記檢視：工作清單就是欄，拖曳卡片即可搬移或完成工作，支援共用清單、進度記錄與匯出；只有 zimlet，沒有伺服器擴充程式 | Classic、Modern | 1.3.0 |
| [jt-zbr-cal](plugins/jt-zbr-cal/README_zh-TW.md) | 把約會和工作放在一頁，適合一天有很多短約會的人：日檢視和清單檢視顯示完整主旨、空檔與時間重疊，工作就在旁邊，可以直接勾選完成；只有 zimlet，沒有伺服器擴充程式 | Classic、Modern | 1.1.0 |
| [jt-zbr-doc](plugins/jt-zbr-doc/README_zh-TW.md) | 線上文件：在自己的 WOPI 文件伺服器 (OxOffice Online、Collabora Online 或 NCODS) 上，檢視、編輯公事包與郵件附件中的 Word、Excel、PowerPoint 與 OpenDocument 檔案；每次存檔都是公事包的新版本 | Classic、Modern | 1.0.5 |
| [jt-zbr-dir](plugins/jt-zbr-dir/README_zh-TW.md) | LDAPS 通訊錄閘道：在公司網路外，Outlook 與 Thunderbird 也能經由 Zimbra 推送資料的唯讀閘道查詢公司通訊錄，使用另外的 LDAP 通訊錄連接密碼，並有防止整份抓取的限制；可選用 Active Directory、Samba AD 與 UCS 匯出 | Classic、Modern | 0.8.6 |
| [jt-zbr-who](plugins/jt-zbr-who/README_zh-TW.md) | 登入記錄：每位使用者都能看到自己的帳號在哪裡、什麼時候、用什麼程式登入過，以時間軸、世界地圖和清單呈現，並提示新的來源；管理者可以查看整台伺服器 | Classic、Modern | 0.10.0 |
| [jt-zbr-dlp](plugins/jt-zbr-dlp/README_zh-TW.md) | 外寄審核：寄到外部且符合規則的郵件，先留在 Zimbra 自己的郵件佇列，由另一個人核准後才寄出；網頁版、Outlook 和手機寄信都適用，不需要中繼主機 | Classic、Modern | 0.5.0 |
| [jt-zbr-2fa](plugins/jt-zbr-2fa/README_zh-TW.md) | Zimbra 開源版的雙因素認證：輸入密碼後，再輸入驗證器 App 的驗證碼；IMAP、POP3、SMTP、CalDAV、CardDAV 與 ActiveSync 使用應用程式代碼 | Classic | 0.9.4 |
| [jt-zbr-sso](plugins/jt-zbr-sso/README_zh-TW.md) | Zimbra 開源版的單一登入，支援 OpenID Connect 與 SAML 2.0；郵件程式與手機使用應用程式代碼 | Classic | 0.1.0 |

## 相容性

| 外掛 | Zimbra | 其他系統 |
|---|---|---|
| jt-zbr-pmg | 10.1 (已測試：OSE 10.1.21；NE 10.1.21、10.1.22、10.1.23，Modern UI 5.0.0) | Proxmox Mail Gateway 9.x (已在 9.1.4、9.1.9 測試) |
| jt-zbr-ai | 10.1 (已測試：OSE 10.1.21；NE 10.1.22、10.1.23，Modern UI 5.0.0) | OpenAI 相容的 AI 伺服器 (已測試：Ollama 與 gemma4:26b) |
| jt-zbr-kanban | 10.1 (已測試：OSE 10.1.21；NE 10.1.22、10.1.23，Modern UI 5.0.0) | 無 |
| jt-zbr-cal | 10.1 (已測試：OSE 10.1.21；NE 10.1.23，Modern UI 5.0.0) | 無 |
| jt-zbr-doc | 10.1 (已測試：OSE 10.1.21；NE 10.1.22、10.1.23，Modern UI 5.0.0) | WOPI 文件伺服器 (已測試 OxOffice Online Community 5.0.1、Collabora CODE 26.04、以 Euro-Office DocumentServer 9.3.8 執行的 NCODS) |
| jt-zbr-dir | 10.1 (已測試：OSE 10.1.21；NE 10.1.23，Modern UI 5.0.0) | LDAPS 郵件軟體 (已測試 Thunderbird 153 ESR；Outlook 尚未測試)；選用 Windows Server AD、Samba AD DC、UCS (已測試 Windows Server 2016、Samba 4、UCS 5.2) |
| jt-zbr-who | 10.1 (已測試：OSE 10.1.21、NE 10.1.23) | 選用：名稱查詢可用 jt-ipam 或 DNS，地點查詢可用 jt-ipam 或 MaxMind GeoLite2 |
| jt-zbr-dlp | 10.1 (已測試：OSE 10.1.21；NE 10.1.23 的安裝與頁面，尚未測試實際攔下郵件) | 無 (選用：讀取 PDF 需要 poppler-utils 套件，辨識圖片需要 tesseract-ocr，AI 檢查需要相容 OpenAI 的伺服器) |
| jt-zbr-2fa | 10.1 (已測試：OSE 10.1.21；不提供 NE 版：NE 已內建雙因素認證，兩者會互相衝突) | 驗證器 App (TOTP)；選用 Z-Push (已用與 Z-Push 相同的請求測試，尚未用真正的手機測試) |
| jt-zbr-sso | 10.1 (已測試：OSE 10.1.21；不提供 NE 版：NE 已隨附 SAML 單一登入，兩者可能互相衝突) | 支援 OpenID Connect 或 SAML 2.0 的身分識別提供者 (已測試 Keycloak 26；Microsoft Entra ID 尚未測試)；選用 Z-Push |

## Repo 結構

```
plugins/<外掛>/
├─ README.md、README_zh-TW.md、README_ja.md   外掛的完整說明
├─ CHANGELOG.md、CHANGELOG_zh-TW.md、CHANGELOG_ja.md
├─ zimlet-classic/      Zimbra Classic 網頁版的 zimlet
├─ zimlet-modern/       Zimbra Modern 網頁版的 zimlet
├─ extension/           Zimbra 伺服器 extension（Java）
└─ <系統>/              安裝在其他系統上的元件，例如 pmg/
```
每個外掛各自發布版本，tag 格式為 `<外掛>-v<版本>`，例如 `jt-zbr-pmg-v0.4.7`。

## 共通說明

- **建置伺服器 extension** 需要 JDK 17，以及從 Zimbra 伺服器 (`/opt/zimbra/lib/jars/`) 複製的幾個 jar。這些 jar 只用於編譯，不屬於本 repo；各外掛的 README 會列出需要哪些。
- **開放 zimlet 給使用者**：`zmzimletctl deploy` 會自動在 `default` COS 啟用 zimlet。若要先開放給特定使用者，每次部署後都要把它從 `default` 移除，再於其他 COS 啟用：
  ```
  zmprov mc default -zimbraZimletAvailableZimlets +<zimlet>
  zmprov mc <cos> +zimbraZimletAvailableZimlets +<zimlet>
  zmprov fc zimlet
  ```
- 安裝或升級伺服器 extension 需要重新啟動 mailboxd (`zmmailboxdctl restart`)。請先在非正式環境測試。

## 安全性

回報安全性問題的方式請見 [SECURITY_zh-TW.md](SECURITY_zh-TW.md)。

## 贊助

這些外掛由 Jason Cheng 開發與維護。如果覺得有幫助，歡迎贊助，讓專案能持續更新與修補安全問題。

[![贊助](https://img.shields.io/badge/Sponsor-%E8%B4%8A%E5%8A%A9-e57000?style=for-the-badge)](https://p.ecpay.com.tw/4CADF26)

- 透過綠界科技付款，支援信用卡、ATM 與超商代碼
- 贊助是自願支持，不包含技術支援或其他服務

## 授權

除非外掛另有說明，皆採用 [GNU Affero General Public License v3.0](LICENSE)(AGPL-3.0-only)。

## 免責聲明

本專案與 Synacor, Inc.(Zimbra) 及各外掛所串接系統的廠商無任何關聯，亦未獲其背書。所有商標皆屬於各自的所有者。使用風險請自行承擔。
