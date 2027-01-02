# Changelog - jt-zbr-2fa

**English** | [繁體中文](CHANGELOG_zh-TW.md) | [日本語](CHANGELOG_ja.md)

## 0.9.4

- Domains whose passwords an external directory checks (Active Directory, LDAP), now tested with a real one:
  - When the directory does not answer, the login page says so. Before, it said that the password was wrong.
  - An application code entered on the login page in place of the password is refused without asking the directory, which could lock the account after a few attempts.
- Stricter check of the account status at every sign-in.

## 0.9.3

- Chinese texts: one name for two-factor authentication everywhere. Nothing else changed.

## 0.9.2

- Classic web client: less empty space around the page in Preferences.

## 0.9.1

- Application codes now also work for subscribed calendars, feeds, export and import (addresses under `/home` and `/user`). Such programs, for example a calendar subscribed on an iPad, were refused before. The program gets no session of the web client.
- The application code and the key for typing in are shown and copied without spaces, exactly as they are entered. Codes entered with spaces still work.
- The settings page in the Administration Console and the check report it when the server does not support codes for these addresses.

## 0.9.0

- The pages show the full name of the mail server (`zimbraPublicServiceHostname`, otherwise the server's own name) instead of the domain, unless a name of the organisation is set. The entry in the authenticator app has the name of the mail server too; entries made earlier keep their old name.

## 0.2.0

- Pages of its own for login, code, setup, new password and the settings in Preferences > Two-factor login. They no longer depend on the two-factor pages inside Zimbra.
- The login page is switched on in the Administration Console (Home > Configure > jt-zbr-2fa). An upgrade from 0.1.0 does not switch it on.
- New: change to another phone without setting up everything again; the list of trusted devices names browser and system, and each can be removed.
- The login also works on phones and other small screens.

## 0.1.0

- First version: two-factor login for Zimbra Open Source Edition 10.1.
