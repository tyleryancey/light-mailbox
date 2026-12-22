# Mailbox

TODO: one paragraph, in your own words — what this tool does and who it's for. See `docs/README-CHECKLIST.md` in light-workspace for what makes this section good.

## Screenshots

None yet.

## Install (sideload)

There is no release yet.

## LP3 / LightOS compatibility

Runs on a Light Phone III, on Wi-Fi and on mobile data. It has not been released yet. It is made for letters, notices and receipts; formatted mail and marketing mail are reduced to their words, with headings and bold, and a picture is shown as its description. Attached files are listed by name, kind and size, and pictures, sounds and text files open with a tap. PDF and video do not. Adding an account by scanning a code has not been tried with a real code yet; typing the app password works. Tool ID: `dev.tyler.mailbox`. SDK: v0.4.7.

## Build from source

```
git clone https://github.com/tyleryancey/light-mailbox.git
cd light-mailbox
./gradlew :tool:assembleRelease
```

The build needs JDK 17 and the Android SDK, and no token.

## Attribution

Built on [lightphone/light-sdk](https://github.com/lightphone/light-sdk). This repo inherits its MIT license.
