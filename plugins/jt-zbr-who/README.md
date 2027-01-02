# jt-zbr-who v0.10.1

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Part of [jt-zimbra-plugins](../../README.md).

**Shows every user where, when and with which program their Zimbra account was used**, as a chart on a time axis, on a world map and
as a list. Zimbra writes every sign-in to its log files, but only the administrator can read them there. The page is in
**Preferences** of the Classic web client and in **Settings** of the Modern web client; the administrator gets the same for the whole server in the Administration Console.

## Features

- **Time axis**: successful and failed sign-ins of the last 24 hours, 7 days or 30 days, one row each for webmail, IMAP and POP3, SMTP,
  phone sync, CalDAV and others. A source seen for the first time is marked.
- **World map**: where the sign-ins came from. When all external sources are close together, the map zooms in by itself.
- **Sign-ins**: device or program, method, source, last time, number and result. Phones that synchronize with ActiveSync appear with
  their model when Apple's model number is known (iPhone 16, iPad Air), subscribed calendars with the program that reads them.
- **Sources**: which addresses were used most often, with name, place, successful and failed sign-ins.
- **Shared folders**: which accounts signed in to read a folder shared by the user, for example a subscribed calendar. What others
  open inside their own mailbox and what external guests read is not listed, because Zimbra does not write down who it was.
- **New source**: a notice above the chart asks whether it was you. "Not me" leads to changing the password and signing out
  all other devices. Nothing is locked automatically.
- **Administrator**: all sign-ins of the server, or of all mailbox servers together, accounts and sources with the most successful and failed sign-ins, which accounts
  were tried from an address, and the history of one account.
- **Several mailbox servers**: the page shows the sign-ins of an account on all of them, whichever one they happened on. The administrator
  sees on which server, and can choose one. When a server does not answer, the page says that something is missing.
- **Names and places of addresses**: names from DNS (PTR) or from [jt-ipam](https://github.com/jasoncheng7115/jt-ipam); places from jt-ipam or from
  MaxMind GeoLite2 with your own account. Both are optional.
- English, Traditional Chinese and Japanese; light and dark colors follow Zimbra.

## Screenshots

All names, addresses and numbers in the pictures are invented.

**Time axis and list of sign-ins**

![Time axis and list of sign-ins](docs/screenshots/time-en.png)

**World map**

![World map](docs/screenshots/map-en.png)

**External sources close together: the map zooms in by itself**

![External sources close together: the map zooms in by itself](docs/screenshots/home-en.png)

**Statistics by source**

![Statistics by source](docs/screenshots/sources-en.png)

**Shared folders: which account signed in to read them**

![Shared folders: which account signed in to read them](docs/screenshots/shared-en.png)

**Modern web client: Settings**

![Modern web client: Settings](docs/screenshots/modern-en.png)

**Modern web client: world map**

![Modern web client: world map](docs/screenshots/modern-map-en.png)

**"Not me": change the password, sign out all other devices**

![Not me: change the password, sign out all other devices](docs/screenshots/notme-en.png)

**Administration Console: the whole server**

![Administration Console: the whole server](docs/screenshots/admin-en.png)

**Administration Console: map and sources**

![Administration Console: map and sources](docs/screenshots/admin-map-en.png)

**Administration Console: settings**

![Administration Console: settings](docs/screenshots/admin-settings-en.png)

## Requirements

Zimbra 10.1, Open Source Edition or Network Edition, on the mailbox server. The page is in the **Classic** web client and, on
the Network Edition, in the **Modern** web client too. The installer adds what the server has.

## Installation

Run as root on every mailbox server:

```bash
curl -fsSLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-who-v0.10.1/jt-zbr-who-install.sh
bash jt-zbr-who-install.sh --accounts user@example.com   # try it with some accounts first
bash jt-zbr-who-install.sh                               # every class of service
bash jt-zbr-who-install.sh --all-users                   # after a trial: now for everybody
bash jt-zbr-who-install.sh --uninstall                   # remove; add --purge to delete the records too
```

mailboxd has to be restarted once; the installer asks before it does so (`--no-restart` leaves it to you). At the first start the
sign-ins that are still in Zimbra's log files are imported. An upgrade keeps the settings, the records and who has the page.
Users see the page after reloading the web client: **Preferences > Sign-in history**.

Settings: Administration Console, **Home > Configure > jt-zbr-who**.

- Records are kept for 90 days and users see 30 of them; both can be changed.
- Set `zimbraMailTrustedIP` to the addresses of Zimbra's own proxy and mail servers. Without it Zimbra writes the proxy's address
  instead of the client's for some sign-ins, and the page can only show that one.
- With several mailbox servers, install the same version on each and set the same number of days; settings apply to one server. The
  servers ask each other through Zimbra's administration port (7071), which has to be reachable between them, as Zimbra itself needs it.
- A reverse proxy in front of Zimbra has to pass the client's address on in `X-Forwarded-For`. The address told by a proxy inside
  the own network is taken as the source.

## Data and privacy

- Users see only the sign-ins of their own account, and none from before the account was created. The administrator's page needs a global administrator.
- With several mailbox servers, the records stay on the server where the sign-in happened. Another server gets them only for the page it is
  showing, with the session of Zimbra's own system account; sessions of users and of administrators are refused there.
- Kept are: account, time, method, address, program, result and number. Passwords are not in Zimbra's log files and are not stored.
- The records are in `/opt/zimbra/data/jt-zbr-who`, readable by the `zimbra` user only, and are deleted after the time set.
- Without jt-ipam and MaxMind, only DNS queries leave the server, and they can be turned off. With MaxMind the database is downloaded and
  looked up on the server; addresses are not sent to MaxMind. With jt-ipam, addresses are looked up on your jt-ipam server.
- The jt-ipam token and the MaxMind key are stored in a file only the `zimbra` user can read, and are not shown again.

## Limits

- With several mailbox servers, each needs this plugin, version 0.10 or later. A server without it, or one that does not answer, is reported as
  missing. Records of a server that was removed from Zimbra are no longer shown. The clocks have to be synchronized.
- On servers that only send mail (MTA without a mailbox server) the plugin cannot be installed. Their sign-ins come from the mailbox server that
  checks the password; attempts to send with an account that does not exist are then not listed.
- After an upgrade from an earlier version with several servers, refused sign-ins for sending from before the upgrade can count twice in the
  administrator's overview, until they are deleted.
- The program is what the client says about itself, and some do not say it. A place is estimated from the address and can be wrong.
- The records are as good as Zimbra's log files. A device inside the own network is believed when it names another address as the source.
  Leave `zimbra_additional_logging` off, as Zimbra does by default: with it, text sent by clients gets into the log files unchecked.
- Sign-ins through single sign-on with a pre-authentication key are not shown yet.
- There is no e-mail notification about new sources yet.

## Build from source

`bash release.sh` (JDK 17, Python 3; the Zimbra libraries go into `extension/lib-compile/`, see `extension/build.sh`).
The outlines of the map are from [Natural Earth](https://www.naturalearthdata.com/) (public domain).

## License

AGPL-3.0, see [LICENSE](../../LICENSE). An independent project, not affiliated with Synacor. Zimbra is a trademark of Synacor, Inc.
