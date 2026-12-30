# Changelog — jt-zbr-dlp

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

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
