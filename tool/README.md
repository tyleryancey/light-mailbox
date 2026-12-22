# Mailbox

## Why this is a clean tool to vet

Mailbox shows the newest messages in a Gmail or iCloud inbox as plain text, and only when asked: a finite,
read-mostly mail reader.

- **Not a feed, not infinite:** nothing is fetched until Check is pressed, and an account that was
  checked can be checked again after fifteen minutes. Opening the tool fetches nothing. An inbox opens at 25 rows. Twenty-five older
  ones can be asked for at a time; at 100 the list ends in a sentence, and the next check returns it to 25.
  There is no background work, no notification and no badge.
- **Not browser-adjacent:** native Compose. No WebView. HTML mail is reduced to text on the phone. No link
  can be followed and nothing is loaded from the web. Attached files are listed by name, kind and size. A picture, a sound or
  a text file can be fetched from the mail server with a tap and opened in the tool; it is deleted when you leave it.
  PDF, video and all other files are not opened.
- **Not messaging:** it cannot write, reply or forward. It can change only the message on screen: read or
  unread, a flag, archive, or move to Trash. It cannot erase mail.
- **Not commercial:** open source, no account of ours, no ads, no telemetry.
- **Permissions:** `INTERNET`, to reach the two mail servers. `CAMERA`, used only by the SDK's QR scanner
  while an account is being added. The SDK's libraries add `VIBRATE`, `ACCESS_NETWORK_STATE`, `WAKE_LOCK`,
  `RECEIVE_BOOT_COMPLETED` and `FOREGROUND_SERVICE` to every tool's manifest; this tool asks for none of them.
- **Dependencies:** none beyond the SDK. The mail protocol and the text decoding are written in Kotlin in
  this repository.
- **Data:** when you add an account, press Check or Load 25 more, or change a message, the phone opens one encrypted
  connection to `imap.gmail.com` or `imap.mail.me.com` and sends your address, an app password you made for
  this phone, and the commands to list, read and file your inbox. Nothing goes anywhere else. The app
  password is stored encrypted with a key held by the phone's secure hardware.

## License

MIT, as the `LICENSE` at the root of this repository.
