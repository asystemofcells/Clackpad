# tools agent API (Sources/ClackpadCore/Tools, Sources/ClackpadKit/Tools)

Kept current by the tools agent. Everything in Core builds and tests on Linux
(`--filter Tools`).

## Kit (UIKit, `#if canImport(UIKit)`)

```swift
public final class ToolsPanelView: UIView {
    public init(host: ToolsHost, prefs: Prefs)
    public static func registerBuiltInTabs()        // idempotent; call once before the first panel
    public func open(tab: String)                    // "clip", "sym"/"symbols", "ext.<id>.<tab>", Android ids OK
    public func open(tab: String, suppressNav: Bool, pinInNav: Bool)
    public func open(tab: String, argument: String?) // e.g. ("define", word): tab adopts ToolsTabArgumentReceiving
    public var onClose: (() -> Void)?                // Back pill / a tab closing the panel
    public func close()
    public private(set) var currentTab: String?
    public var landscape: Bool                       // forces the side column (vscroll), lists every tab
    public var rowShortcutTabs: Set<String>          // tabs the Trackpad Row already reaches (hidden from nav in portrait)
    public var caps: ToolsCatalog.Caps               // privateMode / canRecover / canFloat
    public func reloadConfig()                       // re-read nav prefs (also automatic on Prefs.didChange)
    public func resolveNavTab(_ wanted: String?) -> String   // "More options" target
    public func navTabIds() -> [String]
}
```

Prefs read: `nav_bar_layout` (hfixed|hscroll|vscroll), `nav_label_mode` (both|icon|text),
`nav_fixed_tabs` (CSV, Android ids accepted), `skin_glow`/accent is not read (system tint).

Tabs are registered in `ToolsTabRegistry` with ids: clip, emoji, symbols, gif, ai, xform, macro,
sticker, sticker.edit (sub-view of sticker), voice, sign, pwgen, define, jot, vern, hand, fn,
recover, float. Extension tool tabs (`ext.<extId>.<tabId>`) are not registered yet: `ExtensionToolsTab.install()`
is the hook and leaves `ToolsPanelView.extensionTabs` empty until an iOS `ExtensionRegistry` exists.

Kit files: `ToolsPanelView.swift` (panel + nav), `ToolsUI.swift` (style, buttons, chips, mini keyboard,
notices, `ThumbnailLoader` ImageIO downsampling + 12 MB cache, lazy `GifPlayerView`),
`Tabs/TabBase.swift` (`ToolsTabBase`, `KeyGridView`), `Tabs/ClipTab.swift`, `Tabs/EmojiSymbolsTabs.swift`,
`Tabs/GifTab.swift`, `Tabs/StickersTabs.swift` (Stickers + editor), `Tabs/TextTabs.swift` (AI, Transform,
Macro), `Tabs/UtilityTabs.swift` (PwGen, Voice, Float, Hand, Fn), `Tabs/SignTab.swift`,
`Tabs/DataTabs.swift` (Define, Jot, Vernacular, Recovery, Extension).

Tab-local prefs introduced on iOS: `sign_mode` (hand|sig).
Tabs never type into a text field of their own (impossible in a keyboard); search / naming uses the
in-panel `MiniKeyboardView`.

## Core

| API | Notes |
|---|---|
| `ClipStore.shared.record(text:isPrivate:)` | controller calls on pasteboard change; trims, dedupes (keeps pin), cap 20, skips private |
| `ClipStore.shared.list() / pin(id:pinned:revealed:) / delete(id:) / clear() / reload()` | expiry from pref `clip_expiry` (off/1h/24h/7d), pinned never expire; file `AppGroup.directory(.clips)/history.json` |
| `ClipSensitivity.isSensitive(_:)`, `ClipFlowMath` | card/OTP/token masking; categories; coverflow geometry |
| `MacroStore.shared` (`list/get/save/delete/rename`) | `AppGroup.directory(.macros)/macros.json`; imports Android pref `macros_v1` once |
| `MacroRecorder.shared` (`start/record(_:_:)/stop/discard`, `recording`, `addObserver`) | **controller**: call `MacroRecorder.shared.record("commitText", .string(ch))` per typed key, `record("deleteBack")`, `record("moveCursor", .int(n))`; never for pastes |
| `MacroMath.play(_:host:)` | iOS: typeKey→commit, deleteForward→caret+delete, vertical/select steps skipped |
| `GifStore.shared` (`list/url/data/add(data:suggestedName:)/delete/search/seedDefaultsIfNeeded`) | `AppGroup.directory(.gifs)`; bundled `default_gifs/` seeded once, deleted starters stay deleted (pref `default_gifs_deleted`) |
| `TenorSearch` | opt-in (`gif_online_enabled` + `tenor_key`), no request otherwise |
| `StickerStore.shared` (`list/url/data/add(pngData:)/delete/favourites/toggleFavourite/seedDefaultsIfNeeded`) | `AppGroup.directory(.stickers)`; favs pref `clackpad_favs_sticker` |
| `TextTransforms.apply(id, text)` / `.all` / `.groups` | 17 ops |
| `PasswordGen(random:)`, `PwOptions`, `PwStrength`, `UsernameGen` | |
| `RecoveryBuffer.shared` | **controller**: `refresh(prefs:)` + `setScope("", isPrivate:)` on field start, `noteAuthored(text)` for typed (not pasted) text, `noteBackwardLoss(n)`, `noteSelectionLoss(sel)`, `clearAuthored()` on external caret move / paste, `captureFieldLeave()` on field end. Pref `recovery_window` (off/60s/5m). Memory only |
| `EmojiCatalog`, `SymbolsData`, `ToolsRecents` | recents prefs `clackpad_recent_emoji_v1`, `quick_recent_<token>` |
| `ToolsCatalog` | tab specs, Android→iOS id mapping (`canonicalId`), `tabForToken`, nav list rules; `NavLayout` geometry |
| `AiTabLogic`, `FnKeyActions`, `OneHandPrefs`, `VoicePrefs`, `InkStrokes`, `MiniKeyboard` | small helpers |

## What the tools panel expects from the controller (`ToolsHost`)

* `copyToPasteboard(imageData:uti:)` returns false without Full Access; tabs then explain.
* `openApp("dictate")` (Voice), `openApp("notes")`, `openApp("settings/ai")`, `openApp("gifs")`,
  `openApp("stickers")`, `openApp("extensions/<id>")`.
* `openTab("sticker.edit")` works like any tab id (the panel handles it locally too).
* Further `openApp` paths used: `settings/fullaccess`, `settings/recovery`, `notes/<noteId>`.
* `SecretStore.get("tenor_key")` (Kit/Services) supplies the Tenor key; `aiSupported()` gates the AI tab.
* Data/typing APIs used: `DefineLookup` / `DefineMath` / `DictText` (Define), `JotCapture` / `NoteStore` (Jot),
  `VernacularStore.list/forget/forgetAll` (Vernacular), board's `FnKeys.keys` (Fn).
