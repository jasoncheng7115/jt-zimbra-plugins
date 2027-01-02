# jt-zbr-2fa v0.9.4

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Part of [jt-zimbra-plugins](../../README.md).

**Two-factor login for Zimbra Open Source Edition.** After the password, the web client asks for a code from an
authenticator app on the phone. Mail programs and phones, which cannot ask for a code, use an application code (a
password of their own) instead: IMAP, POP3, SMTP, CalDAV, CardDAV, and ActiveSync through Z-Push. No file of Zimbra is
changed: the plugin is one extension and two zimlets that use the hooks Zimbra has for this.

Not offered for Zimbra Network Edition: it has two-factor login built in, and the two would conflict. The installer refuses to
run there.

## Features

- **Pages of its own**: login, code, setup with a QR code, one-time codes, and the settings in Preferences > Two-factor
  login come from the plugin, not from Zimbra. They follow the light or dark setting of the device and work on phones.
- **Login step by step**: password, then code. When setup is required or the password has to be changed first, the login
  leads through it. The pages show the mail server, or the name of the
  organisation if one is set, and the logo of the mail domain.
- **Change phone**: move to another phone and keep the application codes, one-time codes and trusted devices.
- **Any authenticator app** that supports TOTP with six digits every 30 seconds.
- **Application codes** for mail programs and phones, one for each. The normal password does not work there any more
  for accounts with two-factor login. An application code does not open the web client.
- **One-time codes** (10) for the day the phone is not at hand.
- **Trusted devices**: a browser can be remembered, for 30 days by default. The password is still needed.
- **Off, allowed or required** for a class of service or a single account. When it is required, users set it up at their
  next login.
- **Administration Console** page (Home > Configure > jt-zbr-2fa, global administrators only): state of the server,
  the switches, who has set it up, and the reset for a lost phone. The login of the Administration Console itself asks
  for a code too.
- **Guess limit**: five wrong codes in a row pause the account's code check for 5 minutes, then longer, up to an hour.
  Each code works once.
- **A code is asked again** before two-factor login is turned off, an application code is made or new one-time codes are
  made, unless one was given in the same session within the last 10 minutes.
- **A check from outside**: every 10 minutes the server is asked whether the plugin is active. If not, the system log and
  a mail tell the administrator.
- English, Traditional Chinese and Japanese.

## What works with what

| Access | After two-factor login is set up |
|---|---|
| Web client (Classic) | password and code |
| Administration Console | password and code |
| IMAP, POP3, SMTP | application code |
| CalDAV, CardDAV | application code |
| Subscribed calendars, feeds, export and import (`/home/...`) | application code as the password |
| ActiveSync through Z-Push | application code, after one setting in Z-Push (see below) |

## Screenshots

**The login page, with the name of the organisation**

![The login page, with the name of the organisation](docs/screenshots/login-en.png)

**Set-up in Preferences > Two-factor login: scan the QR code with the authenticator app**

![Set-up in Preferences > Two-factor login: scan the QR code with the authenticator app](docs/screenshots/setup-qr-en.png)

**Login: the page for the code**

![Login: the page for the code](docs/screenshots/login-code-en.png)

**Preferences > Two-factor login: one-time codes, trusted devices and application codes**

![Preferences > Two-factor login: one-time codes, trusted devices and application codes](docs/screenshots/preferences-en.png)

**An application code for a mail program, shown once**

![An application code for a mail program, shown once](docs/screenshots/app-code-en.png)

**Before an important change the code is asked again**

![Before an important change the code is asked again](docs/screenshots/confirm-en.png)

**Administration Console: state of the server, the switches and who has set it up**

![Administration Console: state of the server, the switches and who has set it up](docs/screenshots/admin-en.png)

## Requirements

- Zimbra Open Source Edition 10.1. Tested with 10.1.21 on Ubuntu 22.04.
- Root access to the mailbox server; one restart of mailboxd (webmail, IMAP and ActiveSync stop for one to two minutes).
- Correct time on the server and on the phones (NTP).

## Installation

On the mailbox server, as **root**:

```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-2fa-v0.9.4/jt-zbr-2fa-install.sh
bash jt-zbr-2fa-install.sh
```

The installation alone changes nothing for users. Then open the Administration Console > Home > Configure > jt-zbr-2fa
and choose "Allowed" or "Required" for a class of service or an account. Start with one test account.

**Keep a copy of `/opt/zimbra/conf/jt-zbr-2fa/key` in a safe place.** It protects the secrets of the authenticator apps.
Without it, everybody has to set up the app again (one-time codes still work).

Options: `--yes` (restart without asking), `--no-restart`, `--mailto <address>` (who gets the alert), `--package <file>`,
`--zpush`, `--key-file <file>`, `--uninstall`, `--purge`, `--help`.

### Login page

Administration Console > Home > Configure > jt-zbr-2fa > "Use the login page of jt-zbr-2fa". It applies to all domains
that have no login page of their own (`zimbraWebClientLoginURL`); domains with jt-zbr-sso keep theirs. Two-factor login
also works without it, on Zimbra's own login page.

The name at the left is the field `o` of the domain, or the full name of the mail server (`zimbraPublicServiceHostname`) when it was never changed. The logo is the
picture set in `zimbraSkinLogoLoginBanner`:

```
zmprov md example.com o "Example Company"
zmprov md example.com zimbraSkinLogoLoginBanner https://www.example.com/logo.png
```

Zimbra's own login page stays available at `https://mail.example.com/?ignoreLoginURL=1`, for example when the pages of
the plugin cannot be shown. Codes are needed there too.

### Several mailbox servers

Install on the first server. Copy its key file by a safe way to the next one, and install there with `--key-file <file>`.
Compare the key shown on the Administration Console page of each server: it must be the same.

### ActiveSync through Z-Push

1. On the mailbox server: `bash jt-zbr-2fa-install.sh --zpush`. It prints a line for Z-Push.
2. Put that line into the settings of Z-Push's Zimbra backend (`backend/zimbra/config.php`). It contains a secret name;
   treat it like a password.
3. Users with two-factor login enter an application code instead of their password on the phone.

Accounts without two-factor login go on with their normal password. Do not run Z-Push with log level DEBUG for longer
than needed: its log then contains the secret name.

## For users

1. Preferences > Two-factor login > Set up. Scan the QR code with the authenticator app and enter the code it shows.
2. Write down or print the one-time codes.
3. For each mail program or phone: "New application code", and enter the result there instead of the password.

Turning it on ends all other sessions of the account.

Changing to another phone: Preferences > Two-factor login > Change phone. Everything else stays as it is.

## A user has lost the phone

One of the one-time codes opens the web client. If there is none, reset the account in the Administration Console (check
first that the request really comes from the user). Reset also ends all sessions, application codes and trusted devices.

If the only administrator has lost the phone, on the server:

```
su - zimbra -c "zmsoap -z ClearTwoFactorAuthDataRequest/account=admin@example.com @by=name"
```

## When the plugin is not active

If an extension does not load, Zimbra goes on without it and accepts passwords alone. That is why the check
(`jt-zbr-2fa-check`, a systemd timer) asks from outside and sends a mail. `jt-zbr-2fa-check --print` shows the state.
After an upgrade of Zimbra, run it once.

With the login page of the plugin switched on, users then see an error instead of a login page. Zimbra's own page is
still at `/?ignoreLoginURL=1`. To use it for everybody until the plugin works again:

```
su - zimbra -c "zmprov mcf zimbraWebClientLoginURL ''"
```

## Uninstall

```
bash jt-zbr-2fa-install.sh --uninstall
```

Afterwards everybody logs in with the password alone, also those who set it up. The key file and the settings of the users
stay, and work again after a new installation. `--purge` deletes the key file too: before the users can
set it up again after a new installation, reset every account that had it and restart mailboxd.

## Limits

- Only authenticator apps; no codes by mail or SMS, no security keys (FIDO2).
- Not tested yet: a real phone through Z-Push (the request was tested exactly as Z-Push sends it).
  Passwords checked by an Active Directory were tested with a domain controller of Samba, not with Windows Server.
- Until an account is set up, also after a reset, the password alone is enough to set it up. So when a password may have
  leaked, change it before the setup, and give a new one together with a reset.
- Sessions in the JWT form, which only special programs ask for, are not ended completely by the setup or a reset. They
  run out by themselves (`zimbraAuthTokenLifetime`, two days by default). The same goes for all sessions when Zimbra keeps
  them outside LDAP (`zimbraEphemeralBackendURL`).
- Somebody who knows the password can pause the check of codes by entering wrong ones. Trusted devices and mail programs
  go on working.
- The guess limit counts for each mailbox server separately and starts again after a restart. The last used code is kept.
  Two servers that get the same code within the same moment can both accept it.
- With several mailbox servers, a change made on one server can take up to 15 minutes to reach the others (Zimbra's
  account cache). The same goes for a class of service changed outside this product's page, also on one server;
  `zmprov fc -a account` makes it count at once.
- A mail program that keeps trying the old password can lock the account, if a lockout policy is on in Zimbra. Change
  the mail programs at the same time as the setup.
- Accounts with their own list of zimlets do not get the page in Preferences by themselves. The installer names the
  number and shows the command.
- Domains with `zimbraAuthMech` "custom:..." (other than jt-zbr-sso) or "kerberos5" are not protected reliably: mail programs, and some ways into
  the web mailbox, need the password only. The settings page and the check warn about it.
- The separate IMAP service (`imapd`, `zimbraRemoteImapServerEnabled`) loads no extensions: IMAP needs the password only
  there. Use the IMAP server inside mailboxd, which is the default. The settings page and the check warn about it.
- For accounts with two-factor login these are refused, because they have no place for a code: logins that ask for a JWT,
  and the login with a code sent to a recovery address. A forgotten password is set by the administrator.
- Single sign-on (preauth key, SPNEGO, client certificates) counts as a finished login: the system behind it is trusted.
- The name for Z-Push is kept out of the log files, but not while the extension is not loaded, on a server without the same
  name, or with debug logging of SOAP. Make a new one with the installer after such a case.
- When a password is changed, or an account is disabled or locked, in an external directory (Active Directory), Zimbra does
  not know it. The old password is refused at once, but application codes go on working, sessions that are open stay open,
  and trusted devices stay trusted (they still need the new password). When somebody must not get in any more, lock the
  account in Zimbra too; when the password was stolen, reset the account.
- While the external directory does not answer, nobody can log in with its password; the login page says so. Application
  codes go on working. When the directory disappears without closing its connections, a login that searches first
  (`zimbraAuthLdapSearchFilter`) can wait for Zimbra's `ldap_read_timeout` (300 seconds) before that message comes.
- Connections of mail programs that are already open are not cut when two-factor login is turned on. A login with the
  password alone that runs in the very same moment can stay open, too.
- Open Source Edition has no Modern web client, so there is no zimlet for it.

## Security

- The secret of the authenticator app is stored encrypted (AES-GCM) with a key that is only on the mailbox servers, not in
  LDAP. Application codes and trusted devices are stored as salted hashes.
- Reset and the settings page are for global administrators. An administrator who views a mailbox cannot turn two-factor
  login off there or make application codes.
- Logins, wrong codes, resets and changes are in Zimbra's `audit.log`.
- Please report a security problem privately: see [SECURITY.md](../../SECURITY.md).

### Checked for this release

- Every way to connect, with and without two-factor login (91 checks): web, IMAP, POP3, SMTP, CalDAV, CardDAV,
  ActiveSync request, Administration Console.
- Attempts to get in with the password alone (32 and 98 checks): other login requests, half-finished logins, sessions
  from before the setup, forged ports and tokens, setup by somebody else.
- Passwords checked by an external directory (Active Directory of Samba, LDAPS; `zimbraAuthMech` "ad" and "ldap", each with
  and without `zimbraAuthFallbackToLocal`), 1735 checks: every way to connect, required accounts, password changed, account
  disabled or locked there, the directory not reachable and back again, accounts created at their first login. Logins with
  application codes do not ask the directory, so they cannot lock an account there.
- All functions (51 checks); the pages of the plugin (56), Zimbra's own login page and the Administration Console in a
  real browser, each in three languages; attacks on the pages (61); missing key, removal and new installation; together
  with jt-zbr-sso (37).
- Independent security reviews, repeated until no finding was left that had to be fixed; scans with Semgrep, SpotBugs
  with FindSecBugs and ShellCheck, and GitHub CodeQL on every change.
- The installer checks the SHA-256 of the package. Installed and verified on a production mail server before it is
  published.

## Changes

See [CHANGELOG.md](CHANGELOG.md).

## License

[AGPL-3.0](../../LICENSE)
