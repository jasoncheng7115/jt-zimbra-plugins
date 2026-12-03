# jt-zbr-pmg v0.4.7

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

**正常なメールの判定バーと「信頼／ブロック／ドメインをブロック」**

![正常なメールの判定バーと「信頼／ブロック／ドメインをブロック」](docs/screenshots/verdict-clean-ja.png)

**疑わしいメールの判定バー（ルールの詳細を展開）**

![疑わしいメールの判定バー（ルールの詳細を展開）](docs/screenshots/verdict-details-ja.png)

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

## インストール

各ホストで 2 行だけです：インストーラーをダウンロードして実行します。インストーラーは PMG と Zimbra のどちらで動いているかを自動判別し、同じバージョンのビルド済みパッケージをダウンロードして、インストール前に SHA-256 を検証します。
**root** で実行してください。例：Zimbra `mail.example.com`（192.0.2.10）、PMG `pmg.example.com`。

**1. PMG ホストで**
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v0.4.7/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --zimbra 192.0.2.10
```
PMG 側コンポーネントをインストールし、`jt-zbr-pmg check`（[PMG の前提条件](#pmg-の前提条件)を参照）を実行して、手順 2 で実行するコマンド（1 時間有効なワンタイムトークン付き）を表示します。

**2. Zimbra サーバーで**：手順 1 で表示されたコマンドを貼り付けます。例：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v0.4.7/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --pmg pmg.example.com --token <token> --all-cos
```
このサーバーの鍵を作成し（秘密鍵はサーバーの外に出ません）、トークンで PMG に登録し、extension と zimlet をインストールして、すべての COS（または `--cos <名前>` のみ）で zimlet を有効にします。mailboxd を再起動する前に確認します（Webmail、IMAP、ActiveSync が 1〜2 分停止します）。

**3. ユーザー**は Web クライアントを **F5／Ctrl+R／Cmd+R** で再読み込み（またはログアウトして再ログイン）すると「**Proxmox MG**」タブが表示されます。強制再読み込み（Ctrl+Shift+R）では古いページのままになることがあります。

オプション：`--clients <CIDR,...>`（PMG：ブラウザのサインインを許可するネットワーク。既定はプライベートアドレス）、`--url <隔離エリアの URL>`（PMG）、`--cos <名前>`（複数指定可）、`--yes`（確認せずに再起動）、`--no-restart`、`--package <ファイル>`（ダウンロード済みのパッケージを使用。インターネットに接続できない場合など）。すべてのオプションは `--help` で確認できます。

### インストーラーが PMG にヘッダーを追加する理由

Zimbra の判定バーは、PMG がそのメールをどう判定したかを表示します。PMG はこの情報をメールヘッダーに書き込むことができ（PMG の既定ルール **Modify Header** は `X-SPAM-LEVEL` として書き込みます）、zimlet はそこから読み取ります。

しかし多くの Zimbra サーバーでは、サーバー自身のアンチスパム（amavis と SpamAssassin。既定で有効）も動いています。amavis は自分の迷惑メールヘッダーを付ける前に、**既存の `X-Spam-*` ヘッダーをすべて削除**します。PMG の `X-SPAM-LEVEL` も削除されるため、そのようなサーバーでは情報が失われ、判定バーを表示できません。

そこでインストーラーは PMG の **Modify Header** ルールにアクションを 1 つ追加し、同じ情報を amavis が扱わない名前 `X-PMG-Spam-Info` でもう一度書き込みます。ヘッダーを 1 つ追加するだけで、PMG のフィルター、隔離、配信の動作は変わりません。そのルールがない場合、PMG はもともと迷惑メール情報を付けないため、インストーラーはこのヘッダーだけを付ける受信ルールを作成します。自分で行う場合はインストール時に `--no-header` を指定し、後から `jt-zbr-pmg add-header` で追加するか、PMG の管理画面（Mail Filter → Rules）でアクションを削除できます。判定バーが表示されるのは、ヘッダーを追加した後に受信したメールだけです。

### PMG の前提条件

`jt-zbr-pmg check`（インストーラーが実行し、後からいつでも実行可能）が次の項目を確認し、問題があれば修正方法を表示します：

| 確認項目 | 理由 |
|---|---|
| Zimbra の LDAP サーバーを指す LDAP プロファイルがあり、ユーザーが PMG の LDAP キャッシュにある | ユーザーは PMG 本来の LDAP 隔離エリアログインと同じ方法で解決されます。新しいユーザーは PMG の次回 LDAP 同期（`pmgsh create /config/ldap/<プロファイル>/sync`）後に利用できます |
| リレードメイン | PMG のリレードメインのアカウントだけがサインインできます |
| ヘッダー `X-PMG-Spam-Info` を付ける有効な受信ルール：インストーラーが PMG の既定ルール **Modify Header** に追加します（`jt-zbr-pmg add-header`。不要なら `--no-header`） | 判定バーは PMG の迷惑メール情報を持つメールにだけ表示されます。Zimbra サーバー自身でもアンチスパム（amavis）が有効な場合、PMG 既定の `X-SPAM-LEVEL` だけでは不十分です：amavis はすべての `X-Spam-*` ヘッダーを削除します |
| SPF チェックが有効 | 判定バーに `Received-SPF` の結果を表示します |

判定バーが表示されるのは、ヘッダーを追加した後に **PMG を経由した** メール（外部からのメール、隔離エリアから配信したメール）です。内部メールや送信済みメールには PMG のヘッダーがないため表示されません。

## アップグレード

新しいバージョンのインストーラーを両方のホストで実行します。先に PMG、次に各 Zimbra サーバーです。トークンは不要です：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v<新バージョン>/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh
```
設定、鍵、COS の有効化状態は保持されます。mailboxd は extension が変わった場合にだけ（確認のうえ）再起動します。

## アンインストール

まず各 Zimbra サーバーで、最後に PMG ホストで実行します：
```
bash jt-zbr-pmg-install.sh --uninstall           # --purge を付けると設定と鍵も削除します
```
Zimbra では zimlet（すべての COS から）と extension を削除し、PMG 上のこのサーバーの鍵を登録解除して、mailboxd を再起動する前に確認します。PMG ではプログラムと systemd unit を削除します。PMG 自体の設定は変更しません。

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

## ソースからのビルド

開発時にのみ必要です。`release.sh` はリリース用ファイル（パッケージ、インストーラー、SHA256SUMS）を `dist/release/` に作成します。
JDK 17 と、Zimbra サーバー（`/opt/zimbra/lib/jars/`）から `extension/lib-compile/` にコピーした次の jar が必要です。Zimbra サーバー上で実行する場合は、`extension/build.sh` と `zimlet-classic/build.sh` が Zimbra 付属の JDK と jar を使います：
`zimbrastore.jar`、`zimbracommon.jar`、`zimbrasoap.jar`、`zimbraclient.jar`、`javax.servlet-api-3.1.0.jar`、`json.jar`。
これらの jar はコンパイル専用で、本プロジェクトには含まれません。

## ライセンス

[GNU Affero General Public License v3.0](../../LICENSE)（AGPL-3.0-only）。
AGPL-3.0 第 13 条の要件に従い、「Proxmox MG」タブと Zimlet パネル項目に本ソースコードへのリンクがあります。改変したものを他のユーザーに提供する場合は、このリンクが改変後のソースコードを指すようにしてください。

## 免責事項

本プロジェクトは Synacor, Inc.（Zimbra）および Proxmox Server Solutions GmbH とは無関係であり、その承認を受けたものではありません。Zimbra および Proxmox は各所有者の商標です。ご利用は自己責任でお願いします。まず本番以外の環境でテストしてください。
