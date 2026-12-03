# jt-zbr-pmg v0.4.5

[English](README.md) | [繁體中文](README_zh-TW.md) | **日本語**

[jt-zimbra-plugins](../../README_ja.md) のプラグインの一つです。

**Proxmox Mail Gateway（PMG）** を **Zimbra Classic Web クライアント** に統合します。ユーザーは Zimbra から離れることなく、また PMG に改めてログインすることなく、自分の迷惑メール隔離エリアの管理、メールの判定理由の確認、送信者の信頼／ブロックができます。

## 機能

- **「Proxmox MG」タブ**：PMG 本来の隔離エリア画面をシングルサインオンで Zimbra 内に表示します。
  - 再ログインは不要です。PMG の隔離エリア認証は `ldap` のままにできるため、迷惑メールレポートにログイン用チケットは含まれません。
  - Zimbra へのログイン直後にバックグラウンドで読み込むため、タブはすぐに開きます。認証中は進捗画面を表示します。
  - PMG の画面は Zimbra の表示言語（英語・繁体字中国語・日本語）とライト／ダークの外観に合わせます。
  - 前回タブを開いて以降に隔離エリアへ届いたメール数をタブに表示します。
- **閲覧ウィンドウの判定バー**：PMG を経由したメールについて、迷惑メールスコアと判定、SPF の結果、送信サーバー、PMG が付けた件名タグを表示し、該当したすべてのルールを展開して確認できます。
- **送信者の信頼／ブロック**：送信者またはドメイン全体を、ユーザー自身の PMG 許可リスト／ブロックリストに追加できます。判定バーのボタン、メール一覧の右クリックメニュー（**Proxmox MG ▸**）、または Zimlet パネルの「Proxmox MG」へのドラッグで操作します。
- **画面は 3 言語に対応**：English、繁體中文、日本語。

## スクリーンショット

**「Proxmox MG」タブ：ログイン済みの自分の PMG 隔離エリア**

![「Proxmox MG」タブ：ログイン済みの自分の PMG 隔離エリア](docs/screenshots/quarantine-tab-ja.png)

**疑わしいメールの判定バー（ルールの詳細を展開）**

![疑わしいメールの判定バー（ルールの詳細を展開）](docs/screenshots/verdict-details-ja.png)

**正常なメールの判定バーと「信頼／ブロック／ドメインをブロック」**

![正常なメールの判定バーと「信頼／ブロック／ドメインをブロック」](docs/screenshots/verdict-clean-ja.png)

**メール一覧の右クリックメニュー → Proxmox MG**

![メール一覧の右クリックメニュー → Proxmox MG](docs/screenshots/context-menu-ja.png)


## 仕組み

```
ブラウザ ─▶ Zimbra extension   POST /service/extension/jt-zbr-pmg   （Zimbra セッション ＋ CSRF トークン）
              │
              ├─ 相互 TLS ─▶ PMG :8008  jt-zbr-pmg  → ログイン中のユーザーの quser チケット、またはワンタイム SSO コード
              │
              └─ PMG REST API :8006（ユーザー本人のチケットを使用）→ 隔離件数、許可リスト／ブロックリスト
iframe ─▶ PMG :8007 /sso?c=<ワンタイムコード> → PMG がログイン Cookie を設定 → ログイン済みの隔離エリア画面
```

この統合が PMG 上でユーザー本人より多くの権限を持つことはありません。発行できるのは隔離エリアユーザー（`quser`）のチケットだけで、リストや隔離エリアの操作はすべて、ユーザー本人のチケットで PMG REST API を通して行います。

## 動作要件

| コンポーネント | バージョン |
|---|---|
| Zimbra Collaboration | 10.1（Classic Web クライアント）。10.1.21 Open Source Edition で動作確認済み。 |
| Proxmox Mail Gateway | 9.x。9.1.4 で動作確認済み。 |
| ビルド環境 | JDK 17、`zip`、および[ビルド](#ビルド)に記載の Zimbra の jar。 |

- PMG に Zimbra の LDAP サーバーを指す **LDAP プロファイル** が必要で、ユーザーが PMG の LDAP キャッシュに存在している必要があります（PMG 本来の LDAP 隔離エリアログインと同じ要件です）。
- ドメインは PMG の **リレードメイン** である必要があります。
- PMG のログイン Cookie を Zimbra の画面内で使うため、ブラウザから Zimbra と PMG に **同じサイト** の URL（例：`mail.example.com` と `pmg.example.com`）でアクセスする必要があります。

### ネットワーク

| 送信元 | 宛先 | ポート | 用途 |
|---|---|---|---|
| Zimbra メールボックスサーバー | PMG | 8008/tcp | 統合 API（相互 TLS） |
| Zimbra メールボックスサーバー | PMG | 8006/tcp | PMG REST API |
| ブラウザ | PMG | 8007/tcp | ワンタイム SSO リダイレクト |
| ブラウザ | PMG | 8006/tcp | PMG 隔離エリア画面 |

## ビルド

1. Zimbra サーバーの `/opt/zimbra/lib/jars/` から次の jar を `extension/lib-compile/` にコピーします。コンパイル専用であり、本プロジェクトには **含まれません**：
   `zimbrastore.jar`、`zimbracommon.jar`、`zimbrasoap.jar`、`zimbraclient.jar`、`javax.servlet-api-3.1.0.jar`、`json.jar`。
2. ビルド：
   ```
   extension/build.sh        # → dist/jt-zbr-pmg.jar
   zimlet-classic/build.sh   # → dist/jt_zbr_pmg.zip
   ```

## インストール

例では `mail.example.com`（Zimbra、192.0.2.10）と `pmg.example.com`（PMG、192.0.2.20）を使います。

### 1. PMG

PMG ホストで root として実行します：
```
cd pmg && ./install.sh
```
インストールされるのは次の 4 ファイルだけで、PMG 自体の設定は一切変更しません：

| ファイル | 用途 |
|---|---|
| `/usr/local/sbin/jt-zbr-pmg` | 本体（接続ごとに起動）と管理コマンド `jt-zbr-pmg enroll / list / revoke` |
| `/etc/systemd/system/jt-zbr-pmg.socket` | 8007 と 8008 で待ち受け |
| `/etc/systemd/system/jt-zbr-pmg@.service` | 接続ごとのサービス（厳格な systemd サンドボックス） |
| `/etc/jt-zbr-pmg/jt-zbr-pmg.conf` | 設定（[設定](#設定)を参照） |

`/etc/jt-zbr-pmg/jt-zbr-pmg.conf` を編集し、`api_allow` に Zimbra サーバーのアドレス、`sso_allow` にクライアントのネットワーク、`redirect_url` に PMG 隔離エリアの URL を設定します。未設定の場合はすべて拒否されます。

### 2. Zimbra のクライアント鍵

Zimbra メールボックスサーバーで root として実行します。秘密鍵はこのホストで生成され、外に出ることはありません：
```
extension/client-keygen.sh mail.example.com
```
表示された証明書 `/opt/zimbra/conf/jt-zbr-pmg/client.pem` **だけ** を PMG ホストにコピーして登録します：
```
jt-zbr-pmg enroll mail.example.com client.pem
jt-zbr-pmg list
```

### 3. Zimbra extension

```
install -d -o zimbra -g zimbra /opt/zimbra/lib/ext/jt-zbr-pmg
install -o zimbra -g zimbra -m 644 dist/jt-zbr-pmg.jar /opt/zimbra/lib/ext/jt-zbr-pmg/
install -o zimbra -g zimbra -m 640 extension/config.properties /opt/zimbra/conf/jt-zbr-pmg/
```
`/opt/zimbra/conf/jt-zbr-pmg/config.properties`（PMG の URL、`client.name`）を編集し、mailboxd を再起動します：
```
su - zimbra -c "zmmailboxdctl restart"
```

### 4. Zimlet

```
su - zimbra -c "zmzimletctl deploy /path/to/jt_zbr_pmg.zip"
```
`zmzimletctl deploy` は `default` COS で zimlet を有効にします。特定のユーザーだけに公開する場合：
```
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +jt_zbr_pmg"
su - zimbra -c "zmprov mc <cos> +zimbraZimletAvailableZimlets +jt_zbr_pmg"
su - zimbra -c "zmprov fc zimlet"
```
zimlet が有効になっていないアカウントからのリクエストは、extension が拒否します。

## アップグレード

- **PMG**：`pmg/install.sh` を再実行します。設定ファイルと登録済みの鍵は保持されます。
- **Extension**：jar を置き換えて mailboxd を再起動します。設定ファイルの変更は再起動なしで反映されます。
- **Zimlet**：新しい zip を `zmzimletctl deploy` でデプロイし、上記の COS コマンドを再実行します（デプロイすると `default` COS で再び有効になるため）。

## アンインストール

- Zimbra：`zmzimletctl undeploy jt_zbr_pmg` を実行し、`/opt/zimbra/lib/ext/jt-zbr-pmg/` を削除して mailboxd を再起動します。
- PMG：`pmg/uninstall.sh`。`/etc/jt-zbr-pmg/` と `/var/lib/jt-zbr-pmg/` は残るので、不要なら削除してください。

## 設定

### PMG：`/etc/jt-zbr-pmg/jt-zbr-pmg.conf`

| キー | 既定値 | 説明 |
|---|---|---|
| `sso_port` | `8007` | ブラウザ SSO のポート |
| `sso_allow` | なし | SSO ポートを使えるクライアントネットワーク（IPv4 CIDR） |
| `api_port` | `8008` | 統合 API のポート（相互 TLS） |
| `api_allow` | なし | API を呼び出せる Zimbra サーバー（IPv4 CIDR） |
| `redirect_url` | なし | ブラウザの移動先となる PMG 隔離エリアの URL。例：`https://pmg.example.com:8006/quarantine` |
| `tls_pem` | `/etc/pmg/pmg-api.pem` | TLS 証明書と鍵（PMG 自身のもので、PMG が更新） |
| `code_ttl` | `30` | ワンタイム SSO コードの有効秒数 |
| `rate_ticket` ／ `rate_sso` | `30` ／ `10` | アカウントごとの 1 分あたりのリクエスト上限 |
| `rate_rotate` | `5` | クライアントごとの 1 日あたりの鍵ローテーション上限 |
| `rotate_overlap` | `7` | ローテーション後に古い鍵が有効な日数 |
| `max_cert_days` | `400` | ローテーション時に受け付けるクライアント証明書の最長有効期間 |
| `allowed_domains` | 空 | 対象ドメインを限定。空の場合は PMG のすべてのリレードメイン |

### Zimbra：`/opt/zimbra/conf/jt-zbr-pmg/config.properties`

| キー | 例 | 説明 |
|---|---|---|
| `pmg.api.url` | `https://pmg.example.com:8008/api/v1` | 統合 API |
| `pmg.rest.url` | `https://pmg.example.com:8006/api2/json` | PMG REST API |
| `sso.baseUrl` | `https://pmg.example.com:8007/sso` | ブラウザ SSO エンドポイント |
| `pmg.timeoutMs` | `10000` | リクエストのタイムアウト（ミリ秒） |
| `client.keystore` ／ `client.passwordFile` | `/opt/zimbra/conf/jt-zbr-pmg/client.p12` ／ `.pass` | クライアント鍵 |
| `client.name` | `mail.example.com` | 新しく生成するクライアント証明書の名前 |
| `client.validityDays` ／ `client.rotateDaysBefore` | `365` ／ `30` | クライアント証明書の有効期間と、期限の何日前にローテーションするか |
| `zimlet.name` | `jt_zbr_pmg` | この zimlet が有効なアカウントだけが統合機能を利用可能 |

## セキュリティ

- Zimbra と PMG の間で **SSH は使わず、パスワードも保存しません**。2 台のサーバーは相互 TLS の HTTPS で通信します。
- PMG はクライアント鍵を **フィンガープリントで固定** し、送信元アドレスも制限します。認証局（CA）を使わないため、悪用されうる CA の鍵も存在しません。
- **鍵の自動ローテーション**：クライアント証明書の期限の 30 日前に、extension が Zimbra サーバー上で新しい鍵を生成し、現在の鍵で PMG に登録します。PMG は古い鍵をさらに 7 日間受け付けます。`jt-zbr-pmg revoke <名前>` でいつでもサーバーを失効できます。
- **最小権限**：発行できるのは隔離エリアユーザーのチケットだけで、対象は PMG のリレードメインに属し、PMG の LDAP キャッシュに存在するアカウントに限られます。PMG のチケット署名鍵が PMG の外に出ることはありません。
- **ブラウザ**：受け取るのは 30 秒間有効な一度きりのコードだけです。extension の呼び出しには有効な Zimbra セッションと CSRF トークンが必要で、管理者による代理ログイン（「メールを表示」）のセッションは拒否されます。
- **PMG 上のサンドボックス**：接続ごとに短命なプロセスで動作し、Linux ケーパビリティを持たず、自身の状態ディレクトリ以外のファイルシステムは読み取り専用で、システムコールも制限されます。
- **監査ログ**：PMG はすべてのリクエスト、拒否、登録、鍵ローテーションを syslog（タグ `jt-zbr-pmg`）に記録します。Zimbra は `mailbox.log`（接頭辞 `jt-zbr-pmg:`）に記録します。

## 制限事項

- Zimbra **Classic** Web クライアントのみ対応しています。Modern Web クライアントへの対応を予定しています。
- Zimlet パネル項目、右クリックメニュー、判定バーは Classic UI の機能です。

## ライセンス

[GNU Affero General Public License v3.0](../../LICENSE)（AGPL-3.0-only）。
AGPL-3.0 第 13 条の要件に従い、「Proxmox MG」タブと Zimlet パネル項目に本ソースコードへのリンクがあります。改変したものを他のユーザーに提供する場合は、このリンクが改変後のソースコードを指すようにしてください。

## 免責事項

本プロジェクトは Synacor, Inc.（Zimbra）および Proxmox Server Solutions GmbH とは無関係であり、その承認を受けたものではありません。Zimbra および Proxmox は各所有者の商標です。ご利用は自己責任でお願いします。まず本番以外の環境でテストしてください。
