# jt-zbr-pmg v0.8.2

[English](README.md) | [繁體中文](README_zh-TW.md) | **日本語**

[jt-zimbra-plugins](../../README_ja.md) のプラグインの一つです。

**Web サイト：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-pmg/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-pmg/ja.html) — 機能の紹介、スクリーンショット、インストールコマンド。

**Proxmox Mail Gateway（PMG）** を **Zimbra Web クライアント（Classic と Modern）** に統合します。ユーザーは Zimbra から離れることなく、また PMG に改めてログインすることなく、自分の迷惑メール隔離エリアの管理、メールの判定理由の確認、送信者の信頼/ブロックができます。

## 機能

- **「Proxmox MG」タブ**：PMG 本来の隔離エリア画面をシングルサインオンで Zimbra 内に表示します。
  - 再ログインは不要です。PMG の隔離エリア認証は `ldap` のままにできるため、迷惑メールレポートにログイン用チケットは含まれません。
  - Zimbra へのログイン直後にバックグラウンドで読み込むため、タブはすぐに開きます。認証中は進捗画面を表示します。
  - **PMG はユーザーの言語とテーマを自動で引き継ぎます**：Zimbra の表示言語（英語・繁体字中国語・日本語）とライト/ダークの外観を PMG に渡します。Modern Web クライアントでライト/ダークを切り替えると、PMG も切り替わります。
  - 前回タブを開いて以降に隔離エリアへ届いたメール数をタブに表示します。
- **閲覧ウィンドウの判定バー**：PMG を経由したメールについて、迷惑メールスコアと判定、SPF の結果、送信サーバー（名前だけを表示し、クリックすると配送経路の全体を表示：経由ごとの送信ホスト、逆引き名、IP、受信ホスト、プロトコル、時刻、遅延）、PMG が付けた件名タグを表示し、該当したすべてのルールを展開して確認できます。新しいウィンドウで開いたメールにも表示します。
- **送信者の信頼/ブロック**：送信者またはドメイン全体を、ユーザー自身の PMG 許可リスト/ブロックリストに追加できます。判定バーのボタン、メール一覧の右クリックメニュー（**Proxmox MG**）、または Zimlet パネルの「Proxmox MG」へのドラッグで操作します。
  - どの操作も先に確認します。「キャンセル」にフォーカスがあるため、誤操作しても変更されません。
  - 判定バーには送信者やドメインがすでに信頼/ブロック済みかを表示し、ボタンは「**信頼を解除**」「**ブロックを解除**」に変わります。アドレスが一方のリストからもう一方へ移る場合は、確認画面で説明します。
- **Classic と Modern Web クライアント**：インストーラーは 1 つです。Modern Web クライアントでは「Proxmox MG」タブが「メール」の隣にあり、判定バーはメール本文の上、メールの「その他」メニューに **Proxmox MG** があります。Modern の部分は Modern Web クライアントがあるサーバー（Network Edition）にだけインストールされ、Open Source Edition には Classic の部分だけが入ります。
- **画面は 3 言語に対応**：English、繁體中文、日本語。

## スクリーンショット

### Classic Web クライアント

**「Proxmox MG」タブ：ログイン済みの自分の PMG 隔離エリア**

![「Proxmox MG」タブ：ログイン済みの自分の PMG 隔離エリア](docs/screenshots/quarantine-tab-ja.png)

**正常なメールの判定バーと「信頼/ブロック/ドメインをブロック」**

![正常なメールの判定バーと「信頼/ブロック/ドメインをブロック」](docs/screenshots/verdict-clean-ja.png)

**ルールの詳細を展開した判定バー：国税局を装ったこの通知は PMG では 0 点ですが、PMG のルールが件名に付けた「詐欺の疑い」タグも表示**

![ルールの詳細を展開した判定バー：国税局を装ったこの通知は PMG では 0 点ですが、PMG のルールが件名に付けた「詐欺の疑い」タグも表示](docs/screenshots/verdict-details-ja.png)

**メール一覧の右クリックメニュー → Proxmox MG**

![メール一覧の右クリックメニュー → Proxmox MG](docs/screenshots/context-menu-ja.png)

### Modern Web クライアント

**Modern Web クライアント：「メール」の隣の「Proxmox MG」タブ（ログイン済み）**

![Modern Web クライアント：「メール」の隣の「Proxmox MG」タブ（ログイン済み）](docs/screenshots/modern-quarantine-tab-ja.png)

**Modern Web クライアント：メール本文の上の判定バー**

![Modern Web クライアント：メール本文の上の判定バー](docs/screenshots/modern-verdict-clean-ja.png)

**Modern Web クライアント：疑わしいメール（ルールの詳細を展開）**

![Modern Web クライアント：疑わしいメール（ルールの詳細を展開）](docs/screenshots/modern-verdict-details-ja.png)

**Modern Web クライアント：信頼/ブロックは必ず確認**

![Modern Web クライアント：信頼/ブロックは必ず確認](docs/screenshots/modern-confirm-ja.png)

**Modern Web クライアント：メールのメニューの信頼/ブロック**

![Modern Web クライアント：メールのメニューの信頼/ブロック](docs/screenshots/modern-menu-ja.png)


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
| Zimbra Collaboration | 10.1（Classic Web クライアント。Network Edition では Modern Web クライアントも）。Open Source Edition（OSE）10.1.21 と Network Edition（NE）10.1.21・10.1.22 で動作確認済み。 |
| Proxmox Mail Gateway | 9.x。9.1.4・9.1.9 で動作確認済み。 |

- Zimbra は自身でユーザーを認証しても、外部の **Active Directory/LDAP** で認証してもかまいません。PMG の LDAP プロファイルは任意です。構成ごとの違いは[認証の組み合わせ](#認証の組み合わせ)を参照してください。
- ドメインは PMG の **リレードメイン** である必要があります。
- PMG の HTTPS 証明書は **ユーザーのブラウザーから信頼されている** 必要があります（PMG 管理画面の ACME/Let's Encrypt、またはブラウザーに配布済みの社内 CA）。Zimbra サーバー自体には不要です：インストーラーが PMG のインストーラーが表示した証明書のフィンガープリント（`--pmg-fp`）で PMG の証明書を確認し、その証明書または発行元 CA を信頼します。PMG 既定の自己署名証明書（PMG のホスト名すら含まない）でも動作します。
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
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v0.8.2/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --zimbra 192.0.2.10
```
PMG 側コンポーネントをインストールし、`jt-zbr-pmg check`（[PMG の前提条件](#pmg-の前提条件)を参照）を実行して、手順 2 で実行するコマンド（1 時間有効なワンタイムトークン付き）を表示します。

**2. Zimbra サーバーで**：手順 1 で表示されたコマンドを貼り付けます。例：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v0.8.2/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --pmg pmg.example.com --token <token> --pmg-fp <フィンガープリント> --all-cos
```
まずフィンガープリント（`--pmg-fp`）で PMG の証明書を確認し、このサーバーの鍵を作成し（秘密鍵はサーバーの外に出ません）、トークンで PMG に登録し、extension と zimlet をインストールして、すべての COS（または `--cos <名前>` のみ）で zimlet を有効にします。mailboxd を再起動する前に確認します（Webmail、IMAP、ActiveSync が 1〜2 分停止します）。

**3. ユーザー**は Web クライアントを **F5/Ctrl+R/Cmd+R** で再読み込み（またはログアウトして再ログイン）すると「**Proxmox MG**」タブが表示されます。強制再読み込み（Ctrl+Shift+R）では古いページのままになることがあります。

オプション：`--clients <CIDR,...>`（PMG：ブラウザのサインインを許可するネットワーク。既定はプライベートアドレス）、`--url <隔離エリアの URL>`（PMG）、`--pmg-fp <sha256>`（Zimbra：PMG 証明書のフィンガープリント）、`--cos <名前>`（複数指定可）、`--yes`（確認せずに再起動）、`--no-restart`、`--package <ファイル>`（ダウンロード済みのパッケージを使用。インターネットに接続できない場合など）、`--no-modern`（Zimbra：Classic Web クライアントのみ）。

**複数の Zimbra サーバー**：PMG で `--zimbra 192.0.2.10,192.0.2.11` とすると、サーバーごとに専用のワンタイムトークン付きコマンドを表示します。後から追加するサーバーは、`--zimbra <アドレス>` で PMG 側のインストーラーを再実行します（アドレスを追加し、新しいコマンドを表示します）。

**PMG クラスター**：クラスターのプライマリノードにインストールします。隔離エリアとリストは PMG がプライマリノードで処理します。他のノードへのフェイルオーバーは未検証です。すべてのオプションは `--help` で確認できます。

### インストーラーが PMG にヘッダーを追加する理由

Zimbra の判定バーは、PMG がそのメールをどう判定したかを表示します。PMG はこの情報をメールヘッダーに書き込むことができ（PMG の既定ルール **Modify Header** は `X-SPAM-LEVEL` として書き込みます）、zimlet はそこから読み取ります。

しかし多くの Zimbra サーバーでは、サーバー自身のアンチスパム（amavis と SpamAssassin。既定で有効）も動いています。amavis は自分の迷惑メールヘッダーを付ける前に、**既存の `X-Spam-*` ヘッダーをすべて削除**します。PMG の `X-SPAM-LEVEL` も削除されるため、そのようなサーバーでは情報が失われ、判定バーを表示できません。

そこでインストーラーは PMG の **Modify Header** ルールにアクションを 1 つ追加し、同じ情報を amavis が扱わない名前 `X-PMG-Spam-Info` でもう一度書き込みます。ヘッダーを 1 つ追加するだけで、PMG のフィルター、隔離、配信の動作は変わりません。そのルールがない場合、PMG はもともと迷惑メール情報を付けないため、インストーラーはこのヘッダーだけを付ける受信ルールを作成します。自分で行う場合はインストール時に `--no-header` を指定し、後から `jt-zbr-pmg add-header` で追加するか、PMG の管理画面（Mail Filter → Rules）でアクションを削除できます。判定バーが表示されるのは、ヘッダーを追加した後に受信したメールだけです。

### PMG の前提条件

`jt-zbr-pmg check`（インストーラーが実行し、後からいつでも実行可能）が次の項目を確認し、問題があれば修正方法を表示します：

| 確認項目 | 理由 |
|---|---|
| LDAP プロファイル（任意） | ユーザーのエイリアスを 1 つの隔離エリアにまとめ、PMG の隔離エリアを直接開けるようにします。[認証の組み合わせ](#認証の組み合わせ)を参照 |
| リレードメイン | PMG のリレードメインのアカウントだけがサインインできます |
| ヘッダー `X-PMG-Spam-Info` を付ける有効な受信ルール：インストーラーが PMG の既定ルール **Modify Header** に追加します（`jt-zbr-pmg add-header`。不要なら `--no-header`） | 判定バーは PMG の迷惑メール情報を持つメールにだけ表示されます。Zimbra サーバー自身でもアンチスパム（amavis）が有効な場合、PMG 既定の `X-SPAM-LEVEL` だけでは不十分です：amavis はすべての `X-Spam-*` ヘッダーを削除します |
| SPF チェックが有効 | 判定バーに `Received-SPF` の結果を表示します |
| ユーザーのブラウザーが信頼する証明書（PMG 管理画面 → Certificates：ACME/Let's Encrypt、または社内 CA） | ブラウザーは Proxmox MG タブで PMG の隔離エリア画面とサインインのリダイレクトを開きます。自己署名証明書ではそこで証明書エラーになります |

判定バーが表示されるのは、ヘッダーを追加した後に **PMG を経由した** メール（外部からのメール、隔離エリアから配信したメール）です。内部メールや送信済みメールには PMG のヘッダーがないため表示されません。

## 認証の組み合わせ

**Zimbra が Active Directory や LDAP でログインしていても、プラグインは使えますか？使えます。** プラグインはパスワードを扱いません。ユーザーが Zimbra にログインすれば、パスワードを Zimbra 自身が確認していても、AD/LDAP に任せていても、preauth/SAML でサインインしていても、プラグインには誰なのかがわかります。決めるのは 1 つだけ：**PMG** にもユーザー情報を読ませるかどうか（PMG 管理画面 → Configuration → LDAP）です。

| Zimbra のログイン方法 | PMG の設定 | エイリアス宛ての迷惑メール | PMG の隔離エリアを直接開く |
|---|---|---|---|
| Zimbra がパスワードを管理 | **推奨：** Zimbra のユーザー情報を指す LDAP プロファイル（[設定値](#pmg-の-ldap-プロファイル)） | 本人の隔離エリアに入る | Zimbra のパスワードで |
| 社内の AD/LDAP | **推奨：** 同じ AD/LDAP を指す LDAP プロファイル（[設定値](#pmg-の-ldap-プロファイル)） | 本人の隔離エリアに入る（エイリアスは AD に登録） | AD のパスワードで。どこでも同じパスワード |
| どちらでも | **最も簡単：** 設定しない | アドレスごとに別々の隔離エリア | 不可。隔離エリアは Zimbra からのみ |

どの場合も、Proxmox MG タブ、新着件数、信頼/ブロックはそのまま使えます。

- *エイリアス*：同じメールボックスに届く別のアドレス。例：営業担当の `sales@example.com`。
- *PMG を直接開く*：Zimbra を通さずに開くこと。例：PMG が毎日送る迷惑メールレポートのリンク。

**避けるべき 2 つの設定**

- **Zimbra は AD でログインするのに、PMG は Zimbra のユーザー情報を読む。** PMG を直接開くと AD のパスワードは使えず、Zimbra に残っている古いパスワードが使えてしまいます。どうしてもこの設定にする場合は、古いパスワードを削除してください：`zmprov ma user@example.com userPassword ""`（検証済み：AD でのサインインとプラグインはそのまま動作）。
- **同じアドレスが 2 つの LDAP プロファイルにある**（例：Zimbra と AD）。PMG を直接開くと、PMG はログインのたびにランダムにプロファイルを選ぶため、あるときは一方、あるときはもう一方のパスワードになります。`jt-zbr-pmg check` が警告します。

### 検証済みの組み合わせ

jt-zbr-pmg はサインイン中の Zimbra アカウントを次のように対応付けます：PMG の LDAP プロファイルがそのアドレスを知っていればそのアカウントのプライマリアドレス、なければそのアドレス自体（`user_lookup = auto`、既定。`user_lookup = ldap` ではどのプロファイルにもないアドレスを拒否）。

検証済みの組み合わせ（Zimbra 10.1.21、PMG 9.1、Active Directory と外部 LDAP サーバーとして Samba を使用）：

| Zimbra の認証 | PMG の LDAP プロファイル | Proxmox MG タブ、件数、信頼/ブロック | エイリアスの統合 | PMG への直接ログイン（Zimbra 外） |
|---|---|---|---|---|
| 内部 | なし | 動作（アカウント自身のアドレスの隔離エリア） | なし | 不可 |
| 内部 | Zimbra LDAP | 動作 | あり | Zimbra のパスワード |
| 外部 AD/LDAP | なし | 動作（自身のアドレス） | なし | 不可 |
| 外部 AD/LDAP | 同じ AD/LDAP | 動作 | あり（エイリアスが AD の `proxyAddresses`/`mail` にある場合） | AD のパスワード |
| 外部 AD/LDAP | 同じ AD だがユーザーに `mail` 属性がない | `user_lookup = auto` で動作（自身のアドレス）、`ldap` では拒否 | なし | 不可 |
| 外部 AD/LDAP | Zimbra LDAP | 動作 | あり | ⚠️ AD のパスワードは**使えない**が、Zimbra LDAP に残っている**古いローカルパスワードは使える** |
| すべて | Zimbra LDAP **と** AD でアドレスが重複 | 動作（jt-zbr-pmg は固定の順序） | あり | ⚠️ PMG はログインのたびにランダムなプロファイルでパスワードを確認。`jt-zbr-pmg check` が警告 |

PMG の隔離エリア認証モード（`ticket`、`ldap`、`ldapticket`）はプラグインに影響しません（3 つとも検証済み）。また、PMG の API 経由の LDAP パスワードログインを防ぐものでもありません。

### PMG の LDAP プロファイル

**Zimbra LDAP 用の PMG LDAP プロファイル**（パスワードハッシュを読めない読み取り専用アカウント）：

| 項目 | 値 |
|---|---|
| サーバー/ポート | Zimbra の LDAP サーバー、389（または LDAPS） |
| Base DN | `ou=people,dc=example,dc=com`（Zimbra のドメイン。ドメインごとに 1 プロファイル） |
| Bind ユーザー | `uid=zmpostfix,cn=appaccts,cn=zimbra`。パスワード：Zimbra で `zmlocalconfig -s ldap_postfix_password` |
| フィルター | `(&(objectClass=zimbraAccount)(zimbraMailStatus=enabled))`（閉鎖されたアカウントを除外）。このアカウントは `zimbraAccountStatus` を読めないため、その属性でフィルターすると 1 件も見つかりません |
| アカウント属性/メール属性 | `uid`/`mail`（プライマリアドレスとエイリアスを含む） |

**Active Directory 用の PMG LDAP プロファイル**：アカウント属性 `sAMAccountName`、メール属性 `mail, proxyAddresses`、フィルター `(objectClass=user)`、一般のドメインユーザーで bind、Base DN はユーザーの OU。ドメインコントローラーは通常 LDAPS か StartTLS を要求します（モード `ldaps`/`ldap+starttls`）。

LDAP プロファイルを追加・変更したら、同期（PMG 管理画面 → Configuration → LDAP → Sync）し、フィルターを再読み込みしてください：`systemctl reload pmg-smtp-filter`。PMG は受信した時点で、フィルターの前回起動時に読み込んだプロファイルを使ってメールをアカウントに割り当てます。それ以前に受信したメールは元のアドレスのままです。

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
| `rate_ticket` / `rate_sso` | `30` / `10` | アカウントごとの 1 分あたりのリクエスト上限 |
| `rate_rotate` | `5` | クライアントごとの 1 日あたりの鍵ローテーション上限 |
| `rotate_overlap` | `7` | ローテーション後に古い鍵が有効な日数 |
| `max_cert_days` | `400` | ローテーション時に受け付けるクライアント証明書の最長有効期間 |
| `allowed_domains` | 空 | 対象ドメインを限定。空の場合は PMG のすべてのリレードメイン |
| `user_lookup` | `auto` | `auto`：PMG の LDAP プロファイルがアドレスを知っていればそのアカウントのプライマリアドレス、なければアドレス自体。`ldap`：LDAP プロファイルのみ |
| `ldap_profiles` | 空 | 使用する LDAP プロファイルとその順序。空の場合は有効なすべてのプロファイルを名前順 |

### Zimbra：`/opt/zimbra/conf/jt-zbr-pmg/config.properties`

| キー | 例 | 説明 |
|---|---|---|
| `pmg.api.url` | `https://pmg.example.com:8008/api/v1` | 統合 API |
| `pmg.rest.url` | `https://pmg.example.com:8006/api2/json` | PMG REST API |
| `sso.baseUrl` | `https://pmg.example.com:8007/sso` | ブラウザ SSO エンドポイント |
| `pmg.timeoutMs` | `10000` | リクエストのタイムアウト（ミリ秒） |
| `client.keystore` / `client.passwordFile` | `/opt/zimbra/conf/jt-zbr-pmg/client.p12` / `.pass` | クライアント鍵 |
| `client.name` | `mail.example.com` | 新しく生成するクライアント証明書の名前 |
| `client.validityDays` / `client.rotateDaysBefore` | `365` / `30` | クライアント証明書の有効期間と、期限の何日前にローテーションするか |
| `zimlet.name` | `jt_zbr_pmg` | この zimlet が有効なアカウントだけが統合機能を利用可能 |

### コマンドライン

インストーラーが設定する項目は、root でコマンドラインから確認・変更できます。

**PMG ホスト**：プログラム `jt-zbr-pmg`（`/usr/local/sbin`）

| コマンド | 内容 |
|---|---|
| `jt-zbr-pmg check` | インストールを確認します：ソケット、許可リスト、登録済み Zimbra サーバーと鍵の有効期限、リレードメイン、LDAP プロファイル、判定バーに必要なヘッダールール、TLS 証明書、SPF。修正が必要な問題があると終了コード 1 |
| `jt-zbr-pmg list` | 登録済み Zimbra サーバー：名前、鍵のフィンガープリント（SHA-256）、有効期限、古い鍵が無効になる日時 |
| `jt-zbr-pmg token [--ttl=秒数]` | 別の Zimbra サーバー用の一度きりの登録トークンを表示します（既定 1 時間）。インストーラーの `--token` と組み合わせて使います |
| `jt-zbr-pmg revoke <フィンガープリント\|名前>` | Zimbra サーバーの鍵を削除します。そのサーバーは PMG を呼び出せなくなります |
| `jt-zbr-pmg add-header` | `X-SPAM-LEVEL` を設定している PMG の受信ルールに `X-PMG-Spam-Info` を追加します（そのルールがなければ作成）。追加だけで、削除はしません。Zimbra の迷惑メール対策が `X-Spam-*` ヘッダーを削除する場合に必要です |
| `jt-zbr-pmg version` | プログラムのバージョン |

設定を変えるコマンドはすべて syslog（タグ `jt-zbr-pmg`）に記録されます。

`/etc/jt-zbr-pmg/jt-zbr-pmg.conf` は接続ごとに読み込まれます（systemd が接続ごとに短命なプロセスを起動）。変更は次のリクエストから有効で、再起動は不要です。変更後は `jt-zbr-pmg check` を実行してください。2 つのポートは systemd のソケットユニットにも設定されていて、プログラムは `api_port` で API と SSO の接続を区別します。`sso_port` や `api_port` を変えるときは、設定ファイルとソケットを一緒に変更します：
```
systemctl edit jt-zbr-pmg.socket        # [Socket]  ListenStream=  ListenStream=9007  ListenStream=9008
systemctl restart jt-zbr-pmg.socket
```
その後、各 Zimbra サーバーの `sso.baseUrl` と `pmg.api.url` も変更します。

**Zimbra サーバー**

- `/opt/zimbra/conf/jt-zbr-pmg/config.properties` は zimbra ユーザーのファイルです。zimbra として編集してください（例：`su - zimbra -c 'vi /opt/zimbra/conf/jt-zbr-pmg/config.properties'`）。ファイルが変わると extension が自動で読み直すため、mailboxd の再起動は不要です。
- プラグインを使えるユーザーは COS ごとに設定します。インストーラーを `--cos <名前>`（複数指定可）または `--all-cos` 付きで再実行すると、指定した COS が以前の選択と置き換わります。`zmprov` でも設定できます：
  ```
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets +jt_zbr_pmg"           # Classic Web クライアント
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets +jt_zbr_pmg_modern"    # Modern Web クライアント（Network Edition）
  su - zimbra -c "zmprov mc sales -zimbraZimletAvailableZimlets +jt_zbr_pmg"           # COS から外す
  su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_pmg" # 1 アカウント
  ```
  ユーザーが Web クライアントを再読み込みすると反映されます。

## セキュリティ

- **ファイアウォール**：PMG の 8007・8008 番ポートは Zimbra サーバーとユーザーのネットワーク専用です。インターネットからの接続はファイアウォールで遮断してください。プログラム自身も許可リストを確認しますが、ファイアウォールのほうが早い段階で不要な接続を止められます。
- Zimbra と PMG の間で **SSH は使わず、パスワードも保存しません**。2 台のサーバーは相互 TLS の HTTPS で通信します。
- PMG はクライアント鍵を **フィンガープリントで固定** し、送信元アドレスも制限します。認証局（CA）を使わないため、悪用されうる CA の鍵も存在しません。
- **鍵の自動ローテーション**：クライアント証明書の期限の 30 日前に、extension が Zimbra サーバー上で新しい鍵を生成し、現在の鍵で PMG に登録します。PMG は古い鍵をさらに 7 日間受け付けます。`jt-zbr-pmg revoke <名前>` でいつでもサーバーを失効できます。
- **最小権限**：発行できるのは隔離エリアユーザーのチケットだけで、対象は PMG のリレードメインのアドレスで、かつ登録済み Zimbra サーバーにサインイン中のアカウントに限られます。PMG のチケット署名鍵が PMG の外に出ることはありません。
- **ブラウザ**：受け取るのは 30 秒間有効な一度きりのコードだけです。extension の呼び出しには有効な Zimbra セッションと CSRF トークンが必要で、管理者による代理ログイン（「メールを表示」）のセッションは拒否されます。
- **PMG 上のサンドボックス**：接続ごとに短命なプロセスで動作し、Linux ケーパビリティを持たず、自身の状態ディレクトリ以外のファイルシステムは読み取り専用で、システムコールも制限されます。
- **監査ログ**：PMG はすべてのリクエスト、拒否、登録、鍵ローテーションを syslog（タグ `jt-zbr-pmg`）に記録します。Zimbra は `mailbox.log`（接頭辞 `jt-zbr-pmg:`）に記録します。
- **インストーラー**：パッケージの SHA-256 を検証し、zimbra 所有のディレクトリには zimbra としてだけ書き込み、シンボリックリンクを拒否します。拡張機能のディレクトリは root 所有で、LDAP から得た COS 名と設定ファイルの値は確認してから使います。
- **リリースごとの確認**：テスト環境 (Zimbra、PMG、Samba AD) での認証の組み合わせテスト (Zimbra 内部、外部 LDAP、AD、PMG の LDAP プロファイルのすべての組み合わせ)、悪意のあるメールヘッダーでの XSS テスト、ソースコードのスキャン (Semgrep、SpotBugs と FindSecBugs、ShellCheck、Zimbra のサーバー側コンパイラーに必要な ES3 構文チェック)、正規表現の負荷テスト、GitHub での変更ごとの CodeQL、毎回のリリースの独立したセキュリティレビュー。公開前に本番サーバーにインストールして確認します。

## 制限事項

- Modern Web クライアントは Zimbra Network Edition の機能です。Open Source Edition では Classic Web クライアントだけを使います。
- Modern Web クライアントには Zimlet パネルがないため、「Proxmox MG」へのドラッグは Classic Web クライアントだけの機能です。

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
