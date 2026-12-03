# jt-zbr-pmg v0.4.5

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

**Verdict bar of a suspicious message, with the rule details expanded**

![Verdict bar of a suspicious message, with the rule details expanded](docs/screenshots/verdict-details-en.png)

**Verdict bar of a clean message, with Trust / Block / Block domain**

![Verdict bar of a clean message, with Trust / Block / Block domain](docs/screenshots/verdict-clean-en.png)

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
| Build host | JDK 17, `zip`, and the Zimbra jars listed under [Build](#build). |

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

## Build

1. Copy these jars from a Zimbra server (`/opt/zimbra/lib/jars/`) into `extension/lib-compile/`.
   They are used for compiling only and are **not** part of this project:
   `zimbrastore.jar`, `zimbracommon.jar`, `zimbrasoap.jar`, `zimbraclient.jar`, `javax.servlet-api-3.1.0.jar`, `json.jar`.
2. Build:
   ```
   extension/build.sh     # → dist/jt-zbr-pmg.jar
   zimlet-classic/build.sh   # → dist/jt_zbr_pmg.zip
   ```

## Installation

The examples use `mail.example.com` (Zimbra, 192.0.2.10) and `pmg.example.com` (PMG, 192.0.2.20).

### 1. PMG

Run as root on the PMG host:
```
cd pmg && ./install.sh
```
This installs exactly four files and changes nothing in PMG's own configuration:

| File | Purpose |
|---|---|
| `/usr/local/sbin/jt-zbr-pmg` | the program (started per connection) and the admin command `jt-zbr-pmg enroll / list / revoke` |
| `/etc/systemd/system/jt-zbr-pmg.socket` | listens on 8007 and 8008 |
| `/etc/systemd/system/jt-zbr-pmg@.service` | per-connection service with a strict systemd sandbox |
| `/etc/jt-zbr-pmg/jt-zbr-pmg.conf` | settings (see [Configuration](#configuration)) |

Edit `/etc/jt-zbr-pmg/jt-zbr-pmg.conf`: set `api_allow` to the Zimbra server's address, `sso_allow` to your
client networks, and `redirect_url` to your PMG quarantine URL. Nothing is allowed until these are set.

### 2. Zimbra client key

Run as root on the Zimbra mailbox server; the private key is created there and never leaves it:
```
extension/client-keygen.sh mail.example.com
```
Copy **only** the printed certificate `/opt/zimbra/conf/jt-zbr-pmg/client.pem` to the PMG host and enrol it:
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
Edit `/opt/zimbra/conf/jt-zbr-pmg/config.properties` (PMG URLs, `client.name`), then restart mailboxd:
```
su - zimbra -c "zmmailboxdctl restart"
```

### 4. Zimlet

```
su - zimbra -c "zmzimletctl deploy /path/to/jt_zbr_pmg.zip"
```
`zmzimletctl deploy` enables the zimlet in the `default` COS. To roll it out to selected users only:
```
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +jt_zbr_pmg"
su - zimbra -c "zmprov mc <cos> +zimbraZimletAvailableZimlets +jt_zbr_pmg"
su - zimbra -c "zmprov fc zimlet"
```
The extension refuses requests from accounts that do not have the zimlet enabled.

## Upgrade

- **PMG**: run `pmg/install.sh` again. Your configuration file and enrolled keys are kept.
- **Extension**: replace the jar and restart mailboxd. Configuration changes are picked up without a restart.
- **Zimlet**: deploy the new zip with `zmzimletctl deploy`, then repeat the COS commands above
  (deploying enables the zimlet in the `default` COS again).

## Uninstall

- Zimbra: `zmzimletctl undeploy jt_zbr_pmg`, remove `/opt/zimbra/lib/ext/jt-zbr-pmg/` and restart mailboxd.
- PMG: `pmg/uninstall.sh`. `/etc/jt-zbr-pmg/` and `/var/lib/jt-zbr-pmg/` are kept; remove them if no longer needed.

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

## License

[GNU Affero General Public License v3.0](../../LICENSE) (AGPL-3.0-only).
The "Proxmox MG" tab and the Zimlets panel item link to this source code, as required by AGPL-3.0 section 13.
If you run a modified version for other users, keep that link pointing to your modified source.

## Disclaimer

This project is not affiliated with or endorsed by Synacor, Inc. (Zimbra) or Proxmox Server Solutions GmbH.
Zimbra and Proxmox are trademarks of their respective owners. Use at your own risk and test in a
non-production environment first.
