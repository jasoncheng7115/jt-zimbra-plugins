# Changelog — jt-zbr-ai

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 0.1.1

**Security** (please upgrade):
- A crafted mail could make the AI check fail: a long `a.a.a...` in the text overflowed the stack in the domain matching
  on the server, so the message could not be checked. Every regular expression was rewritten or bounded, and a check
  now runs each of them against long hostile inputs; the live preview and the foreign-sentence check are linear now.
- The AI reads the HTML part the user sees (it read the plain-text part, which can say something else); a plain-text
  part that differs is reported.
- Better detection of hidden instructions: tiny, white-on-white, transparent, off-screen and CSS-class-hidden text,
  Unicode tags and more invisible characters; quotes, sender names, attachment names and link texts are checked for
  instructions to an AI too.
- Phone and account numbers in an answer must also be in the mail; domains are matched as whole names; the AI's advice
  no longer contains any link, e-mail address or phone number.
- Reply drafts: earlier messages are not used when the sender was not in the thread before; the recipients are shown
  before saving and a Reply-To that is not the sender is pointed out; a draft that repeats a long passage of an earlier
  message is pointed out; at most 100 saved drafts per user and day.
- External AI servers must use `https`, and the query part of links (one-time tokens) is removed before sending.
  Retry waits never go past the job's time limit.
- On a shared server, lookalike warnings no longer name other customers' domains.
- Installer: COS names from LDAP are checked before use; in zimbra's settings directory it writes only as zimbra; the
  extension directory is owned by root.

**New**:
- **Unusual use**: suspicious or refused requests, messages outside the own mailbox, delegated sessions, limits reached,
  bursts and more go to the system log (`syslog`, tag `jt-zbr-ai`) and Zimbra's `audit.log`, and to a new **Unusual use**
  tab in the Administration Console (CSV download, number of warnings of the last 24 hours on the tab).
- The daily statistics can be downloaded as CSV.
- A message opened in a new window has the bar and the toolbar **AI** button too; a reply in a new window has **AI draft**.
- The bars shrink to the visible width when the page or the reading pane gets narrower (Zimbra fixes the width of some
  HTML mails).
- Markdown in AI answers (`code`, **bold**) is shown properly.
- Administration Console: rows of the running requests have the same height; display name on the Admin Extensions page.
- Documentation: README and Pages describe the security in full (no reading of other people's mail, prompt injection,
  permissions, unusual use, what is checked for every release).
- The release check runs Semgrep, SpotBugs + FindSecBugs, ShellCheck, an ES3 syntax check and a regular-expression
  stress test; CodeQL scans the code on GitHub.

mailboxd needs a restart (the installer takes care of it).

## 0.1.0

First release.

- **AI check** (safe, suspicious, malicious) of one message or a whole conversation: fixed program checks (lookalike
  domains of your own domains and of other senders in the thread, Reply-To, SPF / DKIM / DMARC, PMG score, link text
  versus target, IP links, dangerous attachments, hidden text and instructions to the AI) shown separately from the AI;
  the checks can only make the result stricter; links and addresses the AI made up are removed. Replies are judged by
  their newly written text; links rewritten by mail gateways' link protection are recognised.
- **Thread summary**: overview, decisions, open questions, action items, deadlines, each with message numbers; long
  threads in parts, then merged.
- **Translation** of a message (subject and newly written text) into eleven languages, line breaks kept, long mail in
  parts.
- **Reply draft**: tone, language and an instruction; edit, then save as a draft and open it; "AI draft" in the Classic
  reply window. Nothing is sent automatically.
- Live progress (thinking / writing, seconds, tokens, the text as it is written), cancel at any time.
- Classic web client (bar above each message, "AI" toolbar button, "AI assistant" right-click submenu, "AI draft" in
  the reply window) and Modern web client (bar, message "more" menu); English, 繁體中文, 日本語.
- Administration Console page: AI servers, a model per feature from the server's list, thinking mode, timeouts, COS,
  limits; running requests with Stop; statistics with charts.
- One installer for Open Source and Network Edition; settings kept across reinstalls (local copy, API keys encrypted).
- Independent security review of the whole plugin before release; its findings are fixed (limits on what an AI server
  may send back, a time limit per job, no stuck jobs on hostile answers, clean draft headers, no mail content in logs).
