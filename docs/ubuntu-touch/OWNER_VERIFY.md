# Ubuntu Touch owner checklist (nothing here has been run)

Everything below is NEEDS-DEVICE-VALIDATION unless stated. Record results here with the UT version
(20.04 / 24.04-2.x), device model and date. No UT device is on record (OQ-1).

## Before any device
1. Run `.github/workflows/ubuntu-touch.yml` (workflow_dispatch). `core` and `qt-build` repeat commands
   that passed in the authoring container; `click` (Clickable in Docker) has never run. Paste any
   failure verbatim into a new issue.
2. Pick the target framework. `clickable.yaml`/`manifest.json.in` say `ubuntu-sdk-20.04` (Qt 5). If you
   are on 24.04-2.x (Qt 6) the C++ and QML need a port; say so before spending device time.

## On a device with a writable rootfs (route A in docs/ubuntu-touch/ROUTES.md)
3. Build the arm64 click from CI, extract `lib/<triplet>/maliit/plugins/libclackpad-maliit-plugin.so`,
   `share/clackpad/qml`, `share/clackpad/data`.
4. Remount rw, copy to the system paths, restart `maliit-server`. Does the plugin load? Capture
   `journalctl`/maliit-server logs verbatim. If it is rejected, route A is dead on this release.
5. Can the plugin be selected as the active keyboard? How (Settings > Language & Text?) Note exact steps.
6. If it shows: type in the browser and a native app. Check key size on your screen, that the surface
   reserves its area (apps are not covered/shoved wrongly), and that `registerWindow` position is right.
7. Autocorrect: `teh ` -> `the `, `cant ` -> `can’t `, `actaully ` -> `actually `; `lol ` untouched.
   Double space -> `. `. Suggestion strip; glide. Numeric pad in a number/phone field.
8. Return key: sends in a chat field and a search field. Caret move mid-word, then type: no `wI'll`-style corruption
   (Maliit `update()` may not fire on a plain caret move; this is the unverified assumption in KeyboardView.qml).
   Opposite risk: if `update()` fires asynchronously AFTER our own commit (outside the `selfEdit` bracket),
   word tracking resets on every keystroke and autocorrect never triggers. If step 7 shows no corrections, suspect this first.
9. `file://` XHR read of the dictionary works on the device's Qt (else set `QML_XHR_ALLOW_FILE_READ=1`
   or move reading into C++).

## Accounts / decisions (owner)
- NAMES.md row for the click name (plan rule R11); current `clackpad.mdhv` is a placeholder.
- LICENSE (none in repo) before any OpenStore listing; OpenStore account; unconfined-click approval if route C.
- Decide whether to pursue route B (upstream layout) or C (Fcitx5) after step 4's result.
