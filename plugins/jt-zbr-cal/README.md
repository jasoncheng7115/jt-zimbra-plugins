# jt-zbr-cal v1.0.2

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Part of [jt-zimbra-plugins](../../README.md).

**Appointments and tasks of Zimbra together in a tab of their own ("Planner")**, made for days with many short
appointments. Zimbra's calendar draws an appointment as high as it is long, so the text of a five-minute appointment does
not fit. Here each appointment is one row that is as high as its text. The appointments and tasks are the ones already in
Zimbra; nothing is copied to another system. Zimlets only, no server extension: installing does not restart mailboxd.

## Features

- **Day view**: all appointments in order of time with full subject, place, length, free time between them, a line for the
  current time and the time until the next appointment. Appointments that overlap are framed together, with the time of the
  overlap. Above: number of appointments, booked time, overlaps, longest gap within the working hours set in Zimbra, and the day as a bar to scale: point at
  a time and the appointment or gap at that time is marked below.
- **List view**: the coming days one below the other, 14 at a time (up to 98), with due and overdue tasks.
- **Tasks** next to the appointments: overdue, today, next 7 days, later, no due date. Tick a task as completed (with
  Undo) or change its due date in place. Notes, attachments and reminders of the task stay as they are.
- **Small calendar** with one or two months; days with appointments are marked.
- **Calendars and task lists** can be shown or hidden here, also shared ones; Zimbra's own calendar keeps its selection.
  A calendar that cannot be read is named in a warning, because a missing calendar would look like free time.
- **Details** on the right: time, place, attendees and their answers, attachments, notes (line by line, web
  addresses as links). Changing and creating
  appointments is done in Zimbra's own editor.
- **Filter** by subject, place and tag. Keyboard: arrow keys, Enter, Esc.
- English, Traditional Chinese and Japanese; light and dark, following Zimbra.

## Screenshots

**Day view with the details of an appointment**

![Day view with the details of an appointment](docs/screenshots/detail-en.png)

**Pointing at a time on the bar marks the appointment below**

![Pointing at a time on the bar marks the appointment below](docs/screenshots/bar-en.png)

**List view: the coming days with due tasks**

![List view: the coming days with due tasks](docs/screenshots/list-en.png)

**List view with the details of an appointment**

![List view with the details of an appointment](docs/screenshots/list-detail-en.png)

**List view filtered by a word: only the matching days remain**

![List view filtered by a word: only the matching days remain](docs/screenshots/list-filter-en.png)

**Dark colors**

![Dark colors](docs/screenshots/dark-en.png)

**Below Calendar in the Modern web client**

![Below Calendar in the Modern web client](docs/screenshots/modern-day-en.png)

**List view in the Modern web client**

![List view in the Modern web client](docs/screenshots/modern-list-en.png)

## Classic and Modern

Both web clients show the same page and share the user's settings.

| | Classic | Modern |
|---|---|---|
| Where | tab "Planner" | below Calendar, next to Zimbra's own tab |
| New appointment | starts on the day shown | Zimbra's page for a new appointment, without the day |
| Open a task | Zimbra's task editor | Zimbra's task page (it has no address for a single task) |
| Changes made elsewhere | shown within about 30 seconds | reloaded every minute while the page is in use |

## Requirements

Zimbra 10.1. The Modern web client exists only in Network Edition; on the Open Source Edition the installer installs the
Classic part only.

## Install

Run as root on every mailbox server:

```bash
curl -fsSLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-cal-v1.0.2/jt-zbr-cal-install.sh
bash jt-zbr-cal-install.sh --account user@example.com   # try it with one account
bash jt-zbr-cal-install.sh --cos default                # a class of service
bash jt-zbr-cal-install.sh --uninstall                  # remove
```

A first install without `--cos`, `--all-cos` or `--account` enables the zimlet for nobody. To upgrade, run the new
installer; the selection is kept. Users see the tab after reloading the web client.

## Data and privacy

- The zimlet reads and changes data only through the signed-in user's own Zimbra session, with that user's permissions.
- Stored are only the display settings (view, months, hidden calendars and lists), as a zimlet property of the account.
- No connection to any other server. Texts from other people are shown as text, never as HTML.
- Private appointments of others are shown without subject, as Zimbra delivers them.

## Limits

- Week and month view, moving appointments by dragging, and printing are not included yet.
- Repeating tasks are changed in Zimbra's own editor.
- Times are shown in the browser's time zone, as in Zimbra's own calendar.

## Build from source

`bash release.sh` (Python 3, Node.js for the unit tests); needs the folder `jt-zbr-kanban` next to this one, whose task
code is shared.

## License

AGPL-3.0, see [LICENSE](../../LICENSE). This is an independent project, not affiliated with Synacor. Zimbra is a trademark
of Synacor, Inc.
