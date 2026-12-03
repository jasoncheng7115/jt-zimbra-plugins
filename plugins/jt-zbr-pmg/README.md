# jt-zbr-pmg v0.4.7

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Part of [jt-zimbra-plugins](../../README.md).

Integrates **Proxmox Mail Gateway (PMG)** into the **Zimbra Classic web client**. Users manage their own spam
quarantine, see why a message was scored the way it was, and trust or block senders — without leaving Zimbra and
without logging in to PMG a second time.

## Features

- **"Proxmox MG" tab** — the native PMG quarantine page, embedded in Zimbra with single sign-on.
  - No second login. PMG's quarantine authentication can stay on `ldap`, so spam-report mails carry no login tickets.
  - Loads in the background right after Zimbra login, so the tab opens instantly; a progress screen is shown while signing in.
  - PMG follows the Zimbra UI language (English, Traditional Chinese, Japanese) and light/dark appearance.
  - The tab shows how many new messages arrived in the quarantine since it was last opened.
- **Verdict bar in the reading pane** — for mail that passed through PMG: spam score and level, SPF result,
  sending server, PMG subject tags, and an expandable list of every rule that fired.
- **Trust / block senders** — add a sender or a whole domain to the user's own PMG welcomelist or blocklist from
  the verdict bar, from the message list context menu (**Proxmox MG ▸**), or by dragging mail onto the
  "Proxmox MG" item in the Zimlets panel.
- **User interface in three languages**: English, 繁體中文, 日本語.

## Screenshots

**The "Proxmox MG" tab: the user's own PMG quarantine, already signed in**

![The "Proxmox MG" tab: the user's own PMG quarantine, already signed in](docs/screenshots/quarantine-tab-en.png)

**Verdict bar of a clean message, with Trust / Block / Block domain**

![Verdict bar of a clean message, with Trust / Block / Block domain](docs/screenshots/verdict-clean-en.png)

**Verdict bar of a suspicious message, with the rule details expanded**

![Verdict bar of a suspicious message, with the rule details expanded](docs/screenshots/verdict-details-en.png)

**Message list context menu → Proxmox MG**

![Message list context menu → Proxmox MG](docs/screenshots/context-menu-en.png)


## How it works

```
Browser ─▶ Zimbra extension   POST /service/extension/jt-zbr-pmg   (Zimbra session + CSRF token)
             │
             ├─ mutual TLS ─▶ PMG :8008  jt-zbr-pmg  → quser ticket for the logged-in user, or a one-time SSO code
             │
             └─ PMG REST API :8006 with the user's own ticket → quarantine count, welcomelist / blocklist
iframe ─▶ PMG :8007 /sso?c=<one-time code> → PMG sets its login cookie → native quarantine page, already signed in
```

The integration never has more rights in PMG than the user: it can only create quarantine-user (`quser`)
tickets, and all list and quarantine operations use the user's own ticket through PMG's REST API.

## Requirements

| Component | Version |
|---|---|
| Zimbra Collaboration | 10.1 (Classic web client). Tested with 10.1.21 Open Source Edition. |
| Proxmox Mail Gateway | 9.x. Tested with 9.1.4. |

- PMG must have an **LDAP profile** pointing to the Zimbra LDAP server, and users must be in PMG's LDAP cache
  (the same requirement as PMG's own LDAP quarantine login).
- The PMG domains must be **relay domains** in PMG.
- Browsers must reach Zimbra and PMG under the **same site** (for example `mail.example.com` and
  `pmg.example.com`), so the PMG login cookie works inside the Zimbra page.

### Network

| From | To | Port | Purpose |
|---|---|---|---|
| Zimbra mailbox server | PMG | 8008/tcp | integration API (mutual TLS) |
| Zimbra mailbox server | PMG | 8006/tcp | PMG REST API |
| Browsers | PMG | 8007/tcp | one-time SSO redirect |
| Browsers | PMG | 8006/tcp | PMG quarantine page |

## Installation

Two commands per host — download the installer, run it. The installer detects whether it runs on PMG or on Zimbra,
downloads the pre-built package of the same version and checks its SHA-256 before installing anything.
Run as **root**. Examples: Zimbra `mail.example.com` (192.0.2.10), PMG `pmg.example.com`.

**1. On the PMG host**
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v0.4.7/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --zimbra 192.0.2.10
```
It installs the PMG component, runs `jt-zbr-pmg check` (see [Prerequisites on PMG](#prerequisites-on-pmg)) and prints
the exact command for step 2, including a one-time token (valid for one hour).

**2. On the Zimbra server** — paste the command printed in step 1, for example:
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v0.4.7/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --pmg pmg.example.com --token <token> --all-cos
```
It creates this server's key (the private key never leaves the server), registers it on PMG with the token, installs
the extension and the zimlet, enables the zimlet for every COS (or only `--cos <name>`), and asks before restarting
mailboxd (webmail, IMAP and ActiveSync stop for one to two minutes).

**3. Users** see the **Proxmox MG** tab after reloading the web client with **F5 / Ctrl+R / Cmd+R** (or logging out
and in). A forced reload (Ctrl+Shift+R) may show the old page.

Options: `--clients <cidr,...>` (PMG: networks allowed to use the browser sign-in, default the private ranges),
`--url <quarantine-url>` (PMG), `--cos <name>` (repeatable), `--yes` (restart without asking), `--no-restart`,
`--package <file>` (install from a downloaded package, e.g. without internet access). `--help` shows all options.

### Why the installer adds a header to PMG

The verdict bar in Zimbra shows what PMG decided about a message. PMG can write that information into the message
header (PMG's default rule **Modify Header** writes it as `X-SPAM-LEVEL`), and the zimlet reads it from there.

Many Zimbra servers run their own antispam as well (amavis with SpamAssassin, enabled by default). Before amavis adds
its own spam headers, it **removes every existing `X-Spam-*` header** of the message — including PMG's `X-SPAM-LEVEL`.
On such a server the information is gone and no verdict bar can be shown.

Therefore the installer adds one more action to PMG's **Modify Header** rule: it writes the same information again as
`X-PMG-Spam-Info`, a name amavis does not touch. This only adds a header; it does not change how PMG filters,
quarantines or delivers mail. Without that rule, PMG adds no spam information at all, so the installer then creates a
small inbound rule that only adds this header. To do it yourself instead, run the installer with `--no-header`; you can
add it later with `jt-zbr-pmg add-header` or remove the action in the PMG GUI (Mail Filter → Rules). Only mail received
after the header was added shows the verdict bar.

### Prerequisites on PMG

`jt-zbr-pmg check` (run by the installer, and any time later) verifies them and tells you how to fix a problem:

| Check | Why |
|---|---|
| An LDAP profile for the Zimbra LDAP server; users in PMG's LDAP cache | users are resolved like PMG's own LDAP quarantine login. New users appear after PMG's next LDAP sync (`pmgsh create /config/ldap/<profile>/sync`) |
| Relay domains | only accounts of PMG relay domains can sign in |
| An active inbound rule that adds the header `X-PMG-Spam-Info` — the installer adds it to PMG's default rule **Modify Header** (`jt-zbr-pmg add-header`; skip with `--no-header`) | the verdict bar is shown only for mail that carries PMG's spam info. PMG's default `X-SPAM-LEVEL` is not enough when the Zimbra server runs its own antispam (amavis): amavis removes all `X-Spam-*` headers |
| SPF checks enabled | the verdict bar shows the `Received-SPF` result |

The verdict bar appears for mail that **passed through PMG** after the header was added: mail from outside, and
mail released from the quarantine. Internal mail and sent mail have no PMG header and show no bar.

## Upgrade

Run the installer of the new version on both hosts — PMG first, then every Zimbra server. No token is needed:
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v<new-version>/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh
```
Configuration, keys and the COS selection are kept. mailboxd is restarted (after asking) only if the extension changed.

## Uninstall

On every Zimbra server first, then on the PMG host:
```
bash jt-zbr-pmg-install.sh --uninstall           # add --purge to delete configuration and keys as well
```
On Zimbra this removes the zimlet (from every COS) and the extension, de-registers the server's key on PMG and asks
before restarting mailboxd. On PMG it removes the program and its systemd units; PMG's own configuration is unchanged.

## Configuration

### PMG: `/etc/jt-zbr-pmg/jt-zbr-pmg.conf`

| Key | Default | Meaning |
|---|---|---|
| `sso_port` | `8007` | browser SSO port |
| `sso_allow` | — | client networks allowed to use the SSO port (IPv4 CIDRs) |
| `api_port` | `8008` | integration API port (mutual TLS) |
| `api_allow` | — | Zimbra servers allowed to call the API (IPv4 CIDRs) |
| `redirect_url` | — | PMG quarantine URL the browser is sent to, e.g. `https://pmg.example.com:8006/quarantine` |
| `tls_pem` | `/etc/pmg/pmg-api.pem` | TLS certificate and key (PMG's own, renewed by PMG) |
| `code_ttl` | `30` | lifetime of a one-time SSO code, seconds |
| `rate_ticket` / `rate_sso` | `30` / `10` | per-account requests per minute |
| `rate_rotate` | `5` | key rotations per client per day |
| `rotate_overlap` | `7` | days an old key keeps working after a rotation |
| `max_cert_days` | `400` | longest accepted validity for a rotated client certificate |
| `allowed_domains` | empty | restrict to these domains; empty = all PMG relay domains |

### Zimbra: `/opt/zimbra/conf/jt-zbr-pmg/config.properties`

| Key | Example | Meaning |
|---|---|---|
| `pmg.api.url` | `https://pmg.example.com:8008/api/v1` | integration API |
| `pmg.rest.url` | `https://pmg.example.com:8006/api2/json` | PMG REST API |
| `sso.baseUrl` | `https://pmg.example.com:8007/sso` | browser SSO endpoint |
| `pmg.timeoutMs` | `10000` | request timeout |
| `client.keystore` / `client.passwordFile` | `/opt/zimbra/conf/jt-zbr-pmg/client.p12` / `.pass` | client key |
| `client.name` | `mail.example.com` | name in newly generated client certificates |
| `client.validityDays` / `client.rotateDaysBefore` | `365` / `30` | client certificate lifetime and when to rotate it |
| `zimlet.name` | `jt_zbr_pmg` | only accounts with this zimlet enabled may use the integration |

## Security

- **No SSH and no stored passwords** between Zimbra and PMG. The two servers talk over HTTPS with mutual TLS.
- **Client key pinned by fingerprint** on PMG, plus a source-address allow list. No certificate authority is
  involved, so there is no CA key that could be misused.
- **Automatic key rotation**: 30 days before the client certificate expires, the extension creates a new key on the
  Zimbra server and registers it with the current key. PMG accepts the old key for 7 more days.
  Revoke a server at any time with `jt-zbr-pmg revoke <name>`.
- **Least privilege**: only quarantine-user tickets can be issued, only for accounts in PMG relay domains that exist in
  PMG's LDAP cache. PMG's ticket signing key never leaves PMG.
- **Browser**: only ever receives a one-time code that is valid for 30 seconds. Every call to the extension needs a
  valid Zimbra session and CSRF token; delegated (admin "view mail") sessions are refused.
- **Sandbox on PMG**: one short-lived process per connection, no Linux capabilities, read-only file system except
  its own state directories, system call filter.
- **Audit log**: PMG logs every request, refusal, enrolment and key rotation to syslog (tag `jt-zbr-pmg`);
  Zimbra logs to `mailbox.log` (prefix `jt-zbr-pmg:`).

## Limitations

- Zimbra **Classic** web client only. Modern web client support is planned.
- The Zimlets panel item, context menu and verdict bar are Classic UI features.

## Building from source

Only needed for development. `release.sh` builds the release assets into `dist/release/` (package, installer, SHA256SUMS).
It needs JDK 17 and these jars from a Zimbra server (`/opt/zimbra/lib/jars/`) in `extension/lib-compile/` — or run it on a
Zimbra server, where `extension/build.sh` and `zimlet-classic/build.sh` use Zimbra's own JDK and jars:
`zimbrastore.jar`, `zimbracommon.jar`, `zimbrasoap.jar`, `zimbraclient.jar`, `javax.servlet-api-3.1.0.jar`, `json.jar`.
The jars are used for compiling only and are not part of this project.

## License

[GNU Affero General Public License v3.0](../../LICENSE) (AGPL-3.0-only).
The "Proxmox MG" tab and the Zimlets panel item link to this source code, as required by AGPL-3.0 section 13.
If you run a modified version for other users, keep that link pointing to your modified source.

## Disclaimer

This project is not affiliated with or endorsed by Synacor, Inc. (Zimbra) or Proxmox Server Solutions GmbH.
Zimbra and Proxmox are trademarks of their respective owners. Use at your own risk and test in a
non-production environment first.
