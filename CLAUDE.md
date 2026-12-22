# CLAUDE.md: Mailbox (Light Phone 3 tool)

A read-mostly mail tool for the Light Phone III. It shows the newest 25 messages in each of the
user's Gmail and iCloud inboxes, up to 100 on request, as plain text, and fetches only when asked.

**Division of labor:** this doc is the plan of record in the repo; Claude Code owns compile, run and
debug. SDK source outranks this doc. The full specification, the evidence behind it and the
milestone plan are the author's working notes and are kept outside this repo.

## State

Keep this section current at every commit, so a fresh session can resume from it.

- **Now:** Checkpoint 1. The engine is complete (M0 to M3); the author reviews it before any Android code.
- **Done:** `engine/` reads and decodes mail, signs in, lists, loads older mail, and sends queued changes, all on a plain
  JVM. There is no storage and no screen yet: the tool still shows the scaffold's.
- **Next:** M4, storage: Room, the Keystore, the repository. It must refuse to take back a change that a running
  session has already picked up, and clear the last check time when a result says `reset`.
- **Recordings:** `TranscriptReplayTest` needs `MAILBOX_TRANSCRIPTS`, the folder of eight scrubbed recordings of the real
  servers. They are private and not in this repo, so CI skips it. Run it with `--rerun` before any change to
  `imap/` or `sync/` is merged.
- **Harness:** `light-mailbox-dev`, a separate local project beside this one, compiles this engine.
- **Not done:** no screen of the tool's own exists. The app that builds today is the SDK's sample
  screen. Nothing here has run on a device or an emulator.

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
  labels through its own table; a device check follows in M4.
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

Under `tool/src/main/kotlin/dev/tyler/mailbox/engine/`. This is the layout being built; State says how far
it has got:

- `net/`: the dialer, the only user of `javax.net.ssl`; the certificate name check; the deadline.
- `imap/`: wire, values, response codes, envelope, body structure, mailbox list, searches, session.
- `mime/`: encoded words, transfer encodings, character sets, body choice, flowed text, HTML to text.
- `sync/`: what to fetch, when a check is allowed, the older-block arithmetic, the queue of changes.
- `account/`: the QR payload and the rules for a typed password.

The server does the parsing: `ENVELOPE`, `BODYSTRUCTURE` and `BODY.PEEK[part]<0.N>` mean no message
is ever downloaded whole and no header or multipart parser is needed.

`data/` and `ui/` do not exist yet (M4, M5).

## Behavior

- **Home:** one row per account with its unread count among the listed messages. CHECK.
- **Inbox:** 25 to 100 rows, then LOAD 25 MORE or one closing sentence. UNDO for eight seconds after an
  archive or a move to Trash.
- **Message:** subject, sender, time, plain text. Five icons: read, flag, archive, Trash, next.
- **Accounts, Add account:** Gmail or iCloud; type the app password, or scan a code made by
  `tools/account-code.sh`.

An account can be checked once in 15 minutes, counted from its last successful check. A check returns
the list to 25. Reading a message leaves no trace on the server.

## What it cannot do, by construction

Fetch on its own; list more than 100 messages; erase mail; open a link, an image or an attachment;
compose or reply; talk to any host but `imap.gmail.com` and `imap.mail.me.com`; search; open any
mailbox but INBOX.

## Milestones and gates

- [x] **M0 Scaffold.** Repo, docs, helper script, harness beside it.
- [x] **M1 Reader and dialer.** *G1:* each reading rule has passing tests; the dialer refuses a trusted
  certificate for the wrong name, and its own name check refuses on its own.
- [x] **M2 Decoding.** *G2:* every decoding case passes on the JVM.
- [x] **M3 Session and sync.** *G3:* every scripted-server case passes and recorded sessions replay green.
- [ ] **Checkpoint 1. Stop.** The author reviews before any Android code.
- [ ] **M4 Data.** *G4:* Keystore round trip, TLS control and character-set table pass on the phone.
- [ ] **M5 Screens.**
- [ ] **M6 Device pass.** *G5:* walk, kill and restart, offline, cellular.
- [ ] **Checkpoint 2. Stop.** The author decides whether and how to submit.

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
