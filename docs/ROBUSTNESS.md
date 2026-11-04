# Clackpad: robustness

## Runtime containment

The keyboard must never crash, hang or corrupt the user's text because an OPTIONAL feature misbehaved. `Containment`
(`Containment.kt`) is the one mechanism: `Containment.guard(feature, fallback) { ... }` runs the block; a throw is logged,
counted, and answered with the fallback. After `Containment.LIMIT` (3) failures the feature's kill switch trips for the rest
of the process and the block is no longer run at all. A restart of the IME process resets every switch.

**Never inside the core typing/commit path.** Commits, deletes, autocorrect application and the InputConnection edits keep
their exceptions, so the crash-recovery handler (lane A) still sees them and nothing is silently dropped or duplicated.
Only the side effects around them (analytics counts, frets, theme, extension tab, thumbnails) are contained.

| Feature (`Containment.Feature`) | What is guarded | Behaviour when it throws | When tripped |
|---|---|---|---|
| `FRETS` | `FretSurface` reload / update / layout / draw / hit tests, and the boards' `fretFeed` / `buildFretLayout` | frets turn off for that surface, the suggestion strip is the surface again | frets never configure again this session |
| `EXTENSION_TAB` | extension nav specs, registry refresh on panel open, building an extension's tab view, running a tab button's action | the panel opens the "coming soon" placeholder / shows "Could not do that" on the tab | extension tabs vanish from the nav |
| `THEME_OVERLAY` | `ThemeApply.overlay` (reads the active pack) | the board is built from the user's plain prefs (default look) | the overlay is skipped, default look |
| `ANALYTICS` | every collector hook: key/backspace meters, field start, hide, lookups, and the engine's word/fix/revert/suggestion/snippet counts (including the language guess that feeds them) | the count is dropped; the commit that triggered it completes normally | no more counts this session |
| `THUMBNAILS` | the GIF and sticker thumbnail loaders' ready callbacks | the placeholder tile stays | loaders answer with placeholders |

Corrupt user data is NOT a feature failure: a GIF/sticker that does not decode just shows its placeholder and does not count
toward the kill switch.

Test proof (each injects a throwing fake): `ContainmentTest`, `ContainmentTypingTest` (typed text identical with a healthy
and a throwing collector, both boards).

### Other runtime guarantees added in round 30 (lane C)

- Backspace deletes one code point, not one UTF-16 unit (`deleteSurroundingTextInCodePoints`, one call, no extra IPC), so a
  4-byte emoji never leaves a lone surrogate. Falls back to the one-unit delete for an editor whose connection refuses it.
- Double-space-to-period is off in verbatim fields (password, e-mail, URL, search filter, code): "pass  word" stays as typed.
- A view taken off screen mid-gesture stops its callbacks: the joystick's 16 ms steering loop and long press, the function
  row's long press. Thumbnail loaders rebuild their executor after a detach/re-attach instead of throwing out of `onDraw`.
- Low storage: the Notes editor keeps the text and shows one calm toast when a save fails (retried on the next flush);
  `NoteStore` removes its scratch file on a failed write (a later `recover()` would otherwise promote the half-file to a
  truncated note); default stickers are copied through a scratch file and only recorded as seeded when every copy landed.
- `TypingFuzzTest`: seeded random events (taps on every key kind, long press, hold-repeat, glide, caret and selection
  moves, field switches across input types incl. null `EditorInfo`, finish/start churn, config changes, Tools Panel
  tokens, chip taps, prefs churn) over the real service rig in both orientations; invariants after each step: nothing
  escaped, caret in bounds, no lone surrogate, no blank chip. Includes a plain-typing oracle and a 20k-event heap check.
