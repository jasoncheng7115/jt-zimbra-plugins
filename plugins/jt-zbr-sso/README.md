# jt-zbr-sso v0.1.0

**English** | [繁體中文](README_zh-TW.md) | [日本語](README_ja.md)

Part of [jt-zimbra-plugins](../../README.md).

**Single sign-on for Zimbra Open Source Edition.** Users log in at the company's identity provider (OpenID Connect or
SAML 2.0, for example Keycloak or Microsoft Entra ID) and the web client opens. Password rules, two-factor login and closed accounts
are managed in that one place. Mail programs and phones, which cannot use a login page, use an application code instead:
IMAP, POP3, SMTP, CalDAV, CardDAV, and ActiveSync through Z-Push. No file of Zimbra is changed: the plugin is one
extension and two zimlets that use the hooks Zimbra has for this.

## Features

- **Settings per mail domain**; each domain can have its own identity provider.
- **OpenID Connect or SAML 2.0.** For SAML the metadata of the provider can be pasted in, and ours can be downloaded.
- **Three ways to log in**: off, next to passwords (for a trial, nothing changes for the others), provider only.
- **Test first**: a domain can be switched on only after a test login. When the connection to the provider is changed
  later, the new values wait until a test login with them has worked; until then the old ones stay in use.
- **Links between accounts and people**: at the first login the mailbox is found by the mail address the provider has
  verified; after that only the person's lasting id counts. A new name, or an address that is given to somebody else,
  does not open another person's mailbox. An administrator can also link every account.
- **Application codes** for mail programs and phones, one for each. To make one, the person logs in at the provider again.
  A code does not open the web client. Codes stop after 30 days (can be changed) without a login at the provider, so the
  codes of people who have left do not go on working.
- **Logout** ends the session at the provider too (OpenID Connect). The other way round, a provider with back-channel
  logout ends the web session here, for example when a person logs out there or an administrator there ends the
  sessions.
- **Accounts that keep their Zimbra password**: the Administration Console keeps its own login, and single accounts can be
  named for emergencies, so there is a way in when the provider is down.
- **Administration Console** page (Home > Configure > jt-zbr-sso, global administrators only): settings, test login, links,
  blocking, and problems.
- **Checked from outside**: every 10 minutes a check looks at the plugin, the provider, its certificate and the clock,
  writes problems to the system log and sends the administrator a mail.
- **One command to go back**: `jt-zbr-sso-undo --all` restores the login every domain had before, also when the
  Administration Console cannot be used.
- English, Traditional Chinese (Taiwan), Japanese.

## Ways to connect

| Connection | With "provider only" |
|---|---|
| Web client (Classic) | login at the identity provider |
| IMAP, POP3, SMTP | application code |
| CalDAV, CardDAV | application code |
| ActiveSync through Z-Push | application code; Z-Push needs one setting (see below) |
| Administration Console | Zimbra password, as before |

## Screenshots

**Administration Console: settings of the identity provider**

![Administration Console: settings of the identity provider](docs/screenshots/admin-form-en.png)

**An application code for a mail program, shown once**

![An application code for a mail program, shown once](docs/screenshots/codes-new-en.png)

## Requirements

- Zimbra Open Source Edition 10.1. Tested with 10.1.21 on Ubuntu 22.04.
- An identity provider with OpenID Connect, which the mailbox server can reach over HTTPS, or with SAML 2.0.
- The web client runs over HTTPS, and its host name is a virtual host name of the domain (`zimbraVirtualHostname`).
- Root on the mailbox server, and one restart of mailboxd (web client, IMAP and ActiveSync stop for one or two minutes).
- Correct clocks on both servers (NTP).

## Installation

On the mailbox server, as **root**:

```
curl -fLO https://github.com/jasoncheng7115/jt-zimbra-plugins/releases/download/jt-zbr-sso-v0.1.0/jt-zbr-sso-install.sh
bash jt-zbr-sso-install.sh
```

The installation alone changes nothing for the users. Options: `--yes` (restart without asking), `--no-restart`,
`--mailto <address>` (who gets the alarm), `--package <file>`, `--zpush`, `--uninstall`, `--purge`, `--help`.

## Setup

1. Register a web application at the identity provider: confidential client, authorization code flow with PKCE (S256).
   - **Keycloak**: switch on Client authentication and leave only Standard flow.
   - **Microsoft Entra ID**: platform "Web", and a client secret.
2. Open the Administration Console > Home > Configure > jt-zbr-sso, choose the domain, enter the address of the provider
   (issuer), the client id and the secret, and save.
3. Enter the redirect address and the address after logout, as shown there, at the provider. Enter them exactly, without
   wildcards: every mail domain has its own redirect address, so that an answer cannot end up at the wrong domain. The third address, for logout
   by the provider, is optional: in Keycloak it is "Backchannel logout URL". Keycloak must be able to reach it and trust
   the certificate of the web client. Microsoft Entra ID does not have this kind of logout.
4. Press "Test login" and check that the right Zimbra account is shown.
5. Begin with "Next to passwords". People who try it open
   `https://mail-host/service/extension/jt-zbr-sso/login?d=domain`.
6. When everybody is ready, choose "Provider only". "Old passwords in mail programs until" gives a transition period, in
   which users change their mail programs one after the other.

With Entra ID choose "oid" as the lasting id. Its mail addresses usually carry no mark that they are verified, so for the
first login choose "An administrator links every account", or "Link by the user name" when people cannot change their login
name themselves.

### SAML 2.0

Use OpenID Connect when the provider offers both: logout and the setup are simpler there.

1. Choose SAML 2.0 as the protocol, paste the metadata of the provider and save. The page then shows our name (entity ID)
   and the address for the answer. The first one is also the address of our metadata.
2. Register them at the provider. It has to sign its answers (RSA or ECDSA with SHA-256 or better), use exclusive
   canonicalization, and must not encrypt assertions.
   Set it to accept only requests with our signature; the certificate is in our metadata. Then choose "yes" at "Provider
   refuses unsigned requests". Without this nobody can make application codes, because SAML answers do not show reliably
   whether the password was asked for again.
   - **Keycloak**: client type SAML, name ID format "persistent" with "Force name ID format", "Sign assertions" and
     "Client signature required" on (import our certificate or our metadata), "Encrypt assertions" off, canonicalization
     method "EXCLUSIVE", and a mapper that sends the mail address as an attribute.
3. The lasting id is a persistent name ID, or an attribute that stays with a person. Mail addresses and user names are no
   good for this. SAML has no mark for verified addresses: link by the attribute with the mail address only when people
   cannot change it themselves at the provider.
4. The host name of the web client must be a virtual host name of this mail domain. The host of the provider is added to
   `zimbraCsrfAllowedRefererHosts` of the mail domain, because the answer comes as a form from there. When several mail
   domains share one host name, add the host of the provider to the global list
   (`zmprov mcf +zimbraCsrfAllowedRefererHosts <host>`) and restart mailboxd. The entry of the domain is taken out again when the settings
   are deleted or another provider is in use.

### Several mailbox servers

Install it on each. Make the settings on one of them, then copy the directory `/opt/zimbra/conf/jt-zbr-sso` to the others
by a safe way (owner zimbra, mode 700), and restart mailboxd there.

### ActiveSync through Z-Push

1. On the mailbox server run `bash jt-zbr-sso-install.sh --zpush`. It prints one line for Z-Push.
2. Put this line into the settings of Z-Push's Zimbra backend (`backend/zimbra/config.php`). It contains a secret name:
   treat it like a password.
3. Users enter an application code on the phone.

Accounts of other domains go on with their password. When jt-zbr-2fa is installed too, give Z-Push the name of
jt-zbr-sso: accounts with two-factor login are passed on to jt-zbr-2fa.

## For users

1. Open the web client. It leads to the company's login page.
2. For each mail program or phone: your name at the top right > Application codes > enter a name > New code. Log in again
   in the small window, then enter the code in the program where the password was.

## When nobody can log in

Accounts that keep their Zimbra password log in at `https://mail-host/?ignoreLoginURL=1`. To give everybody the old
password login back, run on the mailbox server:

```
jt-zbr-sso-undo --all
```

When the extension cannot be loaded, Zimbra refuses every password of these domains; nobody gets in without a check. The
check (`jt-zbr-sso-check`, a systemd timer) sends a mail; `jt-zbr-sso-check --print` shows the state. Run it once after an
upgrade of Zimbra.

## Removal

```
bash jt-zbr-sso-install.sh --uninstall
```

It first restores the login every domain had before. The settings stay; `--purge` deletes them too.

## Limits

- Tested with Keycloak 26. Microsoft Entra ID is supported according to its documentation, but has not been tested yet.
- SAML: the login has to begin at Zimbra, not on the start page of the provider. No encrypted assertions, no single logout:
  the logout ends the session here, and the one at the provider goes on. Tested with Keycloak 26.
- When a person is disabled at the provider, an open web client goes on until its session ends, unless the provider sends
  a logout message. Block the account in the Administration Console to end it at once; that also stops its application codes.
  When Zimbra keeps sessions outside LDAP (`zimbraEphemeralBackendURL`), they do not end completely before they run out.
- With several mailbox servers the provider's logout message reaches one of them. If the login was on another one, all web
  sessions of the person end.
- Not offered for Zimbra Network Edition: it comes with SAML single sign-on, and the two could conflict (not tested). The
  installer refuses to run there.
- Not tested: several mailbox servers, and a real phone through Z-Push (tested with the same requests Z-Push sends).
- "Provider only" is about passwords. Other ways that Zimbra itself offers without a password go on working if they are set
  up: a pre-authentication key of the domain (`zimbraPreAuthKey`), SPNEGO and client certificates.
- When the provider, the kind of lasting id or the name of the mail domain is changed, the links to the old ids no longer fit: press "Release all
  links" on the page. The next login links each account again.
- A mail program that keeps trying the old password can lock the account, if a lockout policy is on in Zimbra, and then
  the web client is locked too. Set a transition period, or change the mail programs on the day of the switch.
- The domain's `zimbraAuthMech` before must be zimbra, ldap or ad.
- Application codes exist only with "Provider only".
- The open source edition has no web client for phones. On a phone or a small screen Zimbra closes the web client right
  after the login; a page then explains this and offers the version for computers.
- Accounts with their own zimlet list do not get the zimlet for application codes by themselves. The installer shows how
  many there are and the command.
- A separate IMAP service (`imapd`) does not load extensions, so these domains cannot log in there. Use the IMAP inside
  mailboxd, which is the default.

## Security

- The login uses the authorization code flow with PKCE, state and nonce. Each login works once, for 10 minutes, and only in
  the browser that started it.
- The ID token is checked: signature (asymmetric algorithms only), issuer, audience, time and nonce. The client secret and
  the tokens are not given to scripts in the browser and are not written to the log.
- SAML answers are checked in the same way: signature with the certificates of the settings only, exactly one assertion,
  issuer, audience, recipient, time, and the request it belongs to. Document types and external entities are refused.
- Administrator accounts cannot log in through the provider and cannot be linked.
- The settings with the client secret are on the mailbox server in `/opt/zimbra/conf/jt-zbr-sso` (mode 600), not in LDAP.
  Of application codes only a salted hash is stored.
- Logins, the reason of refusals, links, blocking and changes of settings are written to Zimbra's logs.
- Please report security problems privately, see [SECURITY.md](../../SECURITY.md).

### Checked for this release

- OpenID Connect with Keycloak: login, logout, linking, blocking, application codes over IMAP, POP3, SMTP and CalDAV (123 checks);
  a provider that lies, is slow or down, codes meant for another mail domain, forged logout messages (90 checks).
- SAML with Keycloak (70 checks), and 77 forged or damaged SAML answers, such as moved signatures and weak algorithms.
- The Administration Console and the Classic web client in a real browser (29 checks), and SAML with the cookie rules
  of Chrome (11), each in three languages; missing extension, putting the old login back and removal (45); together
  with jt-zbr-2fa (37).
- Independent security reviews, repeated until no finding was left that had to be fixed; scans with Semgrep, SpotBugs
  with FindSecBugs and ShellCheck, and GitHub CodeQL on every change.
- The installer checks the SHA-256 of the package. Installed on a production mail server before it is published, to
  verify that nothing changes for its users; logins through a provider were tested on test servers.

## Changes

See [CHANGELOG.md](CHANGELOG.md).

## License

[AGPL-3.0](../../LICENSE). The included Nimbus JOSE + JWT is under the Apache License 2.0.
