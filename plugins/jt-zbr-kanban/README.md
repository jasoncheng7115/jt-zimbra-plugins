# jt-zbr-kanban v1.3.0

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Part of [jt-zimbra-plugins](../../README.md).

**Website:** [https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-kanban/](https://jasoncheng7115.github.io/jt-zimbra-plugins/jt-zbr-kanban/) — features, screenshots and install commands.

A **Kanban board and Gantt chart for Zimbra Tasks**, in the Zimbra Classic and Modern web client. Every task list is a column, a
card is an ordinary Zimbra task, and dragging a card moves the task or changes its status. Nothing is copied to another
system: the board reads and writes the tasks the user already has, so the native Tasks view and CalDAV clients keep
working with the same data. Changes sync both ways: edits on the board are written to the tasks directly, and edits
made in the native Tasks view, on a phone or by other tools show up on the board after a refresh. Zimlet only, no server extension: installing or upgrading does not restart mailboxd.

## Features

- **Board** (the **Kanban** tab): one column per task list (folder), in folder order. In **Settings** columns can be
  reordered and hidden, and each list (and the Done column) can be set to start expanded or collapsed; the arrow in a
  column header collapses or expands it for the current visit. Sub-lists are columns too (the tooltip shows their
  path), and system lists such as Tasks show Zimbra's localized name. The column width is set in Settings: a fixed
  width in pixels (200 to 600), or fit to the screen width (open columns share it).
  - Cards show the subject, a due label in words (3 days overdue, Today, Tomorrow, Wed 12/09, 12/25), priority,
    percent complete, location, a bell when a reminder is set, a paperclip when the task has attachments, the task's
    tags and the newest progress note. Pointing at a card (or giving it keyboard focus) shows the task's details in a
    small hover card. Percent complete is shown as bar and number, bar only, colored number or not at all
    (**Progress display** in Settings). **Cards show** in Settings turns tags, location and progress off one by one;
    this changes the cards only: the side panel, the Gantt chart, search and export stay complete. The due label does not rely on color alone; light and dark colors follow the
    Zimbra theme, and the accent color follows the Zimbra skin.
  - Sorted by due state (overdue, today, tomorrow, this week, later, no date), then priority, due date and subject.
    "This week" runs to Sunday, so a task due at the weekend is not shown as "later".
  - Search (subject, location, notes), quick filters (**All**, **Today and overdue**, **This week**, **High
    priority**) and a tag filter. **+** in a column header adds a task to that list.
  - **Drag a card** to another column to move the task to that list. Each column can have a **Status when dropped
    here** (No change, In progress, Waiting on someone, Deferred); when a card leaves, the status is set back to "In
    progress" only if it is still the status that column set. **Allow dragging** in the toolbar turns dragging off on
    the board, in the Tags view and in the Gantt chart, so nothing is moved by accident; a click still opens the task.
  - **To a list of another owner** (your list and a shared list, or two people's shared lists): the board asks first,
    because the task then moves into that person's mailbox and belongs to them (and the other way round). It needs the
    right to delete in the list it comes from and to add and edit in the target list. The task gets a **new ID**;
    content, attachments, reminder, dates, status and priority move with it, tags do not (see Limitations). While the
    move runs the card is greyed out; if the board cannot confirm the new place, it says so and reloads.
- **Done column** (green check mark): a virtual column with the tasks completed in the last 14 days (1 to 365 days in
  Settings). It can be moved among the lists, hidden and set to start collapsed in Settings. Dropping a card there sets
  the task to Completed and 100 %; dragging it back sets "In progress" and 0 %.
- **Tags**: the user's Zimbra tags, the same as in Mail and Tasks, as colored chips on the cards and in the side panel
  and as colored dots in the Gantt chart. Add or remove tags in the side panel and filter by tag; both use a popup
  tag picker with the tag colors, keyboard navigation and a search box when there are many tags. Tags of a shared
  list's owner are shown by name only and are not mixed with your own tags.
- **Tags view** (the **Tags** button): one column per tag plus "No tags"; a task with several tags appears in each of
  them. Dragging a card from one tag column to another changes its tags. Tag columns can be reordered, hidden and set
  to start collapsed in Settings. The board remembers the last view used.
- **Shared task lists**: lists other users shared with you are columns too, styled by permission.
  - Editable: dashed column border, the owner's badge and name under the header, the owner badge on each card.
  - Read-only: the same plus a lock and "Read-only"; cards cannot be dragged, the side panel is view only, the header
    has no "+".
  - Your own lists shared with others carry a "Shared with others" icon; hovering shows with whom and with which
    permission.
  - A share that no longer works (unshared, deleted) shows "This shared list cannot be read" instead of old data, and
    can be hidden in Settings.
  - Buttons for actions the permission does not allow are not shown; if the server refuses because the permission
    was just changed, the board shows the error and reloads.
- **Side panel**: click a card to edit subject, location, priority, status, percent complete, list, start and due
  date, reminder, tags and notes. Changes stay in the panel until **Save**, which writes every changed field at once
  (a changed list moves the task); **Cancel** puts the fields back, and closing the panel with unsaved changes asks
  first. **Move to Trash** asks for confirmation inside the page. If the task was changed elsewhere in the meantime,
  nothing is overwritten: the panel says so and loads the current version. **Attachments** can be added right in the
  panel (**Add attachment...** or drop files on the Attachments section, several at once) or removed (asks first); the
  rest of the task stays as it is. With unsaved field changes, the panel asks you to save or cancel them first.
- **Progress log**: add a note from the side panel (saved at once) and it is put at the top of the task notes as
  `[YYYY-MM-DD HH:MM] text`, newest first, one line per entry. The first entry is separated from an existing
  description by a `---` line. The side panel shows the log as a timeline; the newest entry is shown on the card.
  Each entry can be **edited** (the time stays; Enter saves, Esc cancels) or **deleted** (asks first), written at once;
  an entry that was changed elsewhere in the meantime is not overwritten and the current version is loaded.
  Because it is plain text in the notes, every client that shows task notes shows the log.
- **Checklists in the notes**: lines like `- [ ] item` and `- [x] item` are shown as check boxes; a click writes the
  change at once and touches only that line's mark. The notes editor has **Save** and **Cancel** buttons, and Esc
  leaves it too (asks first when the text was changed).
- **Gantt chart** (the **Gantt** button): Day, Week or Month scale with a two-row date header (month and day, month
  and week with the ISO week number, year and month); **Range** Current (2 weeks back to 3 months ahead, the
  default), This week, Next week, This month, Next month, This quarter, Next quarter, This year, All or Custom (start
  and end date); grouped by List, Priority or None. Grouped by list, the lists are shown as a **Tree** (sub-lists
  under their list, other people's shared lists under their owner, groups collapsible) or **Flat**. Today line and
  weekend shading; a task with start and due date is a bar that shows its percent complete, a task with only a due
  date is a diamond. Drag a bar to move it or drag its ends (handles work on short bars too) to change the start or
  due date (whole days); a change can be undone for 10 seconds. **Bar labels** hides the text beside the bars, and the
  task-name column can be resized by dragging its edge (double click resets it). Tasks without dates are listed as
  "Unscheduled" (collapsible): drag on the timeline to give one a due date. Completed tasks are hidden unless **Show completed** is
  on.
- **Export** (the **Export...** menu): what is shown (view, filters, search, tag filter, Gantt period and grouping) as
  Excel (.xlsx), OpenDocument (.ods) or CSV, built in the browser: a title row with the filters, frozen header,
  autofilter, real date cells, and for the Gantt chart a sheet with a date header, weekend shading, the today column
  tinted, separate colored bars and the tree indent. Text is written as text, never as a formula.
- **Stays current**: while the board is open and in use, changes made elsewhere (another window, a phone, a CalDAV
  client) show up within about half a minute (Modern web client: within a minute); **Refresh** in the toolbar or
  Zimbra's own refresh button (top right, Classic web client) reloads at once.
- **Open in new window** (icon at the right end of the toolbar): the board in a window of its own with only the board
  and its toolbar (Zimbra's logo, search and tabs hidden); **Show Zimbra** / **Board only** in that window switches the
  header back and forth, and a second click brings the open window to the front.
- **Modern web client** (Network Edition): the same board, Gantt chart, Tags view, side panel and settings in a
  **Kanban** tab below **Calendar**. The settings are shared with the Classic web client. On phones one column is
  shown at a time: column tabs or swipe to switch, touch and hold a card to drag it, the side panel full width (swipe
  right to close it). On a phone the toolbar is folded to one row (current view, New, Refresh); a tap on the view name
  opens search, filters, the other views, the Gantt options, export and settings. While it is folded, a funnel icon shows
  how many filters are on.
- Three languages: English, Traditional Chinese, Japanese.

## Screenshots

### Classic web client

**Board: task lists as columns, due labels, the Done column**

![Board: task lists as columns, due labels, the Done column](docs/screenshots/board-en.png)

**Side panel: task fields with Save, tags and the progress log**

![Side panel: task fields with Save, tags and the progress log](docs/screenshots/panel-en.png)

**Shared task lists: editable (dashed border, owner badge) and read-only (lock)**

![Shared task lists: editable (dashed border, owner badge) and read-only (lock)](docs/screenshots/shared-en.png)

**Moving a task to another person's list: the board asks first**

![Moving a task to another person's list: the board asks first](docs/screenshots/confirm-move-en.png)

**Gantt chart: week scale with the two-row date header, lists as a tree, today line**

![Gantt chart: week scale with the two-row date header, lists as a tree, today line](docs/screenshots/gantt-en.png)

**Tags view: one column per tag; dragging a card changes its tags**

![Tags view: one column per tag; dragging a card changes its tags](docs/screenshots/tags-en.png)

**Settings: order of the columns, what cards show (tags, location, progress), progress display, column width**

![Settings: order of the columns, what cards show (tags, location, progress), progress display, column width](docs/screenshots/settings-en.png)

**The exported spreadsheet: the task list sheet**

![The exported spreadsheet: the task list sheet](docs/screenshots/export-list-en.png)

**The exported spreadsheet: the Gantt chart sheet**

![The exported spreadsheet: the Gantt chart sheet](docs/screenshots/export-gantt-en.png)

### Modern web client

**The Kanban tab below Calendar**

![The Kanban tab below Calendar](docs/screenshots/modern-board-en.png)

**Side panel**

![Side panel](docs/screenshots/modern-panel-en.png)

**Gantt chart**

![Gantt chart](docs/screenshots/modern-gantt-en.png)

**On a phone: the board (one column at a time, column tabs), the opened toolbar, the side panel, the Gantt chart**

![On a phone: the board (one column at a time, column tabs), the opened toolbar, the side panel, the Gantt chart](docs/screenshots/modern-phone-en.png)

## How it works

- The board is a zimlet that runs in the user's browser. It uses the same SOAP requests as the native Tasks view,
  with the user's own session: it loads the task lists (one request) and the tasks (one search), and sorts on the
  client.
- A save reads the task, changes only the fields that were edited and writes it back with the version the board
  read. If someone changed the task in the meantime, Zimbra refuses the write and the board reloads instead of
  overwriting it.
- "Completed" means status completed and 100 % together; the board sets both.
- Board settings (column order, hidden and collapsed columns, status per column, days in the Done column, what cards show, progress
  display, Allow dragging, Gantt options) are stored as zimlet user properties in the user's account; the Classic and
  Modern web client use the same settings.

## Requirements

- **Zimbra 10.1**, Open Source or Network Edition (tested: OSE 10.1.21, NE 10.1.22 and NE 10.1.23).
- **Classic web client** on both editions; **Modern web client** on Network Edition (Zimbra has no Modern web client in
  the Open Source Edition). The installer adds the Modern zimlet only where it can be used.
- The Modern part is tested on Zimbra NE 10.1.23 with Modern UI 5.0.0, and Modern UI 4.x (10.1.22) keeps working; the
  Classic web client is not affected. On 10.1.23 some of Zimbra's own older Modern zimlets stop every Modern zimlet
  from starting: see [Modern web client: no Modern zimlet starts on Zimbra 10.1.23](#modern-web-client-no-modern-zimlet-starts-on-zimbra-10123).
- Nothing else: no server extension, no database, no outside service.

## Installation

Run as **root** on **every mailbox server**:
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-kanban-v1.3.0/jt-zbr-kanban-install.sh
bash jt-zbr-kanban-install.sh --account user@example.com     # try it with one account first
bash jt-zbr-kanban-install.sh --cos default                  # then enable it for a COS
```
The installer downloads the package of the same version, checks its SHA-256 and deploys the Classic web client
zimlet and, on Network Edition, the Modern web client zimlet. mailboxd is not restarted.

Who gets the board:
- `--cos <name>` (repeatable) or `--all-cos`: enable it for these COS. `--cos none`: for no COS.
- `--account <user@domain>` (repeatable): enable it for single accounts, in addition to any COS. Zimbra uses an
  account's own zimlet list instead of its COS list, so the installer gives the account its own full zimlet list (its
  current list plus the board); later zimlet changes in the COS no longer reach that account until you uninstall.
- Without any of these, a first install enables nobody; an upgrade keeps the current COS and accounts.
- On a first install, Zimbra itself enables a newly deployed zimlet for the `default` COS. The installer takes that back
  right away (unless you chose that COS), but users of the `default` COS who load the web client in those few seconds
  may see the Kanban tab until they reload. After that, `--cos none --account …` leaves the board to those accounts only.

Other options: `--package <file>` (install from a downloaded package), `--no-modern` (Classic web client only).
`--help` shows all. Users then reload the web client with **F5 / Ctrl+R / Cmd+R** and find the **Kanban** tab (Modern
web client: below **Calendar**).

### Users do not see the plugin

An account can have its own zimlet list (`zimbraZimletAvailableZimlets` set on the account itself, for example in the
Administration Console). Zimbra then uses that list instead of the COS list, so enabling the zimlet for the COS
(`--cos`, `--all-cos`) does not reach that account.
Zimlet names: `jt_zbr_kanban` (Classic web client) and `jt_zbr_kanban_modern` (Modern web client, Network Edition).

**1. Find the accounts that have their own list** and look at the list of one of them:

```
su - zimbra -c "zmprov sa '(zimbraZimletAvailableZimlets=*)'"                    # accounts with their own list
su - zimbra -c "zmprov ga user@example.com zimbraZimletAvailableZimlets"         # the list of one account
```

`zmprov ga` also shows the values inherited from the COS; only the `zmprov sa` search tells which accounts have their
own list. A value `-jt_zbr_kanban` in an account's list means the board was turned off for that account on purpose: do
not just add it. The installer's `--account` replaces that value with `+jt_zbr_kanban`, so run it for such an account
only if the user should get the board after all.

**2. Enable the board for one account** with the installer (`--account` is repeatable). It adds the board to the
account's own list and keeps the account's other zimlets. An account without its own list gets its current list (the
zimlets of its COS) plus the board as its own list, so it keeps its COS zimlets. The COS selection stays as it is;
accounts enabled with `--account` already have the board in their own list:

```
bash jt-zbr-kanban-install.sh --account user@example.com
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
Modern zimlet starts: not jt-zbr-kanban's and not Zimbra's own 5.x zimlets either. The Classic web client is not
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

## Upgrade

Run the installer of the new version on every mailbox server:
```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-kanban-v<new-version>/jt-zbr-kanban-install.sh
bash jt-zbr-kanban-install.sh
```
The COS selection and the enabled accounts are kept. No mailboxd restart. Users reload the web client afterwards.

## Uninstall

```
bash jt-zbr-kanban-install.sh --uninstall           # asks first; add --yes to skip the question
```
Removes the zimlet, its COS entries and its account entries; accounts the installer enabled go back to their
COS zimlet list when nothing else was changed there. **The tasks are not touched.** The board settings stay in the
accounts as unused zimlet properties.

## Data and privacy

- **No server component**: there is no extension, no extra service and no outside connection. The browser talks
  only to the user's own Zimbra server.
- **The data stays in Zimbra Tasks**: lists, tasks, dates, status, notes and the progress log are ordinary task
  data, included in Zimbra's backups and available to CalDAV clients and the native Tasks view.
- **Permissions are Zimbra's**: what a user can see and change in a shared list is decided by the Zimbra server; the
  board only hides the buttons the permission does not allow.
- **Content from others is shown as text**: subject, location, notes and owner names (which can come from shared
  lists) are inserted as text, not as HTML; HTML notes are shown as plain text. The zimlet does not use `eval`.
- **The installer** checks the package's SHA-256, accepts only well-formed COS names and account addresses, checks
  COS names from LDAP before using them, works in a private temporary directory and does not restart services.
- Every release is installed and verified on a mail server before it is published. See
  [SECURITY](../../SECURITY.md) to report a problem.

## Limitations

- A move to a list of **another owner** gives the task a **new ID** in that mailbox (Zimbra copies it there and deletes
  the old one): links, bookmarks or tools that use the old ID stop working and have to look the task up again. **Tags**
  stay behind, because each mailbox has its own tags. The side panel's list field only offers lists of the same owner;
  drag the card on the board to move it to another owner. **Private** or **confidential** tasks are not moved to another owner's list.
- **Recurring tasks** and tasks assigned by someone else are read-only on the board (lock icon).
- Cards are sorted automatically; manual order within a column is not available yet.
- The Classic web client version is for desktop browsers; on phones and tablets use the Modern web client (Network
  Edition).

## Building from source

Only needed for development. `release.sh` builds the release assets into `dist/release/` (package, installer,
SHA256SUMS) with Python 3; `zimlet/build.py` packs the Classic and Modern zimlets into `dist/`
(the package contains the Classic and the Modern zimlet; `JT_KANBAN_MODERN=0 ./release.sh` builds a Classic-only package for tests). No Zimbra libraries are needed.

## License

[GNU Affero General Public License v3.0](../../LICENSE) (AGPL-3.0-only).
The version number in the board's toolbar links to this source code, as AGPL-3.0 section 13 requires. If you run a
modified version for other users, point that link to your modified source.

## Disclaimer

This project is not affiliated with or endorsed by Synacor, Inc. (Zimbra). Zimbra is a trademark of its owner. Use at
your own risk and test in a non-production environment first.
