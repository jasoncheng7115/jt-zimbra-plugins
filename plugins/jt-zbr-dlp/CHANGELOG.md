# Changelog — jt-zbr-dlp

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 0.5.0

- Security: the programs that read PDF files and pictures now run isolated. They see only the programs of the system and the one file they read, but
  no mailbox data, no keys and no other processes, and they have no network. The limits for time and memory are the same as before. Nothing has to be
  set up on Ubuntu 22.04 and no further package is needed.
- Administration console: a warning appears where the system does not allow isolated processes. Files are then read as in 0.4.0.

## 0.4.0

- New: the tab shows how many mails wait for your approval, for example **Outgoing mail approval (3)**. In the Classic web client the tab also changes
  its colour, as Zimbra does it on the tab Mail for new mail; in the Modern web client the number has a coloured badge.
- Classic web client: a tab with such a notice in the menu **More** gives the colour to the menu.
- Fixed: the page uses the whole width of the window; the button "Refresh" is at the right end.

## 0.3.1

- Classic web client: when the window is too narrow for all tabs, the ones without room now go into a menu **More** at the end
  of the row. Until now they were cut off and could not be reached. The open tab always stays visible.
- Documentation: what users may notice while the mail service reloads after a change of the mode.

## 0.3.0

- New, off by default: text recognition (OCR) for pictures and scanned pages, also in PDF, Office and ZIP files. It runs on the mail server itself
  and needs the packages `tesseract-ocr` with the languages you choose and `poppler-utils` on every mailbox server.
- Mail waits for it only when a rule about the content may depend on a picture. What is found this way, and what could not be read in time, is
  decided by a person.
- The page "Content check" shows missing packages and measures how long your server takes for one page.
- Improved: scanned pages that are stored in several strips are noticed as well.
- Improved: files embedded in Office files are checked; what cannot be read in them counts as not checked.
- With text recognition on, Office files with drawings that cannot be read (EMF, WMF) count as not checked. The rule "Files that cannot be checked" then fits them.

## 0.2.0

- New, off by default: the text of PDF files is checked like other files. Needs the package `poppler-utils` of the operating system on every
  mailbox server. Scanned pages and pictures stay marked as not checked.
- New, off by default: an AI server of your choice (OpenAI-compatible) checks the whole mail against company rules in plain words. Used by rules
  with the condition "AI", asked only when their other conditions fit. The AI never refuses mail: a person decides.
- Both are set on the new page "Content check" of the Administration Console, with a field to try out the AI.

## 0.1.1

- Changed: the page for approvals has a tab of its own instead of a place in Preferences: "Outgoing mail approval" in the main menu of the
  Classic web client, and below Mail in the Modern web client.
- Improved: every button has an icon; main actions are blue, actions that delete mail or settings are red.
- Improved: rules and settings in the Administration Console are arranged in aligned columns, with the hints below the fields.

## 0.1.0

- First version: mail to recipients outside is checked against rules (file types, content, ID card numbers (one letter and nine digits), card numbers, words, size,
  number of recipients) and recorded, held for approval or refused. Held mail stays in Zimbra's own mail queue. Pages for approvers and senders in
  the Classic and Modern web client and on a page of its own; page in the Administration Console; several servers.
