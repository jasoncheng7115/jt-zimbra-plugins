# Changelog — jt-zbr-cal

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 1.1.0

- New **week view**: one row per day with the number of appointments, booked time, tasks due, overlaps and longest gap, the day
  as a bar to scale and the longest appointments by name. The chosen day is listed completely on the right; overdue tasks stand
  above the week and are not counted as today's.
- New **month view**: quiet days show their appointments and tasks with "N more", full days show the number of appointments, when
  they are busy and how many overlap. A click on a date lists the whole day on the right, a double click opens the day view.
- Both views start the week on the day chosen in Zimbra's preferences and can be used with the keyboard. The chosen view is remembered.
- When appointments cannot be loaded, the page says so and offers to try again; days that are still loading are no longer shown as free.
- Going ahead and back again before the server had answered could leave the day without its appointments, so that it looked
  free. This is fixed.
- In a narrow window the buttons "New appointment" and "Today" show only their icons, so that the date stays readable.
- Zimlets only: mailboxd is not restarted.

## 1.0.2

- Classic web client: when the window is too narrow for all tabs, the ones without room now go into a menu **More** at the end
  of the row. Until now they were cut off and could not be reached. The open tab always stays visible.
- Zimlets only: mailboxd is not restarted.

## 1.0.1

- The frame around overlapping appointments is closed at its lower corners too when the last row has a background colour.

## 1.0.0

- The tasks stay on the right when you click an appointment: its details open above them, and each part scrolls on its own.
- Esc or a click beside the appointments closes the details.
- The line under the pointer on the time bar no longer disappears when the page is drawn again every minute.
- When a task's due date is being edited, the details above it are kept up to date.

## 0.1.0

- First version: day view and list view of appointments with tasks, small calendar with one or two months, details,
  filter; Classic and Modern web client; English, Traditional Chinese, Japanese.
