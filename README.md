# Clackpad

> **Constellation** · `state: active` · public · [registry: `Personal-Tracker/CONSTELLATION.md`](https://github.com/mbaliga/Personal-Tracker/blob/main/CONSTELLATION.md)
> "Clackpad" — tactile split-QWERTY Android IME (WebView + Kotlin), trackpad + on-device ML + haptics. Package `com.clackpad.ime`. **Own design language (unique landing screen) — no Hyle dependency.**

A tactile, physical-style split QWERTY keyboard for Android — metallic keycaps,
a signature prediction "fret" strip, an optional joystick and an optical
trackpad/trackball, implemented as an Android `InputMethodService` backed by a
WebView.

The Android IME app lives in [`bb-keyboard/`](bb-keyboard/) — see its
[README](bb-keyboard/README.md) for architecture and build instructions.

## Do not touch

- **Signed-release / Play Billing config** once set — don't churn it.
- Privacy-policy target **`mdhv.xyz/clackpad/privacy`**.
- Release signing reads env vars (`CLACKPAD_KEYSTORE_*`) — never commit release secrets. (The committed `clackpad-debug.keystore` is debug-only.)
- Own design language — do **not** migrate to Hyle.
