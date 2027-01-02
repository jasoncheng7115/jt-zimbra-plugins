# Changelog — jt-zbr-kanban

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 1.3.0

- Phones (Modern web client): the toolbar is folded to one row with the current view, New and Refresh. A tap on the view name
  opens the rest: search, filters, the other views, the Gantt options, export and settings, with large touch targets. While it
  is folded, a funnel icon shows how many filters are on; a tap on it leads to **Clear filters**. This also applies to a phone
  held sideways. The Classic web client folds the toolbar only in windows so narrow that parts of it were cut off before. Wide
  windows look the same as before.
- Settings: **Cards show** has separate switches for tags, location and progress. All are on at first, so cards look the same
  until you change them. Without progress, cards show neither the percentage nor the latest progress note. The side panel, the
  Gantt chart, search and export stay complete, and the tasks do not change.
- The settings dialog fits the width of a phone.
- When only a tag filter is on, empty columns now say that no task matches instead of that there are no tasks.
- Zimlets only: mailboxd is not restarted.
- Phones: the tabs for the columns are high enough for a finger again. A rule of the Modern web client had made them too low.

## 1.2.6

- Classic web client: when the window is too narrow for all tabs, the ones without room now go into a menu **More** at the end
  of the row. Until now they were cut off and could not be reached. The open tab always stays visible.
- Zimlets only: mailboxd is not restarted.

## 1.2.5

- Modern web client: the **Kanban** tab is now below **Calendar**, next to Zimbra's own tab, where the tasks belong;
  until now it was under Integrations. The old address still opens the board.
- Fixed: moving to an element near the edge (for example with the Tab key) could push the whole page to the left; the
  message with Undo was then outside the window.
- Zimlets only: mailboxd is not restarted.

## 1.2.4

- Gantt chart, Month scale: the month the period starts in now has its own cell in the date header. The default
  period (Current: 2 weeks back, 3 months ahead) mostly starts in the middle of a month, and that first month had no
  month label at all: in the middle of December the header showed no December and only the next year. The same applied
  to the first, cut-off week on the Week scale. A cut-off week or month is now labelled by its first visible day, and a
  label that does not fit a narrow cell is left out (shown as a tooltip) instead of being cut. Classic and Modern web
  clients.
- Only the zimlets are updated; mailboxd does not need a restart.

## 1.2.3

- Classic web client: the text in the task's side panel (progress log, description) can be selected and copied again,
  with the mouse or with the browser's right-click menu. Zimbra's Classic web client blocks text selection outside
  input fields; the side panel now keeps its own mouse events. Cards on the board can still be dragged as before.
- Modern web client: the Modern zimlet now loads on Zimbra 10.1.23 and later (Modern UI 5.0.0). It declared
  compatibility with Modern UI 4.x only, so the Modern UI 5.0.0 server left it out and it did not appear at all; it now
  declares 4.0.0 and newer. Tested on Zimbra Network Edition 10.1.23. The Classic web client is not affected.
- On 10.1.23, some of Zimbra's own older Modern zimlets (zimbra-zimlet-nextcloud, zm-x-zimlet-undosend,
  zimbra-zimlet-webex, zimbra-zimlet-eml-export, zimbra-zimlet-anyframe) fail to start, and because all Modern zimlets
  are loaded together, no Modern zimlet starts while they are enabled. Remove them from the class of service or account
  zimlet list until Zimbra provides updated versions.
- Only the zimlets are updated; mailboxd does not need a restart.

## 1.2.2

- The details card that appears when the pointer rests on a card or a Gantt item now stands apart from the board
  instead of looking like one more card:
  - while it is shown, the board behind it is dimmed slightly and the card it is about keeps its brightness;
  - its header is a solid bar in the accent colour with white text;
  - an arrow points at the card it belongs to.
  Classic and Modern web clients, light and dark themes.
- Only the zimlets are updated; mailboxd does not need a restart.

## 1.2.1

- Modern web client: the Modern zimlet is prepared for Zimbra NE 10.1.23, which moves the Modern web client to
  Modern UI 5.0.0 (stricter Content Security Policy, new zimlet tools):
  - when the client lacks an interface the zimlet needs, the zimlet does not load and the rest of the web client keeps working;
  - an error in one of its parts hides only that part instead of breaking the web client;
  - its styles are always added by the zimlet itself, so another zimlet's styles can no longer replace them.
- Compatibility of the Modern part with 10.1.23 is still being tested. Until it is confirmed, keep the Modern UI package
  at 10.1.22 (Zimbra's three-step patch path) or use the Classic web client. The Classic web client does not change.
- Only the zimlets change; no mailboxd restart is needed.

## 1.2.0

- **Open the board in a new window**: a new icon button at the right end of the board toolbar ("Open in new window")
  opens the board in a window of its own, sized to the screen. In that window only the board and its own toolbar are
  shown: Zimbra's logo, search, user menu and app tabs are hidden (Classic web client); in the Modern web client the
  header (logo, app navigation, search, account menu) and the Integrations tab row are hidden. The window uses the same
  sign-in (no second login) and stays like this after a reload.
- In the new window the button at the start of the toolbar switches between **Show Zimbra** (header and tabs back) and
  **Board only**. When you switch to another tab there (for example Mail), Zimbra's header comes back by itself; back on
  the board it is hidden again.
- Clicking the button again brings the window that is already open to the front (also after the main window was
  reloaded) instead of opening a second one. If the browser blocks pop-up windows, a message says so: allow pop-ups for
  the Zimbra site and try again.
- The main window does not change. The new window is recognized only by the exact parameter `jt_zbr_kanban=full` in its
  address; other values do nothing.
- No mailboxd restart needed.

## 1.1.1

- The 1.1.0 package contained only the Classic web client zimlet: the **Modern web client zimlet** was missing, so on
  an upgrade to 1.1.0 the Modern web client kept the earlier version (without moving tasks to another owner's list).
  1.1.1 contains both again; the code is the same as 1.1.0. Run the installer of 1.1.1 to bring the Modern web client
  up to date. The Open Source Edition (no Modern web client) is not affected.
- No mailboxd restart needed.

## 1.1.0

- **Move a task to a list of another owner** by dragging its card: between your own lists and lists shared with you, or
  between two people's shared lists. When the card is dropped, the board always asks first ("... will move to the list
  ... of ... and from then on belong to them"); **Cancel** or Escape leaves everything as it was. It needs the right to
  delete in the source list and to add and edit in the target list; the server checks the same rights.
- Zimbra copies the task into the other mailbox and deletes the old one, so the task gets a **new ID** (links or tools
  that use the old one stop working). Content, attachments, reminder, dates, status, priority, location and extra task
  properties move with it (checked on Zimbra OSE 10.1); the board writes back its own task data (X-JT-KANBAN-*) if the
  copy lacks it, and the column's "Status when dropped here". Tags stay behind (each mailbox has its own). **Private** or
  **confidential** tasks are not moved to another owner's list.
- Unsaved changes to that task in the side panel are asked about first (save or discard; keeping them cancels the
  move). While such a move runs, the card is greyed out and cannot be dragged again. If the board cannot find the task in the
  target list afterwards, it says that the new place is not confirmed (never "moved") and reloads; if the move fails
  but a copy was left in the target list, the error says so.
- No mailboxd restart needed.

## 1.0.3

- **Settings** opens at its top instead of scrolled down to the **Save** button (the keyboard focus is still on Save).
- Modern web client: the "Allow dragging" check box in the toolbar is vertically centred on its label.
- README and Pages: new section "Users do not see the plugin". An account with its own zimlet list
  (`zimbraZimletAvailableZimlets` set on the account itself) does not use the COS list; the section shows how to find
  these accounts and enable the board for them (installer `--account`).
- No mailboxd restart needed.

## 1.0.2

- **Edit or delete a progress entry**: each entry of the progress log in the side panel has edit and delete buttons
  (muted until you point at the entry or focus it). Editing keeps the time; Enter or **Save** writes it, Esc or **Cancel**
  leaves it. Delete asks first. Both are written at once against the current task; an entry that was changed elsewhere
  in the meantime is not overwritten (a message says so and the current version is shown). With unsaved field changes,
  the panel asks you to save or cancel them first.
- **Checklists in the notes**: lines such as `- [ ] item`, `* [x] item` or `[ ] item` are shown as check boxes. A click
  writes the change at once and changes only that line's mark; every other character of the notes stays as it was.
  Read-only lists show the boxes without letting you change them. Notes with HTML formatting show them read-only.
- **Notes editor**: **Save** and **Cancel** buttons under the text; Esc leaves it too (asks first when the text was
  changed) instead of closing the panel.
- **Side panel title bar**: a tinted background (one step darker than the panel, light and dark themes) and a hairline
  under it, so it reads as a header.
- **Hover card**: a lighter look: thin border, accent line on top, soft layered shadow, rounded corners, and the latest
  progress note in its own block. The card it belongs to gets a thin accent ring.
- No mailboxd restart needed.

## 1.0.1

- **Attachments from the side panel**: "Add attachment..." picks one or more files, or drop files on the Attachments
  section; each attachment has a remove button that asks first. The other fields and attachments of the task stay
  as they are; with unsaved field changes the panel asks you to save or cancel them first, and the fields are locked
  while an attachment is written. Files larger than the server's upload limit are refused with a message.
- **Column width** (Settings): a fixed width in pixels (200 to 600, default 284), or "Fit to screen width", where the
  open columns share the width of the window (at least 180 pixels each, then the board scrolls sideways). Applies to
  the board and the Tags view; phones keep one column at a time.
- **Gantt chart**: the "Unscheduled" group can be collapsed like the other groups (remembered).
- **Exported spreadsheets look cleaner**: header row in the accent colour, columns wide enough for their header next to
  the filter button, a wider subject column, no gridlines (thin row lines only), the list name repeated on each row in
  grey, no percent data bar (0% showed a stub). Gantt sheet: bars with a white gap between rows instead of one block,
  the today column tinted with its date in red instead of two red lines, a thin line at each week start, a wider name
  column. The font follows the language (Microsoft JhengHei, Meiryo, Calibri).
- **Hover card stands out** from the cards around it: accent frame, a soft halo, a deeper shadow and a tinted title;
  the card it belongs to is outlined while it shows.
- Screenshots: the exported sheets, and three phone screens in one picture.
- No mailboxd restart needed.

## 0.1.5

- **Export** is now a toolbar button with a popup menu, like the tag picker (arrow keys, Enter, Esc), instead of the
  browser's drop-down list, so it looks the same in every browser and theme.
- **Export of the Gantt chart** keeps the tree: nested lists and their tasks are indented in the .xlsx and .ods sheets
  as on screen (a real cell indent, not spaces). CSV has no group rows, so it is unchanged.
- **Owner badges**: names in Chinese, Japanese or Korean show one character instead of two cramped ones; Latin names
  still show two letters.
- **Larger tag text**: tags and the small labels on cards (due date, location, status) use 12 px instead of 11 px.
- **Settings**: tags in the "Tag columns" table showed their colour dot above the name; they now look the same as on
  the board.
- No mailboxd restart needed.

## 0.1.4

- **Modern web client** (first public Modern version, Network Edition): the same board, Gantt chart, Tags view, side
  panel and settings as in the Classic web client, in a **Kanban** tab under **Integrations**; the settings are shared
  with the Classic web client. On phones one column is shown at a time: column tabs or swipe to switch, touch and hold
  a card to drag it, the side panel full width (swipe right to close it). While the page is shown and in use it reloads
  every minute. The installer adds the Modern zimlet on Network Edition (Open Source Edition has no Modern web client).
- **Tags view**: a third view next to Board and Gantt with one column per Zimbra tag plus "No tags"; a task with
  several tags appears in each of them. Dragging a card from one tag to another changes its tags (to "No tags" removes
  the tag). Tag columns can be reordered, hidden and set to start collapsed in Settings. The last view used is
  remembered.
- **Expanded by default**: Settings decide for every list, the Done column and every tag column whether it starts
  expanded; the chevron on the board now only collapses or expands for the current visit.
- **Done column in Settings**: it can be hidden and moved among the lists like any other column.
- **Export** of what is shown (view, filters, search, tag filter, Gantt period and grouping) as Excel (.xlsx),
  OpenDocument (.ods) or CSV, built in the browser: a title row with the filters, a styled header, frozen panes,
  autofilter, real date cells, percent with a data bar (xlsx), and a Gantt sheet with a two-row date header, weekend
  shading, the today column marked, bars in the due colors and milestones. Text is always written as text (no
  formulas); CSV cells that look like formulas get a leading apostrophe.
- **Hover card**: pointing at a card, a Gantt bar or a task name (or giving it keyboard focus) shows the task's details
  in a small floating card.
- **Tag picker**: the tag filter and "Add tag" are a popup menu showing each tag with its color, with keyboard
  navigation and a search box when there are many tags.
- **Gantt chart**: new default period "Current" (2 weeks back to 3 months ahead) and new presets Next week, Next
  quarter and This year; a two-row date header (month and day, month and week with the ISO week number, year and
  month); resize handles that also work on short bars; "Bar labels" to hide the text beside bars; the task-name column
  can be resized by dragging its edge (double click resets); the drag hint is hidden while dragging is off.
- Tags of a shared list's owner are shown as name chips only; they are not mixed with your own tags in the tag filter or
  the Tags view.
- Zimbra cannot store list names with emoji outside the basic plane (for example 🔴); the check for this is ready for
  list names. Task subjects, locations and notes with such emoji are saved normally.

## 0.1.3

First public release, for the Zimbra Classic web client (Open Source and Network Edition; tested on OSE 10.1.21 and
NE 10.1.22). Modern web client support is planned.
- **Kanban board** over the native Zimbra Tasks: the data is the user's tasks, and changes sync both ways (the native
  Tasks view, phones and CalDAV clients see the same tasks). One column per task list, sub-lists included, system lists
  with Zimbra's localized name; columns can be reordered, hidden and collapsed. Cards with due labels in words,
  priority, percent complete, location, reminder and attachment icons, tags and the newest progress note; sorted by due
  state, priority and due date; search, quick filters (Today and overdue, This week, High priority) and a tag filter.
- **Drag and drop** between columns moves the task; each column can have a "Status when dropped here". **Allow
  dragging** turns dragging off on the board and in the Gantt chart.
- **Done column** with the tasks completed in the last 14 days (1 to 365 in Settings, collapsible).
- **Shared task lists** as columns, styled by permission (editable, read-only, shared with others, cannot be read);
  actions the permission does not allow are not shown; no dragging between lists of different owners.
- **Side panel** with an explicit **Save** (every changed field in one write, Cancel puts the fields back, unsaved
  changes are not lost by closing), conflict detection (a task changed elsewhere is reloaded, not overwritten) and
  Move to Trash with an in-page confirmation.
- **Progress log** in the task notes, one line per entry as `[YYYY-MM-DD HH:MM] text`, newest first, shown as a
  timeline.
- **Tags**: the user's Zimbra tags as colored chips on cards and in the side panel (add and remove), dots in the
  Gantt chart, and a tag filter.
- **Gantt chart**: Day, Week and Month scale; period presets (This week, This month, Next month, This quarter, Next 3
  months) or a custom range; grouped by list as a tree (sub-lists, shared lists under their owner, collapsible groups)
  or flat, by priority or none; today line, bars with percent complete and milestones, drag to change dates, undo for
  10 seconds, unscheduled tasks get a due date by dragging.
- **Progress display** on cards and bars: bar and number, bar only, colored number or none.
- Light and dark theme following Zimbra, accent color from the Zimbra skin; Zimbra's own refresh button reloads the
  board; English, 繁體中文, 日本語.
- One installer for Open Source and Network Edition with `--cos`, `--all-cos`, `--cos none` and `--account`; no
  mailboxd restart.
