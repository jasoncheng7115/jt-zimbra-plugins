# jt-zbr-pmg v1.1.10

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
  - Zimbra からログアウトすると PMG からもログアウトします（ブラウザのタブを閉じたり再読み込みしたりした場合も同様です）。
- **閲覧ウィンドウの判定バー**：PMG を経由したメールについて、迷惑メールの判定（「疑わしい」以上はスコアも表示。正常、疑わしい、迷惑メールの境目は PMG で有効なルールに従います）、SPF の結果、送信サーバー（名前だけを表示し、クリックすると配送経路の全体を表示：経由ごとの送信ホスト、逆引き名、IP、受信ホスト、プロトコル、時刻、遅延）、PMG が付けた件名タグを表示し、該当したすべてのルールを展開して確認できます。新しいウィンドウで開いたメールにも表示します。
  判定バーは、実際に PMG を経由したメール（Zimbra の外で最初にメールを渡したサーバーが PMG であること）で、PMG の各ヘッダーがメール内に 1 つだけある場合にのみ表示します。送信者がメールに書き込んだヘッダーでは判定バーは表示されません。
- **送信者の信頼/ブロック**：送信者またはドメイン全体を、ユーザー自身の PMG 許可リスト/ブロックリストに追加できます。判定バーのボタン、メール一覧の右クリックメニュー（**Proxmox MG**）、または Zimlet パネルの「Proxmox MG」へのドラッグで操作します。
  - どの操作も先に確認します。「キャンセル」にフォーカスがあるため、誤操作しても変更されません。
  - 判定バーには送信者やドメインがすでに信頼/ブロック済みかを表示し、ボタンは「**信頼を解除**」「**ブロックを解除**」に変わります。アドレスが一方のリストからもう一方へ移る場合は、確認画面で説明します。
- **Classic と Modern Web クライアント**：インストーラーは 1 つです。Modern Web クライアントでは「Proxmox MG」タブが「メール」の隣にあり、判定バーはメール本文の上、メールの「その他」メニューに **Proxmox MG** があります。Modern の部分は Modern Web クライアントがあるサーバー（Network Edition）にだけインストールされ、Open Source Edition には Classic の部分だけが入ります。
- **管理コンソールのページ**（ホーム > 設定 > jt-zbr-pmg、グローバル管理者）：問題ごとに対処方法を示す状態チェックリスト、
  保存前に接続をテストする Zimbra 側の設定、最近のアクティビティ（誰が隔離領域を開き、誰がどの送信者を信頼または
  ブロックしたか）、異常な利用。PMG 自身のセキュリティ設定は読み取り専用で表示します。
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
              └─ PMG REST API :8006（ユーザー本人のチケットを使用）→ 隔離件数、許可リスト/ブロックリスト
iframe ─▶ PMG :8007 /sso?c=<ワンタイムコード> → PMG がログイン Cookie を設定 → ログイン済みの隔離エリア画面
```

この統合が PMG 上でユーザー本人より多くの権限を持つことはありません。発行できるのは隔離エリアユーザー（`quser`）のチケットだけで、リストや隔離エリアの操作はすべて、ユーザー本人のチケットで PMG REST API を通して行います。
各 Zimbra サーバーは自身のメールドメインに結び付けられます。PMG は、そのサーバーが登録したドメインのアドレスに対してだけサインインを行います（[Zimbra サーバーごとのドメイン](#zimbra-サーバーごとのドメイン) を参照）。

## 動作要件

| コンポーネント | バージョン |
|---|---|
| Zimbra Collaboration | 10.1（Classic Web クライアント。Network Edition では Modern Web クライアントも）。Open Source Edition（OSE）10.1.21 と Network Edition（NE）10.1.21・10.1.22・10.1.23（Modern UI 5.0.0）で動作確認済み。 |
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

#### Zimbra 10.1.23 の Modern Web クライアント：Content Security Policy

Zimbra 10.1.23 は Modern Web クライアントに Content Security Policy を付けて送ります（グローバル設定 `zimbraReverseProxyModernCSP` = `enforce`、ポリシー本体は `zimbraReverseProxyModernCSPPolicy`）。既定の `frame-src 'self'` は **Proxmox MG** タブ内の PMG 隔離エリア画面をブロックします。タブ自体と閲覧ウィンドウの判定バーは引き続き動作します。Classic Web クライアントには影響ありません。1.1.4 以降、タブはこの状態を検出し、代わりに「新しいタブで隔離を開く」ボタンを表示します（Modern Web クライアントの外にある `/service/extension/jt-zbr-pmg/tab` で PMG にサインインします）。以下の設定を行うと、隔離エリアは再びタブ内に直接表示されます。

タブが使う PMG のアドレスを**両方とも** `frame-src` に追加します：ポート 8007 のワンタイムのサインインリダイレクト（`sso.baseUrl`）と、ポート 8006 の隔離エリア画面（PMG の `redirect_url`）です。さらにポート 8007 のアドレスを `connect-src` にも追加します。これにより、Zimbra を離れるとそのブラウザの PMG からもサインアウトします。ポリシーのほかの部分は変更しません。zimbra ユーザー（`su - zimbra`）で実行します：

```
zmprov gcf zimbraReverseProxyModernCSPPolicy               # 現在のポリシーを確認
zmprov mcf zimbraReverseProxyModernCSPPolicy "<ポリシー>"  # 編集したポリシー全体を設定
zmproxyctl restart                                         # すべてのプロキシサーバーで実行
```

ポリシーで変えるのは次の 2 か所だけです。ほかの部分はそのまま写します：

- `frame-src 'self'` → `frame-src 'self' https://pmg.example.com:8007 https://pmg.example.com:8006`
- `connect-src 'self'` → `connect-src 'self' https://pmg.example.com:8007`

ポリシーはドメインごとにも設定できます（確認：`zmprov gd example.com zimbraReverseProxyModernCSPPolicy`、設定：`zmprov md example.com zimbraReverseProxyModernCSPPolicy "<ポリシー>"`）。独自のポリシーを持つドメインにも同じ変更が必要です。その後、ユーザーに Web クライアントを再読み込みしてもらいます。1.1.10 以降は、アドレスがない場合に管理コンソールのこのプラグインの状態ページが警告します。

## インストール

各ホストで 2 行だけです：インストーラーをダウンロードして実行します。インストーラーは PMG と Zimbra のどちらで動いているかを自動判別し、同じバージョンのビルド済みパッケージをダウンロードして、インストール前に SHA-256 を検証します。
**root** で実行してください。例：Zimbra `mail.example.com`（192.0.2.10）、PMG `pmg.example.com`。

**1. PMG ホストで**
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v1.1.10/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --zimbra 192.0.2.10
```
PMG 側コンポーネントをインストールし、`jt-zbr-pmg check`（[PMG の前提条件](#pmg-の前提条件)を参照）を実行して、手順 2 で実行するコマンド（1 時間有効なワンタイムトークン付き）を表示します。

**2. Zimbra サーバーで**：手順 1 で表示されたコマンドを貼り付けます。例：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v1.1.10/jt-zbr-pmg-install.sh
printf '%s\n' <token> | bash jt-zbr-pmg-install.sh --pmg pmg.example.com --token - --pmg-fp <フィンガープリント> --all-cos
```
まずフィンガープリント（`--pmg-fp`）で PMG の証明書を確認し、このサーバーの鍵を作成し（秘密鍵はサーバーの外に出ません）、トークンでこのサーバーのメールドメインとともに PMG に登録し、extension と zimlet をインストールして、すべての COS（または `--cos <名前>` のみ）で zimlet を有効にします。mailboxd を再起動する前に確認します（Webmail、IMAP、ActiveSync が 1〜2 分停止します）。

**3. ユーザー**は Web クライアントを **F5/Ctrl+R/Cmd+R** で再読み込み（またはログアウトして再ログイン）すると「**Proxmox MG**」タブが表示されます。強制再読み込み（Ctrl+Shift+R）では古いページのままになることがあります。タブが表示されないアカウントがある場合は、[ユーザーにプラグインが表示されない](#ユーザーにプラグインが表示されない)を参照してください。

オプション：`--clients <CIDR,...>`（PMG：ブラウザのサインインを許可するネットワーク。既定はプライベートアドレス）、`--url <隔離エリアの URL>`（PMG）、`--pmg-fp <sha256>`（Zimbra：PMG 証明書のフィンガープリント）、`--cos <名前>`（複数指定可）、`--yes`（確認せずに再起動）、`--no-restart`、`--package <ファイル>`（ダウンロード済みのパッケージを使用。インターネットに接続できない場合など）、`--no-modern`（Zimbra：Classic Web クライアントのみ）、`--domains <ドメイン,...>`（Zimbra：PMG に登録するドメイン。下記参照）。
ワンタイムトークンは標準入力からのみ読み込みます（表示されたコマンドと同じ `--token -`）。そのため、プロセス一覧やシェルの履歴には残りません。

**複数の Zimbra サーバー**：PMG で `--zimbra 192.0.2.10,192.0.2.11` とすると、サーバーごとに専用のワンタイムトークン付きコマンドを表示します。後から追加するサーバーは、`--zimbra <アドレス>` で PMG 側のインストーラーを再実行します（アドレスを追加し、新しいコマンドを表示します）。

### Zimbra サーバーごとのドメイン

PMG がユーザーをサインインさせるのは、アドレスと、PMG の LDAP プロファイルでそれが属する隔離エリアのアドレスの両方が PMG のリレードメインに属し、**かつ**要求した Zimbra サーバーのドメインリストに含まれる場合だけです。このリストはインストーラーが送ります：Zimbra サーバーのすべてのドメイン（`zmprov gad`、エイリアスドメインを含む）、または `--domains a.example,b.example` で指定したドメインです。その後インストーラーを実行するたびに（アップグレード、再実行）、現在のリストを送り直します。

PMG はこのリストをそのまま信用しません。サーバーの鍵だけでドメインを追加できるのは、PMG 自身がそのドメインのメールをそのサーバーのアドレスへ配送する場合（PMG 管理画面 → Mail Proxy → Transports、または既定のリレー）で、**かつ**登録済みの別のサーバーがそのドメインを持っていない場合だけです。複数のサーバーが同じアドレスを使う場合、配送経路だけではドメインがどのサーバーのものか分からないためです。それ以外のドメインには PMG 管理者のワンタイムトークンか管理コマンドが必要で、登録時のトークンはそのとき送ったドメインに有効です。トークンを使うと、PMG がそのサーバーへ配送するドメインは、すでに持っているサーバーと共有されます。PMG がそのサーバーへ配送しないドメインは、ほかのサーバーのリストから削除されます。すでに共有されているドメインは共有のままです。リストのないサーバーにはドメインがありません（例外：1.0 より前に登録したサーバー、[アップグレード](#アップグレード)を参照）。

- **後から Zimbra にドメインを追加した場合**：その Zimbra サーバーで root として実行します（ダウンロードも再起動も不要）：
  ```
  bash jt-zbr-pmg-install.sh --sync-domains
  ```
  それまでの間、そのドメインのユーザーには Proxmox MG タブに「この Zimbra サーバーでは、あなたのメールドメインが Proxmox Mail Gateway に登録されていません」と表示され、`mailbox.log` には実行すべきコマンドが記録されます。
- **別のサーバーが持つドメイン、または PMG がそのサーバーへ配送しないドメイン**（例：複数のメールボックスサーバーが 1 台の Zimbra MTA を共有している場合や、Transport のホスト名が別のアドレスに解決される場合）は、管理者の同意がある場合だけ追加されます：PMG で `jt-zbr-pmg token` を実行し、Zimbra で `printf '%s\n' <token> | bash jt-zbr-pmg-install.sh --sync-domains --token -` を実行します。PMG が受け付けなかったドメインはインストーラーが表示します。ドメインを共有するメールボックスサーバーには、PMG で `jt-zbr-pmg domains <サーバー> add <ドメイン>` を実行します（管理コマンドはほかのサーバーからドメインを削除しません）。
- PMG では `jt-zbr-pmg domains` ですべてのリストを表示し、`jt-zbr-pmg domains <サーバー> set|add|remove <ドメイン,...>` で変更します。`/etc/jt-zbr-pmg/jt-zbr-pmg.conf` で `domain_sync = token` にすると、リストの変更にはすべてトークンが必要になります。
- このリストが制限するのはサインイン（隔離エリアのチケット）だけです。どの Zimbra サーバーが接続できるかは、引き続き `api_allow` と登録済みの鍵で決まります。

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

### ユーザーにプラグインが表示されない

アカウントは自身の zimlet リストを持てます（アカウント自体に設定した `zimbraZimletAvailableZimlets`。管理コンソールで設定した場合など）。その場合 Zimbra は COS のリストではなくこのリストを使うため、COS で zimlet を有効にしても（`--cos`、`--all-cos`）このアカウントには反映されません。zimlet 名：`jt_zbr_pmg`（Classic Web クライアント）と `jt_zbr_pmg_modern`（Modern Web クライアント、Network Edition）。

**1. 自身のリストを持つアカウントを探し**、そのうち 1 つのアカウントのリストを確認します：

```
su - zimbra -c "zmprov sa '(zimbraZimletAvailableZimlets=*)'"                    # 自身のリストを持つアカウント
su - zimbra -c "zmprov ga user@example.com zimbraZimletAvailableZimlets"         # 1 つのアカウントのリスト
```

`zmprov ga` は COS から継承した値も表示します。自身のリストを持つアカウントは `zmprov sa` の検索結果で判断してください。アカウントのリストに `-jt_zbr_pmg` がある場合は、そのアカウントでzimletが意図的に無効にされています。そのまま追加しないでください。それでも使えるようにする場合は、先にこの値を削除してください（`-zimbraZimletAvailableZimlets -jt_zbr_pmg`。`-jt_zbr_pmg_modern` も同様）。

**2. 1 つのアカウントに zimlet を追加する**：上の `zmprov sa` の検索結果に出たアカウントだけに使ってください。自身のリストを持たないアカウントに実行すると、リストがこれらの値だけになり、COS のほかの zimlet が使えなくなります。アカウントのほかの zimlet はそのままです：

```
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_pmg"
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_pmg_modern"
```

**代わりにアカウントのリストをリセットする場合**（このプラグインには不要）：`su - zimbra -c "zmprov ma user@example.com zimbraZimletAvailableZimlets ''"` でアカウント自身のリストが削除され、アカウントは再び COS のリストに従います。このアカウント個別の zimlet 設定は、意図的に無効にした zimlet（`-名前`）も含めて**すべて**消え、アカウントは COS のすべての zimlet を使えるようになります。先に `zmprov ga` でリストを確認し、それが目的の場合だけ使ってください。

ユーザーが Web クライアントを再読み込みすると反映されます。

### Modern Web クライアント：Zimbra 10.1.23 で Modern zimlet がどれも動かない

Zimbra 10.1.23 では Modern Web クライアントが Modern UI 5.0.0 になります。Zimbra 自身の古い Modern zimlet の一部
（`zimbra-zimlet-nextcloud`、`zm-x-zimlet-undosend`、`zimbra-zimlet-webex`、`zimbra-zimlet-eml-export`、
`zimbra-zimlet-anyframe`）はこのバージョンで起動に失敗します。サーバーはすべての Modern zimlet を 1 つのバンドルとして
読み込むため、そのとき Modern zimlet は**どれも**起動しません（jt-zbr-pmg も、Zimbra 自身の 5.x 用 zimlet も）。
Classic Web クライアントには影響しません。

対処：Zimbra が Modern UI 5.x 用のビルドを出すまで、これらの zimlet を COS（と独自の zimlet リストを持つアカウント）から
外します。例：

```
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-nextcloud -zimbraZimletAvailableZimlets +zm-x-zimlet-undosend"
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-webex -zimbraZimletAvailableZimlets +zimbra-zimlet-eml-export"
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-anyframe"
su - zimbra -c "zmprov fc zimlet"
```

先に `zmprov gc default zimbraZimletAvailableZimlets` で一覧を確認し（値は `+` なしや `!` 付きのこともあります）、すべての COS で
行います。独自の zimlet リストを持つアカウント（上の `zmprov sa` の検索結果）も `zmprov ma` で同じように外します。例：
`su - zimbra -c "zmprov ma user@example.com -zimbraZimletAvailableZimlets +zimbra-zimlet-nextcloud"`。最後の変更の後に `zmprov fc zimlet` を実行し、ユーザーに Web クライアントを再読み込みしてもらいます。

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
- **同じアドレスが 2 つの LDAP プロファイルにある**（例：Zimbra と AD）。PMG を直接開くと、PMG はログインのたびにランダムにプロファイルを選ぶため、あるときは一方、あるときはもう一方のパスワードになります。`jt-zbr-pmg check` は [INFO] として表示します（アカウントが複数の Zimbra サーバーにある場合は正常な状態です）。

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
| すべて | Zimbra LDAP **と** AD でアドレスが重複 | 動作（jt-zbr-pmg は固定の順序） | あり | ⚠️ PMG はログインのたびにランダムなプロファイルでパスワードを確認。`jt-zbr-pmg check` が [INFO] として表示 |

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
Zimbra サーバーで実行するたびに、ドメインリストも PMG に送り直します。

**0.x から 1.0 へのアップグレード**
- 先に PMG をアップグレードします。インストーラーは 0.x の共有ソケットを、ポートごとのソケット（`jt-zbr-pmg-sso.socket` 8007、`jt-zbr-pmg-api.socket` 8008）に置き換えます。
- アップグレード後、PMG で `jt-zbr-pmg list` を実行し、「legacy」と表示されるサーバー（次の項目を参照）がないか確認して、それぞれにリストを設定してください：その Zimbra サーバーで `--sync-domains` を付けてインストーラーを実行するか、PMG で `jt-zbr-pmg domains <サーバー> set <ドメイン,...>` を実行します。
- 0.x で登録した Zimbra サーバーにはまだドメインリストがありません。以後のバージョンは、PMG 側のアップグレード時にそれらを一度だけ「legacy」としてマークします（`jt-zbr-pmg list`、`domains`、`check` に表示）。その後に登録したサーバーや、リストが失われたサーバーはマークされず、ドメインはありません。マークされたサーバーは、そのサーバーで 1.0 のインストーラーを実行するまでは、すべてのリレードメインで引き続き利用できます（PMG は syslog に警告を書き、`jt-zbr-pmg check` にも表示されます。`legacy_all_domains = no` で無効にできます）。1.0 のインストーラーはそのサーバーのドメインを送り、PMG はそのサーバーのアドレスへ配送するドメインを受け付けます。以後はリストが適用されます。Zimbra サーバーをアップグレードする前に、各ドメインがその Zimbra サーバーへ配送されることを PMG で確認してください（管理画面 → Mail Proxy → Transports）。別のアドレスへ配送されるドメインは、トークン付きで Zimbra のインストーラーを実行する（`printf '%s\n' <token> | bash jt-zbr-pmg-install.sh --token -`）か、後から `jt-zbr-pmg domains <サーバー> add <ドメイン>` で追加します。最後に `jt-zbr-pmg domains` で結果を確認します。
- 1.0 の extension には mailboxd の再起動が必要です（インストーラーが確認します）。再起動するまで判定バーは表示されません。zimlet が PMG のアドレスを extension から取得するためです。

## アンインストール

まず各 Zimbra サーバーで、最後に PMG ホストで実行します：
```
bash jt-zbr-pmg-install.sh --uninstall           # --purge を付けると設定と鍵も削除します
```
Zimbra では zimlet（すべての COS から）と extension を削除し、PMG 上のこのサーバーの鍵を登録解除して、mailboxd を再起動する前に確認します。PMG ではプログラムと systemd unit を削除します。

`--purge` を付けない場合、再インストールに備えて次のものが残ります：Zimbra の `/opt/zimbra/conf/jt-zbr-pmg`（設定と鍵）、PMG の `/etc/jt-zbr-pmg`（設定）、`/var/lib/jt-zbr-pmg`（先にアンインストールしなかった Zimbra サーバーの登録済みの鍵とドメインリスト）、PMG のルール内の `X-PMG-Spam-Info` ヘッダーアクション。PMG で `--purge` を付けると、ヘッダーアクション（とインストーラーが作成したルール「jt-zbr-pmg Spam Info」）を含め、これらも削除します。PMG のその他の設定は変更しません。

## 設定

### 管理コンソール

ホーム > 設定 > **jt-zbr-pmg**（グローバル管理者のみ。インストール後にコンソールを再読み込み）。4 つのタブ：

| タブ | 内容 |
|---|---|
| 状態 | このメールボックスサーバーから見た状態。各行に対処方法：PMG 連携 API（8008）と REST API（8006）への接続、サインイン用ポート、PMG 側のバージョン、クライアント証明書（残り日数、次の自動更新、PMG が受け付ける有効期間か）、PMG がこのサーバーのためにサインインさせるドメインとそこにない Zimbra ドメイン、判定バーに必要な PMG のヘッダールール、SPF、PMG の証明書、zimlet が有効なサービスクラス（COS）、設定の同期。下に PMG 自身の設定（読み取り専用） |
| 設定 | `config.properties` の Zimbra 側の設定（下の表）。厳密に確認し、保存前に PMG との接続をテスト |
| 最近のアクティビティ | このサーバーの直近 200 件：誰が隔離領域にサインインし、誰がどの送信者を信頼、ブロック、信頼解除、ブロック解除したか。メールの内容は記録しません。メモリーに保持 |
| 異常な利用 | 拒否されたリクエスト、レート制限への到達、PMG が拒否したサインイン、拒否されたコンソールの呼び出し（システムログにも記録） |

**設定の保存場所。** 各メールボックスサーバーの `config.properties` が、引き続き拡張機能が実際に読むファイルです。
コンソールは共通の値（PMG の URL、タイムアウト、クライアント証明書の有効期間と更新時期、`pmg.relays`、`zimbra.hosts`）を
jt-zbr-ai、jt-zbr-doc と同じく LDAP に保存し、jt-zbr-pmg のある各メールボックスサーバーが 1 分以内に自分のファイルへ
書き込みます（zimbra ユーザーとしてアトミックに、権限を保って）。システムログにも 1 行記録します。`zimbra.relays` と
`zimbra.amavisPorts` はメールがあるサーバーに届く経路を表すため、使っているコンソールのサーバーにだけ保存されます
（他のサーバーはそのサーバーの管理コンソールを開いてください）。ファイルを手で編集した値は、次にコンソールで保存する
まで残ります。クライアント鍵、そのパスワードファイル、`zimlet.name` はコンソールでは変更できません。

**PMG のセキュリティ設定は PMG に残ります。** 許可リスト、レート制限、ドメインリスト、LDAP プロファイル、鍵は PMG 上で
root として `jt-zbr-pmg` または `/etc/jt-zbr-pmg/jt-zbr-pmg.conf` でのみ変更できます。コンソールは読み取り専用の呼び出し
（`/api/v1/status`、相互 TLS、呼び出し元サーバー自身の鍵とドメインのみ、機密情報なし）でそれらを表示するため、Zimbra の
管理者が PMG のセキュリティを緩めることはできません。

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
| `rate_refused` | `120` | アドレスまたはそのドメインを理由に拒否されたリクエストのうち、1 件ずつ記録する数の、Zimbra サーバーごとの 1 分あたりの上限。超えた場合は 1 行だけ記録します。アカウントの回数には数えません |
| `rate_rotate` | `5` | クライアントごとの 1 日あたりの鍵ローテーション上限 |
| `rotate_overlap` | `7` | ローテーション後に古い鍵が有効な日数 |
| `max_cert_days` | `400` | ローテーション時に受け付けるクライアント証明書の最長有効期間 |
| `allowed_domains` | 空 | 対象ドメインを限定。空の場合は PMG のすべてのリレードメイン |
| `user_lookup` | `auto` | `auto`：PMG の LDAP プロファイルがアドレスを知っていればそのアカウントのプライマリアドレス、なければアドレス自体。`ldap`：LDAP プロファイルのみ |
| `ldap_profiles` | 空 | 使用する LDAP プロファイルとその順序。空の場合は有効なすべてのプロファイルを名前順 |
| `domain_sync` | `auto` | `auto`：PMG がそのドメインをサーバーのアドレスへ配送し、別のサーバーがそのドメインを持っていない場合、Zimbra サーバーは鍵だけでそのドメインを追加できます。それ以外のドメインにはワンタイムトークンが必要。`token`：リストの変更にはすべてワンタイムトークンか管理コマンドが必要 |
| `legacy_all_domains` | `yes` | 「legacy」とマークされたサーバー（1.0 より前に登録、ドメインリストなし）：`yes` 最初のリストまではすべてのリレードメイン、`no` ドメインなし。リストのないその他のサーバーにはドメインがありません |

`sso_allow` や `api_allow` を変更したら `jt-zbr-pmg apply-allow` を実行してください。許可リストを 2 つの systemd ソケットにも書き込みます（`IPAddressDeny=any` と `IPAddressAllow=`）。LXC コンテナー内では systemd がこれを適用できないため、プログラム自身の確認とファイアウォールがその役割を担います。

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
| `pmg.relays` | 空 | PMG が Zimbra へメールを送るときのアドレス（判定バーの確認用）。空の場合は `pmg.api.url` のホスト。PMG クラスターや、PMG が別のアドレスから送る場合に設定します |
| `zimbra.hosts` | 空 | `Received` ヘッダーを書くほかの Zimbra サーバーのホスト名（判定バーの確認用）。このサーバーとすべての Zimbra MTA サーバーは自動的に含まれます |
| `zimbra.relays` | 空 | PMG からのメールをこのサーバーへ渡す、信頼する上流の Zimbra MTA のホスト名（別の Zimbra サーバー経由でメールを受け取るサーバーの場合）。`Received` ヘッダーでの表記と同じ |
| `zimbra.amavisPorts` | `10026,10032` | `Received` ヘッダー内の Zimbra の amavis ポート。最初のポートが外部からのメールを受け取るポート |

### コマンドライン

インストーラーが設定する項目は、root でコマンドラインから確認・変更できます。

**PMG ホスト**：プログラム `jt-zbr-pmg`（`/usr/local/sbin`）

| コマンド | 内容 |
|---|---|
| `jt-zbr-pmg check` | インストールを確認します：ソケット、許可リスト、登録済み Zimbra サーバーと鍵の有効期限およびドメインリスト、リレードメイン、LDAP プロファイル、判定バーに必要なヘッダールール、TLS 証明書、SPF。修正が必要な問題があると終了コード 1 |
| `jt-zbr-pmg list` | 登録済み Zimbra サーバー：名前、鍵のフィンガープリント（SHA-256）、有効期限、古い鍵が無効になる日時、ドメイン数 |
| `jt-zbr-pmg token [--ttl=秒数]` | 一度きりのトークンを表示します（既定 1 時間）。別の Zimbra サーバーの登録や、別のサーバーがすでに持つドメインの追加に使います。インストーラーの `--token -` と組み合わせて使います |
| `jt-zbr-pmg domains [<サーバー> [set\|add\|remove <ドメイン,...>]]` | 登録済み Zimbra サーバーのドメインリストを表示、または変更します |
| `jt-zbr-pmg revoke <フィンガープリント\|名前>` | Zimbra サーバーの鍵を削除します（鍵が残っていなければドメインリストも削除）。そのサーバーは PMG を呼び出せなくなります。未使用のワンタイムコードは無効になります。PMG が発行済みのチケットは、期限（2 時間）まで有効です |
| `jt-zbr-pmg apply-allow` | `sso_allow`、`api_allow` を systemd ソケットのアドレスフィルターとして書き込みます |
| `jt-zbr-pmg add-header` | `X-SPAM-LEVEL` を設定している PMG の受信ルールに `X-PMG-Spam-Info` を追加します（そのルールがなければ作成）。追加だけで、削除はしません。Zimbra の迷惑メール対策が `X-Spam-*` ヘッダーを削除する場合に必要です |
| `jt-zbr-pmg remove-header` | `add-header` が作成したものを削除します（インストーラーの `--uninstall --purge` が実行します） |
| `jt-zbr-pmg version` | プログラムのバージョン |

設定を変えるコマンドはすべて syslog（タグ `jt-zbr-pmg`）に記録されます。

`/etc/jt-zbr-pmg/jt-zbr-pmg.conf` は接続ごとに読み込まれます（systemd が接続ごとに短命なプロセスを起動）。変更は次のリクエストから有効で、再起動は不要です（許可リストを変更した場合は `jt-zbr-pmg apply-allow` も実行します）。変更後は `jt-zbr-pmg check` を実行してください。2 つのポートは systemd のソケットユニットにも設定されていて、プログラムは `api_port` で API と SSO の接続を区別します。`sso_port` や `api_port` を変えるときは、設定ファイルとソケットを一緒に変更します：
```
systemctl edit jt-zbr-pmg-sso.socket    # [Socket]  ListenStream=  ListenStream=9007
systemctl edit jt-zbr-pmg-api.socket    # [Socket]  ListenStream=  ListenStream=9008
systemctl restart jt-zbr-pmg-sso.socket jt-zbr-pmg-api.socket
```
その後、各 Zimbra サーバーの `sso.baseUrl` と `pmg.api.url` も変更します。

**Zimbra サーバー**

- `/opt/zimbra/conf/jt-zbr-pmg/config.properties` は zimbra ユーザーのファイルです。zimbra として編集してください（例：`su - zimbra -c 'vi /opt/zimbra/conf/jt-zbr-pmg/config.properties'`）。ファイルが変わると extension が自動で読み直すため、mailboxd の再起動は不要です。
- プラグインを使えるユーザーは COS ごとに設定します。インストーラーを `--cos <名前>`（複数指定可）または `--all-cos` 付きで再実行すると、指定した COS が以前の選択と置き換わります。`zmprov` でも設定できます：
  ```
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets +jt_zbr_pmg"           # Classic Web クライアント
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets +jt_zbr_pmg_modern"    # Modern Web クライアント（Network Edition）
  su - zimbra -c "zmprov mc sales -zimbraZimletAvailableZimlets +jt_zbr_pmg"           # COS から外す：両方の zimlet
  su - zimbra -c "zmprov mc sales -zimbraZimletAvailableZimlets +jt_zbr_pmg_modern"    #   を外す（! 形式も同様）
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets -jt_zbr_pmg"           # またはブロック：「-jt_zbr_pmg」で両方を取り消し
  ```
  プラグインの利用を取り消すには、**両方の** zimlet を外すか、`-jt_zbr_pmg` を設定します。拡張機能は、Classic zimlet が有効
  （`+` または `!`）な場合、または Modern zimlet が有効で Classic zimlet が `-` に設定されていない場合に、ユーザーを PMG に
  サインインさせます。アカウント自身のリストにも同じ規則が適用されます。ユーザーが Web クライアントを再読み込みすると反映されます。自身の zimlet リストを持つアカウントは COS のリストを使いません。[ユーザーにプラグインが表示されない](#ユーザーにプラグインが表示されない)を参照してください。

## セキュリティ

- **ファイアウォール**：PMG の 8007・8008 番ポートは Zimbra サーバーとユーザーのネットワーク専用です。インターネットからの接続はファイアウォールで遮断してください。プログラム自身も許可リストを確認しますが、ファイアウォールのほうが早い段階で不要な接続を止められます。
- Zimbra と PMG の間で **SSH は使わず、パスワードも保存しません**。2 台のサーバーは相互 TLS の HTTPS で通信します。
- PMG はクライアント鍵を **フィンガープリントで固定** し、送信元アドレスも制限します。認証局（CA）を使わないため、悪用されうる CA の鍵も存在しません。
- **鍵の自動ローテーション**：クライアント証明書の期限の 30 日前に、extension が Zimbra サーバー上で新しい鍵を生成し、現在の鍵で PMG に登録します。PMG は古い鍵をさらに 7 日間受け付けます。`jt-zbr-pmg revoke <名前>` でいつでもサーバーを失効できます。同時に実行中のローテーションによって復活することはありません。
- **失効ではできないこと**：PMG の隔離エリアのチケットは保存されるのではなく署名されるため、PMG は個々のチケットを取り消せません。サーバーを失効した後、またはドメインを外した後は、新しいチケットは発行されず、未使用のワンタイムコードも拒否されます。ただし、発行済みのチケット（サインイン済みのブラウザーのログイン cookie を含む）は、発行から 2 時間後の期限まで有効です。Zimbra 側は、設定または鍵が変わったとき、および PMG がサーバーは未登録、またはドメインは受け付けないと応答したときに、保持しているチケットを破棄します。
- **最小権限**：発行できるのは隔離エリアユーザーのチケットだけで、対象は PMG のリレードメインに属し、かつ要求した Zimbra サーバーのドメインリストに含まれるアドレスで、そのサーバーにサインイン中のアカウントに限られます。PMG 管理者のワンタイムトークンがなければ、Zimbra サーバーは別の登録済みサーバーが持つドメインを追加できません。PMG のチケット署名鍵が PMG の外に出ることはありません。
- **ブラウザ**：受け取るのは 30 秒間有効な一度きりのコードだけです。extension の呼び出しには有効な Zimbra セッションと CSRF トークンが必要で、管理者による代理ログイン（「メールを表示」）のセッションは拒否されます。PMG に届く呼び出しはアカウントごとに回数を制限し（サインインは 1 分あたり 10 回、その他は 60 回、zimlet がページの読み込みごとに一度読むページ情報は 30 回）、4 KB を超えるリクエスト本文は拒否します。
- **ログアウト**：Zimbra からログアウトすると、ブラウザ内の PMG のログイン Cookie を消去します（8007 番ポートの `POST /logout`。通常のリンクではログアウトさせられません）。
- **埋め込みの PMG 画面**：フレーム内では PMG 自身のスクリプト、フォーム、ポップアップ、ダウンロードを実行できますが、Zimbra の画面を遷移させることはできません。
- **判定バー**：PMG を経由したメールにのみ表示します。最新の `Received` ヘッダーが Zimbra 自身の書く形式に一致する必要があります：LMTP 配送、続いて Zimbra MTA 自身の経由（127.0.0.1 からの Postfix、`zimbra.amavisPorts` のポートの amavis、各ポート 1 回）、そして受信用 amavis の経由の直下に、PMG のアドレスから Zimbra MTA への経由、または信頼する上流の Zimbra MTA（`zimbra.relays`）からの経由があり、後者の場合は上流サーバー自身の経由を同じ規則で確認します。`X-PMG-Spam-Info` は 1 つだけである必要があります（このヘッダーがある場合 `X-SPAM-LEVEL` は使いません）。ヘッダーの値はテキストとして表示し、解析の前に一定の長さに切り詰めます。ヘッダーから区別できない場合：メールボックスの所有者、または所有者の共有フォルダーに書き込み権限を持つ人が直接追加したメール（IMAP アップロード、インポート）にこれらのヘッダーがコピーされている場合、およびローカルから送ったメールが受信用 amavis ポートを通らないサーバーで、ローカル送信の経由の下に偽の受信経由がある場合。
- **PMG 上のサンドボックス**：接続ごとに短命なプロセスで動作し、Linux ケーパビリティを持たず、自身の状態ディレクトリ以外のファイルシステムは読み取り専用で、システムコールも制限されます。ポートごとに専用のソケットと接続数の上限があり、すべての接続を合わせた CPU、メモリー、タスク数にも上限があります。LXC コンテナー以外では、許可リストを systemd のアドレスフィルターとしても設定します。
- **監査ログ**：PMG はすべてのリクエスト、拒否、登録、鍵ローテーションを syslog（タグ `jt-zbr-pmg`）に記録します（拒否が 1 分あたり `rate_refused` を超えると、超えた分は要約だけを記録します）。Zimbra は `mailbox.log`（接頭辞 `jt-zbr-pmg:`）に記録し、設定の変更（管理者、変更前後の値）と異常な利用はシステムログ（タグ `jt-zbr-pmg`）にも記録します。
- **管理コンソールのページ**：管理ポートのみ、グローバル管理者のみ（委任管理者と代理ログインのセッションは拒否）、CSRF トークンとマーカーヘッダーが必要で、サーバーがすべての値を再確認します。データはテキストとしてのみ表示します。PMG の設定は変更できません。
- **署名付きのコンソール設定**：共有設定は LDAP に管理 zimlet の設定として保存され、Zimbra の ConfigureZimletRequest はすべての委任管理者にコンソールのページを通さずにこの設定の置き換えを許します。そのためコンソールは保存時に署名し（HMAC-SHA256、鍵は `zimbraAuthTokenKey` から導出。Zimbra は委任管理者にこの値を空で返します）、メールボックスサーバーは署名が正しく、適用済みのリビジョンより古くない設定だけを適用します。それ以外の場合は自分の `config.properties` をそのままにし、異常な利用として記録します（`settings_rejected`、高）。保存されたテキストは、解析する前に大きさと入れ子の深さを制限します。接続テストはすべてシステムログに記録します（`connection_test`）。
- **インストーラー**：パッケージの SHA-256 を検証し、zimbra 所有のディレクトリには zimbra としてだけ書き込み、シンボリックリンクを拒否します。拡張機能のディレクトリは root 所有で、LDAP から得た COS 名とドメイン、ホスト名、設定ファイルの値は確認してから使います。サーバーの鍵で PMG を呼び出すときは、鍵とパスワードを zimbra として root 専用の一時ディレクトリに読み込み（パスワードの形式を先に確認）、curl は root で実行するため、秘密情報が zimbra のプロセスに渡ることはありません。サーバーの応答は制御文字を取り除いてから表示します。ワンタイムトークンは標準入力からのみ読み込みます。
- **リリースごとの確認**：テスト環境 (Zimbra、PMG、Samba AD) での認証の組み合わせテスト (Zimbra 内部、外部 LDAP、AD、PMG の LDAP プロファイルのすべての組み合わせ)、悪意のあるメールヘッダーでの XSS テスト、ソースコードのスキャン (Semgrep、SpotBugs と FindSecBugs、ShellCheck、Zimbra のサーバー側コンパイラーに必要な ES3 構文チェック)、正規表現の負荷テスト、GitHub での変更ごとの CodeQL、毎回のリリースの独立したセキュリティレビュー。公開前に本番サーバーにインストールして確認します。

## 制限事項

- Modern Web クライアントは Zimbra Network Edition の機能です。Open Source Edition では Classic Web クライアントだけを使います。
- Zimbra NE 10.1.23 では Modern Web クライアントが Modern UI 5.0.0 に移行します。Modern 用部分は NE 10.1.23（Modern UI 5.0.0）でテスト済みで、10.1.22 の Modern UI 4.x でも引き続き動作します。Classic Web クライアントには影響ありません。10.1.23 では管理者の対応が 2 つ必要です：Zimbra の Content Security Policy は、PMG の 2 つのアドレスを追加するまで Proxmox MG タブ内の PMG 隔離エリア画面をブロックします（[Zimbra 10.1.23 の Modern Web クライアント：Content Security Policy](#zimbra-10123-の-modern-web-クライアントcontent-security-policy)を参照）。また、Zimbra 自身の古い Modern zimlet の一部が原因で Modern zimlet がどれも起動しません（[Modern Web クライアント：Zimbra 10.1.23 で Modern zimlet がどれも動かない](#modern-web-クライアントzimbra-10123-で-modern-zimlet-がどれも動かない)を参照）。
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
