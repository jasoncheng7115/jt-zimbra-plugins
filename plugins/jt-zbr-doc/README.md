# jt-zbr-doc v1.0.4

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Part of [jt-zimbra-plugins](../../README.md).

**Website:** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-doc/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-doc/) — features, screenshots and install commands.

**Online documents for Zimbra**: view and edit Word, Excel, PowerPoint and OpenDocument files from the **Briefcase** and
from **mail attachments**, in the **Classic and Modern web client**, on a document server **you** run. The document
server talks to Zimbra through the WOPI protocol. Supported document servers: **OxOffice Online (OxOOL)**,
**Collabora Online (COOL)** (including CODE) and **Nextcloud Office Document Server** (NCODS, built from Euro-Office
DocumentServer; it runs on its own, without Nextcloud). Several document servers can be set up together, with a
switching strategy that picks the server for each document.

## Features

- **Briefcase**: **View online** and **Edit online** in the toolbar and in the right-click menu. Every save becomes a
  **new Briefcase revision** (Zimbra keeps the older ones); nothing is overwritten without a trace.
- **Editing together**: everybody who opens the same Briefcase document, also in a shared folder, joins the same
  editing session on the same document server. Zimbra's share permissions apply: a read-only share opens read-only,
  and after a share is revoked the next save is refused.
- **Mail attachments**: **View online** (read only) and **Save to Briefcase and edit**: choose a Briefcase folder (your
  own or a shared folder you may write to), the copy is saved there and opens for editing. A name that is already
  taken gets " (2)", " (3)" and so on.
- **Convert, then edit** (0.9.1): when no document server in the settings can edit a file type, but NCODS can
  convert it (for example .doc, .xls and .ppt when NCODS is the only server), **Edit online** offers to create an
  editable .docx, .xlsx or .pptx copy in the same folder and opens it; the original is kept. Needs permission to add
  files to the folder. When Collabora Online or OxOffice Online can edit the format, the file simply opens there.
- **Classic web client**:
  - Documents open in a **Zimbra tab** inside the web client or in a **new browser tab**; the administrator sets the
    default, and the right-click menu offers the other place. Several documents can be open at once, each in its own
    tab.
  - The **Briefcase reading pane** shows supported files in the online viewer (read only) instead of Zimbra's own
    preview. PDF files (also older versions) show in Zimbra's built-in PDF viewer right in the pane instead of only
    a link; images keep Zimbra's preview. Older versions
    (rows #1, #2 ...) also show in the online viewer, read only; "View online" opens them in a tab as
    "name (#2).docx" ("Edit online" stays greyed: restore a version to edit it).
  - A short "Saved" notice appears after each save (OxOffice Online and Collabora Online). NCODS saves only when the editor is
    closed, so it shows a note about that instead (see [NCODS](#nextcloud-office-document-server-ncods)).
- **Modern web client** (Network Edition): **View online** next to an attachment, an attachment viewer with
  **Open in online viewer** and **Save to Briefcase and edit**, and **View online** / **Edit online** in the Briefcase
  menu and toolbar. Documents open in a new browser tab. The Briefcase **preview on the right** shows supported files
  in the online viewer (read only), older versions included; PDF, pictures and other files keep Zimbra's own preview,
  which also comes back when a document cannot be opened. On a phone, or in a window narrower than 1025 px, tapping a
  document in the Briefcase shows **View online** and **Edit online** in place of Zimbra's preview. There the document
  opens in the same tab; the browser's Back button returns to the web client.
- **Hide Zimbra Docs** (on by default): for the file types the plugin opens, the Classic Briefcase toolbar and context
  menu no longer show Zimbra's own **Edit** (which only edits Zimbra's own web documents and is greyed for Office
  files), and the Modern Briefcase shows no **Edit with Zimbra Docs**. Zimbra's own web documents and other file types
  keep Zimbra's behaviour. Turn the setting off to keep both side by side.
- **Zimbra Docs on Network Edition**: with "Hide Zimbra Docs" off, the Briefcase menu of the Modern web client also
  offers **Edit with Zimbra Docs**. With the setting "Leave the Briefcase to Zimbra Docs" (`zimbraDocs=yield`) the plugin
  adds nothing to the Modern Briefcase and hides nothing of Zimbra's.
- **Several document servers** (up to 10, OxOOL, COOL and NCODS can be mixed), each enabled or disabled, with a
  **switching strategy**: priority order with failover to the next server when one is unreachable or busy (default),
  spreading the load, by file type, or only the ticked servers. A document that is already open always goes back to the
  server it is open on, so people editing together meet on one server. See
  [Several document servers](#several-document-servers).
- **Several mailbox servers**: a request from the document server may reach any mailbox server; it is forwarded,
  signed, to the server that holds the mailbox (see [Limitations](#limitations)).
- **File types come from the document server** (WOPI discovery), limited to the office formats the administrator
  allows: by default doc, docx, docm, dot, dotx, odt, ott, rtf, xls, xlsx, xlsm, xlt, xltx, ods, ots, csv, ppt, pptx,
  pptm, pot, potx, odp, otp, odg.
- **Administration Console page** (Home > Configure > jt-zbr-doc, global administrators only): document servers (kind,
  order, enabled, open documents limit, file types) with **Test connection** (product, version, file types, proof key;
  a warning when the server reports another product than the chosen kind), switching strategy, allowed file types, view
  only, size limit, access token lifetime, default opening place, Zimbra Docs, a new access token key; **Recent
  sessions** and **Unusual use**. The same settings are available on the command line (`jt-zbr-doc-config`).
- **Three languages**: English, 繁體中文, 日本語. The editor opens in the language set in the user's Zimbra preferences
  (English when none is set).

## Screenshots

Synthetic test environment (Zimbra Open Source Edition with OxOffice Online and Collabora Online), fictional documents and names only.

### Classic web client

**Mail attachments: View online and Save to Briefcase and edit**

![Mail attachments: View online and Save to Briefcase and edit](docs/screenshots/attachments-en.png)

**Save to Briefcase and edit: choose a Briefcase folder**

![Save to Briefcase and edit: choose a Briefcase folder](docs/screenshots/save-to-briefcase-en.png)

**Briefcase: View online and Edit online in the toolbar, the document in the reading pane**

![Briefcase: View online and Edit online in the toolbar, the document in the reading pane](docs/screenshots/briefcase-en.png)

**Briefcase right-click menu**

![Briefcase right-click menu](docs/screenshots/briefcase-menu-en.png)

**A spreadsheet open read-only in a Zimbra tab**

![A spreadsheet open read-only in a Zimbra tab](docs/screenshots/view-tab-en.png)

**A document open for editing in a Zimbra tab; every save is a new Briefcase revision**

![A document open for editing in a Zimbra tab; every save is a new Briefcase revision](docs/screenshots/edit-tab-en.png)

### With Collabora Online

Tested with Collabora Online Development Edition (CODE) 26.04.

**A Briefcase document open for editing in Collabora Online, in a Zimbra tab**

![A Briefcase document open for editing in Collabora Online, in a Zimbra tab](docs/screenshots/cool-edit-en.png)

**The Briefcase reading pane showing the document in Collabora Online (read only)**

![The Briefcase reading pane showing the document in Collabora Online](docs/screenshots/cool-preview-en.png)

**A mail attachment open in Collabora Online**

![A mail attachment open in Collabora Online](docs/screenshots/cool-attachment-en.png)

### With NCODS

Tested with NCODS built from Euro-Office DocumentServer 9.3.8.

**A Briefcase document open for editing in NCODS, in a Zimbra tab**

![A Briefcase document open for editing in NCODS, in a Zimbra tab](docs/screenshots/ncods-edit-en.png)

**The Briefcase reading pane showing the document in NCODS (read only)**

![The Briefcase reading pane showing the document in NCODS](docs/screenshots/ncods-preview-en.png)

**Edit online on an older .doc file that no document server in the settings can edit: the offer to create an editable .docx copy in the same folder (0.9.1, conversion by NCODS)**

![Edit online on an older .doc file: the offer to create an editable .docx copy in the same folder](docs/screenshots/ncods-convert-en.png)

### Administration Console

**Settings: two document servers (Collabora Online and OxOffice Online) in priority order, the switching strategy, each server's kind, limit and status**

![Settings: two document servers in priority order, the switching strategy, each server's kind, limit and status](docs/screenshots/admin-settings-en.png)

Screenshots of the Modern web client will follow; it is part of Zimbra Network Edition, and the test environment of
these screenshots runs the Open Source Edition.

## How it works

```
 browser (Classic / Modern)          Zimbra mailbox server                 document server (OxOOL / COOL)
 "Edit online" ── session + CSRF ──► extension: format, size, permission
 one-time ticket ◄──────────────────  → ticket (60 s, single use)
 host page   ── ticket (form POST) ─► access token (signed, 10 h)
 editor frame ── access token (form POST, not in the URL) ─────────────────────► editor (/browser/)
                                      WOPI: file info, read, save       ◄─────── WOPI calls, signed (proof key)
                                      every call checked again;
                                      save = new Briefcase revision
```

- The document server never receives a Zimbra login token: it gets an access token for one file, one user and one
  mode (view or edit).
- Files are read and saved by the extension **as the user who opened them**, with Zimbra's own permission checks.
- Settings are stored in Zimbra LDAP, so every mailbox server uses the same settings. The keys are derived from
  Zimbra's own server key; no secret is stored in the settings.

## Requirements

- **Zimbra 10.1**, Open Source or Network Edition. Tested on **OSE 10.1.21** (Classic web client and Administration
  Console, full test run), **NE 10.1.22** (Classic web client, opening a Briefcase document) and **NE 10.1.23** (Modern
  web client with Modern UI 5.0.0). The Modern web client
  part is installed only where the Modern web client exists (Network Edition); see [Limitations](#limitations).
- **A WOPI document server**: **OxOffice Online (OxOOL)**, tested with OxOffice Online Community 5.0.1, or **Collabora
  Online (COOL)**, tested with Collabora Online Development Edition (CODE) 26.04. It must offer proof keys in its discovery
  (both do by default). CODE is meant for testing and small installations and shows a notice above a number of users;
  for production use Collabora Online with a subscription, or OxOffice Online. Or **Nextcloud Office Document Server (NCODS)**,
  tested with the Euro-Office DocumentServer Docker image v9.3.8, with WOPI turned on (it is off by default); see
  [NCODS](#nextcloud-office-document-server-ncods).
- **Network**:

  | From | To | Port | Purpose |
  |---|---|---|---|
  | Users' browsers | document server | 443/tcp (HTTPS) | editor pages and the editing connection (WebSocket) |
  | Document server | Zimbra external URL | 443/tcp or your Zimbra HTTPS port | WOPI: read and save files |
  | Every mailbox server | document server | 443/tcp (HTTPS) | discovery: file types and proof keys; Test connection |
  | Mailbox server | other mailbox servers | Zimbra's mailbox HTTPS port | only with several mailbox servers: forwarded WOPI calls |

- The document server must trust Zimbra's HTTPS certificate **and check it** (see
  [Document server settings](#document-server-settings)).

## Installation

Run as **root** on **every mailbox server**:
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-doc-v1.0.4/jt-zbr-doc-install.sh
bash jt-zbr-doc-install.sh --cos default
```
The installer downloads the package of the same version, checks its SHA-256, installs the extension, the
Administration Console page, the command line tool and the zimlets (Modern only on Network Edition), and asks before
restarting mailboxd (webmail, IMAP and ActiveSync stop for one to two minutes).

`--cos <name>` (repeatable) or `--all-cos` chooses who gets the zimlet; without it the zimlet is installed but enabled
for no COS, so you can set up the document server first. Other options: `--yes` (restart without asking),
`--no-restart`, `--package <file>` (install from a downloaded package), `--no-modern` (Classic web client only).
`--help` shows all.

Then:
1. Set up the document server for Zimbra (next section).
2. **Administration Console → Home → Configure → jt-zbr-doc**: add the document server (ID, name, kind OxOffice Online,
   Collabora Online or Nextcloud Office Document Server, URL such as `https://office.example.com`, the allowed source
   IP address of the document server such as `192.0.2.10/32`), click **Test connection**, then **Save**. With several
   servers, put them in the order you want and choose the switching strategy.
3. Check **Zimbra external URL**: it must be exactly the address the document server uses to reach Zimbra, for example
   `https://mail.example.com` (empty: worked out from the Zimbra server settings).
4. Users reload the web client with **F5 / Ctrl+R / Cmd+R**.

## Configuration

Everything is set in the Administration Console page or with the command line tool `jt-zbr-doc-config` (see below);
users cannot change it.

| Setting | Default | Meaning |
|---|---|---|
| Document servers | — | up to 10, in priority order; per server: enabled, ID (fixed after saving), name, kind (OxOffice Online, Collabora Online or Nextcloud Office Document Server; all WOPI), URL (`https://` only), **allowed source IP addresses** (required: empty refuses every request), open documents limit (0 = no limit), "Include" and file types (for the strategies that need them) |
| Switching strategy | priority order | with more than one server: priority order, spread the load, by file type, or only ticked servers (next section); greyed out with a single server |
| Allowed file types | built-in office formats | the list above; a list entered here replaces it. Only types that the server also supports are offered |
| View only | off | users can only view; enforced on the server, not only by hiding buttons |
| Maximum file size | 100 MB | 1 to 1024 MB |
| Access token lifetime | 600 minutes | 5 to 1440 minutes: how long an opened document keeps working |
| Default opening place | Zimbra tab | or a new browser tab (Classic web client; the Modern web client always uses a new browser tab) |
| Zimbra Docs (Network Edition) | offer both | or leave the Briefcase to Zimbra Docs (`yield`) |
| Hide Zimbra Docs | on | for file types the plugin opens: no Zimbra "Edit" in the Classic Briefcase toolbar and context menu, no "Edit with Zimbra Docs" in the Modern Briefcase; Zimbra's own web documents and other types unchanged. Greyed (not used) while the Briefcase is left to Zimbra Docs. Users see a change after reloading the web client |
| Zimbra external URL | worked out by Zimbra | the address in WOPI requests; requests are verified against it, so it must match exactly |
| Access token key | — | **Generate new key** stops every open document and every access token: at once on this mailbox server, within a minute on the others |

The allowed source IP addresses are the addresses Zimbra sees for the document server's requests. Zimbra's own proxy is
taken into account (the address it forwards is used). If the document server reaches Zimbra through another reverse
proxy, Zimbra sees that proxy's address; let the document server reach Zimbra directly instead (for example with an
internal DNS entry for the Zimbra external URL).

Settings are cached for up to one minute, so a change reaches every mailbox server within a minute, without a restart.
A copy is kept in `/opt/zimbra/conf/jt-zbr-doc/settings.json` (zimbra only) and restored automatically after a
reinstall.

### Several document servers

| Strategy | Which server opens a new document |
|---|---|
| Priority order (default) | the first enabled server in the list; when it is unreachable or busy, the next one |
| Spread the load | the enabled server with the lowest load (open documents divided by its limit; ties go to the server higher in the list) |
| By file type | only servers whose ticked file types include the document's type, in list order with failover (for example odt to OxOOL, docx to COOL) |
| Only ticked servers | only enabled servers with "Include" ticked, in list order with failover; unticked servers are never used (for example during maintenance) |

- **A document that is already open goes back to the server it is open on**, whatever the strategy or load, so people
  editing together meet on one server. If that server cannot be reached, the document cannot be opened until it is
  back (it is never opened for editing on a second server). After the administrator changes the strategy, the order,
  "Enabled", "Include" or the file types, this holds only for documents someone is editing; a document that is only being
  read goes through the new settings at its next open.
- **Busy**: a server counts as busy when it has as many open documents as its limit. jt-zbr-doc counts them itself, on
  each mailbox server: a document counts while someone is editing it (it holds a lock) or for 5 minutes after the
  document server last used it. One account counts for at most a quarter of a server's limit, so a few accounts cannot
  make a server look busy for everybody; this is an estimate, and documents that are only read stop counting after 5
  minutes.
- **Unreachable**: checked with the server's discovery (3-second timeout, checked again every 45 seconds, also for a
  server that was down). When no server can take a document, users see "busy or cannot be reached, try again later".
- **Disabling a server** stops the editing sessions open on it at once (unsaved changes are lost); to move new
  documents away first, use "Only ticked servers".
- With **a single server**, the strategy, the order, "Include", the file types and the limit do not apply.
- Every mailbox server must run the same jt-zbr-doc version. A mailbox server that cannot read the settings (for
  example written by a newer version) keeps the last good settings for up to 10 minutes, then opens no documents until
  it can read them again; the settings page shows a warning. Meanwhile, whatever it can still read of the new settings
  only narrows the old ones at once: servers turned off or removed, **Generate new key**, view only, fewer file types or
  source addresses.

### Document server settings

For OxOffice Online (OxOOL) in `oxoolwsd.xml` (usually `/etc/oxool/oxoolwsd.xml`), for Collabora Online (COOL) in `coolwsd.xml` (usually
`/etc/coolwsd/coolwsd.xml`); the keys are the same. Restart the server afterwards.

1. **WOPI host allow list: only Zimbra.** Set `storage.wopi.alias_groups` to `mode="groups"` with one group per Zimbra
   external URL (scheme, host and port exactly as in the "Zimbra external URL" setting), and remove the default
   `host` entries for private networks below it:
   ```xml
   <alias_groups desc="..." mode="groups">
     <group>
       <host desc="Zimbra" allow="true">https://mail.example.com:443</host>
     </group>
   </alias_groups>
   ```
   With the default `mode="first"` the server accepts only the first WOPI host that connects after a restart.
   Also empty `net.lok_allow` and keep `net.post_allow` to the local address: hosts listed there may be fetched by
   documents (linked pictures, `=WEBSERVICE()`).
2. **TLS to Zimbra: keep certificate checks on.** The document server must verify Zimbra's certificate, otherwise
   anybody who can redirect its connections could pose as Zimbra. Set `ssl.ssl_verification` to `true` (Collabora
   Online packages ship it as `false`; OxOffice Online defaults to `true`). When Zimbra's certificate is not from a public
   certificate authority, put the system CAs plus your CA into one PEM file and set `storage.ssl.ca_file_path` (or
   `ssl.ca_file_path`) to it. Never turn verification off to make a self-signed certificate work.
3. **Proof keys**: the server signs its WOPI requests and publishes the keys in its discovery. **Test connection** shows
   "Proof key: present"; without a proof key every request from the server is refused.
4. **Embedding**: the server allows its own pages and the WOPI host to embed the editor. Do not add other sites
   (`net.content_security_policy` `frame-ancestors`; `net.frame_ancestors` on older versions).
5. **Collabora Online**: CODE shows a "what's new" welcome dialog the first time a browser opens a document, and
   when editing a short tour (once per document type). Both show once per browser and are gone after closing or
   skipping them. `welcome.enable` set to `false` turns the welcome off in licensed Collabora Online only; CODE ignores
   it unless `home_mode.enable` is on, which limits the server to 20 connections and 10 documents.

OxOffice Online's watermark module needs `UserExtraInfo` in the file information; the plugin always sends it (Collabora Online
and NCODS ignore it).

### Nextcloud Office Document Server (NCODS)

Nextcloud Office Document Server is built from Euro-Office DocumentServer (a fork of ONLYOFFICE Docs). It needs no
Nextcloud: jt-zbr-doc talks to it through WOPI, like to the other servers. It is a different product from "Nextcloud
Office" with Collabora Online. Tested with the Docker image `ghcr.io/euro-office/documentserver:v9.3.8` (pin a release
tag or digest, never `latest`).

1. **Docker environment**: `WOPI_ENABLED=true` (WOPI is off by default), `JWT_ENABLED=true` (leave `JWT_SECRET` unset
   and the image creates a random one), `ADMINPANEL_ENABLED=false`, `EXAMPLE_ENABLED=false` (the example has no access
   control), `ALLOW_PRIVATE_IP_ADDRESS=false`, `ALLOW_META_IP_ADDRESS=false`. Keep the data directory
   (`/var/www/euro-office/Data`: secrets and WOPI proof keys) on a volume. The image writes both proof keys when WOPI
   is on; discovery publishes them only when both the current and the old key are set.
2. **Own settings file**: the container rewrites `local.json` on every start. Put your settings in
   `/etc/euro-office/documentserver/local-production-linux.json` (mounted read only), which is read after it:
   ```json
   { "wopi": { "host": "https://office.example.com" },
     "services": { "CoAuthoring": {
       "ipfilter": { "rules": [
           { "address": "mail.example.com", "allowed": true },
           { "address": "*", "allowed": false } ],
         "useforrequest": false, "errorcode": 403 } } } }
   ```
   - `ipfilter.rules` is the **WOPI host allow list**. The rules are checked in order and the first match wins; a rule
     matches the host name in the WOPI address or its resolved IP. List every Zimbra external host name (one rule each)
     and end with `"*": false`. The image's default is `*` allowed, which accepts any WOPI host.
   - `wopi.host` is the address in the editor URLs of the discovery. Set it to the server's public URL; otherwise the
     address is guessed from the request (behind a reverse proxy, from `X-Forwarded-Proto` and `X-Forwarded-Host`), and
     a mismatch makes **Test connection** fail with "different address".
3. **TLS to Zimbra**: the services are Node.js programs with their own list of certificate authorities, and they check
   certificates (keep it so). When Zimbra uses its own CA, mount that CA as a PEM file and set the environment variable
   `NODE_EXTRA_CA_CERTS` to its path.
4. **Saving**: NCODS writes a document back to the Briefcase only after the **last** editor has closed it (in the test
   setup between a few seconds and about a minute later), as one new Briefcase revision per editing session. It sends
   no save notice to the page, so users see "Changes are saved to the Briefcase when you close the editor" once when
   the editor opens. The editor's own "All changes saved" refers to the document server, not to the Briefcase. When
   the Briefcase file got a newer version during the editing session, the edit becomes a separate document "name
   (conflicting edit).docx" in the same folder.
   Euro-Office has an option for periodic saves while editing (`services.CoAuthoring.autoAssembly`: `enable`,
   `interval`, default off); it would add more revisions and was not tested with jt-zbr-doc.
5. **Not used by jt-zbr-doc**: the ONLYOFFICE Docs API (`/coauthoring/CommandService.ashx`, `/converter`, ...) is
   protected with the JWT secret; keep it internal anyway (next section).
6. **Convert, then edit** (0.9.1): for formats that NCODS only views but can convert (its discovery's `convert`
   actions to docx, xlsx or pptx), the mailbox server starts NCODS's WOPI conversion itself (`/hosting/wopi/convert-and-edit/...`
   and its status handler; the browser does not take part) and NCODS returns the result with WOPI PutRelativeFile.
   The mailbox servers must reach these two paths of the server URL; nobody else needs them (see
   [Making the document server reachable from the internet](#making-the-document-server-reachable-from-the-internet)).
   Leave `JWT_ENABLED=true`: the status handler then checks NCODS's own token.

### Command line

The installer adds `/usr/local/sbin/jt-zbr-doc-config` (run as root on a mailbox server). It applies the same checks as
the Administration Console page and writes every change to the system log (tag `jt-zbr-doc`). The settings are shared
by all mailbox servers.

```
jt-zbr-doc-config show                                             # all settings as JSON
jt-zbr-doc-config set servers.office.url=https://office.example.com servers.office.name=OxOOL \
    servers.office.kind=oxool servers.office.allowIps=192.0.2.10/32
jt-zbr-doc-config set servers.cool.url=https://cool.example.com servers.cool.name="Collabora Online" \
    servers.cool.kind=collabora servers.cool.allowIps=192.0.2.11/32 servers.cool.maxDocs=40
jt-zbr-doc-config set servers.cool.default=true                    # move a server to the top of the list
jt-zbr-doc-config set strategy=format servers.office.formats=odt,ods,odp servers.cool.formats=docx,xlsx,pptx
jt-zbr-doc-config set servers.office.enabled=false                 # disable a server
jt-zbr-doc-config set zimbraUrl=https://mail.example.com
jt-zbr-doc-config set allowedFormats=docx,xlsx,pptx,odt,ods,odp     # empty value: built-in office formats
jt-zbr-doc-config set viewOnly=true maxSizeMB=50 tokenTtlMin=480 openIn=window zimbraDocs=yield
jt-zbr-doc-config set hideZimbraDocs=false                         # show Zimbra's own Edit / Zimbra Docs again
jt-zbr-doc-config unset servers.office                             # remove a server
jt-zbr-doc-config regenerate                                       # new access token key
jt-zbr-doc-config show > settings.json; jt-zbr-doc-config import settings.json
```

| Key | Values |
|---|---|
| `servers.<id>.name` / `.kind` / `.url` / `.allowIps` | name; `oxool`, `collabora` or `ncods`; `https://` URL; CIDR list separated by commas. A new id adds a server |
| `servers.<id>.enabled` / `.use` / `.maxDocs` / `.formats` | `true` / `false`; `true` / `false` (only ticked servers); 0 to 10000 (0 = no limit); extensions separated by commas, empty = every type the server offers |
| `servers.<id>.default` | `true` moves the server to the top of the list |
| `strategy` | `priority`, `balance`, `format` or `fixed` |
| `allowedFormats` | extensions separated by commas, empty = built-in list |
| `viewOnly` | `true` / `false` |
| `maxSizeMB` / `tokenTtlMin` | 1 to 1024 / 5 to 1440 |
| `openIn` | `tab` (Zimbra tab) or `window` (new browser tab) |
| `zimbraDocs` | `offer` or `yield` |
| `hideZimbraDocs` | `true` (default) / `false` |
| `zimbraUrl` | `https://host[:port]`, empty = worked out by Zimbra |

`set` changes all given values together; if one is invalid nothing is saved. If the settings were changed in the
meantime (in the console or by another command), nothing is saved. Which COS see the zimlet at all is set with the
installer (`--cos <name>`, `--all-cos`) or with `zmprov mc <cos> +zimbraZimletAvailableZimlets +jt_zbr_doc`.

## Making the document server reachable from the internet

Users outside the office need to reach the document server from their browser. Done this way, the document server can
still read no file without an access token from Zimbra:

1. **WOPI host allow list: only the Zimbra external URLs** (see above). This is the most important step: with the
   default private-network entries, anybody could make the document server fetch documents from any host in your
   internal network.
2. **Publish only what browsers need**, through a reverse proxy:
   - from the internet: `/browser/` (editor pages; the first request is a POST) and the editing connection over
     **WebSocket**, plus downloads and inserted pictures: `/oxool/` (OxOOL) or `/cool/` (COOL);
   - LAN only (blocked at the reverse proxy): the conversion service (`/oxool/convert-to`, `/cool/convert-to`), the
     admin console (`/oxool/adminws`, `/browser/dist/admin/`; COOL: `/cool/adminws`, `/browser/*/admin/`),
     `/cool/getMetrics` (COOL), `/hosting/discovery` (read by the mailbox servers).
   - Behind a reverse proxy the document server sees the proxy's address for every client, so its own `net.post_allow`
     list no longer protects the conversion service; block it at the reverse proxy.
   - **NCODS**: from the internet `/hosting/wopi/` (editor pages, POST), `/web-apps/`, `/sdkjs/`, `/sdkjs-plugins/`,
     `/fonts/`, `/dictionaries/`, `/cache/files/`, the editing connection `/doc/` (WebSocket) and the versioned paths
     `/<version>/...` (for example `/9.3.8-.../`). LAN only: `/hosting/discovery`, `/hosting/capabilities`,
     `/cool/convert-to` and `/lool/convert-to` (they convert files **without any token**), `/converter`,
     `/ConvertService.ashx`, `/coauthoring/CommandService.ashx`, `/command`, `/docbuilder`, `/healthcheck`, `/admin`,
     `/example`, `/info`, `/internal`. The editor page builds its own address from `X-Forwarded-Proto` and
     `X-Forwarded-Host`, so the reverse proxy must send both.
   - **NCODS, convert then edit** (0.9.1): `/hosting/wopi/convert-and-edit/` and `/hosting/wopi/convert-and-edit-handler`
     are called only by the mailbox servers. Allow these two paths from the mailbox servers' addresses only, and leave the
     query string out of the reverse proxy's access log for them: the status URL carries the conversion's access token,
     and anybody who has that URL can use the token through NCODS (read the original file, start its conversion) until
     it expires (10 minutes).
3. **Only Zimbra may embed the editor** (OxOOL default: its own pages and the WOPI host; add nothing else).
4. **TLS everywhere**: HTTPS with a valid certificate and HSTS on the reverse proxy; the document server checks
   Zimbra's certificate (`ssl.ssl_verification=true` on OxOOL and COOL, `NODE_EXTRA_CA_CERTS` with TLS
   checks left on for NCODS; see above); the document server's own port
   (9980) reachable only from the reverse proxy (`ssl.termination` when TLS ends at the proxy).
5. **Limits**: connections and requests per source address on the reverse proxy; the document server's maximum file
   size (`storage.wopi.max_file_size`) and document limits.
6. **Web application firewall**: the WebSocket path must pass (connection upgrade, long-lived connections, no request
   body rules on it); keep the rules on everything else. If Zimbra itself is behind a WAF, the document server's WOPI
   requests must pass too: POST bodies up to the maximum file size and the `X-WOPI-*` headers.
7. **Admin console**: strong password, LAN only; keep the document server up to date.

On the Zimbra side, the allowed source IP addresses of the document server stay the only addresses whose WOPI calls are
accepted, and each call is checked with the proof key.

## Upgrade

Run the installer of the new version on every mailbox server:
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-doc-v<new-version>/jt-zbr-doc-install.sh
bash jt-zbr-doc-install.sh
```
Settings and the COS selection are kept. mailboxd is restarted (after asking) only if the extension changed. Users
reload the web client afterwards.

With several mailbox servers, upgrade all of them together. While 0.9.1 and older versions run side by side,
converting a file whose mailbox is on a server that still runs 0.9.0 fails, and the 0.9.0 server lists "Request
between mailbox servers without a valid signature" under Unusual use (0.9.1 signs the new conversion headers, which
0.9.0 does not know).

## Uninstall

```
bash jt-zbr-doc-install.sh --uninstall          # add --purge to delete the settings copy and the unusual use list too
```
Removes the zimlets (from every COS), the Administration Console page, the command line tool and the extension, and
asks before restarting mailboxd. The settings in LDAP are removed with the page; without `--purge` they come back from
the local copy on a later install. Documents in the Briefcase are not touched.

## Troubleshooting

### Users do not see the plugin

The installer enables the zimlet in the COS you name. An account that has its **own** `zimbraZimletAvailableZimlets`
list ignores the COS list. The server checks the same list, so such users get "Online documents are not enabled for your
account". `jt_zbr_doc` is the Classic web client zimlet, `jt_zbr_doc_modern` the Modern one (Network Edition).

**1. Find the accounts that have their own list** and look at the list of one of them:

```
su - zimbra -c "zmprov sa '(zimbraZimletAvailableZimlets=*)'"                    # accounts with their own list
su - zimbra -c "zmprov ga user@example.com zimbraZimletAvailableZimlets"         # the list of one account
```

`zmprov ga` also shows the values inherited from the COS; only the `zmprov sa` search tells which accounts have their
own list. A value `-jt_zbr_doc` in an account's list means the zimlet was turned off for that account on purpose: do not
just add it. If the user should get it after all, remove that value first (`-zimbraZimletAvailableZimlets -jt_zbr_doc`,
the same for `-jt_zbr_doc_modern`).

**2. Add the zimlets for one account.** Only for an account that the `zmprov sa` search above lists: an account without
its own list would get a list with only these values and lose the other zimlets of its COS. The account's other zimlets
stay as they are:

```
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_doc"
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_doc_modern"
```

**Resetting the account's list instead** (not needed for this plugin):
`su - zimbra -c "zmprov ma user@example.com zimbraZimletAvailableZimlets ''"` removes the account's own list, so the
account follows its COS list again. It removes **all** of the account's own zimlet choices, including zimlets turned off
for it on purpose (`-name`), so the account then gets every zimlet of its COS. Check the list with `zmprov ga` first and
use it only when that is what you want.

Users reload the web client afterwards.

### Modern web client: no Modern zimlet starts on Zimbra 10.1.23

Zimbra 10.1.23 moves the Modern web client to Modern UI 5.0.0. Some of Zimbra's own older Modern zimlets
(`zimbra-zimlet-nextcloud`, `zm-x-zimlet-undosend`, `zimbra-zimlet-webex`, `zimbra-zimlet-eml-export`,
`zimbra-zimlet-anyframe`) fail to start there. Because the server loads all Modern zimlets as one bundle, then **no**
Modern zimlet starts: not jt-zbr-doc's and not Zimbra's own 5.x zimlets either. The Classic web client is not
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

### Printing

Printing works when the document is open in a browser tab of its own. Inside a Zimbra tab the editor runs in a
sandboxed frame and the browser blocks printing; use **Open in new browser tab (to print)** in the tab's toolbar, or
download the document as PDF from the editor and print that.

### Known issue: file name hard to read in edit mode

In edit mode OxOffice Online (OxOOL) shows the file name in dark text on its blue header bar. This is OxOOL's own styling; the plugin
cannot change it. An OxOOL administrator fixes it on the OxOOL server:

1. Append this rule to the end of `/usr/share/oxool/browser/dist/branding.css`:

   ```css
   .main-nav[class*="-color-indicator"] #document-name-input:disabled,.main-nav[class*="-color-indicator"] #document-name-input:not(:focus):not(:hover){color:var(--nav-color-main-text,#fff) !important;-webkit-text-fill-color:var(--nav-color-main-text,#fff);opacity:1}
   ```

2. Restart OxOOL (`systemctl restart oxool`). OxOOL caches its browser files, so the change shows only after a restart.
   Users then reload the editor.

`branding.css` belongs to the OxOOL package: an OxOOL upgrade replaces it and the rule is gone. Keep the rule in a file
of your own (for example `/etc/oxool/jt-branding-docname.css`) and append it again after every OxOOL upgrade:

```sh
cat /etc/oxool/jt-branding-docname.css >> /usr/share/oxool/browser/dist/branding.css
systemctl restart oxool
```

The OxOffice Online screenshots in this README were taken with the rule in place. Collabora Online is not affected.

## Security and privacy

### Who may open what

- **The user comes only from the Zimbra session.** No field of a request names an account. Delegated sessions (an
  administrator's "view mail") are refused, and the account must be active and have the zimlet enabled; all of this
  is checked on the server.
- **Zimbra's own permissions decide.** Files are read and saved as the user who opened them, on the mailbox of the
  owner, through Zimbra's permission checks: a read-only share can only be viewed, a revoked share cannot be saved any
  more. "No such file" and "no permission" give the same answer, so file ids cannot be probed.
- **Editing needs everything at once**: write permission, a format the server can edit, and "View only" off. Mail
  attachments are always read only; the server refuses any write to them.
- Every user request needs the CSRF token and a custom request header (cross-site requests cannot send it).

### Tickets and access tokens

- **Open** returns a **one-time ticket**: 32 random bytes, valid 60 seconds, usable once, bound to the account, kept
  only in the memory of that mailbox server. The web client posts it in a form body, never in a URL. Each account may
  open at most 60 documents and save at most 20 attachments a minute, and hold at most 30 unused tickets.
- The host page checks that the signed-in account is the ticket's account and creates the **access token** for the
  document server: signed with HMAC-SHA256 and bound to the user, the file (Briefcase item, or message and attachment
  part), the mode (view or edit), the document server and an expiry (default 10 hours, at most 24), with a random id.
- The token key is derived from Zimbra's own server key (`zimbraAuthTokenKey`) and a generation number. Nothing
  secret is stored in the settings. **Generate new key** makes every token invalid: at once on the mailbox server where it is pressed,
  within a minute on the others (see [How soon a change takes effect](#how-soon-a-change-takes-effect)).
- The Zimbra login token is never given to the document server.
- The access token reaches the editor in a form body. The WOPI protocol then has the document server send it in the
  query string of its calls to Zimbra, so Zimbra's own access log (`/opt/zimbra/log/access_log.*`, readable by zimbra
  only) and the logs of any proxy in front of Zimbra contain it: keep such logs readable by administrators only. A
  token is good for one file and one user, and expires.

### Requests from the document server

Every WOPI call is checked in this order: token signature and expiry → the token is for the requested file → source
address on the server's allow list (empty refuses everything) → **proof key** (RSA SHA-256 signature with the keys from
the server's discovery, current and previous key, timestamp within 20 minutes, URL built from the configured Zimbra
external URL; keys shorter than 2048 bits are refused) → the account is still active and still has the zimlet → the
permissions are checked again, as the user, on every call.

- **Source address**: the address of the network connection itself, not one a request header can set. When that
  address is one of Zimbra's trusted proxies (`zimbraMailTrustedIP`), the address the proxy added to
  `X-Forwarded-For` is used, read from the right through trusted proxies only (entries further left can be written by
  the client). When the connection's address cannot be read, the request is refused. Logs use the same address.
- **Saves**: the WOPI lock is checked; when the document was changed in the meantime the save is refused with a
  conflict instead of overwriting the newer version; every save is a new revision; the size limit applies. Creating,
  renaming and deleting files through WOPI is not supported.
- **Locks**: a read-only token cannot take, refresh, replace, release or read a lock. A lock belongs to the document
  server that took it: requests of another document server get a conflict, also with the same lock id. An editing
  session whose write permission was withdrawn can still release its own lock, nothing else.
- **Discovery and conversion** use only the configured URL: no redirects, 10 second timeouts, at most 5 MB for discovery.
  The host name is resolved once and the connection goes to exactly the addresses that were checked (link-local and
  multicast addresses refused); certificate and host name are checked as well.

### The host page

- POST only, with the Zimbra session and the ticket. Response headers: `Cache-Control: no-store`,
  `Referrer-Policy: no-referrer`, `X-Content-Type-Options: nosniff`, `X-Frame-Options: SAMEORIGIN`,
  `Cross-Origin-Opener-Policy: same-origin`, and a Content Security Policy with `default-src 'none'`, the document
  server as the only frame and form target, `frame-ancestors 'self'`, scripts and styles only with a per-response nonce.
- The page drops `window.opener`, so the editor cannot navigate the Zimbra tab that opened it. Inside a Zimbra tab the
  editor runs in a sandboxed frame that cannot navigate the Zimbra page. The file name is HTML-escaped. Messages from
  the editor are accepted only from the document server's origin and the editor frame.

### Several mailbox servers

- A WOPI call for a mailbox on another server is forwarded after the checks above, signed with HMAC-SHA256 (key derived
  from Zimbra's server key) over method, path, query, time, length, a hash of the body, the WOPI headers that are passed
  on and a one-time nonce; at most 60 seconds old, and each nonce is accepted once.
- The target comes only from Zimbra's server list, never from the request. The receiving server checks the signature
  before it reads the body, then checks the token and the permissions again.
- **HTTPS only.** Such calls carry the access token and the file, so the other server's certificate must come from an
  authority in the Zimbra trust store (Zimbra's own CA is there after `zmcertmgr deployca`; restart
  mailboxd after adding a CA, it reads the trust store only when it starts) and must contain that
  server's `zimbraServiceHostname`, whatever `ssl_allow_untrusted_certs` and `ssl_allow_mismatched_certs` say. A server
  with `zimbraMailMode` `http` cannot be used. Otherwise nothing is sent, the document does not open, and `mailbox.log`,
  the system log (`event=fwd status=failed reason=...`) and **Unusual use** name the server and the reason:
  `https_required`, `tls_name` or `tls_untrusted`. To check, on each mailbox server as zimbra, for every other one:
  `openssl s_client -connect mbox2.example.com:8443 -verify_hostname mbox2.example.com </dev/null | grep Verif` (with
  the port in that server's `zimbraMailSSLPort`; add `-CAfile` for Zimbra's own CA).

### How soon a change takes effect

| Change | On the mailbox server where it was made | On the other mailbox servers |
|---|---|---|
| Settings: new key, server turned off, addresses, view only, file types | at once | within 60 seconds |
| The same while LDAP cannot be read there | at once | not before LDAP answers; after 10 minutes without LDAP no document server is used at all |
| Folder shares | at the next request (checked on the owner's mailbox server) | the same |
| Account closed or locked, zimlet taken away from the account or COS, group membership | at the next request | when Zimbra's own cache expires: up to 15 minutes (`ldap_cache_account_maxage`, `ldap_cache_cos_maxage`, `ldap_cache_group_maxage`), or at once with `zmprov flushCache -a account`, `cos`, `group` |

A document that is already open stays visible in the editor; what stops is every further call of the document server
(reading, saving, locks).

### Settings

- Only **global administrators** can change the settings, only on the admin port, with the CSRF token and the custom
  header; delegated administrators are refused. Every change is written to the system log (`event=admin`).
- **Signed settings** (since 0.9.2). The settings are stored in LDAP as the configuration of the admin zimlet, and
  Zimbra's ConfigureZimletRequest lets any delegated administrator replace that configuration past the settings page.
  Up to 0.9.1 a delegated administrator could therefore change the settings, for example add a document server of
  their own (access tokens and file contents would go there) or widen its allowed addresses; upgrading is recommended.
  The extension now signs what it saves (HMAC-SHA256, key derived from `zimbraAuthTokenKey` like the token keys) and
  uses stored settings only with a valid signature and not older than the revision in use. Anything else is not used,
  not even to turn something off: the last good settings stay (every mailbox server keeps a local copy), the event is
  recorded as unusual use (`settings_rejected`, high) and the settings page shows a warning.
- The command line tool runs as root only; its settings code runs as zimbra. Users never receive the settings, only
  the file types and options the web client needs.

### Logs and unusual use

- **System log** (`syslog`, facility user, tag `jt-zbr-doc`: `/var/log/syslog` on Ubuntu, `/var/log/messages` on RHEL)
  and `mailbox.log`: opens, saves, conflicts and refusals with the reason (`deny`, `proof_fail`, `ip_deny`, `token_bad`),
  forwarded calls and settings changes, with user, file name and source address. **No file content, tokens or URL query
  strings** in these lines. At most 120 lines a minute, with a separate budget for high-risk events so that a flood of
  other events cannot hide them.
- **Unusual use**: requests without a valid CSRF token, invalid or foreign tokens, proof-key failures, calls from
  addresses not on the allow list, delegated sessions, used or expired tickets, settings calls on the wrong port or by
  accounts that are not global administrators, and bursts of opened documents. They go to the system log, Zimbra's
  `audit.log` and the **Unusual use** tab of the Administration Console (kept 30 days, zimbra only). The same event
  from the same user or address within 10 minutes is counted on one entry.
- **Recent sessions** in the Administration Console: account, file name, time and document server of the last 200
  opens and saves (memory only, no content).

### Checked for every release

- **Unit tests** (429): access tokens, proof keys, address lists, file names and ids, settings, discovery, signatures
  of forwarded calls, limits, and choosing among several document servers.
- **Tests on a test server, once with each document server** (OxOOL and COOL 170 each, NCODS 183): the user
  and admin interfaces, the host page headers, WOPI calls with forged, expired or foreign tokens, from addresses not on
  the allow list, without or with forged or old proof keys, forwarding without a valid signature; editing and saving,
  conflicts, read-only and revoked shares, attachments, view only, a new key, unreadable settings, and the logs.
- **Two document servers at once** (OxOOL with COOL or with NCODS, 34 checks): failover and return, spreading the load, by
  file type, only ticked servers, a shared document staying on its server, and a server that can only view a format.
- **Requests between mailbox servers** (12 checks): signature, length, body hash, replay and size checks before the
  body is read, and the server choice made on the owner's mailbox server.
- **The Classic web client and the Administration Console** in a real browser (62 to 63 checks per document server).
- **Source code scans**: Semgrep (Java, JavaScript, secrets and security-audit rule sets), SpotBugs with FindSecBugs,
  ShellCheck, every regular expression against long hostile inputs, and the ES3 syntax check that Zimbra's server-side
  zimlet compiler needs; on GitHub, CodeQL scans every change. A new finding fails the release check.
- **The installer** checks the package's SHA-256, never follows symbolic links, writes in zimbra's directories only as
  zimbra, keeps the extension directory owned by root, and checks COS names from LDAP before using them.
- Every release is installed and verified on a production mail server before it is published. See
  [SECURITY](../../SECURITY.md) to report a problem.

## Limitations

- Supported document servers: OxOffice Online (OxOOL), Collabora Online (COOL) and Nextcloud Office Document Server
  (NCODS, over WOPI). ONLYOFFICE Docs through its own API is not supported.
- NCODS saves only when the last editor closes the document (see
  [NCODS](#nextcloud-office-document-server-ncods)). If the Briefcase file gets a newer version while someone edits
  it (for example an upload in Zimbra), the edit is saved as a separate document next to it, "name (conflicting
  edit).docx", and the newer version stays as it is; nobody is told in the editor, so look for such copies. (OxOffice
  Online and Collabora Online show the conflict in the editor at the next save.)
- No new blank documents, no "Save as" and no renaming from the editor.
- Mail attachments are view only; to edit one, save it to the Briefcase.
- The Modern web client part is checked on running Network Edition 10.1.22 and 10.1.23 servers (Briefcase,
  narrow windows, two people editing one document with Collabora Online), but not in every combination of screen and
  document server. Use `--no-modern` to install the Classic web client part only. The Modern web client opens documents in
  a new browser tab, in narrow windows in the same tab.
- Zimbra NE 10.1.23 moves the Modern web client to Modern UI 5.0.0. The Modern part is tested on NE 10.1.23 with
  Modern UI 5.0.0, and Modern UI 4.x (10.1.22) keeps working; the Classic web client is not affected. On 10.1.23 some of
  Zimbra's own older Modern zimlets stop every Modern zimlet from starting: see [Modern web client: no Modern zimlet starts on Zimbra 10.1.23](#modern-web-client-no-modern-zimlet-starts-on-zimbra-10123).
- Several mailbox servers: forwarding is built in and tested for its checks, but not yet on an installation with more
  than one mailbox server.
- With several document servers, open documents are counted on each mailbox server separately (set the limits with some
  room when there are several mailbox servers), and documents that are only read stop counting 5 minutes after they
  were loaded. A document that is open on a server that went down cannot be opened until the server is back.
- Recent sessions and unusual use are shown per mailbox server (the server the Administration Console is connected to).

## Building from source

Only needed for development. `release.sh` builds the release assets into `dist/release/` (package, installer,
SHA256SUMS). It needs JDK 17 and these jars from a Zimbra server (`/opt/zimbra/lib/jars/`) in
`extension/lib-compile/`: `zimbrastore.jar`, `zimbracommon.jar`, `zimbraclient.jar`, `zimbrasoap.jar`,
`javax.servlet-api-3.1.0.jar`, `json.jar`, `mail-1.4.7.jar`, `activation-1.1.1.jar`, `guava-28.1-jre.jar`,
`commons-lang-2.6.jar`, `log4j-api-2.17.1.jar`, `log4j-core-2.17.1.jar`, `httpclient-4.5.14.jar`,
`httpcore-4.4.16.jar`, `commons-logging.jar` (versions as shipped with Zimbra 10.1). The jars
are used for compiling only and are not part of this project.

## License

[GNU Affero General Public License v3.0](../../LICENSE) (AGPL-3.0-only).

## Disclaimer

This project is not affiliated with or endorsed by Synacor, Inc. (Zimbra) or the makers of OxOffice Online. Zimbra and
other names are trademarks of their respective owners. Use at your own risk and test in a non-production environment
first.
