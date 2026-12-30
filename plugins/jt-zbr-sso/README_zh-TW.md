# jt-zbr-sso v0.1.0

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

屬於 [jt-zimbra-plugins](../../README_zh-TW.md)。

**Zimbra 開源版 (OSE) 的單一登入。** 使用者在公司的身分識別提供者登入 (OpenID Connect 或 SAML 2.0，例如 Keycloak 或 Microsoft
Entra ID)，就能開啟網頁信箱；密碼規則、雙因素認證與停用帳號都在那裡統一管理。郵件程式與手機沒辦法使用登入頁，改用「應用程式
代碼」：IMAP、POP3、SMTP、CalDAV、CardDAV，以及透過 Z-Push 的 ActiveSync。不修改 Zimbra 的任何檔案：外掛只有一個擴充
元件與兩個 zimlet，使用 Zimbra 本來就提供的介面。

## 功能

- **每個郵件網域各自設定**，可以使用不同的身分識別提供者。
- **支援 OpenID Connect 與 SAML 2.0**：使用 SAML 時可以直接貼上提供者的中繼資料，也能下載本服務的中繼資料。
- **三種登入方式**：關閉、與密碼並用 (適合試用，不影響其他人)、只用身分識別提供者。
- **先測試才能啟用**：完成一次測試登入之後，才能切換到新的登入方式。之後若變更與身分識別提供者的連線設定，新的值要等測試登入
  成功才會套用，在此之前仍使用原本的設定。
- **帳號連結**：第一次登入時，以身分識別提供者驗證過的郵件地址找到信箱，之後只認固定識別碼。日後改名或地址轉給別人，都不會
  開啟別人的信箱。也可以改由管理員逐一連結。
- **應用程式代碼**給郵件程式與手機使用，每個程式一組，建立前必須在身分識別提供者重新登入。代碼不能開啟網頁信箱。超過 30 天
  (可調整) 沒有在身分識別提供者登入時，代碼就會停用，因此離職人員的代碼不會一直有效。
- **登出**會同時結束身分識別提供者的登入階段 (OpenID Connect)。反過來，提供者支援 back-channel logout 時，使用者在那裡登出，
  或那裡的管理員結束其登入階段，這裡的網頁信箱也會一併登出。
- **保留 Zimbra 密碼的帳號**：管理主控台維持原本的登入方式，另可指定供緊急情況使用的帳號，身分識別提供者停擺時仍有辦法進入。
- **管理主控台**頁面 (首頁 > 設定 > jt-zbr-sso，只限全域管理員)：設定、測試登入、帳號連結與封鎖，以及問題提示。
- **由外部檢查**：每 10 分鐘確認外掛、身分識別提供者、憑證與時間是否正常，有問題時寫入系統記錄並寄信通知管理員。
- **一行指令還原**：`jt-zbr-sso-undo --all` 會恢復各網域原本的登入方式，管理主控台無法使用時也能執行。
- 英文、繁體中文 (台灣)、日文。

## 各種連線方式

| 連線方式 | 只用身分識別提供者時 |
|---|---|
| 網頁信箱 (Classic) | 在身分識別提供者登入 |
| IMAP, POP3, SMTP | 應用程式代碼 |
| CalDAV, CardDAV | 應用程式代碼 |
| 透過 Z-Push 的 ActiveSync | 應用程式代碼，Z-Push 要先改一項設定 (見下方) |
| 管理主控台 | Zimbra 密碼，維持不變 |

## 畫面

**管理主控台：身分識別提供者的設定**

![管理主控台：身分識別提供者的設定](docs/screenshots/admin-form-zh_TW.png)

**郵件程式使用的應用程式代碼，只顯示一次**

![郵件程式使用的應用程式代碼，只顯示一次](docs/screenshots/codes-new-zh_TW.png)

## 需求

- Zimbra 開源版 10.1。已在 Ubuntu 22.04 的 10.1.21 測試。
- 支援 OpenID Connect (信箱伺服器要能以 HTTPS 連線到它) 或 SAML 2.0 的身分識別提供者。
- 網頁信箱使用 HTTPS，而且主機名稱已登記為該網域的虛擬主機名稱 (`zimbraVirtualHostname`)。
- 信箱伺服器的 root 權限；需要重新啟動 mailboxd 一次 (網頁信箱、IMAP 與 ActiveSync 中斷一到兩分鐘)。
- 兩邊伺服器的時間要正確 (NTP)。

## 安裝

在信箱伺服器上以 **root** 執行：

```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-sso-v0.1.0/jt-zbr-sso-install.sh
bash jt-zbr-sso-install.sh
```

只是安裝不會影響使用者。選項：`--yes` (不詢問直接重新啟動)、`--no-restart`、`--mailto <地址>` (收到告警的人)、
`--package <檔案>`、`--zpush`、`--uninstall`、`--purge`、`--help`。

## 設定

1. 在身分識別提供者註冊一個網頁應用程式：機密用戶端，使用授權碼流程與 PKCE (S256)。
   - **Keycloak**：Client authentication 開啟，只保留 Standard flow。
   - **Microsoft Entra ID**：平台選擇「Web」，並建立用戶端密碼。
2. 開啟管理主控台 > 首頁 > 設定 > jt-zbr-sso，選擇網域，填入身分識別提供者網址 (issuer)、用戶端識別碼與密鑰，然後儲存。
3. 把畫面上顯示的重新導向網址與登出後的網址，填回身分識別提供者。請照原樣填寫，不要使用萬用字元：每個郵件網域都有自己的重新
   導向網址，回應才不會送到別的網域。第三個網址供提供者發起登出使用，可以不填；在 Keycloak 是
   「Backchannel logout URL」，Keycloak 必須能連線到這個網址，並信任網頁信箱的憑證。Microsoft Entra ID 沒有這種登出方式。
4. 按「測試登入」，確認顯示的 Zimbra 帳號正確。
5. 先選「與密碼並用」。試用的人直接開啟
   `https://信箱主機/service/extension/jt-zbr-sso/login?d=網域`。
6. 請大家準備好之後，改選「只用身分識別提供者」。「郵件程式可用舊密碼至」可以留一段轉換期間，讓使用者逐一更換郵件程式的
   密碼。

使用 Entra ID 時，固定識別碼請選「oid」；其郵件地址通常沒有驗證標記，因此第一次登入請選「由管理員逐一連結」，或在使用者無法
自行變更登入名稱的前提下選「以使用者名稱連結」。

### SAML 2.0

身分識別提供者兩種都支援時，建議使用 OpenID Connect，登出與設定都比較簡單。

1. 通訊協定選擇 SAML 2.0，貼上提供者的中繼資料後儲存。畫面會顯示本服務的名稱 (entity ID) 與接收回應的網址；前者同時也是本服務
   中繼資料的下載網址。
2. 把這兩項登記在身分識別提供者。提供者必須簽署回應 (RSA 或 ECDSA，SHA-256 以上)、使用 exclusive canonicalization，而且不能
   加密聲明。
   請把提供者設定為只接受有本服務簽章的請求 (憑證在本服務的中繼資料裡)，再把「提供者會拒絕未簽章的請求」改為「是」。沒有這項
   設定時無法建立應用程式代碼，因為 SAML 回應無法可靠地證明使用者剛剛重新輸入過密碼。
   - **Keycloak**：用戶端類型選 SAML，Name ID format 選「persistent」並開啟「Force name ID format」，開啟「Sign assertions」
     與「Client signature required」(匯入本服務的憑證或中繼資料)，關閉「Encrypt assertions」，
     Canonicalization method 選「EXCLUSIVE」，再新增一個 mapper，以屬性送出郵件地址。
3. 固定識別碼可以是 persistent NameID，或不會改變的屬性，不要使用郵件地址或使用者名稱。SAML 沒有「已驗證」的標記，只有在使用者
   無法自行變更郵件地址時，才選擇以屬性中的郵件地址連結。
4. 網頁信箱的主機名稱必須是該郵件網域的虛擬主機名稱。回應是從提供者的網頁以表單送來的，因此外掛會把提供者的主機名稱加入該
   郵件網域的 `zimbraCsrfAllowedRefererHosts`；刪除設定或改用其他提供者之後，網域清單中的項目會自動移除。多個郵件網域共用
   同一個主機名稱時，請自行把提供者的主機加到全域清單 (`zmprov mcf +zimbraCsrfAllowedRefererHosts <主機>`)，
   並重新啟動 mailboxd。

### 多台信箱伺服器

每一台都要安裝。設定只在一台上進行，完成後以安全的方式把 `/opt/zimbra/conf/jt-zbr-sso` 目錄複製到其他伺服器 (擁有者
zimbra、權限 700)，並在那些伺服器上重新啟動 mailboxd。

### 透過 Z-Push 的 ActiveSync

1. 在信箱伺服器執行 `bash jt-zbr-sso-install.sh --zpush`，會印出一行給 Z-Push 的設定。
2. 把這一行放進 Z-Push 的 Zimbra backend 設定 (`backend/zimbra/config.php`)。裡面有一個秘密名稱，請當成密碼保管。
3. 使用者在手機上輸入應用程式代碼。

其他網域的帳號照常使用原本的密碼。同時安裝 jt-zbr-2fa 時，Z-Push 請填 jt-zbr-sso 的名稱：啟用雙因素認證的帳號會自動轉由
jt-zbr-2fa 處理。

## 給使用者

1. 開啟網頁信箱，會自動前往公司的登入頁。
2. 每一個郵件程式或手機：右上角自己的名字 > 應用程式代碼 > 輸入名稱 > 建立應用程式代碼。在小視窗中重新登入，再把產生的
   代碼填在該程式原本輸入密碼的地方。

## 無法登入時

保留 Zimbra 密碼的帳號可以從 `https://信箱主機/?ignoreLoginURL=1` 登入。要讓所有人恢復原本的密碼登入，在信箱伺服器上執行：

```
jt-zbr-sso-undo --all
```

擴充元件無法載入時，Zimbra 會拒絕這些網域的所有密碼，不會放行。檢查程式 (`jt-zbr-sso-check`，systemd timer) 會寄信通知；
`jt-zbr-sso-check --print` 會顯示目前狀態。升級 Zimbra 之後請執行一次。

## 移除

```
bash jt-zbr-sso-install.sh --uninstall
```

移除前會先恢復各網域原本的登入方式。設定會保留，`--purge` 會一併刪除。

## 限制

- 以 Keycloak 26 實際測試。Microsoft Entra ID 依其文件支援，尚未實際測試。
- SAML：必須從 Zimbra 開始登入，不能從提供者的入口網頁直接進入。不支援加密的聲明與單一登出：登出只會結束這裡的登入階段，提供者的
  登入階段仍會繼續。已用 Keycloak 26 測試。
- 在身分識別提供者停用某人之後，除非提供者送出登出訊息，否則已經開啟的網頁信箱會持續到登入階段到期。要立即結束，請在管理主控台
  封鎖該帳號，其應用程式代碼也會同時停用。Zimbra 把登入記錄存放在 LDAP 以外 (`zimbraEphemeralBackendURL`) 時，登入階段在到期之前
  不會完全結束。
- 有多台信箱伺服器時，提供者的登出訊息只會送到其中一台。如果當初是在另一台登入，該使用者的所有網頁登入階段都會結束。
- 不提供 Zimbra Network Edition 版：NE 已隨附 SAML 單一登入，兩者可能互相衝突 (未測試)，安裝程式在那裡會拒絕執行。
- 尚未測試：多台信箱伺服器、真正的手機透過 Z-Push 連線 (已用與 Z-Push 相同的請求測試)。
- 「只用身分識別提供者」管的是密碼。Zimbra 本身不需要密碼的登入方式若已設定，仍然可以使用：網域的 preauth 金鑰
  (`zimbraPreAuthKey`)、SPNEGO 與用戶端憑證。
- 更換身分識別提供者、固定識別碼的種類或郵件網域名稱之後，原本的連結就不再適用，請在頁面上按「解除全部連結」。每個帳號會在下次登入時重新連結。
- Zimbra 有開啟帳號鎖定政策時，郵件程式若一直用舊密碼重試，可能會鎖住帳號，連網頁信箱也無法登入。請設定轉換期間，或在切換當天
  更新郵件程式。
- 原本的 `zimbraAuthMech` 只能是 zimbra、ldap 或 ad。
- 只有「只用身分識別提供者」時才有應用程式代碼。
- 開源版沒有手機版網頁。手機或小螢幕登入後，Zimbra 會關閉網頁信箱；此時會出現說明頁，可以改為開啟電腦版網頁信箱。
- 有自訂 zimlet 清單的帳號，不會自動取得建立應用程式代碼的 zimlet。安裝程式會顯示數量與處理指令。
- 獨立的 IMAP 服務 (`imapd`) 不會載入擴充元件，這些網域在那裡無法登入。請使用 mailboxd 內建的 IMAP，也就是預設方式。

## 安全

- 登入採用授權碼流程，搭配 PKCE、state 與 nonce。每次登入只能使用一次，10 分鐘內有效，而且只能在開始登入的那個瀏覽器完成。
- 識別權杖會檢查簽章 (只接受非對稱演算法)、發行者、對象、有效時間與 nonce。用戶端密鑰與權杖不會送到瀏覽器的指令碼，也不會寫入
  記錄。
- SAML 回應也有同等的檢查：只接受設定中的憑證所做的簽章、只能有一份聲明，並核對發行者、對象、接收網址、有效時間與所對應的請求。
  含有文件類型宣告或外部實體的內容一律拒絕。
- 管理員帳號不能透過身分識別提供者登入，也不能連結。
- 設定與用戶端密鑰放在信箱伺服器的 `/opt/zimbra/conf/jt-zbr-sso` (權限 600)，不在 LDAP。應用程式代碼只儲存加鹽的雜湊。
- 登入、拒絕的原因、連結、封鎖與設定變更都會記錄在 Zimbra 的記錄檔。
- 發現安全問題時請私下回報，見 [SECURITY_zh-TW.md](../../SECURITY_zh-TW.md)。

### 這一版做過的檢查

- 以 Keycloak 測試 OpenID Connect：登入、登出、連結、封鎖、應用程式代碼用於 IMAP、POP3、SMTP 與 CalDAV (123 項)；說謊、緩慢或停擺的提供者，屬於其他郵件網域的授權碼，偽造的登出訊息 (90 項)。
- 以 Keycloak 測試 SAML (70 項)，以及 77 種偽造或損壞的 SAML 回應，例如移動過的簽章與過弱的演算法。
- 在實際瀏覽器中測試管理主控台與 Classic 網頁版 (29 項)，以及 Chrome 的 cookie 規則下的 SAML (11 項)，三種語言各一次；擴充元件遺失、還原登入方式與移除 (45 項)；與 jt-zbr-2fa 並存 (37 項)。
- 獨立的安全審查，重複進行到沒有必須修正的問題為止；以 Semgrep、SpotBugs 加 FindSecBugs、ShellCheck 掃描，GitHub 上每次變更由 CodeQL 掃描。
- 安裝程式會核對安裝包的 SHA-256。發布前先安裝在正式郵件伺服器上，確認對使用者沒有任何影響；透過提供者的登入則在測試伺服器上測試。

## 變更記錄

見 [CHANGELOG_zh-TW.md](CHANGELOG_zh-TW.md)。

## 授權

[AGPL-3.0](../../LICENSE)。隨附的 Nimbus JOSE + JWT 採用 Apache License 2.0。
