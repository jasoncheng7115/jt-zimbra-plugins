# jt-zimbra-plugins

[English](README.md) | [繁體中文](README_zh-TW.md) | **日本語**

**Zimbra Collaboration** 用のプラグイン集です。Web クライアント用の zimlet と、Zimbra を他のシステムと連携させるサーバー extension を収録しています。プラグインごとにフォルダー、ドキュメント、変更履歴、バージョンがあります。

**Web サイト：** [https://jasoncheng7115.github.io/jt-zimbra-plugins/](https://jasoncheng7115.github.io/jt-zimbra-plugins/ja.html) — 全プラグインの紹介、スクリーンショット、インストールコマンド。

## プラグイン一覧

| プラグイン | 説明 | Web クライアント | バージョン |
|---|---|---|---|
| [jt-zbr-pmg](plugins/jt-zbr-pmg/README_ja.md) | Proxmox Mail Gateway 連携：自分の迷惑メール隔離エリアをシングルサインオンで Zimbra 内に表示、閲覧ウィンドウに PMG の判定バーを表示、送信者の信頼/ブロック | Classic・Modern | 1.1.10 |
| [jt-zbr-ai](plugins/jt-zbr-ai/README_ja.md) | AI アシスタント：フィッシング判定（固定ルールとご自身の AI サーバー）、スレッドの要約、翻訳、返信の下書き、自分のメールボックスの AI 検索。自動では送信しません | Classic、Modern | 1.2.8 |
| [jt-zbr-kanban](plugins/jt-zbr-kanban/README_ja.md) | Zimbra タスクのかんばん、ガントチャート、タグ表示：タスクリストが列になり、カードのドラッグで移動・完了、共有リスト、進捗記録、エクスポート。zimlet のみでサーバー拡張なし | Classic、Modern | 1.3.0 |
| [jt-zbr-cal](plugins/jt-zbr-cal/README_ja.md) | 予定とタスクを読みやすい 1 ページに。短い予定が多い日に向いた日表示とリスト表示で、件名の全文、空き時間、重なりを表示し、隣のタスクをその場で完了にできます。zimlet のみ、サーバー拡張なし | Classic、Modern | 1.1.0 |
| [jt-zbr-doc](plugins/jt-zbr-doc/README_ja.md) | オンライン文書：自前の WOPI 文書サーバー（OxOffice Online、Collabora Online、NCODS）で、ブリーフケースとメール添付の Word、Excel、PowerPoint、OpenDocument ファイルを表示・編集。保存のたびにブリーフケースの新しい版になります | Classic、Modern | 1.0.5 |
| [jt-zbr-dir](plugins/jt-zbr-dir/README_ja.md) | LDAPS アドレス帳ゲートウェイ：社外からも Outlook と Thunderbird で、Zimbra からプッシュされる読み取り専用ゲートウェイを通して会社のアドレス帳を検索。専用の LDAP アドレス帳接続パスワードと一括取得を防ぐ制限。Active Directory、Samba AD、UCS からのエクスポートも利用可能 | Classic、Modern | 0.8.6 |
| [jt-zbr-who](plugins/jt-zbr-who/README_ja.md) | ログイン履歴：自分のアカウントがいつ、どこから、どのプログラムで使われたかを時間軸、世界地図、一覧で表示し、新しいログイン元をお知らせ。管理者はサーバー全体を確認可能 | Classic、Modern | 0.10.1 |
| [jt-zbr-dlp](plugins/jt-zbr-dlp/README_ja.md) | 送信の承認：ルールに当てはまる外部宛てのメールは、別の人が承認するまで Zimbra 自身のメールキューで待機。Web クライアント、Outlook、スマートフォンに対応し、中継サーバーは不要 | Classic、Modern | 0.6.0 |
| [jt-zbr-2fa](plugins/jt-zbr-2fa/README_ja.md) | Zimbra オープンソース版の2要素認証：パスワードのあとに認証アプリのコードを入力。IMAP、POP3、SMTP、CalDAV、CardDAV、ActiveSync ではアプリケーションコードを使用 | Classic | 0.9.4 |
| [jt-zbr-sso](plugins/jt-zbr-sso/README_ja.md) | Zimbra オープンソース版のシングルサインオン。OpenID Connect と SAML 2.0 に対応。メールソフトとスマートフォンではアプリケーションコードを使用 | Classic | 0.1.0 |

## 互換性

| プラグイン | Zimbra | 他のシステム |
|---|---|---|
| jt-zbr-pmg | 10.1（動作確認：OSE 10.1.21、NE 10.1.21・10.1.22・10.1.23・Modern UI 5.0.0） | Proxmox Mail Gateway 9.x（9.1.4・9.1.9 で動作確認） |
| jt-zbr-ai | 10.1（テスト済み：OSE 10.1.21、NE 10.1.22・10.1.23・Modern UI 5.0.0） | OpenAI 互換の AI サーバー（テスト済み：Ollama と gemma4:26b） |
| jt-zbr-kanban | 10.1（テスト済み：OSE 10.1.21、NE 10.1.22・10.1.23・Modern UI 5.0.0） | なし |
| jt-zbr-cal | 10.1（テスト済み：OSE 10.1.21、NE 10.1.23・Modern UI 5.0.0） | なし |
| jt-zbr-doc | 10.1（テスト済み：OSE 10.1.21、NE 10.1.22・10.1.23・Modern UI 5.0.0） | WOPI 文書サーバー（テスト済み：OxOffice Online Community 5.0.1、Collabora CODE 26.04、Euro-Office DocumentServer 9.3.8 による NCODS） |
| jt-zbr-dir | 10.1（テスト済み：OSE 10.1.21、NE 10.1.23・Modern UI 5.0.0） | LDAPS 対応メールソフト（Thunderbird 153 ESR でテスト済み、Outlook は未テスト）。任意で Windows Server AD、Samba AD DC、UCS（Windows Server 2016、Samba 4、UCS 5.2 でテスト済み） |
| jt-zbr-who | 10.1（テスト済み：OSE 10.1.21、NE 10.1.23） | 任意：名前は jt-ipam または DNS、場所は jt-ipam または MaxMind GeoLite2 |
| jt-zbr-dlp | 10.1（テスト済み：OSE 10.1.21、NE 10.1.23 はインストールと画面のみ、実際のメールの保留は未テスト） | なし（任意：PDF には poppler-utils、画像には tesseract-ocr パッケージ、AI の確認には OpenAI 互換サーバー） |
| jt-zbr-2fa | 10.1（テスト済み：OSE 10.1.21。NE には2要素認証が内蔵されており、互いに競合するため対象外） | 認証アプリ（TOTP）。任意で Z-Push（Z-Push と同じ要求でテスト済み、実機は未テスト） |
| jt-zbr-sso | 10.1（テスト済み：OSE 10.1.21。NE には SAML シングルサインオンが付属しており、競合する可能性があるため対象外） | OpenID Connect または SAML 2.0 に対応した ID プロバイダー（Keycloak 26 でテスト済み、Microsoft Entra ID は未テスト）。任意で Z-Push |

## リポジトリ構成

```
plugins/<プラグイン>/
├─ README.md、README_zh-TW.md、README_ja.md   プラグインの詳細ドキュメント
├─ CHANGELOG.md、CHANGELOG_zh-TW.md、CHANGELOG_ja.md
├─ zimlet-classic/      Zimbra Classic Web クライアント用 zimlet
├─ zimlet-modern/       Zimbra Modern Web クライアント用 zimlet
├─ extension/           Zimbra サーバー extension（Java）
└─ <システム>/          連携先システムにインストールするコンポーネント（例：pmg/）
```
リリースはプラグインごとに `<プラグイン>-v<バージョン>` 形式でタグ付けします（例：`jt-zbr-pmg-v0.4.7`）。

## 共通事項

- **サーバー extension のビルド** には JDK 17 と、Zimbra サーバー（`/opt/zimbra/lib/jars/`）からコピーしたいくつかの jar が必要です。これらの jar はコンパイル専用で、本リポジトリには含まれません。必要な jar は各プラグインの README に記載しています。
- **zimlet の公開範囲**：`zmzimletctl deploy` は `default` COS で zimlet を有効にします。特定のユーザーから始める場合は、デプロイのたびに `default` から外し、別の COS で有効にしてください：
  ```
  zmprov mc default -zimbraZimletAvailableZimlets +<zimlet>
  zmprov mc <cos> +zimbraZimletAvailableZimlets +<zimlet>
  zmprov fc zimlet
  ```
- サーバー extension のインストールやアップグレードには mailboxd の再起動（`zmmailboxdctl restart`）が必要です。まず本番以外の環境でテストしてください。

## セキュリティ

脆弱性の報告方法は [SECURITY_ja.md](SECURITY_ja.md) を参照してください。

## ライセンス

プラグインに別の記載がない限り、[GNU Affero General Public License v3.0](LICENSE)（AGPL-3.0-only）です。

## 免責事項

本プロジェクトは Synacor, Inc.（Zimbra）および各プラグインの連携先システムのベンダーとは無関係であり、その承認を受けたものではありません。すべての商標は各所有者に帰属します。ご利用は自己責任でお願いします。
