# Changelog — jt-zbr-kanban

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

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
