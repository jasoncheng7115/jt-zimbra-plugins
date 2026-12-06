# jt-zbr-ai v0.1.0

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Part of [jt-zimbra-plugins](../../README.md).

An **AI assistant for Zimbra mail**, in the **Classic and Modern web client**: is this message phishing, what is this
long thread about, what does this foreign-language mail say, and a first draft of the reply. It uses an AI server **you** run (for example Ollama on your own
GPU); a cloud AI service is possible but off by default. Nothing happens unless the user clicks, and nothing is ever
sent or deleted by the AI.

## Features

- **AI check: safe, suspicious or malicious** — for one message or for a **whole conversation**.
  - **Fixed checks first, done by the program, not by the AI**: display name versus address, lookalike domains (of your
    own domains, and of other senders in the same thread), Reply-To on another domain, SPF / DKIM / DMARC, the PMG
    spam score if Proxmox Mail Gateway is in front, links whose text differs from the real target, links to IP
    addresses, `@` tricks, short links, dangerous attachments (programs, `.pdf.exe`, macros, HTML), hidden text and
    instructions aimed at the AI.
  - The AI result and the fixed checks are shown **separately**. The checks can only make the verdict stricter: if the
    AI says "safe" but a check found something serious, the message is shown as "suspicious".
  - **Links and addresses the AI made up are removed**: a sentence that names a link, address or IP that is not in the
    mail is dropped, and the user sees how many were.
  - Replies are judged by what was **newly written**; the quoted history is only context. Links rewritten by mail
    gateways (Microsoft Safe Links, Proofpoint, Mimecast, MailCloud …) are recognised instead of reported as fakes.
  - **Whole thread**: every message goes through the fixed checks; the AI reads the newest messages (10 by default)
    and names the message that looks hijacked or impersonated.
- **Thread summary** — overview, decisions, open questions, action items (who, what, by when) and deadlines, each point
  with the number of the message it comes from. Long threads are summarised in parts and merged. Unusual things
  (changed bank details, a new or lookalike sender) are pointed out.
- **Translation** — the subject and newly written text of a message in the language the user picks (Traditional or
  Simplified Chinese, English, Japanese, Korean, Vietnamese, Thai, Indonesian, German, French, Spanish); line breaks are
  kept, long mail is translated in parts, and links that are not in the original are removed.
- **Reply draft** — choose the tone (formal, friendly, concise), the language (same as the message, or Traditional
  Chinese, English, Japanese) and give a short instruction ("decline politely, suggest next week"). The text can be
  edited, then saved as a **draft** and opened in the reply window. In a reply window, **AI draft** writes the text
  at the top of the mail. **Nothing is ever sent**: the user checks and sends it.
- **Live progress** — the bar shows whether the AI server is still busy, the AI is thinking or writing, with seconds
  and tokens, and the text as it is written (unchecked links are hidden until the answer is complete). Cancel at any
  time.
- **Everywhere in the web client** — a bar above each message, an **AI** button in the mail toolbar, an **AI assistant**
  submenu in the right-click menu, **AI draft** in the reply window. The Modern web client has the bar and the
  message "more" menu.
- **Administration Console page** (Home > Configure > jt-zbr-ai, global administrators only):
  - AI servers (up to five), a model per feature picked from the server's model list, thinking mode, timeouts, which
    COS may use which feature, limits per user and per server.
  - **Running requests**: who is using what right now, with a **Stop** button.
  - **Statistics**: requests, success rate, average time, users, flagged messages and tokens, with charts per day.
- **User interface in three languages**: English, 繁體中文, 日本語. The AI answers in the user's language.

## Screenshots

### Classic web client

**AI check of a phishing message: the fixed checks and the AI, shown separately**

![AI check of a phishing message: the fixed checks and the AI, shown separately](docs/screenshots/verdict-en.png)

**The whole thread: the message from a lookalike sender is named (#4)**

![The whole thread: the message from a lookalike sender is named (#4)](docs/screenshots/thread-en.png)

**Thread summary with the message numbers**

![Thread summary with the message numbers](docs/screenshots/summary-en.png)

**Translation, with the target language**

![Translation, with the target language](docs/screenshots/translate-en.png)

**Reply draft: tone, language and an instruction; edit, then save as a draft**

![Reply draft: tone, language and an instruction; edit, then save as a draft](docs/screenshots/reply-en.png)

**"AI draft" in a reply window**

![AI draft in a reply window](docs/screenshots/compose-en.png)

**Right-click menu → AI assistant**

![Right-click menu: AI assistant](docs/screenshots/menu-en.png)

### Modern web client

**Modern web client: AI check above the message body**

![Modern web client: AI check above the message body](docs/screenshots/modern-verdict-en.png)

**Modern web client: thread summary**

![Modern web client: thread summary](docs/screenshots/modern-summary-en.png)

### Administration Console

**Settings: AI server, model from the server's list, thinking mode**

![Settings: AI server, model from the server's list, thinking mode](docs/screenshots/admin-settings-en.png)

**Running requests, with Stop**

![Running requests, with Stop](docs/screenshots/admin-jobs-en.png)

**Statistics**

![Statistics](docs/screenshots/admin-stats-en.png)

## How it works

```
 browser (Classic / Modern)            Zimbra mailbox server                       your AI server
 click "AI check" ──── session + CSRF ──► extension: reads the message      ──────► OpenAI-compatible /v1
 live progress   ◄──── poll every 1 s ──  from the user's own mailbox,               (Ollama, vLLM, llama.cpp,
                                          fixed checks, prompt, streaming  ◄──────   LM Studio, a cloud service)
                                          answer, removes made-up links
```

- The browser never talks to the AI server. The extension reads the message from the **user's own mailbox** only,
  sends the AI only what is needed (headers that matter, the newly written text, links, attachment names), and checks
  the answer before showing it.
- The mail content is treated as untrusted data in a marked block; instructions inside a mail are ignored and reported.
- One request per user at a time; a limit of requests running at once per mailbox server, a queue and a daily limit per
  user protect the AI server.
- Settings are stored in Zimbra LDAP, so every mailbox server uses the same settings; API keys are encrypted.

## Requirements

- **Zimbra 10.1**, Open Source or Network Edition (tested: OSE 10.1.21, NE 10.1.22). The Modern web client part is
  installed only where it exists (Network Edition).
- **An AI server with an OpenAI-compatible API** (`/v1/chat/completions`, `/v1/models`): Ollama, vLLM, llama.cpp
  server, LM Studio, or a cloud service. Tested with **Ollama** and **gemma4:26b**; models of the Gemma 4 and Qwen 3
  families or newer are recommended for Chinese and Japanese.
- **Network**: every mailbox server must reach the AI server (for Ollama TCP 11434). Users' browsers do not.
- Structured answers (`response_format` json_schema) are used when the server supports them, otherwise plain JSON.

## Installation

Run as **root** on **every mailbox server**:
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-ai-v0.1.0/jt-zbr-ai-install.sh
bash jt-zbr-ai-install.sh --cos default
```
The installer downloads the package of the same version, checks its SHA-256, installs the extension, the Administration
Console page and the zimlets (Modern only on Network Edition), and asks before restarting mailboxd (webmail, IMAP and
ActiveSync stop for one to two minutes).

`--cos <name>` (repeatable) or `--all-cos` chooses who gets the zimlet; without it the zimlet is installed but enabled
for no COS, so you can set up the AI server first. Other options: `--yes` (restart without asking), `--no-restart`,
`--package <file>` (install from a downloaded package), `--no-modern` (Classic web client only). `--help` shows all.

Then, in the **Administration Console → Home → Configure → jt-zbr-ai**:
1. Add the AI server, for example `http://192.0.2.40:11434/v1`, and click **Test connection**.
2. For each feature choose the server and the model, and enable it.
3. Users reload the web client with **F5 / Ctrl+R / Cmd+R**.

## Configuration

Everything is set in the Administration Console page; users cannot change it.

| Setting | Default | Meaning |
|---|---|---|
| AI servers | — | up to five; name, URL ending in `/v1`, optional API key (stored encrypted, never shown again) |
| Allow external AI servers | off | servers outside private networks (cloud services) are refused unless this is on |
| Feature: server, model | — | per feature (AI check, summary, translation, reply draft); the model is picked from the server's list |
| Thinking mode | model default | for reasoning models: off, low, medium, high. **Off** is much faster and was as accurate in our tests |
| Output tokens / timeout | 4096 / 120 s | per feature |
| COS | all | which COS may use the feature (the zimlet itself is enabled per COS by the installer) |
| Requests per user per day | 100 | per mailbox server |
| Requests at once | 2 | per mailbox server; more wait in a queue |
| Input characters | 40000 | text sent to the AI per request |
| Messages the AI reads in a thread | 10 | the fixed checks always cover the whole thread |

Statistics are kept per mailbox server in `/opt/zimbra/conf/jt-zbr-ai/stats.json` (counts only, 120 days). A copy of the
settings is kept in `/opt/zimbra/conf/jt-zbr-ai/settings.json` and restored automatically after a reinstall.

## Upgrade

Run the installer of the new version on every mailbox server:
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-ai-v<new-version>/jt-zbr-ai-install.sh
bash jt-zbr-ai-install.sh
```
Settings and the COS selection are kept. mailboxd is restarted (after asking) only if the extension or the
Administration Console page changed. Users reload the web client afterwards.

## Uninstall

```
bash jt-zbr-ai-install.sh --uninstall           # add --purge to delete the settings copy and statistics too
```
Removes the zimlets (from every COS), the Administration Console page and the extension, and asks before restarting
mailboxd. The settings in LDAP are removed with the page; without `--purge` they come back from the local copy on a
later install.

## Security and privacy

- **Your AI server by default.** Mail leaves the mailbox server only to the AI servers the administrator added;
  external (cloud) servers must be allowed explicitly. With an API key, prefer `https://`.
- **Only on click.** No message is sent to the AI in the background; there is no automatic checking of new mail.
- **The AI cannot act.** Its answer is only shown, or saved as a draft when the user asks. It never sends, forwards,
  deletes or moves mail, and recipients of a draft come only from the original message.
- **Own mailbox only.** Every request needs a valid Zimbra session and CSRF token; delegated (admin "view mail")
  sessions are refused; the extension reads only the signed-in user's mailbox. The administration endpoints are only
  for global administrators, on the admin port.
- **Prompt injection** is expected: mail content is marked as untrusted data, hidden text and instructions to the AI
  are reported by the fixed checks, and made-up links and addresses are removed from answers.
- **Limits**: request size, one request per user at a time, requests at once per server, a daily limit, a hard time
  limit per request and per job, and a cap on what an AI server may send back.
- **Audit log** in `mailbox.log` (prefix `jt-zbr-ai audit:`): who, which feature, server, model, time, tokens and the
  outcome. **No mail content, prompts or AI answers** are logged or stored. Statistics store counts only.
- Every release gets an independent security review of the code; see [SECURITY](../../SECURITY.md) to report a problem.

## Limitations

- The AI can be wrong in both directions; the result is advice, not a filter. The fixed checks and your mail gateway
  remain the first line of defence.
- Running requests and statistics are shown per mailbox server (the server the Administration Console is connected to).
- The Modern web client is part of Zimbra Network Edition; it has no reply-window "AI draft" button (save the draft from
  the bar, then open it from Drafts).
- Speed depends on your AI server: on a single GPU a check takes a few seconds to a minute; thinking models are slower.

## Building from source

Only needed for development. `release.sh` builds the release assets into `dist/release/` (package, installer,
SHA256SUMS). It needs JDK 17 and these jars from a Zimbra server (`/opt/zimbra/lib/jars/`) in
`extension/lib-compile/`: `zimbrastore.jar`, `zimbracommon.jar`, `zimbraclient.jar`, `zimbrasoap.jar`,
`javax.servlet-api-3.1.0.jar`, `json.jar`, `mail-1.4.7.jar`, `activation-1.1.1.jar`, `guava-28.1-jre.jar`,
`commons-lang-2.6.jar`, `log4j-api-2.17.1.jar`, `log4j-core-2.17.1.jar` (versions as shipped with Zimbra 10.1). The jars
are used for compiling only and are not part of this project.

## License

[GNU Affero General Public License v3.0](../../LICENSE) (AGPL-3.0-only).
Every AI result shows an "AGPL-3.0" link to this source code, as required by AGPL-3.0 section 13.
If you run a modified version for other users, keep that link pointing to your modified source.

## Disclaimer

This project is not affiliated with or endorsed by Synacor, Inc. (Zimbra). Zimbra is a trademark of its owner. AI
answers can be wrong; do not rely on them alone for security decisions. Use at your own risk and test in a
non-production environment first.
