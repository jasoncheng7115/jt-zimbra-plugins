# jt-zbr-dlp v0.6.0

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Part of [jt-zimbra-plugins](../../README.md).

**Mail to recipients outside that fits one of your rules waits in Zimbra until another person approves it.**
For example mail with many ID numbers, card numbers or drawings attached. The mail stays in Zimbra's own mail queue from beginning to
end: no relay host and no other mail gateway is needed. No file of Zimbra is changed.

## Features

- **Rules** look at attachment types (also inside ZIP files), the content of files, ID card numbers (one letter and nine digits), card numbers, words, the size and
  the number of recipients outside. They can be for some senders only, or leave out the domains of partners.
- **Three actions**: only record, hold for approval, refuse.
- **Three modes**: off, observe (only recorded, all mail is sent as usual), hold mail.
- **Approvers** by address, distribution list or domain of the sender, with CSV import. The final approvers are asked when no line fits.
  Nobody can approve their own mail.
- **Every way of sending**: web client, Outlook, Thunderbird, phones. People who do not use the web client open a page of its own from
  the link in the notice.
- **Senders** see their own held mail and can withdraw it.
- **Notices** tell approvers that mail is waiting and senders what was decided. They contain neither subject nor content of the mail.
- **Auditors** see the records of everybody, past ones too, and all content that was kept. They cannot approve anything.
- **Evidence** (optional): a copy of recorded and decided mail is kept as long as its record, with a check value and a list of who opened it.
- **Administration Console**: status, waiting mail, rules, approvers and settings.
- Classic and Modern web client; English, Traditional Chinese, Japanese; light and dark.

## Screens

Names and contents in the pictures are invented.

**Modern web client: mail waiting for approval**

![Modern web client: mail waiting for approval](docs/screenshots/list-en.png)

**Modern web client: one mail with sender, recipients, rules, attachments and text**

![Modern web client: one mail](docs/screenshots/mail-en.png)

**Classic web client: a scanned form, its numbers were found by text recognition**

![Classic web client: a scanned form, its numbers were found by text recognition](docs/screenshots/scan-en.png)

**The page of its own (phone, dark)**

![The page of its own (phone, dark)](docs/screenshots/phone-en.png)

**Classic Web Client: an auditor opens a mail that was decided**

![Classic Web Client: an auditor opens a mail that was decided](docs/screenshots/audit-en.png)

**Administration Console: rules**

![Administration Console: rules](docs/screenshots/admin-rules-en.png)

**Administration Console: content check**

![Administration Console: content check](docs/screenshots/admin-check-en.png)

**Administration Console: settings**

![Administration Console: settings](docs/screenshots/admin-settings-en.png)

**Administration Console: auditors, copies and other mail servers**

![Administration Console: auditors, copies and other mail servers](docs/screenshots/admin-evidence-en.png)

## Requirements

Zimbra 10.1, Open Source Edition or Network Edition. Install it on every mailbox server; hosts with only the mail transfer service (MTA) do
not need it.

Tested on Open Source Edition 10.1.21, including holding and approving mail. On Network Edition 10.1.23 the installation and the pages are
tested; holding mail is not tested there yet, so begin with the mode "Observe".

## Installation

On every mailbox server, as root:

```bash
curl -fsSLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-dlp-v0.6.0/jt-zbr-dlp-install.sh
bash jt-zbr-dlp-install.sh
```

mailboxd must restart once; the installer asks first (with `--no-restart` you do it yourself). **After the installation the mode is "Off":
no mail is checked.**

Then set it up in the Administration Console, **Home > Configure > jt-zbr-dlp**:

1. Add rules under "Rules", say who approves whose mail under "Approvers", and fill in the final approvers under "Settings".
2. Begin with the mode "Observe". After a few days look at "Mail > Only recorded" to see what would have been held, and adjust the rules.
3. When it fits, change to "Hold mail".

Users find the page in the tab **Outgoing mail approval** (Classic: main menu, Modern: below **Mail**). People without the web client open
`https://your-mail-server/service/extension/jt-zbr-dlp`.

To remove it, set the mode to "Off", decide about the waiting mail, then run `bash jt-zbr-dlp-install.sh --uninstall`; `--purge` deletes the
records, too.

## How it works

Zimbra's Postfix asks the plugin about each message (milter interface). Mail that fits is put on Postfix's hold queue. Approving releases it;
rejecting, withdrawing or running out of time deletes it. Released mail goes on as usual, with virus check, DKIM signature and your relay settings.

- **When it is on**, Zimbra needs its own milter service to be on as well. That service uses about 150 MB of memory and enforces who may send to
  a distribution list. Changing between off and the other modes makes the mail service reload: it takes one to two minutes, and for up to
  about a minute it answers "try again later". Senders repeat automatically; mail of these minutes may arrive a few minutes late. If sending from the web
  client fails in that moment, send again shortly after. Off puts the earlier settings back.
- **While mailboxd is stopped** (for example during a restart): in observe mode mail goes on as usual. In hold mode the mail server answers
  all mail, incoming mail too, with "try again later" until mailboxd is back, so that nothing leaves unchecked.
- **Time limit**: mail that nobody approves is deleted after the time you set (1 to 96 hours, 72 by default), and the sender is told.
- **Mail that cannot be taken apart** (damaged, for example): a mail program may show more than was checked. As soon as any rule is on, such
  mail is held in hold mode.
- **Mail with recipients inside and outside** waits as a whole.

## PDF files, pictures and the check by AI (optional)

All three are off by default and set in the Administration Console on the page **Content check**.

- **PDF files**: install the package on every mailbox server (`apt install poppler-utils`, on Red Hat and Rocky `dnf install poppler-utils`), then
  switch it on. The files are read in a separate process with limits for time and memory. Scanned pages have no text and stay "not checked" without text recognition.
- **Pictures and scans (OCR)**: install Tesseract and its languages on every mailbox server, for example
  `apt install poppler-utils tesseract-ocr tesseract-ocr-chi-tra tesseract-ocr-jpn` (Red Hat and Rocky, from EPEL:
  `dnf install poppler-utils tesseract tesseract-langpack-chi_tra tesseract-langpack-jpn`), choose the languages and switch it on.
  - Read are PNG, JPEG, GIF, BMP, TIFF and WebP files, scanned pages in PDF files, and such pictures in Office and ZIP files, also when they lie on
    their side. Everything happens on the mail server; nothing is sent elsewhere.
  - It takes about 5 to 30 seconds a page, one page at a time, at low priority. The page **Content check** measures your server with a sample page.
  - Sending does not wait: in hold mode a mail is put on hold only when a rule about its content may depend on a picture, and goes on by itself when
    nothing is found. A picture that was read before, such as the logo in a signature, is known and holds nothing up.
  - What is found this way is always decided by a person, even when the action of the rule is "Refuse", since single characters can be wrong.
  - When not every picture could be read, because there are too many, the time is over or a language is missing on the server, a person decides. You can
    change that to "send the mail on and record it". Damaged pictures, animations and files that are more than a picture count as "not checked".
  - Senders take turns, so one mail with many pictures does not keep the mail of others waiting.
- **AI**: enter the address, the model and the company rules in plain words, try them out with an invented text, then add a rule with the
  condition "AI". Its other conditions decide which mail is sent to the AI server; without any, that is all mail to recipients outside.
  - In hold mode such mail waits until the AI has answered, usually seconds to minutes; the sender sees "Being checked". If nothing is found it
    is sent on by itself. If a violation is found, a person decides and sees the reason.
  - Without an answer within the time you set, a person decides. You can change that to "send the mail on and record it".
  - Mail that another rule already holds or refuses is not sent to the AI server.
  - In observe mode mail goes out at once, and a copy is checked afterwards.

An AI model can overlook things and can be wrong. It adds to the fixed rules and does not replace them.

**Isolated reading**: the programs that read PDF files and pictures see only the programs of the system and the one file they read. They see no
mailbox data, no keys and no other processes, and they have no network. An attachment made to break its reader can then hardly affect the mail
system. This uses the user namespaces of Linux, which are available by default on Ubuntu 22.04; no further package is needed. Where the system
does not allow them, the programs still run with limits for time and memory, and the administration console shows a warning.

## When nobody could approve

Nobody approves their own mail, so settings can leave a mail without anybody to decide. **Name at least two final approvers who can sign in**: then there is
always one, whoever sends.

- Approvers, final approvers and auditors who do not exist or cannot sign in are not saved, nor are lists without anybody who can. Only switching the
  plugin off is always possible.
- The status page names everybody whose own mail nobody else could approve.
- An approver who is closed, locked or deleted later: waiting mail goes to the other approvers within minutes. In mode "hold mail" the administrators and
  final approvers get a notice.
- A mail that nobody can approve: the administrators get a notice and can decide in the Administration Console, except on their own mail. Without a
  decision the mail is deleted after the time you set; it is never sent by itself.

## Several servers

The settings are in LDAP and shared by all servers. Every MTA asks the plugin on its own host; a host with only an MTA asks a mailbox server.
The pages gather the mail of all mailbox servers and name the ones that did not answer.
Mailbox servers without this plugin are not connected, and the status page names them. Install it there, then save the settings again.

### Two separate Zimbra systems

When one Zimbra sends its mail through another one and both have the plugin, the second one would check the mail again. Enter the address of the first
one in the settings of the second one under **Already checked by these servers**. Mail that comes from there without a sign-in is then not checked again;
mail of people who sign in is still checked. Enter only servers on which the plugin is switched on, otherwise that mail is not checked at all.

## Auditors and evidence

For questions that come up later: who sent what, what was in it, who approved it and who has looked at it.

- **Auditors** are accounts or distribution lists you name in the settings. They get an **Audit** tab on their page, with all records that are kept, search
  and period. They cannot approve, reject or change settings.
- **Keep a copy** is off by default. Without it, a mail that was sent, refused or decided has a record but no content, and nobody can see it later. It works
  for mail from the moment you switch it on. The copy has the whole mail with its attachments and is deleted together with its record. When you switch the
  setting off, the copies are deleted within a minute.
- **Administrators may open the content** is off by default, too, and applies to all global administrators.
- Each time an auditor, an administrator or an approver opens the content, the record notes who, when and how often. It is also written to Zimbra's audit log.
- A check value (SHA-256) is made when the mail arrives. The page says whether the copy still fits it. It shows changes of the file, but it is stored on the same
  server: whoever controls the server as root could change both. If you need more, export the mail together with its check value and keep both elsewhere.
- Set the days to keep the records as long as you may need them (180 by default). Each server keeps at most 20,000 finished records; above that the
  oldest ones are deleted with their copies.
- The room for copies is limited (10 GB by default). When it is used up, existing copies stay, new ones are not kept, and the status page shows a warning.
- Only mail that fits a rule is recorded. This is no archive of all mail.

## Data and privacy

- Records are in `/opt/zimbra/data/jt-zbr-dlp`, readable only by the `zimbra` user, and are deleted after the days you set (180 by default).
  A copy of the message is kept only while it waits, to show its content, and is deleted once it is decided, unless you switch on **Keep a copy**.
- Whether approvers may see the content is set for each line of the approvers. Administrators see it only when you allow it, auditors always.
- Holding, opening the content and every decision are written to Zimbra's audit log.
- The plugin does not connect to any outside service, unless you switch on the check by AI. Then the AI server receives sender, recipients,
  subject, text and the readable text of the attachments of the mail it checks. A server outside your own network has to be allowed first and
  needs https. What the server keeps depends on that server. Its key is stored encrypted.
- The reason written by the AI is stored in the record, and administrators see it, too. The AI is told not to repeat content of the mail in it, but
  this cannot be guaranteed.
- In many places the law limits the checking of employees' mail. Find out what applies and inform your staff before you switch it on, the
  observe mode included.

## Limits

- The content of encrypted files and ZIP files inside ZIP files is not checked, nor that of PDF files, pictures and scanned pages unless you switch
  it on. The rule "Files that cannot be checked" can hold such mail.
- Text recognition helps to find text and proves nothing: handwriting, small, blurred or unusual print is often missed. Drawings and
  other picture formats (such as EMF) are not read; files with them count as "not checked".
- Not checked: mail from outside that a filter or forwarding sends on, external accounts with their own SMTP server, shared folders and
  public links.
- Mail that reaches the server without a sign-in and is addressed to your own people or lists counts as incoming, even when a list also has
  members outside. Devices that send without a sign-in are checked when they write to somebody outside directly.
- File types are taken from the file name, so renaming a file avoids a rule about types. Office and ZIP files are read under any name.
- This is a tool against mistakes that also keeps a record. It cannot stop everybody who wants to leak data on purpose.

## Building from source

Run `bash release.sh` (needs JDK 17 and Python 3; Zimbra's libraries go into `extension/lib-compile/`, see `extension/build.sh`).

## License

AGPL-3.0, see [LICENSE](../../LICENSE). An independent project, not connected with Synacor. Zimbra is a trademark of Synacor, Inc.
