# CLAUDE.md: Mailbox (Light Phone 3 tool)

A read-mostly mail tool for the Light Phone III. It shows the newest 25 messages in each of the
user's Gmail and iCloud inboxes, up to 100 on request, as plain text, and fetches only when asked.

**Division of labor:** this doc is the plan of record in the repo; Claude Code owns compile, run and
debug. SDK source outranks this doc. The full specification, the evidence behind it and the
milestone plan are the author's working notes and are kept outside this repo.

## State

Keep this section current at every commit, so a fresh session can resume from it.

- **Now:** M9, pictures and sound, on `m9/open-files`. Then Checkpoint 3, where the author tries it with real mail.
- **Done:** M0 to M8 and Checkpoint 2. `engine/` reads and decodes mail, signs in, lists, loads older mail, and sends
  queued changes. `data/` seals app passwords, stores mail in Room, and has the one repository that connects.
  `ui/` has every screen, walked on a Light Phone III with invented mail. The author has then read real mail with it
  there, on Wi-Fi and on mobile data.
- **Decided on the phone (22 Dec 2026):** the Message bar is the five icons. Nothing connects for an account whose app
  password was refused until it has a new one.
- **Next:** the author writes the opening of `README.md` and decides whether and how to submit.
- **How formatted mail is read:** long web addresses are the name of their site; a plain text that is mostly links gives way
  to the page beside it; a picture is its description in brackets; short table cells share a line; bold and headings are
  control characters inside the stored text (`Marks.kt`), which no message can send.
- **How files are fetched:** a message's files are listed from its structure, which costs nothing. A tap fetches one file
  in pieces of 128 KB, up to 10 MB, on its own connection, with `EXAMINE` and `BODY.PEEK`; waiting changes are not sent
  with it. It lies in `filesDir/opened` under a number, never under its own name, and is deleted when its screen closes.
  `dropFiles` clears what is left whenever the first screen is made, because the system can close the tool's window
  without telling its screens.
- **What opens (tried on the phone, 22 Dec 2026):** pictures through `ImageDecoder`, which stands them upright and shrinks
  them while reading: JPEG, PNG, GIF (still), WebP, HEIC, BMP. Sound through the SDK's player: AAC in M4A, MP3, WAV, OGG,
  FLAC, 3GP, and AAC and AMR streams, which cannot jump. Lossless M4A, AIFF and CAF do not play. The list is in
  `Attached.kt`. A sound pauses when its screen or the tool is left, and when the display goes dark.
- **What the player does not say (seen on the phone):** a file with no sound it can decode counts its seconds in silence
  and reports no error, and a file without a table of its places starts over at every jump. `SoundIn.kt` therefore reads
  the file's own bytes first. A picture can take far more memory while it is read than what is kept of it, so there is a
  limit of 64 million points, and one is read at a time. `Opened` holds what is open and ignores a late touch.
- **When the reading changes:** raise `TEXT_READER`, and texts already on the phone are fetched again at the next check.
- **When a table changes:** raise the version in `MailDatabase` and add its step to `STEPS`. Phones in use hold real
  accounts. Run the step on a phone against a database made with the old tables before it is installed.
- **Recordings:** `TranscriptReplayTest` needs `MAILBOX_TRANSCRIPTS`, the folder of eight scrubbed recordings of the real
  servers. They are private and not in this repo, so CI skips it. Run it with `--rerun` before any change to
  `imap/` or `sync/` is merged.
- **Harness:** `light-mailbox-dev`, a separate local project beside this one, compiles this engine and the storing rules.
- **On the phone:** the Keystore, the character sets, the certificate check and the store have been run on a Light Phone
  III in a build that is not in this repo. There, `MailRepositoryTest` runs against Room instead of `FakeStore`.
- **Not done:** the scanner has not read a real code from `tools/account-code.sh` yet.

## Purpose

For someone who wants to see whether a letter, a notice or a receipt has arrived without carrying an
inbox that calls for attention. Nothing arrives unless Check is pressed. Answers are written at a computer.

## Verified facts this tool relies on

SDK facts were read at v0.4.7. "Probe" means seen running in a throwaway SDK tool on a real Light
Phone III (Android 14) in December 2026.

- A platform `SSLSocket` passes the scan with no added dependency and reaches port 993 at TLS 1.3 (probe).
- A bare `SSLSocket` checks the certificate chain but **not the host name** unless
  `endpointIdentificationAlgorithm = "HTTPS"` is set. True on a desktop JVM and on the phone (probe).
- On Android, setting `SSLParameters.serverNames` **replaces** the name that is checked. On a desktop
  JVM it does not. So it is never set here (probe).
- The scan walks every `.kt` file under `tool/src`, tests included, line by line. A banned token in a
  string literal or a trailing comment fails the build
  (`plugin/src/main/kotlin/com/thelightphone/plugin/LightSdkPlugin.kt`).
- The builder copies only `tool/src/main` and two files at the root of `tool/`
  (`builder/lightbuilder/allowlist.py`).
- No mail, MIME or HTML library is on the dependency allow-list
  (`plugin/src/main/resources/com/thelightphone/plugin/allowed-dependencies.txt`), and the check covers
  test configurations too. So second implementations live in a separate harness project.
- Character-set names resolve differently on the phone and on a desktop JDK (probe). The tool maps
  labels through its own table, and every decoder in it exists on the phone (device check, M4).
- LightOS gives a sideloaded tool a service token and lets it use the SDK's code scanner, after its own
  camera permission screen (device check, M4).
- `editText` without a keyboard app gives its result just before it closes, and then closes the topmost screen. A screen
  opened from the result itself is closed at once, so `HowScreen` waits until it is back (seen on the phone, M5).
- `editText` keeps its text in `rememberTextFieldState`, which Android saves with the activity, in plain form. The app
  password is therefore typed in the tool's own `PasswordScreen`, on the SDK's `LightTextInputEditor`.
- What a screen only remembers in its content is gone once another screen was on top. `InboxScreen` holds its own place.
- `LightIcons.CIRCLE` is a ring, not a dot. A bar item that shares the bar with one other has room for about nine capitals.
- No SDK call tells whether the phone's clock is set to 12 or 24 hours, so times are on 12.
- Gmail's greeting carries no capability list and iCloud's does. Gmail advertises `MOVE`; iCloud does
  not, but has `UIDPLUS`. Both have `ESEARCH`. iCloud answers `EXAMINE` with `[READ-WRITE]`.

## lighttool.toml

```toml
[tool]
id            = "dev.tyler.mailbox"   # permanent once published
label         = "Mailbox"
versionCode   = 1
versionName   = "0.1.0"
permissions   = ["android.permission.INTERNET", "android.permission.CAMERA"]
capabilities  = []
serverPackage = "com.lightos"
# for the LightOS emulator, use the line below and build with -DlightSdk.allowAltServerPackage=true
# serverPackage = "com.thelightphone.sdk.emulator"
```

## Architecture

```
 ui  (Compose, sdk:ui)  ->  data  (Room, Keystore)  ->  engine  (pure Kotlin)
```

Under `tool/src/main/kotlin/dev/tyler/mailbox/engine/`:

- `net/`: the dialer, the only user of `javax.net.ssl`; the certificate name check; the deadline.
- `imap/`: wire, values, response codes, envelope, body structure, mailbox list, searches, session.
- `mime/`: encoded words, transfer encodings, character sets, body choice, flowed text, HTML to text.
- `sync/`: what to fetch, when a check is allowed, the older-block arithmetic, the queue of changes.
- `account/`: the QR payload and the rules for a typed password.

The server does the parsing: `ENVELOPE`, `BODYSTRUCTURE` and `BODY.PEEK[part]<0.N>` mean no message
is ever downloaded whole and no header or multipart parser is needed.

Under `data/`: `MailRepository`, the only caller of the engine, with one connection at a time; `Changes`, the pure rules
for what a tap or a session leaves in the store; `MailStore` and its Room version; `SecretStore` and its key.

Under `ui/`: `Words`, every sentence and state on screen as pure functions; `Frame`, what all screens share; and the
screens, which only draw. They call the repository through `act`, so that leaving a screen does not end what it began;
a sign-in is the exception, and ends with its screen.

## Behavior

- **Home:** one row per account with its unread count among the listed messages. CHECK.
- **Inbox:** 25 to 100 rows, then LOAD 25 MORE or one closing sentence. UNDO for eight seconds after an
  archive or a move to Trash.
- **Message:** subject, sender, time, text with bold and headings, then its files by name, kind and size. Five icons: read, flag, archive, Trash, next.
- **File:** its progress and CANCEL while it comes. Then a picture, whole, larger with two fingers or two taps; a sound,
  with play, pause, its place and 15 seconds back or forward; or a text. Any other says to open it at a computer.
- **Accounts, Add account:** Gmail or iCloud; type the app password, or scan a code made by
  `tools/account-code.sh`.

An account can be checked once in 15 minutes, counted from its last successful check. A check returns
the list to 25. Reading a message leaves no trace on the server.

## What it cannot do, by construction

Fetch on its own; list more than 100 messages; erase mail; open a link; load anything a message points to on the web;
fetch an attached file without a tap, or one over 10 MB; save or share a file;
compose or reply; talk to any host but `imap.gmail.com` and `imap.mail.me.com`; search; open any
mailbox but INBOX.

## Milestones and gates

- [x] **M0 Scaffold.** Repo, docs, helper script, harness beside it.
- [x] **M1 Reader and dialer.** *G1:* each reading rule has passing tests; the dialer refuses a trusted
  certificate for the wrong name, and its own name check refuses on its own.
- [x] **M2 Decoding.** *G2:* every decoding case passes on the JVM.
- [x] **M3 Session and sync.** *G3:* every scripted-server case passes and recorded sessions replay green.
- [x] **Checkpoint 1.** Reviewed by the author on 22 December 2026.
- [x] **M4 Data.** *G4:* Keystore round trip, TLS control and character-set table pass on the phone. A real
  sign-in waits for the screens.
- [x] **M5 Screens.**
- [x] **M6 Device pass.** *G5:* walk, kill and restart, offline, cellular.
- [x] **Checkpoint 2.** Read real mail on the phone. The author chose another round before any release.
- [x] **M7 Formatted mail.** *Gate:* templates and invented mail read well on the phone; a version 1 database is upgraded.
- [x] **M8 Attachment list and download.** One file at a time, on a tap, up to 10 MB, deleted when it is left.
- [ ] **M9 Opening files.** Pictures, sound and text. PDF and video are left out.
- [ ] **Checkpoint 3. Stop.** The author decides whether and how to submit.

## Standing rules

- `export JAVA_HOME=$(/usr/libexec/java_home -v 17)` in every shell. `clean` is its own Gradle run.
- No dependency beyond `:sdk:client`; `kotlin-test` only in tests. No new plugin, no hand-written
  manifest, no `.java`, no reflection. If the scan or the SDK refuses something, stop and report.
- `engine/` imports no `android.*`, `androidx.*` or Compose, and only `net/Dialer.kt` opens a socket,
  anywhere in the tool. `EngineSourceTest` asserts both.
- Test first: see each test fail for the expected reason. `kotlin.test`, message last.
- No test opens a connection to a mail server. Fixtures use `user@example.com` and `not-a-real-password`.
- Everything here is public. No real address, count, UID or recording goes into the repo.
- Never ask for, print or store a password or a token.
- `lightphone/*` is read-only. Every `gh` call names its repo. Merge with `--merge`; never squash,
  rebase or force-push.

## Vetting defense

See `tool/README.md`.

## Sharp edges

- `serverPackage` must stay `com.lightos` in commits: Light's builder compiles the committed value.
  Flip it locally for emulator work, then `git checkout -- tool/lighttool.toml`.
- `X::class.java.getResourceAsStream(...)` on one line trips the reflection pattern. Tests load
  fixtures with `javaClass.getResourceAsStream(...)`, as the sibling tools do.
- Gradle needs no GitHub Packages credentials here: `settings.gradle.kts` does not name it.
