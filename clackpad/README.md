# Clackpad — Android IME

A tactile, physical-style split QWERTY keyboard with metallic keycaps, a
prediction "fret" strip, an optional joystick and an optical trackpad/trackball.
Built as an Android InputMethodService. Since Wave F the default typing
surface is a pure Kotlin/Canvas engine with no WebView anywhere in the loop;
the original WebView engine (`keyboard.html`) stays selectable for one
release via Settings ▸ Advanced ▸ "Native keyboard" as a fallback.

## Architecture

```
HorizKeebService (InputMethodService)
  ├── native_keyboard ON (default) — pure Kotlin/Canvas, no WebView
  │     ├── NativeKeyboardView / NativeLandscapeKeyboardView (the board itself)
  │     ├── PortraitGeometry / LandportGeometry             (layout math)
  │     ├── KeycapPainter / CasePainter                     (drawing)
  │     ├── NativeToolsPanel + ToolsTab* + ToolsHost         (clipboard/emoji/AI/macros/…)
  │     ├── NativeTrackpad                                  (cursor control)
  │     └── ChinDotMatrix / KeyLightFx / SpaceBarFx          (board lighting + animations)
  │
  └── native_keyboard OFF (legacy fallback) — WebView  ←→  keyboard.html
        └── JavascriptInterface "AndroidBridge"
              ├── commitText(char)          → InputConnection.commitText
              ├── deleteBack()              → deleteSurroundingText(1,0)
              ├── pressEnter()              → editorAction or \n
              ├── onArrowStart(dir)         → DPAD key with 10 Hz repeat
              ├── onArrowEnd()              → stop repeat
              ├── onTrackpadDelta(dx,dy)    → Phase 2 stub
              └── onTrackpadClick(secondary)→ Phase 2 stub
```

Phase 2 (mouse control via Shizuku) is stubbed in `ShizukuMouseController.kt`.

---

## Build — Steam Deck (or any Linux with JDK 17)

### 1. Prerequisites

```bash
# SDKMAN (handles JDK + Gradle)
curl -s https://get.sdkman.io | bash
source "$HOME/.sdkman/bin/sdkman-init.sh"
sdk install java 17.0.11-tem
sdk install gradle 8.6

# Android command-line tools (no Android Studio required)
# Download from https://developer.android.com/studio#command-line-tools-only
# Unzip to ~/android-sdk/cmdline-tools/latest/
export ANDROID_HOME=$HOME/android-sdk
export PATH=$PATH:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools

# Accept licences + install platform
sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-34" "build-tools;34.0.0"
```

### 2. Get Gradle wrapper

```bash
cd horiz-keeb
gradle wrapper          # generates gradlew + gradle/wrapper/gradle-wrapper.jar
chmod +x gradlew
```

### 3. Build debug APK

```bash
./gradlew assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk
```

---

## Install — RedMagic 11 Pro

```bash
# Enable: Settings → Developer Options → USB Debugging
# Connect via USB (or use ADB over Wi-Fi / Tailscale)

adb install -r app/build/outputs/apk/debug/app-debug.apk

# Enable the keyboard:
# Settings → System → Language & Input → On-screen Keyboard → Manage keyboards
# Toggle "H-Keeb" ON

# Switch to it:
# Tap the keyboard icon in the nav bar → BB Split
```

---

## Phase 2 — Shizuku mouse control

When ready to make the trackpad move the actual DeX cursor:

1. Install Shizuku from Play Store on the RedMagic
2. Start Shizuku (Settings → Developer Options → Wireless debugging, then start Shizuku)
3. Uncomment Shizuku deps in `app/build.gradle.kts`
4. Uncomment the `INJECT_EVENTS` permission in `AndroidManifest.xml`
5. Implement `ShizukuMouseController.kt` — the stubs and full instructions are in the file

Pointer injection path:
```
Shizuku binder → IWindowManager (hidden API) → injectInputEvent(MotionEvent)
```

---

## Keyboard layouts

| Layout    | Rows | Notes |
|-----------|------|-------|
| 4-row     | 4    | Alt layer (numbers/symbols) on every key face; tap `alt` to flip |
| 3-row     | 3    | Letters only; cleaner, more room for joystick + trackpad |

Toggle with the **4-row** / **3-row** option in the center bar.

---

## File map

```
app/src/main/
  assets/keyboard.html              — full keyboard UI (Hyle design, interactive)
  kotlin/com/mdhv/horizkeeb/
    HorizKeebService.kt            — IME service + JS bridge
    ShizukuMouseController.kt       — Phase 2 stub
  res/
    xml/method.xml                  — IME subtype declaration
    values/strings.xml
    values/themes.xml
  AndroidManifest.xml
```
