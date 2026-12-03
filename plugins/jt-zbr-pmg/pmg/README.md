# jt-zbr-pmg — pmg

[English](#english) | [繁體中文](#繁體中文) | [日本語](#日本語)

User documentation: [../README.md](../README.md)

## English

Component installed on the Proxmox Mail Gateway host. `./install.sh` installs exactly these files:

| File | Contents |
|---|---|
| `jt-zbr-pmg` → `/usr/local/sbin/` | per-connection program: browser SSO (8007), mutual-TLS API (8008); admin CLI `enroll`, `list`, `revoke` |
| `jt-zbr-pmg.socket`, `jt-zbr-pmg@.service` → `/etc/systemd/system/` | socket activation and systemd sandbox |
| `jt-zbr-pmg.conf` → `/etc/jt-zbr-pmg/` | settings (kept on upgrade) |

`uninstall.sh` removes the program and units.

## 繁體中文

安裝在 Proxmox Mail Gateway 主機上的元件。`./install.sh` 只會安裝下列檔案：

| 檔案 | 內容 |
|---|---|
| `jt-zbr-pmg` → `/usr/local/sbin/` | 每個連線各自執行的程式：瀏覽器 SSO（8007）、雙向 TLS API（8008）；管理指令 `enroll`、`list`、`revoke` |
| `jt-zbr-pmg.socket`、`jt-zbr-pmg@.service` → `/etc/systemd/system/` | socket 啟動與 systemd 隔離設定 |
| `jt-zbr-pmg.conf` → `/etc/jt-zbr-pmg/` | 設定（升級時保留） |

`uninstall.sh` 會移除程式與 unit。

## 日本語

Proxmox Mail Gateway ホストにインストールするコンポーネントです。`./install.sh` がインストールするのは次のファイルだけです：

| ファイル | 内容 |
|---|---|
| `jt-zbr-pmg` → `/usr/local/sbin/` | 接続ごとに動くプログラム：ブラウザ SSO（8007）、相互 TLS API（8008）、管理コマンド `enroll`、`list`、`revoke` |
| `jt-zbr-pmg.socket`、`jt-zbr-pmg@.service` → `/etc/systemd/system/` | socket 起動と systemd サンドボックス |
| `jt-zbr-pmg.conf` → `/etc/jt-zbr-pmg/` | 設定（アップグレード時も保持） |

`uninstall.sh` はプログラムと unit を削除します。
