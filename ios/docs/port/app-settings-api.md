# app-settings: API notes for other agents

Owner: app-settings. Code: `ios/App/` except `App/Sections/`, plus `Sources/ClackpadCore/SettingsModel/`.

## Pref change signal (app → keyboard)

- The app posts the Darwin notification **`com.asoc.clackpad.prefs`** after every pref write in its process (`AppModel` observes `Prefs.didChange`). This matches `KeyboardController.prefsDarwinName`.
- The app also listens for the same name, so keyboard writes (row order, `kb_seen`, ...) refresh the open Settings screen.
- Writes that bypass `Prefs` also post it: theme files, Keychain secrets (`SecretStore.set`), user corrections and learned-word files.

## Keyboard status (request to controller)

The app works out whether the keyboard is set up from two sources:

1. The `AppleKeyboards` list in `UserDefaults.standard`. This is undocumented but readable. It contains `<app bundle id>.keyboard` once the keyboard is added.
2. Two prefs the keyboard writes, which the app reads:
   - **`kb_seen`** (Int64): epoch milliseconds, written when the keyboard view appears.
   - **`kb_full_access`** (Bool): `hasFullAccess`, written at the same time.

The keyboard can only write these with Full Access, because without it the App Group is not shared. Their absence therefore means "added, but no Full Access" or "never opened". `KeyboardEnablement.state(...)` (Core) combines the two sources.

## Deep links (`clackpad://`)

`DeepLinkRoute.parse` (Core). All of these are covered by tests.

| Link | Opens |
|---|---|
| `settings` | Home |
| `settings/<section>[/<group>]` | Settings section. `<section>` is a `SettingsSection` raw value: `setup`, `keys`, `appearance`, `trackpad`, `gestures`, `typing`, `feedback`, `gifs`, `ai`, `privacy`, `advanced`, `about`. Any of these also works as the host: `clackpad://gifs`. |
| `settings?search=q`, `search?q=` | Settings search |
| `settings/fullaccess`, `fullaccess` | Full Access explainer |
| `settings/recovery` | Privacy › Text recovery |
| `settings/pro`, `pro` | Pro |
| `notes` | Notes |
| `notes/new`, `jot` | Notes, new note |
| `notes/<id>` | Notes, open that note |
| `dictionary[/<word>]`, `define/<word>` | Dictionary |
| `analytics`, `extensions` | Those screens |
| `games`, `games/culture` | Typing game, Culture game |
| `dictate`, `voice` | Dictate. Add `?note=1` to also save the text as a note. |
| `setup`, `onboarding` | Guided setup |
| `house`, `licences`, `privacy`, `crashes`, `workbench` | About sub-screens and the Workbench |

**Hand-off prefs for app-sections.** `NotesHomeView()` and `DictionaryHomeView()` take no arguments, so the app leaves the link's data in a pref. The view should read it on appear and then remove it.

- `dict_pending_lookup` (String): look up this word.
- `notes_pending_new` (Bool): open the editor on a new note.
- `notes_pending_open` (String): open the note with this id.

## Voice (request to controller)

iOS keyboards cannot record audio. The keyboard's Voice tab should call `openApp("dictate")`.

The Dictate screen:
- recognises speech on the device (`requiresOnDeviceRecognition`);
- copies the result to the pasteboard when recording stops;
- saves it as a note when asked (`?note=1`, or the Save button).

## Custom key sound (Workbench / import)

- Files live in `AppGroup.directory(.sounds)`.
- **Workbench sounds:** `workbench_<name>.wav` (16-bit mono PCM, 44.1 kHz) plus a `workbench_<name>.json` `ClickSoundDesign` sidecar.
- **Imported sounds:** `imported_<filename>`.
- The prefs are `key_sound = "custom"` and `key_sound_custom = <file name>`. This is a bare name, not a path; KeySoundService resolves it by `lastPathComponent`.

## Custom haptic

`custom_haptic` holds Android's waveform JSON, with an extra sharpness array:

```json
{"name": "...", "timings": [ms], "amplitudes": [0-255], "sharpness": [0-1]}
```

Any `hap_style_*` pref can be `"custom"`. `HapticCurve.fromAndroidJSON` and `events()` in Core give the Core Haptics form.

## Chin image

Stored the same way as on Android: `chin_bg = "url(data:image/jpeg;base64,...)"`. The image is downscaled so its longest side is at most 1080 px.

## Theme packs

- Installed packs are `AppGroup.directory(.themes)/<id>.cptheme` (ThemeStore's format and extension). At most 32.
- The `theme_active` pref holds the id, or `"default"`.
- The app checks only that the file is JSON with `id` and `name`. Full ThemePack validation belongs to whoever ports ThemeParser.

## Pro

- StoreKit 2 non-consumable `com.asoc.clackpad.pro`. The app writes `pro_unlocked`, which `ProStatus` reads.
- The flag is never cleared when a restore finds nothing. It is cleared when Apple revokes the transaction (refund).

## Core types (SettingsModel)

- `SettingsSchema`, `SettingSpec`, `SettingsSearch`.
- Codecs: `WordListCodec`, `CorrectionRulesCodec`, `CtrlComboCodec`, `RowItemsCodec`, `NavTabsCodec`, `SnippetsCodec`, `CustomGridCodec`, `ChinStickerCodec`, `SettingsEffects`.
- `ConfigHistory`, `FarewellPolicy`, `KeyboardEnablement`, `DeepLinkRoute`.
- `QuickTheme`, `ColorBlindMatrix`, `HexColor`, `ProPerks`, `ModelCatalogueEntry`.
- Workbench: `ClickSoundDesign`, `WavEncoder`, `HapticCurve`.
