# tools parity log (Android tools panel and tabs to iOS)

Status: ported = same behaviour; adapted = same intent, different mechanism; impossible = iOS does not allow it;
pending = waiting on another agent's API (not an iOS limit).
Nothing here has been run on a device or simulator. Kit code (`ClackpadKit/Tools`, 11 files) was checked with
`swiftc -parse` and reviewed by hand against UIKit; it has not been compiled. The UIKit-free logic in
`ClackpadCore/Tools` has 37 Linux tests (`Tests/ClackpadCoreTests/Tools`), all passing.

| Feature | Android source | iOS status | Notes |
|---|---|---|---|
| Tools panel shell (body + nav + Back pill) | NativeToolsPanel.kt | ported | `ToolsPanelView`; Back calls `onClose` |
| Nav layout: hfixed / hscroll / vscroll, label modes, geometry | ToolsNavLayout.kt, ToolsTypeScale.kt | ported | `NavLayout` (Core, tested); landscape forces the side column |
| Nav tab list rules (pinned, row-shortcut hiding, caps, "More options" target) | ToolsTabs.kt | ported | `ToolsCatalog` (tested); Android ids accepted (`sym`, `vernacular`, `ext:a:b`) via `canonicalId` |
| Nav icons | ToolsIcons.kt | adapted | SF Symbols instead of hand-drawn vector paths (same meaning per tab) |
| Category strips / section chips | ToolsCategoryStrip.kt, SectionTabs.kt | adapted | `ChipBar` (UIButton row); same categories and order |
| Quick recents per tab | QuickRecents | ported | `ToolsRecents`, prefs `quick_recent_<token>`; nothing recorded in private fields |
| Macro recording dot in nav | NativeToolsPanel.kt | ported | `MacroRecorder` observer pulses the dot on "macro" |
| Clipboard history: record, dedupe, cap 20, pin, delete, clear, expiry | ToolsTabClip.kt, ClipStore | adapted | `ClipStore` (tested). iOS: keyboards can only read the pasteboard with Allow Full Access, and only while the keyboard is open, so history is recorded by the controller's `PasteboardWatcher`, not by a system clip listener. File in the App Group |
| Clip sensitivity masking (cards, OTP, tokens) | ClipSensitivity.kt | ported | Luhn / OTP / token rules, tested |
| Clip coverflow, filters, categories | ClipFlowMath.kt | ported | geometry in Core (tested); UIKit `CoverflowView` with VoiceOver custom actions |
| Clip paste | ToolsTabClip.kt | ported | `commitPastedText` |
| Emoji grid, categories, keyword search, recents | ToolsTabEmoji.kt, EmojiCatalog.kt | ported | `EmojiCatalog` (generated from Kotlin), recents pref `clackpad_recent_emoji_v1` |
| Symbols grid and categories | ToolsTabSymbols.kt, SymbolsData.kt | ported | 8 categories, recents token `sym` |
| GIF masonry grid | ToolsTabGif.kt, GifMasonryMath.kt | ported | horizontal masonry from `GifMasonryMath` (tested); cells show a downsampled first frame (ImageIO), only the long-press preview animates, decoded frame by frame |
| Send a GIF | ToolsTabGif.kt (commitContent) | adapted | iOS keyboards cannot insert images. Tap copies the GIF (`com.compuserve.gif`) with `copyToPasteboard(imageData:uti:)` and the user pastes. Needs Allow Full Access; without it the tab says so and links to settings |
| Default GIFs seeding, deleted starters stay deleted | DefaultGifs.kt | ported | `DefaultGifs` (tested), assets from `default_gifs/manifest.json` via `Resources`; seeded off the main thread on first open |
| GIF search by title / keyword | ToolsTabGif.kt | ported | manifest search index |
| GIF import | ToolsTabGif.kt (picker) | adapted | keyboards cannot present a document/photo picker; "Add GIFs" opens the container app (`openApp("gifs")`) |
| Tenor online search (opt-in, own key) | RemoteGif.kt | adapted | `TenorSearch`; off unless enabled with a key; key from `SecretStore` (Keychain) instead of a pref. Network needs Full Access |
| Stickers grid, category chips, favourites, keyword search | ToolsTabStickers.kt, StickerCatalog.kt | ported | `StickerCatalog` (tested); favourites pref `clackpad_favs_sticker`; long-press = favourite / delete |
| Send a sticker | ToolsTabStickers.kt | adapted | copied to the pasteboard as PNG (Full Access), same reason as GIFs |
| Default sticker packs | DefaultStickers.kt | ported | `DefaultStickers` plan/seed (tested) |
| Empty-sticker emoji fallback | ToolsTabStickers.kt | ported | `filterFallbackEmoji` |
| Sticker editor: text/emoji layers, move, scale, rotate, 512 px PNG | StickerEditor.kt, StickerEditorMath.kt | adapted | math ported (tested); Android's corner handles replaced by standard pinch / rotation gestures; text entered with the in-panel mini keyboard (a keyboard cannot type into its own text field) |
| AI rewrite tones, continue writing | ToolsTabAi.kt, AiCardMath.kt, AiCardSpec.kt | adapted | goes through `host.aiRewrite / aiComplete` (on-device model or own key, chosen by the controller). Result previewed, then Insert / Redo / Copy / Discard. Context fix: trailing whitespace kept and the delete count is exact |
| AI glyph / tone art | AiGlyph.kt, AiToneArt.kt | adapted | SF Symbols per tone instead of custom-drawn art |
| Translate (12 languages, remembered target) | ToolsTabAi.kt | ported | pref `translate_lang` |
| AI vernacular guard on results | ToolsTabAi.kt (aiVernacularGuard, isVernAttestedLite) | ported | Grammar tone only: `AiVernacular.guardResult` (Core, tested) runs `VernacularGuard.aiVernacularGuard` over the model's answer with the learned-words store as the attestation check (word count >= 3 summed over languages, or pair >= 3). `AiTab` applies it before showing the result. Not compiled here |
| Text transforms (17 ops, 3 groups) | ToolsTabTransform.kt, TextTransforms.kt | ported | tested; works on the selection, else on the text before the caret (`textDocumentProxy` only exposes nearby context) |
| Macros: record, name, replay, rename, delete | ToolsTabMacro.kt, MacroStore.kt, MacroMath.kt | adapted | store/recorder/math tested; Android pref `macros_v1` migrated. Replay of `moveCursorVert` / `selectExtend` steps is skipped (the iOS proxy cannot move vertically or extend a selection) and the skip count is shown |
| Password / passphrase / PIN generator, strength | ToolsTabPwGen.kt, PasswordGen.kt | ported | word list and strength rules ported and tested; CSPRNG |
| Username generator | PasswordGen.kt (UsernameGen) | ported | seeds from the name before the caret |
| Kind icons | PwGenKindIcons.kt | adapted | SF Symbols |
| Define / thesaurus, did-you-mean, synonym swap, Wordbook record | ToolsTabDefine.kt, NativeDefineSheet.kt | ported | data agent's `DefineLookup` / `DefineMath` / `DictText`; nothing recorded in private fields. The word can be passed with `open(tab:argument:)` |
| Define as a separate sheet | NativeDefineSheet.kt | adapted | shown inside the panel tab (keyboards cannot present sheets over the host app) |
| Jot: save selection / field as a note, clear field, undo | ToolsTabJot.kt | ported | data agent's `JotCapture` / `NoteStore`; blocked in private fields |
| Learned words: list, search, forget, forget all, never-correct | ToolsTabVernacular.kt | ported | typing agent's `VernacularStore` |
| Learned words: pause learning in this app | ToolsTabVernacular.kt | impossible | iOS does not tell a keyboard which app it is typing into, so there is no per-app key |
| Text recovery ledger (60 s / 5 min, memory only) | ToolsTabRecovery.kt, RecoveryHelpers.kt | ported | `RecoveryBuffer` (tested): thresholds, coalescing, field-leave capture, masking. Controller feeds it |
| Recovery card gestures (swipe up restores, down deletes) | ToolsTabRecovery.kt | adapted | Restore / Delete buttons plus tap-to-reveal; same masking text |
| One-handed mode (width, side) | ToolsTabHand.kt | ported | prefs `one_hand_mult` / `one_hand_side` (board reads them) |
| Floating keyboard | ToolsTabFloat.kt | impossible | iOS owns the keyboard window position; tab explains and links to One-handed mode |
| Fn keys: Tab, Del, Home, End | ToolsTabFn.kt, FnKeys.kt | adapted | text / caret moves through the proxy (`FnKeyActions`, tested) |
| Fn keys: Esc, F1-F12, Ins, PgUp, PgDn | ToolsTabFn.kt | impossible | keyboard extensions cannot send key codes; shown disabled with an explanation |
| Handwriting recognition | ToolsTabSign.kt, InkRecognizer.kt (ML Kit Digital Ink) | adapted | Vision `VNRecognizeTextRequest` (.accurate, on device) on the rendered ink, behind `#if canImport(Vision)`; best line typed, alternatives offered as chips |
| Signature | ToolsTabSign.kt | adapted | cropped transparent PNG copied to the pasteboard (Full Access), user pastes |
| Stroke-order view | StrokeOrderView.kt | adapted | live ink drawn with a `CAShapeLayer`; no replay animation |
| Voice typing | ToolsTabVoice.kt | impossible | keyboard extensions cannot use the microphone. Tab explains and opens the app's dictation screen (`openApp("dictate")`); hold-mode pref kept |
| Extension tool tabs (declarative) | ExtensionToolsTab.kt | adapted | `ExtensionToolsTab.install()` lists one nav tab per enabled extension tab from `ExtensionRegistry` (snapshot in the App Group, re-read each time the panel builds its nav); `ToolsPanelView` builds the `ext.<id>.<tab>` body. Text, buttons, rows, list and divider nodes are drawn natively; a bound option shows its value and opens the extension's screen in the app. A tap runs the action through `ActionRunner` with a `KeyboardExtensionEnv`: field text is read only when the template uses it (`ActionRunnerUse`, Core, tested), nothing is read in a private field, success / failure feed the extension's auto-disable counter. Gating: an action that needs the pasteboard (copy, share, `{{clipboard}}`) says it needs Allow Full Access instead of failing silently; share becomes copy (no share sheet in a keyboard); open-link goes through the responder-chain opener; folder writes use the picked folder's bookmark. Not compiled or run here; the folder-bookmark write from the extension process is unverified
| Search handed to the real keyboard: emoji, dictionary, clips, stickers, GIFs, macro name, sticker text | ToolsTabEmoji / Define / Clip / Stickers / Gif / Macro / StickerEditor, ToolsHost.openKeyboardSearch | adapted | `ToolsHost` gained `openKeyboardSearch(kind:tabId:placeholder:initialQuery:callback:)`, `setKeyboardSearchResults(_:)` and `closeKeyboardSearch()` plus `KeyboardSearchCallback` (defaults in a protocol extension answer "no" for hosts with no board). The tabs call it through `ToolsTabBase.openHostSearch`; the board's strip then holds the query and the results row takes the function row's place, and the panel comes back on the same tab when the search ends. The compact in-panel mini keyboard remains as the fallback when the host refuses. Results are text labels (no thumbnail cells on the iOS board; a clip's label is "••••" if sensitive). GIF: only the local source goes to the strip, the online Tenor source keeps the mini keyboard. Macro rename uses the same `.text` search (not on Android). Not run on a device |
| Learned-words search | ToolsTabVernacular.kt | adapted | Android has no keyboard search here either; keeps the in-panel mini keyboard |
| Jot: quick capture on the keyboard | ToolsTabJot.kt (jotStartQuickCapture) | adapted | "Quick jot on the keyboard" button opens a `.jot` search; see controller-parity.md |
| Memory limits | n/a | adapted | only the visible tab exists (created on open, released on switch); thumbnails downsampled (ImageIO) into a 12 MB cache, purged when the Stickers tab hides and when the panel leaves the window; GIFs never decoded all at once |
