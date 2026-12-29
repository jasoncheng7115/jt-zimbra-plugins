# jt-zbr-doc v1.0.3

[English](README.md) | [繁體中文](README_zh-TW.md) | **日本語**

[jt-zimbra-plugins](../../README_ja.md) の一部です。

**Web サイト：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-doc/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-doc/ja.html) — 機能の紹介、スクリーンショット、インストールコマンド。

**Zimbra のオンライン文書**。**Classic と Modern の Web クライアント**で、**ブリーフケース**と**メールの添付ファイル**の
Word、Excel、PowerPoint、OpenDocument ファイルを、**ご自身で用意した**文書サーバーで表示・編集します。文書サーバーと
Zimbra の間は WOPI プロトコルでやり取りします。対応する文書サーバー：**OxOffice Online（OxOOL）**、
**Collabora Online（COOL）**（CODE を含む）、**Nextcloud Office Document Server**（以下 NCODS。Euro-Office DocumentServer から
ビルドされ、Nextcloud なしで単独で動作します）。複数の文書サーバーを設定でき、切り替え方式で文書ごとに開くサーバーを決めます。

## 機能

- **ブリーフケース**：ツールバーと右クリックメニューに「オンラインで表示」と「オンラインで編集」。保存するたびに
  ブリーフケースの**新しいバージョン**になり（古いバージョンは Zimbra が保持）、跡を残さずに上書きされることはありません。
- **共同編集**：同じブリーフケースの文書を開いた人は（共有フォルダー内の文書も含めて）、同じ文書サーバーの同じ編集セッションに
  入ります。Zimbra の共有権限に従い、読み取り専用の共有は表示のみ、共有を取り消した後の保存は拒否されます。
- **メールの添付ファイル**：「オンラインで表示」（読み取り専用）と「ブリーフケースに保存して編集」。ブリーフケースのフォルダー
  （自分のフォルダー、または書き込みできる共有フォルダー）を選ぶと、コピーが保存されて編集モードで開きます。同じ名前が
  すでにある場合は「 (2)」「 (3)」などを付けます。
- **変換して編集**（0.9.1）：設定済みのどの文書サーバーも編集できないが NCODS が変換できるファイル形式（例：NCODS だけの場合の
  .doc、.xls、.ppt）では、「オンラインで編集」で同じフォルダーに編集できる .docx、.xlsx または .pptx のコピーを作成して開くか確認します。
  元のファイルは残ります。フォルダーにファイルを追加する権限が必要です。Collabora Online または OxOffice Online がその形式を編集できる場合は、
  そのままそちらで開きます。
- **Classic Web クライアント**：
  - 文書は Web クライアント内の **Zimbra のタブ**、または**新しいブラウザータブ**で開きます。既定の開き方は管理者が決め、
    右クリックメニューからもう一方も選べます。複数の文書を同時に開け、それぞれ自分のタブを持ちます。
  - **ブリーフケースの閲覧ウィンドウ**では、対応するファイルを Zimbra 標準のプレビューの代わりにオンラインビューアー
    （読み取り専用）で表示します。PDF（古い版も含む）はリンクだけでなく、Zimbra 標準の PDF ビューアーでウィンドウ内に直接表示します。画像は Zimbra のプレビューのままです。古い版（#1、#2…）もオンラインビューアーで読み取り専用で表示し、「オンラインで表示」では「名前 (#2).docx」のような名前でタブに開きます（古い版の「オンラインで編集」は無効です。編集するには、その版を復元してください）。
  - 保存するたびに「保存しました」を短く表示します（OxOffice Online と Collabora Online）。NCODS はエディターを閉じたときに保存するため、
    代わりにその旨の案内を表示します（[NCODS](#nextcloud-office-document-server) を参照）。
- **Modern Web クライアント**（Network Edition）：添付ファイルの横の「オンラインで表示」、添付ファイルビューアーの
  「オンラインビューアーで開く」と「ブリーフケースに保存して編集」、ブリーフケースのメニューとツールバーの「オンラインで表示」
  「オンラインで編集」。文書は新しいブラウザータブで開きます。ブリーフケースの**右側のプレビュー**では、対応するファイルを
  オンラインビューアー（読み取り専用）で表示します（古い版も含む）。PDF、画像、その他のファイルは Zimbra 標準のプレビューのままで、
  文書を開けないときも標準のプレビューに戻ります。スマートフォンや幅 1025 px 未満のウィンドウでは、ブリーフケースで
  文書をタップすると Zimbra のプレビューの代わりに「オンラインで表示」「オンラインで編集」が表示されます。このとき文書は同じタブで
  開き、ブラウザーの「戻る」で Web クライアントに戻ります。
- **Zimbra Docs を隠す**（既定でオン）：プラグインが開けるファイル形式では、Classic のブリーフケースのツールバーと右クリック
  メニューに Zimbra 本来の「編集」（Zimbra 自身の Web ドキュメント専用で、Office ファイルではグレー表示）を表示せず、Modern の
  ブリーフケースにも「Zimbra Docs で編集」を表示しません。Zimbra 自身の Web ドキュメントとその他のファイル形式は Zimbra 本来の
  動作のままです。両方を並べたい場合はこの設定をオフにします。
- **Network Edition での Zimbra Docs との共存**：「Zimbra Docs を隠す」がオフのとき、Modern Web クライアントのブリーフケースの
  メニューには「Zimbra Docs で編集」も表示されます。「ブリーフケースは Zimbra Docs に任せる」（`zimbraDocs=yield`）を選ぶと、
  プラグインは Modern のブリーフケースに何も追加せず、Zimbra の項目も隠しません。
- **複数の文書サーバー**（最大 10 台。OxOOL、COOL、NCODS を混在可）。サーバーごとに有効・無効を設定でき、
  **切り替え方式**を選べます：優先順位（接続できないか混雑している場合は次のサーバー。既定）、負荷を分散、ファイルの種類ごと、
  チェックしたサーバーのみ。すでに開いている文書は必ず同じサーバーに戻るため、共同編集する人は同じサーバーに集まります。
  [複数の文書サーバー](#複数の文書サーバー)を参照。
- **複数のメールボックスサーバー**：文書サーバーからのリクエストはどのメールボックスサーバーに届いても、署名を付けて
  メールボックスのあるサーバーへ転送されます（[制限事項](#制限事項)を参照）。
- **ファイルの種類は文書サーバーが報告**（WOPI discovery）し、管理者が許可したオフィス形式に絞り込みます。既定では doc、docx、
  docm、dot、dotx、odt、ott、rtf、xls、xlsx、xlsm、xlt、xltx、ods、ots、csv、ppt、pptx、pptm、pot、potx、odp、otp、odg。
- **管理コンソールの設定ページ**（ホーム > 設定 > jt-zbr-doc、グローバル管理者のみ）：文書サーバー（種類、順位、有効、
  同時に開く文書の上限、ファイルの種類）と「接続テスト」（製品名、バージョン、ファイルの種類、proof key。サーバーが報告する
  製品が選択した種類と異なる場合は警告）、切り替え方式、許可するファイルの種類、表示のみ、
  サイズの上限、アクセストークンの有効期間、既定の開き方、Zimbra Docs、新しいキーの生成。「最近のセッション」と
  「異常な利用」。同じ設定はコマンドライン（`jt-zbr-doc-config`）でも変更できます。
- **3 つの言語**：English、繁體中文、日本語。エディターはユーザーが Zimbra の設定で選んだ言語で開きます（設定がない場合は英語）。

## スクリーンショット

テスト環境（Zimbra Open Source Edition と OxOffice Online、Collabora Online）。架空の文書と名前のみを使っています。

### Classic Web クライアント

**メールの添付ファイル：「オンラインで表示」と「ブリーフケースに保存して編集」**

![メールの添付ファイル：オンラインで表示とブリーフケースに保存して編集](docs/screenshots/attachments-ja.png)

**ブリーフケースに保存して編集：ブリーフケースのフォルダーを選ぶ**

![ブリーフケースに保存して編集：ブリーフケースのフォルダーを選ぶ](docs/screenshots/save-to-briefcase-ja.png)

**ブリーフケース：ツールバーの「オンラインで表示」と「オンラインで編集」、閲覧ウィンドウに文書**

![ブリーフケース：ツールバーのオンラインで表示とオンラインで編集、閲覧ウィンドウに文書](docs/screenshots/briefcase-ja.png)

**ブリーフケースの右クリックメニュー**

![ブリーフケースの右クリックメニュー](docs/screenshots/briefcase-menu-ja.png)

**Zimbra のタブで読み取り専用で開いたスプレッドシート**

![Zimbra のタブで読み取り専用で開いたスプレッドシート](docs/screenshots/view-tab-ja.png)

**Zimbra のタブで文書を編集。保存するたびにブリーフケースの新しいバージョンになります**

![Zimbra のタブで文書を編集。保存するたびにブリーフケースの新しいバージョンになります](docs/screenshots/edit-tab-ja.png)

### Collabora Online との組み合わせ

Collabora Online Development Edition（CODE）26.04 でテストしています。

**Zimbra のタブで、ブリーフケースの文書を Collabora Online で編集**

![Zimbra のタブで、ブリーフケースの文書を Collabora Online で編集](docs/screenshots/cool-edit-ja.png)

**ブリーフケースの閲覧ウィンドウで、文書を Collabora Online で表示（読み取り専用）**

![ブリーフケースの閲覧ウィンドウで、文書を Collabora Online で表示](docs/screenshots/cool-preview-ja.png)

**メールの添付ファイルを Collabora Online で表示**

![メールの添付ファイルを Collabora Online で表示](docs/screenshots/cool-attachment-ja.png)

### NCODS との組み合わせ

Euro-Office DocumentServer 9.3.8 からビルドした NCODS でテストしています。

**Zimbra のタブで、ブリーフケースの文書を NCODS で編集**

![Zimbra のタブで、ブリーフケースの文書を NCODS で編集](docs/screenshots/ncods-edit-ja.png)

**ブリーフケースの閲覧ウィンドウで、文書を NCODS で表示（読み取り専用）**

![ブリーフケースの閲覧ウィンドウで、文書を NCODS で表示](docs/screenshots/ncods-preview-ja.png)

**設定済みのどの文書サーバーも編集できない旧形式の .doc で「オンラインで編集」：同じフォルダーに編集できる .docx のコピーを作成するかの確認（0.9.1、変換は NCODS）**

![旧形式の .doc で「オンラインで編集」：同じフォルダーに編集できる .docx のコピーを作成するかの確認](docs/screenshots/ncods-convert-ja.png)

### 管理コンソール

**設定：優先順に並べた 2 台の文書サーバー（Collabora Online と OxOffice Online）、切り替え方式、サーバーごとの種類、上限、状態**

![設定：2 台の文書サーバー、切り替え方式、サーバーごとの種類、上限、状態](docs/screenshots/admin-settings-ja.png)

Modern Web クライアントのスクリーンショットは後日追加します。Modern Web クライアントは Zimbra Network Edition の機能で、
これらのスクリーンショットのテスト環境は Open Source Edition です。

## 仕組み

```
 ブラウザー（Classic / Modern）      Zimbra メールボックスサーバー        文書サーバー（OxOOL / COOL）
 「オンラインで編集」 ─ session + CSRF ─► 拡張機能：形式、サイズ、権限を確認
 ワンタイムチケット ◄──────────────────   → チケット（60 秒、1 回のみ）
 ホストページ ── チケット（フォーム POST）─► アクセストークン（署名付き、10 時間）
 エディター枠 ── アクセストークン（フォーム POST、URL には入れない）─────────► エディター（/browser/）
                                       WOPI：ファイル情報、読み込み、保存  ◄──── WOPI リクエスト（proof key 署名）
                                       リクエストごとに再確認、
                                       保存 = ブリーフケースの新しいバージョン
```

- 文書サーバーは Zimbra のログイントークンを受け取りません。受け取るのは 1 つのファイル、1 人のユーザー、1 つのモード
  （表示または編集）に限ったアクセストークンです。
- 拡張機能は**ファイルを開いたユーザーとして**読み込み・保存し、権限の確認は Zimbra 自身が行います。
- 設定は Zimbra の LDAP に保存され、すべてのメールボックスサーバーが同じ設定を使います。キーは Zimbra 自身のサーバーキーから
  導き出すため、設定には秘密の情報を保存しません。

## 必要なもの

- **Zimbra 10.1**、Open Source Edition または Network Edition。**OSE 10.1.21**（Classic Web クライアントと管理コンソール、
  全テスト）、**NE 10.1.22**（Classic Web クライアントでブリーフケースの文書を開く）、**NE 10.1.23**（Modern Web クライアント、
  Modern UI 5.0.0）で確認済み。Modern Web クライアントの部分は
  Modern Web クライアントがあるサーバー（Network Edition）にだけインストールされます。[制限事項](#制限事項)を参照。
- **WOPI 文書サーバー**：**OxOffice Online（OxOOL）**（OxOffice Online Community 5.0.1 でテスト）または **Collabora Online（COOL）**
  （Collabora Online Development Edition（CODE）26.04 でテスト）。文書サーバーの discovery に proof key が必要です（どちらも
  既定で提供します）。CODE はテストや小規模環境向けで、利用者が多いと通知が表示されます。本番環境では Collabora Online
  （サブスクリプション）または OxOffice Online をお使いください。または **Nextcloud Office Document Server（NCODS）**
  （Euro-Office DocumentServer の Docker イメージ v9.3.8 でテスト）。WOPI を有効にする必要があります（既定は無効）。
  [NCODS](#nextcloud-office-document-server) を参照してください。
- **ネットワーク**：

  | 送信元 | 宛先 | ポート | 用途 |
  |---|---|---|---|
  | ユーザーのブラウザー | 文書サーバー | 443/tcp（HTTPS） | エディター画面と編集の接続（WebSocket） |
  | 文書サーバー | Zimbra の外部 URL | 443/tcp または Zimbra の HTTPS ポート | WOPI：ファイルの読み込みと保存 |
  | すべてのメールボックスサーバー | 文書サーバー | 443/tcp（HTTPS） | discovery：ファイルの種類と proof key、接続テスト |
  | メールボックスサーバー | ほかのメールボックスサーバー | Zimbra のメールボックスの HTTPS ポート | 複数のメールボックスサーバーの場合のみ：WOPI リクエストの転送 |

- 文書サーバーが Zimbra の HTTPS 証明書を信頼し、**検証している**必要があります（[文書サーバー側の設定](#文書サーバー側の設定)を参照）。

## インストール

**すべてのメールボックスサーバー**で **root** として実行します：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-doc-v1.0.3/jt-zbr-doc-install.sh
bash jt-zbr-doc-install.sh --cos default
```
インストーラーは同じバージョンのパッケージをダウンロードして SHA-256 を確認し、拡張機能、管理コンソールの設定ページ、
コマンドラインツール、zimlet（Modern は Network Edition のみ）をインストールします。mailboxd を再起動する前に確認します
（Web メール、IMAP、ActiveSync が 1〜2 分止まります）。

`--cos <名前>`（複数指定可）または `--all-cos` で zimlet を使える人を決めます。指定しない場合、zimlet はインストールされますが
どの COS にも有効になりません。先に文書サーバーを設定できます。そのほかのオプション：`--yes`（確認せずに再起動）、
`--no-restart`、`--package <ファイル>`（ダウンロード済みのパッケージを使う）、`--no-modern`（Classic Web クライアントのみ）。
`--help` ですべて表示します。

続いて：
1. 文書サーバー側で Zimbra 用の設定をします（次の節）。
2. **管理コンソール → ホーム → 設定 → jt-zbr-doc**：文書サーバーを追加し（ID、名前、種類 OxOffice Online、Collabora Online または Nextcloud Office Document Server、
   `https://office.example.com` などの URL、`192.0.2.10/32` などの文書サーバーの送信元 IP アドレス）、「接続テスト」を押し、
   「保存」します。複数のサーバーがある場合は、希望の順に並べ、切り替え方式を選びます。
3. 「Zimbra の外部 URL」を確認します。文書サーバーが Zimbra に接続するときのアドレスと完全に同じでなければなりません
   （例：`https://mail.example.com`。空欄の場合は Zimbra のサーバー設定から求めます）。
4. ユーザーは **F5 / Ctrl+R / Cmd+R** で Web クライアントを再読み込みします。

## 設定

すべて管理コンソールの設定ページか、コマンドラインツール `jt-zbr-doc-config`（下記）で設定します。ユーザーは変更できません。

| 設定 | 既定値 | 説明 |
|---|---|---|
| 文書サーバー | — | 最大 10 台、優先順。サーバーごとに：有効、ID（保存後は変更不可）、名前、種類（OxOffice Online、Collabora Online または Nextcloud Office Document Server。いずれも WOPI）、URL（`https://` のみ）、**許可する送信元 IP アドレス**（必須：空欄ではすべてのリクエストを拒否）、同時に開く文書の上限（0 は上限なし）、「対象にする」とファイルの種類（必要な切り替え方式用） |
| 切り替え方式 | 優先順位 | 2 台以上のとき：優先順位、負荷を分散、ファイルの種類ごと、チェックしたサーバーのみ（次の節）。1 台だけのときはグレー表示 |
| 許可するファイルの種類 | 組み込みのオフィス形式 | 上記の一覧。ここに書いた一覧は組み込みの一覧を置き換えます。文書サーバーも対応している種類だけを提供します |
| 表示のみ | オフ | ユーザーは表示のみ。ボタンを隠すだけでなくサーバー側で強制します |
| ファイルサイズの上限 | 100 MB | 1〜1024 MB |
| アクセストークンの有効期間 | 600 分 | 5〜1440 分：開いた文書を使い続けられる時間 |
| 既定の開き方 | Zimbra のタブ | または新しいブラウザータブ（Classic Web クライアント。Modern Web クライアントは常に新しいブラウザータブ） |
| Zimbra Docs（Network Edition） | 両方を提供 | または「ブリーフケースは Zimbra Docs に任せる」（`yield`） |
| Zimbra Docs を隠す | オン | プラグインが開けるファイル形式では、Classic のブリーフケースのツールバーと右クリックメニューに Zimbra の「編集」を、Modern のブリーフケースに「Zimbra Docs で編集」を表示しません。Zimbra 自身の Web ドキュメントとその他の形式は変わりません。ブリーフケースを Zimbra Docs に任せている間はグレー表示（使われません）。ユーザーが Web クライアントを再読み込みすると反映されます |
| Zimbra の外部 URL | Zimbra が求める | WOPI リクエストに使うアドレス。リクエストはこのアドレスで検証するため、完全に一致している必要があります |
| アクセストークンのキー | — | 「新しいキーを生成」で、開いているすべての文書とすべてのアクセストークンが無効になります。このメールボックスサーバーでは直ちに、ほかのサーバーでは 1 分以内に反映されます |

許可する送信元 IP アドレスは、Zimbra から見た文書サーバーのリクエストの送信元です。Zimbra 自身のプロキシは考慮済みです
（プロキシが転送した送信元アドレスを使います）。文書サーバーが別のリバースプロキシ経由で Zimbra に接続すると、Zimbra には
そのリバースプロキシのアドレスが見えます。文書サーバーから Zimbra へは直接接続させてください（たとえば内部 DNS で Zimbra の
外部 URL を内部アドレスに向けます）。

設定のキャッシュは最大 1 分なので、変更は 1 分以内にすべてのメールボックスサーバーに反映され、再起動は不要です。設定のコピーは
`/opt/zimbra/conf/jt-zbr-doc/settings.json`（zimbra のみ読み取り可）にも保存され、再インストール後に自動で復元されます。

### 複数の文書サーバー

| 方式 | 新しい文書を開くサーバー |
|---|---|
| 優先順位（既定） | 一覧の最初の有効なサーバー。接続できないか混雑している場合は次のサーバー |
| 負荷を分散 | 負荷が最も低い有効なサーバー（開いている文書数を上限で割った値。同じ場合は一覧で上のサーバー） |
| ファイルの種類ごと | チェックしたファイルの種類に文書の種類が含まれるサーバーだけを一覧の順に使い、使えない場合は次へ（例：odt は OxOOL、docx は COOL） |
| チェックしたサーバーのみ | 「対象にする」をチェックした有効なサーバーだけを一覧の順に使い、使えない場合は次のチェック済みサーバーへ。チェックしていないサーバーは使いません（保守中など） |

- **すでに開いている文書は、方式や負荷に関係なく同じサーバーに戻ります**。共同編集する人は同じサーバーに集まります。
  そのサーバーに接続できない場合、戻るまで文書は開けません（2 台目のサーバーで同じ文書を編集することはありません）。
  管理者が切り替え方式、順位、「有効」、「対象にする」、ファイルの種類を変更した後は、同じサーバーに戻るのは編集中の文書だけです。
  表示しているだけの文書は、次に開くときに新しい設定で選ばれます。
- **混雑**：開いている文書数が上限に達したサーバーは混雑とみなします。開いている文書数は jt-zbr-doc が各メールボックスサーバーで
  数えます。編集中（ロックあり）の文書、または文書サーバーが最近 5 分以内に使った文書だけを数えます。1 つのアカウントは
  サーバーの上限の 4 分の 1 までしか数えないため、少数のアカウントでサーバーを全員にとって混雑に見せることはできません。
  これは推定値で、表示だけの文書は読み込みから 5 分後に数えなくなります。
- **接続できない**：サーバーの discovery で確認します（タイムアウト 3 秒、45 秒ごとに再確認。停止していたサーバーも同様）。
  文書を開けるサーバーがない場合、ユーザーには「混雑しているか接続できません。しばらくしてからお試しください」と表示されます。
- **サーバーを無効にする**と、そのサーバーで開いている編集セッションもすぐに終了します（保存していない変更は失われます）。
  先に新しい文書をほかのサーバーへ回すには「チェックしたサーバーのみ」を使います。
- **1 台だけ**のときは、切り替え方式、順位、「対象にする」、ファイルの種類、上限は適用されません。
- すべてのメールボックスサーバーで同じバージョンの jt-zbr-doc を実行してください。設定を読み込めないメールボックスサーバー
  （新しいバージョンが書いた設定など）は、最大 10 分間は最後に正しかった設定を使い、その後は再び読み込めるまで文書を開きません。
  設定ページに警告が表示されます。その間も、新しい設定から読み取れる部分は古い設定を狭める方向にだけ直ちに反映されます：
  無効化または削除されたサーバー、「新しいキーを生成」、表示のみ、減らしたファイルの種類や接続元 IP。

### 文書サーバー側の設定

OxOffice Online（OxOOL）は `oxoolwsd.xml`（通常は `/etc/oxool/oxoolwsd.xml`）、Collabora Online（COOL）は `coolwsd.xml`（通常は
`/etc/coolwsd/coolwsd.xml`）で設定します。キーは同じです。変更後は文書サーバーを再起動します：

1. **WOPI ホストの許可リストは Zimbra のみ。** `storage.wopi.alias_groups` を `mode="groups"` にし、Zimbra の外部 URL ごとに
   group を 1 つ作ります（スキーム、ホスト、ポートは「Zimbra の外部 URL」の設定と完全に同じ）。その下にある既定の
   プライベートネットワークの `host` 項目は削除します：
   ```xml
   <alias_groups desc="..." mode="groups">
     <group>
       <host desc="Zimbra" allow="true">https://mail.example.com:443</host>
     </group>
   </alias_groups>
   ```
   既定の `mode="first"` では、文書サーバーは再起動後に最初に接続してきた WOPI ホストだけを受け付けます。
   また `net.lok_allow` を空にし、`net.post_allow` はローカルアドレスだけにします。ここに書いたホストは、文書の内容
   （リンクした画像、`=WEBSERVICE()`）から読み込めるためです。
2. **Zimbra への TLS：証明書の検証を有効に保つ。** 文書サーバーは Zimbra の証明書を検証する必要があります。検証しないと、
   接続を横取りできる人が Zimbra になりすませます。`ssl.ssl_verification` を `true` にします（Collabora Online のパッケージの
   既定は `false`、OxOffice Online の既定は `true`）。Zimbra の証明書が公的な認証局のものでない場合は、システムの CA と自社の CA を
   1 つの PEM ファイルにまとめ、`storage.ssl.ca_file_path`（または `ssl.ca_file_path`）に指定します。自己署名証明書を
   使うために検証を無効にしないでください。
3. **Proof key**：文書サーバーは WOPI リクエストに署名し、そのキーを discovery で公開します。「接続テスト」には
   「署名キー（proof key）：あり」と表示されます。proof key がない場合、そのサーバーからのリクエストはすべて拒否されます。
4. **埋め込み**：文書サーバーは自身のページと WOPI ホストにエディターの埋め込みを許可します。ほかのサイトは追加しないでください
   （`net.content_security_policy` の `frame-ancestors`。古いバージョンでは `net.frame_ancestors`）。
5. **Collabora Online**：CODE はブラウザーで最初に文書を開いたときに「新機能」の歓迎ダイアログを、編集時には短いツアーを
   表示します（ツアーは文書の種類ごとに 1 回）。どちらもブラウザーごとに 1 回だけで、閉じるかスキップすれば再び表示されません。
   `welcome.enable` を `false` にして無効にできるのはライセンス版の Collabora Online だけです。CODE では `home_mode.enable` を
   有効にした場合にのみ反映され、その場合サーバーは 20 接続、10 文書までに制限されます。

OxOffice Online の透かしモジュールはファイル情報の `UserExtraInfo` を必要とします。プラグインは常にこれを送ります（Collabora Online と NCODS は無視します）。

### Nextcloud Office Document Server

Nextcloud Office Document Server（NCODS）は Euro-Office DocumentServer（ONLYOFFICE Docs のフォーク）からビルドされており、
Nextcloud は不要です。jt-zbr-doc はほかのサーバーと同じく WOPI で接続します。Collabora Online を使う「Nextcloud Office」とは
別の製品です。Docker イメージ `ghcr.io/euro-office/documentserver:v9.3.8` でテストしています（リリースのタグまたは digest を
固定し、`latest` は使わないでください）。

1. **Docker の環境変数**：`WOPI_ENABLED=true`（WOPI は既定で無効）、`JWT_ENABLED=true`（`JWT_SECRET` を設定しなければイメージが
   ランダムな秘密鍵を作成）、`ADMINPANEL_ENABLED=false`、`EXAMPLE_ENABLED=false`（サンプルにはアクセス制御がありません）、
   `ALLOW_PRIVATE_IP_ADDRESS=false`、`ALLOW_META_IP_ADDRESS=false`。データディレクトリ（`/var/www/euro-office/Data`：秘密鍵と
   WOPI の proof key）はボリュームに保存します。WOPI を有効にするとイメージが両方の proof key を書き込みます。discovery が
   proof key を公開するのは、現在のキーと古いキーの両方が設定されている場合だけです。
2. **独自の設定ファイル**：コンテナーは起動のたびに `local.json` を書き換えます。設定は
   `/etc/euro-office/documentserver/local-production-linux.json`（読み取り専用でマウント）に書きます。`local.json` の後に
   読み込まれます：
   ```json
   { "wopi": { "host": "https://office.example.com" },
     "services": { "CoAuthoring": {
       "ipfilter": { "rules": [
           { "address": "mail.example.com", "allowed": true },
           { "address": "*", "allowed": false } ],
         "useforrequest": false, "errorcode": 403 } } } }
   ```
   - `ipfilter.rules` は **WOPI ホストの許可リスト**です。規則は順に照合され、最初に一致したものが適用されます。規則は WOPI
     アドレスのホスト名、またはその名前解決した IP と照合されます。Zimbra の外部ホスト名を 1 つずつ書き、最後を
     `"*": false` にします。イメージの既定は `*` を許可で、どの WOPI ホストでも受け付けてしまいます。
   - `wopi.host` は discovery のエディター URL に使われるアドレスです。サーバーの外部 URL を設定します。未設定の場合は
     リクエストから推定され（リバースプロキシの背後では `X-Forwarded-Proto` と `X-Forwarded-Host` から）、一致しないと
     「接続テスト」がアドレスの不一致で失敗します。
3. **Zimbra への TLS**：各サービスは独自の認証局リストを持つ Node.js プログラムで、証明書を検証します（そのままにします）。
   Zimbra が独自の CA を使う場合は、その CA を PEM ファイルとしてマウントし、環境変数 `NODE_EXTRA_CA_CERTS` にそのパスを
   設定します。
4. **保存**：NCODS は**最後の**編集者が文書を閉じた後に、文書をブリーフケースに書き戻します（テスト環境では数秒から 1 分ほど
   後）。編集セッションごとにブリーフケースの新しい版が 1 つできます。ページには保存の通知を送らないため、エディターを開いた
   ときに「変更内容は、エディターを閉じたときにブリーフケースに保存されます。」を 1 回表示します。エディター自身が表示する
   保存済みの状態は文書サーバー上の保存のことで、ブリーフケースではありません。編集中にブリーフケースのファイルに新しい
   版ができた場合、その編集は同じフォルダーの`名前 (編集の競合).docx`として別に保存されます。Euro-Office には編集中に
   定期的に保存する設定（`services.CoAuthoring.autoAssembly`：`enable`、`interval`、既定は無効）があります。版が増え、
   jt-zbr-doc との組み合わせはテストしていません。
5. **jt-zbr-doc が使わない部分**：ONLYOFFICE Docs API（`/coauthoring/CommandService.ashx`、`/converter` など）は JWT の
   秘密鍵で保護されていますが、社内ネットワークのみにしてください（次の節）。
6. **変換して編集**（0.9.1）：NCODS が表示のみで変換はできる形式（discovery の `convert` アクション、変換先は docx、xlsx、pptx）は、
   メールボックスサーバー自身が NCODS の WOPI 変換（`/hosting/wopi/convert-and-edit/...` とその状態確認。ブラウザーは関与しません）を
   開始し、NCODS は WOPI PutRelativeFile で結果を返します。メールボックスサーバーからサーバー URL 配下のこの 2 つのパスに接続できる
   必要があります。ほかの人は使いません（「文書サーバーをインターネットに安全に公開する」を参照）。`JWT_ENABLED=true` のままにしてください（状態確認で NCODS 自身のトークンが検査されます）。

### コマンドライン

インストーラーは `/usr/local/sbin/jt-zbr-doc-config` を追加します（メールボックスサーバーで root として実行）。管理コンソールの
設定ページと同じ確認を行い、変更はすべてシステムログ（タグ `jt-zbr-doc`）に記録します。設定はすべてのメールボックスサーバーで
共有されます。

```
jt-zbr-doc-config show                                             # すべての設定を JSON で表示
jt-zbr-doc-config set servers.office.url=https://office.example.com servers.office.name=OxOOL \
    servers.office.kind=oxool servers.office.allowIps=192.0.2.10/32
jt-zbr-doc-config set servers.cool.url=https://cool.example.com servers.cool.name="Collabora Online" \
    servers.cool.kind=collabora servers.cool.allowIps=192.0.2.11/32 servers.cool.maxDocs=40
jt-zbr-doc-config set servers.cool.default=true                    # サーバーを一覧の先頭へ移動
jt-zbr-doc-config set strategy=format servers.office.formats=odt,ods,odp servers.cool.formats=docx,xlsx,pptx
jt-zbr-doc-config set servers.office.enabled=false                 # サーバーを無効にする
jt-zbr-doc-config set zimbraUrl=https://mail.example.com
jt-zbr-doc-config set allowedFormats=docx,xlsx,pptx,odt,ods,odp     # 値が空なら組み込みのオフィス形式
jt-zbr-doc-config set viewOnly=true maxSizeMB=50 tokenTtlMin=480 openIn=window zimbraDocs=yield
jt-zbr-doc-config set hideZimbraDocs=false                         # Zimbra の「編集」と Zimbra Docs を再び表示
jt-zbr-doc-config unset servers.office                             # サーバーを削除
jt-zbr-doc-config regenerate                                       # 新しいアクセストークンのキー
jt-zbr-doc-config show > settings.json; jt-zbr-doc-config import settings.json
```

| キー | 値 |
|---|---|
| `servers.<id>.name` / `.kind` / `.url` / `.allowIps` | 名前、`oxool`、`collabora` または `ncods`、`https://` の URL、カンマ区切りの CIDR。新しい id でサーバーを追加 |
| `servers.<id>.enabled` / `.use` / `.maxDocs` / `.formats` | `true` / `false`、`true` / `false`（チェックしたサーバーのみ）、0〜10000（0 は上限なし）、カンマ区切りの拡張子（空ならサーバーが提供するすべての種類） |
| `servers.<id>.default` | `true` でサーバーを一覧の先頭へ移動 |
| `strategy` | `priority`、`balance`、`format`、`fixed` |
| `allowedFormats` | カンマ区切りの拡張子、空なら組み込みの一覧 |
| `viewOnly` | `true` / `false` |
| `maxSizeMB` / `tokenTtlMin` | 1〜1024 / 5〜1440 |
| `openIn` | `tab`（Zimbra のタブ）または `window`（新しいブラウザータブ） |
| `zimbraDocs` | `offer` または `yield` |
| `hideZimbraDocs` | `true`（既定）または `false` |
| `zimbraUrl` | `https://ホスト[:ポート]`、空なら Zimbra が求める |

`set` は指定した値をまとめて変更します。1 つでも不正な値があれば何も保存しません。その間に設定が変更されていた場合
（管理コンソールや別のコマンド）も保存しません。どの COS に zimlet を表示するかはインストーラー（`--cos <名前>`、`--all-cos`）
または `zmprov mc <cos> +zimbraZimletAvailableZimlets +jt_zbr_doc` で設定します。

## 文書サーバーをインターネットに安全に公開する

社外のユーザーは、ブラウザーから文書サーバーに接続できる必要があります。次の方法で公開すれば、文書サーバーは Zimbra が発行した
アクセストークンなしにはどのファイルも読めません：

1. **WOPI ホストの許可リストは Zimbra の外部 URL のみ**（上記）。最も重要な手順です。既定のプライベートネットワークの項目が
   残っていると、誰でも文書サーバーに社内ネットワークの任意のホストから文書を取得させることができます。
2. **ブラウザーに必要なパスだけをリバースプロキシで公開**：
   - インターネットから：`/browser/`（エディター画面。最初のリクエストは POST）と、**WebSocket** による編集の接続、
     ダウンロード、画像の挿入：`/oxool/`（OxOOL）または `/cool/`（COOL）。
   - 社内ネットワークのみ（リバースプロキシで遮断）：変換サービス（`/oxool/convert-to`、`/cool/convert-to`）、管理画面
     （`/oxool/adminws`、`/browser/dist/admin/`。COOL は `/cool/adminws`、`/browser/*/admin/`）、`/cool/getMetrics`
     （COOL）、`/hosting/discovery`（メールボックスサーバーが読み込む）。
   - リバースプロキシの背後では、文書サーバーにはすべてのクライアントがプロキシのアドレスに見えるため、文書サーバー自身の
     `net.post_allow` では変換サービスを守れません。リバースプロキシで遮断してください。
   - **NCODS**：インターネットから `/hosting/wopi/`（エディター画面、POST）、`/web-apps/`、`/sdkjs/`、`/sdkjs-plugins/`、
     `/fonts/`、`/dictionaries/`、`/cache/files/`、編集の接続 `/doc/`（WebSocket）、バージョン付きのパス `/<バージョン>/...`
     （例：`/9.3.8-.../`）。社内ネットワークのみ：`/hosting/discovery`、`/hosting/capabilities`、`/cool/convert-to` と
     `/lool/convert-to`（**トークンなし**でファイルを変換できます）、`/converter`、`/ConvertService.ashx`、
     `/coauthoring/CommandService.ashx`、`/command`、`/docbuilder`、`/healthcheck`、`/admin`、`/example`、`/info`、`/internal`。
     エディター画面は `X-Forwarded-Proto` と `X-Forwarded-Host` から自身のアドレスを組み立てるため、リバースプロキシは両方を
     送る必要があります。
   - **NCODS の変換して編集**（0.9.1）：`/hosting/wopi/convert-and-edit/` と `/hosting/wopi/convert-and-edit-handler` は
     メールボックスサーバーだけが呼び出します。この 2 つのパスはメールボックスサーバーのアドレスからだけ許可し、リバースプロキシの
     アクセスログにはクエリ文字列を記録しないでください。状態確認の URL にはこの変換のアクセストークンが含まれ、URL を
     入手した人はトークンの有効期限（10 分）まで NCODS 経由でそれを使えます（元のファイルの読み取り、変換の開始）。
3. **エディターを埋め込めるのは Zimbra のみ**（文書サーバーの既定は自身のページと WOPI ホスト。ほかは追加しない）。
4. **すべて TLS**：リバースプロキシで有効な証明書の HTTPS と HSTS。文書サーバーは Zimbra の証明書を検証します（OxOOL と
   COOL は `ssl.ssl_verification=true`、NCODS は TLS の検証を有効のまま `NODE_EXTRA_CA_CERTS`。上記参照）。文書サーバー自身のポート（9980）にはリバースプロキシだけが接続
   （TLS をプロキシで終端する場合は `ssl.termination`）。
5. **制限**：リバースプロキシで送信元アドレスごとの接続数とリクエスト頻度を制限し、文書サーバーのファイルサイズ
   （`storage.wopi.max_file_size`）と文書数の上限を設定。
6. **Web アプリケーションファイアウォール（WAF）**：WebSocket のパスは通す必要があります（接続のアップグレード、長時間の接続、
   リクエスト本文のルールを適用しない）。それ以外のパスのルールはそのままにします。Zimbra 自体も WAF の背後にある場合は、
   文書サーバーからの WOPI リクエストも通す必要があります（ファイルサイズの上限までの POST 本文と `X-WOPI-*` ヘッダー）。
7. **管理画面**：強いパスワード、社内ネットワークのみ。文書サーバーは最新に保ちます。

Zimbra 側では、文書サーバーの許可された送信元 IP アドレスからの WOPI リクエストだけを受け付け、すべて proof key で検証します。

## アップグレード

すべてのメールボックスサーバーで新しいバージョンのインストーラーを実行します：
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-doc-v<新しいバージョン>/jt-zbr-doc-install.sh
bash jt-zbr-doc-install.sh
```
設定と COS の選択は保持されます。mailboxd は拡張機能が変わった場合だけ（確認のうえ）再起動します。アップグレード後、
ユーザーは Web クライアントを再読み込みします。

メールボックスサーバーが複数ある場合は、すべてを同時にアップグレードしてください。0.9.1 と旧バージョンが混在している間は、
メールボックスが 0.9.0 のサーバーにあるファイルの変換が失敗し、0.9.0 のサーバーの不審な利用一覧に「メールボックスサーバー間の
要求に有効な署名がない」が記録されます（0.9.1 は新しい変換用ヘッダーに署名しますが、0.9.0 はそれを知りません）。

## アンインストール

```
bash jt-zbr-doc-install.sh --uninstall          # --purge を付けると設定のコピーと異常な利用の一覧も削除
```
zimlet（すべての COS から）、管理コンソールの設定ページ、コマンドラインツール、拡張機能を削除します。mailboxd を再起動する前に
確認します。LDAP の設定はページと一緒に削除されますが、`--purge` を付けなければ、後で再インストールしたときにローカルの
コピーから戻ります。ブリーフケースの文書には影響しません。

## トラブルシューティング

### ユーザーにプラグインが表示されない

インストーラーは指定した COS で zimlet を有効にします。アカウントが**独自の** `zimbraZimletAvailableZimlets` の一覧を持っている場合、COS の一覧は使われません。サーバー側も同じ一覧を確認するため、そのユーザーには「このアカウントではオンライン文書が有効になっていません。」と表示されます。`jt_zbr_doc` は Classic Web クライアントの zimlet、`jt_zbr_doc_modern` は Modern Web クライアントの zimlet です（Network Edition）。

**1. 自身のリストを持つアカウントを探し**、そのうち 1 つのアカウントのリストを確認します：

```
su - zimbra -c "zmprov sa '(zimbraZimletAvailableZimlets=*)'"                    # 自身のリストを持つアカウント
su - zimbra -c "zmprov ga user@example.com zimbraZimletAvailableZimlets"         # 1 つのアカウントのリスト
```

`zmprov ga` は COS から継承した値も表示します。自身のリストを持つアカウントは `zmprov sa` の検索結果で判断してください。アカウントのリストに `-jt_zbr_doc` がある場合は、そのアカウントでzimletが意図的に無効にされています。そのまま追加しないでください。それでも使えるようにする場合は、先にこの値を削除してください（`-zimbraZimletAvailableZimlets -jt_zbr_doc`。`-jt_zbr_doc_modern` も同様）。

**2. 1 つのアカウントに zimlet を追加する**：上の `zmprov sa` の検索結果に出たアカウントだけに使ってください。自身のリストを持たないアカウントに実行すると、リストがこれらの値だけになり、COS のほかの zimlet が使えなくなります。アカウントのほかの zimlet はそのままです：

```
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_doc"
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_doc_modern"
```

**代わりにアカウントのリストをリセットする場合**（このプラグインには不要）：`su - zimbra -c "zmprov ma user@example.com zimbraZimletAvailableZimlets ''"` でアカウント自身のリストが削除され、アカウントは再び COS のリストに従います。このアカウント個別の zimlet 設定は、意図的に無効にした zimlet（`-名前`）も含めて**すべて**消え、アカウントは COS のすべての zimlet を使えるようになります。先に `zmprov ga` でリストを確認し、それが目的の場合だけ使ってください。

その後、ユーザーは Web クライアントを再読み込みします。

### Modern Web クライアント：Zimbra 10.1.23 で Modern zimlet がどれも動かない

Zimbra 10.1.23 では Modern Web クライアントが Modern UI 5.0.0 になります。Zimbra 自身の古い Modern zimlet の一部
（`zimbra-zimlet-nextcloud`、`zm-x-zimlet-undosend`、`zimbra-zimlet-webex`、`zimbra-zimlet-eml-export`、
`zimbra-zimlet-anyframe`）はこのバージョンで起動に失敗します。サーバーはすべての Modern zimlet を 1 つのバンドルとして
読み込むため、そのとき Modern zimlet は**どれも**起動しません（jt-zbr-doc も、Zimbra 自身の 5.x 用 zimlet も）。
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

### 印刷

文書を独立したブラウザータブで開いている場合は印刷できます。Zimbra のタブ内では、エディターはサンドボックスの枠内で動くため、
ブラウザーが印刷を止めます。タブのツールバーの「新しいブラウザータブで開く（印刷用）」を使うか、エディターで PDF として
ダウンロードしてから印刷してください。

### 既知の問題：編集モードでファイル名が読みにくい

編集モードでは、OxOffice Online（OxOOL）は青いヘッダーバーにファイル名を暗い色の文字で表示します。これは OxOOL 自身のスタイルで、プラグインからは
変更できません。OxOOL の管理者が OxOOL サーバー上で次のように直せます。

1. 次のルールを `/usr/share/oxool/browser/dist/branding.css` の末尾に追加します。

   ```css
   .main-nav[class*="-color-indicator"] #document-name-input:disabled,.main-nav[class*="-color-indicator"] #document-name-input:not(:focus):not(:hover){color:var(--nav-color-main-text,#fff) !important;-webkit-text-fill-color:var(--nav-color-main-text,#fff);opacity:1}
   ```

2. OxOOL を再起動します（`systemctl restart oxool`）。OxOOL はブラウザー用のファイルをキャッシュするため、再起動するまで
   変更は反映されません。その後、ユーザーはエディターを再読み込みします。

`branding.css` は OxOOL パッケージのファイルです。OxOOL をアップグレードすると置き換えられ、ルールも消えます。ルールを
自分のファイル（例：`/etc/oxool/jt-branding-docname.css`）に保存しておき、OxOOL をアップグレードするたびに追加し直してください。

```sh
cat /etc/oxool/jt-branding-docname.css >> /usr/share/oxool/browser/dist/branding.css
systemctl restart oxool
```

この README の OxOffice Online のスクリーンショットは、このルールを追加した状態で撮影したものです。Collabora Online にはこの問題はありません。

## セキュリティとプライバシー

### 誰が何を開けるか

- **ユーザーは Zimbra のセッションだけで決まります。** リクエストの中にアカウントを指定する項目はありません。代理ログイン
  （管理者の「メールを表示」）のセッションは拒否します。アカウントが有効で、この zimlet が有効になっている必要があります。
  これらはすべてサーバー側で確認します。
- **Zimbra 自身の権限で決まります。** ファイルは開いたユーザーとして、所有者のメールボックス上で、Zimbra の権限確認を通して
  読み込み・保存します。読み取り専用の共有は表示のみ、共有を取り消すと保存できなくなります。「ファイルがない」と
  「権限がない」は同じ応答なので、ファイル ID を探ることはできません。
- **編集にはすべての条件が必要です**：書き込み権限、文書サーバーが編集できる形式、「表示のみ」がオフ。メールの添付ファイルは
  常に読み取り専用で、サーバーは書き込みを拒否します。
- ユーザーのリクエストには、CSRF トークンと専用のリクエストヘッダー（クロスサイトのリクエストでは付けられない）が必要です。

### ワンタイムチケットとアクセストークン

- **開く**と**ワンタイムチケット**を受け取ります。32 バイトの乱数で、60 秒間有効、1 回だけ使え、アカウントに結び付き、
  そのメールボックスサーバーのメモリーにだけ保持されます。Web クライアントはフォームの本文で送り、URL には入れません。
  1 つのアカウントが開ける文書は 1 分あたり 60 件、保存できる添付ファイルは 20 件まで、未使用のチケットは 30 枚までです。
- ホストページは、ログイン中のアカウントがチケットのアカウントと同じことを確認してから、文書サーバー用の**アクセストークン**を
  作ります。HMAC-SHA256 で署名し、ユーザー、ファイル（ブリーフケースの項目、またはメールと添付ファイルのパート）、モード
  （表示または編集）、文書サーバー、有効期限（既定 10 時間、最大 24 時間）に結び付け、ランダムな ID を持ちます。
- トークンのキーは Zimbra 自身のサーバーキー（`zimbraAuthTokenKey`）と世代番号から導き出します。設定には秘密の情報を保存しません。
  「新しいキーを生成」で、すべてのトークンが無効になります。操作したメールボックスサーバーでは直ちに、ほかのサーバーでは 1 分以内に
  反映されます（「[変更が反映されるまでの時間](#変更が反映されるまでの時間)」を参照）。
- Zimbra のログイントークンを文書サーバーに渡すことはありません。
- アクセストークンはフォームの本文でエディターに渡します。その後は WOPI プロトコルに従い、文書サーバーが Zimbra を呼び出すときに
  URL のクエリ文字列に入れるため、Zimbra 自身のアクセスログ（`/opt/zimbra/log/access_log.*`、zimbra のみ読み取り可）と、
  Zimbra の前にあるプロキシのログに記録されます。これらのログは管理者だけが読めるようにしてください。トークンは 1 つのファイルと
  1 人のユーザーに限られ、有効期限があります。

### 文書サーバーからのリクエスト

WOPI リクエストは毎回、次の順に確認します：トークンの署名と有効期限 → トークンが要求されたファイルのものか → 送信元アドレスが
そのサーバーの許可リストにあるか（空欄ならすべて拒否） → **proof key**（文書サーバーの discovery のキーで RSA SHA-256 署名を検証。
現在と 1 つ前のキー、タイムスタンプは 20 分以内、URL は設定された Zimbra の外部 URL から組み立てる。2048 ビット未満のキーは拒否）
→ アカウントがまだ有効で zimlet も有効か → リクエストのたびにユーザーとして権限を再確認。

- **送信元アドレス**：リクエストヘッダーで設定できる値ではなく、ネットワーク接続そのもののアドレスを使います。そのアドレスが
  Zimbra の信頼するプロキシ（`zimbraMailTrustedIP`）の場合は、プロキシが `X-Forwarded-For` に追加したアドレスを、右から信頼する
  プロキシだけをたどって使います（それより左の項目はクライアントが書き込める値です）。接続のアドレスを読み取れない場合、
  リクエストは拒否します。ログも同じアドレスを使います。
- **保存**：WOPI のロックを確認します。その間に文書が変更されていた場合は、新しいバージョンを上書きせずに競合として保存を拒否します。
  保存はすべて新しいバージョンになり、サイズの上限が適用されます。WOPI でのファイルの作成、名前の変更、削除には対応していません。
- **ロック**：読み取り専用のトークンでは、ロックの取得、更新、置き換え、解放、読み取りはできません。ロックは取得した文書サーバーの
  ものです。別の文書サーバーのリクエストは、ロック ID が同じでも競合になります。書き込み権限を取り消された編集セッションは、
  自分のロックの解放だけができます。
- **discovery と変換**は設定された URL だけを使います。リダイレクトに従わず、タイムアウト 10 秒、discovery は最大 5 MB です。
  ホスト名の解決は 1 回だけで、確認済みのアドレスにだけ接続します（リンクローカルとマルチキャストのアドレスは拒否）。証明書と
  ホスト名も確認します。

### ホストページ

- POST のみで、Zimbra のセッションとチケットが必要です。応答ヘッダー：`Cache-Control: no-store`、`Referrer-Policy: no-referrer`、
  `X-Content-Type-Options: nosniff`、`X-Frame-Options: SAMEORIGIN`、`Cross-Origin-Opener-Policy: same-origin`、および
  Content Security Policy（`default-src 'none'`、枠とフォームの送信先は文書サーバーのみ、`frame-ancestors 'self'`、
  スクリプトとスタイルは応答ごとの nonce 付きのみ）。
- ページは `window.opener` を消すため、エディターは自分を開いた Zimbra のタブを別のページへ移動させられません。Zimbra のタブ内では、
  エディターはサンドボックスの枠で動き、Zimbra のページを移動させられません。ファイル名は HTML エスケープします。エディターからの
  メッセージは、文書サーバーのオリジンとエディターの枠から来たものだけを受け付けます。

### 複数のメールボックスサーバー

- メールボックスが別のサーバーにある場合、WOPI リクエストは上記の確認の後で転送し、メソッド、パス、クエリ、時刻、長さ、本文の
  ハッシュ、一緒に転送する WOPI ヘッダー、ワンタイムの乱数に対して HMAC-SHA256（キーは Zimbra のサーバーキーから導出）で
  署名します。有効なのは 60 秒以内で、同じ乱数は 1 回だけ受け付けます。
- 転送先は Zimbra のサーバー一覧からだけ決め、リクエストからは受け取りません。受け取ったサーバーは本文を読む前に署名を確認し、
  トークンと権限を改めて確認します。
- **HTTPS のみ。** これらのリクエストはアクセストークンとファイルを含むため、相手のサーバーの証明書は、Zimbra のトラストストアにある
  認証局が発行したもの（`zmcertmgr deployca` の後は Zimbra 独自の CA も含まれます。mailboxd がトラストストアを読むのは起動時だけなので、CA を追加した後は mailboxd の再起動が必要です）で、そのサーバーの `zimbraServiceHostname` を
  含んでいる必要があります。`ssl_allow_untrusted_certs` と `ssl_allow_mismatched_certs` の値には左右されません。`zimbraMailMode` が
  `http` のサーバーは使えません。条件を満たさない場合は何も送信せず、文書は開きません。`mailbox.log`、システムログ
  （`event=fwd status=failed reason=...`）、「異常な利用」に、サーバー名と理由（`https_required`、`tls_name`、`tls_untrusted`）を
  記録します。確認するには、各メールボックスサーバーで zimbra として、ほかのサーバーごとに次を実行します：
  `openssl s_client -connect mbox2.example.com:8443 -verify_hostname mbox2.example.com </dev/null | grep Verif`
  （ポートはそのサーバーの `zimbraMailSSLPort`。Zimbra 独自の CA の場合は `-CAfile` を追加）。

### 変更が反映されるまでの時間

| 変更 | 変更したメールボックスサーバー | ほかのメールボックスサーバー |
|---|---|---|
| 設定：新しいキー、サーバーの無効化、接続元アドレス、表示のみ、ファイルの種類 | 直ちに | 60 秒以内 |
| 同上で、そのサーバーが LDAP を読めない場合 | 直ちに | LDAP の回復後。10 分を超えて読めない場合は、どの文書サーバーも使いません |
| フォルダーの共有 | 次のリクエスト（所有者のメールボックスサーバーで確認） | 同じ |
| アカウントの停止やロック、アカウントまたは COS からの zimlet の削除、グループのメンバー | 次のリクエスト | Zimbra 自身のキャッシュの期限が切れたとき：最大 15 分（`ldap_cache_account_maxage`、`ldap_cache_cos_maxage`、`ldap_cache_group_maxage`）。`zmprov flushCache -a account`（および `cos`、`group`）を実行すると直ちに |

すでに開いている文書はエディターに表示されたままです。止まるのは、その後の文書サーバーのリクエスト（読み込み、保存、ロック）です。

### 設定

- 設定を変更できるのは**グローバル管理者**だけで、管理ポートからのみ、CSRF トークンと専用ヘッダーが必要です。委任管理者は拒否します。
  変更はすべてシステムログ（`event=admin`）に記録します。
- **署名付きの設定**（0.9.2 以降）。設定は LDAP に管理 zimlet の設定として保存され、Zimbra の ConfigureZimletRequest は
  すべての委任管理者に設定ページを通さずにこの設定の置き換えを許します。そのため 0.9.1 までは、委任管理者が設定を変更できました
  （例：自分の文書サーバーを追加する。アクセストークンとファイルの内容がそこに送られます。または許可アドレスを広げる）。
  アップグレードをおすすめします。拡張機能は保存時に署名し（HMAC-SHA256、鍵はトークンの鍵と同じく `zimbraAuthTokenKey` から導出）、
  署名が正しく、使用中のリビジョンより古くない設定だけを使います。それ以外は使いません（何かをオフにすることにも使いません）：
  最後に正しかった設定を使い続け（すべてのメールボックスサーバーがローカルコピーを保持）、異常な利用として記録し
  （`settings_rejected`、高）、設定ページに警告を表示します。
- コマンドラインツールは root でのみ実行でき、設定の処理は zimbra ユーザーとして動きます。ユーザーが受け取るのは Web クライアントに
  必要なファイルの種類とオプションだけで、設定そのものは受け取りません。

### ログと異常な利用

- **システムログ**（`syslog`、ファシリティ user、タグ `jt-zbr-doc`：Ubuntu は `/var/log/syslog`、RHEL は `/var/log/messages`）と
  `mailbox.log`：開く、保存、競合、拒否と理由（`deny`、`proof_fail`、`ip_deny`、`token_bad`）、転送したリクエスト、設定の変更を、
  ユーザー、ファイル名、送信元アドレスとともに記録します。これらの行には**ファイルの内容、トークン、URL のクエリ文字列を含めません**。
  1 分あたり最大 120 行で、高リスクのイベントには別の枠があるため、ほかの大量のイベントに
  埋もれません。
- **異常な利用**：有効な CSRF トークンのないリクエスト、無効または別のファイルのトークン、proof key の検証失敗、許可リストにない
  アドレスからのリクエスト、代理ログインのセッション、使用済みまたは期限切れのチケット、誤ったポートやグローバル管理者以外による
  設定の呼び出し、短時間に大量の文書を開くこと。これらはシステムログ、Zimbra の `audit.log`、管理コンソールの「異常な利用」タブ
  （30 日間保持、zimbra のみ読み取り可）に記録します。同じユーザーまたはアドレスからの同じ種類のイベントは、10 分以内なら
  1 件にまとめて数えます。
- 管理コンソールの**最近のセッション**：直近 200 件の開く・保存について、アカウント、ファイル名、時刻、文書サーバー
  （メモリーのみ、内容なし）。

### リリースごとの確認

- **単体テスト**（429 項目）：アクセストークン、proof key、アドレスの一覧、ファイル名とファイル ID、設定、discovery、
  転送リクエストの署名、各種の上限、複数の文書サーバーからの選択。
- **テストサーバーで文書サーバーごとの結合テスト**（OxOOL と COOL は各 170 項目、NCODS は 183 項目）：ユーザーと管理のインターフェース、
  ホストページの応答ヘッダー、偽造・期限切れ・別ファイルのトークン、許可リストにないアドレスから、proof key なし・偽造・
  古いタイムスタンプの WOPI リクエスト、有効な署名のない転送。編集と保存、競合、読み取り専用の共有と取り消した共有、
  添付ファイル、表示のみ、新しいキー、読み込めない設定、各ログ。
- **2 台の文書サーバーを同時に使用**（OxOOL と COOL または NCODS、34 項目）：接続できないときの切り替えと復帰、負荷の分散、
  ファイルの種類ごと、チェックしたサーバーのみ、共有文書が同じサーバーに残ること、ある形式を表示しかできないサーバー。
- **メールボックスサーバー間のリクエスト**（12 項目）：本文を読む前の署名、長さ、本文のハッシュ、再送、サイズの確認と、
  所有者のメールボックスサーバーでの文書サーバーの選択。
- **Classic Web クライアントと管理コンソール**を実際のブラウザーで確認（文書サーバーごとに 62〜63 項目）。
- **ソースコードのスキャン**：Semgrep（Java、JavaScript、秘密情報、セキュリティ監査のルールセット）、SpotBugs と FindSecBugs、
  ShellCheck、すべての正規表現に対する長い悪意ある入力のテスト、Zimbra のサーバー側 zimlet コンパイラーが必要とする ES3 構文の
  確認。GitHub ではすべての変更を CodeQL でスキャンします。新しい指摘があるとリリースチェックは失敗します。
- **インストーラー**はパッケージの SHA-256 を確認し、シンボリックリンクをたどらず、zimbra のディレクトリには zimbra として
  だけ書き込み、拡張機能のディレクトリは root の所有のままにし、LDAP から取得した COS 名は確認してから使います。
- すべてのリリースは公開前に本番のメールサーバーにインストールして確認します。問題の報告は [SECURITY](../../SECURITY_ja.md) を
  参照してください。

## 制限事項

- 対応する文書サーバーは OxOffice Online（OxOOL）、Collabora Online（COOL）、Nextcloud Office Document Server（NCODS、WOPI 経由）
  です。ONLYOFFICE Docs 独自の API による接続には対応していません。
- NCODS は最後の編集者が文書を閉じたときに保存します（[NCODS](#nextcloud-office-document-server) を参照）。編集中にブリーフケースのファイルに新しい版が
  できた場合（Zimbra でのアップロードなど）、その編集は隣に`名前 (編集の競合).docx`として保存され、新しい版はそのまま
  残ります。エディターでは誰にも通知されないため、このようなコピーに注意してください（OxOffice Online と Collabora Online は次の保存時に
  エディターで競合を表示します）。
- 新しい空の文書の作成、エディターからの「名前を付けて保存」や名前の変更はできません。
- メールの添付ファイルは表示のみです。編集するにはブリーフケースに保存してください。
- Modern Web クライアントの部分は、稼働中の Network Edition 10.1.22 と 10.1.23 のサーバーで確認しています（ブリーフケース、狭い
  ウィンドウ、Collabora Online で 2 人が 1 つの文書を同時に編集）。ただし、画面と文書サーバーのすべての組み合わせを試したわけではありません。
  Classic Web クライアントの部分だけをインストールするには `--no-modern` を使います。Modern Web クライアントは文書を新しいブラウザータブで開き、
  狭いウィンドウでは同じタブで開きます。
- Zimbra NE 10.1.23 では Modern Web クライアントが Modern UI 5.0.0 に移行します。Modern 用部分は NE 10.1.23（Modern UI 5.0.0）で
  テスト済みで、10.1.22 の Modern UI 4.x でも引き続き動作します。Classic Web クライアントには影響ありません。10.1.23 では
  Zimbra 自身の古い Modern zimlet の一部が原因で Modern zimlet がどれも起動しません。[Modern Web クライアント：Zimbra 10.1.23 で Modern zimlet がどれも動かない](#modern-web-クライアントzimbra-10123-で-modern-zimlet-がどれも動かない)を参照してください。
- 複数のメールボックスサーバー：転送の機能と、その確認処理のテストは済んでいますが、複数のメールボックスサーバーがある環境では
  まだ実際に試していません。
- 複数の文書サーバーがある場合、開いている文書数はメールボックスサーバーごとに数えます（メールボックスサーバーが複数あるときは
  上限に余裕を持たせてください）。表示だけの文書は読み込みから 5 分後に数えなくなります。すでにあるサーバーで開いている文書は、
  そのサーバーが停止すると戻るまで開けません。
- 最近のセッションと異常な利用は、メールボックスサーバーごとに表示されます（管理コンソールが接続しているサーバー）。

## ソースからのビルド

開発時のみ必要です。`release.sh` がリリース用のファイル（パッケージ、インストーラー、SHA256SUMS）を `dist/release/` に
作成します。JDK 17 と、Zimbra サーバー（`/opt/zimbra/lib/jars/`）の次の jar を `extension/lib-compile/` に置く必要があります：
`zimbrastore.jar`、`zimbracommon.jar`、`zimbraclient.jar`、`zimbrasoap.jar`、`javax.servlet-api-3.1.0.jar`、`json.jar`、
`mail-1.4.7.jar`、`activation-1.1.1.jar`、`guava-28.1-jre.jar`、`commons-lang-2.6.jar`、`log4j-api-2.17.1.jar`、
`log4j-core-2.17.1.jar`、`httpclient-4.5.14.jar`、`httpcore-4.4.16.jar`、`commons-logging.jar`（Zimbra 10.1 に付属するバージョン）。これらの jar はコンパイルにだけ使い、このプロジェクトには含まれません。

## ライセンス

[GNU Affero General Public License v3.0](../../LICENSE)（AGPL-3.0-only）。

## 免責事項

このプロジェクトは Synacor, Inc.（Zimbra）および OxOffice Online の開発元とは関係がなく、承認も受けていません。Zimbra および
その他の名称は、それぞれの所有者の商標です。ご利用は自己責任で、まず本番以外の環境でテストしてください。
