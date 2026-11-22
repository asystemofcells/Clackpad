# Clackpad for Ubuntu Touch (UBports)

A from-scratch Maliit input-method plugin (C++ + QML) porting Clackpad's
**core typing** experience to Ubuntu Touch, the UBports-maintained mobile OS.
Same scope decision as the iOS port (see `ios/README.md`): layout, autocorrect/
suggestions, and glide/swipe typing — not Android Clackpad's floating
overlays, visual customisation system, or on-device AI features.

## Status: untested — no Ubuntu Touch SDK, no Maliit headers, no device

This was written in a Linux container with **no Ubuntu Touch SDK, no
`clickable` tool, no Maliit framework development packages, and no
qmake/QtQuick runtime** installed — only `cmake` itself was available, so
even `cmake --build` could not be attempted here, let alone a real
`clickable build`/`clickable install` cycle on a device or the UBports
emulator. Every C++ file that touches the Maliit API
(`ClackpadPlugin.h/.cpp`, `InputContextBridge.h/.cpp`) is written from the
documented, stable `MAbstractInputMethod`/`MAbstractInputMethodHost` plugin
interface as best recalled, **not verified against real headers** — expect
method-name or signature drift to need fixing on first real build. Each such
spot has its own `NOTE (untested...)` comment pointing at the exact header to
check.

The QML/JS core logic (`qml/core/*.js`) is plain, Qt-version-agnostic
JavaScript with no Maliit dependency at all, and can be sanity-checked with
any JS engine (e.g. `node`) independent of the rest of this port — see
"Testing the core logic without the Ubuntu Touch SDK" below.

To actually build and run this for real:

```sh
# On a machine with the clickable tool installed (https://clickable-ut.dev):
cd ubuntu-touch
clickable build      # builds inside clickable's UBports SDK container
clickable install    # pushes the click package to a connected device/emulator
```

Expect the first real build to surface: the correct `maliit-plugins-2`
pkg-config module name for the target UBports release (it has been renamed
across Maliit versions — `CMakeLists.txt`'s own comment flags this), the
correct plugin-discovery directory Maliit expects
(`pkg-config --variable=plugindir maliit-plugins-2`), and possibly a
different exact virtual-method signature on `MAbstractInputMethod` than
written here.

### Testing the core logic without the Ubuntu Touch SDK

The `qml/core/*.js` files are `.pragma library` scripts with no QML/Maliit
imports, so their logic can be exercised with plain Node.js by stripping the
`.pragma library` line and `.import` directives (which are QML-JS-engine
syntax, not standard JS) — useful for a quick sanity check of the ported
algorithm without the full Ubuntu Touch toolchain. A real regression suite
should instead run through `qmltestrunner` once the SDK is available, mirroring
the intent of Android Clackpad's own JUnit suite for the equivalent Kotlin
(`AutocorrectTest`, `CasingRulesTest`, ...) and iOS's `ClackpadCoreTests`.

### Ported from the Android app's round-11 on-device feedback

Two Android bug fixes turned out to be the same architectural bug class this
port's `TypingEngine`/host-boundary code shares, so both were ported here:

- **Caret-move corruption** ("wI'll" instead of "will" after tapping
  elsewhere mid-word): `KeyboardView.qml` now resets the typing engine's
  in-progress word whenever `ClackpadPlugin.cpp`'s `update()` (Maliit's
  general input-context-changed notification) fires for a reason other than
  this view's own `inputContext` calls — tracked via a `selfEditDepth`
  counter, mirroring the iOS port's identical fix. See
  `onHostContentChanged()`'s own doc comment for the honest caveat: it's not
  confirmed that Maliit's `update()` actually fires for a plain caret move
  specifically, only that it's documented to fire on input-context state
  changes generally.
- **Enter/action key unreliable** (Android's version: failing silently in
  apps like Snapchat, because `performEditorAction()` depends on the host
  app implementing its own listener): `InputContextBridge::sendReturnKey()`
  sends a real `Qt::Key_Return` key event instead of committing a `"\n"`
  string — the same fix idea as Android's move to a raw `KEYCODE_ENTER`
  fallback, applied here as the primary path rather than a fallback, since a
  committed newline character and an actual Return keypress can mean very
  different things to a host app's own text-entry widget.

## Scope: core typing only

Same feature set as `ios/README.md` describes for the iOS port: standard
QWERTY + two symbols pages + a numeric keypad (auto-selected via
`MAbstractInputMethodHost::contentType()`), the shared autocorrect/casing/
contraction logic, prefix-based suggestions over the bundled ~119k-word
dictionary, and a simple v1 glide-typing decoder. See that file for the full
list of what's deliberately out of scope for this pass.

## Why a fresh QML/C++ port rather than reusing `keyboard.html`'s JS

Android Clackpad's original engine (`keyboard.html`, still referenced
throughout the Kotlin `Autocorrect`/`CasingRules` classes as "the source of
truth") is itself plain JavaScript — in principle the closest thing to a
direct reuse target Ubuntu Touch has, since QML also runs JS. This port does
**not** load that file directly: `keyboard.html`'s JS is written against
browser/WebView globals (DOM, `localStorage`, its own async dictionary
fetch/cache layer) that don't exist in a QML `.pragma library` script, and it
implements the FULL Android feature set (every customisation option in
`KbConfig`), not the "core typing" scope this pass targets. `qml/core/*.js`
is instead a clean re-implementation of just the algorithmic pieces, kept
behaviourally identical to the Kotlin/Swift ports of that same logic (see
each `.js` file's own header comment for which Kotlin file it mirrors).

## QML/C++ boundary

`KeyboardView.qml` expects two things set on its root context before it
loads (both done in `ClackpadPlugin.cpp::ensureViewCreated`):

- `inputContext` — an `InputContextBridge` instance exposing
  `sendCommitString(text)` and `deleteBackward(count)`, both forwarding to
  the real `MAbstractInputMethodHost`.
- `clackpadDataDir` — the installed path to `dict_full_en.txt`/`casing_en.txt`
  (baked in from `CLACKPAD_DATA_DIR` at C++ build time; QML reads it via
  `file://` + `XMLHttpRequest`, the standard synchronous-read pattern for a
  bundled resource in QML).

`ClackpadInputMethod::update()` calls the QML root object's
`applyKeyboardType(type)` function (0/1/2 for text/number/phone) whenever
Maliit reports the focused field's content type changed.

## Layout

```
ubuntu-touch/
  CMakeLists.txt              # builds the Maliit plugin shared library
  clickable.yaml               # `clickable` tool build config
  manifest.json.in             # click package manifest
  src/
    ClackpadPlugin.h/.cpp       # MAbstractInputMethodPlugin + MAbstractInputMethod
    InputContextBridge.h/.cpp   # QML-facing wrapper over MAbstractInputMethodHost
    clackpad-maliit-plugin.json # Qt plugin metadata (Q_PLUGIN_METADATA FILE)
  qml/
    KeyboardView.qml            # the keyboard surface
    KeyButton.qml                # one key cap
    core/                        # platform-agnostic logic (mirrors ios/Sources/ClackpadCore)
      Autocorrect.js
      CasingRules.js
      ContractionRules.js
      Suggest.js
      KeyboardLayout.js
      TypingEngine.js
      GlideDecoder.js
  data/
    dict_full_en.txt             # same bundled asset as Android/iOS
    casing_en.txt
```
