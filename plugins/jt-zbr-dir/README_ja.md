# jt-zbr-dir v0.1.2

[English](README.md) | [繁體中文](README_zh-TW.md) | **日本語**

[jt-zimbra-plugins](../../README_ja.md) の一部です。

**Web サイト：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-dir/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-dir/ja.html) — 機能の紹介、スクリーンショット、インストールコマンド。

**社外から Outlook と Thunderbird で会社のアドレス帳を LDAPS で検索。** インターネットに IMAP、POP3、SMTP だけを公開している
Zimbra サーバーは多く、Outlook や Thunderbird でメールの送受信はできても、同僚のアドレスは調べられません。jt-zbr-dir は、
小さな読み取り専用の **LDAPS アドレス帳ゲートウェイ**（`jt-zbr-dir-gw`）を追加します。公開する項目は Zimbra からゲートウェイへ
**プッシュ**され、ゲートウェイから Zimbra や Active Directory（AD）へは接続せず、Zimbra や AD のパスワードも持ちません。
ユーザーは Zimbra で作成する **LDAP アドレス帳接続パスワード**でゲートウェイにサインインします。メールボックスのパスワードとは
別のものです。このパスワードは Zimbra、Active Directory、その他の LDAP 認証サーバーから完全に独立しています。ゲートウェイが
自分で確認し、サインインをそれらのサーバーへ転送しないため、ゲートウェイでパスワードを推測されても Zimbra や AD のアカウントが
ロックされたり、そのパスワードが漏れたりすることはありません。検索には数文字の入力が必要で、1 回に返す人数には上限があり、
1 人・1 アドレスが 1 日に読める件数も制限します。サインインしたメールソフトは、オフライン用に一覧全体をダウンロードすることも
できます（Thunderbird の「今すぐダウンロード」、1 日の回数制限と記録あり）。管理者はこれをオフにできます。

## 機能

- **メールソフト向けの LDAPS アドレス帳**：Outlook（Windows のクラシック デスクトップ版）と Thunderbird で、名前やアドレスから
  会社のアドレス帳を検索できます。Thunderbird ではメール作成中の補完にも使えます。LDAPS のみ（最初から TLS）で、平文の LDAP
  389 番ポートも StartTLS もありません。
- **オフライン用のコピー**（0.1.1、既定でオン、オフにできます）：Thunderbird の「今すぐダウンロード」（アドレス帳の
  「プロパティ」の「オフライン」タブ）で、ユーザーが見られるアドレス帳全体をダウンロードし、オフラインで閲覧できます。
  アカウントごと・ネットワークごとの 1 日の回数と最短間隔の制限があり、ダウンロードはすべて記録されます。検索の制限は変わりません。
- **LDAP アドレス帳接続パスワード**（Classic と Modern の Web クライアントの zimlet）：
  - ユーザーごとに最大 3 つ、デバイスごとに 1 つ（例：「会社のノート PC の Outlook」）作成でき、いつでも取り消せます。
  - サーバーが生成する 24 文字の強力なパスワード（表示は 1 回だけ、コピーボタン付き）、または管理者が許可した場合は自分で決めた
    パスワード：12 文字以上、3 種類の文字、アカウント名や氏名を含まない、よく使われるパスワードではない、メールボックスの
    パスワードと同じではない（Zimbra のパスワードを使うアカウントでは実際に照合）。
  - 作成の前に Zimbra のパスワードをもう一度入力します。5 回間違えると作成機能が 15 分間ロックされます（メールボックスには
    影響しません）。
  - 有効期間は既定で 365 日（0 は無期限）。
  - **設定方法**タブ：Outlook と Thunderbird の設定値と手順（管理者の設定から自動で入ります）。
  - **利用履歴**タブ：直近 30 日のサインインとアドレス帳のダウンロードの日時、IP アドレス、結果。
- **ユーザー本人へのお知らせメール**（オフにできます）：新しいパスワードの作成、新しい IP アドレスからの初回利用、1 時間内の
  多数のサインイン失敗、14 日以内に期限切れになるパスワード。
- **管理コンソールのページ**（ホーム > 設定 > jt-zbr-dir、グローバル管理者のみ）、タブ：
  - **概要**：数値、状態ランプ（ゲートウェイ、プッシュ、AD インポート、ログの取得、証明書）、未解決のアラート、安全弁で
    保留されたプッシュの確認。
  - **グラフ**：サインイン、失敗の理由、検索数、拒否された検索、アドレス帳のダウンロード、ブロックした IP アドレス、
    応答時間、アドレス帳の件数、プッシュとインポートの結果、パスワード数。24 時間から 13 か月まで、表表示と CSV。
  - **設定**：ゲートウェイへの接続、ユーザーに表示する値、公開するドメインと項目（公開されるデータのプレビュー付き）、除外、
    制限、セキュリティ、パスワードのルール、安全弁、通知メールとアラートの宛先。
  - **ユーザーとパスワード**：ユーザーを検索し、そのパスワードを確認・取り消し（すべて取り消すには確認の文字入力が必要）。
  - **アドレス帳の閲覧**：公開中のアドレス帳（項目と組織ツリー）を管理者として閲覧し、ユーザーに見える内容を確認。
  - **AD エクスポートツール**：登録コード、登録済みのツール、最後のインポート、取り消し、保留されたインポートの許可。
  - **ログと稼働状態**：絞り込みできるゲートウェイと Zimbra 側のイベント、ゲートウェイのバージョン、接続数、ディスク、メモリ、
    ブロック中のアドレス（解除可能）、**LDAPS 証明書**：使用中の証明書（Zimbra のものかゲートウェイ自身のもの、名前、発行者、
    有効期限、信頼されるかどうか）、Zimbra の証明書と「今すぐ確認して送信」、またはゲートウェイが作成した証明書署名要求と
    署名済み証明書のアップロード。
- **LDAPS 証明書に Zimbra の証明書を使用**（0.1.2）：ゲートウェイは Zimbra 自身の SSL 証明書（`zmcertmgr` で配置した商用
  証明書）を使い、更新や差し替えにも自動で追従できるので、管理する証明書は 1 枚で済みます。ゲートウェイが Zimbra のホスト上に
  ある場合（モード B）の既定です。別のホスト上のゲートウェイ（モード A）では専用の証明書が既定で、推奨です
  （[セキュリティ](#ldaps-証明書と-zimbra-の秘密鍵)を参照）。
- **アドレス帳のソース**：公開するドメインの Zimbra アカウント（GAL）。さらに **Active Directory** も使えます。社内ネットワークの
  エクスポートツールが OU ツリーと人員をプッシュします：
  - **Windows Server AD**：PowerShell 版エクスポートツール。グループ管理サービスアカウント（gMSA）で動作し、パスワードを保存
    しません。
  - **Samba AD DC** と **Univention Corporate Server（UCS）**：Linux 版エクスポートツール（Windows Server AD にも使えます）。
  - 両方を使う場合、同じアドレスは AD のデータが優先され、GAL がそれ以外（配布リストなど）を補います。
- **組織ツリー**：なし（1 つの一覧）、アカウントの項目による「会社 > 部署」、または Active Directory の OU。Outlook と Thunderbird は
  ツリーを表示しませんが、パスは項目の DN に含まれ、検索を OU に限定することもできます。
- **複数のドメイン**：既定では自分のドメインの人だけが見つかります。「表示グループ」で指定したドメイン同士を互いに見えるように
  できます。
- **Zimbra のログに記録**：ゲートウェイのサインインは `audit.log` に Zimbra のほかのサインインと同じ形式（`protocol=jt-zbr-dir`）で
  書かれるので、既存のログツールやルールをそのまま使えます。
- ゲートウェイの配置は 2 通り：別のホスト、たとえば DMZ（**モード A**、推奨）、または Zimbra と同じホスト（**モード B**）。
- 3 言語：English、繁體中文（台湾）、日本語。

## スクリーンショット

> スクリーンショットは架空のデータを使ったテスト環境で撮影しています。

### Classic Web クライアント

**LDAP アドレス帳接続パスワード：デバイスごとに 1 つ、有効期限と最終利用日時**

![LDAP アドレス帳接続パスワード：デバイスごとに 1 つ、有効期限と最終利用日時](docs/screenshots/passwords-ja.png)

**パスワードの作成：Zimbra のパスワードを再入力、生成されたパスワードは 1 回だけ表示**

![パスワードの作成：Zimbra のパスワードを再入力、生成されたパスワードは 1 回だけ表示](docs/screenshots/create-ja.png)

**設定方法タブ：Outlook と Thunderbird の設定値と手順**

![設定方法タブ：Outlook と Thunderbird の設定値と手順](docs/screenshots/setup-ja.png)

**利用履歴：直近 30 日のサインイン**

![利用履歴：直近 30 日のサインイン](docs/screenshots/usage-ja.png)

### Modern Web クライアント

**「統合」の下の LDAP アドレス帳接続パスワードのページ**

![「統合」の下の LDAP アドレス帳接続パスワードのページ](docs/screenshots/modern-ja.png)

### 管理コンソール

**概要：数値、状態ランプ、未解決のアラート**

![概要：数値、状態ランプ、未解決のアラート](docs/screenshots/admin-overview-ja.png)

**グラフ：サインイン、検索、拒否された検索**

![グラフ：サインイン、検索、拒否された検索](docs/screenshots/admin-charts-ja.png)

**設定：公開する項目と、公開されるデータのプレビュー**

![設定：公開する項目と、公開されるデータのプレビュー](docs/screenshots/admin-fields-ja.png)

**アドレス帳の閲覧：公開中の項目と組織ツリー**

![アドレス帳の閲覧：公開中の項目と組織ツリー](docs/screenshots/admin-browse-ja.png)

**AD エクスポートツール：登録コードと登録済みのツール**

![AD エクスポートツール：登録コードと登録済みのツール](docs/screenshots/admin-adexport-ja.png)

### メールソフト

メールソフトはゲートウェイ上の会社のアドレス帳を検索します。管理者が許可している場合（既定でオン、1 日の回数制限と記録あり、オフにできます）、Thunderbird は一覧全体をオフライン用にダウンロードすることもできます。

**Thunderbird：姓で会社のアドレス帳を検索。詳細には役職、部署、会社、電話番号、メールアドレスを表示**

![Thunderbird：姓で会社のアドレス帳を検索。詳細には役職、部署、会社、電話番号、メールアドレスを表示](docs/screenshots/tb-search-ja.png)

**Thunderbird：名で検索。同じ名前の人も役職と部署で見分けられます**

![Thunderbird：名で検索。同じ名前の人も役職と部署で見分けられます](docs/screenshots/tb-search-name-ja.png)

**Thunderbird：LDAP アドレス帳の設定（ホスト名、ポートと SSL、ベース識別名、バインド識別名）**

![Thunderbird：LDAP アドレス帳の設定（ホスト名、ポートと SSL、ベース識別名、バインド識別名）](docs/screenshots/tb-setup-ja.png)

**Thunderbird：メール作成中に会社のアドレス帳から補完**

![Thunderbird：メール作成中に会社のアドレス帳から補完](docs/screenshots/thunderbird-ja.png)

## 仕組み

```
 社内ネットワーク                                       DMZ（モード A）または Zimbra ホスト（モード B）  インターネット
 ┌──────────────────────────────┐   プッシュのみ        ┌──────────────────────┐   LDAPS 50636   ┌─────────────┐
 │ Zimbra メールボックスサーバー│  （HTTPS、相互 TLS、  │ jt-zbr-dir-gw        │ <────────────── │ Outlook     │
 │  拡張  ──────────────────────┼── 署名）───────────> │  読み取り専用 LDAPS  │  検索と全件取得 │ Thunderbird │
 │  zimlet、管理コンソール      │ <── イベント（応答）─ │  管理画面なし        │                 └─────────────┘
 └──────────────▲───────────────┘                       └──────────────────────┘
                │ 署名付きインポート（HTTPS）
 ┌──────────────┴───────────────┐
 │ AD エクスポートツール（任意）│ <── Windows Server AD、Samba AD、UCS を読み取り専用で読む
 └──────────────────────────────┘
```

1. **Zimbra 拡張**は公開するドメインのアカウント（使う場合はインポートした AD のデータも）を読み、管理者が選んだ項目だけを残し、
   制御文字や見えない文字を取り除いて、スナップショットをゲートウェイにプッシュします。変更は 1 分以内にプッシュされ、
   既定で 15 分ごとに全体を比較します。
2. ユーザーが LDAP アドレス帳接続パスワードを作成すると、ゲートウェイに送られるのはハッシュだけです（生成したパスワードは
   ソルト付き SHA-256、自分で決めたパスワードは Argon2id）。パスワードの取り消しや、アカウントの閉鎖、ロック、
   公開対象外への変更があると、そのパスワードは使えなくなり、接続中の接続も切断されます。GAL で非表示のアカウントは、管理者が
   オフにしない限りサインインできます（どの検索でも返されません）。
3. **ゲートウェイ**はプッシュごとに署名、シーケンス番号、時刻、形式、サイズを確認し、すべて通ったときだけデータを入れ替えます。
   メールソフトからの LDAPS のバインドと検索に応答します。
4. 拡張は 1 分ごとに同じ通信路でゲートウェイからイベントと統計を取得し、Zimbra のログに書きます。接続は Zimbra から
   ゲートウェイへ開き、逆方向にはしません。
5. 任意の **AD エクスポートツール**は社内ネットワークで 30 分ごとに動き、指定した OU を読み取り専用で読み、署名した全体の
   スナップショットを Zimbra 拡張に送ります。ツールはゲートウェイとは通信しません。

メールボックスサーバーが複数ある場合、そのうち 1 台が**プッシュサーバー**です。鍵、パスワード、設定はこのサーバーにあり、
ゲートウェイとも通信します。ほかのメールボックスサーバーは zimlet のリクエストをこのサーバーに転送します。

## 必要なもの

- **Zimbra 10.1**。検証済み：Zimbra Open Source Edition（OSE）10.1.21（Ubuntu 22.04）、Zimbra Network Edition（NE）10.1.23
  （Ubuntu 22.04、Modern UI 5.0.0）で Classic と Modern の zimlet。Modern Web クライアントの zimlet は NE 用です（インストーラーは
  Modern Web クライアントがあるサーバーにだけ入れます）。Modern UI 4.0.0 以降（4.x と 5.x）との互換性を宣言しています。
  10.1.23 では下の「トラブルシューティング」も参照してください。
- **ゲートウェイのホスト**（モード A）：systemd、bash、python3（インストーラーが使用）のある Linux x86_64。ゲートウェイは依存関係の
  ない静的な単一プログラムです。メモリ：アドレス帳は最大 10 万件。サービスのメモリ上限は 2 GB なので、大きなアドレス帳には
  3 GB 以上のメモリと 2 CPU 以上を用意してください。モード B は Zimbra のホストを使います（Ubuntu 22.04 で検証）。
- **LDAPS のホスト名の証明書**：ユーザーのコンピューターが信頼するもの（公的 CA または社内 CA）。名前が LDAPS のホスト名を
  含む Zimbra の商用証明書（モード B の既定）、またはゲートウェイ自身の鍵に対する証明書（ゲートウェイが鍵と証明書署名要求を
  作成し、署名済みの証明書は管理コンソールでアップロード）。
- **メールソフト**：LDAP over SSL とシンプルバインドに対応したもの。Thunderbird 153 ESR（Linux）で検証済み。zimlet の
  「設定方法」タブに手順があり、まだ検証していないもの：Outlook（Windows のクラシック デスクトップ版。同じ標準の LDAPS
  シンプルバインドを使用）、Apple Mail（macOS の「連絡先」）、GNOME Evolution、KDE KMail と KAddressBook。非対応：Becky! Internet
  Mail（LDAP アドレス帳に SSL の設定がない）、Mailspring（LDAP のアドレス帳に非対応）、新しい Outlook for Windows と Outlook for Mac。
- **AD エクスポートツール**（任意）：Windows Server 2016〜2025 と Windows PowerShell 5.1（Windows Server 2016 で検証）、または
  systemd のある Linux ホストで Linux 版（Samba 4 AD DC と UCS 5.2 で検証）。

ネットワーク接続：

| 接続元 | 接続先 | ポート | 用途 |
|---|---|---|---|
| メールソフト（インターネット） | ゲートウェイ | 50636/tcp（LDAPS、変更可） | アドレス帳の検索 |
| Zimbra のプッシュサーバー | ゲートウェイ（モード A） | 8636/tcp（変更可） | プッシュとイベントの取得。モード B では 127.0.0.1 のみ |
| ほかのメールボックスサーバー | プッシュサーバー | 7071/tcp | zimlet のリクエストの転送（複数サーバーの場合のみ） |
| AD エクスポートツール | Zimbra のプッシュサーバー | mailboxd の HTTPS（例：8443/tcp） | 署名付きインポート。プロキシを経由せず直接 |
| Linux 版 AD エクスポートツール | ドメインコントローラー | 636/tcp（LDAPS） | ディレクトリの読み取り |
| Windows 版 AD エクスポートツール | ドメインコントローラー | 389/tcp（Kerberos、署名と暗号化） | ディレクトリの読み取り |

ゲートウェイから社内ネットワークへの接続は不要です。外向きは DNS と NTP だけです。

## インストール

リリースにはすべての部分に使うインストーラーが 1 つあります。同じバージョンのパッケージをダウンロードして SHA-256 を確認し、
指定したオプションでパッケージ内のインストーラーを実行します。**root** で実行してください。

```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-dir-v0.1.2/jt-zbr-dir-install.sh
```

### 1. Zimbra 側（すべてのメールボックスサーバー）

```
bash jt-zbr-dir-install.sh --cos default        # 拡張、鍵、zimlet。COS「default」に zimlet を提供
```

- サーバー拡張をインストールし、プッシュ用の鍵（`/opt/zimbra/conf/jt-zbr-dir/keys/`）を作成、Classic の zimlet `jt_zbr_dir`、
  Modern の zimlet `jt_zbr_dir_modern`（Modern Web クライアントがあるサーバーのみ）、管理コンソールのページ `jt_zbr_dir_admin` を
  配置し、mailboxd を再起動します（事前に確認します。`--yes` で確認なし、`--no-restart` で再起動は後から手動）。mailboxd の
  再起動中は Web メール、IMAP、ActiveSync が 1〜2 分止まります。
- `--cos <名前>`（複数指定可）または `--all-cos`：zimlet を提供する COS。指定しない場合、初回インストールではどの COS にも
  提供せず、アップグレードでは現在の COS を保ちます。`--no-modern`：Classic Web クライアントのみ。
- **複数のメールボックスサーバー**：すべてにインストールします。プッシュサーバー以外のサーバーでは、さらに
  `bash jt-zbr-dir-install.sh --set-push-server <プッシュサーバー名>` を実行します。

### 2. ゲートウェイ

**モード A、別のホスト（推奨）**。ゲートウェイのホストで：

```
bash jt-zbr-dir-install.sh --gateway --cn ldap.example.com --push-listen 198.51.100.10:8636 --push-allow 198.51.100.20
```

- `--cn`：メールソフトが使うホスト名（LDAPS 証明書はこの名前で作成）。
- `--push-listen`：プッシュの通信路が待ち受ける社内側のアドレスとポート（1 つのアドレス。全アドレスは不可）。
- `--push-allow`：Zimbra のプッシュサーバーの IP アドレス。プッシュ用ポートにはここからしか接続できません。
- `--ldaps-port`：既定の 50636 以外のポートを使う場合（0.1.1 から。以前は 636）。アップグレードでは、既存のゲートウェイの設定
  （`/etc/jt-zbr-dir-gw/gw.json`）と設定画面のポートをそのまま使います。

次に両側をペアリングします。Zimbra のプッシュサーバーで `bash jt-zbr-dir-install.sh --pairing-info` を実行し、表示されたコマンドを
ゲートウェイのホストで実行します。管理コンソール（設定 > ゲートウェイへの接続）に、ゲートウェイのアドレス（例：
`https://198.51.100.10:8636`）と、ゲートウェイのインストーラーが表示したピン（指紋）を入力します。

**モード B、Zimbra と同じホスト**：

```
bash jt-zbr-dir-install.sh --gateway --local --cn mail.example.com
bash jt-zbr-dir-install.sh --pair-local
```

プッシュの通信路は 127.0.0.1 だけで待ち受けます。既定の LDAPS ポート 50636 は Zimbra 自身の LDAP サーバー（slapd）と
競合しません（検証した Network Edition 10.1.23 のホストのように、slapd が 636 番で待ち受けているホストがあります）。
`--pair-local` はゲートウェイのポートも設定に書き込むので、ユーザーは zimlet でそのポートを確認できます。モード B でゲートウェイが侵害されると、攻撃者は Zimbra のホスト上にいることになります。
インストーラーもそのことを表示します。モード A を推奨します。

ゲートウェイは systemd サービス `jt-zbr-dir-gw` として専用ユーザー `jtzbrdir`（`zimbra` ではない）で動き、起動時に開始し、
異常終了すると再起動します。インストーラーは推奨のファイアウォールルールを表示しますが、ファイアウォールは変更しません。

### 3. LDAPS 証明書

ゲートウェイは一時的な自己署名証明書で起動します。その後、次のどちらかを使います。

- **Zimbra の証明書**（設定 > ユーザーに表示する値 > LDAPS 証明書。モード B の既定）：Zimbra に `zmcertmgr deploycrt comm` で
  商用証明書が配置されていれば、Zimbra 拡張機能が 1 分以内に秘密鍵とともにゲートウェイへ送り、更新のたびにも送ります。LDAPS
  のホスト名は、この証明書に含まれる名前（例：`mail.example.com`、またはワイルドカード証明書の範囲の名前）にしてください。
  Zimbra に自己署名証明書しかない場合、ゲートウェイは自身の証明書を使い続け、稼働状態タブにその旨が表示されます。
- **ゲートウェイ自身の証明書**：管理コンソールの LDAPS 証明書の欄（稼働状態タブ）にゲートウェイの証明書署名要求（CSR）が
  表示されるので、CA で署名し、署名済みの証明書（中間証明書を含む）を貼り付けます。秘密鍵はゲートウェイから出ません。
  別のホスト上のゲートウェイ（モード A）ではこちらを推奨します。ほかのサーバーのワイルドカード証明書をそこへコピーしないで
  ください。

### 4. 設定とユーザーへの提供

1. 管理コンソール > ホーム > 設定 > jt-zbr-dir > **設定**：ユーザーに表示する値（LDAPS のホスト名、ポート、ベース DN）。
   **公開するデータ**で公開するドメイン（既定ではなし）と公開する項目（携帯電話は既定でオフ）を選びます。プレビューに公開される
   データが表示されます。
2. ユーザーに zimlet を提供：上記の `--cos`、または個別のアカウントには
   `su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_dir"`（Modern Web クライアント用には
   `+jt_zbr_dir_modern` も）。
3. ユーザーが LDAP アドレス帳接続パスワードを作成できるのは、その COS またはアカウントで zimlet が有効で、**かつ**そのドメインが
   公開されている場合です。ユーザー本人が Web クライアントにサインインする必要があります。管理コンソールの「メールを表示」で
   開いたメールボックスでは LDAP アドレス帳接続パスワードを作成できません（意図した設計です）。
4. ユーザーが Web クライアントを再読み込みすると zimlet が表示されます：
   - Classic：左の Zimlet パネルの **LDAP アドレス帳接続パスワード**
   - Modern：**統合 > LDAP アドレス帳接続パスワード**

Outlook と Thunderbird では、**メールアドレス**と **LDAP アドレス帳接続パスワード**でサインインします（zimlet の「設定方法」
タブにすべての値が表示されます）。

### 5. AD エクスポートツール（任意）

下の「Active Directory、Samba AD、UCS」を参照してください。

## アップグレード

ゲートウェイ、Zimbra 側、AD エクスポートツールの順にアップグレードします（ゲートウェイは現在と 1 つ前のプロトコルバージョンの
プッシュを受け付けます）。新しいバージョンのインストーラーを同じモードで実行します：

```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-dir-v<新バージョン>/jt-zbr-dir-install.sh
bash jt-zbr-dir-install.sh --gateway --cn ldap.example.com --push-listen 198.51.100.10:8636 --push-allow 198.51.100.20   # ゲートウェイのホスト（モード A）
bash jt-zbr-dir-install.sh --gateway --local --cn mail.example.com   # Zimbra と同じホストのゲートウェイ（モード B）
bash jt-zbr-dir-install.sh                     # すべてのメールボックスサーバー：COS の選択を保持
bash jt-zbr-dir-install.sh --adexport          # Linux 版 AD エクスポートツール
```

- ゲートウェイは設定（`/etc/jt-zbr-dir-gw/gw.json`）、鍵、ペアリング、データを保持します。新しいプログラムが既存の設定を
  受け付けた場合にだけ、動作中のゲートウェイを止めて入れ替えます。受け付けない場合は何も変更しません。
- Zimbra 側の鍵、パスワード、設定、ログは `/opt/zimbra/conf/jt-zbr-dir/` に残ります。mailboxd は拡張が変わったときだけ
  再起動します。アップグレード後、ユーザーは Web クライアントを再読み込みします。
- LDAP アドレス帳接続パスワードはそのまま使えます。Outlook や Thunderbird の設定を変える必要はありません。
- **0.1.1 へのアップグレードで、アドレス帳全体のダウンロードがオンになります**（「メールソフトによるアドレス帳全体の
  ダウンロードを許可する」は既定でオン。アップグレードしたシステムも同じ）。サインインした Thunderbird は、ユーザーが見られる
  全員を、アカウントごとに 1 日 4 回、/24 または /48 のネットワークごとに 1 日 100 回まで、5 分以上の間隔でダウンロードできます。
  検索だけにする場合は、管理コンソール > jt-zbr-dir > 設定 >「アドレス帳全体のダウンロード」でオフにしてください（アップグレードの
  前、または直後）。ゲートウェイが 0.1.1 より古い場合はダウンロードを拒否し続け、ゲートウェイをアップグレードするまで概要に
  警告が表示されます。
- **ゲートウェイが Zimbra のホスト上にある場合（モード B）、0.1.2 へのアップグレードで LDAPS ポートの証明書が Zimbra 自身の
  証明書に切り替わります**（Zimbra に商用証明書がある場合）。この設定は新しく、モード B の既定は Zimbra の証明書です。メール
  ソフトにはゲートウェイの証明書ではなく Zimbra の証明書が見えるようになります。コンピューターが信頼する証明書ならセキュリティ
  例外は不要ですが、ユーザーが入力した LDAPS のホスト名が証明書の名前に含まれている必要があります。ゲートウェイ自身の証明書を
  使い続ける場合は、設定 > ユーザーに表示する値 > LDAPS 証明書で「ゲートウェイ自身の証明書」を選んでください。別のホスト上の
  ゲートウェイ（モード A）は自身の証明書のままです。ゲートウェイもアップグレードしてください。0.1.2 より前のゲートウェイは
  Zimbra の証明書を使えません（概要に警告が表示されます）。
- Windows 版 AD エクスポートツール：初回と同じように新しいスクリプトを確認・署名し、古いものと置き換えます。

## アンインストール

**ゲートウェイ**（ゲートウェイのホストで）：プログラム、データ、鍵、サービス、専用ユーザーを削除します：

```
bash jt-zbr-dir-install.sh --uninstall-gateway
```

LDAPS ポートの DNS レコードとファイアウォールルールは手動で削除してください。

**Zimbra 側**（すべてのメールボックスサーバー。このバージョンのインストーラーにはこのオプションがありません）：

```
su - zimbra -c "zmzimletctl undeploy jt_zbr_dir"
su - zimbra -c "zmzimletctl undeploy jt_zbr_dir_modern"     # 配置したサーバーのみ
su - zimbra -c "zmzimletctl undeploy jt_zbr_dir_admin"
rm -rf /opt/zimbra/lib/ext/jt-zbr-dir
su - zimbra -c "zmmailboxdctl restart"
```

`/opt/zimbra/conf/jt-zbr-dir/`（鍵、LDAP アドレス帳接続パスワードのハッシュ、設定、ログ）は残ります。再インストールしない場合に
削除してください。

**Linux 版 AD エクスポートツール**：

```
systemctl disable --now jt-zbr-dir-adexport.timer
rm -f /etc/systemd/system/jt-zbr-dir-adexport.service /etc/systemd/system/jt-zbr-dir-adexport.timer
systemctl daemon-reload
rm -rf /opt/jt-zbr-dir-adexport /etc/jt-zbr-dir-adexport /var/lib/jt-zbr-dir-adexport
userdel jtzbrdirad
```

**Windows 版 AD エクスポートツール**：タスク `jt-zbr-dir-adexport` と `C:\ProgramData\jt-zbr-dir-adexport` を削除します。
管理コンソール（AD エクスポートツール）でツールを取り消してください。

## 設定

設定はすべて管理コンソールのページで行います。ゲートウェイには設定画面がなく、設定はプッシュで届きます。設定はプッシュ
サーバーの `/opt/zimbra/conf/jt-zbr-dir/config.json` に保存され、ページとサーバーの両方で確認されます。主な既定値：

| 設定 | 既定値 |
|---|---|
| 公開するドメイン | なし |
| 公開する項目 | 表示名、姓、名、メールアドレス（必須）。電話、役職、部署、会社、オフィスは選択可。携帯電話はオフ |
| 配布リスト | 項目として公開可能（名前とアドレスのみ、メンバーは含まない） |
| 表示範囲 | 各ドメインは自分だけ。表示グループでドメインをつなぐ |
| 1 回の検索の件数 | 50（1〜500） |
| 1 日に返す件数 | アカウントごとに 500、IP アドレスごとに 1,000 |
| 検索語の最小文字数 | 英数字 2 文字、または CJK 1 文字 |
| メールソフトによるアドレス帳全体のダウンロードを許可する | オン：アカウントごとに 1 日 4 回まで、/24（IPv4）または /48（IPv6）のネットワークごとに 1 日 100 回まで、間隔は 5 分以上（いずれも変更可）。オフ：検索のみで、「今すぐダウンロード」は失敗します |
| IP アドレスをブロックするまでのサインイン失敗 | 10 分間に 10 回。30 分ブロック、繰り返すと倍になり最長 24 時間 |
| ユーザーごとのパスワード数 | 3 |
| GAL で非表示のアカウントもパスワードを作成してサインインできる | オン：サインインのみで、どの検索（本人の検索を含む）でも返されません。サインインには完全なメールアドレスを使います。オフ：次回のプッシュ後にそのパスワードは使えなくなります |
| パスワードの有効期間 | 365 日（0 は無期限） |
| 自分で決めるパスワードの最小長 | 12 文字 |
| 安全弁 | アドレス帳が 20 % を超えて減る、または 20 件か 5 %（大きいほう）を超えて増えるとプッシュを保留 |
| 変更のプッシュ | 1 分以内。15 分ごとに全体を比較 |
| LDAPS 証明書 | ゲートウェイが Zimbra のホスト上（モード B）なら Zimbra の証明書、それ以外（モード A）はゲートウェイ自身の証明書。Zimbra の証明書は商用証明書が配置されているときだけ使用 |

ユーザーが Outlook に入力する値（zimlet の「設定方法」タブ）：

| Outlook・Thunderbird | 値 |
|---|---|
| サーバー | LDAPS のホスト名（例：`ldap.example.com`） |
| ポート | 50636（または `--ldaps-port` で指定したポート）、SSL を使用 |
| ベース DN（検索ベース） | 設定のベース DN（例：`ou=people,dc=directory`） |
| ユーザー名（Bind DN） | ユーザーのメールアドレス |
| パスワード | LDAP アドレス帳接続パスワード |

## Active Directory、Samba AD、UCS

エクスポートツールは、指定したルート OU の下の OU ツリーと人員を読み取り専用で読み、無効・期限切れのアカウント、メールアドレスの
ないアカウント、除外した OU を除き、全体のスナップショットに自分の鍵で署名して、30 分ごとに Zimbra のプッシュサーバーへ送り
ます。読むのは許可された項目（氏名、メールアドレス、電話、携帯電話、役職、部署、会社、オフィス）だけで、パスワードや鍵の属性は
読みません。

| ディレクトリ | エクスポートツール | `directory` | 検証 |
|---|---|---|---|
| Windows Server AD | Windows 版（PowerShell）、または Linux 版 | `ad` | Windows 版：Windows Server 2016 |
| Samba AD DC | Linux 版 | `ad` | Samba 4 AD DC |
| Univention Corporate Server | Linux 版 | `ucs`（UCS の OpenLDAP）。Samba AD コンポーネントがあれば `ad` も可 | UCS 5.2-8 |

**始める前に**（管理コンソール）：「設定 > 公開するデータ」でアドレス帳のソースを Active Directory または両方にし、エクスポート
ツールの IP アドレスを**エクスポートツールのアドレス**に追加します（空欄ならインポートの受け口は閉じています）。
**AD エクスポートツール**タブで登録コードを作成します（有効 15 分、1 回限り、表示は 1 回だけ）。

### Windows Server AD（PowerShell）

- タスクスケジューラから**グループ管理サービスアカウント（gMSA）**で実行します。AD はタスク自身の Kerberos の ID で読む
  （署名と暗号化）ので、パスワードを保存せず、DC への LDAPS も不要です。
- 署名用の鍵（ECDSA P-256）は gMSA の鍵ストアに作成され、エクスポート不可に設定されます。
- Windows PowerShell 5.1（`powershell.exe`）が必要です（PowerShell 7 は非対応）。RSAT や ActiveDirectory モジュールは不要です。

手順（各コマンドの詳細：[adexport/windows/README_zh-TW.md](adexport/windows/README_zh-TW.md)、繁體中文）：

1. ドメインコントローラーで gMSA を作成します（`New-ADServiceAccount`。初回のみ KDS ルートキーが必要）。
2. エクスポート用のホストで、スクリプトを `SHA256SUMS` と照合し、社内 CA のコード署名証明書で**自分で署名**します（タスクは
   `-ExecutionPolicy AllSigned` で実行。公開しているスクリプトにはまだ発行者の署名がありません）。
3. `C:\ProgramData\jt-zbr-dir-adexport` を SYSTEM と Administrators だけが書き込めるように作成し、スクリプトと
   `adexport.json` をコピーします。gMSA には読み取り権限と、`data` サブフォルダーだけへの書き込み権限を与え、イベントソースを
   登録します：

   ```json
   {
     "name": "dc1-adexport",
     "dc": "",
     "base_ous": ["OU=Staff,DC=example,DC=com"],
     "exclude_ous": ["OU=Disabled,OU=Staff,DC=example,DC=com"],
     "zimbra_url": "https://mail.example.com:8443",
     "zimbra_pin": "",
     "data_dir": "C:\\ProgramData\\jt-zbr-dir-adexport\\data"
   }
   ```

   `zimbra_pin`：Zimbra の証明書が自己署名または社内 CA の場合、その SHA-256 指紋。
4. 30 分ごとに gMSA で
   `powershell.exe -NoProfile -NonInteractive -ExecutionPolicy AllSigned -File C:\ProgramData\jt-zbr-dir-adexport\jt-zbr-dir-adexport.ps1`
   を実行するタスクを登録します。
5. gMSA として 1 回だけ登録します（例：タスクの引数に一時的に `-Enroll <コード>` を加えて 1 回実行）。ツールを取り消した後は
   `-Enroll <コード> -NewKey` で登録し直します。
6. 結果は Windows のイベントログ（Application、ソース `jt-zbr-dir-adexport`）に記録されます：1000・1001 開始と終了、1002 権限が
   安全でない、1100 AD の読み取り失敗、1200 送信して受理、1201 Zimbra が拒否、1300・1301 登録の結果、1900 そのほかのエラー。

### Linux 版で Samba AD、UCS（と Windows Server AD）を読む

詳細：[adexport/linux/README_zh-TW.md](adexport/linux/README_zh-TW.md)（繁體中文）。

1. 社内ネットワークの Linux ホストにインストールします：

   ```
   bash jt-zbr-dir-install.sh --adexport
   ```

   専用ユーザー `jtzbrdirad`、プログラム `/opt/jt-zbr-dir-adexport`、設定のひな形 `/etc/jt-zbr-dir-adexport/adexport.json`、
   空のパスワードファイル `bind.pw`（パーミッション 600）を作成します。
2. ディレクトリに読み取り専用のアカウントを作り、そのパスワードを `bind.pw` に書きます：
   - Windows Server AD：一般のドメインユーザー。DC に LDAPS 証明書が必要です。
   - Samba AD DC：`samba-tool user create svc-jtzbrdir --random-password` の後でパスワードを設定。Samba は 636 で LDAPS を
     提供し、自動作成の証明書は自己署名なので `ldap_ca_file`（その `ca.pem`）または `ldap_pin` を使います。
   - UCS：専用の一般ユーザー（例：`cn=users` に作成）。Samba AD コンポーネントがない場合、UCS の OpenLDAP は 636 と 7636、
     ある場合は 636 が Samba AD で UCS の OpenLDAP は 7636 です。`ldap_ca_file` には UCS の CA 証明書
     （`/etc/univention/ssl/ucsCA/CAcert.pem`）を使います。UCS の対応：`mailPrimaryAddress`（なければ `mail`）、
     `departmentNumber`、`o`、`roomNumber`、`entryUUID`。無効・期限切れのアカウント（`sambaAcctFlags`、`krb5KDCFlags`、
     `shadowExpire`）は送らず、`sambaAcctFlags` が読めない場合はエクスポート全体を中止します。
3. `adexport.json` を編集します：

   ```json
   {
     "name": "ucs-adexport",
     "directory": "ucs",
     "ldap_url": "ldaps://ucs-primary.example.com:636",
     "ldap_ca_file": "/etc/jt-zbr-dir-adexport/ucs-ca.pem",
     "ldap_pin": "",
     "bind_dn": "uid=jtdir-bind,cn=users,dc=example,dc=com",
     "password_file": "/etc/jt-zbr-dir-adexport/bind.pw",
     "base_ous": ["ou=Staff,dc=example,dc=com", "cn=users,dc=example,dc=com"],
     "exclude_ous": ["ou=Former,ou=Staff,dc=example,dc=com"],
     "zimbra_url": "https://mail.example.com:8443",
     "zimbra_ca_file": "",
     "zimbra_pin": "",
     "data_dir": "/var/lib/jt-zbr-dir-adexport"
   }
   ```

   Windows Server AD または Samba AD では `"directory": "ad"` と、`svc-jtzbrdir@example.com` のようなバインド名を使います。
   `base_ous` のルートは OU でもコンテナー（`CN=Users`、`cn=users`）でもよく、ツリーの最上位になります。
4. 確認、登録、タイマーの開始：

   ```
   runuser -u jtzbrdirad -- /opt/jt-zbr-dir-adexport/bin/jt-zbr-dir-adexport check -c /etc/jt-zbr-dir-adexport/adexport.json
   runuser -u jtzbrdirad -- /opt/jt-zbr-dir-adexport/bin/jt-zbr-dir-adexport enroll -c /etc/jt-zbr-dir-adexport/adexport.json
   systemctl enable --now jt-zbr-dir-adexport.timer
   ```

   `check` は何も送らずにディレクトリを読んで件数を表示します。`enroll` は登録コードを端末から読みます。ツールを取り消した後は
   `enroll --new-key` で登録し直します。ログ：`journalctl -u jt-zbr-dir-adexport`。

初回のインポートや大きな変更は、管理者が「概要」タブで確認するまで安全弁で保留されます。これは想定どおりの動作です。

## セキュリティ

### インターネット上の攻撃者が届く範囲

```
 インターネット                   DMZ または Zimbra ホスト（モード B）       社内ネットワーク
 ┌────────────────────┐  LDAPS    ┌──────────────────────────────┐          ┌────────────────────────┐
 │ 攻撃者：           │ ────────> │ jt-zbr-dir-gw                │ ──✕──    │ Zimbra                 │
 │ パスワード推測、   │ ゲート    │ LDAP アドレス帳接続パスワード│ 接続なし │ Active Directory、     │
 │ リスト型攻撃、     │ ウェイの  │ をハッシュで自分で確認。応答 │ 経路なし │ Samba AD、UCS          │
 │ 脆弱性の悪用       │ ポートのみ│ の遅延、IP のブロック。      │          │                        │
 └────────────────────┘           │ Zimbra・AD のパスワードなし  │          └────────────────────────┘
                                  └──────────────────────────────┘
```

- サインインはゲートウェイがプッシュされたハッシュで自分で確認し、Zimbra、AD、Samba AD、UCS には転送しません。そこで推測しても
  本物の Zimbra や AD のパスワードは試せず、Zimbra や AD のアカウントもロックされません。
- ゲートウェイは Zimbra や AD の認証情報を持たず、社内へ接続しません。完全に侵害されても漏れるのは公開した項目とパスワードの
  ハッシュ（生成したパスワードはソルト付き SHA-256、自分で決めたものは Argon2id）だけです。モード B ではゲートウェイが Zimbra と
  同じホストにある（専用ユーザー、`/opt/zimbra` は見えない）ため、モード A のほうが分離の度合いは高くなります。

### データの流れ

```
 ディレクトリ（AD、Samba AD、UCS）──読み取り専用──> エクスポートツール ──署名付きスナップショット、HTTPS──> Zimbra プッシュサーバー［社内］
 Zimbra プッシュサーバー ──公開する項目、パスワードのハッシュ、設定（TLS 1.3、ピン留め、署名）──> ゲートウェイ
 Zimbra プッシュサーバー ──任意：Zimbra の LDAPS 証明書と秘密鍵、変わったときだけ（同じ経路）──> ゲートウェイ
 Zimbra プッシュサーバー <──イベント、統計、稼働状態（Zimbra が 1 分ごとに取得）── ゲートウェイ
 ゲートウェイ <──LDAPS サインイン（メールアドレス + LDAP アドレス帳接続パスワード）、検索── メールソフト
 ゲートウェイ ──公開した項目のみ──> メールソフト
 流れないもの：Zimbra・AD のパスワードはゲートウェイへ送られず、ゲートウェイから社内や AD、Samba AD、UCS への接続もありません。
```

### LDAPS 証明書と Zimbra の秘密鍵

「Zimbra の証明書」（0.1.2）を選ぶと、Zimbra の証明書の秘密鍵は、同じピン留め・署名付きのプッシュ経路でゲートウェイに
コピーされ、ゲートウェイのデータディレクトリ（`zimbra.pem`、モード 0600、ゲートウェイ専用のユーザー）に保存されます。
トレードオフは次のとおりです。

- **モード B**（ゲートウェイが Zimbra のホスト上。この設定の既定）：秘密鍵はホストの外に出ません。ゲートウェイは引き続き
  `/opt/zimbra` を読めず、拡張機能から配置済みの証明書と秘密鍵だけを受け取ります。
- **モード A**（ゲートウェイが別のホスト上）：秘密鍵（多くはドメイン全体のワイルドカード証明書）がゲートウェイのホストにも
  置かれます。そのホストが侵害されると秘密鍵が漏れ、証明書が失効されるまで他者がメールサーバーや Web サーバーになりすませます。
  この場合はゲートウェイ専用の証明書を使ってください（既定）。リモートのゲートウェイに Zimbra の証明書を選ぶと、管理
  コンソールに警告が表示されます。

両側とも使う前に確認します：暗号化されていない RSA（2048〜8192 ビット）または ECDSA の秘密鍵、証明書との一致、現在有効で
自己署名ではないサーバー証明書、正しい順序の証明書チェーン、サイズの上限。拒否された証明書は現在の証明書を置き換えず、警告が
出ます。証明書には、ユーザーに案内する LDAPS のホスト名も含まれている必要があり、含まれない場合は使いません（警告）。
秘密鍵はどのログにも書かれません。拡張機能は送るときだけ秘密鍵を読み、使用後にできる範囲でバッファーをゼロで消去します
（Java と Go のライブラリ内部のコピーは消去できません）。ゲートウェイはコアダンプを作りません。「ゲートウェイ自身の
証明書」に戻すと、ゲートウェイ上のコピーは削除されます。ゲートウェイは再起動せずに証明書を切り替え、確立済みの接続は以前の
証明書のままです。

- **「Zimbra のホスト上」の判定**：既定値は設定のゲートウェイのアドレスで決まり、`127.0.0.1` または `::1` をモード B と
  みなします。ローカルのトンネル（たとえば `127.0.0.1` への SSH ポート転送）経由の別ホストのゲートウェイもローカルに見える
  ため、その場合は「ゲートウェイ自身の証明書」を手動で選んでください。
- **ゲートウェイを再ペアリングまたは廃止する前に**、「ゲートウェイ自身の証明書」を選んでください（ゲートウェイが Zimbra の
  秘密鍵のコピーを削除します）。または `--uninstall-gateway` でゲートウェイ（データと鍵を含む）を削除してください。

### 詳細

- **プッシュのみ**：Zimbra 側がゲートウェイに接続します。ゲートウェイは Zimbra、AD、社内ネットワークのどこにも接続せず、Zimbra
  や AD の認証情報を持ちません。ゲートウェイが侵害されても、攻撃者が得るのは公開した項目とパスワードのハッシュで、社内への
  経路ではありません。プッシュの通信路は TLS 1.3 で、両側の証明書をピン留めし、各リクエストに Ed25519 署名、増加する
  シーケンス番号、時刻の確認があります。ゲートウェイは指定したプッシュ元のアドレスからだけ受け付けます。
- **別のパスワード**：LDAP アドレス帳接続パスワードは Zimbra や AD のパスワードではなく、Zimbra、AD、その他の LDAP 認証サーバー
  から完全に独立しています。ゲートウェイは自分のハッシュで確認し、サインインをそれらのサーバーへ転送しないため、ゲートウェイで
  推測されても Zimbra や AD のアカウントはロックされず、そのパスワードも漏れません。Zimbra 側はハッシュだけを専用のファイルに保存し（Zimbra LDAP には書きません）、ゲートウェイも
  ハッシュだけを受け取ります。生成したパスワードはブラウザーに 1 回だけ表示され、ログには書かれません。
- **LDAPS のみ**：最初から TLS 1.2 以上。389 番も StartTLS もなく、平文の LDAP を有効にする設定もありません。平文の接続は
  TLS ハンドシェイクで失敗し、ユーザー名やパスワードは読まれません。
- **サインインのルール**：匿名バインド、空のパスワードでのバインド、SASL は拒否します。名前が存在するかどうかに関係なく、
  失敗はすべて同じ処理量の後に同じエラーを返します（約 1.5〜3 秒）。サインインに失敗すると IP アドレスを一定時間ブロックし
  （IPv6 は /64 単位、さらに /24 と /48 の上限）、アカウントの応答を遅らせますが、アカウントはロックしません。緊急モードでは
  新しいサインインをすべて拒否します。
- **一括取得の防止**：検索には最小文字数があり、1 回最大 50 件。アカウントごと・IP アドレスごとの 1 日の上限、最初のページより
  先のページングなし。NOT、近似一致、拡張一致、複雑すぎる条件は拒否。公開していない項目は検索条件にも使えません。「すべてを
  一覧」する条件（`(objectClass=*)`、`(mail=*)` など）は拒否します。管理者がダウンロードを許可している場合（設定 >「アドレス帳
  全体のダウンロード」、既定でオン）だけ、アドレス帳全体のダウンロードとして扱います。
- **アドレス帳全体のダウンロード**：サインインしたユーザーのメールソフトは、その人が見られる全員を取得します（ドメインの範囲と
  公開する項目は検索と同じ。サインイン専用のアカウントは含まれません）。既定ではアカウントごとに 1 日 4 回、/24 または /48 の
  ネットワークごとに 1 日 100 回まで、間隔は 5 分以上。ゲートウェイが同時に処理するのは少数で、1 回は最長 10 分です。
  ダウンロードはすべて記録され（`directory_downloaded`、拒否は `directory_download_refused`）、アカウントやネットワークが
  その日の回数を使い切ると警告が出ます。**リスク**：LDAP アドレス帳接続パスワードが漏れると、それを入手した人はこの回数内で
  一覧全体をダウンロードできます。検索だけにする場合は「メールソフトによるアドレス帳全体のダウンロードを許可する」をオフに
  します。心当たりのない場所で使われたパスワードは取り消してください。
- **データの最小化**：管理者が選んだドメインと項目だけが Zimbra から出ます。表示グループでつながない限り、ほかのドメインの
  ユーザーは互いに見えません。公開していないドメインのアドレスは拒否し、紛らわしい名前は管理者に確認を求めます。
- **安全弁**：一度に多くの項目を削除・追加するプッシュや AD インポートは、管理者が確認するまで保留されます。ソースに問題が
  あっても、アドレス帳が空になったり偽の項目であふれたりしません。
- **AD エクスポートツール**：読み取り専用で、許可された項目だけを読みます。スナップショットはツール自身の鍵で署名し（使い捨ての
  登録コードで登録）、インポートの受け口は指定した IP アドレスからだけ受け付け、プロキシ経由のリクエストは拒否します。
- **ゲートウェイのホストの強化**：専用ユーザー、既定のポート 50636 では capability なし（1024 未満のポートを選んだ場合だけ
  `CAP_NET_BIND_SERVICE`）、`ProtectSystem=strict`、`NoNewPrivileges`、
  システムコールのフィルター、メモリと CPU の上限、`/opt/zimbra` は見えません。データディレクトリは 700、SQLite ファイルは 600。
  管理画面はありません。
- **インストーラー**：パッケージの SHA-256 を確認し、root 以外が書き込めるパッケージディレクトリを拒否し、`/opt/zimbra/conf` には
  `zimbra` ユーザーとして書き込みます。
- **管理者の操作**（設定、取り消し、確認、登録、証明書、緊急モード）は `audit.log`（`cmd=JtZbrDirAdmin`）に、変更前後の値とともに
  記録されます。秘密情報は含みません。

各リリースは独立したセキュリティレビューを受け、公開前に Zimbra サーバーにインストールして検証しています。問題の報告は
[SECURITY](../../SECURITY_ja.md) を参照してください。

## ログ

| 場所 | 内容 |
|---|---|
| `/opt/zimbra/log/audit.log` | ゲートウェイのサインイン：`cmd=Auth; account=...; protocol=jt-zbr-dir; device=...; ip=...;`、失敗時は `error=...`（メールソフトが受け取るエラーはすべて同じ）。管理者の操作 `cmd=JtZbrDirAdmin`、ユーザーの操作 `cmd=JtZbrDir` |
| `/opt/zimbra/log/mailbox.log` | イベント、プッシュ、インポート、アラートごとに 1 行の要約 |
| 管理コンソール > ログと稼働状態 | 絞り込みできるゲートウェイと Zimbra 側のイベント（例：「アドレス帳のダウンロード」）。統計は「グラフ」 |
| ゲートウェイのホスト | `journalctl -u jt-zbr-dir-gw`（イベントごとに `key=value` 形式で 1 行） |
| Linux 版 AD エクスポートツール | `journalctl -u jt-zbr-dir-adexport` |
| Windows 版 AD エクスポートツール | イベント ビューアー、Application、ソース `jt-zbr-dir-adexport` |

イベントは約 1 分以内に Zimbra に届きます。Zimbra からゲートウェイに接続できない間、ゲートウェイはイベントを最大 7 日間保持
します。外部からの値（ユーザー名、デバイス名）は、制御文字を除いて長さを制限してから書き込みます。

## トラブルシューティング

### Modern Web クライアント：Zimbra 10.1.23 で Modern zimlet がどれも動かない

Zimbra 10.1.23 では Modern Web クライアントが Modern UI 5.0.0 になります。Zimbra 自身の古い Modern zimlet の一部
（`zimbra-zimlet-nextcloud`、`zm-x-zimlet-undosend`、`zimbra-zimlet-webex`、`zimbra-zimlet-eml-export`、
`zimbra-zimlet-anyframe`）はこのバージョンで起動に失敗します。サーバーはすべての Modern zimlet を 1 つのバンドルとして
読み込むため、そのとき Modern zimlet は**どれも**起動しません（jt-zbr-dir も、Zimbra 自身の 5.x 用 zimlet も）。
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
行ってから、ユーザーに Web クライアントを再読み込みしてもらいます。

### Thunderbird

- アドレス帳やメール作成中に名前を入力して検索します。管理者がダウンロードを許可している場合（既定）、アドレス帳の
  「プロパティ」の「オフライン」タブで「今すぐダウンロード」をクリックすると、オフライン用のコピーを保持できます。回数の制限は
  zimlet の「設定方法」タブに表示されます。許可されていない場合、「今すぐダウンロード」は意図的に失敗します（複製の失敗）。
  拒否されたダウンロードは、理由とともにユーザーの「利用履歴」タブに表示されます。
- ゲートウェイの証明書が自己署名など信頼されていない場合、最初の検索でパスワードを尋ねた後に**セキュリティ例外の追加**が
  表示されます。証明書を確認して、もう一度検索してください。コンピューターが信頼する証明書を使えば表示されません（ゲートウェイが
  メールソフトに信頼される証明書、たとえば Zimbra の商用証明書を使っている場合、zimlet の「設定方法」タブはこの手順を省きます）。
- ゲートウェイは新しい接続のサインインを 60 秒間待ちます。パスワードの入力と証明書の確認にそれ以上かかった場合は、
  もう一度検索してください。

### ユーザーが LDAP アドレス帳接続パスワードを作成できない

- ユーザーの COS またはアカウントで zimlet（`jt_zbr_dir`、Modern Web クライアントには `jt_zbr_dir_modern` も）が有効で、
  ユーザーのドメインが公開されている（設定 > 公開するデータ）必要があります。
- ユーザー本人が Web クライアントにサインインする必要があります。管理コンソールの「メールを表示」で開いたメールボックスでは
  作成できません。
- GAL で非表示のアカウントは、「GAL で非表示のアカウントもパスワードを作成してサインインできる」がオンのときだけ作成できます
  （設定 > アドレス帳パスワード）。サインインには完全なメールアドレスを使います。

## 制限事項

- Outlook ではアドレス帳全体を一覧できません（VLV 非対応）。検索して使います。Thunderbird で一覧を閲覧できるのは
  オフライン用のコピーだけです（管理者がダウンロードを許可している場合の「今すぐダウンロード」）。オンラインでは検索します。
- Outlook と Thunderbird は OU ツリーを表示しません。OU のパスは各項目の DN に含まれます。
- Outlook の入力中の自動補完は Outlook 自身のキャッシュを使い、LDAP は検索しません。LDAP はアドレス帳の検索と「名前の確認」で
  使われます。
- 国（GeoIP）による判定はありません。
- Zimbra が外部ディレクトリ（AD）で認証している場合、自分で決めたパスワードがメールボックスのパスワードと同じかどうかは確認
  できないため、zimlet で注意を表示します。このようなアカウントでのパスワード作成前の再認証は、Zimbra の通常のサインインを
  経由します。

## ソースからのビルド

開発時のみ必要です。`build.sh` は `dist/pkg/` とその `SHA256SUMS` を作ります（Go で静的なゲートウェイと Linux 版エクスポート
ツール、JDK 17 と Zimbra サーバーから `extension/lib-compile/` にコピーした jar で拡張、Python 3 で zimlet）。`release.sh` は
それを元に `dist/release/` にリリース用ファイル（パッケージ、インストーラー、Windows 版エクスポートツールのスクリプト、
SHA256SUMS）を作ります。

`extension/lib-compile/` に必要な jar（Zimbra 10.1 サーバーの `/opt/zimbra/lib/jars/` からコピー。Zimbra サーバー上では
`extension/build.sh` がそのフォルダーを直接使います）：`zimbrastore.jar`, `zimbracommon.jar`, `zimbraclient.jar`, `zimbrasoap.jar`, `json.jar`, `bcprov-jdk15on-1.64.jar`, `mail-1.4.7.jar`, `javax.servlet-api-3.1.0.jar`, `guava-28.1-jre.jar`, `commons-lang-2.6.jar`, `log4j-api-2.17.1.jar`, `log4j-core-2.17.1.jar`。

## ライセンス

[GNU Affero General Public License v3.0](../../LICENSE)（AGPL-3.0-only）。

## 免責事項

このプロジェクトは Synacor, Inc.（Zimbra）、Microsoft、Samba プロジェクト、Univention GmbH、Mozilla とは関係がなく、承認も受けて
いません。名称はそれぞれの所有者の商標です。ご利用は自己責任で、まず本番以外の環境でテストしてください。
