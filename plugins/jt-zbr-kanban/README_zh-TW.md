# jt-zbr-kanban v1.3.0

[English](README.md) | **繁體中文** | [日本語](README_ja.md)

[jt-zimbra-plugins](../../README_zh-TW.md) 的一部分。

**網站：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-kanban/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-kanban/zh-TW.html)：功能介紹、畫面截圖與安裝指令。

**Zimbra 工作的看板與甘特圖**，直接在 Zimbra Classic 與 Modern 網頁版裡使用。每個工作清單是一欄，每張卡片就是一筆 Zimbra 工作，
拖曳卡片就會搬移工作或變更狀態。資料不會複製到其他系統：看板讀寫的就是使用者原本的工作，所以 Zimbra 原生的工作畫面與
CalDAV 用戶端看到的是同一份資料，修改是雙向同步：在看板上的修改直接寫回工作，在原生工作畫面、手機或其他工具做的修改，
看板重新整理後也會出現。只有 zimlet，沒有伺服器擴充程式：安裝與升級都不需要重啟 mailboxd。

## 功能

- **看板** (「看板」分頁)：每個工作清單 (資料夾) 一欄，依資料夾順序排列。可在**設定**裡調整欄的順序、隱藏欄，並為每個清單
  (以及「已完成」欄) 設定開啟時展開或收合；欄標題的箭頭只在這次瀏覽收合或展開。子清單也是一欄 (滑鼠移過去可看到路徑)，
  「工作」這類系統清單顯示 Zimbra 的中文名稱。欄寬可在設定裡改成固定像素 (200 到 600)，或依畫面寬度自動縮放
  (展開的欄平均分配寬度)。
  - 卡片顯示主旨、文字到期標籤 (逾期 3 天、今天、明天、週三 12/09、12/25)、優先順序、完成度、地點、已設定提醒時的
    鈴鐺、有附件時的迴紋針、工作的標記，以及最新一筆進度記錄。滑鼠指向卡片 (或以鍵盤移到上面) 時，以小卡片顯示工作的
    詳細資料。完成度可顯示為進度條與百分比、只顯示進度條、依進度著色的百分比或不顯示 (設定裡的**進度顯示方式**)。
    設定裡的**卡片上顯示**可分別關閉標記、地點與進度；只影響卡片，側欄、甘特圖、搜尋與匯出仍然完整。
    到期標籤不只靠顏色區分；淺色與深色配色跟隨 Zimbra 主題，強調色跟隨 Zimbra 的外觀主題。
  - 依到期狀態排序 (逾期、今天、明天、本週、之後、沒有日期)，再依優先順序、到期日、主旨。「本週」算到週日，
    週末到期的工作不會被歸到「之後」。
  - 搜尋 (主旨、地點、內文)、快速篩選 (**全部**、**今天與逾期**、**本週**、**高優先**) 與依標記篩選。欄標題的 **+**
    可在該清單新增工作。
  - **拖曳卡片**到另一欄，工作就搬到那個清單。每一欄可設定**拖進這欄時的狀態** (不變、進行中、等待他人、延後)；
    卡片離開時，只有狀態仍是這欄設定的狀態，才會改回「進行中」。工具列的**允許拖曳**可關閉看板、標記檢視與甘特圖的
    拖曳，避免不小心搬動；點一下仍可開啟工作。
  - **拖到其他擁有者的清單** (自己的清單與共用清單之間、兩個不同人的共用清單之間)：放下時會先詢問，因為工作會搬到對方的
    信箱，之後由對方擁有 (反過來也一樣)。需要來源清單的刪除權限，以及目標清單的新增與編輯權限。工作會換一個**新的 ID**；
    內文、附件、提醒、日期、狀態與優先順序都會跟著搬，標籤不會 (見「限制」)。搬移進行中卡片會變淡；看板無法確認新位置時
    會明確告知並重新載入。
- **「已完成」欄** (綠色勾選圖示)：虛擬欄，顯示最近 14 天完成的工作 (可在設定裡改成 1 到 365 天)。可在設定裡調整位置、
  隱藏或設定預設收合。拖進這欄會把工作設為已完成、100%；拖回其他欄會設為進行中、0%。
- **標記**：使用者在 Zimbra 的標記 (與郵件、工作共用同一組)，在卡片與側欄顯示為彩色標籤，在甘特圖顯示為彩色圓點。
  可在側欄新增或移除標記，也可依標記篩選；兩者都使用彈出式標記選擇器，顯示標記顏色、可用鍵盤操作，標記多時有搜尋框。
  共用清單擁有者的標記只以名稱顯示，不會和自己的標記混在一起。
- **標記檢視** (「標記」按鈕)：每個標記一欄，另有「沒有標記」欄；有多個標記的工作會出現在每個標記欄。把卡片從一個標記欄
  拖到另一個就會改變它的標記。標記欄可在設定裡調整順序、隱藏與設定預設收合。會記住上次使用的檢視。
- **共用工作清單**：別人共用給你的清單也會成為一欄，依權限顯示不同樣式。
  - 可編輯：欄的外框為虛線，欄標題下方顯示擁有者的圓章與名稱，每張卡片右下角有擁有者圓章。
  - 唯讀：同上，再加上鎖頭與「唯讀」；卡片不能拖曳，側欄只能檢視，欄標題沒有「+」。
  - 自己共用給別人的清單會顯示「已共用給別人」圖示，滑鼠移過去可看到共用給誰、什麼權限。
  - 已失效的共用 (對方取消共用、刪除清單) 會顯示「無法讀取這份共用清單」，不顯示舊資料，也可以在設定裡隱藏。
  - 權限不允許的動作不顯示按鈕；權限剛被改掉而被伺服器拒絕時，看板會顯示錯誤並重新讀取。
- **側欄**：點卡片即可編輯主旨、地點、優先順序、狀態、完成度、工作清單、開始日與到期日、提醒、標記與內文。修改先留在
  側欄，按**儲存**才一次寫回所有變更的欄位 (改了工作清單就會搬移工作)；按**取消**會還原欄位，有未儲存的變更時關閉側欄
  會先詢問。**移到垃圾桶**時在頁面內確認。如果這段時間工作在別處被改過，不會覆寫：側欄會提示並載入最新內容。
  **附件**可直接在側欄加入 (「新增附件…」或把檔案拖曳到附件區，一次可多個) 或移除 (先詢問)，工作的其他內容不變；
  有未儲存的欄位修改時，會請你先儲存或取消。
- **進度記錄**：在側欄新增一筆 (立即儲存)，會以 `[YYYY-MM-DD HH:MM] 內容` 的格式放在工作內文的最上面，新的在上，
  一筆一行。第一筆與原本的說明之間會加一行 `---`。側欄以時間軸顯示記錄，卡片上顯示最新一筆。每一筆都可以**編輯**
  (時間不變，Enter 儲存、Esc 取消) 或**刪除** (先詢問)，立即寫回；若這筆記錄在別處已被修改，不會覆寫，會載入最新內容。
  記錄是內文裡的純文字，所以任何能顯示工作內文的用戶端都看得到。
- **內文的核取清單**：內文中 `- [ ] 項目`、`- [x] 項目` 這類的行顯示成核取方塊，直接勾選即寫回，只改那一行的勾選標記。
  編輯內文時有**儲存**與**取消**按鈕，Esc 也可以離開 (有修改時先詢問)。
- **甘特圖** (「甘特圖」按鈕)：日、週、月刻度，兩層日期標題 (月與日、月與週並附 ISO 週數、年與月)；**期間**可選近期
  (前 2 週到後 3 個月，預設)、本週、下週、本月、下個月、本季、下一季、今年、全部或自訂 (開始與結束日期)；可依工作清單、
  依優先順序分組或不分組。依工作清單分組時可選**樹狀** (子清單在所屬清單下、別人共用的清單在擁有者下，群組可收合) 或
  **平鋪**。有今天線與週末底色；有開始日與到期日的工作畫成長條並顯示完成度，只有到期日的畫成菱形。拖曳長條可移動日期，
  拖曳兩端 (短長條也有把手) 可改開始日或到期日 (以日為單位)；變更後 10 秒內可以復原。**長條文字**可隱藏長條旁的文字，
  工作名稱欄可拖曳邊緣調整寬度 (按兩下恢復預設)。沒有日期的工作列在「未排日期」(可收合)，在時間軸上拖曳即可設定到期日。
  勾選**顯示已完成**才會顯示已完成的工作。
- **匯出** (「匯出…」選單)：把目前顯示的內容 (檢視、篩選、搜尋、標記篩選、甘特圖期間與分組) 匯出成 Excel (.xlsx)、
  OpenDocument (.ods) 或 CSV，在瀏覽器中產生：標題列含篩選條件、凍結的標題列、自動篩選、真正的日期儲存格；甘特圖另有
  日期標題、週末底色、今天整欄淡紅底、彼此分開的彩色長條與樹狀內縮的工作表。文字一律以文字寫入，不會成為公式。
- **自動更新**：看板開著且正在使用時，在別處做的變更 (另一個視窗、手機或 CalDAV 用戶端) 大約半分鐘內就會出現
  (Modern 網頁版約 1 分鐘內)；按工具列的**重新整理**或 Zimbra 右上角的重新整理按鈕 (Classic 網頁版) 可立即重新讀取。
- **在新視窗開啟** (工具列右端的圖示)：在獨立的視窗只顯示看板與它的工具列 (隱藏 Zimbra 的標誌、搜尋與分頁)；
  在該視窗按**顯示 Zimbra** / **只顯示看板**切換頁首，再按一次按鈕會把已開啟的視窗帶到前面。
- **Modern 網頁版** (Network Edition)：相同的看板、甘特圖、標記檢視、側欄與設定，位於**行事曆**底下的
  「看板」分頁，設定與 Classic 網頁版共用。手機上一次顯示一欄：用欄位分頁或左右滑動切換，長按卡片即可拖曳，側欄全寬
  顯示 (向右滑動關閉)。工具列在手機上收合成一列：目前的檢視、新增、重新整理；點選檢視名稱會展開搜尋、篩選、檢視切換、
  甘特圖選項、匯出與設定。收合時若有使用中的篩選條件，會顯示漏斗圖示與條件數。
- 三種語言：英文、繁體中文、日文。

## 畫面

### Classic 網頁版

**看板：工作清單就是欄，到期標籤，「已完成」欄**

![看板：工作清單就是欄，到期標籤，「已完成」欄](docs/screenshots/board-zh_TW.png)

**側欄：按「儲存」寫回的欄位、標記與進度記錄**

![側欄：按「儲存」寫回的欄位、標記與進度記錄](docs/screenshots/panel-zh_TW.png)

**共用工作清單：可編輯 (虛線外框、擁有者圓章) 與唯讀 (鎖頭)**

![共用工作清單：可編輯 (虛線外框、擁有者圓章) 與唯讀 (鎖頭)](docs/screenshots/shared-zh_TW.png)

**把工作搬到別人的清單：放下時會先詢問**

![把工作搬到別人的清單：放下時會先詢問](docs/screenshots/confirm-move-zh_TW.png)

**甘特圖：週刻度與兩層日期標題、工作清單樹狀分組、今天線**

![甘特圖：週刻度與兩層日期標題、工作清單樹狀分組、今天線](docs/screenshots/gantt-zh_TW.png)

**標記檢視：每個標記一欄，拖曳卡片即可改變標記**

![標記檢視：每個標記一欄，拖曳卡片即可改變標記](docs/screenshots/tags-zh_TW.png)

**設定：欄的順序、卡片上顯示的項目 (標記、地點、進度)、進度顯示方式、看板欄寬**

![設定：欄的順序、卡片上顯示的項目 (標記、地點、進度)、進度顯示方式、看板欄寬](docs/screenshots/settings-zh_TW.png)

**匯出的試算表：工作清單工作表**

![匯出的試算表：工作清單工作表](docs/screenshots/export-list-zh_TW.png)

**匯出的試算表：甘特圖工作表**

![匯出的試算表：甘特圖工作表](docs/screenshots/export-gantt-zh_TW.png)

### Modern 網頁版

**行事曆底下的「看板」分頁**

![行事曆底下的「看板」分頁](docs/screenshots/modern-board-zh_TW.png)

**側欄**

![側欄](docs/screenshots/modern-panel-zh_TW.png)

**甘特圖**

![甘特圖](docs/screenshots/modern-gantt-zh_TW.png)

**手機：看板 (一次一欄，用欄位分頁切換)、展開的工具列、側欄、甘特圖**

![手機：看板 (一次一欄，用欄位分頁切換)、展開的工具列、側欄、甘特圖](docs/screenshots/modern-phone-zh_TW.png)

## 運作方式

- 看板是在使用者瀏覽器裡執行的 zimlet，以使用者自己的登入工作階段，使用與 Zimbra 原生工作畫面相同的 SOAP 請求：
  讀取工作清單 (一次請求) 與工作 (一次搜尋)，排序在瀏覽器端完成。
- 儲存時先讀取工作，只改有編輯的欄位，再連同看板讀到的版本一起寫回。如果這段時間有人改過這筆工作，Zimbra 會拒絕寫入，
  看板改為重新讀取，不會覆寫別人的變更。
- 「完成」是指狀態為已完成且完成度 100%，看板會兩個一起設定。
- 看板設定 (欄的順序、隱藏與收合的欄、每欄的狀態、「已完成」欄天數、卡片上顯示的項目、進度顯示方式、允許拖曳、
  甘特圖選項) 以 zimlet
  使用者屬性存在使用者的帳號裡；Classic 與 Modern 網頁版使用同一份設定。

## 需求

- **Zimbra 10.1**，Open Source 或 Network Edition (已測試：OSE 10.1.21、NE 10.1.22、NE 10.1.23)。
- **Classic 網頁版**兩種版本都可用；**Modern 網頁版**只有 Network Edition 有 (Zimbra 的 Open Source Edition 沒有 Modern
  網頁版)。安裝程式只在能用的地方安裝 Modern zimlet。
- Modern 部分已在 Zimbra NE 10.1.23 (Modern UI 5.0.0) 測試，10.1.22 的 Modern UI 4.x 也照常可用；Classic 網頁版不受影響。
  在 10.1.23 上，Zimbra 自己的一些舊版 Modern zimlet 會讓所有 Modern zimlet 都無法啟動，請見[Modern 網頁版：Zimbra 10.1.23 上所有 Modern zimlet 都無法啟動](#modern-網頁版zimbra-10123-上所有-modern-zimlet-都無法啟動)。
- 不需要其他東西：沒有伺服器擴充程式、資料庫或外部服務。

## 安裝

在**每一台信箱伺服器**上以 **root** 執行：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-kanban-v1.3.0/jt-zbr-kanban-install.sh
bash jt-zbr-kanban-install.sh --account user@example.com     # 先用一個帳號試用
bash jt-zbr-kanban-install.sh --cos default                  # 再對 COS 開放
```
安裝程式會下載同版本的安裝包並檢查 SHA-256，然後部署 Classic 網頁版的 zimlet，在 Network Edition 上再部署 Modern 網頁版的 zimlet。
不會重啟 mailboxd。

誰可以使用看板：
- `--cos <名稱>` (可重複) 或 `--all-cos`：對這些 COS 開放。`--cos none`：不對任何 COS 開放。
- `--account <user@domain>` (可重複)：對個別帳號開放，與 COS 的設定並存。帳號本身有 zimlet 清單時，Zimbra 會用它取代
  COS 的清單，所以安裝程式會給帳號一份自己的完整 zimlet 清單 (目前的清單再加上看板)；之後 COS 的 zimlet 變更就不會
  套用到這個帳號，直到移除看板為止。
- 都不加的話，第一次安裝不對任何人開放；升級時保留目前的 COS 與帳號。
- 第一次安裝時，Zimbra 部署新的 zimlet 會自動對 `default` COS 開放。安裝程式會立刻收回 (除非選了這個 COS)，但在這幾秒內
  載入網頁版的 `default` COS 使用者，在重新整理之前可能會看到「看板」分頁。之後 `--cos none --account …` 只讓這些帳號使用看板。

其他選項：`--package <檔案>` (用已下載的安裝包安裝)、`--no-modern` (只安裝 Classic 網頁版)。`--help` 列出全部選項。
接著使用者按 **F5 / Ctrl+R / Cmd+R** 重新整理網頁版，就會看到「看板」分頁 (Modern 網頁版在**行事曆**底下)。

### 使用者看不到外掛

帳號可以有自己的 zimlet 清單 (直接在帳號上設定 `zimbraZimletAvailableZimlets`，例如在管理主控台中設定)。這時 Zimbra 會改用這份清單，不再使用 COS 的清單，因此為 COS 啟用 zimlet (`--cos`、`--all-cos`) 不會影響這個帳號。zimlet 名稱：`jt_zbr_kanban` (Classic 網頁版) 與 `jt_zbr_kanban_modern` (Modern 網頁版，Network Edition)。

**1. 找出有自己清單的帳號**，並查看其中一個帳號的清單：

```
su - zimbra -c "zmprov sa '(zimbraZimletAvailableZimlets=*)'"                    # 有自己清單的帳號
su - zimbra -c "zmprov ga user@example.com zimbraZimletAvailableZimlets"         # 某個帳號的清單
```

`zmprov ga` 也會顯示從 COS 繼承的值；只有 `zmprov sa` 的搜尋結果能看出哪些帳號有自己的清單。帳號清單中若有 `-jt_zbr_kanban`，表示這個看板是刻意為這個帳號停用的，不要直接加回去。安裝程式的 `--account` 會把這個值換成 `+jt_zbr_kanban`，所以只有確定要讓使用者使用看板時，才對這種帳號執行。

**2. 為單一帳號啟用看板**：執行安裝程式 (`--account` 可重複)。安裝程式會把看板加進帳號自己的清單，保留帳號其他的 zimlet。沒有自己清單的帳號，會以目前的清單 (COS 的 zimlet) 加上看板作為自己的清單，所以 COS 的 zimlet 都會保留。COS 的選擇維持不變；以 `--account` 啟用的帳號，清單裡已經有看板：

```
bash jt-zbr-kanban-install.sh --account user@example.com
```

**改為重設帳號的清單** (這個外掛不需要)：`su - zimbra -c "zmprov ma user@example.com zimbraZimletAvailableZimlets ''"` 會移除帳號自己的清單，讓帳號重新使用 COS 的清單。這會移除這個帳號**所有**個別的 zimlet 設定，包括刻意停用的 zimlet (`-名稱`)，之後帳號會取得 COS 的全部 zimlet。請先用 `zmprov ga` 查看清單，確定要這樣做才使用。

使用者重新載入網頁版後生效。

### Modern 網頁版：Zimbra 10.1.23 上所有 Modern zimlet 都無法啟動

Zimbra 10.1.23 把 Modern 網頁版升級為 Modern UI 5.0.0。Zimbra 自己的一些舊版 Modern zimlet (`zimbra-zimlet-nextcloud`、
`zm-x-zimlet-undosend`、`zimbra-zimlet-webex`、`zimbra-zimlet-eml-export`、`zimbra-zimlet-anyframe`) 在這一版無法啟動。
伺服器會把所有 Modern zimlet 合成一包載入，所以這時**所有** Modern zimlet 都不會啟動：jt-zbr-kanban 的不會，Zimbra 自己的 5.x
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

## 升級

在每一台信箱伺服器執行新版的安裝程式：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-kanban-v<新版本>/jt-zbr-kanban-install.sh
bash jt-zbr-kanban-install.sh
```
COS 選擇與已開放的帳號都會保留，不需要重啟 mailboxd。升級後使用者重新整理網頁版。

## 移除

```
bash jt-zbr-kanban-install.sh --uninstall           # 會先詢問；加上 --yes 不詢問
```
移除 zimlet，以及它在 COS 與帳號上的設定；由安裝程式開放的帳號，如果沒有其他變更，會改回沿用 COS 的 zimlet 清單。
**工作本身不受影響。** 看板設定會以不再使用的 zimlet 屬性留在帳號裡。

## 資料與隱私

- **沒有伺服器元件**：沒有擴充程式、沒有額外的服務，也不連到外部。瀏覽器只和使用者自己的 Zimbra 伺服器溝通。
- **資料留在 Zimbra 工作裡**：清單、工作、日期、狀態、內文與進度記錄都是一般的工作資料，包含在 Zimbra 的備份裡，
  CalDAV 用戶端與 Zimbra 原生的工作畫面都能使用。
- **權限由 Zimbra 決定**：使用者在共用清單裡能看到、能修改什麼，由 Zimbra 伺服器判斷；看板只是不顯示權限不允許的按鈕。
- **別人的內容以文字顯示**：主旨、地點、內文與擁有者名稱 (可能來自共用清單) 都以文字放進畫面，不當成 HTML；
  HTML 格式的內文轉成純文字顯示。zimlet 不使用 `eval`。
- **安裝程式**：核對安裝包的 SHA-256；只接受格式正確的 COS 名稱與帳號；從 LDAP 取得的 COS 名稱先驗證再使用；
  使用私有的暫存目錄；不重啟任何服務。
- 發佈前先安裝在郵件伺服器上驗證。要回報問題請見 [SECURITY](../../SECURITY_zh-TW.md)。

## 限制

- 搬到**其他擁有者**的清單時，工作在對方信箱會換一個**新的 ID** (Zimbra 把它複製過去，再刪掉原本的)：用舊 ID 的連結、
  書籤或工具會失效，要重新查詢這項工作。**標籤**不會跟著搬，因為標籤屬於各自的信箱。側欄的「工作清單」只列同一個擁有者的
  清單；要搬到其他擁有者，請在看板上拖曳卡片。**私人**或**機密**的工作不會搬到其他人的清單。
- **週期性工作**與別人指派的工作在看板上是唯讀的 (鎖頭圖示)。
- 卡片自動排序，目前不能在欄內手動調整順序。
- Classic 網頁版只支援桌機瀏覽器；手機與平板請使用 Modern 網頁版 (Network Edition)。

## 從原始碼建置

只有開發時需要。`release.sh` 用 Python 3 把發行檔 (安裝包、安裝程式、SHA256SUMS) 建在 `dist/release/`；
`zimlet/build.py` 把 Classic 與 Modern zimlet 打包到 `dist/`
(安裝包含 Classic 與 Modern zimlet；`JT_KANBAN_MODERN=0 ./release.sh` 只打包 Classic，供測試用)。不需要 Zimbra 的程式庫。

## 授權

[GNU Affero General Public License v3.0](../../LICENSE) (AGPL-3.0-only)。
看板工具列上的版本號碼連結到本原始碼，這是 AGPL-3.0 第 13 條的要求。如果你提供修改過的版本給其他使用者使用，
請讓這個連結指向你修改後的原始碼。

## 免責聲明

本專案與 Synacor, Inc. (Zimbra) 無關，也未經其認可。Zimbra 是其所有者的商標。使用風險自負，請先在非正式環境測試。
