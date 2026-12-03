# Changelog — jt-zbr-pmg

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 0.4.5 — first public release

### Proxmox MG tab (Classic web client)
- The user's own native PMG spam quarantine inside Zimbra, with single sign-on (no second login).
- Works with PMG quarantine authentication set to `ldap`; no login tickets in spam-report mails.
- Loads in the background after Zimbra login; progress screen while signing in; retry on errors.
- PMG follows the Zimbra UI language (English, Traditional Chinese, Japanese) and skin brightness.
- Count of new quarantined messages on the tab.
- Zimbra's left column is hidden on the tab; Reload and Source code buttons in the toolbar.

### Reading pane
- PMG verdict bar: spam score and level, SPF result, sending server, PMG subject tags,
  expandable list of all rules that fired.
- Trust sender, block sender, block sender domain; buttons collapse to icons when the pane is narrow.

### Other entry points
- Message list context menu **Proxmox MG ▸** (trust / block sender or domain, several messages at once).
- "Proxmox MG" item in the Zimlets panel: open the quarantine, reload, source code; drop mail on it to block the sender.

### Server side
- Zimbra extension with a JSON API for the zimlet (Zimbra session + CSRF token required).
- PMG component: a single socket-activated program, sandboxed by systemd, no resident daemon, no extra users.
- Server-to-server API with mutual TLS; client key generated on the Zimbra server, pinned by fingerprint on PMG,
  rotated automatically before it expires.
- Welcomelist / blocklist changes and quarantine counts use PMG's REST API with the user's own ticket.
