# app-settings parity log

Scope: the container app (`ios/App/` except `App/Sections/`) and `Sources/ClackpadCore/SettingsModel/`.

Nothing here has been run on a device. The app layer is syntax-checked only (`swiftc -parse`).

The Core model has 35 XCTests, all passing on Linux.

How iOS-impossible settings are shown:
- **Greyed, with a one-line reason:** settings that cannot work on iOS. Every row uses the same reason strings (`SettingsSchema.why*`).
- **Hidden:** Android-internal engine and debug switches.
- **Full Access caption:** settings that need Full Access show the reason until the keyboard reports Full Access.

| Feature | Android source | iOS status | Notes |
|---|---|---|---|
| App root / home | SettingsActivity (home list) | adapted | NavigationStack. Has the band (Customization · Dictionary & Thesaurus · Analytics & Trends), section list, More (Notes, Extensions, games, Dictate, Pro) and a keyboard status card. |
| Settings sections (12) | SettingsActivity.build* | ported | Rendered from `SettingsSchema`, with Android keys, types and defaults. Groups are the Android headers; anchors scroll. |
| Row helpers (carSelect, toggle, sliders, swatches) | SettingsActivity | adapted | Native SwiftUI controls. Swatch rows for colour choices, segmented controls for short choices, menus for long ones. |
| Custom colour (eyedropper) | carSelect(picker=true), proGate | adapted | `ColorPicker`. Custom colours are Pro; preset colours are free. |
| Live preview | docked WebView/native preview | ported | `ClackpadBoardView` with `isPreview = true` at the top of Keys, Appearance and Trackpad. Reloads its config on every pref change. Honours `preview_enabled` and `preview_collapsed`. |
| Preview auto-hide while scrolling | `preview_autohide` | impossible (hidden) | The preview is the first list row and scrolls away by itself. |
| Colour-blind preview | keyboard.html CVD matrices, `color_blind_sim` | ported | CIColorMatrix snapshot overlay on the preview only, never on the keyboard. |
| Settings search with synonyms | searchSettings + SEARCH_INDEX | ported | Same algorithm and index, plus every schema row. Unavailable hits show their reason. |
| Deep links | MainActivity intents | adapted | `clackpad://` (`DeepLinkRoute`). See app-settings-api.md. |
| Guided tour / onboarding | SettingsActivity tour, `tutorial_seen` | adapted | Steps: welcome, size (`key_h` 0.9/1.15/1.4), add the keyboard (iOS steps plus a live status check), Full Access explainer, quick theme with a test field. |
| Enable-keyboard checklist | setup section, IME status | adapted | Reads `AppleKeyboards` and the `kb_seen` / `kb_full_access` prefs. iOS has no public "is my keyboard enabled" API. |
| System pointer (Shizuku) | pointer setup, `tp_click_mode` | impossible | No system pointer on iOS. The click buttons act as Copy / Paste. |
| Quick themes | quickThemePresets | ported | `QuickTheme`, same five presets. |
| Theme packs | ThemeStore / ThemeRegistry | adapted | Lists, imports and deletes `.cptheme` files in AppGroup/themes and sets `theme_active`. Deep validation is left to the theme engine port. |
| Custom grid editor | customGridEditor, KbConfig.validateCustomGrid | ported | Same validation wording. |
| Trackpad row editor | rowEditor | ported | Drag, delete and add. At most 4 tiles each side of the pad. |
| Ctrl / Ctrl+Shift combos | ctrl combo editors | ported | `ctrl_combos` / `ctrl_shift_combos` JSON. |
| Gestures | gesture pickers | ported | The volume action is unavailable: no system volume API for keyboards. |
| Floating keyboard | `float_mode`, `float_preset` | impossible | iOS keyboards are always docked. |
| Ambient glyph light | `ambient_glyph` | impossible | No ambient light sensor API. |
| App profiles, per-app privacy rules, curated presets | `app_profiles`, `app_privacy_rules` | impossible | iOS never tells a keyboard the host app. |
| Keep keyboard open | `perpetual_on` | impossible | iOS decides when the keyboard is shown. |
| Native / fallback engine switches | `native_keyboard`, `force_fallback_keyboard` | impossible (hidden) | Android-only engine choice. |
| Network audit log | `network_audit_log` | impossible (hidden) | No per-request hook in the keyboard process. |
| Chin text, show/hide chin | chin_text, chin_on | ported | Pro-gated as on Android. |
| Chin custom image | pickChinImage | ported | PhotosPicker. Same `url(data:image/jpeg;base64,…)` format. Pro. |
| Chin stickers | addSticker | adapted | Emoji palette adds stickers. Placement is done on the keyboard's chin. |
| Corner radius | cornerRadiusSlider | ported | Auto chip removes the pref. |
| Trackball / pad colour, bezel ring | cursorCoverflow | adapted | Swatches plus ColorPicker instead of coverflow. Marble finishes and custom colours are Pro. |
| Personal dictionary | user_words editor | ported | |
| Never correct | no_correct editor | ported | Goes through `UserCorrections.addNever` / `removeNever`. |
| My corrections | userCorrectionsEditor | ported | `UserCorrections` file store (AppGroup/corrections). Same rejection rules. |
| Learned words (vernacular) | vernacular editor | ported | List, forget one, forget all, export / import JSON (`VernacularStore`). |
| Snippets | snippets editor | ported | |
| Tools nav fixed tabs | nav_fixed_tabs chips | ported | Up to 7. |
| Haptics (global, per action, styles) | Feedback section | ported | Needs Full Access (iOS rule). Style "custom" uses the Workbench haptic. |
| Key sounds | buildSoundTiles, key_sound_custom import | ported | Import from Files, or design one in the Workbench. Custom sounds are Pro. |
| Audio Effects & Haptics Workbench | (external app on Android, "coming soon") | adapted | In-app: click-sound synthesiser (AVAudioEngine preview, WAV saved to AppGroup/sounds) and haptic curve designer (Core Haptics preview, Android waveform JSON, import). Pro. |
| Voice hold mode / in-keyboard dictation | `voice_hold_mode`, ToolsTabVoice | impossible → adapted | Keyboards cannot use the mic. Dictate screen in the app: on-device SFSpeechRecognizer, copy and/or save as a note. |
| My GIFs / My Stickers | GIF and sticker library screens | ported | PhotosPicker and Files into `GifStore` / `StickerStore`. |
| Tenor key, online GIFs | tenor_key, gif_online_enabled | ported | Key stored in the Keychain via `SecretStore`. Online search needs Full Access. |
| AI status | buildAi status line | adapted | Apple Foundation Models status (`AIService.onDeviceModelStatus`) instead of Gemini Nano. |
| AI feature cards | aiFeatureCardsRow | ported | Each card's state line comes from the route actually used (BYO first). Pro badge. |
| Bring your own AI | BYO card, RemoteAi | ported | Provider (auto / OpenAI / Anthropic / Gemini), endpoint, key (Keychain), model, Test (`AIService.testRemote`). Needs Full Access in the keyboard. |
| Nooz model catalogue / downloadable model | models_catalogue.json, localmodel_* | impossible → info only | No .task / GGUF runtime on iOS. The catalogue is shown as information. |
| Translate target, translate as you type | translate_lang, auto_translate | ported | Translate as you type is Pro. |
| Backup & restore | exportConfig / importConfig | ported | fileExporter / fileImporter, `.clackpad.json`, through `SettingsBackup`. Optional "include learned words". A checkpoint is taken before each import. |
| Version history, restore defaults | maybeSnapshotHistory, confirmRestore* | ported | Two checkpoints, once per visit (`ConfigHistory`). |
| Pro purchase | BillingManager (Play Billing) | adapted | StoreKit 2: purchase, restore (`AppStore.sync`), `Transaction.updates`, `pro_unlocked`. A restore miss never clears the flag; a revocation (refund) does. |
| Pro gating | proGate, proLockedRow | ported | Locked rows open the Pro sheet naming the perk. |
| About hero, links | AboutSection, HouseBrand | ported | Version, site, contact, tip jar, terms. |
| Interface language | app_lang | adapted | iOS sets each app's language in Settings › Clackpad › Language. The row opens it. |
| The house | AboutSection suite list (suite.json) | ported | |
| Licences | LicencesActivity, assets/licences | ported | |
| Privacy | docs/privacy.md | adapted | In-app summary rewritten for iOS, plus a link to the full policy. |
| Crash history | CrashHistoryActivity, CrashReport | adapted | MetricKit `MXCrashDiagnostic` payloads stored in AppGroup/crashes. View, delete, email. Nothing is sent automatically. |
| Farewell | FarewellActivity, FarewellPolicy | adapted | Policy ported. Shown on launch when the keyboard disappears from `AppleKeyboards`. Feedback goes through a mailto draft the user must send. |
| Wordbook limits, dictionary landing effect | Advanced | ported | |
