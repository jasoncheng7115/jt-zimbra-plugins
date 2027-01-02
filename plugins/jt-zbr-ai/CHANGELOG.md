# Changelog — jt-zbr-ai

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 1.2.8

- When a closed or locked account tries to use the AI with a session that is still open, this is now recorded, not only refused.
  It appears in the Administration Console under unusual use and in the system log.
- The extension changed, so mailboxd needs a restart (the installer handles it).

## 1.2.7

- Security: the extension now accepts a finished login only. While a login is still waiting for the code of the second step, or for a
  new password, its token is refused.
- Security: after the password of an account is changed, sessions from before are refused here at once, as in the rest of Zimbra.
- Security: when an administrator account is closed or locked, a console that is still open can no longer use this page.
- Classic web client: the menu **More** changes its colour when a tab in it has a notice.
- The extension changed, so mailboxd needs a restart (the installer handles it).

## 1.2.6

- Classic web client: when the window is too narrow for all tabs, the ones without room now go into a menu **More** at the end
  of the row. Until now they were cut off and could not be reached. The open tab always stays visible.

## 1.2.5

- Modern web client: the **AI Search** tab is now below **Mail**, next to Zimbra's own tab; until now it was under
  Integrations. The old address still opens the page.
- The time limit of connections to the AI server is checked for its range before it is calculated.

## 1.2.4

Security fixes after an outside source review and further reviews. Please upgrade.

- AI check: the fixed checks now look at every attachment and link of a mail, and a serious finding always counts for the result and is
  listed first, however many other findings there are. The number of findings that are not listed is shown.
- AI check: a mail that cannot be read completely (very large or oddly built) says so and is not reported as safe. Large pictures inside
  a mail no longer use up the limit. Hidden and unusual HTML is read more like a web browser reads it.
- Reply drafts: the AI uses an earlier message only when everybody who will get the reply is named as its sender or recipient.
  The recipients of "reply all" and of the open reply window count, too. The view says when earlier messages were not used and why, and
  offers **Reply to the sender only and write again**. Messages that came after the one being answered are not used.
- Connections to the AI server go only to the address that was checked. Host names and certificates are checked as before.
- The right to use a feature is checked again before a waiting job starts and before every request to the AI server.
- Results of finished jobs are removed from memory after 10 minutes, also on a quiet server.
- Limits for the parts, the text and the reading time of one mail, and for size and nesting of stored settings and of answers.
- Installer: a zimlet that is switched off for a COS stays off after an upgrade (unless that COS is named with `--cos` or `--all-cos`),
  and all forms of an entry are handled when it is removed from a COS.
- The extension uses the HTTP library that is part of Zimbra. The extension changed, so the installer restarts mailboxd.

## 1.2.3

- AI search compares amounts. "fabrikam invoices over EUR 3000", 「金額 3 萬元以上的報價」 or 「1万円以下の請求書」 used to find
  all the mails and leave the amounts to you. Now the mail server reads the amounts in the mails found and lists the ones that
  match, each with the amount that decided. At least, at most, over, under, between and about are understood, also as 3k, 3 萬,
  三千元, 3.000,00 € or 千円.
  - The newest 200 mails are read at a time; "Check the next 200" continues, up to 1,000.
  - A currency in the request counts only amounts in that currency (no exchange rates); without one, any currency counts.
  - For each mail the largest amount decides, or an amount labelled as the total. Amounts in earlier mail quoted below a reply
    count only when the reply itself has none. Share capital is ignored; a limit of liability or a late fee never decides alone.
  - The other mails stay one click away: those whose amount cannot be read for certain (only a PDF, another currency) are counted and can be
    listed, too, and so can all results. When no amount matches, or the check fails, all results are shown, as before.
  - Amounts in PDF and Office attachments are not read.
  - The amount is a criterion like the others: change it, remove it, or add it. It is not applied in searches with "or".
  - The amounts never go to the AI server, and nothing of them is stored or logged.
- A request with only an amount (「3000 元以上的信」) works, without the AI server.
- A file name in a request (quote.pdf) is also looked for among the attachment names.
- A version is no longer read as a year (「價格表 2025 以上版本」).
- The amount condition is no longer lost when the AI server cannot be reached.
- Fixed: the number on the "Also search mails that only mention ..." button could be an old one (Classic).

## 1.2.2

- AI search, sort: a new sentence always starts with Date, newest first (Classic and Modern; the sort the user saved is
  kept for the column headers); changing a criterion keeps the sort the user picked.
- AI search, amounts: a condition on an amount ("金額 3000 以上", "over $500", 「3000円以上」, 「未満」) cannot be searched,
  because the mail server does not compare numbers in the text. It is left out, with no amount words for it, and a hint
  says to check the amounts in the results. Only a number with a currency (USD, EUR, NT$, 円 …) or an amount word right
  before it counts: product names and versions (PHP 8, USB 3.0, RTX 4090), counts (3 天, 100 licenses) and order numbers stay.
- AI search, companies with a verified mail domain (one the AI gave, or the one the company's mail uses in the user's
  own headers): the mail to or from that domain is listed (not every mail that
  only mentions the name, and not alerts whose display name has it). One click also searches the mails that only
  mention the company, with their count; when the domain finds nothing, that broader search runs at once, with a hint.
- AI search, document words (invoice, quote, contract, receipt, PO, 報價, 發票, 合約): the word, its plural and its
  direct translations are searched (for invoice also billing and 請款); looser words (bill, 帳單, price, total) only when
  the sentence uses them.
- AI search: department, place and generic words (support, sales, IT, cloud, city names) are never taken as a company
  the AI left out; the address books are read once per name and search.

## 1.2.1

- AI search, a person at a company (「找 contoso 的 ken 寄給我的信」, 「找宏遠公司 ken 寄給我的信」, "mail from ken at contoso"):
  a company the sentence names that the AI put among the words is searched as the company; one the AI left out is added
  when the user's address books or mail have that person at that company (never one the sentence does not name as such:
  上週寄到公司, PDF 的 ken). The person is looked up in all the user's address books (Contacts,
  Emailed Contacts, other address books, the GAL) and in the From / To of the user's mail (not Junk or Trash). The
  people found at that company are searched by their addresses (shown under the criteria), or by the name together with
  the company; people with the same name at other companies are no longer found, and the person's other addresses still
  are when the mail involves the company. When nobody of that name is found at the company, the name and the company are
  both required.
- AI search, names of several parts (建宏ken, ken建宏, 建宏 ken, Ken Wu): one person when a contact has every part (建宏
  inside 吳建宏, ken in ken1234.wu). A name no contact has is searched as the sender with the parts found in the user's mail,
  with a hint for the others (never as a text word); the keyword safety net searches the parts too.
- AI search: a company with no room left for a text word stays a company (it was left out); a "company" that is only the
  sender's name stays the sender; the note about repeated person names no longer appears when a person was only moved
  to sender or recipient.
- AI search, dates: a month written out ("december invoices") is the latest one, this month included; "Jan's" is a
  person, not January; 2025年度 and 年度末 are date words.
- Docs: the network requirements list the ports of other OpenAI-compatible AI servers, not only Ollama.

## 1.2.0

- AI search, companies: a company the request names is a criterion of its own ("Company" chip). Other names the AI
  knows (the English or Chinese name, a short name, a mail domain) are used only when the user's mail headers or
  address books have them, and are shown on the chip; a company matches in From / To / Cc or in the subject or text,
  so a vendor's mail about a customer is found too. A company found nowhere is searched as text words. A name in
  "With" that is no contact is also searched in the text.
- AI search, dates computed by the mail server: relative dates the AI set (上週五, last friday, 先月末, the week before
  last, last quarter, Q4, 上半年, 去年這時候 ...) are computed again in the user's time zone; the server does not add a
  date the AI did not set, and date words are no longer searched as text next to a date range. The prompt also gets
  the last 14 days with their weekdays.
- AI search, the user's own signature: a search word that is also in the user's signature (a product list, the company
  name) no longer finds every mail the user sent: results are checked again without the signature lines (also quoted
  ones), the chip says so.
- AI search, more guards: a request that is not about finding mail (the weather, a poem, a translation) gets a short
  answer instead of a search; instructions inside the request (`</request>`, JSON, `folder=`, "ignore the previous
  instructions") are ignored and the fields they set go back to their defaults; names are searched as typed (リサ is
  not changed to Lisa); what a mail was for (「幫客戶規劃的」, "planned for the customer", forwarded, went out) is no
  longer a required word; a few common concepts get the words such mails use (case study: success story, deployment,
  導入事例; quote, invoice, contract, meeting), a quote and a price concept become one, English words get their singular
  or plural and long compounds their shorter part (年度合約: 合約) as alternatives. The direction the sentence gives a
  person is kept ("Amy sent", 「小美傳的」, 「鈴木さんが」: from); a domain the user typed is a sender, a code the user
  typed (an order or document number) is kept; a word is left out only when the sentence says so next to it.
- AI search, fixes from an independent review of 1.2.0 (each one could make AI search worse than a keyword search): an
  exclusion the sentence does not say next to the word is dropped and never turned into a required word, and more ways
  of saying it are known ("quotes, skip the nextcloud notifications", 「報價，nextcloud 通知不用」, 「nextcloud 抜きで見積」);
  a request is answered as "not a search" only when the AI says so and the sentence names nothing a mail search would use
  ("the poem Amy shared", 「Lisa 幫我寫的推薦信」 and "stock price alert" are searched), with **Search anyway** on the answer;
  "before", "since" and "until" change the dates only when written right at the date ("the quote Dan sent last week before
  the meeting" keeps last week); a word only in the user's signature no longer leaves nothing: the plain keyword search is
  never filtered, and when the check would leave no mail the results include signature matches (**Include signature
  matches** on the hint); "system:" counts as an instruction only at the start of a line ("ERP system: outage notices"
  keeps its words); "from Contoso" searches Contoso as the sender; signature HTML is read without styles, scripts and
  comments, at most 16,000 characters per account. Also: a word the user wrote is kept next to the AI's translation of it
  (ハードウェア, ニュースレターは除く), and names are compared without case (Kevin, kevin). After a second review:
  **Search anyway** runs the plain keyword search of the sentence at once (no second AI call) and says so; a date the AI
  set keeps its shape unless a word binds it ("invoices after last Friday", "quotes from last month onwards", "contracts
  prior to last week", 「先月より後」, 「上週五前」 are corrected the right way; an open range stays open); a wanted word is
  never made an exclusion (「要不要續約的信」, 「除了報價之外還有合約」, "Ken says no Contoso alerts arrived"); a word that is
  only context (「会議で決まったアジェンダ」) is not required; 「不管有沒有附件」 sets no attachment criterion; human resources
  and 人力資源 are roles; signature HTML with endless entities or styles costs nothing and is converted only when it changes.
  After a third review, every guard keeps the AI's answer or makes the search broader when it is unsure: 前半, 後半, 前三季
  and 前兩個月 are parts of a period (「上個月前半」 is days 1 to 15), 前後 / around keeps the AI's dates (only widened to 3 days either side of the day
  named), 之後 starts on the
  day; only katakana words the AI translated away are added back; a Latin name is matched as a whole word (Dan is not
  Danang) and が alone does not make a sender; 「幫 Dan 寄給 Ken」 does not make Dan the sender; **Search anyway** with no
  word to search says so instead of failing. After a fourth review: a period followed by "of" ("the first half of December",
  "the last Friday of November") keeps the AI's dates (when they lie wholly outside that month, for example in the wrong
  year, the whole month is used); after, より後 and a bare 後 never start later than the AI's start
  inside the period; a range at most one day wider than the resolved one stays; が with a negated verb (送らなかった) does
  not make a sender; a word already inside the AI's compound (會議 in 會議記錄) is not added as a separate concept.
- AI search, Classic: a new search, **Exact matches only**, a diagnosis button or a cancel clears the reading pane at
  once (and a pending "mark as read" of the old message is stopped).
- AI search, fixes from the 1.1.4 review: a name too long for a text word stays a person; the zero-result diagnosis
  counts at most 6 criteria, within the time budget, with the same exclusion check as the results (a count cut short
  says "about"); relaxation max 0 also turns the plain keyword search off; "not from me" and "invoices sent to me" are
  explained under the criteria. The server extension changes: mailboxd restarts once.

## 1.1.4

- AI search: words for a role or for people in general (customer, client, vendor, colleague, boss, 客戶, 廠商, 同事, 主管,
  お客様, 取引先, 上司 ...) are no longer searched as a sender or recipient, nor as a text word next to real ones; and
  "Sent" is searched only when the user is the sender. 「ocean 寄給客戶 硬體相關的 mail」 used to search the user's Sent
  folder for mail to someone called 客戶 and found nothing; it now finds Ocean's mails about hardware. The page says
  when either correction was made.
- AI search, never worse than Zimbra's own search: when the AI's criteria (also relaxed) find nothing, the mail server
  runs the plain keyword search a user would type into Zimbra's search box (the names and the sentence's own words, the
  exclusions, nothing else) and shows its results with a note; the search syntax shows that query. A name that is in
  no address book, the GAL or any header of the user's mail is searched as a text word instead, its chip marked with a
  warning. Each correction of the server (role word left out, Sent folder dropped, dates swapped or dropped, name
  searched as a word) is shown as a line under the criteria. More guards: "Sent" stays for "my reply to …", "I cc'd …",
  "我回覆 …" and is dropped for mail sent to the user ("invoices sent to me", 「寄給我的」); the user (me, 我, 私, the user's
  own name and addresses) is never a person criterion; a name is not both wanted and left out; a name in from and to
  keeps the sentence's direction (else either direction); more role words (會計, 甲方, 乙方, 部長, 業務部, 営業部, sales
  department, accounting, HR ...). When nothing matches exactly, buttons offer to leave out
  one criterion and say how many mails that finds ("Without "To: customer": 12 mails"). The server extension changes:
  mailboxd restarts once.

## 1.1.3

- AI search: a click anywhere in a column header (or Enter / Space on it) sorts, as in Mail; in Classic the count and **Open
  the message** share one toolbar row over the list and the pane (the pane starts with the message; the button opens the
  selected message, also with the pane off, and is greyed out until one is selected).
- AI search, a more compact page (Classic): "Search criteria" starts the chip row; "Mark as read when previewing", **View**,
  **Open in Mail** and **Open the message** sit on the results toolbar (icons only on a narrow tab); the search syntax and the
  addresses also searched share one line. Modern: the title starts the chip row and the syntax line holds the addresses too.

## 1.1.2

AI search: understands what a request means, finds mail with other words, relaxes when nothing is found, "or" across
criteria, and a new look of the criteria box.

- **Meaning first, then words**: text and subject criteria are now *concepts*. The AI first works out what the mail is
  about, then writes each concept as 1 to 6 short words such a mail would contain (the word, close synonyms, the usual
  document names and the English or Chinese equivalent of a technical word). Any word of a concept may match; every
  concept must. "ocean 的硬體估算" and "ocean 硬體相關郵件，幫客戶規劃的" used to search for the copied phrases
  "硬體估算" / "幫客戶規劃" and found nothing; now they search for 硬體 (or hardware, 設備 ...). Filler and intent words
  (相關, 郵件, 估算, about, regarding, について, 件 ...) are left out by the server too, a word joined by 的 / の is split,
  and subject words are used only when the request speaks of the subject. A chip shows a concept as "Text: 硬體 or 規格";
  its editor lets the user remove and add words. At most 4 concepts per field and 6 words per concept, checked by the
  mail server; the flat lists of 1.1.1 are still accepted.
- **Relaxed when nothing is found** (no extra AI request): the server tries again, step by step, and stops at the first
  step that finds mail: split long words and leave out generic words; any of the words; sender / recipient in either
  direction; any of several people. People's names, exclusions (also the second search), dates, folder, the
  unread / flagged / attachment choices and the Junk / Trash rule are not relaxed. A notice above the list names the
  steps used ("Nothing matched exactly; these results use relaxed criteria: any of the words"), the relaxed chips are
  marked, the search syntax shows the query that ran, and **Exact matches only** goes back to the exact result. The
  administrator sets it on the settings page (at most 0 to 4 steps, 0 = off, and which steps; on the command line
  `searchRelax.max` / `searchRelax.steps`; settings saved before 1.1.2 get the defaults and keep their signature). The audit log and the
  statistics count which step found the mails.

- **Match all or any**: "unread mail or mail with attachments", "未讀或有附件的信", "未読か添付ファイル付きのメール" used to
  find nothing, because every criterion had to match. Now the AI sets "Match any" when the request joins different
  kinds of criteria with "or" (or, 或, 或是, 還是, か, または, いずれか), and a mail then needs to meet one of them: people,
  sender, recipient, Cc, subject words, text words, attachment, unread, flagged. Dates, folder and exclusions (also the
  second search that leaves out mails with an excluded word) still apply on top, and Junk and Trash stay left out unless
  named. The search syntax line shows the OR group the server built.
- The choice is a control in the "Search criteria" box ("Match all" / "Match any"), shown when there are two or more such
  criteria; the user can switch it, and it is kept with the current search only. With "Match any", the exclusions, dates
  and folder are shown in a row of their own, "Always applied". Classic and Modern.
- An "or" between two values of one criterion does not switch to "Match any": "from Peter or Mary" (one sender list,
  either sender already matches), "Dan 或 Amy" (people, "any of these people"), "報價或估價單" (two words of the text;
  the words of one criterion must still all be in the mail, as before). The server checks this too: "Match any" from the
  AI is kept only when the request says "or" and that "or" does not just stand between two values of one criterion; the
  page then says why it searched with "Match all".
- The mail server checks the new field strictly (all or any; anything else is refused); "Match any" without any of these
  criteria is refused from the browser. Every query stays one well-formed Zimbra query with every value quoted.
- Fix: "any of these people" was kept when the AI put the same persons into the sender too.
- **Criteria box**: "Add criterion", "Match all / any", the yes / no and folder choices and the reading pane use Zimbra's
  own menus (Classic) or menus in the Modern client's style, also with the keyboard (Enter / Space / arrows, Esc closes);
  dates use Zimbra's calendar in Classic (the browser's date field in Modern). The search syntax block is collapsed
  until the user opens it (the choice is kept).
- **Help**: a **How to use** button next to **Search** opens a short guide (what to write, what the AI understands, what
  it does not do, how chips, the search syntax and relaxing work) with 10 example requests; a click runs one.
- **Icons on every button** of the tab (Zimbra's own images in Classic, drawn icons in Modern, no emoji).
- **Open in Mail** is greyed out (with the reason in its tooltip) while there are no results; Enter in an empty list does
  nothing. The request stays in the field with its criteria, also after leaving the tab.
- **Sorting**: a click on From, Subject or Date sorts the results on the mail server (again for the other direction; the
  folder column is not sortable); paging stays right, the choice is kept per user, Open in Mail uses it too.
- **Reading pane (Classic)**: a **View** menu as in Mail: reading pane at the bottom, on the right or off, applied at once
  and kept per user; the splitter position is kept per orientation; at the bottom the list keeps room and the footer
  sits under the pane. With the pane off, a click selects and a double-click or Enter opens the message.
- "排除nextcloud通知" no longer leaves out every mail with the word 通知 when the AI also names the sender.
- A whole year ("2025年の…", "in 2025", "during 2025", "2025年中") is searched from January 1 to December 31: when the
  AI gave only one of the two dates inside that year, the server adds the other. Not for "since 2025", "2025年以降",
  "2025年之後", a month or another narrower time.
- Relative dates in the accuracy set are scored against the day of the run (test tool only).
- Installer: the extension jar and the settings command are replaced as a new file (written next to it, then renamed),
  not written in place.
- The server extension changes in this release: mailboxd restarts once.

## 1.1.1

AI search improvements, from use on a real mailbox.

- **People in either direction**: "mail with Ocean", "跟 dan 有關", "Oceanさんとの" now finds mail from, to or copied
  to that person (a new criterion "With", chips in the same colour as From/To). Several people must all be involved, or
  any of them when the request says "or". A word the AI kept as text but that is the name of someone the user writes with
  (found in the user's contacts, the GAL or the emailed contacts) is moved to the people on the first search.
- **Exclusions**: "排除 Nextcloud 通知", "not Nextcloud notifications", "Nextcloud通知は除く", "except newsletters" become
  "Not from" and "Without" criteria (red chips). Zimbra indexes the parts of a message separately, so a mail with an
  attachment could not be left out by a word; the mail server now finds the mails that contain an excluded word in a
  second search and leaves them out. An exclusion that the AI missed but the request clearly says is added by the server.
- **Search syntax**: the exact Zimbra query the server built is shown under the criteria (text only, selectable, Copy,
  collapsed or expanded as the user last left it). The criteria chips remain the way to change it.
- **Reading pane (Classic)**: a click on a result shows the message in a pane inside the tab, using Zimbra's own message
  view (the same HTML cleaning, external-image blocking and attachments as in Mail), on the right or at the bottom as in
  the user's Mail setting, with a draggable splitter. Up and down arrows move through the results; a double-click or
  "Open" opens the message in Mail. A new check box "Mark as read when previewing" decides whether previewing marks a
  message read; its default follows the user's Mail setting (and its delay), and the choice is kept per user.
  Modern: a result still opens in the Modern mail view (no supported way to show a message inside a zimlet page).
- **Layout (Classic)**: the request field sits in the tab's toolbar row (no empty band under the app tabs); the request
  row, the criteria box and the list use the full width; the list reaches the scroll bar; the footer is one bar (model and
  time on the left, the source link on the right); the scope and how criteria combine are in an info tooltip next to
  "Search criteria"; the "Add criterion" control has the same size and padding as the chips.
- **Icons**: the attachment, flag and unread markers are Zimbra's own icons in Classic and drawn icons in Modern, with
  labels for screen readers (no emoji).
- **Fixes**: names in encoded form (RFC 2047, for example `=?utf-8?B?...?=`) are decoded in the list; dates in the list
  are in the user's Zimbra time zone; a full Chinese name such as 王小明 is found in the contacts through the given name.
- Names are matched whole: autocomplete matches the start of a name, so "Dan" also brought Daniel and Dana; now only
  the entries carrying that name are used for people, senders and exclusions.
- Reading pane and read receipts: a read receipt is sent or asked about only when the preview really marks the message
  read, as in Mail (with "Mark as read when previewing" off, previewing never triggers one).
- Text-direction and invisible format characters are removed from names, subjects and snippets in the list.
- All criteria must match, and all words must be in the mail (as before; now said in the info tooltip).
- The server extension changes in this release: mailboxd restarts once.

## 1.1.0

- **AI search**: find mail by describing it in your own words ("invoices from Peter last week", "unread mail with
  attachments this month").
  - The AI turns the sentence into search criteria: sender, recipient, Cc, words in the subject or the text, dates
    (relative dates resolved in the user's time zone), attachment, folder, unread, flagged. They are shown as chips the
    user can change, remove or add to; every change searches again without the AI.
  - The mail server searches the user's own mailbox and lists sender, subject, date, folder and a snippet, 50 per page.
    A click opens the message; in the Classic web client, **Open in Mail** runs the same search in the normal mail list. A name is also looked up
    in the user's address books and the GAL (what autocomplete shows the user), and the addresses found are searched too.
  - Classic web client: its own **AI Search** tab. Modern web client: **AI Search** under Integrations.
  - Only the sentence (at most 500 characters), today's date and the time zone go to the AI server, no mail content. The
    AI can only fill fixed fields, which are checked strictly; the mail server builds the Zimbra query itself and quotes
    every value, so nothing the AI or the browser writes becomes query syntax. When the AI's answer cannot be used, the
    user's words are searched as plain keywords and the page says so.
  - Only the user's own mailbox is searched (no shared folders); Junk and Trash only when the user names them. Delegated
    (view-mail) sessions are refused. Limits: one search at a time per user, four at once per mailbox server, about 10 seconds,
    2000 mailbox searches per user and day; each sentence counts as one AI request. The audit log records who searched
    and how many results, not what was searched.
  - On for everyone who has the zimlet: until the administrator sets it up, AI search uses the AI server and model of
    the first enabled mail feature (not an external server) with thinking off. The Administration Console page has a new
    **AI search** section (server, model, thinking, COS, on / off); `jt-zbr-ai-config` accepts `features.search.*`.
- The server extension changes in this release: mailboxd restarts once.

## 1.0.6

- Modern web client: the Modern zimlet now loads on Zimbra 10.1.23 and later (Modern UI 5.0.0). It declared
  compatibility with Modern UI 4.x only, so the Modern UI 5.0.0 server left it out and it did not appear at all; it now
  declares 4.0.0 and newer. Tested on Zimbra Network Edition 10.1.23. The Classic web client is not affected.
- On 10.1.23, some of Zimbra's own older Modern zimlets (zimbra-zimlet-nextcloud, zm-x-zimlet-undosend,
  zimbra-zimlet-webex, zimbra-zimlet-eml-export, zimbra-zimlet-anyframe) fail to start, and because all Modern zimlets
  are loaded together, no Modern zimlet starts while they are enabled. Remove them from the class of service or account
  zimlet list until Zimbra provides updated versions.
- Only the zimlets change; no mailboxd restart is needed.

## 1.0.5

- Modern web client: the Modern zimlet is prepared for Zimbra NE 10.1.23, which moves the Modern web client to
  Modern UI 5.0.0 (stricter Content Security Policy, new zimlet tools):
  - when the client lacks an interface the zimlet needs, the zimlet does not load and the rest of the web client keeps working;
  - an error in one of its parts hides only that part instead of breaking the web client;
  - its styles are always added by the zimlet itself, so another zimlet's styles can no longer replace them.
- Compatibility of the Modern part with 10.1.23 is still being tested. Until it is confirmed, keep the Modern UI package
  at 10.1.22 (Zimbra's three-step patch path) or use the Classic web client. The Classic web client does not change.
- Only the zimlets change; no mailboxd restart is needed.

## 1.0.4

Security update: upgrading every mailbox server is recommended.

- **Delegated administrators could change the settings** (fixed). The settings are stored in LDAP as the configuration
  of the admin zimlet jt_zbr_ai_admin. Zimbra's ConfigureZimletRequest writes that configuration for any delegated
  administrator, even a domain administrator without any granted rights, past the settings page (global administrators
  only). In 1.0.3 and earlier a delegated administrator could therefore point the AI features at their own AI server
  (the mail content sent for summaries, replies, translations and verdicts would go there) or change the other settings.
  Confirmed on a Zimbra 10.1 test server.
  - The settings are now signed (HMAC-SHA256, key derived from zimbraAuthTokenKey, which Zimbra returns empty to
    delegated administrators). A mailbox server uses stored settings only with a valid signature, not an older
    revision than the one it uses and, at that revision, with the same content (stored settings that cannot be read are treated the same way); otherwise it keeps the last good settings, records a high-severity event (Unusual
    use and the system log, settings_rejected), and the settings page shows a warning. Saving the settings page
    replaces the stored settings with signed ones.
  - Every mailbox server now keeps a local copy of the last good settings (/opt/zimbra/conf/jt-zbr-ai/settings.json),
    not only the server where they were saved.
  - Upgrade: settings saved by 1.0.3 or earlier carry no signature. On the upgrade from 1.0.3 or earlier the installer
    signs them only when they are the same as the server's local copy (written by the extension itself). Otherwise it
    does not sign them: it prints them as the extension reads them, with a fingerprint, and the servers keep their last
    good settings (the defaults on a server without any). Check that every AI server is yours, then sign them with
    `jt-zbr-ai-config upgrade-signature --accept <fingerprint>`, or save the settings page. Upgrade every mailbox server:
    settings saved on a server that still runs 1.0.3 are unsigned, and upgraded servers do not use them until the
    settings page is saved on an upgraded server.
  - When zimbraAuthTokenKey is replaced, the servers keep their last good settings and report the stored ones as not
    signed; save the settings page once.
- `jt-zbr-ai-config upgrade-signature --accept <fingerprint>`: signs the stored settings after a review (the installer prints the
  fingerprint; it changes when the settings change). The installer runs `upgrade-signature --from <previous version>`;
  the other commands sign what they save.
- The server extension changes in this release: mailboxd restarts once.

## 1.0.3

- Version shown everywhere: the Administration Console page (Home > Configure > jt-zbr-ai), the info the web client reads, the system log and the AI server requests show the installed package version. Before, a release that did not change the server extension kept the extension of an earlier release, and these places kept its version (for example v0.8.0 with 1.0.2 installed). The installer now records the version in /opt/zimbra/conf/jt-zbr-ai/installed-version on every install and upgrade; the extension reads it again when it changes, so a later release without extension changes shows its version without a mailboxd restart.
- The server extension changes in this release: mailboxd restarts once.

## 1.0.2

- Classic web client: in a message opened in its own window the AI bar has the same background as in the reading pane (a rule of the Zimbra skin made it white).
- README and Pages: a new screenshot of a normal official notice (authentication passes, the only link is the platform's own website) that the AI calls looks safe, with its reasons (fictional data).
- Only the zimlet changes; no mailboxd restart is needed.

## 1.0.1

- Modern web client: the AI bar has the same box and button sizes as the jt-zbr-pmg verdict bar (padding, spacing,
  12 px buttons with the same line height, rounded corners), so the two bars line up with the same height.
- README and Pages: new section "Users do not see the plugin". An account with its own zimlet list
  (`zimbraZimletAvailableZimlets` set on the account itself) does not use the COS list; the section shows how to find
  these accounts and add the zimlets.
- Zimlet only: no mailboxd restart.

## 1.0.0

The first 1.0 release. Compatible with 0.8.0: settings and data are kept.

- Classic web client: the AI bar lines up on the right with the jt-zbr-pmg verdict bar, and the order is the same in the main window and in a separate window (PMG on top, AI below).
- AI reply draft: whether something was typed above the quote is now found without stripping HTML tags with a regular expression (a GitHub code scanning / CodeQL alert; the old result was only used for that check, never put into the mail).
- Zimlet only: no mailboxd restart.

## 0.8.0

The version number jumps from 0.1.4 to 0.8.0: a renumbering, not a breaking change. Settings and data are kept.
The server extension changed: the installer restarts mailboxd.

**AI reply drafts**:
- Drafts follow the mail's format. A reply to an HTML mail (or when the user writes HTML) is written in HTML: the AI's
  `code`, **bold**, headings and lists are formatted, and everything else is escaped. The original is quoted the way
  Zimbra quotes replies (the user's include, prefix and header settings). Classic uses Zimbra's own reply window; a draft
  saved by the server (Modern web client, or a message opened in a separate window) has a text and an HTML version.
  Plain-text replies keep the text without Markdown marks.
- The user's reply signature is added as in a normal reply: above the quote ("outlook" style) or below it
  ("internet"), as HTML or as text.
- "AI draft" in a reply window that Zimbra opened as plain text switches it to HTML for an HTML original and quotes the
  original again as HTML; text the user already typed is kept.
- The buttons are now "Save draft: reply to sender" and "Save draft: reply all", each with its own tooltip saying who
  the reply goes to.
- When the draft is in another language than the web client, a reference translation in the user's language is shown
  below it, collapsible (the state is remembered in the browser). It comes from the same AI request, goes through the
  same checks as the draft, and is never put into the draft, the mail or the copied text.

**Other changes**:
- The user zimlet is called "AI Mail Assistant" (zh-TW「AI 郵件助理」, ja「AI メールアシスタント」); the descriptions of
  both zimlets start with "jt-zbr-ai:".
- The AI bars keep 8 px from the pane edges in every layout (reading pane right or bottom, separate window).
- AI answers in Traditional Chinese follow a fixed wording list (for example 記錄, 快取, 介面).
- zh-TW: "Collapse" is now 「收合」.

**Security** (upgrade recommended):
- Markdown marks could hide a link, address or number from the check of AI answers: `evil**.**com` or ``0912`345`678``
  passed the check but is shown as a plain address or number once the marks are rendered. The marks are now removed
  before checking, in every feature (AI check, summary, translation, reply draft).
- The AI's text and the original mail are untrusted: the HTML of a draft is written only through an escaping writer,
  the quoted original is cleaned by Zimbra's own HTML cleaner, anything still active makes the plain text be quoted
  instead, and the quoted original is rebuilt tag by tag from an allowlist: no remote images, backgrounds, `srcset` or
  `poster`, no style declarations with `url()` or `image-set()` (also when written with character references or CSS
  escapes), no event handlers or comments; only images of the message itself (`cid:`) or embedded images stay.
  The HTML handling scans each text once (no regular expressions), so hostile mail cannot slow it down.

## 0.1.4

**Security** (upgrade recommended):
- Some models write a character they cannot spell as its bytes (for example `<0xE7><0xBC><0xB7>`). The server now turns
  them back into text before it checks links, addresses and numbers, so a link spelled in bytes is checked too.
- Invisible characters in AI answers (zero-width, bidi controls, fillers and the like) are removed first: they could hide
  text or split a link so that the check missed it.
- Phone and account numbers written in other digits (for example Arabic-Indic ٠١٢) are checked like ASCII digits.
- Domains and e-mail addresses with non-English letters (for example `王@evil.com`, `例子.公司`) are checked against the
  mail too.
- Phone numbers with other separators (dashes, the Japanese long-vowel mark "ー", middle dots, dots) or with
  variation selectors between the digits are recognized and checked.
- Links with an ideographic full stop for the dot (`paypal-login。com`), very narrow spaces around the dot, and
  `evil[.]com` are checked too.
- The advice of an AI check no longer names domains or IP addresses (before: no links, e-mail addresses or phone
  numbers). File names such as `invoice.zip` are not affected.
- A link written right after Chinese text in the mail ("網址example.com") is no longer treated as missing from the mail.

**Changes**:
- "Summarize again" makes a new summary instead of returning the one kept for 30 minutes.
- Admin console, Japanese: full-width parentheses.

Needs a mailboxd restart (the installer handles it).

## 0.1.3

- **Separate message window**: a message opened in its own window (Classic web client) shows the results already
  made for it in the main window: AI check, thread check, correspondence history, summary, translation and reply draft,
  collapsed or expanded as there. Before, the window showed only the button and a click sent the message to the AI
  again. Results made in the separate window show in the main window too. A check still running in the main window is
  not taken over.
- The note "jt-zbr-ai was updated on the server, reload the page" appears only when the server is newer than the page,
  not after an update of the web client part alone.
- Summary: a deadline without a date no longer starts with a stray colon; English "Kevin: file…" has its space after
  the colon again; Japanese text uses full-width parentheses.
- Documentation: each plugin README links to its page on the project website; the website shows the data flow of
  "How it works" as a diagram (browser, Zimbra mailbox server, AI server: what goes where and what does not); a new
  summary screenshot (made-up 10-message thread).

Web client update only: the extension is unchanged, so mailboxd is not restarted. The Administration Console and the
server keep reporting 0.1.2 until the next release that changes the extension.

## 0.1.2

**New**:
- **Correspondence history**: a new **History** button on the AI bar (also in the toolbar **AI** button and the
  right-click menu, Classic and Modern) shows whether the user has exchanged mail with the sender outside this
  conversation: messages received and sent, first and latest date, the latest other conversations, other senders of
  the same domain. A Reply-To that differs from the sender is looked up as well, and "no earlier mail with this
  address" is pointed out. Only the user's own mailbox is searched (not Junk, Trash or shared folders), by the mail
  server itself: no AI server is used and it does not count towards the daily AI requests (at most 300 searches per
  user and day, one at a time). Only mail in Sent counts as sent; failed SPF / DKIM / DMARC of the message and a message
  that claims to come from the user are pointed out, since the sender field can be forged. Administration Console: on
  by default (for the COS the AI features are limited to), can be switched off or limited to COS.
- **Command line settings**: `jt-zbr-ai-config show | set KEY=VALUE ... | unset servers.ID | import FILE`, installed by
  the installer as `/usr/local/sbin/jt-zbr-ai-config`. Same checks as the settings page, API keys only from standard
  input (asked for without echo), every change written to the system log; it runs the settings code as zimbra without
  access to root's terminal. See "Command line" in the README.
- Settings now carry a revision: the console page and the command line refuse to save over a change the other made in
  the meantime.

mailboxd needs a restart (the installer takes care of it).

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
