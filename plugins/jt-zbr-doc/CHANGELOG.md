# Changelog — jt-zbr-doc

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 1.0.5

- When a closed or locked account tries to use documents with a session that is still open, this is now recorded, not only refused.
  It appears in the Administration Console under unusual use and in the system log.
- The extension changed, so mailboxd needs a restart (the installer handles it).

## 1.0.4

- Security: the extension now accepts a finished login only. While a login is still waiting for the code of the second step, or for a
  new password, its token is refused.
- Security: after the password of an account is changed, sessions from before are refused here at once, as in the rest of Zimbra.
  A document that is already open in the editor stays open until its access ends (default 10 hours), so that no work is lost.
- Security, only with NCODS as document server: the address of a document is accepted only in the form this plugin gives out.
- Security: when an administrator account is closed or locked, a console that is still open can no longer use this page.
- The extension changed, so mailboxd needs a restart (the installer handles it).

## 1.0.3

- Modern web client: the Briefcase preview on the right shows Word, Excel, PowerPoint and OpenDocument files in the online
  viewer (read only), as the Classic web client already does, older versions included. PDF, pictures, files over the size
  limit and other types keep Zimbra's own preview; it also comes back when a document cannot be opened.
- When files are selected quickly one after the other, only the last one is opened. The previous document is closed first.
- "Edit online" closes the read-only view of the same document first and shows it again when you return to the page.
- When the document server has not answered after 20 seconds, the preview says so and offers the standard preview.
- Requests to the document server: the reading limit of a response is written more clearly. Behaviour is unchanged.
- The extension changed, so mailboxd needs a restart (the installer handles it).

## 1.0.2

**Before upgrading an installation with more than one mailbox server**

- Requests between mailbox servers (documents shared by a user on another server) now need HTTPS, a certificate from an
  authority in the Zimbra trust store, and the server's `zimbraServiceHostname` in that certificate. Where a server has
  `zimbraMailMode` `http`, or a certificate that does not match or is not trusted, **documents on that server can no
  longer be opened from the other servers** until this is corrected. A single mailbox server is not affected.
- To check before upgrading, on every mailbox server as zimbra, for each other one (here `mbox2.example.com`):
  - `zmprov gs mbox2.example.com zimbraMailMode zimbraServiceHostname zimbraMailSSLPort`: the mode must not be `http`;
  - `openssl s_client -connect mbox2.example.com:8443 -verify_hostname mbox2.example.com </dev/null | grep Verif`, with
    the port from the first command, and `-CAfile /opt/zimbra/conf/ca/ca.pem` for Zimbra's own CA: it must report OK.
  - After adding a CA (`zmcertmgr deployca`), restart mailboxd: it reads the trust store only when it starts.
- Upgrade all mailbox servers together, as before.

Changes

- Security: requests between mailbox servers as described above. When one is refused, nothing is sent, the user gets a
  clear message, and `mailbox.log`, the system log and **Unusual use** name the server and the reason.
- Security: stricter rules for locks. Read-only sessions cannot change a lock, and a lock belongs to the document server
  that took it. An editing session whose write permission was withdrawn can still release its own lock.
- NCODS: when the last save of a session meets any conflict, the edit is kept as a separate document next to the file;
  before, only when the file had a newer version.
- Security: discovery and conversion requests connect only to addresses that were checked. The host name in the document
  server's certificate is now compared by another library: a certificate for an IP address whose host name is only in the
  common name (CN), not in the subject alternative names, was accepted before and is refused now. Public certificates and
  certificates with the host name in the subject alternative names are not affected.
- Stored settings that are far too large or too deeply nested are refused before they are read; the last good settings
  stay in use.
- Documentation: how soon a change of settings or permissions takes effect on the other mailbox servers.
- The extension changed, so mailboxd needs a restart (the installer handles it).

## 1.0.1

- Modern web client: the plugin's buttons, panels and messages now follow a light / dark switch of the operating system
  at once when the web client uses the device's theme. Before, they changed only after the page was reloaded (an
  explicit light or dark choice in the web client was already followed). The Classic web client is not affected.
- Installer: the extension and the `jt-zbr-doc-config` command are now replaced atomically (written to a temporary file
  next to them, then renamed over the old one), so mailboxd never sees a half-written jar; a symbolic link in their
  place is refused.
- The extension itself is unchanged, but its version number is new, so the installer restarts mailboxd (it asks first; `--yes` restarts without asking).

## 1.0.0

- First 1.x release: the version number marks the plugin as stable. There are no breaking changes; settings, links
  and installed packages carry over from 0.9.x as before.
- Security hardening: code changes for findings of GitHub code scanning (CodeQL). The address allow list of the document
  servers now computes its network masks from a fixed table and checks the prefix length's lower bound explicitly as
  well, and the methods of the WOPI file-lock table were renamed so they are not mistaken for Java thread locks.
  Behaviour is unchanged; no exploitable issue was found.
- The WOPI lock table now holds at most 20,000 locks at once (was 100,000), to keep the memory it can use small. When it
  is full, a new lock is refused until a lock is released or expires (30 minutes); files already locked can still be
  saved and their locks refreshed.
- The extension changed, so mailboxd needs a restart (the installer handles it).

## 0.9.11

- Modern web client: the Modern zimlet now loads on Zimbra 10.1.23 and later (Modern UI 5.0.0). It declared
  compatibility with Modern UI 4.x only, so the Modern UI 5.0.0 server left it out and it did not appear at all; it now
  declares 4.0.0 and newer. Tested on Zimbra Network Edition 10.1.23. The Classic web client is not affected.
- On 10.1.23, some of Zimbra's own older Modern zimlets (zimbra-zimlet-nextcloud, zm-x-zimlet-undosend,
  zimbra-zimlet-webex, zimbra-zimlet-eml-export, zimbra-zimlet-anyframe) fail to start, and because all Modern zimlets
  are loaded together, no Modern zimlet starts while they are enabled. Remove them from the class of service or account
  zimlet list until Zimbra provides updated versions.
- The extension itself is unchanged, but its version number is new, so the installer restarts mailboxd (it asks first; `--yes` restarts without asking).

## 0.9.10

- Security fix: the document server's source address allow list could be bypassed. Zimbra's web server lets a client
  set the address it reports for a request with a request header, and the WOPI check used that address. A client
  holding a valid access token could make its calls look as if they came from an allowed address (the token and
  proof key checks still applied). The address is now read from the network connection itself; behind Zimbra's
  trusted proxies (`zimbraMailTrustedIP`) the address the proxy added to `X-Forwarded-For` is used, read from the
  right as before. When the connection's address cannot be read, WOPI calls are refused and the mailbox log says so
  once.
- Logs and the **Unusual use** list now record the same address, so a client can no longer choose the address written
  there with a request header.
- The settings calls of the Administration Console now read the port from the connection itself as an extra safeguard
  (no bypass of the previous check is known).
- If a document server's allow list was given the address of Zimbra's own proxy as a workaround, remove it: behind
  the proxy the document server's own address is what counts now.
- Upgrade recommended. Needs a mailboxd restart (the installer handles it).

## 0.9.9

- Modern web client: the Modern zimlet is prepared for Zimbra NE 10.1.23, which moves the Modern web client to
  Modern UI 5.0.0 (stricter Content Security Policy, new zimlet tools):
  - when the client lacks an interface the zimlet needs, the zimlet does not load and the rest of the web client keeps working;
  - an error in one of its parts hides only that part instead of breaking the web client;
  - its styles are always added by the zimlet itself, so another zimlet's styles can no longer replace them.
- Compatibility of the Modern part with 10.1.23 is still being tested. Until it is confirmed, keep the Modern UI package
  at 10.1.22 (Zimbra's three-step patch path) or use the Classic web client. The Classic web client does not change.
- The server extension itself does not change, but it carries the version number: the installer restarts mailboxd once (as with every jt-zbr-doc release).

## 0.9.8

- Opened on a phone (0.9.7: in the web client's own tab), the editor's back or close button (top left in the phone
  layout of Collabora Online and OxOffice Online) closed the document and left an empty page. It now returns to the
  web client. A document opened in a new browser tab closes that tab instead of leaving it empty. Inside a Zimbra tab
  nothing changes.

## 0.9.7

- Modern web client on a phone: **View online** and **Edit online** did nothing on an iPhone. Opening a new tab sent
  the browser there at once and froze the page that should ask the server to open the document, so the request was
  never sent. On a phone the document now opens in the same tab; the browser's Back button returns to the web client.
  The panel text says so. Desktop width keeps the new tab.
- Modern web client on a phone: the Briefcase panel no longer has **Show the standard preview**. It was redundant next to
  **View online**, and once tapped it kept Zimbra's preview for that document until the page was reloaded. Tapping a
  document now always shows **View online** and **Edit online**. Mail attachments are unchanged.

## 0.9.6

- Modern web client on a phone (or in a window narrower than 1025 px): tapping a document in the Briefcase showed only
  Zimbra's own preview, without any way to open it with the plugin. It now shows **View online** and **Edit online**
  in place of that preview; **Show the standard preview** switches back. Desktop width is unchanged.
- The page that opens a document, and its error and reload pages, now fit a phone screen.
- Administration Console: the layout of each document server is reworked. Fields are grouped (Connection, Switching
  and limits, File types, Status) and aligned; long hints moved behind an (i) button; the file types have a count and
  select all / none; greyed fields say why; the status shows the number of viewable and editable types with the lists
  folded; **Test connection** is the main button and **Remove** sits apart in red and now asks before removing a saved
  server. The checkbox "Use (with "Only ticked servers")" is now "Include in "Only ticked servers"". The saved settings
  and their format are unchanged.
- README and project page: screenshots with Nextcloud Office Document Server (NCODS), including the offer to convert
  an old-format document.

## 0.9.5

- Fix: with Collabora Online (COOL), switching an open document between viewing and editing could fail ("loading" forever).
  COOL adds `permission=edit` or `permission=readonly` to some requests, and the stricter request check of 0.9.0
  refused them. That parameter is now accepted (only these fixed values); what a user may do is still decided by the
  access token alone.
- Needs a mailboxd restart (the installer handles it).

## 0.9.4

- Naming: the document servers are now named the same way everywhere: OxOffice Online (OxOOL), Collabora Online (COOL)
  and Nextcloud Office Document Server (NCODS). The full name comes first, the short name after it; next to the full
  name "Collabora Online" the README and the settings page now write "OxOffice Online" instead of "OxOOL". On the
  settings page the server kinds read "OxOffice Online (OxOOL)", "Collabora Online (COOL)" and "Nextcloud Office
  Document Server (NCODS)", and the Recent sessions table shows the short names. The kind values on the command line
  (`oxool`, `collabora`, `ncods`) do not change.

## 0.9.3

- **New setting "Hide Zimbra Docs"** (settings page, Opening documents; command line `hideZimbraDocs=true|false`),
  **on by default**: for the file types jt-zbr-doc opens, the Classic web client no longer shows Zimbra's own **Edit**
  in the Briefcase toolbar and context menu (it edits only Zimbra's own web documents and was greyed next to
  **Edit online**), and the Modern web client (Network Edition) no longer shows **Edit with Zimbra Docs**. Zimbra's own
  web documents and the file types jt-zbr-doc does not open keep Zimbra's behaviour.
  - Default: on for new installs, and also after the upgrade from 0.9.2 or earlier (settings without the value count as
    on), so Zimbra's **Edit** disappears for Office files after the upgrade. Untick it (or
    `jt-zbr-doc-config set hideZimbraDocs=false`) to keep both side by side; users get Zimbra's original menus back
    after reloading the web client.
  - With "Leave the Briefcase to Zimbra Docs" (`zimbraDocs=yield`) the setting is greyed out and not used: nothing of
    Zimbra's is hidden. The choice is kept for when both are offered again.
  - Stored with the signed settings of 0.9.2 like every other setting; changing it unsigned in LDAP has no effect.
- Documentation: the OxOOL screenshots were retaken with the file name in the title bar readable, and the README has a
  new section on fixing that file name in OxOOL's edit mode with a rule in OxOOL's `branding.css`
  ([Known issue: file name hard to read in edit mode](README.md#known-issue-file-name-hard-to-read-in-edit-mode)).
- Settings page, Unusual use: the event "settings_rejected" (0.9.2) is now shown with its description instead of the raw
  type name.
- The server extension changes in this release: mailboxd restarts once.

## 0.9.2

Security update: upgrading every mailbox server is recommended.

- **Delegated administrators could change the settings** (fixed). The settings are stored in LDAP as the configuration
  of the admin zimlet jt_zbr_doc_admin. Zimbra's ConfigureZimletRequest writes that configuration for any delegated
  administrator, even a domain administrator without any granted rights, past the settings page (global administrators
  only). In 0.9.1 and earlier a delegated administrator could therefore add their own document server or change an
  existing one and its allowed addresses (WOPI access tokens and the file contents would go to that server), turn off
  view-only, or change the other settings. Confirmed on a Zimbra 10.1 test server.
  - The settings are now signed (HMAC-SHA256, key derived from zimbraAuthTokenKey like the access token keys; Zimbra
    returns that value empty to delegated administrators). A mailbox server uses stored settings only with a valid
    signature, not an older revision than the one it uses and, at that revision, with the same content; stored settings that cannot be read are treated the same way; otherwise nothing of them is used (not even to turn
    something off), the last good settings stay in use, a high-severity event is recorded (Unusual use and the system
    log, settings_rejected), and the settings page shows a warning. Saving the settings page replaces the stored
    settings with signed ones.
  - Every mailbox server now keeps a local copy of the last good settings (/opt/zimbra/conf/jt-zbr-doc/settings.json),
    not only the server where they were saved.
  - Upgrade: settings saved by 0.9.1 or earlier carry no signature. On the upgrade from 0.9.1 or earlier the installer
    signs them only when they are the same as the server's local copy (written by the extension itself). Otherwise it
    does not sign them: it prints them as the extension reads them, with a fingerprint, and the servers keep their last
    good settings (the defaults on a server without any). Check that every document server (with its allowed addresses) is yours, then sign them with
    `jt-zbr-doc-config upgrade-signature --accept <fingerprint>`, or save the settings page. Upgrade every mailbox server:
    settings saved on a server that still runs 0.9.1 are unsigned, and upgraded servers do not use them until the
    settings page is saved on an upgraded server.
  - When zimbraAuthTokenKey is replaced, the servers keep their last good settings and report the stored ones as not
    signed; save the settings page once (access tokens become invalid in that case anyway).
- `jt-zbr-doc-config upgrade-signature --accept <fingerprint>`: signs the stored settings after a review (the installer prints the
  fingerprint; it changes when the settings change). The installer runs `upgrade-signature --from <previous version>`;
  the other commands sign what they save.
- The server extension changes in this release: mailboxd restarts once.

## 0.9.1

- **Convert, then edit**: when no document server in the settings can edit a file type (for example .doc, .xls and .ppt
  when Nextcloud Office Document Server is the only server), "Edit online" now asks whether to create an editable copy
  in .docx, .xlsx or .pptx format in the same folder. After OK, the document server converts the file, the copy is
  created next to the original (numbered when the name is taken; nothing is overwritten) and opens for editing. The
  original file is kept unchanged. When Collabora Online or OxOOL can edit the format, nothing changes: the file opens
  there, without a copy.
  - Classic and Modern web clients, in English, 繁體中文 and 日本語; the Modern dialog follows the light or dark theme.
  - The user needs permission to add files to the folder; with a read-only share the copy is refused with a message.
  - The conversion runs between the mailbox server and the document server: the browser does not receive the access
    token. The document server can create only one copy per conversion, only in the format it was asked for.
  - Drawings (.odg) are not offered; mail attachments are converted after saving them to the Briefcase.
- **Upgrade all mailbox servers together**: while 0.9.1 and 0.9.0 run side by side, converting a file whose mailbox is on a
  0.9.0 server fails, and that server lists a request between mailbox servers without a valid signature.
- **NCODS behind a reverse proxy**: allow `/hosting/wopi/convert-and-edit/` and `/hosting/wopi/convert-and-edit-handler`
  only from the mailbox servers and keep their query strings out of the access log (see the README).
- Needs a mailboxd restart (the installer handles it).

## 0.9.0

- **Nextcloud Office Document Server**: documents can now also be opened on Nextcloud Office Document Server (NCODS,
  built from Euro-Office DocumentServer; tested with v9.3.8 over WOPI, without Nextcloud). It is the third server kind
  next to OxOOL and Collabora Online, in the settings page and on the command line (`kind=ncods`), and works with
  every switching strategy; the file types come from its discovery.
  - **Test connection** recognizes the server from its discovery (it reports no product name) and shows for example
    "Nextcloud Office Document Server 9.3.8"; a server of another kind than chosen gets the usual warning. When the
    discovery is missing (404), the message says that WOPI may be turned off.
  - The editor opens in the user's language (English, 繁體中文, 日本語) and follows the light or dark Zimbra page.
  - **Saving**: NCODS saves to the Briefcase only after the last editor has closed the document, one new revision per
    editing session. Instead of the "Saved" notice, users see "Changes are saved to the Briefcase when you close the
    editor" once when the editor opens.
  - **Conflicts**: when the Briefcase file got a newer version during the editing session (for example an upload),
    the edit is saved next to it as "name (conflicting edit).docx" and the newer version stays as it is. Without this,
    NCODS would keep the edit on the server and give it to the next editor instead of the newer version. When the copy
    cannot be made (for example the editor may change the file but not add files to the folder), it is listed under
    Unusual use in the settings page.
- **Documentation**:
  - NCODS setup (Docker, WOPI, the WOPI host allow list `ipfilter.rules`, `wopi.host`, an internal CA with
    `NODE_EXTRA_CA_CERTS`) and the paths to keep internal, among them `convert-to`, which converts without a token.
  - Every document server must check Zimbra's certificate: `ssl.ssl_verification=true` on Collabora Online (its
    packages ship `false`) and OxOOL, with `storage.ssl.ca_file_path` or `ssl.ca_file_path` for an internal CA;
    `NODE_EXTRA_CA_CERTS` with TLS checks left on for NCODS.
- Needs a mailboxd restart (the installer handles it).

## 0.8.1

- **Briefcase reading pane**:
  - With Collabora Online a text document now shows its whole first page in the pane. OxOOL keeps its own zoom
    (it cannot be set from outside the editor), but its status bar is trimmed in the pane so that the zoom controls
    are no longer cut off.
  - No more "Document Expired" (Firefox) in the pane after a document tab was closed. When the browser reloads the
    pane, or the document server makes the editor reload and it does not come back, the document opens again by itself
    (in the pane and in Zimbra tabs).
- **Light or dark**: Collabora Online follows the Zimbra page (light or dark) instead of the computer's setting, so a
  light Zimbra no longer shows a black editor on a computer in dark mode.
- **After a change of the routing settings** (strategy, order, "Enabled", "Use", file types), a document that is only
  being read goes through the new settings at its next open, instead of staying on its old server for up to 20
  minutes. A document someone is editing stays where it is until the editing ends.
- **Collabora Online welcome and tour**: the README now explains that CODE shows them once per browser and that
  `welcome.enable` only works in licensed Collabora Online.
- **Modern web client**: the editor follows a dark Modern theme (Collabora Online).
- Needs a mailboxd restart (the installer handles it).

## 0.8.0

- **Collabora Online**: besides OxOffice Online (OxOOL), documents can be opened on Collabora Online (tested with
  CODE 26.04). Each document server has a kind (OxOOL or Collabora Online); the settings page warns when the kind does
  not match what the server reports. CODE shows a "what's new" welcome dialog the first time a browser opens a
  document (and a short tour when editing); both show once per browser, see the README.
- **Several document servers**: enable as many as needed and choose how new documents are spread over them: **priority
  order** (default; the next server when one is unreachable or busy), **spread the load**, **by file type** (for
  example odt to OxOOL, docx to Collabora Online) or **only ticked servers** (for example during maintenance).
  - **Busy limit** per server (open documents at the same time). jt-zbr-doc counts open documents itself; one account
    counts for at most a quarter of a server's limit, so a few accounts cannot make a server look busy for everybody.
  - **A document that is already open goes back to the server it is open on**, whatever the strategy or load, so
    people editing together meet on one server; it is never edited on two servers at once.
  - **Unreachable servers** are found with their discovery (checked again every 45 seconds) and skipped; a server that
    comes back is used again by itself. When no server can take a document, users see "busy or cannot be reached, try
    again later" (Classic and Modern, three languages).
  - With **a single server**, the strategy, the order, "Use", the file types and the limit are greyed out.
- **Settings page**: strategy, order (up and down), and per server the kind, enabled, limit, "Use" and file types;
  each server shows its open documents, the documents bound to it and whether it could be reached. The file type
  list shows only the types allowed under "Allowed file types". `jt-zbr-doc-config` sets the same items (`strategy`,
  `kind`, `enabled`, `use`, `maxDocs`, `formats`).
- **Settings that cannot be read** (for example written by a newer version on another mailbox server): the last good
  settings are kept for up to 10 minutes, then no document is opened until they can be read again; the settings page
  shows a warning with the time. Meanwhile, whatever can still be read of the new settings only narrows the old ones
  at once (servers turned off or removed, **Generate new key**, view only, fewer file types or source addresses).
- **Briefcase reading pane**: after a document had been shown online, or after Zimbra showed a PDF itself, files that
  Zimbra previews itself (for example PDF or PNG) could show the wrong content. Zimbra's own preview now works again
  after either.
- **Security hardening** (from the review of the routing, all low): a document server's request can no longer tie a
  document to a server that the current strategy does not use or that is busy; one account can create only a limited
  number of server assignments, and a full table makes room instead of refusing new documents; the assignment check
  uses cached server information only, so a request never waits for another server.
- **Upgrading from 0.1**: the existing settings carry over. A single server keeps working as before; a 0.1 format
  table becomes the "by file type" strategy.
- **Modern web client**: only the new "busy or cannot be reached" message (three languages); otherwise unchanged.
- Needs a mailboxd restart (the installer handles it).

## 0.1.1

- **Older versions in the Briefcase**: selecting an older version row (#1, #2 ...) shows that version in the online
  viewer in the reading pane, and "View online" opens it in a tab, read only (named like "Report (#2).docx"). "Edit
  online" stays greyed for older versions: restore a version first to edit it. Before, older versions fell back to
  Zimbra's own preview.
- **Security hardening** (from the review of 0.1.0, all low): refused requests without an account from many address
  ranges are merged into one entry and one log line per minute, with their own small syslog budget, so they cannot push
  real entries out of the console list or the logs; the "suppressed" and "repeated" summaries are written every minute
  even when nothing follows; IPv6 addresses are grouped by /48. The check that a document server is not on a Zimbra
  address now also covers the domains' virtual host names and the servers' IP addresses, and the editor page refuses to
  start when the editor would run on the address the browser used for Zimbra.
- A document server certificate for another host name is reported as a TLS problem ("tls"), not as "cannot connect".
- IPv6 addresses written in different forms are compared in one form, and refused requests without an account have
  their own small log budget, so they cannot crowd out the log lines of signed-in users.
- The Modern web client is unchanged in this version.
- Needs a mailboxd restart (the installer handles it).

## 0.1.0

First release.

- **Online documents** in Zimbra: view and edit Word, Excel, PowerPoint and OpenDocument files on a WOPI document
  server. This version supports OxOffice Online (OxOOL); the server connection is a separate layer for further servers.
- **Briefcase**: "View online" and "Edit online" in the toolbar and the right-click menu; every save is a new Briefcase
  revision; people who open the same document (also in a shared folder) edit it together; Zimbra's share permissions
  apply (read-only shares view only, a revoked share cannot save).
- **Mail attachments**: "View online" (read only) and "Save to Briefcase and edit" (choose a Briefcase folder, the copy
  opens for editing).
- **Classic web client**: a Zimbra tab inside the web client or a new browser tab (the administrator sets the default,
  the right-click menu offers the other); several documents at once; the Briefcase reading pane shows supported files
  in the online viewer, and PDF files in Zimbra's built-in PDF viewer.
- **Modern web client** (Network Edition): "View online" for attachments, an attachment viewer with "Save to Briefcase
  and edit", "View online" and "Edit online" in the Briefcase; coexists with Zimbra Docs ("Edit with Zimbra Docs" stays
  available, or the Briefcase is left to Zimbra Docs with `zimbraDocs=yield`).
- Several mailbox servers: WOPI calls are forwarded, signed, to the server that holds the mailbox.
- **Administration Console page** and the `jt-zbr-doc-config` command line tool: document servers with Test
  connection, file type to server table, allowed file types, view only, size limit, access token lifetime, default
  opening place, Zimbra Docs, new access token key; recent sessions and unusual use.
- **Security**: one-time open tickets; signed access tokens bound to user, file, mode and server; WOPI proof keys and an
  allowed source address list for the document server; permissions checked again on every call; a strict host page
  (CSP, no referrer, no caching); events and unusual use in the system log and the Administration Console.
- One installer for Open Source and Network Edition; settings kept across reinstalls. English, 繁體中文, 日本語.
