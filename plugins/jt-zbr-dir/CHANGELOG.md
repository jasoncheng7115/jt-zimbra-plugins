# Changelog — jt-zbr-dir

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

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
