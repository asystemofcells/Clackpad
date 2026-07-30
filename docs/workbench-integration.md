# Clackpad ⟷ Haptics + Audio Workbench Integration

Reference for the Pro-perk hand-off between Clackpad and the standalone
**Haptics + Audio Workbench** app (`dev.hnm.workbench.android`). Keep in sync
with `WorkbenchHandoff.kt`, `ClackpadHapticStore.kt`, and the
`SettingsActivity`/`HorizKeebService` code it describes.

## What this is and why

The Pro perks card in `SettingsActivity.buildProSection` (~line 1447)
promises: *"Design and use your own key sound effects and haptics with the
Audio Effects and Haptics Workbench."* This is that plumbing — open the
Workbench pre-seeded for a feedback role, get a custom vibration pattern back,
no file picker needed for the common case.

## Launch contract: Clackpad → Workbench

`launchHapticsWorkbench(role)` (~line 2610) fires an **explicit-component**
intent — never an implicit action match, so no `<queries>` entry is needed:

```kotlin
Intent(WorkbenchHandoff.ACTION_DESIGN_HAPTIC).apply {
    component = ComponentName(WorkbenchHandoff.PACKAGE, WorkbenchHandoff.ACTIVITY_CLASS)
    putExtra(WorkbenchHandoff.EXTRA_ROLE, role)
    putExtra(WorkbenchHandoff.EXTRA_SOURCE, packageName)
}
```

- `PACKAGE` / `ACTIVITY_CLASS` = `dev.hnm.workbench.android` /
  `...WorkbenchActivity`.
- `EXTRA_ROLE` is one of `"key" | "del" | "action" | "suggest" | "swipe"` —
  exactly `HorizKeebService.vibrate(type)`'s vocabulary
  (`WorkbenchHandoff.VALID_ROLES`). No richer taxonomy is invented.
- Launched via `startActivityForResult(REQ_HAPTIC_WORKBENCH = 4808)`, next to
  the existing `REQ_*` block (~line 2584).
- Guarded by `SDK_INT >= 31` (toast if older); `ActivityNotFoundException` is
  caught if the Workbench isn't installed — no `resolveActivity()` pre-check.

Literal strings live in `WorkbenchHandoff.kt`, mirrored byte-for-byte in the
Workbench's own repo — no shared module, so this file is the source of truth
here.

## Receiving a pattern back

MIME type `application/vnd.clackpad.haptic+json` — deliberately distinct from
`application/json` (the whole-settings-backup type) so the two never collide
in `handleIncomingIntent` (~line 155).

Two delivery paths, both landing in `importHapticJson` (~line 2805):

1. **Round trip** — `onActivityResult`'s `REQ_HAPTIC_WORKBENCH` case reads the
   JSON as a plain string extra (`EXTRA_RESULT_JSON`), no file involved.
2. **Standalone hand-off** — `ACTION_SEND`/`ACTION_VIEW` with the MIME type
   above, routed through `handleIncomingIntent`/`onNewIntent`.

The JSON is validated (`format`, `version == 1`, `role` in the valid set,
non-empty `render.timings`/`render.amplitudes`) and persisted **raw**, keyed
by role, in `ClackpadHapticStore` — written into the same `clackpad_prefs`
SharedPreferences file as everything else, under `custom_haptic_json_<role>`,
riding along free with existing backup/restore. An in-memory cache keeps the
hot path off disk.

`HorizKeebService.vibrate(type)` (~line 516) checks the store first: if a
pattern exists for that role, its `render.timings`/`render.amplitudes`
(native `0..255` scale, no conversion) go straight into
`VibrationEffect.createWaveform`, amplitude-scaled by the existing intensity
slider. No stored pattern → unchanged `createOneShot` formula, evaluated after
the same `vibrate_on`/`lvl <= 0` checks as today.

## Privacy / network posture

No network call exists anywhere in this feature. Every path above is a local
`Intent` (explicit component or MIME-matched) or a Binder string extra. The
payload is haptic waveform parameters and provenance only — never typed text,
clipboard contents, or anything from Clackpad's AI features — consistent with
SCOPE.md's "no data collected, no data shared" constraint and
`docs/privacy.md`. Neither doc's claims change.

## Status

Implemented: `WorkbenchHandoff.kt`, `ClackpadHapticStore.kt`, the
`SettingsActivity`/`HorizKeebService` changes, and the manifest
intent-filters. **Not yet verified:** Android compilation and on-device
haptic playback — no SDK or device was available in the environment this was
built in. Build and test on a real Android 12+ device before shipping.

A step-by-step on-device checklist (launch, round trip, playback comparison,
fallback behavior, a regression sweep, and how to reach the roles/paths that
have no UI entry point yet) lives in the Workbench repo at
`docs/CLACKPAD_MANUAL_TEST_PLAN.md` (`mbaliga/hnm_playground`) — it covers
both apps together, so it's kept there rather than duplicated here.
