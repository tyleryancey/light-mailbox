# Mailbox

TODO: one paragraph, in your own words — what this tool does and who it's for. See `docs/README-CHECKLIST.md` in light-workspace for what makes this section good.

## Screenshots

None yet.

## Install (sideload)

There is no release yet.

## LP3 / LightOS compatibility

Under construction. Every screen has run on a Light Phone III, but only with invented mail from a stand-in server; the tool has not yet read a real account on the phone. Tool ID: `dev.tyler.mailbox`. SDK: v0.4.7.

## Build from source

```
git clone https://github.com/tyleryancey/light-mailbox.git
cd light-mailbox
./gradlew :tool:assembleRelease
```

The build needs JDK 17 and the Android SDK, and no token.

## Attribution

Built on [lightphone/light-sdk](https://github.com/lightphone/light-sdk). This repo inherits its MIT license.
