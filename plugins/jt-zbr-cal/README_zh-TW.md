# jt-zbr-cal v1.1.0

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[jt-zimbra-plugins](../../README_zh-TW.md) 的一部分。

**把 Zimbra 的約會和工作放在一個獨立分頁「行程」裡一起看**，適合一天有很多短約會的人。Zimbra 內建的行事曆依時間長短決定
約會的高度，五分鐘的約會就放不下文字。這裡每個約會是一列，高度跟著文字走。看到的就是 Zimbra 裡原有的約會和工作，
資料不會複製到其他系統。只有 zimlet，沒有伺服器擴充程式：安裝時不需要重啟 mailboxd。

## 功能

- **日檢視**：依時間順序列出當天所有約會，顯示完整主旨、地點、長度、中間的空檔、現在時間的標線，以及距離下個約會還有多久。
  時間重疊的約會會框在一起，並標示重疊的時段。上方顯示約會數、已排時間、重疊處、最長空檔 (依 Zimbra 喜好設定裡的工作時間計算)，以及依比例繪製的當天時間列；
  游標移到時間列上，會顯示該處的時間，並標示下方同一時間的約會或空檔。
- **週檢視**：每天一列，顯示約會數、已排時間、到期的工作、重疊處和最長空檔，以及依比例繪製的時間列 (七天使用相同的刻度)，
  並列出當天時間最長的幾個約會。點選某一天，右側就會列出整天的內容。逾期的工作放在最上方，不算在今天裡。
- **月檢視**：約會不多的日子直接列出約會和工作，放不下時標示「還有 N 項」。約會很多的日子改為顯示數量、忙碌的時段和重疊處，
  不會擠成一堆看不完整的主旨。點選日期，右側就會列出整天的內容；點兩下開啟日檢視。
- 每週的第一天依照 Zimbra 喜好設定。
- **清單檢視**：接下來的日子由上往下排列，一次 14 天 (最多 98 天)，包含到期與逾期的工作。
- **工作**顯示在約會旁邊：已逾期、今天到期、接下來 7 天、之後、沒有到期日。可以直接勾選完成 (可復原)，
  也可以直接更改到期日。工作的內容、附件和提醒維持不變。
- **小月曆**可選擇顯示一個月或兩個月，有約會的日子會標示出來。
- **行事曆與工作清單**可以在這裡個別顯示或隱藏，包含別人分享的；不影響 Zimbra 內建行事曆的勾選。
  無法讀取的行事曆會以警告列出名稱，因為少了一個行事曆，看起來會像是有空。
- **詳細內容**顯示在右側：時間、地點、與會者與回覆狀態、附件、內容。內容會分段顯示，網址可以直接點選。新增和修改約會使用 Zimbra 內建的編輯畫面。
- **篩選**主旨、地點和標記。鍵盤操作：方向鍵、Enter、Esc。
- 支援正體中文、英文、日文；淺色與深色配色跟隨 Zimbra。

## 畫面

畫面中全部是虛構資料。

**週檢視：每天有多忙，右側是選取的那一天 (Classic)**

![週檢視：每天有多忙，右側是選取的那一天 (Classic)](docs/screenshots/week-zh_TW.png)

**月檢視：約會多的日子顯示數量，約會少的日子顯示主旨 (Classic)**

![月檢視：約會多的日子顯示數量，約會少的日子顯示主旨 (Classic)](docs/screenshots/month-zh_TW.png)

**月檢視，約會的詳細內容顯示在當天清單的上方 (Classic)**

![月檢視，約會的詳細內容顯示在當天清單的上方 (Classic)](docs/screenshots/month-detail-zh_TW.png)

**日檢視與約會的詳細內容 (Classic)**

![日檢視與約會的詳細內容 (Classic)](docs/screenshots/detail-zh_TW.png)

**游標移到時間軸上，標示下方同一時間的約會 (Classic)**

![游標移到時間軸上，標示下方同一時間的約會 (Classic)](docs/screenshots/bar-zh_TW.png)

**清單檢視：接下來的日子與到期的工作 (Classic)**

![清單檢視：接下來的日子與到期的工作 (Classic)](docs/screenshots/list-zh_TW.png)

**清單檢視，右側是約會的詳細內容 (Classic)**

![清單檢視，右側是約會的詳細內容 (Classic)](docs/screenshots/list-detail-zh_TW.png)

**清單檢視加上篩選，只留下符合的日子 (Classic)**

![清單檢視加上篩選，只留下符合的日子 (Classic)](docs/screenshots/list-filter-zh_TW.png)

**深色配色 (Modern)**

![深色配色 (Modern)](docs/screenshots/dark-zh_TW.png)

**Modern 網頁版的「行事曆」底下**

![Modern 網頁版的「行事曆」底下](docs/screenshots/modern-day-zh_TW.png)

**Modern 網頁版的週檢視**

![Modern 網頁版的週檢視](docs/screenshots/modern-week-zh_TW.png)

**Modern 網頁版的月檢視**

![Modern 網頁版的月檢視](docs/screenshots/modern-month-zh_TW.png)

**Modern 網頁版的清單檢視**

![Modern 網頁版的清單檢視](docs/screenshots/modern-list-zh_TW.png)

## Classic 與 Modern

兩種網頁版顯示相同的畫面，並共用使用者的設定。

| | Classic | Modern |
|---|---|---|
| 位置 | 「行程」分頁 | 「行事曆」底下，Zimbra 自己的分頁旁邊 |
| 新增約會 | 從畫面上的日期開始 | 開啟 Zimbra 的新增約會頁面，不會帶入日期 |
| 開啟工作 | Zimbra 的工作編輯畫面 | Zimbra 的工作頁面 (沒有單筆工作的網址) |
| 在別處的修改 | 約 30 秒內出現 | 使用頁面時每分鐘重新載入 |

## 需求

Zimbra 10.1。Modern 網頁版只有 Network Edition 才有；在 Open Source Edition 上，安裝程式只會安裝 Classic 的部分。

## 安裝

在每一台信箱伺服器上以 root 執行：

```bash
curl -fsSLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-cal-v1.1.0/jt-zbr-cal-install.sh
bash jt-zbr-cal-install.sh --account user@example.com   # 先讓一個帳號試用
bash jt-zbr-cal-install.sh --cos default                # 為某個服務等級啟用
bash jt-zbr-cal-install.sh --uninstall                  # 移除
```

第一次安裝時如果沒有指定 `--cos`、`--all-cos` 或 `--account`，不會為任何人啟用。升級時執行新版安裝程式即可，
原本的啟用範圍會保留。使用者重新載入網頁版後就會看到分頁。

## 資料與隱私

- 只透過使用者自己登入的 Zimbra 工作階段讀取和修改資料，權限與該使用者相同。
- 只儲存顯示設定 (檢視、月數、隱藏的行事曆與清單)，存放在該帳號的 zimlet 屬性裡。
- 不會連線到其他伺服器。別人輸入的文字一律以純文字顯示，不會當成 HTML。
- 別人的私人約會不顯示主旨，與 Zimbra 提供的資料相同。

## 限制

- 目前還沒有拖曳移動約會和列印。
- 重複的工作請在 Zimbra 內建的編輯畫面修改。
- 時間以瀏覽器的時區顯示，與 Zimbra 內建行事曆相同。

## 從原始碼建置

執行 `bash release.sh` (需要 Python 3，單元測試需要 Node.js)；旁邊需要有 `jt-zbr-kanban` 資料夾，兩者共用處理工作的程式。

## 授權

AGPL-3.0，請見 [LICENSE](../../LICENSE)。這是獨立專案，與 Synacor 沒有關係。Zimbra 是 Synacor, Inc. 的商標。
