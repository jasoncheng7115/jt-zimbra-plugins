# jt-zbr-pmg — extension

[English](#english) | [繁體中文](#繁體中文) | [日本語](#日本語)

User documentation: [../README.md](../README.md)

## English

Zimbra server extension `jt-zbr-pmg` (Java 17), endpoint `POST /service/extension/jt-zbr-pmg`.
Build: copy the Zimbra jars listed in the plugin README into `lib-compile/`, then `./build.sh` → `../dist/jt-zbr-pmg.jar`.

| File | Contents |
|---|---|
| `src/.../JtZbrPmgExtension.java` | registers the HTTP handlers |
| `src/.../SsoHandler.java` | request checks (session, CSRF, account, zimlet enabled) and actions `sso`, `count`, `welcome`, `block`, `unwelcome`, `unblock`, `status`, `info`; per-account limits |
| `src/.../PmgClient.java` | mutual-TLS client for the PMG component, PMG REST calls with the user's ticket, automatic key rotation |
| `src/.../Config.java` | `config.properties`, reloaded when changed |
| `src/.../AdminHandler.java` | `POST /service/extension/jt-zbr-pmg-admin` for the Administration Console page (admin port, global administrators): `get`, `test`, `save`, `status`, `activity`, `anomalies` |
| `src/.../TicketCache.java`, `src/.../OneFlight.java` | PMG tickets kept per account (dropped when settings, key or enrolment change); the page information, cached, one lookup at a time |
| `src/.../Console.java` | console settings: strict checks, shared keys in LDAP (admin zimlet config), atomic write of `config.properties`, sync every minute |
| `src/.../Status.java` | the status checklist and the connection test |
| `src/.../Activity.java`, `Anomalies.java`, `Syslog.java` | recent actions (memory, 200), unusual use (30 days), system log (tag `jt-zbr-pmg`) |
| `src/.../InstalledVersion.java` | the installed plugin version (`installed-version`) |
| `config.properties` | example configuration |

## 繁體中文

Zimbra 伺服器 extension `jt-zbr-pmg`（Java 17），端點為 `POST /service/extension/jt-zbr-pmg`。
建置：把外掛 README 列出的 Zimbra jar 複製到 `lib-compile/`，再執行 `./build.sh` → `../dist/jt-zbr-pmg.jar`。

| 檔案 | 內容 |
|---|---|
| `src/.../JtZbrPmgExtension.java` | 註冊 HTTP handler |
| `src/.../SsoHandler.java` | 請求檢查（工作階段、CSRF、帳號、zimlet 是否啟用）與 `sso`、`count`、`welcome`、`block`、`unwelcome`、`unblock`、`status`、`info` 動作；每個帳號的次數上限 |
| `src/.../PmgClient.java` | 連 PMG 元件的雙向 TLS 用戶端、以使用者 ticket 呼叫 PMG REST、金鑰自動輪替 |
| `src/.../Config.java` | 讀取 `config.properties`，檔案變更時自動重新載入 |
| `src/.../AdminHandler.java` | 管理主控台頁面使用的 `POST /service/extension/jt-zbr-pmg-admin` (管理連接埠、全域管理員)：`get`、`test`、`save`、`status`、`activity`、`anomalies` |
| `src/.../TicketCache.java`, `src/.../OneFlight.java` | 每個帳號保留的 PMG ticket (設定、金鑰或登記狀態變更時捨棄)；快取的頁面資訊，同時只有一個查詢 |
| `src/.../Console.java` | 主控台設定：嚴格檢查、共用的值存在 LDAP (管理 zimlet 的設定)、原子性寫入 `config.properties`、每分鐘同步 |
| `src/.../Status.java` | 狀態檢查清單與連線測試 |
| `src/.../Activity.java`、`Anomalies.java`、`Syslog.java` | 最近活動 (記憶體，200 筆)、異常使用 (30 天)、系統記錄 (標記 `jt-zbr-pmg`) |
| `src/.../InstalledVersion.java` | 已安裝的外掛版本 (`installed-version`) |
| `config.properties` | 設定範例 |

## 日本語

Zimbra サーバー extension `jt-zbr-pmg`（Java 17）。エンドポイントは `POST /service/extension/jt-zbr-pmg` です。
ビルド：プラグインの README に記載の Zimbra の jar を `lib-compile/` にコピーし、`./build.sh` → `../dist/jt-zbr-pmg.jar`。

| ファイル | 内容 |
|---|---|
| `src/.../JtZbrPmgExtension.java` | HTTP ハンドラーの登録 |
| `src/.../SsoHandler.java` | リクエストの検査（セッション、CSRF、アカウント、zimlet の有効化）と `sso`、`count`、`welcome`、`block`、`unwelcome`、`unblock`、`status`、`info` の各アクション、アカウントごとの回数制限 |
| `src/.../PmgClient.java` | PMG コンポーネント向けの相互 TLS クライアント、ユーザーのチケットによる PMG REST 呼び出し、鍵の自動ローテーション |
| `src/.../Config.java` | `config.properties` の読み込み（変更時に自動再読み込み） |
| `src/.../AdminHandler.java` | 管理コンソールのページ用 `POST /service/extension/jt-zbr-pmg-admin`（管理ポート、グローバル管理者）：`get`、`test`、`save`、`status`、`activity`、`anomalies` |
| `src/.../TicketCache.java`, `src/.../OneFlight.java` | アカウントごとに保持する PMG チケット（設定、鍵、登録状態が変わると破棄）。キャッシュしたページ情報、検索は一度に 1 つ |
| `src/.../Console.java` | コンソールの設定：厳密な確認、共通の値は LDAP（管理 zimlet の設定）、`config.properties` のアトミックな書き込み、毎分の同期 |
| `src/.../Status.java` | 状態チェックリストと接続テスト |
| `src/.../Activity.java`、`Anomalies.java`、`Syslog.java` | 最近のアクティビティ（メモリー、200 件）、異常な利用（30 日）、システムログ（タグ `jt-zbr-pmg`） |
| `src/.../InstalledVersion.java` | インストール済みのプラグインのバージョン（`installed-version`） |
| `config.properties` | 設定例 |
