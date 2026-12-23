# Clackpad for Mac

A Mac has a real keyboard, so here Clackpad is an input method (InputMethodKit) that brings its corrections, words and tools to
any app, plus a small app that turns it on and holds the settings. No Accessibility or Input Monitoring permission, no key taps,
no network.

## How it behaves

- **The app you type in inserts what you type.** Clackpad only steps in at the space bar: it looks the finished word up, checks
  that the document really ends with what was typed and that the caret is where those keys put it, and replaces the word only if it needs changing. Letters, Return, Tab, arrows,
  shortcuts and dead keys always go straight through. If an app won't say what is in its field, nothing is changed.
- **Backspace straight after a correction** (within 6 seconds) puts your word back and never corrects it again.
- **Only plain words are touched.** Anything with a dot, slash, digit, `@`, `_` or hyphen inside stays, as does iPhone-style casing.
- **The strip** sits under the caret after two letters: Control-1, 2, 3 or a click takes a word. No space is added.
- **Per app:** On, Words only (strip, no changes, no learning) or Off. Terminals, code editors, password managers, launchers, the
  Finder and remote desktops start as Off (`AppPolicy.swift`). Password fields are always off.
- **Tools** (Control-Option-C): clipboard history, emoji, symbols, snippets, transforms, and Rewrite where Apple's on-device model
  is available. The panel never takes focus: keys reach it through the input method, so the caret stays where it was.

## Layout

```
macos/
  Config/identifiers.conf     bundle ids and version, the one place they are set
  Package.swift              depends on ../ios for ClackpadCore (engine, words, clips, emoji, transforms) and OnDeviceModel
  Sources/ClackpadMacCore/   what to do with a key, app rules, panel lists; Foundation only, tested on Linux too
  Sources/ClackpadMacUI/     strip, tools panel, settings pages, IMKInputController, installing the input method
  Sources/ClackpadInput/     the input method process
  Sources/ClackpadMacApp/    the app people open; carries the input method in Contents/SharedSupport
  Sources/ClackpadE2EHost/   a plain text window for the end-to-end check; not shipped
  scripts/build.sh           bundles, icon, ad-hoc or Developer ID signing, disk image
  scripts/e2e.sh             installs it and types into real apps (needs a desktop session)
  scripts/click.swift        a mouse click, for e2e.sh on CI
```

Word lists are the phones' own, copied from `clackpad/app/src/main/assets` when the app is built.

## Build and test

```bash
cd macos && swift test
```

```bash
cd macos && scripts/build.sh && open build/Clackpad.app
```

CI: `.github/workflows/macos.yml`. `scripts/e2e.sh` installs the built app the way its Turn on button does and types into a Cocoa
text view, a password field, a WebKit text area and Google Chrome with real key events. macOS asks the person to allow a new input
method; on CI's throwaway machine the script clicks Allow, anywhere else it waits for you to. Neither the script nor the app writes
to macOS's record of what was allowed, and they must not.

The question is asked for the input method and for its mode; `InputMethod.add` asks for whichever is missing. A new copy in the
Input Methods folder may need a log-out before macOS lists it ([Apple's answer](https://developer.apple.com/forums/thread/775526)).

## Releasing it (owner)

1. **Not the Mac App Store.** Apple's developer support says there is no sanctioned way to ship an input method there
   ([forum answer](https://developer.apple.com/forums/thread/134115)), and guideline 2.4.5 bars installing code in shared places
   ([guidelines](https://developer.apple.com/app-store/review/guidelines/)). Offer the disk image on the website.
2. **Apple Developer Program** membership (the one the iPhone app needs), a **Developer ID Application** certificate, and an
   app-specific password or App Store Connect key for notarization.
3. Build, notarize, staple:

```bash
SIGN_ID="Developer ID Application: NAME (TEAMID)" ARCHS="arm64 x86_64" scripts/build.sh --dmg
```

```bash
xcrun notarytool submit build/Clackpad-1.0.0.dmg --keychain-profile clackpad --wait && xcrun stapler staple build/Clackpad-1.0.0.dmg
```

4. Do [`DEVICE_CHECKS.md`](DEVICE_CHECKS.md) on a real Mac first.

The bundle ids in `Config/identifiers.conf` are provisional until registered. Changing them later makes macOS see a new input
method, and people would have to turn it on again. An input method's id must contain `.inputmethod.`.

## Left out, and why

- **Layer keys (tap or hold).** macOS gives an input method key presses but not releases, so it can't tell a tap from a hold. Doing
  it any other way needs a global key tap and the Accessibility or Input Monitoring permission.
- **Correcting on Return.** In chat apps Return sends the message, so the last word is left as typed.
- **Tab in Chromium apps** takes the first word only when that means typing the rest of it. Chrome, Slack and other Electron apps act on
  a key even after an input method has used it (`TextClient.actsOnUsedKeys`), so there Backspace is let through before the word
  is put back, and the tools panel holds the keyboard itself while it is open.
- **Typing faster than the app keeps up.** A browser may answer from before your last keys. Then the word is left as typed.
- **Closing brackets, continuing lists, the inline calculator:** these belong to the app you are typing in.
- **Glide, trackpad, haptics, skins, GIFs, stickers:** they are about a keyboard on glass.
- **Clackpad Pro.** Nothing is sold on the Mac, and nothing is hidden for it. Rewrite, a Pro feature on phones, is simply there.
