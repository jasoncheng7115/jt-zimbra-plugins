# Changelog — jt-zbr-pmg

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 1.1.10

- Administration Console, Status: a warning when the Content Security Policy of the Modern web client lacks the PMG addresses, with what
  has to be added and for which domains. Without them the quarantine does not show inside the tab, or leaving Zimbra does not sign out of PMG.
- The extension changed, so mailboxd needs a restart (the installer handles it).

## 1.1.9

- Security: the extension now accepts a finished login only. While a login is still waiting for the code of the second step, or for a
  new password, its token is refused.
- Security: after the password of an account is changed, sessions from before are refused here at once, as in the rest of Zimbra.
- Security: when an administrator account is closed or locked, a console that is still open can no longer use this page.
- The extension changed, so mailboxd needs a restart (the installer handles it).

## 1.1.8

- Classic web client: when there is new quarantined mail, the tab also changes its colour, as Zimbra does it on the tab Mail for new mail. So far it
  only showed the number. When the tab is in the menu **More**, the menu gets the colour.
- Only the zimlets changed: no change on PMG, and mailboxd is not restarted.

## 1.1.7

- Classic web client: when the window is too narrow for all tabs, the ones without room now go into a menu **More** at the end
  of the row. Until now they were cut off and could not be reached. The open tab always stays visible.
- Only the zimlets changed: no change on PMG, and mailboxd is not restarted.

## 1.1.6

- Modern web client: with the quarantine page open, the **Settings** window of Zimbra was hidden behind it. The page now stays behind the windows and menus of the web client.
- Only the zimlets changed: no change on PMG, and mailboxd is not restarted.

## 1.1.5

Security fixes on the PMG side and in the extension, after an outside source review. As usual, upgrade PMG first, then
every Zimbra server.

- **A Zimbra server without a domain list on PMG now has no domain.** Until now such a server could request sign-ins for
  every relay domain while `legacy_all_domains = yes`, also when its list was missing for another reason than an
  enrolment before 1.0. When the PMG side is upgraded, the servers that have no list at that moment are marked once as
  "legacy" and keep working as before until their first list; `jt-zbr-pmg list`, `domains` and `check` and syslog show
  them. After the upgrade, check `jt-zbr-pmg list` and give each legacy server a list. `legacy_all_domains = no` still
  turns them off.
- Enrolment writes the domain list and the key as one change, the key last; when one of them fails, nothing is changed.
  A domain that a token moves leaves the other servers' lists after that, so an interrupted enrolment leaves it shared.
- A key rotation, a domain sync or a de-registration checks again, together with the change itself, that the calling key
  is still valid: a `revoke` at the same moment wins. State files are replaced in one step, and sign-ins no longer wait
  for a running change.
- **A domain that another enrolled server has is no longer added only because PMG delivers it to the asking server**; it
  needs a one-time token or `jt-zbr-pmg domains <server> add <domain>`. Domains that servers share already stay shared.
- Rate limits: the address and its domain are checked before a request counts for the address, and each Zimbra server
  has its own count per address. Refused requests count for no account, and above `rate_refused`
  (default 120 a minute per server) they are no longer logged one by one.
  The number of files kept for the limits is bounded.
- One-time sign-in codes are bound to the server that got them and are checked again when they are used: a code stops
  working when the server is revoked or loses the domain. The Zimbra side drops the PMG tickets it keeps when its
  settings or key change or PMG no longer accepts the server or the domain. The README now says what revoking cannot do:
  a PMG ticket already issued stays valid until it expires (2 hours).
- The page information the zimlets read is kept for a minute and limited to 30 requests per account and minute.
- Console settings stored in LDAP are checked for size and nesting before they are parsed. Deeply nested content could
  keep the settings page from opening.
- The extension changed, so the installer restarts mailboxd (it asks first; `--yes` restarts without asking).

## 1.1.4

- Modern web client: when the web client's Content Security Policy does not allow the PMG quarantine page inside the
  Proxmox MG tab (Zimbra 10.1.23 and later with the default `frame-src 'self'`), the tab now says so instead of
  showing an empty or broken page, and offers an **Open quarantine in a new tab** button. The new tab opens a small
  page served by the extension outside the Modern web client (`/service/extension/jt-zbr-pmg/tab`, with a strict
  Content Security Policy), which signs in to PMG like the tab does, with a fresh one-time sign-in code. It runs only
  when opened by that button (a one-time hand-off; no code or token in the address), and when the Zimbra session ends
  it signs out of PMG as well. A line for administrators links to the README section on allowing the PMG addresses in `frame-src`, which shows
  the quarantine inside the tab again. When the PMG page neither loads nor is blocked within 30 seconds, the tab offers
  the new tab as well, next to Retry. The Classic web client is not affected.
- The Proxmox MG tab now also works for accounts whose class of service has only the Modern zimlet (until now the
  extension required the Classic zimlet for the sign-in). Sign-in is allowed when the Classic zimlet is enabled
  (`+` or `!`), or the Modern zimlet is enabled and the Classic one is not set to `-`, on the account's own list or
  its COS's, and that zimlet is enabled on the server. To revoke the plugin, remove both zimlets or set `-jt_zbr_pmg`
  (see the README). The installer now handles the `+`, `!` and `-` forms of both zimlets in a COS.
- Installer: the extension, the PMG program (started for every PMG connection) and its systemd units are now replaced
  atomically (written to a temporary file next to them, then renamed over the old one), so nothing ever runs a
  half-written file during an upgrade; a symbolic link in their place is refused.
- The PMG side changes only its version number. As usual, upgrade PMG first, then every Zimbra server.
- The extension changed (the new-tab page), so the installer restarts mailboxd (it asks first; `--yes` restarts without
  asking).

## 1.1.3

- Modern web client: the Modern zimlet now loads on Zimbra 10.1.23 and later (Modern UI 5.0.0). It declared
  compatibility with Modern UI 4.x only, so the Modern UI 5.0.0 server left it out and it did not appear at all; it now
  declares 4.0.0 and newer. Tested on Zimbra Network Edition 10.1.23. The Classic web client is not affected.
- On 10.1.23, some of Zimbra's own older Modern zimlets (zimbra-zimlet-nextcloud, zm-x-zimlet-undosend,
  zimbra-zimlet-webex, zimbra-zimlet-eml-export, zimbra-zimlet-anyframe) fail to start, and because all Modern zimlets
  are loaded together, no Modern zimlet starts while they are enabled. Remove them from the class of service or account
  zimlet list until Zimbra provides updated versions.
- On 10.1.23 Zimbra's Content Security Policy for the Modern web client (`zimbraReverseProxyModernCSPPolicy`, default
  `frame-src 'self'`) blocks the PMG quarantine page inside the Proxmox MG tab (the tab and the verdict bar still work).
  Add both PMG addresses the tab uses to `frame-src`, for example
  `frame-src 'self' https://pmg.example.com:8007 https://pmg.example.com:8006`, keep the rest of the policy and restart
  the proxy (`zmproxyctl restart`); see the README (Requirements, Network). The Classic web client is not affected.
- On Zimbra only the zimlets are updated; mailboxd does not need a restart. The PMG side is unchanged.

## 1.1.2

- The "Proxmox MG" tab now keeps the PMG sign-in valid in the background. After the computer slept, the browser froze
  the tab or the network was down, the PMG sign-in could expire and switching back to the tab showed PMG's login
  window. The zimlet now signs in again in the background (the same single sign-on as the Reload button):
  - after the computer slept or the tab was frozen for 30 minutes or more;
  - when the network comes back after being down for 1 minute or more;
  - every 60 minutes while the tab is not open.
  A failed background sign-in is retried every 30 seconds, up to 5 times; switching to the tab after that tries again.
  The tab is not reloaded while it is open (except after sleep or a network outage). Classic and Modern web clients.
- The PMG side changes only its version number. As usual, upgrade PMG first, then every Zimbra server.
- On Zimbra only the zimlets are updated; mailboxd does not need a restart.

## 1.1.1

- Modern web client: the Modern zimlet is prepared for Zimbra NE 10.1.23, which moves the Modern web client to
  Modern UI 5.0.0 (stricter Content Security Policy, new zimlet tools):
  - when the client lacks an interface the zimlet needs, the zimlet does not load and the rest of the web client keeps working;
  - an error in one of its parts hides only that part instead of breaking the web client;
  - its styles are always added by the zimlet itself, so another zimlet's styles can no longer replace them.
- Compatibility of the Modern part with 10.1.23 is still being tested. Until it is confirmed, keep the Modern UI package
  at 10.1.22 (Zimbra's three-step patch path) or use the Classic web client. The Classic web client does not change.
- Modern web client: the confirmation dialog (block, trust, remove) is now built without HTML markup; the address is
  always shown as plain text. It looks and works as before.
- On the PMG side only the version number changes. As always, upgrade PMG first, then every Zimbra server.
- On Zimbra only the zimlets change; no mailboxd restart is needed.

## 1.1.0

Upgrade PMG first, then every Zimbra server. From this version on, every release upgrades PMG as well, so both sides
have the same version.

- **Administration Console page** (Home > Configure > jt-zbr-pmg, global administrators only, English, 繁體中文, 日本語):
  - **Status**: a checklist of what this mailbox server sees, with the fix for every problem: PMG integration API and
    REST API reachable, sign-in port, PMG side version, client certificate (days left, next automatic rotation, and
    whether PMG accepts its lifetime), the domains PMG signs in for this server (and Zimbra domains missing there),
    PMG's header rule for the verdict bar, SPF, PMG's certificate, LXC firewall note, classes of service with the
    zimlet, and whether the settings saved in the console are applied here. PMG's own security settings (allow lists,
    rate limits, domains, LDAP profiles, keys) are shown read only, with the `jt-zbr-pmg` command that changes them on
    PMG; they cannot be changed from Zimbra.
  - **Settings**: the Zimbra-side keys of config.properties (PMG URLs, timeout, client certificate lifetime and
    rotation, PMG relays, Zimbra host names, upstream Zimbra MTAs, amavis ports). Every value is checked strictly
    (https only with the exact PMG paths, host names or addresses, ports, ranges), and the connection is tested before
    saving; a failing test stops the save unless "Save anyway" is confirmed. Shared values are stored in LDAP and
    every mailbox server writes them into its own config.properties within a minute; upstream MTAs and amavis ports
    apply to the server the console runs on. The file is written as zimbra, atomically, with its permissions kept.
    Who changed what is written to the system log (tag jt-zbr-pmg).
  - **Recent activity**: who signed in to the quarantine and who trusted, blocked, untrusted or unblocked which sender
    (the last 200 actions on this server, kept in memory; only the actions are recorded, not mail content).
  - **Unusual use**: refused requests (no CSRF token, delegated sessions, accounts without the zimlet, malformed
    requests, trusting the own domain), rate-limit hits and sign-ins PMG refused; also in the system log, as in
    jt-zbr-ai and jt-zbr-doc.
- **Console settings are signed**: the shared settings are stored in LDAP as the configuration of the admin zimlet
  jt_zbr_pmg_admin. Zimbra's ConfigureZimletRequest writes that configuration for any delegated administrator, even a
  domain administrator without any granted rights, past the console page (global administrators only). Unsigned, the
  settings would have let a delegated administrator point every mailbox server at their own PMG addresses (quarantine
  sign-in, spoofed verdicts, the enrolment). Found in the security review of 1.1.0 before its release and confirmed on
  a test server; no released version stores these settings.
  - The console signs what it stores (HMAC-SHA256, key derived from zimbraAuthTokenKey, which Zimbra returns empty to
    delegated administrators). A mailbox server applies stored settings only with a valid signature, not a lower
    revision than the one it applied (whatever its id) and, at that revision, the same settings; stored settings that cannot be read are treated the same way; otherwise it keeps its config.properties as it is, records a high-severity event
    (Unusual use and the system log, settings_rejected), and the Status and Settings pages show it. Saving the settings
    page replaces the stored settings with signed ones.
  - Every connection test (test and save in the console) is written to the system log with the administrator and the
    PMG hosts it connected to (connection_test).
  - Each request to PMG is limited as a whole (connection, status line, headers and reply together: the connect
    timeout plus the timeout), and replies are read up to 1 MB; a larger reply stops there, a slower request fails.
  - Writing config.properties: a key added after an entry that ends with a backslash (a value continued on the next
    line) goes on its own line, and a replaced entry loses its continuation lines.
- PMG: new read-only call `/api/v1/status` for the console (mutual TLS, the calling server's own keys and domain list
  only, the allow lists api_allow and sso_allow and the list of allowed domains only as counts, no secrets, 120 calls per hour per
  server). `jt-zbr-pmg check` is unchanged.
- Version shown everywhere: the Zimbra server extension reports the plugin version (the info the web client reads, the "loaded" line in the system log), not the internal number of the extension (for example 0.6.1 with 1.0.3 installed). The installer records the version in /opt/zimbra/conf/jt-zbr-pmg/installed-version on every install and upgrade; the extension reads it again when it changes, so an upgrade without extension changes shows the new version without a mailboxd restart. The installer no longer prints the internal extension number either.
- The server extension changes: mailboxd restarts once.

## 1.0.3

Upgrade the Zimbra servers and PMG (on PMG only the output of `jt-zbr-pmg check` changes).

- Classic web client: in a message opened in its own window the PMG verdict bar has the same background as in the reading pane (a rule of the Zimbra skin made it white).
- `jt-zbr-pmg check`: an address that is in more than one LDAP profile is now reported as [INFO] instead of a warning. This is normal when an account exists on more than one Zimbra server (for example when mail passes one server on its way to another); jt-zbr-pmg reads the profiles in a fixed order, and only PMG's own quarantine login outside Zimbra checks the password against one of the profiles at random.
- No mailboxd restart is needed.

## 1.0.2

Only the Zimbra servers need the upgrade: the extension and the PMG side are unchanged.

- Modern web client: the PMG verdict bar and the jt-zbr-ai bar have the same height (same line height for the buttons
  and tags of both bars).
- Modern web client: the zimlet description starts with the project name, like the Classic one ("jt-zbr-pmg: ...").
- README and Pages: new section "Users do not see the plugin". An account with its own zimlet list
  (`zimbraZimletAvailableZimlets` set on the account itself) does not use the COS list; the section shows how to find
  these accounts and add the zimlets. The one-account `zmprov ma` line was removed from Configuration: on an account
  without its own list it creates a list with only this zimlet, and the account loses the other zimlets of its COS.
- Zimlet update only, no mailboxd restart.

## 1.0.1

Upgrade PMG first, then every Zimbra server. The extension changed: mailboxd needs a restart (the installer asks).

- **Verdict follows PMG's own rules**: where "clean", "suspicious" and "spam" begin, and the explanation, now come from PMG's rule database: its active spam level rules (mark, quarantine, block) that apply to all incoming mail. Read only; PMG's configuration is not changed. Each Zimbra server reads them every 10 minutes. When they cannot be read (for example an older jt-zbr-pmg on PMG), PMG's default levels 3 and 5 are used and the explanation says "PMG defaults".
- **Score shown from "suspicious" up**: the verdict tag shows the spam score, for example "Suspicious 4.2 pts".
- The "Source" button is now "Sent from", with an icon.
- Classic web client: the verdict bar lines up on the right with the jt-zbr-ai bar, and the PMG bar is on top in the main window and in a separate window alike.

## 1.0.0

**Security release — upgrading is recommended.** Upgrade PMG first, then every Zimbra server. The extension changed:
mailboxd is restarted (the installer asks).

- **Security fixes** (found in independent reviews before this release):
  - Installer: a local account with the rights of the `zimbra` user could have made the installer, which runs as root,
    write files of its choice (through the client key's password file). The installer now checks that file's format,
    quotes every value it passes to curl, does not hand secrets to a process of the `zimbra` user, and checks every
    value it reads from Zimbra (host name, settings, domains) before use. The one-time token is read from standard
    input only (`--token -`).
  - The verdict bar is shown only for mail that really came through PMG: the newest `Received` headers must follow the
    pattern Zimbra writes itself and lead to PMG's address; PMG's headers must be present exactly once. A sender can no
    longer make a forged "clean" bar appear. A Zimbra server that receives its mail through another Zimbra server
    lists that one in `zimbra.relays`.
  - Header parsing on hostile input is fast (cut to a fixed length; bounded expressions).
  - Extension: limits per account (sign-in 10, other PMG calls 60 per minute), request bodies over 4 KB refused,
    malformed JSON refused cleanly; trusting the whole own domain is refused.
  - PMG: one socket per port (8007, 8008) with connection limits, CPU / memory / task limits for all connections,
    the allow lists also as systemd address filters (outside LXC), more systemd sandboxing; strict input checks.
- **Each Zimbra server is bound to its own mail domains.** The installer registers the server's domains on PMG; PMG
  signs in users only for addresses in those domains (also when an LDAP alias points to another domain). PMG accepts
  a domain only if it delivers that domain's mail to that server itself, any other domain needs a one-time token.
  After adding a domain to Zimbra: `bash jt-zbr-pmg-install.sh --sync-domains`. Admin: `jt-zbr-pmg domains`.
  Servers enrolled with 0.x keep working for every relay domain until their 1.0 installer run registers the list;
  check on PMG beforehand that each domain is routed to its Zimbra server (Transports).
- **Logging out of Zimbra signs out of PMG** (also when the browser tab is closed or reloaded).
- **Verdict bar on one line**: the verdict and SPF are tags; a click opens a small window with the details (score and
  its meaning; SPF result and the `Received-SPF` text). **Source** opens the delivery path; **Verdict [n]** shows the
  rules. 8 px side margin in every view.
- The embedded PMG page runs sandboxed (PMG's own scripts, forms, pop-ups and downloads work; it cannot navigate the
  Zimbra page).
- `--uninstall --purge` on PMG also removes the `X-PMG-Spam-Info` header action; the documentation lists what stays
  without `--purge`.
- Zimlet description starts with the project name; Traditional Chinese "Collapse" is now 「收合」.
- Classic and Modern web client have the same features.

## 0.8.3

- Delivery path window, rewritten texts: a plain explanation of the hops and how to read the table at the top; column
  names with the technical terms (From (name it gave, HELO), Client IP, reverse DNS); below the table, what the From
  name, client IP and reverse DNS, protocols (ESMTPS, ESMTP, ESMTPSA, LMTP) and delay mean, and which records can be
  forged. Classic and Modern web client.
- Zimlet update only, no mailboxd restart.

## 0.8.2

- The "Details (n rules)" link of the verdict bar is now a bordered button with a chevron, in the button group on the
  right, the same as Expand / Collapse on the jt-zbr-ai bar; when open it reads "Collapse". Classic and Modern web client.
- Proxmox MG tab: mail quarantined after the tab's page was loaded (the count on the tab) did not show until Reload.
  Opening the tab now loads the current list when there is new mail. Classic and Modern web client.
- Modern web client in English: a space after "Sent from:" on the verdict bar.
- README and Pages: rule details and delivery path shown with a fake tax-office notice.
- Zimlet update only, no mailboxd restart.

## 0.8.1

- **Sending server as a host name**: the verdict bar shows the sending server's name only, without the IP. A click opens
  the **whole delivery path**: for each hop the sending host, reverse DNS, IP, receiving host, protocol, time and delay;
  hand-overs inside one server are grey, and the hop that delivered the message to the mail gateway is highlighted.
  Classic and Modern web clients.
- **New window**: a message opened in a new window shows the PMG verdict bar too.
- The bar shrinks to the visible width when the page or the reading pane gets narrower (Zimbra fixes the width of some
  HTML mails).
- **Security**:
  - The installer now writes in the zimbra-owned settings directory (`/opt/zimbra/conf/jt-zbr-pmg`) only as zimbra and
    refuses symbolic links (it wrote as root, so a compromised zimbra account could make an installation overwrite a
    system file through a symbolic link); the extension directory is owned by root; COS names from LDAP are checked
    before use; the PMG address and client name in the settings file are checked.
  - The connection to PMG explicitly uses TLS 1.3 and 1.2 only; the sender check limits length and repetition.
  - The release check runs Semgrep, SpotBugs + FindSecBugs, ShellCheck, an ES3 syntax check and a regular-expression
    stress test.
- The version jumps from 0.5.4 to 0.8.1.

mailboxd needs a restart (new extension; the installer takes care of it).

## 0.5.4

- Modern web client: the quarantine signed in in the background showed "No data" until reloaded (PMG's GUI does
  not load its lists while hidden); it now loads off-screen at a normal size and opens with the mail listed.
- README and Pages: screenshots of the Modern web client.
- Only the zimlets change; no mailboxd restart.

## 0.5.3

**Security** (independent review of the whole plugin; please upgrade):
- Classic web client: a crafted mail header (sending server name) could inject markup into the verdict bar and run
  script in Zimbra (XSS). All values are now encoded for attributes too, and the server name only allows host-name
  characters. Covered by a new test in every release check.
- Installer: the one-time token and the client key password no longer appear on command lines (`--token -` reads the
  token from standard input, as the printed commands now do); PMG's certificate chain must verify against the saved
  anchor (a man in the middle could append his own CA); all option values are checked before use; a local `--package`
  is copied before it is checked.
- PMG component: an enrolled server cannot take over another server's name or key; the SSO link only works inside the
  Zimbra tab (a code sent as a link no longer signs anyone in); a flood of connections no longer stops the service;
  tighter sandbox (no view of other processes and kernel logs, no access to /etc/shadow).
- README: restrict ports 8007 and 8008 at the firewall.

- Modern web client: the confirmation dialog, the notices and the light / dark detection work on the page the user sees
  (the Modern client runs zimlet code in a separate sandbox frame).
- Modern web client: the Proxmox MG tab stays signed in — PMG is signed in in the background after login and kept
  while the user switches tabs, so the tab opens at once instead of signing in each time.
- PMG installer: with several Zimbra servers (`--zimbra ip1,ip2`) it prints one command, with its own one-time token,
  for each server.
- Only the zimlets change; no mailboxd restart. After upgrading, users reload the web client.

## 0.5.2

- Fixed: in the Modern web client the verdict bar lost its styles in 0.5.1. Only the zimlets change; no mailboxd restart.

## 0.5.1

- Fixed: **Untrust / Unblock** failed with "Could not update the PMG list" (the extension removed entries from PMG's
  lists the wrong way).
- Fixed: in the Modern web client the confirmation dialog and the notices did not appear (the Modern client limits zimlet
  styles to the zimlet's own places on the page).
- Classic web client: in the confirmation dialog Enter now means "No", and "No" has the focus.
- The confirm button names the action (Untrust, Unblock).
- Extension 0.5.1 — upgrading restarts mailboxd once. After upgrading, users reload the web client.

## 0.5.0

- **Modern web client** (Zimbra Network Edition): the same features as in the Classic web client.
  - "Proxmox MG" tab next to "Mail": the user's own PMG quarantine, signed in without a second login, with the count of
    new quarantined mail.
  - Verdict bar above the message body, and **Proxmox MG** in the message "more" menu.
  - PMG opens in the user's language, and in light or dark to match Zimbra — also when the user switches while the tab
    is open.
  - Written for the objects the Modern client gives every zimlet: no build tools, no npm packages.
- **One installer for both web clients**: the Modern zimlet is installed only where the Modern web client exists, for
  the same COS as the Classic one; on Open Source Edition the installer says so and installs the Classic part only. Any
  problem with the Modern part is a warning and never stops the installation. New option `--no-modern`.
- **Trust / block asks first**: every trust, block and block-domain action shows a confirmation dialog with "Cancel"
  focused (before, trusting a single sender happened at once).
- **List status**: the verdict bar shows whether the sender or its domain is already trusted or blocked, and the buttons
  turn into **Untrust** / **Unblock** / **Unblock domain**. Trusting an address that is already trusted changes nothing
  and says so; when an address moves from the blocklist to the welcomelist (or back) the dialog says that.
- The plugin version is shown in the tab toolbar, next to "Project website".
- Extension 0.5.0 (new actions: list status, remove from list) — upgrading restarts mailboxd once.

## 0.4.8

- **PMG with a self-signed or company-CA certificate**: the Zimbra server no longer needs Java to trust PMG's
  certificate by itself. The PMG installer prints the certificate's SHA-256 fingerprint in the command for the Zimbra
  server (`--pmg-fp`); the Zimbra installer checks it and then trusts that certificate, or its issuing CA so that renewals
  keep working. Public certificates (Let's Encrypt) work as before.
- `jt-zbr-pmg check` warns when PMG uses a self-signed certificate (users' browsers would show a certificate error in
  the Proxmox MG tab) or when the certificate expires soon.
- The extension also accepts PMG addressed by IP address when the certificate lists that IP.
- PMG's **default self-signed certificate** (CN = short node name, no host names in it) now works: when the trust anchor is
  that exact certificate, the Zimbra server pins it instead of checking the host name. A company-CA anchor is still
  checked against the host name.
- **Zimbra with external AD / LDAP authentication** and **PMG without an LDAP profile** are supported. PMG maps the
  signed-in Zimbra account to its quarantine like this: when a PMG LDAP profile knows the address, that account's primary
  address (aliases merged); otherwise the address itself (`user_lookup = auto`, the default; `ldap` refuses addresses
  no profile knows). See "Authentication combinations" in the README for every tested combination.
- PMG LDAP profiles are tried in a fixed order (by name, or `ldap_profiles`); PMG itself walks them in random order.
- `jt-zbr-pmg check` warns when the same address is in more than one LDAP profile (PMG's own quarantine login then checks
  the password against a random profile), shows how users can open the quarantine outside Zimbra, and warns when a
  CA-issued certificate does not contain PMG's host name.
- Extension 0.4.8 (upgrading restarts mailboxd once).

## 0.4.7

### Installation
- **One-line installer** `jt-zbr-pmg-install.sh` for both hosts: downloads the pre-built release package and verifies
  its SHA-256; nothing has to be built.
- New Zimbra servers are registered on PMG with a **one-time token** (valid one hour) — the PMG installer prints the exact
  command for the Zimbra server.
- Upgrade with the same command; configuration, keys and the COS selection are kept. mailboxd is restarted only when the
  extension itself changed (the extension now has its own version number).
- `--uninstall` (Zimbra servers de-register their own key on PMG) and `--purge`.
- PMG: `jt-zbr-pmg check` verifies the prerequisites and explains how to fix them; `jt-zbr-pmg version`.

### Verdict bar on Zimbra servers with antispam
- Zimbra's own antispam (amavis) removes all `X-Spam-*` headers, including PMG's `X-SPAM-LEVEL`, so the verdict bar
  could not appear on such servers. The installer now adds the header `X-PMG-Spam-Info` to PMG's **Modify Header**
  rule (`jt-zbr-pmg add-header`, skip with `--no-header`); the zimlet reads it first. Only mail received after the
  change shows the bar.

### Other
- Toolbar button **Project website** (with icon) instead of "Source code".
- Rate-limited enrolment attempts are written to the audit log.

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
- Message list context menu **Proxmox MG** (trust / block sender or domain, several messages at once).
- "Proxmox MG" item in the Zimlets panel: open the quarantine, reload, source code; drop mail on it to block the sender.

### Server side
- Zimbra extension with a JSON API for the zimlet (Zimbra session + CSRF token required).
- PMG component: a single socket-activated program, sandboxed by systemd, no resident daemon, no extra users.
- Server-to-server API with mutual TLS; client key generated on the Zimbra server, pinned by fingerprint on PMG,
  rotated automatically before it expires.
- Welcomelist / blocklist changes and quarantine counts use PMG's REST API with the user's own ticket.
