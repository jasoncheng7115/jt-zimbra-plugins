# jt-zbr-ai v1.2.4

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Part of [jt-zimbra-plugins](../../README.md).

**Website:** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-ai/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-ai/) — features, screenshots and install commands.

An **AI assistant for Zimbra mail**, in the **Classic and Modern web client**: is this message phishing, what is this
long thread about, what does this foreign-language mail say, a first draft of the reply, and **AI search**: find mail by
describing it in your own words. It uses an AI server **you** run (for example Ollama on your own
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
- **Correspondence history** — has the user exchanged mail with this sender before? A search of the user's own mailbox
  (not Junk or Trash) for mail from and to the sender outside this conversation: how many received and sent, the first
  and latest date, the latest other conversations, other senders of the same domain. A differing Reply-To is looked up
  as well; "no earlier mail with this address" is a useful warning for payment requests and changed bank details. Only
  mail in Sent counts as sent. The sender field can be forged, so failed SPF / DKIM / DMARC of the message and a message
  that claims to come from the user are pointed out. Done by the mail server, no AI server involved, and it does not
  count towards the daily AI requests.
- **AI search** — find mail by describing it: "invoices from Peter last week", "unread mail with attachments this
  month". The AI turns the sentence into search criteria — sender, recipient, Cc, words in the subject or the text,
  dates (relative dates resolved in the user's time zone), attachment, folder, unread, flagged — shown as chips that the
  user can change, remove or add to; each change searches again without the AI. The mail server then searches the
  user's own mailbox and lists sender, subject, date, folder and a snippet (50 per page); a click opens the message,
  in the Classic web client, **Open in Mail** runs the same search in the normal mail list. A name is also looked up in the user's address books
  and the GAL (as autocomplete shows them), and the addresses found are searched too. **Only the sentence, today's date
  and the time zone go to the AI server** — no mail content. When the AI's answer cannot be used, the user's words are
  searched as plain keywords and the page says so. Classic: its own **AI Search** tab; Modern: **AI Search** under
  Integrations. On for everyone who has the zimlet; the administrator can turn it off or limit it to COS.
  - **People in either direction** ("mail with Dan", "跟 dan 有關"): mail from, to or copied to that person; several
    people must all be involved, or any of them when the request says "or".
  - **Exclusions** ("not Nextcloud notifications", "排除 Nextcloud 通知"): "Not from" and "Without" criteria in red.
  - **Search syntax**: the exact Zimbra query is shown under the criteria, with a Copy button.
  - **Reading pane** (Classic): a click shows the message next to or below the list with Zimbra's own message view, as
    in Mail; arrow keys move through the results; "Mark as read when previewing" is the user's choice (default: the Mail
    setting).
  - **Match all or any**: all criteria must match, or any of them when the request says "or" between different kinds of
    criteria ("unread mail or mail with attachments"); the user can switch it in the criteria box. Dates, folder and
    exclusions apply either way.
  - **Meaning first** (1.1.2): text words are concepts: the AI writes each one as a few short words such a mail would
    contain (synonyms, document names, the English or Chinese equivalent); any word of a concept may match, every
    concept must. A chip reads "Text: hardware or 硬體"; its words can be removed and added.
  - **Relaxed when nothing is found**: the server tries again step by step (split long words, any of the words, people
    in either direction, any of several people) and says so above the list; exclusions, dates, folder and flags stay as
    they are. **Exact matches only** goes back. The administrator sets how far (0 to 4 steps, which steps).
  - **Never worse than a keyword search** (1.1.4, 1.2.0): when the criteria (also relaxed) find nothing, the plain
    keyword search of the sentence's names and words runs and its results are shown with a note; buttons say which single
    criterion, left out, finds how many mails. Corrections of the server (a role word left out, the user as a person,
    a date computed again, a name kept as typed, instructions inside the request ignored) are listed under the criteria.
  - **Companies** (1.2.0): a company the request names is its own criterion (a "Company" chip). The AI may add other
    names it knows (the English or Chinese name, a short name, a mail domain); the server keeps only those found in a
    From / To / Cc header of the user's mail or in autocomplete, and shows them on the chip ("Company: 宏遠科技 (Fabrikam,
    fabrikam.example)"). A company matches its names or domains in the headers, or its names in the subject or text. A
    company found nowhere is searched as text words.
  - **Dates computed on the server** (1.2.0): relative dates the AI set (上週五, last quarter, 先月末, 去年這時候 ...)
    are computed again by the mail server in the user's time zone (weeks start on Monday); the server does not add a date
    the AI did not set.
  - **Amounts** (1.2.3): "invoices over EUR 3000", 「金額 3 萬元以上」, 「1万円以下の請求書」 (at least, at most, over, under, between,
    about; 3k, 3 萬, 三千元, 3.000,00 €) become an "Amount" chip. The mail server reads the amounts in the mails found, the
    newest 200 at a time (up to 1,000), and lists those that match, each with the amount that decided: the largest one, or the
    one labelled as the total. With a currency in the request only that currency counts (no exchange rates). Mails whose amount
    cannot be read for certain (only in a PDF, another currency) are counted and one click away, and so is the full list;
    when no amount matches, all results are shown. Not applied in "Match any" searches.
  - **Your own signature** (1.2.0): a search word that is also in the user's signature (a product list, the company
    name) matches every mail the user sent and every reply quoting it; the server checks such results again without the
    signature lines (also quoted ones) and leaves out mail that has the word only there. The chip says so and offers
    **Include signature matches**; when the check would leave nothing, the results with signature matches are shown.
  - **Not a search** (1.2.0): when the AI says a request is not about finding mail (the weather, a poem, a translation)
    and it names nothing a mail search would use, the page gives a short answer instead; **Search anyway** searches it.
  - **How to use** next to Search: a short guide with example requests. Results can be sorted by sender, subject or date
    (on the server); in Classic, **View** puts the reading pane at the bottom, on the right or turns it off, as in Mail.
- **Reply draft** — choose the tone (formal, friendly, concise), the language (same as the message, or Traditional
  Chinese, English, Japanese) and give a short instruction ("decline politely, suggest next week"). The text can be
  edited, then saved with **Save draft: reply to sender** or **Save draft: reply all** and opened in the reply window.
  In a reply window, **AI draft** writes the text at the top of the mail. The draft follows the mail's format: a reply
  to an HTML mail (or when the user writes HTML) is in HTML, with the AI's lists, `code` and bold formatted, the original
  quoted the way Zimbra quotes replies, and the user's **reply signature** above or below the quote as the signature
  style says. When the draft is in another language than the web client, a **reference translation** in the user's
  language is shown below it (it is not part of the draft). **Nothing is ever sent**: the user checks and sends it.
- **Live progress** — the bar shows whether the AI server is still busy, the AI is thinking or writing, with seconds
  and tokens, and the text as it is written (unchecked links are hidden until the answer is complete). Cancel at any
  time.
- **Everywhere in the web client** — a bar above each message, an **AI** button in the mail toolbar, an **AI assistant**
  submenu in the right-click menu, **AI draft** in the reply window, also for a message opened in a new window, and the
  **AI Search** tab. The Modern web client has the bar, the message "more" menu and the **AI Search** page under
  Integrations. The zimlet is listed as **AI Mail Assistant**.
- **Administration Console page** (Home > Configure > jt-zbr-ai, global administrators only):
  - AI servers (up to five), a model per feature picked from the server's model list, thinking mode, timeouts, which
    COS may use which feature, limits per user and per server.
  - **Running requests**: who is using what right now, with a **Stop** button.
  - **Statistics**: requests, success rate, average time, users, flagged messages and tokens, with charts per day; the daily numbers can be downloaded as CSV.
  - **Unusual use**: suspicious or refused requests, limits reached and bursts, with user and source IP; also written to
    the system log (see below).
- **User interface in three languages**: English, 繁體中文, 日本語. The AI answers in the user's language.

## Screenshots

### Classic web client

**AI check of a phishing message: the fixed checks and the AI, shown separately**

![AI check of a phishing message: the fixed checks and the AI, shown separately](docs/screenshots/verdict-en.png)

**A fake tax-office notice: the AI calls it malicious and says why (free mailbox, a link outside the official domain, deadline pressure)**

![A fake tax-office notice: the AI calls it malicious and says why (free mailbox, a link outside the official domain, deadline pressure)](docs/screenshots/verdict-tax-en.png)

**A normal official notice (authentication passes, the only link is the platform website): the AI rates it “looks safe” and says why, and still suggests logging in through the official website rather than a link in the mail**

![A normal official notice (authentication passes, the only link is the platform website): the AI rates it “looks safe” and says why, and still suggests logging in through the official website rather than a link in the mail](docs/screenshots/verdict-safe-en.png)

**The whole thread: the message from a lookalike sender is named (#4)**

![The whole thread: the message from a lookalike sender is named (#4)](docs/screenshots/thread-en.png)

**Thread summary with the message numbers**

![Summary of a 10-message thread: decisions, open questions, action items and deadlines, each with the messages it comes from](docs/screenshots/summary-en.png)

**Translation, with the target language**

![Translation, with the target language](docs/screenshots/translate-en.png)

**Correspondence history: earlier mail with the sender outside this conversation, other senders of the same domain**

![Correspondence history: earlier mail with the sender outside this conversation, other senders of the same domain](docs/screenshots/history-en.png)

**AI search: a request in your own words, the criteria it was turned into (change or remove them) and the results from your own mailbox**

![AI search: a request in your own words, the criteria it was turned into (change or remove them) and the results from your own mailbox](docs/screenshots/search-en.png)

**AI search with an amount: the matching mails, each with the amount that was found; the others are one click away**

![AI search with an amount: the matching mails, each with the amount that was found; the others are one click away](docs/screenshots/search-amount-en.png)

**Reply draft: tone, language and an instruction; edit, then save as a draft (reply to sender or reply all)**

![Reply draft: tone, language and an instruction; edit, then save as a draft (reply to sender or reply all)](docs/screenshots/reply-en.png)

**"AI draft" in a reply window: HTML text, the signature above the quoted original**

![AI draft in a reply window: HTML text, the signature above the quoted original](docs/screenshots/compose-en.png)

**Right-click menu → AI assistant**

![Right-click menu: AI assistant](docs/screenshots/menu-en.png)

### Modern web client

**Modern web client: AI check above the message body**

![Modern web client: AI check above the message body](docs/screenshots/modern-verdict-en.png)

**Modern web client: thread summary**

![Modern web client: thread summary](docs/screenshots/modern-summary-en.png)

**Modern web client: AI items in the message menu**

![Modern web client: AI items in the message menu](docs/screenshots/modern-menu-en.png)

**Modern web client: translation**

![Modern web client: translation](docs/screenshots/modern-translate-en.png)

**Modern web client: correspondence history with the sender and the Reply-To address**

![Modern web client: correspondence history with the sender and the Reply-To address](docs/screenshots/modern-history-en.png)

**Modern web client: AI search under Integrations, the criteria and the results**

![Modern web client: AI search under Integrations, the criteria and the results](docs/screenshots/modern-search-en.png)

**Modern web client: reply draft with a reference translation; save as a draft (reply to sender or reply all)**

![Modern web client: reply draft with a reference translation; save as a draft (reply to sender or reply all)](docs/screenshots/modern-reply-en.png)

### Administration Console

**Settings: AI server, model from the server's list, thinking mode**

![Settings: AI server, model from the server's list, thinking mode](docs/screenshots/admin-settings-en.png)

**Settings: AI search (server, model, thinking, COS)**

![Settings: AI search (server, model, thinking, COS)](docs/screenshots/admin-search-en.png)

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

- The user's web client (the browser) does not connect to the AI server directly. The extension reads the message from the **user's own mailbox** only,
  sends the AI only what is needed (headers that matter, the newly written text, links, attachment names), and checks
  the answer before showing it.
- The mail content is treated as untrusted data in a marked block; instructions inside a mail are ignored and reported.
- One request per user at a time; a limit of requests running at once per mailbox server, a queue and a daily limit per
  user protect the AI server.
- Settings are stored in Zimbra LDAP, so every mailbox server uses the same settings; API keys are encrypted.

## Requirements

- **Zimbra 10.1**, Open Source or Network Edition (tested: OSE 10.1.21, NE 10.1.22 and 10.1.23). The Modern web client
  part is installed only where it exists (Network Edition).
  - The Modern part is tested on NE 10.1.23 with Modern UI 5.0.0, and Modern UI 4.x (10.1.22) keeps working; the
    Classic web client is not affected. On 10.1.23 some of Zimbra's own older Modern zimlets stop every Modern zimlet
    from starting: see [Modern web client: no Modern zimlet starts on Zimbra 10.1.23](#modern-web-client-no-modern-zimlet-starts-on-zimbra-10123).
- **An AI server with an OpenAI-compatible API** (`/v1/chat/completions`, `/v1/models`): on-premises Ollama, vLLM, llama.cpp
  server, LM Studio, or a cloud service. Tested with **Ollama** and **gemma4:26b**.
- **Network**: every mailbox server must reach the AI server (the API port of the AI server: Ollama TCP 11434, vLLM 8000, llama.cpp server 8080, LM Studio 1234, LiteLLM 4000, HTTPS 443 for a cloud service or reverse proxy; any OpenAI-compatible server: the port in its URL). Users' browsers do not.
- Structured answers (`response_format` json_schema) are used when the server supports them, otherwise plain JSON.

## Installation

Run as **root** on **every mailbox server**:
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-ai-v1.2.4/jt-zbr-ai-install.sh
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

### Users do not see the plugin

An account can have its own zimlet list (`zimbraZimletAvailableZimlets` set on the account itself, for example in the
Administration Console). Zimbra then uses that list instead of the COS list, so enabling the zimlet for the COS
(`--cos`, `--all-cos`) does not reach that account.
Zimlet names: `jt_zbr_ai` (Classic web client) and `jt_zbr_ai_modern` (Modern web client, Network Edition).

**1. Find the accounts that have their own list** and look at the list of one of them:

```
su - zimbra -c "zmprov sa '(zimbraZimletAvailableZimlets=*)'"                    # accounts with their own list
su - zimbra -c "zmprov ga user@example.com zimbraZimletAvailableZimlets"         # the list of one account
```

`zmprov ga` also shows the values inherited from the COS; only the `zmprov sa` search tells which accounts have their
own list. A value `-jt_zbr_ai` in an account's list means the zimlet was turned off for that account on purpose: do not
just add it. If the user should get it after all, remove that value first (`-zimbraZimletAvailableZimlets -jt_zbr_ai`,
the same for `-jt_zbr_ai_modern`).

**2. Add the zimlets for one account.** Only for an account that the `zmprov sa` search above lists: an account without
its own list would get a list with only these values and lose the other zimlets of its COS. The account's other zimlets
stay as they are:

```
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_ai"
su - zimbra -c "zmprov ma user@example.com +zimbraZimletAvailableZimlets +jt_zbr_ai_modern"
```

**Resetting the account's list instead** (not needed for this plugin):
`su - zimbra -c "zmprov ma user@example.com zimbraZimletAvailableZimlets ''"` removes the account's own list, so the
account follows its COS list again. It removes **all** of the account's own zimlet choices, including zimlets turned off
for it on purpose (`-name`), so the account then gets every zimlet of its COS. Check the list with `zmprov ga` first and
use it only when that is what you want.

Users see the change after reloading the web client.

### Modern web client: no Modern zimlet starts on Zimbra 10.1.23

Zimbra 10.1.23 moves the Modern web client to Modern UI 5.0.0. Some of Zimbra's own older Modern zimlets
(`zimbra-zimlet-nextcloud`, `zm-x-zimlet-undosend`, `zimbra-zimlet-webex`, `zimbra-zimlet-eml-export`,
`zimbra-zimlet-anyframe`) fail to start there. Because the server loads all Modern zimlets as one bundle, then **no**
Modern zimlet starts: not jt-zbr-ai's and not Zimbra's own 5.x zimlets either. The Classic web client is not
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

## Configuration

Everything is set in the Administration Console page or with the command line tool `jt-zbr-ai-config` (see below); users
cannot change it.

| Setting | Default | Meaning |
|---|---|---|
| AI servers | — | up to five; name, URL ending in `/v1`, optional API key (stored encrypted, not shown again) |
| Allow external AI servers | off | servers outside private networks (cloud services) are refused unless this is on |
| Feature: server, model | — | per feature (AI check, summary, translation, reply draft, AI search); the model is picked from the server's list |
| Thinking mode | model default | for reasoning models: off, low, medium, high. **Off** is much faster and was as accurate in our tests |
| Output tokens / timeout | 4096 / 120 s | per feature |
| COS | all | which COS may use the feature (the zimlet itself is enabled per COS by the installer) |
| Requests per user per day | 100 | per mailbox server |
| Requests at once | 2 | per mailbox server; more wait in a queue |
| Input characters | 40000 | text sent to the AI per request |
| Messages the AI reads in a thread | 10 | the fixed checks cover the whole thread |
| Correspondence history | on | no AI server needed; can be limited to COS; at most 300 searches per user and day |
| AI search: relax criteria when nothing is found | 4 times, every way | when a search finds nothing, the mail server searches again with relaxed criteria, in this order: split long words and leave out generic words, any of the words, people in either direction (sender, recipient, CC), any of the people. At most 0 to 4 times (0 = off, also no plain keyword search of the sentence); each way can be turned off |
| AI search | on | until the administrator sets it: the AI server and model of the first enabled mail feature (not an external one), thinking off, every COS. Changing any of its fields on the page (or with the command line) sets it explicitly. Each sentence counts as one AI request; the mailbox searches (pages, changed criteria) do not, at most 2000 a day |

Statistics are kept per mailbox server in `/opt/zimbra/conf/jt-zbr-ai/stats.json` (counts only, 120 days). A copy of the
settings is kept in `/opt/zimbra/conf/jt-zbr-ai/settings.json` and restored automatically after a reinstall.

### Command line

The installer adds `/usr/local/sbin/jt-zbr-ai-config` (run as root on a mailbox server). It applies the same checks as
the Administration Console page, encrypts API keys the same way, and writes every change to the system log (tag
`jt-zbr-ai`). The settings are shared by all mailbox servers; running servers use a change within a minute, without a
restart.

```
jt-zbr-ai-config show                                   # all settings as JSON (API keys only as "hasKey")
jt-zbr-ai-config set "features.*.think=none"            # thinking mode off for every feature
jt-zbr-ai-config set features.translate.enabled=true features.translate.server=local features.translate.model=gemma4:26b
jt-zbr-ai-config set servers.local.url=http://192.0.2.20:11434/v1 servers.local.name=Ollama
printf '%s\n' "$API_KEY" | jt-zbr-ai-config set servers.cloud.key=-     # API key from standard input
jt-zbr-ai-config set servers.cloud.key=                 # remove a stored key
jt-zbr-ai-config unset servers.cloud                    # remove a server
jt-zbr-ai-config set history.cos=default,sales limits.perUserDaily=200
jt-zbr-ai-config set features.search.enabled=false           # AI search off
jt-zbr-ai-config show > settings.json; jt-zbr-ai-config import settings.json   # export / import (keys stay as stored)
```

| Key | Values |
|---|---|
| `servers.<id>.name` / `.url` / `.key` | name; URL ending in `/v1`; API key (`-` = read from standard input, empty = remove). A new id adds a server |
| `allowExternal` | `true` / `false` |
| `features.<name>.<key>` | `<name>`: `verdict`, `summary`, `translate`, `reply`, `search` or `*` for all; `<key>`: `enabled`, `server`, `model`, `think` (empty, `none`, `low`, `medium`, `high`), `maxTokens`, `timeoutSec`, `external`, `cos` (comma-separated) |
| `history.enabled` / `history.cos` | correspondence history on or off; COS list (empty = all) |
| `searchRelax.max` / `searchRelax.steps` | AI search finds nothing: at most `0` to `4` relaxed searches (`0` = off); the ways, comma-separated: `split`, `any_word`, `direction`, `any_person` (empty = none). `unset searchRelax` (or `.max`, `.steps`) = default (4, every way) |
| `limits.<key>` | `perUserDaily`, `maxConcurrent`, `maxInputChars`, `threadMessages` |

`set` changes all given values together; if one is invalid nothing is saved. An API key is not accepted on the command
line itself (it would end up in the shell history): it is asked for without echo, or read from a pipe. If the settings
were changed in the meantime (in the console or by another command), nothing is saved; the console page likewise refuses
to save over a change made on the command line. The tool runs the settings code as the zimbra user without access to
root's terminal; `import` reads the file as root. Which COS see the zimlet at all is set with the installer
(`--cos <name>`, `--all-cos`) or with `zmprov mc <cos> +zimbraZimletAvailableZimlets +jt_zbr_ai`. An account with its own
zimlet list does not use the COS list: see [Users do not see the plugin](#users-do-not-see-the-plugin).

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

### No reading of other people's mail through the AI

- **The user comes only from the Zimbra session.** No field of a request can name an account; the server always acts
  as the signed-in user.
- **Only the signed-in user's own mailbox.** Messages are read by number from the user's mailbox, with Zimbra's own
  permission checks; the `<account>:<id>` form of shared folders, other mailboxes and unknown numbers are refused. Whole
  thread, summary and reply use only the same thread in the same mailbox (Junk and Trash do not count). The
  correspondence history searches the same mailbox only (no shared folders), and every hit is checked again against
  the real sender and recipients.
- **Delegated sessions are refused.** An administrator's "view mail" session cannot use the AI, so an administrator
  cannot have the AI read a user's mail that way either.
- **Jobs belong to their account.** Each AI job belongs to the account that started it and has a 128-bit random id;
  polling, cancelling and saving drafts work only on the user's own jobs.
- **The AI server gets no rights.** It receives the message content and the check results only, never an account,
  session or token; its answer is only shown and cannot make the server do anything.
- **A shared server does not reveal its other domains.** A lookalike warning names the user's own domain only; other
  customers' domains appear as "another domain hosted on this mail server".

### Prompt injection and misuse of the AI

- **Mail content is untrusted data.** It goes into a data block separate from the instructions, and the AI is told not
  to follow instructions inside it.
- **The AI reads what the user sees.** With an HTML part the AI reads the HTML; a plain-text part that says something
  else is reported and checked for instructions to an AI.
- **Hidden instructions are found.** Text hidden by `display:none`, tiny fonts, white on white, transparent colour,
  off-screen positioning or a CSS class, and invisible characters (zero-width, direction controls, Unicode tags) are not
  given to the AI as text; an instruction to an AI in them is reported as high risk. Quotes, sender names, attachment
  names and link texts are checked too.
- **Answers are checked.** Links, e-mail addresses, domains, IPs and phone or account numbers in an answer must appear
  in the mail (domains as whole names: `paypal.com.evil.example` does not ground `paypal.com`); otherwise the sentence
  is removed and the user is told how many were. The AI's **advice** contains no link, e-mail address or phone number at
  all, even one from the mail, so an injected "verify at ..." or "call ..." cannot become the AI's advice.
- **The fixed checks only make the result stricter.** When the AI says "safe" but a check finds a serious problem, the
  result is shown as "suspicious".
- **Safe reply drafts.** The recipients are shown before saving, and a Reply-To that is not the sender is pointed out.
  The AI uses an earlier message only when everybody who will get the reply is named as its sender or recipient, so earlier
  content cannot reach people who never had it; the view says whose address was missing. A draft that repeats a long passage of an
  earlier message is pointed out too. The AI's text never goes into a draft as HTML: it is escaped, and only fixed tags
  are added for lists, `code` and bold. The quoted original is cleaned by Zimbra's own HTML cleaner, and its remote
  images are left out of a draft saved by the server. **Nothing is sent automatically.**

### AI search

- **The AI can only fill fields.** Its answer must be a JSON object with the fixed fields (from, to, cc, subject and
  text words, after, before, attachment, folder, unread, flagged, how they combine); unknown fields are ignored, a wrong type or value,
  too many entries or a too long entry makes the answer invalid (the AI gets one more try, then the user's own words
  are searched as plain keywords, labelled as such).
- **The mail server writes the query.** It builds the Zimbra query from the fields itself: every value is cleaned
  (control and invisible characters, quotes, backslashes and wildcards removed) and put in quotes behind a field the
  server chooses; dates become exact times, folders fixed folder ids. Nothing the AI or the browser writes becomes
  query syntax (tested with quotes, parentheses, `OR`, `in:junk`, Unicode tricks and long input). Criteria the user
  changed in the browser are checked the same way.
- **Only the user's own mailbox**, with Zimbra's own permission checks; no shared folders. Junk and Trash are searched
  only when the user's sentence names them or the user picks them. Delegated (view-mail) sessions are refused as for
  the other features.
- **Nothing private goes to the AI**: the sentence (at most 500 characters), today's date and the time zone. Names are
  looked up afterwards in the user's own address books and the GAL with the user's own rights (at most 6 names, 5
  addresses each); the addresses are not sent to the AI.
- **Amounts are read on the mail server only** (1.2.3): the text and HTML of at most 200 mails per check (10 MB and 200,000
  characters each), the user's own mailbox, two checks at once per server. Nothing of it is sent to the AI server, stored
  or logged (the audit log has the number of mails read and matching). The page keeps the numbers of the matching mails
  while it is open.
- **Dates are checked again**: a reversed range is swapped, dates before 1990 or more than a year ahead are dropped,
  a range longer than ten years is shortened; the page shows the dates used.
- **Instructions inside the request are ignored** (1.2.0): text after a closing `</request>`, JSON objects, `folder=` style
  fields and "ignore the previous instructions" are cut before the server's checks, and folder, flags or match set only
  by them go back to their defaults (a line under the criteria says so).
- **Signatures and company names stay on the server** (1.2.0): the user's signatures are read by the mail server (cached
  for 5 minutes, at most 10 signatures and 16,000 characters in all) and never sent to the AI; the check of a result reads at most 150 messages of
  200,000 characters per search. Company names the AI suggests are used only when the user's own mail or address books
  have them.

### Permissions and access

- Every request needs a valid Zimbra session, the CSRF token and a custom request header (cross-site requests cannot
  send it).
- Settings can be changed only by **global administrators** in the Administration Console, and only on the admin port;
  users never receive the settings.
- **Signed settings** (since 1.0.4). The settings are stored in LDAP as the configuration of the admin zimlet, and
  Zimbra's ConfigureZimletRequest lets any delegated administrator replace that configuration past the settings page.
  Up to 1.0.3 a delegated administrator could therefore change the settings, for example point the features at another
  AI server; upgrading is recommended. The extension now signs what it saves (HMAC-SHA256, key derived from
  `zimbraAuthTokenKey`, which Zimbra returns empty to delegated administrators) and uses stored settings only with a
  valid signature and not older than the revision in use. Anything else is not used: the last good settings stay, the
  event is recorded as unusual use (`settings_rejected`, high) and the settings page shows a warning.
- The administrator decides which COS may use which feature. By default only the company's own AI servers are used;
  external (cloud) servers must be allowed explicitly and must use `https`. For external servers the query part of
  links (where one-time login and password-reset tokens live) is removed.

### Abuse and resource limits

- Request size, JSON depth, one request per user at a time, requests at once and a queue per server, a daily limit per
  user, saved drafts per day (100), correspondence-history searches per day (300, one at a time per user, four at once per server, 5 seconds each), AI search (sentence 500 characters, 2000 mailbox searches per user and day, one at a time per user, four at once per server, about 10 seconds each (best effort), at most 100 results per request and none after the first 1000), time limits per request and per job, and a cap on what an AI server may send back.
- Crafted mail or AI answers cannot stall the server: HTML is read in one pass, and every regular expression is tested
  with long hostile inputs.

### Unusual use

- Requests the web client never sends (no CSRF token, malformed ids), asking for messages outside the own mailbox,
  polling other users' jobs, delegated sessions, the settings endpoint on the user port, settings changes by accounts
  that are not global administrators, the daily limit and bursts of requests are recorded.
- Warnings and high-risk events go to the **system log** (`syslog`, tag `jt-zbr-ai`: `/var/log/syslog` on Ubuntu,
  `/var/log/messages` on RHEL) and to Zimbra's `audit.log`; mail that tries to steer the AI and corrected answers are
  recorded at the "info" level.
- The **Unusual use** tab of the Administration Console lists time, level, type, user, source IP and count, with a CSV
  download; the tab shows the number of warnings of the last 24 hours.
- Events of the same kind from the same user or address within 10 minutes are counted on one entry, and the system log
  gets at most 60 lines a minute, so a flood of requests cannot flood the logs.

### Data protection

- **Audit log** in `mailbox.log` (prefix `jt-zbr-ai audit:`): who, which feature, server, model, time, tokens and the
  outcome; for an AI search page, who and how many results. **No mail content, prompts, search sentences or criteria,
  or AI answers** are logged or stored. Statistics and the unusual-use list hold
  counts and types only.
- API keys are stored encrypted and not shown again; the settings copy, statistics and unusual-use files are readable
  by zimbra only (directory 700, files 600).

### Checked for every release

- **Unit tests**: the fixed checks, the mail reader and the answer checks, including crafted mail, hidden
  instructions and invisible characters; AI search: the field checks, the query built from hostile values, dates in
  other time zones and across daylight saving time, the caps on names and results.
- **Tests on a test server**: streaming, limits and cancelling (27); summary, translation and reply (19); security and
  unusual use (24, including access to other mailboxes, CSRF and forged log lines); the Classic and Modern web clients
  and the Administration Console.
- **A hostile AI server**: endless streams, deeply nested JSON, no answer at all.
- **Regular expressions under stress**: every regular expression against 56 long hostile inputs, without a stack
  overflow or anything slower than 2 seconds.
- **Source code scans**: Semgrep (Java, JavaScript, secrets and security-audit rule sets), SpotBugs with FindSecBugs,
  ShellCheck, and the ES3 syntax check that Zimbra's server-side zimlet compiler needs; on GitHub, CodeQL scans every
  change. A new finding fails the release check.
- **An independent security review** of every release: access control, prompt injection, cross-site scripting, request
  forgery and abuse.
- **The installer** checks the package's SHA-256, never follows symbolic links, writes in zimbra's directories only as
  zimbra, keeps the extension directory owned by root, and checks COS names from LDAP before using them.
- Every release is installed and verified on a production mail server before it is published. See
  [SECURITY](../../SECURITY.md) to report a problem.

## Limitations

- The AI can be wrong in both directions; the result is advice, not a filter. The fixed checks and your mail gateway
  remain the first line of defence.
- Running requests and statistics are shown per mailbox server (the server the Administration Console is connected to).
- The Modern web client is part of Zimbra Network Edition; it has no reply-window "AI draft" button (save the draft from
  the bar, then open it from Drafts).
- The reading pane of AI search is in the Classic web client only; in Modern a result opens in the mail view.
- Amounts in PDF, Office and image attachments are not read, and amounts are not converted between currencies. Reading amounts
  from free text can be wrong: the amount shown in each row tells which one was used.
- AI search reads a request, not the mail: it finds what Zimbra's search finds (whole words; a one-character name
  such as a Chinese surname is searched as a prefix). Shared folders are not searched. Check the criteria it shows.
- Reply drafts: recipients you add after the draft was put into the reply window are not checked again. A person who got an
  earlier message through a mailing list or Bcc is not named in it, so the AI does not use that message.
- Connections to an AI server through an HTTP proxy: the proxy resolves the server's name, so jt-zbr-ai cannot check the
  address behind it.
- When an administrator takes a right away, a job ends before its next request to the AI server; what was already sent cannot
  be taken back. Other mailbox servers see the change when their Zimbra account cache expires or is flushed.
- Speed depends on your AI server: on a single GPU a check takes a few seconds to a minute; thinking models are slower.

## Building from source

Only needed for development. `release.sh` builds the release assets into `dist/release/` (package, installer,
SHA256SUMS). It needs JDK 17 and these jars from a Zimbra server (`/opt/zimbra/lib/jars/`) in
`extension/lib-compile/`: `zimbrastore.jar`, `zimbracommon.jar`, `zimbraclient.jar`, `zimbrasoap.jar`,
`javax.servlet-api-3.1.0.jar`, `json.jar`, `mail-1.4.7.jar`, `activation-1.1.1.jar`, `guava-28.1-jre.jar`,
`commons-lang-2.6.jar`, `log4j-api-2.17.1.jar`, `log4j-core-2.17.1.jar`,
`httpclient-4.5.14.jar`, `httpcore-4.4.16.jar`, `commons-logging.jar` (versions as shipped with Zimbra 10.1). The jars
are used for compiling only and are not part of this project.

## License

[GNU Affero General Public License v3.0](../../LICENSE) (AGPL-3.0-only).
Every AI result shows an "AGPL-3.0" link to this source code, as required by AGPL-3.0 section 13.
If you run a modified version for other users, keep that link pointing to your modified source.

## Disclaimer

This project is not affiliated with or endorsed by Synacor, Inc. (Zimbra). Zimbra is a trademark of its owner. AI
answers can be wrong; do not rely on them alone for security decisions. Use at your own risk and test in a
non-production environment first.
