# Changelog — jt-zbr-doc

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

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
