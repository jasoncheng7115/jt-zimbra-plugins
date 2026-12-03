# jt-zbr-pmg — zimlet-classic

[English](#english) | [繁體中文](#繁體中文) | [日本語](#日本語)

User documentation: [../README.md](../README.md)

## English

Zimlet `jt_zbr_pmg` for the Zimbra **Classic** web client. Build: `./build.sh` → `../dist/jt_zbr_pmg.zip`.

| File | Contents |
|---|---|
| `jt_zbr_pmg/jt_zbr_pmg.xml` | zimlet definition, Zimlets panel item |
| `jt_zbr_pmg/jt_zbr_pmg.js` | "Proxmox MG" tab: SSO, loading screen, background preload, language / theme hand-over |
| `jt_zbr_pmg/jt_zbr_pmg_verdict.js` | verdict bar in the reading pane (reads `X-SPAM-LEVEL`, `Received-SPF`, subject tags) |
| `jt_zbr_pmg/jt_zbr_pmg_actions.js` | trust / block (verdict bar, context menu, panel drop), quarantine count on the tab |
| `jt_zbr_pmg/jt_zbr_pmg.css`, `img/` | styles and icons (icons are files: Zimbra rewrites `url()` in zimlet CSS, which breaks `data:` URIs) |
| `jt_zbr_pmg/*.properties` | UI strings: English, `_zh_TW`, `_ja` (non-ASCII written as `\uXXXX`) |

## 繁體中文

Zimbra **Classic** 網頁版使用的 zimlet `jt_zbr_pmg`。建置：`./build.sh` → `../dist/jt_zbr_pmg.zip`。

| 檔案 | 內容 |
|---|---|
| `jt_zbr_pmg/jt_zbr_pmg.xml` | zimlet 定義、Zimlet 面板項目 |
| `jt_zbr_pmg/jt_zbr_pmg.js` | 「Proxmox MG」頁籤：SSO、載入畫面、背景預先載入、傳遞語言與主題 |
| `jt_zbr_pmg/jt_zbr_pmg_verdict.js` | 讀信畫面的判定資訊列（讀取 `X-SPAM-LEVEL`、`Received-SPF` 與主旨標記） |
| `jt_zbr_pmg/jt_zbr_pmg_actions.js` | 信任／封鎖（資訊列、右鍵選單、拖曳到面板）、頁籤上的隔離區數量 |
| `jt_zbr_pmg/jt_zbr_pmg.css`、`img/` | 樣式與圖示（圖示必須是獨立檔案：Zimbra 會改寫 zimlet CSS 中的 `url()`，`data:` URI 會失效） |
| `jt_zbr_pmg/*.properties` | 介面字串：英文、`_zh_TW`、`_ja`（非 ASCII 字元以 `\uXXXX` 表示） |

## 日本語

Zimbra **Classic** Web クライアント用の zimlet `jt_zbr_pmg` です。ビルド：`./build.sh` → `../dist/jt_zbr_pmg.zip`。

| ファイル | 内容 |
|---|---|
| `jt_zbr_pmg/jt_zbr_pmg.xml` | zimlet 定義、Zimlet パネル項目 |
| `jt_zbr_pmg/jt_zbr_pmg.js` | 「Proxmox MG」タブ：SSO、読み込み画面、バックグラウンド事前読み込み、言語とテーマの受け渡し |
| `jt_zbr_pmg/jt_zbr_pmg_verdict.js` | 閲覧ウィンドウの判定バー（`X-SPAM-LEVEL`、`Received-SPF`、件名タグを読み取り） |
| `jt_zbr_pmg/jt_zbr_pmg_actions.js` | 信頼／ブロック（判定バー、右クリックメニュー、パネルへのドロップ）、タブの隔離件数 |
| `jt_zbr_pmg/jt_zbr_pmg.css`、`img/` | スタイルとアイコン（Zimbra は zimlet CSS の `url()` を書き換えるため、`data:` URI は使えずファイルにしています） |
| `jt_zbr_pmg/*.properties` | UI 文字列：英語、`_zh_TW`、`_ja`（ASCII 以外は `\uXXXX` で記述） |
