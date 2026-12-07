# jt-zbr-pmg — pmg

[English](#english) | [繁體中文](#繁體中文) | [日本語](#日本語)

User documentation: [../README.md](../README.md)

## English

Component installed on the Proxmox Mail Gateway host. `./install.sh` installs exactly these files:

| File | Contents |
|---|---|
| `jt-zbr-pmg` → `/usr/local/sbin/` | per-connection program: browser SSO and sign-out (8007), mutual-TLS API (8008); admin CLI `check`, `list`, `token`, `domains`, `revoke`, `apply-allow`, `add-header`, `remove-header` |
| `jt-zbr-pmg-sso.socket`, `jt-zbr-pmg-api.socket`, `jt-zbr-pmg.slice` → `/etc/systemd/system/` | one socket per port (connection limits, address filters written by `jt-zbr-pmg apply-allow`), resource limits for all connections |
| `jt-zbr-pmg@.service` → `/etc/systemd/system/jt-zbr-pmg-sso@.service` and `jt-zbr-pmg-api@.service` | one process per connection, systemd sandbox |
| `jt-zbr-pmg.conf` → `/etc/jt-zbr-pmg/` | settings (kept on upgrade) |

`uninstall.sh` removes the program and units (settings, pinned keys, domain lists and the header action stay; see the plugin README).

## 繁體中文

安裝在 Proxmox Mail Gateway 主機上的元件。`./install.sh` 只會安裝下列檔案：

| 檔案 | 內容 |
|---|---|
| `jt-zbr-pmg` → `/usr/local/sbin/` | 每個連線各自執行的程式：瀏覽器 SSO 與登出 (8007)、雙向 TLS API (8008)；管理指令 `check`、`list`、`token`、`domains`、`revoke`、`apply-allow`、`add-header`、`remove-header` |
| `jt-zbr-pmg-sso.socket`、`jt-zbr-pmg-api.socket`、`jt-zbr-pmg.slice` → `/etc/systemd/system/` | 每個連接埠一個 socket (連線上限、由 `jt-zbr-pmg apply-allow` 寫入的位址篩選)，所有連線合計的資源上限 |
| `jt-zbr-pmg@.service` → `/etc/systemd/system/jt-zbr-pmg-sso@.service` 與 `jt-zbr-pmg-api@.service` | 每個連線一個程序、systemd 隔離設定 |
| `jt-zbr-pmg.conf` → `/etc/jt-zbr-pmg/` | 設定（升級時保留） |

`uninstall.sh` 會移除程式與 unit (設定、已登記的金鑰、網域清單與標頭動作會保留，見外掛 README)。

## 日本語

Proxmox Mail Gateway ホストにインストールするコンポーネントです。`./install.sh` がインストールするのは次のファイルだけです：

| ファイル | 内容 |
|---|---|
| `jt-zbr-pmg` → `/usr/local/sbin/` | 接続ごとに動くプログラム：ブラウザ SSO とログアウト（8007）、相互 TLS API（8008）、管理コマンド `check`、`list`、`token`、`domains`、`revoke`、`apply-allow`、`add-header`、`remove-header` |
| `jt-zbr-pmg-sso.socket`、`jt-zbr-pmg-api.socket`、`jt-zbr-pmg.slice` → `/etc/systemd/system/` | ポートごとのソケット（接続数の上限、`jt-zbr-pmg apply-allow` が書き込むアドレスフィルター）、全接続を合わせたリソース上限 |
| `jt-zbr-pmg@.service` → `/etc/systemd/system/jt-zbr-pmg-sso@.service` と `jt-zbr-pmg-api@.service` | 接続ごとのプロセス、systemd サンドボックス |
| `jt-zbr-pmg.conf` → `/etc/jt-zbr-pmg/` | 設定（アップグレード時も保持） |

`uninstall.sh` はプログラムと unit を削除します（設定、登録済みの鍵、ドメインリスト、ヘッダーアクションは残ります。プラグインの README を参照）。
