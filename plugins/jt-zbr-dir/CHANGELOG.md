# Changelog — jt-zbr-dir

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 0.8.6

- Modern web client: the three tabs of the page look as intended again. A rule of the web client had turned them into wide boxes.
- When a closed or locked account tries to use the address book page with a session that is still open, this is now recorded, not only refused.
  It appears in the log of the plugin.
- The extension changed, so mailboxd needs a restart (the installer handles it).

## 0.8.5

- Security: after the password of an account is changed, sessions from before are refused here at once, as in the rest of Zimbra.
- The extension changed, so mailboxd needs a restart (the installer handles it).

## 0.8.4

- Classic web client: less empty space around the page in Preferences; the tables use the whole width.

## 0.8.3

- Classic web client: the LDAP address book passwords are now a page in **Preferences**. Until now they were in the Zimlets
  panel at the bottom left of Mail; that entry is gone.

## 0.8.2

- Refused-password list: one entry removed (other checks unchanged).

## 0.8.1

- **Gateway: users from new networks are no longer kept out by one known address** (low, availability). A newcomer
  from a network with a recent successful sign-in could take the slot of an unsigned connection from an unknown
  network at any age, and the gateway preferred connections still in their TLS handshake. One such address (a NAT
  or CGNAT neighbour of any user is enough) that opened and dropped bare TCP connections while the unsigned slots
  were taken kept every user from a new network out: in a test with a 100 ms handshake, 0 of 10 such users signed in
  (10 of 10 now). Now an unsigned connection younger than 0.5 seconds goes only when no older one can, and older idle
  connections go first, as before. From one known address (IPv4) or /64 network (IPv6), at most 10 such young
  connections a minute are taken by newcomers that do not sign in afterwards; a newcomer that signs in is not
  counted. Returning users who sign in are admitted however often they connect, also while a flood keeps every
  unsigned slot young.
- **Gateway: a refused or finished download no longer answers the next one with "busy"**: the download slot and the
  "download in progress" mark of the person and network are now given back before the answer is written. Before, a
  mail program that asked again right after the answer could get "server busy" (code 51, "download in progress")
  instead of the real answer, for example the interval or limit refusal.
- **Administration Console**: the code that reads and writes the settings by path ("limits.max_results") checks each
  key right before it is used, in the form that code scanning recognises (CodeQL `js/prototype-polluting-assignment`,
  closed as a false positive in 0.8.0). The behaviour is unchanged: keys that reach an object's prototype
  (`__proto__`, `constructor`, `prototype`) are skipped and only own properties are read.
- **Installer: program files and the extension jar are replaced in one step**: the extension jar, the gateway program
  and the Linux AD exporter program are copied to a temporary file in the same directory with their final mode and
  owner and then renamed over the old file. The final path holds either the complete old file or the complete new
  one, never a missing or half-written file, also when the installation is interrupted (the temporary file is then
  removed). A running process, such as a mailboxd that is not restarted yet, keeps reading its old file. A directory
  in place of one of these files stops the installation.
- **Upgrade**: the installer restarts the gateway (new binary) and redeploys the administration zimlet. The Zimbra
  extension's code did not change, but its jar carries the new version number, so the installer replaces it and
  restarts mailboxd as in every upgrade (it asks first).

## 0.8.0

- **Upgrade note (from 0.1.x): downloads of the whole address book are now off by default and are turned off on
  upgrade; turn them on in Settings if you want them.** 0.1.1 and 0.1.2 allowed them by default. The upgrade turns
  "Allow mail clients to download the whole address book" off once (Administration Console > jt-zbr-dir > Settings >
  Whole address book downloads), saves the settings with the next revision and logs it as a settings change by
  `upgrade` (`admin_settings_saved`, key `download`). Turned on again afterwards, it stays on. Thunderbird's "Download
  Now" fails while it is off; searching is not affected. A gateway without a pushed setting does not allow downloads.
- **Upgrade note (from 0.1.x): CJK names are published surname first.** When a person's surname (`sn`) and given name (`givenName`)
  are both Chinese, Japanese or Korean, the published `cn` and `displayName` are now surname + given name without a
  space (for example `sn` 鄭, `givenName` 大王 and the display name "大王 鄭" written by UCS: "鄭大王"). This is the
  default of the new setting "Surname first for CJK names" (Administration Console > jt-zbr-dir > Settings > Published
  data), also on an upgraded system; untick it to keep the names as before. It applies to Zimbra accounts (GAL) and to
  people exported from Windows Server AD, Samba AD and UCS.
  - A name part counts as CJK when every character other than spaces is Han (with the compatibility and extension
    blocks), Hiragana, Katakana (also half-width) or Hangul; "・" or "·" may appear inside a Japanese name.
  - The name is changed only when there is no display name, or the display name is just the two parts written another
    way ("given surname", "givensurname", "surname given", after trimming and collapsing spaces, the ideographic space
    U+3000 included). A display name with anything else, such as a department or an English name, is kept as it is.
    Western, mixed and single-part names do not change.
  - It happens before the look-alike check, sorting, the tree and the admin console's browser; DNs do not change, and
    `sn` and `givenName` are published as they come.
- **Thunderbird usage tips** (from a real test with Thunderbird 153 on macOS) in the zimlet's Setup tab and the
  README: the address book's Properties have no password field (the password is asked at the first search); the Bind
  DN must be the full email address (empty means anonymous, which the gateway refuses); compose autocomplete must be
  turned on (Settings > Composition > Addressing > "Directory Server"; the Traditional Chinese labels are now the ones
  Thunderbird shows: 「設定」>「編輯」>「地址」), one LDAP directory per account, reopen the compose window; "typed >> Name
  <address>" means the address matched; a contact count of 0 is normal for an online LDAP address book; browsing the
  whole address book through the offline copy (Download Now, then go offline; download again to refresh); removing an
  old security exception after the gateway switched to a trusted certificate; the shortest search term (taken from
  the settings).
- **Alert and notice mail with a name-checked SMTP connection**: the plugin's mail now requires the SMTP server's
  certificate to name the host when SSL or STARTTLS is used. When it does not (common with STARTTLS to `localhost`, an
  IP address or an internal name), the mail is sent once more through Zimbra's own mail settings unchanged, the way
  Zimbra sends its own mail, so notices keep arriving; the Administration Console then shows the warning "SMTP
  certificate does not name the host" (`smtp_tls_name`, at most one event in 6 hours) with how to fix it.
- **Gateway downloads off until a 0.8.0 policy arrives**: the gateway takes `allow_download` only from a policy that
  carries `download_policy` 2 (sent by the 0.8.0 Zimbra side), so a policy stored by 0.1.x keeps downloads off from
  the moment the upgraded gateway starts. With a Zimbra side older than 0.8.0 the gateway does not allow downloads.
- **Documentation of the protections**: the README Security section and the web page describe the protection
  against password guessing in full, with the default numbers (failure answers, IP blocking and how it grows, no
  account lockout, notices and alerts, signs of a stolen password, emergency mode, slow connections); the web page's
  feature cards link to the matching security details. Emergency mode is now described as it works: only addresses
  (IPv6: /64 networks) with a successful sign-in in the last 30 days can connect (the Administration Console texts
  said it refused every new sign-in).
- **Screenshots**: the pictures of the Classic web client, the Administration Console and Thunderbird were taken again
  with 0.8.0, with fictional people, departments, job titles, companies and phone numbers in each language (English
  names in the English pictures, Japanese names in the Japanese ones), surname first for Chinese and Japanese names.
- **Security hardening** (findings of GitHub code scanning):
  - Password rules: the leading and trailing non-letters of a chosen password are now trimmed with a linear loop
    instead of two regular expressions that took quadratic time on a long run of digits or symbols, and a password
    longer than 128 characters is refused at once, before any other rule runs. Before, a signed-in user could make
    one request cost about 0.1 to 0.3 seconds of CPU (low).
  - Files: every file name that is not a constant (exporter key ids, event days, usage files) is checked and kept
    inside its directory, and the extension writes only under `/opt/zimbra/conf/jt-zbr-dir`.
  - Alert and notice mail: when the SMTP connection uses SSL or STARTTLS, the server certificate must name the host.
  - Administration Console page: settings paths cannot reach an object's prototype.
  - The gateway address set by the administrator and the certificate pin used instead of host-name checks stay as
    designed; the code now explains them.

## 0.1.2

- **Upgrade note: with the gateway on the Zimbra host (mode B), the LDAPS port switches to Zimbra's own SSL
  certificate** as soon as Zimbra has a commercial certificate deployed with `zmcertmgr`. This is the default of the new
  "LDAPS certificate" setting in mode B, also on an upgraded system. Mail programs then see Zimbra's certificate (no
  security exception when the computers trust it); the LDAPS host name the users entered must be one of its names. To
  keep the gateway's own certificate, choose "The gateway's own certificate" (Administration Console > jt-zbr-dir >
  Settings > Shown to users > LDAPS certificate). A gateway on another host (mode A) keeps its own certificate. Upgrade
  the gateway as well: a gateway older than 0.1.2 cannot take Zimbra's certificate (the Overview warns).
- **The gateway's LDAPS certificate can be Zimbra's certificate** and follows it when it is renewed or replaced, so
  there is one certificate to manage. The Zimbra extension reads the deployed commercial certificate
  (`/opt/zimbra/ssl/zimbra/commercial/`), checks it (unencrypted RSA 2048 to 8192 bits or ECDSA key that matches the
  certificate, a currently valid server certificate that is not self-signed and that Zimbra's services use, the chain
  put in order, size limits) and sends it with its key over the existing signed push channel when it differs from the
  gateway's (checked every minute; "Check and push now" in the Health tab). The gateway checks it again, keeps it in
  its data directory (`zimbra.pem`, 0600, its own user) and swaps it in without a restart; open connections keep the
  certificate they started with. A refused certificate leaves the current one in place and raises an alert. With only
  Zimbra's self-signed certificate, or after choosing the gateway's own certificate again, the gateway goes back to its
  own certificate and removes its copy of Zimbra's key. The gateway still cannot read `/opt/zimbra`.
- **Key copy warning for a gateway on another host** (mode A): choosing Zimbra's certificate there copies the private
  key of Zimbra's certificate (often a wildcard certificate) to that host, where a compromise would leak it. The
  setting shows a warning and asks again before saving; a dedicated certificate stays the default and recommendation.
- **Health tab**: the certificate in use (Zimbra's or the gateway's own, subject, names, issuer, expiry, trusted by
  mail programs or not, fingerprint), Zimbra's certificate as found, the last push and its result. The certificate
  request and upload are shown while the gateway's own certificate is in use. Existing expiry alerts apply; new alerts
  for a failed push, an unusable Zimbra certificate and a gateway that is too old. New events `cert_zimbra_pushed`,
  `cert_gateway_restored`, `cert_push_failed`, `cert_rejected` (gateway), `cert_zimbra_unusable`, `cert_push_repeated`,
  `admin_cert_sync`. Zimbra's certificate is used only when it names the LDAPS host name users are given (otherwise an
  alert). The key is read only to push it and only to the gateway address and pin the settings had when it was read;
  it is not written to any log; buffers that hold it are zeroed after use (best effort); the gateway service runs
  without core dumps (`LimitCORE=0`) and removes leftover temporary files and, while its own certificate is chosen, any
  copy of Zimbra's key at start. Before re-pairing or retiring a gateway, choose its own certificate (or uninstall it).
  "On the Zimbra host" is decided by the gateway address (`127.0.0.1` or `::1`): a tunnel to a remote gateway looks
  local, so choose the gateway's own certificate there by hand.
- **User zimlet Setup tab**: when the gateway uses a certificate that mail programs trust (a public CA, valid, covering
  the LDAPS host name), the steps leave out the "security exception" and "trust the self-signed certificate first"
  hints (Thunderbird, Apple Mail, KMail).
- Documentation: the Thunderbird setup screenshots show port 50636.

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
