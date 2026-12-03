# jt-zbr-pmg — extension

[English](#english) | [繁體中文](#繁體中文) | [日本語](#日本語)

User documentation: [../README.md](../README.md)

## English

Zimbra server extension `jt-zbr-pmg` (Java 17), endpoint `POST /service/extension/jt-zbr-pmg`.
Build: copy the Zimbra jars listed in the plugin README into `lib-compile/`, then `./build.sh` → `../dist/jt-zbr-pmg.jar`.

| File | Contents |
|---|---|
| `src/.../JtZbrPmgExtension.java` | registers the HTTP handler |
| `src/.../SsoHandler.java` | request checks (session, CSRF, account, zimlet enabled) and actions `sso`, `count`, `welcome`, `block` |
| `src/.../PmgClient.java` | mutual-TLS client for the PMG component, PMG REST calls with the user's ticket, automatic key rotation |
| `src/.../Config.java` | `config.properties`, reloaded when changed |
| `config.properties` | example configuration |
| `client-keygen.sh` | creates the first client key on the Zimbra server |

## 繁體中文

Zimbra 伺服器 extension `jt-zbr-pmg`（Java 17），端點為 `POST /service/extension/jt-zbr-pmg`。
建置：把外掛 README 列出的 Zimbra jar 複製到 `lib-compile/`，再執行 `./build.sh` → `../dist/jt-zbr-pmg.jar`。

| 檔案 | 內容 |
|---|---|
| `src/.../JtZbrPmgExtension.java` | 註冊 HTTP handler |
| `src/.../SsoHandler.java` | 請求檢查（工作階段、CSRF、帳號、zimlet 是否啟用）與 `sso`、`count`、`welcome`、`block` 動作 |
| `src/.../PmgClient.java` | 連 PMG 元件的雙向 TLS 用戶端、以使用者 ticket 呼叫 PMG REST、金鑰自動輪替 |
| `src/.../Config.java` | 讀取 `config.properties`，檔案變更時自動重新載入 |
| `config.properties` | 設定範例 |
| `client-keygen.sh` | 在 Zimbra 伺服器上產生第一把用戶端金鑰 |

## 日本語

Zimbra サーバー extension `jt-zbr-pmg`（Java 17）。エンドポイントは `POST /service/extension/jt-zbr-pmg` です。
ビルド：プラグインの README に記載の Zimbra の jar を `lib-compile/` にコピーし、`./build.sh` → `../dist/jt-zbr-pmg.jar`。

| ファイル | 内容 |
|---|---|
| `src/.../JtZbrPmgExtension.java` | HTTP ハンドラーの登録 |
| `src/.../SsoHandler.java` | リクエストの検査（セッション、CSRF、アカウント、zimlet の有効化）と `sso`、`count`、`welcome`、`block` の各アクション |
| `src/.../PmgClient.java` | PMG コンポーネント向けの相互 TLS クライアント、ユーザーのチケットによる PMG REST 呼び出し、鍵の自動ローテーション |
| `src/.../Config.java` | `config.properties` の読み込み（変更時に自動再読み込み） |
| `config.properties` | 設定例 |
| `client-keygen.sh` | Zimbra サーバー上で最初のクライアント鍵を作成 |
