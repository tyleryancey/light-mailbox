# Mailbox

TODO: one paragraph, in your own words — what this tool does and who it's for. See `docs/README-CHECKLIST.md` in light-workspace for what makes this section good.

## Screenshots

None yet; there are no screens to show.

## Install (sideload)

There is no release yet.

## LP3 / LightOS compatibility

This tool has not yet run on a device or an emulator. It is under construction: the mail engine is being written and tested on a desktop JVM first, and the screens come after it. Tool ID: `dev.tyler.mailbox`. SDK: v0.4.7.

## Build from source

```
git clone https://github.com/tyleryancey/light-mailbox.git
cd light-mailbox
./gradlew :tool:assembleRelease
```

The build needs JDK 17 and the Android SDK, and no token.

## Attribution

Built on [lightphone/light-sdk](https://github.com/lightphone/light-sdk). This repo inherits its MIT license.
