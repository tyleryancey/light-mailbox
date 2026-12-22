# 00: Feasibility and permissibility assessment, Mailbox

Does this specific tool clear the SDK's technical bar and Light's approval bar? SDK facts were read at
v0.4.7 (`f42dc89`). "Probe" means a throwaway SDK tool run on a real Light Phone III (Android 14) in
December 2026.

**Status:** this assesses the design. The tool is under construction, and `CLAUDE.md` (State) says what
exists. The controls listed below are what is being built, each to be proved by a test before it is relied on.

## Category, read first

Email sits next to three watched categories at once.

| Nearby category | Why a reviewer would raise it | What this design does about it |
|---|---|---|
| Feed, compulsive re-checking | An inbox is the original thing people re-check. `TOOL_GUIDELINES.md`, Intentionality: no tool should make a user feel the need to check it time and time again, and there are no infinite feeds | Nothing arrives unless Check is pressed. Opening the tool fetches nothing. An account can be checked once in a quarter of an hour. A list opens at 25 rows, grows by 25 on request, and ends in a sentence at 100 |
| Messaging | Two people communicate through it | It cannot write. It can change only the message on screen: read or unread, a flag, archive, move to Trash |
| Network content, browser | HTML mail is remote HTML | No WebView. HTML is reduced to plain text on the device. No link opens and nothing a message points to on the web is fetched. An attached picture, sound or text file is fetched from the mail server on a tap and opened in the tool; PDF, video and all other files are only named |

Two other guideline headings apply:

- **Longevity and maintenance.** External dependencies should be trustworthy, well known and resilient.
  Gmail and iCloud IMAP qualify. The weak point is the login: Google documents app passwords for
  personal accounts and announces no end date, but does not recommend them.
- **Legal.** Apple's iCloud terms forbid access by automated means. This tool connects only when a
  button is pressed.

`TOOL_GUIDELINES.md` does not mention email.

## Required capabilities

- One TLS connection to port 993 of two fixed hosts, on a button press.
- Encrypted storage for a short secret; a small local database.
- Text entry with a hidden field, and optionally a QR scan, when an account is added.
- No background work, no notifications, no location, no microphone.

## SDK surface verification

| Need | Result | Source |
|---|---|---|
| TLS socket | `javax.net.ssl` and `java.net` are not blocked; port 993 is reached at TLS 1.3 from a tool | `LightSdkPlugin.kt`, `BLOCKED_IMPORTS`; probe |
| Host name check | Off by default on a bare `SSLSocket`; on with `endpointIdentificationAlgorithm = "HTTPS"`. A separately set SNI name replaces the checked one on Android | Probe, desktop and phone |
| Encrypted secret | AES-256-GCM with an Android Keystore key held in the trusted environment; about 30 ms an operation | `examples/authenticator/`; probe |
| Database | Room is on the allow-list | `allowed-dependencies.txt` |
| Hidden text entry | `LightTextInputEditor(password = true)` | `sdk/ui` |
| QR scan | `LightQrCodeScanner`, which asks for the camera itself; the tool must declare `CAMERA` | `sdk/client`, `sdk/ui` |
| Character sets | Every one of 33 labels common in mail is present on the phone, but some names pick a different decoder than on a desktop JDK | Probe; device check due in M4 |

Not yet known: how a logged-in check behaves from the phone. No login has been made from one.

## Permission allow-list check

Against `LightToolPolicy.ALLOWED_PERMISSIONS` in `LightToolMetadata.kt`:

- `android.permission.INTERNET`: allowed. To reach the two mail servers.
- `android.permission.CAMERA`: allowed. Only for the SDK's scanner, only while an account is added.

The SDK's own libraries add `VIBRATE`, `ACCESS_NETWORK_STATE`, `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED` and
`FOREGROUND_SERVICE` to a tool's merged manifest. This tool asks for none of them.

## Third-party dependency allow-list check

None is added. No mail, MIME or HTML library is on the list, so the protocol and the decoding are
to be written here, in Kotlin. Second implementations to test against live in a separate project.

## Security and privacy

| Risk | Control |
|---|---|
| Password sent to an impostor | Host name check set in the one dialer, and a second check in the tool's own code; hosts are constants; no way to continue past a TLS failure |
| A plaintext connection | No plaintext path in the code: port 993, TLS from the first byte |
| Password in logs or errors | Commands carry a separate shown form; errors and traces are built from that |
| Password at rest | Keystore AES-GCM |
| A QR code that adds something unexpected | Provider, address and password only; no host, no setting |
| Hostile, broken or very large reply | Caps on line, literal, response, nesting and parts; an over-long response costs one row |
| Hostile message content | Text only. No link or script is acted on. An attached file is fetched only on a tap, up to 10 MB, one at a time, kept in the tool's own folder under a number, and deleted when it is left |
| Losing mail by accident | No erase. Archive and Trash can be undone for eight seconds before anything is sent. Never a bare `EXPUNGE` or `CLOSE` |
| Marking mail read by reading it | `BODY.PEEK` always |

**What leaves the phone:** on Check, on Load 25 more and on a change, one TLS connection per account to
`imap.gmail.com` or `imap.mail.me.com`, carrying the address, the app password and the commands to list,
read and file the inbox. Nothing else, to no one else.

## Ethos argument

It is finite, it is quiet, and it does one thing: it shows what has arrived, as words, when asked. There
is no notification, no badge and no background work, and the list ends in a sentence.

## Verdict

**Go, as a personal tool built to the Tool Library's bar.** Nothing technical blocks it. Whether an email
tool belongs in the Library is Light's decision and is uncertain.
