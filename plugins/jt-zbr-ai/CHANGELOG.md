# Changelog — jt-zbr-ai

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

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
  reply window. Nothing is ever sent.
- Live progress (thinking / writing, seconds, tokens, the text as it is written), cancel at any time.
- Classic web client (bar above each message, "AI" toolbar button, "AI assistant" right-click submenu, "AI draft" in
  the reply window) and Modern web client (bar, message "more" menu); English, 繁體中文, 日本語.
- Administration Console page: AI servers, a model per feature from the server's list, thinking mode, timeouts, COS,
  limits; running requests with Stop; statistics with charts.
- One installer for Open Source and Network Edition; settings kept across reinstalls (local copy, API keys encrypted).
- Independent security review of the whole plugin before release; its findings are fixed (limits on what an AI server
  may send back, a time limit per job, no stuck jobs on hostile answers, clean draft headers, no mail content in logs).
