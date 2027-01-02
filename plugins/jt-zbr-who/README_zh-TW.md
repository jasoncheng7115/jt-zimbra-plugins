# jt-zbr-who v0.10.0

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[jt-zimbra-plugins](../../README_zh-TW.md) 的一部分。

**讓每位使用者看到自己的 Zimbra 帳號在哪裡、什麼時候、用什麼程式登入過**，以時間軸、世界地圖和清單呈現。
Zimbra 會把每次登入寫進記錄檔，但只有管理者才能到伺服器上查看。這一頁放在 Classic 網頁版的**喜好設定**與 Modern 網頁版的**設定**裡；
管理者則可以在管理主控台查看整台伺服器的登入記錄。

## 功能

- **時間軸**：最近 24 小時、7 天或 30 天的成功與失敗登入，網頁信箱、IMAP 與 POP3、SMTP、手機同步、CalDAV 與其他各自一列。
  第一次出現的來源會標示出來。
- **世界地圖**：從哪裡登入。外部來源集中在同一個地區時，地圖會自動放大。
- **登入記錄**：裝置或程式、方式、來源、最近一次、次數與結果。使用 ActiveSync 同步的手機，查得到 Apple 型號代碼時會顯示型號
  (例如 iPhone 16、iPad Air)；訂閱的行事曆會顯示讀取它的程式。
- **來源統計**：最常從哪些 IP 登入，包含名稱、地點、成功與失敗的次數。
- **共用存取**：誰用哪個帳號登入讀取您共用的資料夾，例如訂閱共用行事曆。對方在自己信箱裡開啟的，以及外部訪客讀取的，
  不會列出，因為 Zimbra 沒有記下是誰。
- **新的來源**：圖表上方會詢問是不是您本人。選「不是我」會引導您變更密碼，並登出其他所有裝置。不會自動鎖定帳號。
- **管理者**：整台伺服器，或所有信箱伺服器合計的登入、成功與失敗最多的帳號與來源、某個 IP 嘗試過哪些帳號，以及單一帳號的記錄。
- **多台信箱伺服器**：不論在哪一台登入，都會列在同一頁。管理者看得到是哪一台伺服器，也可以只看其中一台。
  有伺服器沒有回應時，頁面會說明記錄不完整。
- **IP 的名稱與地點**：名稱可從 DNS (PTR) 或 [jt-ipam](https://github.com/jasoncheng7115/jt-ipam) 查詢；地點可從 jt-ipam 或 MaxMind GeoLite2 (需自備帳號) 查詢。兩者都是選用。
- 支援正體中文、英文、日文；淺色與深色配色跟隨 Zimbra。

## 畫面

圖片中的名稱、IP 和數字都是虛構的。

**時間軸與登入記錄**

![時間軸與登入記錄](docs/screenshots/time-zh_TW.png)

**世界地圖**

![世界地圖](docs/screenshots/map-zh_TW.png)

**外部來源集中在同一個地區時，地圖會自動放大**

![外部來源集中在同一個地區時，地圖會自動放大](docs/screenshots/home-zh_TW.png)

**來源統計**

![來源統計](docs/screenshots/sources-zh_TW.png)

**共用存取：誰用哪個帳號登入讀取**

![共用存取：誰用哪個帳號登入讀取](docs/screenshots/shared-zh_TW.png)

**Modern 網頁版：設定**

![Modern 網頁版：設定](docs/screenshots/modern-zh_TW.png)

**Modern 網頁版：世界地圖**

![Modern 網頁版：世界地圖](docs/screenshots/modern-map-zh_TW.png)

**「不是我」：變更密碼、登出其他所有裝置**

![「不是我」：變更密碼、登出其他所有裝置](docs/screenshots/notme-zh_TW.png)

**管理主控台：整台伺服器**

![管理主控台：整台伺服器](docs/screenshots/admin-zh_TW.png)

**管理主控台：地圖與來源**

![管理主控台：地圖與來源](docs/screenshots/admin-map-zh_TW.png)

**管理主控台：設定**

![管理主控台：設定](docs/screenshots/admin-settings-zh_TW.png)

## 需求

Zimbra 10.1，Open Source Edition 或 Network Edition，安裝在信箱伺服器上。**Classic** 網頁版可以使用；
Network Edition 的 **Modern** 網頁版也可以使用。安裝程式會依伺服器有的網頁版安裝對應的頁面。

## 安裝

在每一台信箱伺服器上以 root 執行：

```bash
curl -fsSLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-who-v0.10.0/jt-zbr-who-install.sh
bash jt-zbr-who-install.sh --accounts user@example.com   # 先讓幾個帳號試用
bash jt-zbr-who-install.sh                               # 為所有服務等級啟用
bash jt-zbr-who-install.sh --all-users                   # 試用之後，改為所有人啟用
bash jt-zbr-who-install.sh --uninstall                   # 移除；加上 --purge 會一併刪除記錄
```

mailboxd 需要重啟一次，安裝程式會先詢問 (加上 `--no-restart` 則由您自行重啟)。第一次啟動時，會匯入 Zimbra 記錄檔裡還留著的登入。
升級時會保留設定、記錄和啟用範圍。使用者重新載入網頁版後，就會在**喜好設定 > 登入記錄**看到這一頁。

設定位置：管理主控台的**首頁 > 設定 > jt-zbr-who**。

- 記錄預設保留 90 天，使用者可查看 30 天，兩者都可以更改。
- 請把 Zimbra 自己的 Proxy 與郵件伺服器的 IP 設定到 `zimbraMailTrustedIP`。沒有設定時，Zimbra 對部分登入只會記下 Proxy 的 IP，
  這一頁也就只能顯示那個 IP。
- 有多台信箱伺服器時，請在每一台安裝相同的版本，並設定相同的天數；設定只套用到單一伺服器。伺服器之間透過 Zimbra 的管理連接埠
  (7071) 互相查詢，這個連接埠在伺服器之間必須可以連線，Zimbra 本身也需要。
- Zimbra 前面有反向代理時，反向代理必須用 `X-Forwarded-For` 傳遞使用者的 IP。由內部網路的代理提供的 IP 會當成來源。

## 資料與隱私

- 使用者只能看到自己帳號的登入，而且不包含帳號建立之前的記錄。管理頁面需要全域管理者權限。
- 有多台信箱伺服器時，記錄留在登入發生的那一台。其他伺服器只在顯示頁面時取得需要的部分，使用 Zimbra 自己的系統帳號；
  使用者和管理者的工作階段都不能直接取得。
- 儲存的內容：帳號、時間、方式、IP、程式、結果與次數。Zimbra 的記錄檔裡沒有密碼，這裡也不會儲存密碼。
- 記錄存放在 `/opt/zimbra/data/jt-zbr-who`，只有 `zimbra` 使用者能讀取，超過保留天數就會刪除。
- 沒有使用 jt-ipam 和 MaxMind 時，只有 DNS 查詢會離開伺服器，而且可以關閉。使用 MaxMind 時，資料庫會下載到伺服器上查詢，IP 不會傳給 MaxMind。
  使用 jt-ipam 時，IP 會在您自己的 jt-ipam 伺服器上查詢。
- jt-ipam 的 token 和 MaxMind 的金鑰存放在只有 `zimbra` 使用者能讀取的檔案裡，不會再顯示。

## 限制

- 有多台信箱伺服器時，每一台都要安裝 0.10 以上的版本。沒有安裝或沒有回應的伺服器，頁面會列為缺少。已從 Zimbra 移除的伺服器，
  它的記錄不會再顯示。各伺服器的時鐘必須同步。
- 只有郵件傳送服務的伺服器 (沒有信箱服務的 MTA) 不能安裝本外掛。登入會從檢查密碼的信箱伺服器取得，
  用不存在的帳號嘗試寄信則不會列出。
- 有多台伺服器並從較早的版本升級時，升級之前失敗的寄信登入，在管理者的總覽裡可能會計算兩次，直到這些記錄過期刪除。
- 程式名稱由用戶端自己提供，有些程式不會提供。地點由 IP 推估，不一定準確。
- 這裡的記錄以 Zimbra 的記錄檔為準。內部網路的裝置如果提供另一個 IP 作為來源，會採用那個 IP。
  請讓 `zimbra_additional_logging` 維持關閉 (Zimbra 的預設值)：開啟後，用戶端傳來的文字會未經檢查就寫進記錄檔。
- 目前還不會顯示使用預先驗證金鑰的單一登入。
- 目前還沒有新來源的郵件通知。

## 從原始碼建置

執行 `bash release.sh` (需要 JDK 17 與 Python 3；Zimbra 的程式庫放在 `extension/lib-compile/`，請見 `extension/build.sh`)。
地圖的輪廓來自 [Natural Earth](https://www.naturalearthdata.com/) (公有領域)。

## 授權

AGPL-3.0，請見 [LICENSE](../../LICENSE)。這是獨立專案，與 Synacor 沒有關係。Zimbra 是 Synacor, Inc. 的商標。
