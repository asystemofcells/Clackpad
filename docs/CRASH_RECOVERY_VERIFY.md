# Crash recovery: verifying on a real phone

The crash triggers exist **only in debug builds** (`clackpad/app/src/debug`: a receiver that is not in the release
manifest). The debug build installs as `xyz.mdhv.clackpad.debug` and can sit next to the release app. The receiver is
guarded by `android.permission.DUMP`, so only `adb shell` can send it.

```
adb install -r clackpad/app/build/outputs/apk/debug/app-debug.apk
```

Every trigger has the same shape (shortened below as `crash KIND`):

```
adb shell am broadcast -a xyz.mdhv.clackpad.DEBUG_CRASH \
  -n xyz.mdhv.clackpad.debug/xyz.mdhv.clackpad.DebugCrashReceiver --es kind KIND
```

Before each case: open Clackpad Config once so the app process is alive, and make the keyboard Clackpad if the case
says IME. Between cases clear state: Config, Crash history, Clear all; and tap Continue on any recovery screen.
`adb logcat -s CrashRecovery AndroidRuntime` shows the capture line `captured crash for Clackpad`.

| Kind | What it does | Expected right now | Expected on next launch of Clackpad (Config icon) |
|---|---|---|---|
| `main` | uncaught `IllegalStateException` on the main thread | app/keyboard dies; logcat `captured crash` | Recovery screen "Well, that happened." naming `IllegalStateException: DEBUG_CRASH main`, thread `main`. Continue opens Config normally. |
| `background` | same on a worker thread named `debug-crash-background` | process dies | Recovery screen, thread `debug-crash-background` |
| `ime` | throws on the main looper while Clackpad is the active keyboard (the IME shares the app process) | keyboard disappears, Android may switch keyboards | Recovery screen as `main`; the keyboard comes back when you tap a field |
| `oom-like` | synthetic `OutOfMemoryError` on a worker thread | process dies | Recovery screen, plain-language line about memory |
| `native-abort` | `SIGABRT` sent to the app's own pid | system "keeps stopping" dialog, no JVM capture line in logcat | Recovery screen "native components" (from ApplicationExitInfo, Android 11+). Needs API 30+. Exactly once. |
| `anr` | blocks the main thread 70 s (`--el ms N` to change) | UI frozen: touch the screen, wait ~5 s, choose "Close app" | Recovery screen "stopped responding" (ApplicationExitInfo). Only if you chose Close app. |

Also check on each recovery screen:

1. Share/Email/Save file: the body has no typed text, clipboard content or keys. Type a recognisable word in a
   Config text field first and confirm it never appears. "View the full report", Copy: same text.
2. Discard removes the report, and Config, Crash history no longer lists it.
3. Reset is **not** offered after one crash. After two (`crash main` twice within a minute) it appears under "Still
   happening?", asks for confirmation, and wipes ALL app data (notes, wordbook, GIFs, stickers, extensions, themes),
   exactly as its dialog says. Only do this on a throwaway install.

## Crash loop and safe mode

Prepare: enable an example extension, pick a custom theme, switch Analytics on.

1. `crash main` three times, each within 60 s of the last (tap Continue between them is fine).
2. Open Clackpad. Expected: "Safe mode" screen listing Extensions and frets, Custom theme, Analytics collection, and
   "Your notes, words, GIFs, stickers and settings were not touched." Continue goes on to the ordinary recovery screen.
3. In Config the theme is Default, Analytics is off, Extensions shows safe mode on. The keyboard has no frets.
4. "Turn safe mode off" puts the theme, analytics and extensions back as they were.
5. Two crashes only, or three more than a minute apart: no safe mode.

## A crash from an extension or theme turns that one off

1. Install the example extension whose action inserts typed text, enable it. Make the keyboard throw inside its action
   (debug builds only: not available as a trigger; this is covered by `CrashLoopSafeModeTest`).
   What you can check by hand: after any crash in the keyboard, Config, Extensions still lists the extension enabled
   unless the stack was inside extension code.
2. A `kind main` crash is unrelated to extensions: nothing is disabled.

## Not verifiable by script

`native-abort` and `anr` depend on the OEM's ApplicationExitInfo behaviour; some vendors record `SIGNALED` rather than
`CRASH_NATIVE` for a self-sent SIGABRT. If so, use `adb shell kill -6 <pid>` and note the reason shown by
`adb shell dumpsys activity exit-info xyz.mdhv.clackpad.debug`.
