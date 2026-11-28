# Keymap format: layers (`clackpad-keymap/1`)

A keymap is an ordered list of **layers**; each layer is a grid of **key actions**. It is what the web Studio's Layers tab edits
and what the keyboard renders and runs. One JSON file, plain text, on-device, no telemetry.

```json
{
  "schema": "clackpad-keymap/1",
  "name": "My layout",
  "layers": [
    { "id": "base", "name": "Base", "rows": null },
    { "id": "fn", "name": "Fn", "rows": [
        ["1","2","3","4","5","6","7","8","9","0"],
        ["!","@","#","$","%","^","&","*","(",")"],
        ["trans","trans","trans","trans","trans","trans","trans","trans","tg:fn","bksp"]
    ] }
  ]
}
```

## Layers

- 1 to 8 layers. `id` is `[a-z][a-z0-9_-]{0,15}`, unique. `name` is optional (24 characters).
- The **first layer is home**: what the board shows when nothing is active. `rows: null` there means *the live board*: today's
  `layout` + `layout_geometry` + `custom_grid`, untouched. Every existing user is therefore unaffected until they opt in. Only the home
  layer may be `null`; every other layer has rows.
- `rows` is 1 to 8 rows of 1 to 12 cells. Rows may be ragged; a short row leaves its trailing cells empty. The grid is divided evenly
  over the same area the three letter rows use (the way a custom grid is).
- If the home layer has explicit rows, it must hold each letter A-Z **exactly once** (so glide, autocorrect and the dictionary keep
  working). Other layers have no such rule.

## Cells

Every cell is a string.

| Cell | Meaning |
|---|---|
| `""` | no key in this slot |
| `none` | a key that does nothing |
| `trans` | whatever the **home** layer has at the same row and column (blank on the home layer itself, or when home is the live board) |
| `A`..`Z` | a letter key: follows Shift/caps like a base-board letter |
| any other single character | typed literally: `1`, `!`, `é`, an emoji. Not controls, spaces or zero-width characters |
| `space` `bksp` `enter` `shift` `tools` `sym` `ctrl` `alt` | the board's own action of that name. Adjacent `space` cells in a row make one wide bar |
| `comma` `period` `question` `exclaim` `apostrophe` `colon` `semicolon` `hyphen` `at` `hash` | the punctuation key of that name |
| `mo:ID` | layer `ID` **while held** |
| `tg:ID` | toggle layer `ID` on or off |
| `to:ID` | switch to layer `ID` and stay |
| `osl:ID` | layer `ID` for the **next key only** |

**Compatibility rule (keeps old apps safe).** A cell shaped `prefix:rest` (prefix 2 to 6 lower-case letters, at most 64 characters, no
spaces or control characters) whose prefix is not `mo`, `tg`, `to` or `osl` is a **future cell kind** (chords, tap/hold, snippet, macro or
extension actions are reserved for later `/1` additions). A build that does not know it keeps the cell **verbatim** in the canonical text,
draws it as an inert key, and counts it as `unknown`, not as a repair. So a newer file imported and re-exported by an older app loses
nothing. A malformed `mo:`/`tg:`/`to:`/`osl:` is still a bad cell and is blanked.

## Repairs and errors

**Unknown keys are kept.** Keys this build does not know, at the top level and on a layer, are kept after the known keys, in the order they
came, as long as each is safe: a plain key name (`[A-Za-z_][A-Za-z0-9_-]{0,31}`), at most 16 per object, a value of at most 4096 characters
written, 6 levels deep, made of null, booleans, strings, whole numbers, arrays, and objects whose keys are not integer-like (JavaScript
would reorder those). Anything else is dropped and counted as `dropped`. The 32768-character total still applies.

A bad **cell** (unknown word, a layer that does not exist, `mo:`/`osl:`/`to:` of its own layer, a non-string) is never fatal: it becomes
`""` and is counted. A bad **structure** is an error and the keymap is not used (the keyboard keeps the live board): `too_large`
(over 32768 characters), `not_json`, `schema`, `name`, `layers_count`, `layer_shape`, `layer_id`, `layer_dup`, `layer_name`,
`rows_required`, `rows_shape`, `base_letters_dup`, `base_letters_missing`, `no_exit`.

**No way out is an error.** A layer reached by `to:` or `tg:` stays until left, so it must contain a `to:` (to any other layer) or a
`tg:` of itself. `mo:` and `osl:` return by themselves and need none. The app also returns to the home layer whenever the keyboard is
hidden or a new field starts, so a keymap can never strand someone on a layer.

## Where it lives

- Pref `keymap_v1` (string: the canonical JSON) and `keymap_on` (boolean, default off). Both travel in the normal settings export,
  `{"clackpad_config":1,"prefs":{"keymap_v1":{"t":"S","v":"…"}}}`, and are validated on read.
- A standalone file, `*.cpkeymap.json`, for sharing one layout without a whole settings export. It is exactly the JSON above.
- The canonical text is compact, fixed key order, empty names omitted, every cell a string. Parsing it again changes nothing.

## In the app

Settings > Keys & Layout > **Layers keymap** switches it on. The keymap arrives with a settings import, or as a standalone `.cpkeymap.json`
through the same Import picker (stored canonical and switched on). Layers work in portrait and in landscape.
The app returns to the home layer when the keyboard is hidden, on a new field and when settings change. Glide typing is off on a non-home
layer. A screen reader's click on a `mo:` key acts as a one-shot layer, since a click cannot hold.

**Landscape.** The same grid is split at the column midpoint into the left and right key clusters either side of the trackpad (an odd
column count keeps the extra column on the left). A layer of more than **4 rows or 12 columns** does not fit there and the live landscape
board stays (the board also leaves such a layer at once, so nobody is stranded on it); so does a home layer that is the live board
(`rows: null`), exactly as in portrait. Landscape has no symbols layer, so a `sym` cell is an inert key; `shift`, `ctrl` and `alt` drive the
board's own shift and one-shot ctrl/alt, and `tools` opens the Tools Panel. The katli key style keeps its own lattice in both orientations.
Rotating returns to the home layer.

## Code and tests

- `clackpad/app/.../KeymapModel.kt`: the Android-free reference (parse, validate, canonicalize, `resolve`).
- `web-config/shared/keymap.js`: the web twin.
- `clackpad/keymap-spec/fixtures/cases.json`: shared cases with the exact expected result. Run by `tests/keymap.test.js` and
  `KeymapModelTest.kt`. **Change a rule in both files and the fixtures in one commit.**
- `clackpad/keymap-spec/clackpad-keymap.schema.json`: structure only, for editors.
