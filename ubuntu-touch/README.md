# Clackpad for Ubuntu Touch (UBports)

A from-scratch Maliit input-method plugin (C++ + QML) porting Clackpad's
**core typing** experience to Ubuntu Touch, the UBports-maintained mobile OS.
Same scope decision as the iOS port (see `ios/README.md`): layout, autocorrect/
suggestions, and glide/swipe typing — not Android Clackpad's floating
overlays, visual customisation system, or on-device AI features.

## What this is, and what it is not

- IS: a native (C++/QML) Maliit input-method **plugin** plus a QML keyboard surface and a plain-JS
  typing core, covering Clackpad's **core typing** only (QWERTY, two symbols pages, numeric pad,
  autocorrect/casing/contractions/curated typo map, prefix suggestions, simple glide). A
  from-scratch re-implementation that mirrors the Kotlin and Swift cores; it does not host
  `keyboard.html`.
- IS NOT: "the Android app on Ubuntu Touch". No overlays, themes, layers, Studio import, learned
  words, next-word prediction.
- IS NOT (yet) an installable keyboard. Whether Lomiri's `maliit-server` ever loads a plugin
  that arrives inside a click is **unproven and probably false**; see `docs/ubuntu-touch/ROUTES.md`
  for the three delivery routes and which are realistic. No device has run any of this.

## Evidence (2026-11-17)

BUILT-HERE (Ubuntu 24.04 container, Qt 5.15.13, maliit-framework-dev 2.3.0 from apt):
- `cd ubuntu-touch && node --test tests/core.test.js`: 24 tests pass. Loads the shipped
  `qml/core/*.js` unmodified through a `.import`/`.pragma` emulating loader. Includes byte-parity of
  the bundled data with the Android assets and table parity with the Swift core.
- `cmake -S . -B build -DCLACKPAD_BUILD_TESTS=ON && cmake --build build && ctest --test-dir build`
  (with `QT_QPA_PLATFORM=offscreen`): the Maliit plugin **compiles and links against the real
  Maliit 2.3.0 headers**, `QPluginLoader` loads it and sees `Maliit::Plugins::InputMethodPlugin`
  (IID `org.maliit.plugins.InputMethodPlugin/1.1`); the real `KeyboardView.qml` loads and, driven
  through its own handlers against a fake input context, produces `cant ` -> `can’t `,
  `teh ` -> `the `, `actaully ` -> `actually `, leaves `hello ` alone, deletes, sends Return as a key
  event, and switches to the numeric layer. 2/2 ctest tests pass.
- `qmllint` (Qt 5.15) clean on all QML and JS.
- `clickable` 8.10.0 parses `clickable.yaml` (it rejected the previous file's keys).

Bugs the real headers/runtime found in the earlier from-memory code (all fixed):
1. Plugin API was wrong: the real interface is `Maliit::Plugins::InputMethodPlugin` with
   `createInputMethod(host)`/`supportedStates()`; `MAbstractInputMethod` takes only a host;
   `contentType(bool &valid)`; windows must be registered via `registerWindow`; the pkg-config
   module is `maliit-plugins`, not `maliit-plugins-2`.
2. `import "core/KeyboardLayout.js" as Layout` collided with the `Layout.*` attached properties:
   `KeyboardView.qml` did not load at all.
3. A root `property var inputContext` shadowed the context property of the same name, so every key
   would have typed nothing.
4. Data sync: casing table and curated typo map (`extraTypos`) were missing/stale; now synced.

CODE-ONLY: installation/loading inside Lomiri, touch behaviour, sizing/insets, `registerWindow`
position semantics, the `maliit` click hook in `manifest.json.in` (no evidence such a hook exists).
CI-LANE-WRITTEN: `.github/workflows/ubuntu-touch.yml` (never run; the Clickable container build is
the unproven step). NEEDS-DEVICE-VALIDATION: everything a user would feel. Owner steps:
`docs/ubuntu-touch/OWNER_VERIFY.md`.

Qt note: Qt 5.15 only warns on `XMLHttpRequest` GET of a `file://` URL (`KeyboardView.qml` reads its
data that way); a later Qt disables it unless `QML_XHR_ALLOW_FILE_READ=1`. UT 20.04 is Qt 5.12/5.15
so this should work, but it is the first thing to check on a Qt6 (24.04-2.x) image.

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
loads (both done in `ClackpadPlugin.cpp::ensureViewCreated`) as QML *context properties* (never declare a same-named
root property in QML; it shadows them):

- `inputContext` — an `InputContextBridge` instance exposing
  `sendCommitString(text)` and `deleteBackward(count)`, both forwarding to
  the real `MAbstractInputMethodHost`.
- `clackpadDataDir` — the installed path to `dict_full_en.txt`/`casing_en.txt`
  (baked in from `CLACKPAD_DATA_DIR` at C++ build time; QML reads it via
  `file://` + `XMLHttpRequest`, the standard synchronous-read pattern for a
  bundled resource in QML).

`ClackpadInputMethod::update()` and `handleClientChange()` call the QML root object's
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
  tests/
    core.test.js, load-core.js  # node tests of qml/core (24)
    qml_smoke.cpp, plugin_load.cpp  # Qt tests, built with -DCLACKPAD_BUILD_TESTS=ON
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
