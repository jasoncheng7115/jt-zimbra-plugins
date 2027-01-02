# Changelog — jt-zbr-who

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 0.10.1

- Improved: names of places in Traditional Chinese and Japanese now cover all districts and townships, in the different spellings of the databases. Until now
  only the larger cities were translated. Names that cannot be told for certain stay in Latin letters.
- Improved: a source without an IP address now says why there is none.
- Improved: in the chart of the administration console, the names of the two rows have the same form and stand at the height of the scale.
- Fixed: the frame around an active field or button at the edge of a table could be cut off.

## 0.10.0

- New: several mailbox servers. The page shows the sign-ins of an account on all servers; until now it showed only those on the server
  of the page. The administrator sees on which server and can choose one. A server that does not answer, or has no plugin or an older
  one, is reported as missing. Needs version 0.10 on every mailbox server.
- New: refused sign-ins for sending on a mail server without a mailbox server are recorded.
- New: the settings page lists the other servers with version, state, days kept and differences of the clock.
- Fixed: on the server that collects the logs of all Zimbra servers, refused sign-ins for sending on other servers were recorded as well.
- With one server nothing changes.

## 0.9.2

- Fixed: in the Modern web client, the three tabs (Sign-ins, Sources, Shared folders) stood below each other; they are now side by side.

## 0.9.1

- Changed: texts about the map.

## 0.9.0

- New: the tab "Shared folders" shows which accounts signed in to read a folder shared by the account, for example a subscribed
  calendar, with folder, program, last time and number. Only accesses that were really allowed are listed. The address of the other
  person is not shown. Records begin with this version.

## 0.2.0

- New: the page is also in the Modern web client (Network Edition), under Settings, with the same chart, map, lists and notice about new
  sources, in light and dark and on the phone. Sources confirmed with "It was me" count in both web clients.
- Installer: the Modern page is switched on for the same accounts as the Classic one.

## 0.1.1

- First version: sign-ins of every account on a time axis, on a world map and as a list, statistics by source, notice about new
  sources, page for the administrator; names from DNS or jt-ipam, places from jt-ipam or MaxMind; Classic web client; English,
  Traditional Chinese, Japanese.
