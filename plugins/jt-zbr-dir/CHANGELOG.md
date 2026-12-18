# Changelog — jt-zbr-dir

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 0.1.1

- **Upgrade note: whole address book downloads are turned ON by default, also on an upgraded system.** A signed-in
  Thunderbird may download everyone the user may see, up to 4 times per account and 100 times per /24 or /48 network a
  day, at least 5 minutes apart. To keep search only, untick "Allow mail clients to download the whole address book"
  (Administration Console > jt-zbr-dir > Settings > Whole address book downloads). Details below.
- **Default LDAPS port 50636** (was 636): it does not clash with Zimbra's own LDAP server on 636 (as on Network
  Edition 10.1.23 hosts), and a port above 1024 needs no `CAP_NET_BIND_SERVICE`: the gateway then runs without any
  capability (hardening). Upgrades keep their port: the installer keeps an existing `gw.json`, and a 0.1.0 setting
  without a stored port gets 636 written in (so does a hand-written `gw.json` without `ldaps_listen`). `--pair-local` writes the local gateway's port into the settings.
- **Names in Outlook and Thunderbird**: the published `cn` is now the display name when there is one (Zimbra accounts
  and directory exports), so mail programs no longer show "Given Surname" or an outdated `cn`. DNs do not change.
- **Browse the published address book** (Administration Console): every level of the tree is open at first; the
  details of a person appear in a column beside the list that stays in view (on narrow screens directly under the
  clicked row); Escape or Close closes them; "Left out of the directory" is a collapsed section under the summary
  with its counts in the heading.
- **User zimlet**: inner space around the tab content (Classic dialog and Modern page); the setup values are labelled
  with the field names of the mail programs (Hostname, Bind DN, "Use secure connection (SSL)"), with Outlook's names
  in a hint line; the Outlook and Thunderbird steps are collapsed until opened (Enter and Space work on their headings
  in the Classic dialog). The dialog title is now the zimlet's name, "LDAP address book password", and the texts name
  mail programs in general (for example Outlook, Thunderbird, Apple Mail) instead of only Outlook and Thunderbird.
- **More mail programs in the setup tab**: steps for Apple Mail (macOS Contacts), GNOME Evolution and KDE KMail /
  KAddressBook (documented, not tested with the gateway yet; marked so), and a note on programs that cannot use it
  (Becky! Internet Mail: no SSL for LDAP; Mailspring: no LDAP address books).
- **Thunderbird filters**: a substrings filter without parts (`(cn=**)`, sent for an empty search term) and empty
  `(&)` / `(|)` are no longer refused as malformed; they are answered like other "list everything" filters. A refused
  malformed or unsupported filter is logged with its shape (operators and attribute names, no values).
- **Whole address book downloads** (Settings > "Allow mail clients to download the whole address book", **on by
  default, also after an upgrade**): Thunderbird's "Download Now" (address book Properties, Offline tab) now keeps an
  offline copy of everyone the user may see (same domains and published fields as a search; accounts that may only
  sign in are never included), streamed entry by entry in one answer (Thunderbird 153 sends no paging control). Only
  the search Thunderbird sends for this counts (one objectClass term, no attribute list, no size limit); other "list
  everything" searches, such as an empty search term, are answered as before and use nothing up. One download at a
  time per account and per network.
  Searching keeps the minimum term and the 50-result limit. Downloads have their own limits: 4 per account and 100 per
  /24 or /48 network a day, 5 minutes apart (adjustable), a few at a time and 10 minutes each. Every download is logged
  (`directory_downloaded`; refusals `directory_download_refused`; an account or network using up its downloads raises
  a warning) and appears on the user's Recent use tab; new chart and log filter "Address book downloads". Risk: a
  leaked LDAP address book password lets someone download the list up to these limits; turn the setting off to allow
  searching only (then such requests are refused as before). The zimlet's Setup tab says which applies. A gateway
  older than 0.1.1 keeps refusing downloads (the policy is pushed without the new keys, and the Overview warns).

## 0.1.0

First public version: the company address book in Outlook and Thunderbird over LDAPS, through a separate read-only
gateway that Zimbra pushes to.

- **Gateway `jt-zbr-dir-gw`** (Go, one static program, systemd service): read-only LDAPS server (bind, search, unbind,
  abandon, root DSE); LDAPS only, no port 389 and no StartTLS. Runs on a separate host (mode A, recommended) or on the
  Zimbra host (mode B).
- **Push only**: the Zimbra extension pushes the published entries and the password hashes over TLS 1.3 with pinned
  certificates on both sides and signed, numbered requests; it also fetches the gateway's events and statistics every
  minute. The gateway does not connect to Zimbra or AD and holds no Zimbra or AD credentials.
- **LDAP address book passwords**, separate from the mailbox password: up to 3 per user, one per device; generated
  (24 characters, shown once) or chosen by the user under complexity rules; the Zimbra password is asked again before a
  password is created; expiry (365 days by default); revocation takes effect at once, including open connections.
- **User zimlet** for the Classic web client (Zimlets panel) and the Modern web client (Integrations): password list,
  create and revoke, setup steps for Outlook and Thunderbird, sign-ins of the last 30 days. Only for users who signed in
  themselves (not for a mailbox opened with "View Mail" from the Administration Console).
- **Administration Console page**: overview with status lights and alerts, charts, settings (published domains and
  fields with a preview, visibility groups, exclusions, limits, security, password rules, safety valve, mail notices),
  users and passwords, **browse the published address book**, AD export tools, logs and health, LDAPS certificate
  (CSR from the gateway, upload of the signed certificate).
- **Anti-harvest**: no "list everything" filters, a minimum search term, at most 50 results per search, daily quotas per
  account and per IP address; unpublished fields cannot be searched.
- **Accounts hidden from the GAL** can still create LDAP address book passwords, sign in and search others, but
  searches and reads (theirs included) do not return them; the administrator can turn this off (on by default).
- Thunderbird's quick search and autocomplete work: an inner part of an address term is matched in the part before the
  "@" only, so a domain cannot be listed. A connection may wait 60 seconds for its first sign-in (Thunderbird asks for
  the password after connecting). Thunderbird 153's default search (about 110 requested attributes, base scope from
  an address book made in the Account Hub) is answered.
- **Sign-in protection**: anonymous, empty-password and SASL binds refused; the same error and the same work for every
  failure; failed sign-ins block the IP address for a while and slow the account down without locking it; emergency
  mode.
- **AD export tools**: Windows Server AD (PowerShell, gMSA, no stored password), Samba AD DC and Univention Corporate
  Server (Linux exporter); OU tree and people, read-only, signed snapshots, one-time enrolment codes; safety valve for
  large changes.
- **Logs**: gateway sign-ins in Zimbra's `audit.log` (`protocol=jt-zbr-dir`), administrator actions
  (`cmd=JtZbrDirAdmin`), summaries in `mailbox.log`; mail notices to users and alert mails to administrators.
- Several mailbox servers: one push server; the others forward the zimlet requests to it.
- One installer for the Zimbra side, the gateway (`--gateway`, `--gateway --local`) and the Linux AD exporter
  (`--adexport`); it checks the package's SHA-256. The Zimbra side needs a mailboxd restart.
- Tested on Zimbra OSE 10.1.21 and Zimbra NE 10.1.23 (Ubuntu 22.04; Classic and Modern zimlets, Modern UI 5.0.0), with
  Thunderbird 153 ESR; exporters tested with Windows Server 2016, Samba 4 AD DC and UCS 5.2. Outlook has not been tested yet.
- Three languages: English, Traditional Chinese, Japanese.
