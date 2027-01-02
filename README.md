# jt-zimbra-plugins

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Plugins for **Zimbra Collaboration**: zimlets for the web client and server extensions that connect Zimbra
with other systems. Every plugin has its own folder, documentation, changelog and version.

**Website:** [https://jasoncheng7115.github.io/jt-zimbra-plugins/](https://jasoncheng7115.github.io/jt-zimbra-plugins/) — overview of every plugin, screenshots, install commands.

## Plugins

| Plugin | Description | Web client | Version |
|---|---|---|---|
| [jt-zbr-pmg](plugins/jt-zbr-pmg/README.md) | Proxmox Mail Gateway integration: the user's own spam quarantine inside Zimbra with single sign-on, a PMG verdict bar in the reading pane, trust / block senders | Classic, Modern | 1.1.10 |
| [jt-zbr-ai](plugins/jt-zbr-ai/README.md) | AI assistant: is this mail phishing (fixed checks plus your own AI server), thread summary, translation, reply draft, AI search of your own mailbox — not sent automatically | Classic, Modern | 1.2.8 |
| [jt-zbr-kanban](plugins/jt-zbr-kanban/README.md) | Kanban board, Gantt chart and Tags view for Zimbra Tasks: task lists as columns, drag a card to move or complete a task, shared lists, progress log, export — zimlet only, no server extension | Classic, Modern | 1.3.0 |
| [jt-zbr-cal](plugins/jt-zbr-cal/README.md) | Appointments and tasks together on one readable page, for days with many short appointments: day and list view with full subjects, gaps and overlaps, tasks to tick off next to them — zimlet only, no server extension | Classic, Modern | 1.1.0 |
| [jt-zbr-doc](plugins/jt-zbr-doc/README.md) | Online documents: view and edit Word, Excel, PowerPoint and OpenDocument files from the Briefcase and mail attachments on your own WOPI document server (OxOffice Online, Collabora Online or NCODS); every save is a new Briefcase revision | Classic, Modern | 1.0.5 |
| [jt-zbr-dir](plugins/jt-zbr-dir/README.md) | LDAPS address book gateway: Outlook and Thunderbird search the company address book outside the office network through a read-only gateway that Zimbra pushes to, with separate LDAP address book passwords and anti-harvest limits; optional Active Directory, Samba AD and UCS export | Classic, Modern | 0.8.6 |
| [jt-zbr-who](plugins/jt-zbr-who/README.md) | Sign-in history: every user sees where, when and with which program the account was used, on a time axis, a world map and as a list, with a notice about new sources; the administrator sees the whole server | Classic, Modern | 0.10.0 |
| [jt-zbr-dlp](plugins/jt-zbr-dlp/README.md) | Approval of outgoing mail: mail to recipients outside that fits a rule waits in Zimbra's own mail queue until another person approves it; for the web client, Outlook and phones, no relay host needed | Classic, Modern | 0.5.0 |
| [jt-zbr-2fa](plugins/jt-zbr-2fa/README.md) | Two-factor login for Zimbra Open Source Edition: a code from an authenticator app after the password; application codes for IMAP, POP3, SMTP, CalDAV, CardDAV and ActiveSync | Classic | 0.9.4 |
| [jt-zbr-sso](plugins/jt-zbr-sso/README.md) | Single sign-on for Zimbra Open Source Edition with OpenID Connect or SAML 2.0; application codes for mail programs and phones | Classic | 0.1.0 |

## Compatibility

| Plugin | Zimbra | Other systems |
|---|---|---|
| jt-zbr-pmg | 10.1 (tested: OSE 10.1.21; NE 10.1.21, 10.1.22 and 10.1.23 with Modern UI 5.0.0) | Proxmox Mail Gateway 9.x (tested 9.1.4 and 9.1.9) |
| jt-zbr-ai | 10.1 (tested: OSE 10.1.21; NE 10.1.22 and 10.1.23 with Modern UI 5.0.0) | an OpenAI-compatible AI server (tested: Ollama with gemma4:26b) |
| jt-zbr-kanban | 10.1 (tested: OSE 10.1.21; NE 10.1.22 and 10.1.23 with Modern UI 5.0.0) | none |
| jt-zbr-cal | 10.1 (tested: OSE 10.1.21; NE 10.1.23 with Modern UI 5.0.0) | none |
| jt-zbr-doc | 10.1 (tested: OSE 10.1.21; NE 10.1.22 and 10.1.23 with Modern UI 5.0.0) | a WOPI document server (tested OxOffice Online Community 5.0.1, Collabora CODE 26.04, NCODS with Euro-Office DocumentServer 9.3.8) |
| jt-zbr-dir | 10.1 (tested: OSE 10.1.21; NE 10.1.23 with Modern UI 5.0.0) | LDAPS mail programs (tested Thunderbird 153 ESR; Outlook not tested yet); optional Windows Server AD, Samba AD DC, UCS (tested Windows Server 2016, Samba 4, UCS 5.2) |
| jt-zbr-who | 10.1 (tested: OSE 10.1.21, NE 10.1.23) | optional: jt-ipam or DNS for names, jt-ipam or MaxMind GeoLite2 for places |
| jt-zbr-dlp | 10.1 (tested: OSE 10.1.21; NE 10.1.23 installation and pages, holding mail not yet) | none (optional: packages poppler-utils for PDF files and tesseract-ocr for pictures, an OpenAI-compatible AI server) |
| jt-zbr-2fa | 10.1 (tested: OSE 10.1.21; not offered for NE, which has two-factor login built in; the two would conflict) | an authenticator app (TOTP); optional Z-Push (tested with the requests Z-Push sends, not with a real phone) |
| jt-zbr-sso | 10.1 (tested: OSE 10.1.21; not offered for NE, which comes with SAML single sign-on; the two could conflict) | an identity provider with OpenID Connect or SAML 2.0 (tested Keycloak 26; Microsoft Entra ID not tested yet); optional Z-Push |

## Repository layout

```
plugins/<plugin>/
├─ README.md, README_zh-TW.md, README_ja.md   full documentation of the plugin
├─ CHANGELOG.md, CHANGELOG_zh-TW.md, CHANGELOG_ja.md
├─ zimlet-classic/      zimlet for the Zimbra Classic web client
├─ zimlet-modern/       zimlet for the Zimbra Modern web client
├─ extension/           Zimbra server extension (Java)
└─ <system>/            component installed on the other system, e.g. pmg/
```
Releases are tagged per plugin as `<plugin>-v<version>`, for example `jt-zbr-pmg-v0.4.7`.

## Common notes

- **Building server extensions** needs JDK 17 and a few jars copied from a Zimbra server
  (`/opt/zimbra/lib/jars/`). Those jars are only used for compiling and are not part of this repository;
  each plugin's README lists them.
- **Rolling out zimlets**: `zmzimletctl deploy` enables a zimlet in the `default` COS. To start with selected users,
  remove it from `default` and enable it in another COS after every deploy:
  ```
  zmprov mc default -zimbraZimletAvailableZimlets +<zimlet>
  zmprov mc <cos> +zimbraZimletAvailableZimlets +<zimlet>
  zmprov fc zimlet
  ```
- Installing or upgrading a server extension requires restarting mailboxd (`zmmailboxdctl restart`).
  Test in a non-production environment first.

## Security

See [SECURITY.md](SECURITY.md) for how to report a vulnerability.

## License

[GNU Affero General Public License v3.0](LICENSE) (AGPL-3.0-only), unless a plugin states otherwise.

## Disclaimer

This project is not affiliated with or endorsed by Synacor, Inc. (Zimbra) or the vendors of the systems the plugins
connect to. All trademarks belong to their respective owners. Use at your own risk.
