# jt-zbr-pmg v1.1.10

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Part of [jt-zimbra-plugins](../../README.md).

**Website:** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-pmg/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-pmg/) — features, screenshots and install commands.

Integrates **Proxmox Mail Gateway (PMG)** into the **Zimbra web client, Classic and Modern**. Users manage their own spam
quarantine, see why a message was scored the way it was, and trust or block senders — without leaving Zimbra and
without logging in to PMG a second time.

## Features

- **"Proxmox MG" tab** — the native PMG quarantine page, embedded in Zimbra with single sign-on.
  - No second login. PMG's quarantine authentication can stay on `ldap`, so spam-report mails carry no login tickets.
  - Loads in the background right after Zimbra login, so the tab opens instantly; a progress screen is shown while signing in.
  - **PMG opens in the user's language and theme automatically**: the Zimbra UI language (English, Traditional Chinese,
    Japanese) and the light or dark appearance are passed to PMG; in the Modern web client PMG also switches when the user
    changes light / dark.
  - The tab shows how many new messages arrived in the quarantine since it was last opened.
  - Signing out of Zimbra signs out of PMG as well (also when the browser tab is closed or reloaded).
- **Verdict bar in the reading pane** — for mail that passed through PMG: spam level (with the score from "suspicious" up; where clean, suspicious and spam
  begin follows PMG's active rules), SPF result,
  sending server (its name only; a click opens the whole delivery path: for each hop the sending host, reverse DNS, IP,
  receiving host, protocol, time and delay), PMG subject tags, and
  an expandable list of every rule that fired. A message opened in a new window shows it too.
  The bar is shown only for mail that really came through PMG (the first server outside Zimbra that handed it over must
  be PMG) and only when each PMG header is in the message exactly once; a header a sender wrote into the message
  shows no bar.
- **Trust / block senders** — add a sender or a whole domain to the user's own PMG welcomelist or blocklist from
  the verdict bar, from the message list context menu (**Proxmox MG**), or by dragging mail onto the
  "Proxmox MG" item in the Zimlets panel.
  - Every action asks for confirmation first, with "Cancel" focused, so a misclick changes nothing.
  - The verdict bar shows whether the sender or its domain is already trusted or blocked, and the buttons turn into
    **Untrust** / **Unblock**. The dialog says when an address moves from one list to the other.
- **Classic and Modern web client** — one installer for both. In the Modern web client the "Proxmox MG" tab sits next to
  "Mail", the verdict bar is above the message body, and **Proxmox MG** is in the message "more" menu. The Modern part
  is installed only where the Modern web client exists (Network Edition); Open Source Edition gets the Classic part.
- **Administration Console page** (Home > Configure > jt-zbr-pmg, global administrators): a status checklist with the
  fix for every problem, the Zimbra-side settings with a connection test before saving, recent activity (who opened the
  quarantine, who trusted or blocked which sender) and unusual use. PMG's own security settings are shown read only.
- **User interface in three languages**: English, 繁體中文, 日本語.

## Screenshots

### Classic web client

**The "Proxmox MG" tab: the user's own PMG quarantine, already signed in**

![The "Proxmox MG" tab: the user's own PMG quarantine, already signed in](docs/screenshots/quarantine-tab-en.png)

**Verdict bar of a clean message, with Trust / Block / Block domain**

![Verdict bar of a clean message, with Trust / Block / Block domain](docs/screenshots/verdict-clean-en.png)

**Verdict bar with the rule details expanded: PMG scores this fake tax-office notice 0, and the 'possible fraud' tag that a PMG rule added to the subject is shown as well**

![Verdict bar with the rule details expanded: PMG scores this fake tax-office notice 0, and the 'possible fraud' tag that a PMG rule added to the subject is shown as well](docs/screenshots/verdict-details-en.png)

**Message list context menu → Proxmox MG**

![Message list context menu → Proxmox MG](docs/screenshots/context-menu-en.png)

### Modern web client

**Modern web client: the "Proxmox MG" tab next to Mail, already signed in**

![Modern web client: the "Proxmox MG" tab next to Mail, already signed in](docs/screenshots/modern-quarantine-tab-en.png)

**Modern web client: verdict bar above the message body**

![Modern web client: verdict bar above the message body](docs/screenshots/modern-verdict-clean-en.png)

**Modern web client: suspicious message with the rule details expanded**

![Modern web client: suspicious message with the rule details expanded](docs/screenshots/modern-verdict-details-en.png)

**Modern web client: every trust / block asks first**

![Modern web client: every trust / block asks first](docs/screenshots/modern-confirm-en.png)

**Modern web client: trust / block in the message menu**

![Modern web client: trust / block in the message menu](docs/screenshots/modern-menu-en.png)


## How it works

```
Browser ─▶ Zimbra extension   POST /service/extension/jt-zbr-pmg   (Zimbra session + CSRF token)
             │
             ├─ mutual TLS ─▶ PMG :8008  jt-zbr-pmg  → quser ticket for the logged-in user, or a one-time SSO code
             │
             └─ PMG REST API :8006 with the user's own ticket → quarantine count, welcomelist / blocklist
iframe ─▶ PMG :8007 /sso?c=<one-time code> → PMG sets its login cookie → native quarantine page, already signed in
```

The integration has no more rights in PMG than the user: it can only create quarantine-user (`quser`)
tickets, and all list and quarantine operations use the user's own ticket through PMG's REST API.
Each Zimbra server is bound to its own mail domains: PMG signs in users only for addresses in the domains that server
registered (see [Domains of each Zimbra server](#domains-of-each-zimbra-server)).

## Requirements

| Component | Version |
|---|---|
| Zimbra Collaboration | 10.1 (Classic web client; Modern web client on Network Edition). Tested with Open Source Edition (OSE) 10.1.21 and Network Edition (NE) 10.1.21, 10.1.22 and 10.1.23 (Modern UI 5.0.0). |
| Proxmox Mail Gateway | 9.x. Tested with 9.1.4 and 9.1.9. |

- Zimbra may authenticate users itself or against an external **Active Directory / LDAP** server; an LDAP profile in
  PMG is optional. See [Authentication combinations](#authentication-combinations) for what each setup means.
- The PMG domains must be **relay domains** in PMG.
- PMG's HTTPS certificate must be **trusted by the users' browsers** (ACME / Let's Encrypt in the PMG GUI, or a company CA
  deployed to the browsers). The Zimbra server itself does not need that: the installer checks PMG's certificate
  fingerprint (`--pmg-fp`, printed by the PMG installer) and then trusts that certificate or its issuing CA. This also
  works with PMG's default self-signed certificate, which does not even contain PMG's host name.
- Browsers must reach Zimbra and PMG under the **same site** (for example `mail.example.com` and
  `pmg.example.com`), so the PMG login cookie works inside the Zimbra page.

### Network

| From | To | Port | Purpose |
|---|---|---|---|
| Zimbra mailbox server | PMG | 8008/tcp | integration API (mutual TLS) |
| Zimbra mailbox server | PMG | 8006/tcp | PMG REST API |
| Browsers | PMG | 8007/tcp | one-time SSO redirect |
| Browsers | PMG | 8006/tcp | PMG quarantine page |

#### Modern web client on Zimbra 10.1.23: Content Security Policy

Zimbra 10.1.23 sends a Content Security Policy with the Modern web client (global setting `zimbraReverseProxyModernCSP`
= `enforce`, the policy itself in `zimbraReverseProxyModernCSPPolicy`). Its default `frame-src 'self'` blocks the PMG
quarantine page inside the **Proxmox MG** tab; the tab itself and the verdict bar in the reading pane still work. The
Classic web client is not affected. From 1.1.4 the tab detects this and offers an **Open quarantine in a new tab** button
instead (it signs in to PMG on `/service/extension/jt-zbr-pmg/tab`, outside the Modern web client); with the
setting below the quarantine shows inside the tab again.

Add **both** PMG addresses the tab uses to `frame-src`: the one-time sign-in redirect on port 8007 (`sso.baseUrl`) and
the quarantine page on port 8006 (PMG's `redirect_url`). Add the port 8007 address to `connect-src` too, so that leaving
Zimbra also signs out of PMG in that browser. Keep the rest of the policy unchanged. As the zimbra user
(`su - zimbra`):

```
zmprov gcf zimbraReverseProxyModernCSPPolicy               # read the current policy
zmprov mcf zimbraReverseProxyModernCSPPolicy "<policy>"    # set the whole policy with the edited parts
zmproxyctl restart                                         # on every proxy server
```

In the policy only these two parts change; copy every other part as it is:

- `frame-src 'self'` becomes `frame-src 'self' https://pmg.example.com:8007 https://pmg.example.com:8006`
- `connect-src 'self'` becomes `connect-src 'self' https://pmg.example.com:8007`

The policy can also be set per domain (read it with `zmprov gd example.com zimbraReverseProxyModernCSPPolicy`, set it with
`zmprov md example.com zimbraReverseProxyModernCSPPolicy "<policy>"`); a domain that has its own policy needs the same
change. Users reload the web client afterwards. From 1.1.10 the plugin's Status page in the Administration Console warns when an
address is missing.

## Installation

Two commands per host — download the installer, run it. The installer detects whether it runs on PMG or on Zimbra,
downloads the pre-built package of the same version and checks its SHA-256 before installing anything.
Run as **root**. Examples: Zimbra `mail.example.com` (192.0.2.10), PMG `pmg.example.com`.

**1. On the PMG host**
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v1.1.10/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh --zimbra 192.0.2.10
```
It installs the PMG component, runs `jt-zbr-pmg check` (see [Prerequisites on PMG](#prerequisites-on-pmg)) and prints
the exact command for step 2, including a one-time token (valid for one hour).

**2. On the Zimbra server** — paste the command printed in step 1, for example:
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v1.1.10/jt-zbr-pmg-install.sh
printf '%s\n' <token> | bash jt-zbr-pmg-install.sh --pmg pmg.example.com --token - --pmg-fp <fingerprint> --all-cos
```
It checks PMG's certificate against the fingerprint (`--pmg-fp`), creates this server's key (the private key stays
on the server), registers it on PMG with the token together with the server's mail domains, installs
the extension and the zimlet, enables the zimlet for every COS (or only `--cos <name>`), and asks before restarting
mailboxd (webmail, IMAP and ActiveSync stop for one to two minutes).

**3. Users** see the **Proxmox MG** tab after reloading the web client with **F5 / Ctrl+R / Cmd+R** (or logging out
and in). A forced reload (Ctrl+Shift+R) may show the old page. No tab for some accounts: see
[Users do not see the plugin](#users-do-not-see-the-plugin).

Options: `--clients <cidr,...>` (PMG: networks allowed to use the browser sign-in, default the private ranges),
`--url <quarantine-url>` (PMG), `--pmg-fp <sha256>` (Zimbra: PMG certificate fingerprint), `--cos <name>` (repeatable), `--yes` (restart without asking), `--no-restart`,
`--package <file>` (install from a downloaded package, e.g. without internet access), `--no-modern` (Zimbra: Classic web
client only), `--domains <domain,...>` (Zimbra: the domains to register on PMG, see below).
The one-time token is read from standard input only (`--token -`, as in the printed command), so it does not show in the
process list or the shell history.

**Several Zimbra servers**: `--zimbra 192.0.2.10,192.0.2.11` on PMG prints one command, with its own one-time token, for
each server. A server added later: run the PMG installer again with `--zimbra <ip>` (it adds the address and prints a
new command).

### Domains of each Zimbra server

PMG signs a user in only when the address, and the quarantine address it belongs to in PMG's LDAP profile, are in a
PMG relay domain **and** in the domain list of the Zimbra server that asks. The installer sends that list: every
domain of the Zimbra server (`zmprov gad`, alias domains included), or the domains given with
`--domains a.example,b.example`. Every later run of the installer (upgrade, re-run) sends the current list again.

PMG does not simply trust the list. A domain is added with the server's key alone only when PMG itself delivers that
domain's mail to that server's address (PMG GUI → Mail Proxy → Transports, or the default relay) **and** no other
enrolled server has the domain: a route alone does not show who a domain belongs to when servers share an address.
Any other domain needs a one-time token from the PMG administrator, or the admin command; at enrolment the token covers
the domains sent. With a token, a domain that PMG delivers to that server is shared with the servers that have it; a
domain that PMG does not deliver to it is removed from every other server's list. Domains that servers share already
stay shared. A server without a list has no domain (exception: servers enrolled before 1.0, see [Upgrade](#upgrade)).

- **Domain added to Zimbra later**: run on that Zimbra server, as root (no download, no restart):
  ```
  bash jt-zbr-pmg-install.sh --sync-domains
  ```
  Until then its users see "Your mail domain is not registered for this Zimbra server on Proxmox Mail Gateway" in the
  Proxmox MG tab, and `mailbox.log` names the command.
- **A domain that another server has, or that PMG does not deliver to that server** (for example several mailbox servers behind one Zimbra MTA, or a
  transport by host name that resolves to another address) is added only with the administrator's consent: on PMG
  `jt-zbr-pmg token`, then on Zimbra `printf '%s\n' <token> | bash jt-zbr-pmg-install.sh --sync-domains --token -`.
  The installer lists the domains PMG did not accept. Mailbox servers that must share a domain: on PMG
  `jt-zbr-pmg domains <server> add <domain>` (the admin command takes the domain from no other server).
- On PMG, `jt-zbr-pmg domains` shows every list; `jt-zbr-pmg domains <server> set|add|remove <domain,...>` changes one.
  With `domain_sync = token` in `/etc/jt-zbr-pmg/jt-zbr-pmg.conf`, every change of a list needs a token.
- The list only limits sign-ins (quarantine tickets). Which Zimbra servers may connect at all is set by `api_allow` and
  the enrolled keys.

**PMG cluster**: install on the primary node of the cluster — PMG answers quarantine and list calls there. Failover to another node is
not tested yet. `--help` shows all options.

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
| LDAP profile (optional) | merges a user's aliases into one quarantine and lets users open PMG's quarantine directly. See [Authentication combinations](#authentication-combinations) |
| Relay domains | only accounts of PMG relay domains can sign in |
| An active inbound rule that adds the header `X-PMG-Spam-Info` — the installer adds it to PMG's default rule **Modify Header** (`jt-zbr-pmg add-header`; skip with `--no-header`) | the verdict bar is shown only for mail that carries PMG's spam info. PMG's default `X-SPAM-LEVEL` is not enough when the Zimbra server runs its own antispam (amavis): amavis removes all `X-Spam-*` headers |
| SPF checks enabled | the verdict bar shows the `Received-SPF` result |
| A certificate the users' browsers trust (PMG GUI → Certificates: ACME / Let's Encrypt, or your company CA) | browsers open PMG's quarantine page and sign-in redirect in the Proxmox MG tab; with a self-signed certificate they show a certificate error there |

The verdict bar appears for mail that **passed through PMG** after the header was added: mail from outside, and
mail released from the quarantine. Internal mail and sent mail have no PMG header and show no bar.

### Users do not see the plugin

An account can have its own zimlet list (`zimbraZimletAvailableZimlets` set on the account itself, for example in the
Administration Console). Zimbra then uses that list instead of the COS list, so enabling the zimlet for the COS
(`--cos`, `--all-cos`) does not reach that account.
Zimlet names: `jt_zbr_pmg` (Classic web client) and `jt_zbr_pmg_modern` (Modern web client, Network Edition).

**1. Find the accounts that have their own list** and look at the list of one of them:

```
su - zimbra -c "zmprov sa '(zimbraZimletAvailableZimlets=*)'"                    # accounts with their own list
su - zimbra -c "zmprov ga user@example.com zimbraZimletAvailableZimlets"         # the list of one account
```

`zmprov ga` also shows the values inherited from the COS; only the `zmprov sa` search tells which accounts have their
own list. A value `-jt_zbr_pmg` in an account's list means the zimlet was turned off for that account on purpose: do not
just add it. If the user should get it after all, remove that value first (`-zimbraZimletAvailableZimlets -jt_zbr_pmg`,
the same for `-jt_zbr_pmg_modern`).

**2. Add the zimlets for one account.** Only for an account that the `zmprov sa` search above lists: an account without
its own list would get a list with only these values and lose the other zimlets of its COS. The account's other zimlets
stay as they are:

```
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_pmg"
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_pmg_modern"
```

**Resetting the account's list instead** (not needed for this plugin):
`su - zimbra -c "zmprov ma user@example.com zimbraZimletAvailableZimlets ''"` removes the account's own list, so the
account follows its COS list again. It removes **all** of the account's own zimlet choices, including zimlets turned off
for it on purpose (`-name`), so the account then gets every zimlet of its COS. Check the list with `zmprov ga` first and
use it only when that is what you want.

Users see the change after reloading the web client.

### Modern web client: no Modern zimlet starts on Zimbra 10.1.23

Zimbra 10.1.23 moves the Modern web client to Modern UI 5.0.0. Some of Zimbra's own older Modern zimlets
(`zimbra-zimlet-nextcloud`, `zm-x-zimlet-undosend`, `zimbra-zimlet-webex`, `zimbra-zimlet-eml-export`,
`zimbra-zimlet-anyframe`) fail to start there. Because the server loads all Modern zimlets as one bundle, then **no**
Modern zimlet starts: not jt-zbr-pmg's and not Zimbra's own 5.x zimlets either. The Classic web client is not
affected.

Fix: take those zimlets out of the COS (and of accounts that have their own zimlet list) until Zimbra ships builds for
Modern UI 5.x, for example:

```
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-nextcloud -zimbraZimletAvailableZimlets +zm-x-zimlet-undosend"
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-webex -zimbraZimletAvailableZimlets +zimbra-zimlet-eml-export"
su - zimbra -c "zmprov mc default -zimbraZimletAvailableZimlets +zimbra-zimlet-anyframe"
su - zimbra -c "zmprov fc zimlet"
```

Check the list first with `zmprov gc default zimbraZimletAvailableZimlets` (the value may also be written without `+`
or with `!`) and repeat for every COS. Accounts that have their own zimlet list (the `zmprov sa` search above) need the
same with `zmprov ma`, for example `su - zimbra -c "zmprov ma user@example.com -zimbraZimletAvailableZimlets +zimbra-zimlet-nextcloud"`.
Run `zmprov fc zimlet` after the last change and have users reload the web client.

## Authentication combinations

**Does the plugin work when Zimbra signs in with Active Directory or LDAP? Yes.** The plugin does not handle passwords:
once a user is signed in to Zimbra, the plugin knows who it is, whether Zimbra checks the password itself, asks an AD /
LDAP server, or uses preauth / SAML. The only thing you decide is whether **PMG** should also read your user directory
(PMG GUI → Configuration → LDAP):

| Zimbra signs in with | What to set in PMG | Spam to a user's aliases | Opening PMG's quarantine directly |
|---|---|---|---|
| Zimbra's own passwords | **Recommended:** an LDAP profile for Zimbra's directory ([settings](#pmg-ldap-profile-settings)) | in the user's quarantine | with the Zimbra password |
| Your company's AD / LDAP | **Recommended:** an LDAP profile for the same AD / LDAP server ([settings](#pmg-ldap-profile-settings)) | in the user's quarantine (the aliases must be in AD) | with the AD password: one password everywhere |
| either | **Simplest:** nothing | each address has its own quarantine | not possible; the quarantine opens only from Zimbra |

In every case the Proxmox MG tab, the new-mail count and trust / block work.

- *Alias*: another address that delivers to the same mailbox, e.g. `sales@example.com` for a salesperson.
- *Opening PMG directly*: without Zimbra, e.g. from the link in the spam report mail PMG sends every day.

**Two setups to avoid**

- **Zimbra signs in with AD, but PMG reads Zimbra's directory.** When users open PMG directly, the AD password does not
  work, but an old Zimbra password left from before does. If you must use this setup, delete the old passwords:
  `zmprov ma user@example.com userPassword ""` (tested: AD sign-in and the plugin keep working).
- **The same address in two LDAP profiles** (e.g. Zimbra and AD). When users open PMG directly, PMG picks one profile at
  random on each login, so sometimes one password works, sometimes the other. `jt-zbr-pmg check` notes it ([INFO]; normal when accounts exist on more than one Zimbra server).

### Tested combinations

jt-zbr-pmg maps the signed-in Zimbra account like this: if a PMG LDAP profile knows the address, it uses that
account's primary address; otherwise the address itself (`user_lookup = auto`, the default; with `user_lookup = ldap`
addresses that no profile knows are refused).

Tested combinations (Zimbra 10.1.21, PMG 9.1, Samba as Active Directory and as external LDAP server):

| Zimbra authentication | PMG LDAP profile | Proxmox MG tab, count, trust / block | Aliases merged | Direct PMG login (outside Zimbra) |
|---|---|---|---|---|
| Internal | None | Works (quarantine of the account's own address) | No | Not possible |
| Internal | Zimbra LDAP | Works | Yes | Zimbra password |
| External AD / LDAP | None | Works (own address) | No | Not possible |
| External AD / LDAP | The same AD / LDAP | Works | Yes, if the alias is in AD (`proxyAddresses` / `mail`) | AD password |
| External AD / LDAP | The same AD, user has no `mail` attribute there | Works with `user_lookup = auto` (own address); refused with `ldap` | No | Not possible |
| External AD / LDAP | Zimbra LDAP | Works | Yes | ⚠️ The AD password does **not** work, but an **old local Zimbra password** still stored in Zimbra LDAP **does** |
| Any | Zimbra LDAP **and** AD with the same addresses | Works (jt-zbr-pmg uses a fixed order) | Yes | ⚠️ PMG checks the password against a random profile on each login; `jt-zbr-pmg check` notes it ([INFO]) |

PMG's quarantine authentication mode (`ticket`, `ldap`, `ldapticket`) does not affect the plugin; all three were
tested. It also does not stop the LDAP password login through PMG's API.

### PMG LDAP profile settings

**PMG LDAP profile for Zimbra LDAP** — read-only account that cannot read password hashes:

| Field | Value |
|---|---|
| Server / port | the Zimbra LDAP server, 389 (or LDAPS) |
| Base DN | `ou=people,dc=example,dc=com` (the Zimbra domain; one profile per domain) |
| Bind user | `uid=zmpostfix,cn=appaccts,cn=zimbra`; password: `zmlocalconfig -s ldap_postfix_password` on Zimbra |
| Filter | `(&(objectClass=zimbraAccount)(zimbraMailStatus=enabled))` — excludes closed accounts. This account cannot read `zimbraAccountStatus`, so a filter on that attribute finds nobody |
| Account attribute / mail attribute | `uid` / `mail` (holds the primary address and the aliases) |

**PMG LDAP profile for Active Directory**: account attribute `sAMAccountName`, mail attributes `mail, proxyAddresses`,
filter `(objectClass=user)`, an ordinary domain user to bind, Base DN = the users' OU. Domain controllers usually
require LDAPS or StartTLS (mode `ldaps` / `ldap+starttls`).

After adding or changing an LDAP profile, synchronise it (PMG GUI → Configuration → LDAP → Sync) and reload the
filter: `systemctl reload pmg-smtp-filter`. PMG assigns every incoming mail to an account when it arrives, using the
profiles loaded at the filter's last start; mail received earlier stays under its original address.

## Upgrade

Run the installer of the new version on both hosts — PMG first, then every Zimbra server. No token is needed:
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-pmg-v<new-version>/jt-zbr-pmg-install.sh
bash jt-zbr-pmg-install.sh
```
Configuration, keys and the COS selection are kept. mailboxd is restarted (after asking) only if the extension changed.
Each run on a Zimbra server also re-sends its domain list to PMG.

**Upgrading from 0.x to 1.0**
- Upgrade PMG first. The installer replaces the shared socket of 0.x by one socket per port
  (`jt-zbr-pmg-sso.socket` 8007, `jt-zbr-pmg-api.socket` 8008).
- After the upgrade, check `jt-zbr-pmg list` on PMG for servers shown as "legacy" (see below) and give each a list: run
  the installer with `--sync-domains` on that Zimbra server, or `jt-zbr-pmg domains <server> set <domain,...>` on PMG.
- Zimbra servers enrolled with 0.x have no domain list yet. Later versions mark them once as "legacy", when the PMG
  side is upgraded (shown by `jt-zbr-pmg list`, `domains` and `check`); a server enrolled later, or one whose list is
  lost, is not marked and has no domain. Marked servers keep working for every relay domain (PMG writes a
  warning to syslog, and `jt-zbr-pmg check` shows it; `legacy_all_domains = no` turns that off) until the 1.0
  installer runs on them. That run sends the server's domains; PMG accepts the ones it delivers to that server's
  address, and from then on the list applies. Before upgrading the Zimbra servers, check on PMG that every domain is
  routed to its Zimbra server (GUI → Mail Proxy → Transports); for a domain routed elsewhere, run the Zimbra
  installer with a token (`printf '%s\n' <token> | bash jt-zbr-pmg-install.sh --token -`), or add it afterwards with
  `jt-zbr-pmg domains <server> add <domain>`. Then check the result with `jt-zbr-pmg domains`.
- The 1.0 extension needs a mailboxd restart (the installer asks). Until then the verdict bar is not shown, because the
  zimlet asks the extension for PMG's addresses.

## Uninstall

On every Zimbra server first, then on the PMG host:
```
bash jt-zbr-pmg-install.sh --uninstall           # add --purge to delete configuration and keys as well
```
On Zimbra this removes the zimlet (from every COS) and the extension, de-registers the server's key on PMG and asks
before restarting mailboxd. On PMG it removes the program and its systemd units.

Without `--purge` these stay for a later re-install: on Zimbra `/opt/zimbra/conf/jt-zbr-pmg` (settings and key); on PMG
`/etc/jt-zbr-pmg` (settings), `/var/lib/jt-zbr-pmg` (pinned keys and domain lists of Zimbra servers that were not
uninstalled first) and the `X-PMG-Spam-Info` header action in PMG's rules. `--purge` on PMG deletes those as well,
including the header action (and the rule "jt-zbr-pmg Spam Info", if the installer created it); PMG's other
configuration is unchanged.

## Configuration

### Administration Console

Home > Configure > **jt-zbr-pmg** (global administrators only; reload the console after installing). Four tabs:

| Tab | What it shows |
|---|---|
| Status | What this mailbox server sees, each line with its fix: PMG integration API (8008) and REST API (8006) reachable, sign-in port, PMG side version, client certificate (days left, next automatic rotation, lifetime accepted by PMG), the domains PMG signs in for this server and Zimbra domains missing there, PMG's header rule for the verdict bar, SPF, PMG's certificate, classes of service with the zimlet, settings sync. Below: PMG's own settings, read only |
| Settings | The Zimbra-side keys of `config.properties` (table below), checked strictly and tested against PMG before saving |
| Recent activity | The last 200 actions on this server: who signed in to the quarantine, who trusted, blocked, untrusted or unblocked which sender. Never mail content. Kept in memory |
| Unusual use | Refused requests, rate-limit hits, sign-ins PMG refused, refused console calls (also in the system log) |

**Where the settings live.** `config.properties` on each mailbox server stays the file the extension runs from. The
console stores the shared values (PMG URLs, timeout, client certificate lifetime and rotation, `pmg.relays`,
`zimbra.hosts`) in LDAP, like jt-zbr-ai and jt-zbr-doc; every mailbox server with jt-zbr-pmg writes them into its own
file within a minute (as zimbra, atomically, permissions kept) and writes a line to the system log. `zimbra.relays` and
`zimbra.amavisPorts` describe how mail reaches one server and are saved only on the server whose console you use
(open the Administration Console on that server for another one). A value edited in a file by hand stays until the
next save in the console. The client key, its password file and `zimlet.name` cannot be changed in the console.

**PMG's security settings stay on PMG.** Allow lists, rate limits, domain lists, LDAP profiles and keys are changed only
on PMG, as root, with `jt-zbr-pmg` or in `/etc/jt-zbr-pmg/jt-zbr-pmg.conf`. The console shows them through a read-only
call (`/api/v1/status`, mutual TLS, only the calling server's own keys and domains; no secrets), so a Zimbra
administrator cannot loosen PMG's security.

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
| `rate_refused` | `120` | requests refused for the address or its domain that are logged one by one, per Zimbra server and minute; above it, one line says so. They do not count for the account |
| `rate_rotate` | `5` | key rotations per client per day |
| `rotate_overlap` | `7` | days an old key keeps working after a rotation |
| `max_cert_days` | `400` | longest accepted validity for a rotated client certificate |
| `allowed_domains` | empty | restrict to these domains; empty = all PMG relay domains |
| `user_lookup` | `auto` | `auto`: the LDAP account's primary address if a PMG LDAP profile knows the address, otherwise the address itself; `ldap`: LDAP profiles only |
| `ldap_profiles` | empty | LDAP profiles to use, in this order; empty = all enabled profiles, by name |
| `domain_sync` | `auto` | `auto`: a Zimbra server may add a domain with its key when PMG delivers that domain to the server's address and no other server has it; any other domain needs a one-time token. `token`: every change needs a one-time token or the admin command |
| `legacy_all_domains` | `yes` | a server marked "legacy" (enrolled before 1.0, no domain list): `yes` every relay domain until its first list, `no` none. Any other server without a list has none |

After changing `sso_allow` or `api_allow`, run `jt-zbr-pmg apply-allow`: it writes the allow lists into the two
systemd sockets as well (`IPAddressDeny=any` and `IPAddressAllow=`). Inside an LXC container systemd cannot apply them;
there the program's own check and your firewall do this.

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
| `pmg.relays` | empty | addresses PMG delivers mail from (verdict bar check); empty = the host of `pmg.api.url`. Set it for a PMG cluster or when PMG sends from another address |
| `zimbra.hosts` | empty | more host names of Zimbra servers that write `Received` headers (verdict bar check); this server and every Zimbra MTA server are known already |
| `zimbra.relays` | empty | host names of trusted upstream Zimbra MTAs that hand PMG's mail to this server (a Zimbra server that receives its mail through another Zimbra server), as they appear in `Received` headers |
| `zimbra.amavisPorts` | `10026,10032` | Zimbra's amavis ports in `Received` headers; the first one receives mail from outside |

### Command line

Everything the installer sets up can be checked and changed from the command line, as root.

**PMG host**: the program `jt-zbr-pmg` (in `/usr/local/sbin`)

| Command | What it does |
|---|---|
| `jt-zbr-pmg check` | checks the installation: sockets, allow lists, enrolled Zimbra servers with their key validity and domain lists, relay domains, LDAP profiles, the header rule for the verdict bar, TLS certificate, SPF. Exit code 1 when something must be fixed |
| `jt-zbr-pmg list` | enrolled Zimbra servers: name, key fingerprint (SHA-256), valid until, when a previous key stops working, number of domains |
| `jt-zbr-pmg token [--ttl=SECONDS]` | prints a one-time token (default one hour) for enrolling another Zimbra server, or for adding a domain that another server already has; used with the installer's `--token -` |
| `jt-zbr-pmg domains [<server> [set\|add\|remove <domain,...>]]` | shows the domain lists of the enrolled Zimbra servers, or changes one |
| `jt-zbr-pmg revoke <fingerprint\|name>` | removes the key(s) of a Zimbra server (and its domain list when no key is left); that server can no longer call PMG. One-time codes it has not used yet stop working; PMG tickets already issued stay valid until they expire (2 hours) |
| `jt-zbr-pmg apply-allow` | writes `sso_allow` / `api_allow` into the systemd sockets as address filters |
| `jt-zbr-pmg add-header` | adds `X-PMG-Spam-Info` to PMG's active inbound rule that sets `X-SPAM-LEVEL` (or creates a rule); it only adds. Needed when antispam on Zimbra removes `X-Spam-*` headers |
| `jt-zbr-pmg remove-header` | removes what `add-header` created (the installer's `--uninstall --purge` runs it) |
| `jt-zbr-pmg version` | program version |

Every command that changes something is written to syslog (tag `jt-zbr-pmg`).

`/etc/jt-zbr-pmg/jt-zbr-pmg.conf` is read by every connection (systemd starts one short process per connection), so a
change applies from the next request; nothing needs a restart (after changing an allow list, also run
`jt-zbr-pmg apply-allow`). Run `jt-zbr-pmg check` afterwards. The two ports are also set in the systemd socket units,
and the program tells the API port from the SSO port by `api_port`. To change `sso_port` or `api_port`, change the
file and the sockets together:
```
systemctl edit jt-zbr-pmg-sso.socket    # [Socket]  ListenStream=  ListenStream=9007
systemctl edit jt-zbr-pmg-api.socket    # [Socket]  ListenStream=  ListenStream=9008
systemctl restart jt-zbr-pmg-sso.socket jt-zbr-pmg-api.socket
```
and then `sso.baseUrl` and `pmg.api.url` on every Zimbra server.

**Zimbra server**

- `/opt/zimbra/conf/jt-zbr-pmg/config.properties` belongs to the zimbra user; edit it as zimbra, for example
  `su - zimbra -c 'vi /opt/zimbra/conf/jt-zbr-pmg/config.properties'`. The extension re-reads it when the file
  changes; no mailboxd restart.
- Which users get the plugin is set per COS. Run the installer again with `--cos <name>` (repeatable) or `--all-cos`:
  the COS you name replace the earlier selection. Or with `zmprov`:
  ```
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets +jt_zbr_pmg"           # Classic web client
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets +jt_zbr_pmg_modern"    # Modern web client (Network Edition)
  su - zimbra -c "zmprov mc sales -zimbraZimletAvailableZimlets +jt_zbr_pmg"           # remove from the COS: both
  su - zimbra -c "zmprov mc sales -zimbraZimletAvailableZimlets +jt_zbr_pmg_modern"    #   zimlets (or their ! form)
  su - zimbra -c "zmprov mc sales +zimbraZimletAvailableZimlets -jt_zbr_pmg"           # or block it: "-jt_zbr_pmg" revokes both
  ```
  To revoke the plugin, remove **both** zimlets, or set `-jt_zbr_pmg`: the extension signs a user in to PMG when the
  Classic zimlet is enabled (`+` or `!`), or when the Modern zimlet is enabled and the Classic one is not set to `-`.
  The same rules apply to an account's own list. Users see the change after reloading the web client. An account with its own zimlet list does not use the COS list:
  see [Users do not see the plugin](#users-do-not-see-the-plugin).

## Security

- **Firewall**: ports 8007 and 8008 on PMG are for your Zimbra servers and your users' networks only — block them from
  the internet. The program also checks the allow lists itself, but a firewall stops unwanted connections earlier.
- **No SSH and no stored passwords** between Zimbra and PMG. The two servers talk over HTTPS with mutual TLS.
- **Client key pinned by fingerprint** on PMG, plus a source-address allow list. No certificate authority is
  involved, so there is no CA key that could be misused.
- **Automatic key rotation**: 30 days before the client certificate expires, the extension creates a new key on the
  Zimbra server and registers it with the current key. PMG accepts the old key for 7 more days.
  Revoke a server at any time with `jt-zbr-pmg revoke <name>`; a rotation running at the same moment does not bring it
  back.
- **What revoking does not do**: PMG's quarantine tickets are signed, not stored, so PMG cannot take back a single one.
  After a server is revoked or loses a domain, it gets no new tickets and its unused one-time codes are refused, but a
  ticket already issued (also the login cookie of a browser that is signed in) stays valid until it expires, 2 hours
  after it was issued. The Zimbra side drops the tickets it keeps when its settings or key change and when PMG answers
  that the server is not enrolled or the domain is not accepted.
- **Least privilege**: only quarantine-user tickets can be issued, only for addresses in PMG relay domains that are
  also in the domain list of the asking Zimbra server, and only for the account signed in to that server. A Zimbra
  server cannot add a domain that another enrolled server has without a one-time token from the PMG administrator.
  PMG's ticket signing key stays on PMG.
- **Browser**: only ever receives a one-time code that is valid for 30 seconds. Every call to the extension needs a
  valid Zimbra session and CSRF token; delegated (admin "view mail") sessions are refused. Calls that reach PMG are
  limited per account (sign-in 10, others 60 per minute; the page information the zimlets read once per page load 30); request bodies over 4 KB are refused.
- **Signing out**: logging out of Zimbra expires PMG's login cookie in the browser (`POST /logout` on port 8007; a
  plain link cannot sign anyone out).
- **Embedded PMG page**: the frame may run PMG's own scripts, forms, pop-ups and downloads, but cannot navigate the
  Zimbra page.
- **Verdict bar**: shown only for mail that came through PMG. The newest `Received` headers must follow the pattern
  Zimbra writes itself: the LMTP delivery, then the Zimbra MTA's own hops (Postfix from 127.0.0.1, amavis on the ports
  in `zimbra.amavisPorts`, each port once), and right below the inbound amavis hop the hop from PMG's address to a
  Zimbra MTA, or from a trusted upstream Zimbra MTA (`zimbra.relays`) whose own hops then follow the same way.
  `X-PMG-Spam-Info` must be present exactly once (when it is there, `X-SPAM-LEVEL` is not used). Header values are
  shown as text and cut to a fixed length before they are parsed. Not detectable from headers: a message that the
  mailbox owner, or anyone with write access to one of the owner's shared folders, adds directly (IMAP upload,
  import) with copies of such headers; and on a server whose locally sent mail does not pass the inbound amavis
  port, a forged inbound hop below a local submission.
- **Sandbox on PMG**: one short-lived process per connection, no Linux capabilities, read-only file system except
  its own state directories, system call filter; one socket per port with its own connection limits, CPU, memory and
  task limits for all connections together, and (outside LXC containers) the allow lists as systemd address filters.
- **Audit log**: PMG logs every request, refusal, enrolment and key rotation to syslog (tag `jt-zbr-pmg`; above `rate_refused` per minute, refusals only as a summary);
  Zimbra logs to `mailbox.log` (prefix `jt-zbr-pmg:`), and writes settings changes (administrator, values before and
  after) and unusual use to the system log as well (tag `jt-zbr-pmg`).
- **Administration Console page**: admin port only, global administrators only (delegated administrators and
  delegated sessions are refused), CSRF token and marker header, every value checked again on the server; values are
  shown as text only. It cannot change PMG's settings.
- **Signed console settings**: the shared settings are stored in LDAP as the configuration of the admin zimlet, and
  Zimbra's ConfigureZimletRequest lets any delegated administrator replace that configuration past the console page.
  The console therefore signs what it stores (HMAC-SHA256, key derived from `zimbraAuthTokenKey`, which Zimbra returns
  empty to delegated administrators); a mailbox server applies stored settings only with a valid signature and not
  older than the revision it applied, and otherwise keeps its `config.properties` and records the event as unusual
  use (`settings_rejected`, high). Size and nesting of the stored text are limited before it is parsed. Every connection test is written to the system log (`connection_test`).
- **Installer**: checks the package's SHA-256; in zimbra-owned directories it writes only as zimbra and refuses symbolic
  links; the extension directory is owned by root; COS names and domains from LDAP, the host name and the values of
  the settings file are checked before use; for calls to PMG with the server's key, the key and its password are
  read as zimbra into a private root-only temporary directory (the password checked first) and curl runs as root, so
  no secret reaches a zimbra process; server answers are printed without control characters; the one-time token is
  read from standard input only.
- **Checked for every release**: authentication matrix tests on a test trio (Zimbra, PMG, Samba AD: Zimbra's own
  password, external LDAP, AD and PMG LDAP profiles in every combination); XSS tests with hostile mail headers; source
  code scans (Semgrep, SpotBugs with FindSecBugs, ShellCheck, the ES3 syntax check Zimbra's server-side compiler needs);
  a regular-expression stress test; CodeQL on every change on GitHub; an independent security review of every release,
  which is installed and verified on a production server before it is published.

## Limitations

- The Modern web client is part of Zimbra Network Edition; on Open Source Edition only the Classic web client is used.
- Zimbra NE 10.1.23 moves the Modern web client to Modern UI 5.0.0. The Modern part is tested on NE 10.1.23 with
  Modern UI 5.0.0, and Modern UI 4.x (10.1.22) keeps working; the Classic web client is not affected. On 10.1.23 two
  things need an administrator: Zimbra's Content Security Policy blocks the PMG quarantine page inside the Proxmox MG
  tab until both PMG addresses are added to it (see [Modern web client on Zimbra 10.1.23: Content Security Policy](#modern-web-client-on-zimbra-10123-content-security-policy)), and some of Zimbra's own older Modern zimlets stop every
  Modern zimlet from starting (see [Modern web client: no Modern zimlet starts on Zimbra 10.1.23](#modern-web-client-no-modern-zimlet-starts-on-zimbra-10123)).
- The Modern web client has no Zimlets panel, so dragging mail onto "Proxmox MG" is a Classic feature.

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
