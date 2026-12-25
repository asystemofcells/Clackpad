import Foundation

// Declarative settings schema: one table drives the container app's Settings UI, its
// search index, defaults/ranges, Pro gating and the iOS availability of every option.
// Ported from SettingsActivity.kt's section builders (buildSetup ... buildAbout), with
// pref keys, types, defaults and slider ranges taken verbatim from SettingsActivity.kt,
// KbConfig.kt and PrefTypes.kt (RANGES).

/// The twelve Settings sections of the Android app (SettingsActivity.SECTIONS), same ids.
public enum SettingsSection: String, CaseIterable, Sendable {
    case setup, keys, appearance, trackpad, gestures, typing, feedback, gifs, ai, privacy, advanced, about

    public var title: String {
        switch self {
        case .setup: return "Get Set up"
        case .keys: return "Keys & Layout"
        case .appearance: return "Appearance"
        case .trackpad: return "Trackpad"
        case .gestures: return "Gestures"
        case .typing: return "Typing"
        case .feedback: return "Feedback"
        case .gifs: return "GIFs and Stickers"
        case .ai: return "AI"
        case .privacy: return "Privacy"
        case .advanced: return "Advanced"
        case .about: return "About"
        }
    }

    /// SF Symbol for the home list (Android used its own ic_* drawables).
    public var symbol: String {
        switch self {
        case .setup: return "checklist"
        case .keys: return "keyboard"
        case .appearance: return "paintpalette"
        case .trackpad: return "rectangle.and.hand.point.up.left"
        case .gestures: return "hand.draw"
        case .typing: return "character.cursor.ibeam"
        case .feedback: return "waveform"
        case .gifs: return "photo.on.rectangle"
        case .ai: return "sparkles"
        case .privacy: return "lock.shield"
        case .advanced: return "gearshape.2"
        case .about: return "info.circle"
        }
    }

    /// Sections whose top shows the live keyboard preview.
    public var showsPreview: Bool { self == .keys || self == .appearance || self == .trackpad }
}

/// One choice of a picker. `swatch` is a `#RRGGBB` colour for colour pickers.
public struct SettingOption: Equatable, Sendable {
    public let value: String
    public let label: String
    public let swatch: String?
    public let symbol: String?
    public init(_ value: String, _ label: String, swatch: String? = nil, symbol: String? = nil) {
        self.value = value; self.label = label; self.swatch = swatch; self.symbol = symbol
    }
}

/// What kind of control a setting is, with its Android default.
public enum SettingKind: Equatable, Sendable {
    case toggle(Bool)
    /// String pref with fixed options. `customColour`: an extra "custom colour" choice
    /// (Android's eyedropper segment, a Pro perk) that stores any `#RRGGBB`.
    case choice(String, [SettingOption], customColour: Bool)
    /// Boolean pref shown as a two-way picker (Android carSelect(boolKey = true)).
    case boolChoice(Bool, falseLabel: String, trueLabel: String)
    case intSlider(Int, min: Int, max: Int, step: Int, unit: String?)
    case floatSlider(Double, min: Double, max: Double, step: Double)
    case text(String, placeholder: String, multiline: Bool)
    /// A bespoke editor or row the app renders by id (row editor, custom grid, BYO card, ...).
    case custom(String)
    /// A navigation link / action button by id.
    case link(String)
}

/// Whether the iOS keyboard can honour a setting.
public enum SettingAvailability: Equatable, Sendable {
    case available
    /// Works only once the user grants Full Access (shared settings, haptics, network...).
    case needsFullAccess(String)
    /// Shown greyed out with a one-line reason: an iOS rule makes it impossible.
    case unavailable(String)
    /// Not shown at all on iOS (Android-internal engine/debug options).
    case hidden(String)

    public var isShown: Bool { if case .hidden = self { return false }; return true }
    public var isUsable: Bool {
        switch self { case .available, .needsFullAccess: return true; default: return false }
    }
    public var reason: String? {
        switch self {
        case .available: return nil
        case .needsFullAccess(let r), .unavailable(let r), .hidden(let r): return r
        }
    }
}

/// Pro gating (FEATURES.md §15). `customColour`: free presets, the custom-colour choice is Pro.
public enum SettingPro: Equatable, Sendable {
    case free
    case pro(String)          // the whole control is Pro; the string is the perk name for the upsell
    case customColour
}

/// When a setting is visible (Android shows/hides rows on other prefs' values).
public indirect enum SettingCondition: Equatable, Sendable {
    case always
    case stringIs(String, [String], def: String)
    case stringIsNot(String, [String], def: String)
    case boolIs(String, Bool, def: Bool)
    case all([SettingCondition])

    public func holds(_ p: Prefs) -> Bool {
        switch self {
        case .always: return true
        case let .stringIs(k, vs, def): return vs.contains(p.string(k, def))
        case let .stringIsNot(k, vs, def): return !vs.contains(p.string(k, def))
        case let .boolIs(k, v, def): return p.bool(k, def) == v
        case let .all(cs): return cs.allSatisfy { $0.holds(p) }
        }
    }
}

/// One setting (or one bespoke row) in a section.
public struct SettingSpec: Equatable, Sendable {
    /// Stable id: the pref key for plain prefs, `"<editor>"` for custom rows.
    public let id: String
    /// The Android pref key, nil for rows that are not a single pref.
    public let key: String?
    public let section: SettingsSection
    /// Group header the row sits under (Android sectionHeader text); also the search anchor.
    public let group: String?
    public let title: String
    public let synonyms: String
    public let kind: SettingKind
    public let availability: SettingAvailability
    public let pro: SettingPro
    public let visibleWhen: SettingCondition
    /// The rare (i) help text kept by the Android help diet (docs/SETTINGS_HELP_AUDIT.md).
    public let info: String?

    public init(_ id: String, key: String?, _ section: SettingsSection, group: String?, _ title: String,
                _ kind: SettingKind, synonyms: String = "", availability: SettingAvailability = .available,
                pro: SettingPro = .free, visibleWhen: SettingCondition = .always, info: String? = nil) {
        self.id = id; self.key = key; self.section = section; self.group = group; self.title = title
        self.kind = kind; self.synonyms = synonyms; self.availability = availability; self.pro = pro
        self.visibleWhen = visibleWhen; self.info = info
    }

    /// Slider bounds, for clamping imported values (PrefTypes.RANGES).
    public var range: ClosedRange<Double>? {
        switch kind {
        case let .intSlider(_, min, max, _, _): return Double(min)...Double(max)
        case let .floatSlider(_, min, max, _): return min...max
        default: return nil
        }
    }
}

public enum SettingsSchema {
    // MARK: - Shared constants (KbConfig.kt)

    /// KbConfig.NO_FRET_STYLES: styles without fret bars (row gap slider instead of fret height).
    public static let noFretStyles = ["candy", "jelly", "jellybean", "blocky", "holo", "stone", "chalk", "slate", "katli"]
    /// KbConfig.KEY_STYLES with SettingsActivity.keyShapeCards labels, in picker order.
    public static let keyStyles: [SettingOption] = [
        .init("soft", "Soft"), .init("sharp", "Sharp"), .init("angled", "Angled"), .init("candy", "Candy"),
        .init("jelly", "Jelly"), .init("holo", "Holo"), .init("stone", "Stone"), .init("chalk", "Chalk"),
        .init("slate", "Slate"), .init("katli", "Katli"),
    ]
    /// SettingsActivity.GESTURE_ACTIONS minus "volume" (iOS keyboards cannot change system volume).
    public static let gestureActions: [SettingOption] = [
        .init("none", "Off"), .init("wordjump", "Word jump"), .init("undo", "Undo"), .init("redo", "Redo"),
        .init("copy", "Copy"), .init("paste", "Paste"), .init("selectall", "Select all"),
        .init("hidekb", "Hide keyboard"), .init("emoji", "Emoji"), .init("tools", "Tools panel"),
        .init("onehand", "One-handed"),
    ]
    /// Android's GESTURE_ACTIONS value iOS cannot perform.
    public static let unavailableGestureActions: [String: String] = ["volume": "Volume (not possible on iOS)"]

    /// Trackball precision bloom defaults (TrackpadMath.BLOOM_SCALE_KEYBOARD / _PAD).
    public static let bloomScaleKeyboard = 2.4
    public static let bloomScalePad = 3.2

    /// Quick-pull reveal default by colourway (SettingsActivity.buildAppearance / KbConfig).
    public static func quickPullDefault(colorway: String) -> String {
        switch colorway { case "black": return "smoke"; case "silver": return "fog"; default: return "glow" }
    }

    /// The Android default for `key`, resolving the few defaults that depend on other prefs.
    public static func effectiveDefault(_ spec: SettingSpec, prefs: Prefs) -> Any? {
        switch spec.key {
        case "quick_pull_fx": return quickPullDefault(colorway: prefs.string("colorway", "black"))
        case "pad_bloom_size":
            return prefs.string("pad_bloom", "keyboard") == "pad" ? bloomScalePad : bloomScaleKeyboard
        default: break
        }
        switch spec.kind {
        case .toggle(let b): return b
        case .choice(let s, _, _): return s
        case .boolChoice(let b, _, _): return b
        case .intSlider(let i, _, _, _, _): return i
        case .floatSlider(let d, _, _, _): return d
        case .text(let s, _, _): return s
        case .custom, .link: return nil
        }
    }

    // MARK: - Reasons (one line each; the parity file lists them)

    public static let whyNoHostApp = "iOS never tells a keyboard which app it is typing in."
    public static let whyNoPointer = "iOS has no way for a keyboard to drive a system pointer or inject clicks."
    public static let whyDocked = "iOS keyboards always sit docked at the bottom of the screen."
    public static let whyNoKeepOpen = "iOS alone decides when a keyboard is shown or hidden."
    public static let whyNoLightSensor = "iOS gives apps no ambient-light sensor reading."
    public static let whyNoMic = "iOS does not let keyboards use the microphone; Voice opens Clackpad's Dictate screen instead."
    public static let whyNoLocalModel = "iOS ships no runtime for downloaded .task / GGUF models; Apple's on-device model is used where available."
    public static let whyAndroidEngine = "Android-only engine switch: the iOS keyboard is always the native one."
    public static let fullAccess = "Needs Full Access for the keyboard to read it."

    // MARK: - Common option lists

    static let glowSwatches: [SettingOption] = [
        .init("", "Follow Glow", swatch: "#8E7BFF"), .init("#f2f2f2", "White", swatch: "#F2F2F2"),
        .init("#FFA43D", "Amber", swatch: "#FFA43D"), .init("#36C58F", "Green", swatch: "#36C58F"),
        .init("#FF7AB6", "Pink", swatch: "#FF7AB6"),
    ]
    static let glyphEffects: [SettingOption] = [
        .init("none", "None"), .init("glow", "Glow"), .init("gradient", "Gradient"),
        .init("shimmer", "Shimmer"), .init("shift", "Colour Shift"),
    ]
    /// Second-language choices (SettingsActivity.langChips): value, name.
    public static let secondLanguages: [SettingOption] = [
        .init("off", "English only"), .init("hi", "Hindi"), .init("es", "Spanish"), .init("fr", "French"),
        .init("de", "German"), .init("it", "Italian"), .init("pt", "Portuguese"), .init("nl", "Dutch"),
        .init("pl", "Polish"), .init("tr", "Turkish"), .init("id", "Indonesian"), .init("ro", "Romanian"),
        .init("tl", "Tagalog"), .init("ta", "Tamil"), .init("ml", "Malayalam"), .init("ja", "Japanese"),
        .init("ko", "Korean"), .init("zh", "Chinese"),
    ]
    /// Translation targets (SettingsActivity.translateLangChips).
    public static let translateLanguages: [SettingOption] = [
        .init("en", "English"), .init("hi", "Hindi"), .init("es", "Spanish"), .init("fr", "French"),
        .init("de", "German"), .init("it", "Italian"), .init("pt", "Portuguese"), .init("nl", "Dutch"),
        .init("pl", "Polish"), .init("tr", "Turkish"), .init("id", "Indonesian"), .init("ro", "Romanian"),
    ]
    /// Haptic styles (SettingsActivity.buildHapticTiles / hapStyleChips).
    public static let hapticStyles: [SettingOption] = [
        .init("auto", "Auto"), .init("click", "Click"), .init("tick", "Tick"), .init("double", "Double"),
        .init("heavy", "Heavy"), .init("soft", "Soft"),
    ]
    /// Key sounds (SettingsActivity.buildSoundTiles). "custom" is Pro.
    public static let keySounds: [SettingOption] = [
        .init("off", "Silent"), .init("thock", "Thock"), .init("click", "Clicky"), .init("type", "Typewriter"),
        .init("soft", "Soft"), .init("clack", "Clack"), .init("tick", "Tick"), .init("system", "System"),
        .init("custom", "Custom"),
    ]

    // MARK: - The table

    public static let all: [SettingSpec] = setup + keys + appearance + trackpad + gestures + typing
        + feedback + gifs + ai + privacy + advanced + about

    public static func specs(in section: SettingsSection) -> [SettingSpec] { all.filter { $0.section == section } }
    public static func spec(_ id: String) -> SettingSpec? { all.first { $0.id == id } }
    public static func spec(forKey key: String) -> SettingSpec? { all.first { $0.key == key } }

    static let setup: [SettingSpec] = [
        SettingSpec("enableKeyboard", key: nil, .setup, group: "Setup", "Enable the keyboard", .custom("setupChecklist"),
                    synonyms: "activate turn on select input method install start add keyboard full access"),
        SettingSpec("pointerSetup", key: nil, .setup, group: "Setup", "Enable system pointer", .custom("none"),
                    synonyms: "shizuku mouse pointer", availability: .unavailable(whyNoPointer)),
        SettingSpec("replayTour", key: nil, .setup, group: "Setup", "Replay the guided setup", .link("onboarding"),
                    synonyms: "tour tutorial guide onboarding"),
        SettingSpec("microslopSetup", key: "microslop", .setup, group: "Setup", "Microslop mode (Microsoft → Microslop)", .toggle(true)),
        SettingSpec("quickTheme", key: nil, .setup, group: "Make it yours", "Quick theme", .custom("quickTheme"),
                    synonyms: "theme colour color style look skin preset"),
    ]

    static let keys: [SettingSpec] = [
        SettingSpec("key_h", key: "key_h", .keys, group: nil, "Key Height", .floatSlider(1.2, min: 0.6, max: 2.0, step: 0.05),
                    synonyms: "size tall rows bigger keys"),
        SettingSpec("row_gap", key: "row_gap", .keys, group: nil, "Row Spacing", .intSlider(8, min: 0, max: 60, step: 1, unit: nil),
                    visibleWhen: .stringIs("key_style", noFretStyles, def: "soft")),
        SettingSpec("fret_h", key: "fret_h", .keys, group: nil, "Fret Bar Height", .intSlider(28, min: 12, max: 80, step: 1, unit: nil),
                    visibleWhen: .stringIsNot("key_style", noFretStyles, def: "soft")),
        SettingSpec("reduced_motion_keys", key: "reduced_motion", .keys, group: "Accessibility", "Reduce motion", .toggle(false),
                    synonyms: "accessibility animation off calm still vestibular motion sensitive"),
        SettingSpec("auto_battery_reduced_motion", key: "auto_battery_reduced_motion", .keys, group: "Accessibility",
                    "Auto-reduce motion in Low Power Mode", .toggle(true),
                    synonyms: "battery saver power saving low power",
                    info: "Applies Reduce motion whenever Low Power Mode is on. Turn this off to keep full animations regardless."),
        SettingSpec("layout", key: "layout", .keys, group: "Keyboard Layout", "Keyboard Layout", .choice("qwerty", [
            .init("qwerty", "QWERTY"), .init("qwertz", "QWERTZ"), .init("azerty", "AZERTY"),
            .init("dvorak", "Dvorak"), .init("colemak", "Colemak")], customColour: false),
                    synonyms: "qwerty qwertz azerty dvorak colemak german french letters arrangement"),
        SettingSpec("layout_geometry", key: "layout_geometry", .keys, group: "Grid Geometry", "Grid Geometry", .choice("staggered", [
            .init("staggered", "Staggered"), .init("ortho", "Ortholinear"), .init("custom", "Custom Grid")], customColour: false),
                    synonyms: "staggered ortholinear planck"),
        SettingSpec("custom_grid", key: "custom_grid", .keys, group: "Custom Grid", "Custom Grid", .custom("customGrid"),
                    synonyms: "custom grid rows columns key positions move swap space enter backspace shift",
                    info: "Every letter must be placed exactly once, or the board falls back to Staggered. Space, Enter, Backspace and Shift are movable too; any you leave out go to their default spot."),
        SettingSpec("keymap_on", key: "keymap_on", .keys, group: nil, "Layers keymap", .toggle(false), synonyms: "layers keymap qmk"),
        SettingSpec("caps_on_keys", key: "caps_on_keys", .keys, group: nil, "Uppercase keycaps", .toggle(true)),
        SettingSpec("enter_action", key: "enter_action", .keys, group: "Action / Enter Key", "Action / Enter Key", .choice("auto", [
            .init("auto", "Auto"), .init("search", "Search", symbol: "magnifyingglass"), .init("go", "Go"),
            .init("send", "Send", symbol: "paperplane"), .init("return", "Return", symbol: "return")], customColour: false),
                    synonyms: "return enter send go search done"),
        SettingSpec("rails_on", key: "rails_on", .keys, group: "Extra Rows & Rails", "Side rails", .toggle(false),
                    synonyms: "number row punctuation adaptive side rails layout keys extra"),
        SettingSpec("sym_row", key: "sym_row", .keys, group: "Extra Rows & Rails", "Numbers row", .toggle(false)),
        SettingSpec("punc_row", key: "punc_row", .keys, group: "Extra Rows & Rails", "Punctuation row", .toggle(false)),
        SettingSpec("adaptive_row", key: "adaptive_row", .keys, group: "Extra Rows & Rails", "Adaptive row", .toggle(false)),
        SettingSpec("os7_sym", key: "os7_sym", .keys, group: "Extra Rows & Rails", "Alt glyphs", .toggle(true)),
        SettingSpec("rail_shape", key: "rail_shape", .keys, group: "Extra Rows & Rails", "Rail Edges", .choice("round", [
            .init("round", "Rounded"), .init("flat", "Flat")], customColour: false)),
        SettingSpec("alt_gesture", key: "alt_gesture", .keys, group: "Alt Symbol Gesture", "Alt Symbol Gesture", .choice("hold", [
            .init("doubletap", "Double Tap"), .init("swipe", "Swipe / Flick"), .init("hold", "Long Press"),
            .init("off", "Off")], customColour: false),
                    synonyms: "double tap long press symbols corner alternate"),
        SettingSpec("longpress_ms", key: "longpress_ms", .keys, group: "Alt Symbol Gesture", "Long-press hold (ms)",
                    .intSlider(400, min: 150, max: 600, step: 10, unit: "ms"), synonyms: "hold delay timing"),
        SettingSpec("dbltap_ms", key: "dbltap_ms", .keys, group: "Alt Symbol Gesture", "Double-tap window (ms)",
                    .intSlider(300, min: 150, max: 500, step: 10, unit: "ms")),
        SettingSpec("land_layout", key: "land_layout", .keys, group: "Landscape Layout", "Landscape Layout", .choice("console", [
            .init("console", "Centre Console"), .init("linear", "Linear")], customColour: false),
                    synonyms: "horizontal rotate orientation console linear split width"),
        SettingSpec("land_split", key: "land_split", .keys, group: "Landscape Layout", "Console width",
                    .floatSlider(1.0, min: 0.7, max: 1.3, step: 0.05)),
        SettingSpec("one_hand_side", key: "one_hand_side", .keys, group: "One-handed", "One-handed side", .choice("right", [
            .init("left", "Rail on Left"), .init("right", "Rail on Right")], customColour: false),
                    synonyms: "single hand thumb reachability small rail"),
        SettingSpec("float_mode", key: "float_mode", .keys, group: "Floating keyboard", "Floating keyboard", .toggle(false),
                    synonyms: "draggable window detach undock move float small", availability: .unavailable(whyDocked)),
        SettingSpec("float_preset", key: "float_preset", .keys, group: "Floating keyboard", "Floating size", .choice("2", [
            .init("0", "Small"), .init("1", "Medium"), .init("2", "Large")], customColour: false),
                    availability: .hidden(whyDocked)),
        SettingSpec("mod_symbols", key: "mod_symbols", .keys, group: "Modifier Labels", "Modifier Labels",
                    .boolChoice(false, falseLabel: "ctrl / alt", trueLabel: "⌃ / ⌥"),
                    synonyms: "ctrl alt mac glyphs control option labels"),
        SettingSpec("ctrl_combos", key: "ctrl_combos", .keys, group: "Ctrl Key Combos", "Ctrl Key Combos", .custom("ctrlCombos"),
                    synonyms: "shortcuts copy paste cut select all undo redo control commands custom keyboard shortcuts"),
        SettingSpec("ctrl_shift_combos", key: "ctrl_shift_combos", .keys, group: "Ctrl+Shift Shortcuts", "Ctrl+Shift Shortcuts",
                    .custom("ctrlShiftCombos"), synonyms: "custom shortcut mapper modifier combo any key assign command"),
    ]

    static let appearance: [SettingSpec] = [
        SettingSpec("reduced_motion", key: "reduced_motion", .appearance, group: nil, "Reduce motion", .toggle(false),
                    synonyms: "accessibility animation off calm still vestibular motion sensitive battery saver power saving"),
        SettingSpec("theme_active", key: "theme_active", .appearance, group: "Theme", "Theme", .custom("themePacks"),
                    synonyms: "theme pack import cptheme hyle radiant reflective skin look custom install delete"),
        SettingSpec("key_style", key: "key_style", .appearance, group: "Keycap Shape", "Keycap Shape", .choice("soft", keyStyles, customColour: false),
                    synonyms: "keys form soft sharp angled candy jelly holo stone granite silhouette bevel style"),
        SettingSpec("cap_size", key: "cap_size", .appearance, group: "Keycap Shape", "Keycap size", .floatSlider(1.0, min: 0.75, max: 1.15, step: 0.05),
                    visibleWhen: .stringIs("key_style", ["candy", "jelly"], def: "soft")),
        SettingSpec("legend_style", key: "legend_style", .appearance, group: "Keycap Legend", "Keycap Legend", .choice("printed", [
            .init("printed", "Printed"), .init("blank", "Blank"), .init("braille", "Braille"), .init("stealth", "Stealth")], customColour: false),
                    synonyms: "blank braille stealth glyph letters printed hidden low contrast dots"),
        SettingSpec("space_anim", key: "space_anim", .appearance, group: "Space Bar Animation", "Space Bar Animation", .choice("none", [
            .init("none", "Off"), .init("glow", "Glow"), .init("pulse", "Pulse"), .init("fire", "Fire"),
            .init("burst", "Burst"), .init("scene", "Scene")], customColour: false),
                    synonyms: "artisan spacebar glow pulse fire flame burst scene animated cap"),
        SettingSpec("colorway", key: "colorway", .appearance, group: "Keys & Case Colour", "Keys & Case Colour", .choice("black", [
            .init("black", "Full Black", swatch: "#161616"), .init("silver", "Silver", swatch: "#C9C9C9"),
            .init("violet", "Violet", swatch: "#8E7BFF"), .init("forest", "Forest", swatch: "#3F7D56"),
            .init("red", "Red", swatch: "#C0392B"), .init("grey", "Grey", swatch: "#7A7A7A")], customColour: false),
                    synonyms: "theme colour color colourway colorway black silver violet forest skin"),
        SettingSpec("swipe_across", key: "swipe_across", .appearance, group: "Horizontal Swipe", "Horizontal Swipe", .choice("glide", [
            .init("glide", "Glide-type"), .init("delete", "Wipe to delete"), .init("off", "Off")], customColour: false),
                    synonyms: "glide swipe typing wipe delete"),
        SettingSpec("glide_color", key: "glide_color", .appearance, group: "Glide Trail", "Glide Trail", .choice("", [
            .init("", "Match glow", swatch: "#8E7BFF"), .init("#FF5CA2", "Pink", swatch: "#FF5CA2"),
            .init("#3DA5FF", "Blue", swatch: "#3DA5FF"), .init("#43A047", "Green", swatch: "#43A047"),
            .init("#F9A825", "Gold", swatch: "#F9A825")], customColour: true),
                    synonyms: "swipe trace comet colour color length ribbon gesture typing", pro: .customColour),
        SettingSpec("glide_len", key: "glide_len", .appearance, group: "Glide Trail", "Trail length", .floatSlider(1.0, min: 0.4, max: 2.0, step: 0.1)),
        SettingSpec("fret_colorway", key: "fret_colorway", .appearance, group: "Fret Colour", "Fret Colour", .choice("silver", [
            .init("silver", "Silver", swatch: "#C9C9C9"), .init("black", "Black", swatch: "#1D1D1D"),
            .init("violet", "Violet", swatch: "#8E7BFF"), .init("forest", "Forest", swatch: "#3F7D56"),
            .init("gold", "Gold", swatch: "#D4AF37")], customColour: false),
                    synonyms: "bars metallic silver gold strips dividers colour color",
                    visibleWhen: .stringIsNot("key_style", noFretStyles, def: "soft")),
        SettingSpec("quick_pull_fx", key: "quick_pull_fx", .appearance, group: "Quick-pull Reveal", "Quick-pull Reveal", .choice("smoke", [
            .init("fog", "Fog", swatch: "#D8D4EE"), .init("glow", "Glow", swatch: "#FFFFFF"),
            .init("smoke", "Smoke", swatch: "#15131C"), .init("material", "Material", swatch: "#8E7BFF")], customColour: false),
                    synonyms: "pull down reveal fog glow smoke material recents"),
        SettingSpec("primary_color", key: "primary_color", .appearance, group: "Glyph Colour", "Glyph Colour", .choice("#f2f2f2", [
            .init("#f2f2f2", "White", swatch: "#F2F2F2"), .init("#E9E4FF", "Soft Lilac", swatch: "#E9E4FF"),
            .init("#CFE8FF", "Ice Blue", swatch: "#CFE8FF"), .init("#FFE6B0", "Warm Amber", swatch: "#FFE6B0"),
            .init("#BFF3C8", "Mint", swatch: "#BFF3C8")], customColour: true),
                    synonyms: "letters font text print colour color brightness glow gradient shimmer shift effect", pro: .customColour),
        SettingSpec("glyph_bright", key: "glyph_bright", .appearance, group: "Glyph Colour", "Glyph brightness", .floatSlider(1.0, min: 0.3, max: 1.0, step: 0.05)),
        SettingSpec("color_blind_sim", key: "color_blind_sim", .appearance, group: "Colour-Blind Preview", "Colour-Blind Preview", .choice("none", [
            .init("none", "Off"), .init("deuteranopia", "Deuteranopia"), .init("protanopia", "Protanopia"),
            .init("tritanopia", "Tritanopia")], customColour: false),
                    synonyms: "colorblind color blind deuteranopia protanopia tritanopia contrast wcag accessibility simulate theme checker"),
        SettingSpec("primary_effect", key: "primary_effect", .appearance, group: "Glyph Colour", "Glyph effect", .choice("none", glyphEffects, customColour: false)),
        SettingSpec("ambient_glyph", key: "ambient_glyph", .appearance, group: "Glyph Colour", "Ambient-light brightness", .toggle(false),
                    availability: .unavailable(whyNoLightSensor)),
        SettingSpec("icon_glow", key: "icon_glow", .appearance, group: "Glyph Colour", "Icons glow on tap", .toggle(true)),
        SettingSpec("key_light_effect", key: "key_light_effect", .appearance, group: "Board Lighting", "Board Lighting", .choice("none", [
            .init("none", "Off"), .init("breathing", "Breathing"), .init("splash", "Splash"),
            .init("gradient", "Gradient"), .init("swirl", "Swirl")], customColour: false),
                    synonyms: "qmk planck rgb key light breathing splash gradient swirl rainbow mod tint underglow reactive"),
        SettingSpec("key_light_color", key: "key_light_color", .appearance, group: "Board Lighting", "Lighting colour",
                    .choice("", glowSwatches, customColour: true), pro: .customColour),
        SettingSpec("mod_tint", key: "mod_tint", .appearance, group: "Board Lighting", "Tint modifier keys", .toggle(false)),
        SettingSpec("row_items", key: "row_items", .appearance, group: "Trackpad Row", "Trackpad Row", .custom("rowItems"),
                    synonyms: "function row icons rearrange order drag customise toolbar",
                    info: "Drag to reorder, swipe to remove, tap + to add. Up to 4 tiles fit on each side of the trackpad."),
        SettingSpec("row_quick_gestures", key: "row_quick_gestures", .appearance, group: "Trackpad Row", "Row quick gestures", .toggle(false)),
        SettingSpec("alt_color", key: "alt_color", .appearance, group: "Alt Symbol Glyphs", "Alt Symbol Glyphs",
                    .choice("", glowSwatches, customColour: true), synonyms: "corner symbols small characters colour color effect", pro: .customColour),
        SettingSpec("alt_effect", key: "alt_effect", .appearance, group: "Alt Symbol Glyphs", "Alt glyph effect", .choice("none", glyphEffects, customColour: false)),
        SettingSpec("glow_color", key: "glow_color", .appearance, group: "Glow / Accent Colour", "Glow / Accent Colour", .choice("#8E7BFF", [
            .init("#8E7BFF", "Violet", swatch: "#8E7BFF"), .init("#5AA0FF", "Blue", swatch: "#5AA0FF"),
            .init("#36C58F", "Green", swatch: "#36C58F"), .init("#FF7AB6", "Pink", swatch: "#FF7AB6"),
            .init("#FFA43D", "Amber", swatch: "#FFA43D")], customColour: true),
                    synonyms: "highlight suggestions accent violet tint colour color", pro: .customColour),
        SettingSpec("app_profiles", key: "app_profiles", .appearance, group: "App Profiles", "App Profiles", .custom("none"),
                    synonyms: "per app accent colour package name termux slack discord auto switch context aware profile",
                    availability: .unavailable(whyNoHostApp)),
        SettingSpec("sugg_row", key: "sugg_row", .appearance, group: "Suggestions", "Suggestion row", .toggle(true),
                    synonyms: "suggestion strip bar hide shorter keyboard"),
        SettingSpec("sugg_size", key: "sugg_size", .appearance, group: "Suggestions", "Suggestion size", .floatSlider(1.0, min: 0.8, max: 1.6, step: 0.05),
                    synonyms: "text scale bigger accessibility"),
        SettingSpec("sugg_mag", key: "sugg_mag", .appearance, group: "Suggestions", "Suggestion magnification", .floatSlider(1.0, min: 0.0, max: 1.6, step: 0.1)),
        SettingSpec("caps_bar", key: "caps_bar", .appearance, group: "CAPS-lock Light", "Show CAPS indicator", .toggle(true),
                    synonyms: "indicator lamp led battery underglow shift caps"),
        SettingSpec("caps_mode", key: "caps_mode", .appearance, group: "CAPS-lock Light", "Light mode", .choice("battery", [
            .init("caps", "Caps lock"), .init("battery", "Battery")], customColour: false)),
        SettingSpec("batt_high_color", key: "batt_high_color", .appearance, group: "CAPS-lock Light", "Healthy colour", .choice("#54E0B0", [
            .init("#54E0B0", "Green", swatch: "#54E0B0"), .init("#9BE07B", "Lime", swatch: "#9BE07B"),
            .init("#2EC2B0", "Teal", swatch: "#2EC2B0")], customColour: true),
                    pro: .customColour, visibleWhen: .stringIs("caps_mode", ["battery"], def: "battery")),
        SettingSpec("batt_high", key: "batt_high", .appearance, group: "CAPS-lock Light", "Healthy at or above",
                    .intSlider(60, min: 30, max: 90, step: 1, unit: "%"), visibleWhen: .stringIs("caps_mode", ["battery"], def: "battery")),
        SettingSpec("batt_mid_color", key: "batt_mid_color", .appearance, group: "CAPS-lock Light", "Middling colour", .choice("#FFA43D", [
            .init("#FFA43D", "Amber", swatch: "#FFA43D"), .init("#F0B85A", "Gold", swatch: "#F0B85A"),
            .init("#F5D45A", "Yellow", swatch: "#F5D45A")], customColour: true),
                    pro: .customColour, visibleWhen: .stringIs("caps_mode", ["battery"], def: "battery")),
        SettingSpec("batt_low_color", key: "batt_low_color", .appearance, group: "CAPS-lock Light", "Low colour", .choice("#FF5C5C", [
            .init("#FF5C5C", "Red", swatch: "#FF5C5C"), .init("#FF6B7A", "Coral", swatch: "#FF6B7A"),
            .init("#E0576A", "Crimson", swatch: "#E0576A")], customColour: true),
                    pro: .customColour, visibleWhen: .stringIs("caps_mode", ["battery"], def: "battery")),
        SettingSpec("batt_low", key: "batt_low", .appearance, group: "CAPS-lock Light", "Low at or below",
                    .intSlider(25, min: 5, max: 40, step: 1, unit: "%"), visibleWhen: .stringIs("caps_mode", ["battery"], def: "battery")),
        SettingSpec("caps_color", key: "caps_color", .appearance, group: "CAPS-lock Light", "Light colour", .choice("#3DA5FF", [
            .init("#3DA5FF", "Blue", swatch: "#3DA5FF"), .init("#54E0B0", "Green", swatch: "#54E0B0"),
            .init("#FF6B7A", "Red", swatch: "#FF6B7A"), .init("#FFFFFF", "White", swatch: "#FFFFFF")], customColour: true),
                    pro: .customColour, visibleWhen: .stringIs("caps_mode", ["caps"], def: "battery")),
        SettingSpec("chin_on", key: "chin_on", .appearance, group: "Bottom Chin", "Show bottom chin", .toggle(false),
                    synonyms: "bar bottom area height zoom watermark", pro: .pro("Hiding the bottom chin")),
        SettingSpec("chin_hints", key: "chin_hints", .appearance, group: "Bottom Chin", "Chin discovery tips", .toggle(true)),
        SettingSpec("chin_text", key: "chin_text", .appearance, group: "Bottom Chin", "Engraved chin text",
                    .text("", placeholder: "Engraved chin text (e.g. your name)", multiline: false),
                    synonyms: "engrave name watermark", pro: .pro("Engraving your own chin text")),
        SettingSpec("chin_bg", key: "chin_bg", .appearance, group: "Bottom Chin", "Chin skin", .choice("", [
            .init("", "Match board", swatch: "#0D0D10"), .init("leather", "Leather", swatch: "#2A1C14"),
            .init("carbon", "Carbon", swatch: "#1E1E22"), .init("marble", "Marble", swatch: "#E8E8EC"),
            .init("wood", "Wood", swatch: "#B0703A"), .init("metal", "Metal", swatch: "#3D4046"),
            .init("glass", "Glass", swatch: "#CFCFD4"), .init("fret", "Fret-match", swatch: "#B0B0B0")], customColour: true),
                    synonyms: "stickers background image leather carbon marble customise", pro: .customColour),
        SettingSpec("chinImage", key: nil, .appearance, group: "Bottom Chin", "Use a custom image…", .custom("chinImage"),
                    pro: .pro("Your own chin image")),
        SettingSpec("chin_h", key: "chin_h", .appearance, group: "Bottom Chin", "Chin height", .intSlider(BoardConfig.defaultChinH, min: 24, max: 200, step: 1, unit: nil)),
        SettingSpec("chin_mode", key: "chin_mode", .appearance, group: "Chin Display", "Chin Display", .choice("off", [
            .init("off", "Off"), .init("text", "Text"), .init("marquee", "Marquee"), .init("clock", "Clock"),
            .init("word", "Word"), .init("meter", "Meter"), .init("eq", "EQ")], customColour: false),
                    synonyms: "dot matrix led marquee ticker clock word meter eq equalizer airport stock display"),
        SettingSpec("chin_stickers", key: "chin_stickers", .appearance, group: "Chin Decoration", "Chin Decoration", .custom("chinStickers"),
                    synonyms: "stickers emoji decoration"),
    ]

    static let trackpad: [SettingSpec] = [
        SettingSpec("port_cursor", key: "port_cursor", .trackpad, group: "Cursor Control", "Cursor Control", .choice("pad", [
            .init("pad", "Optical Pad", symbol: "rectangle.and.hand.point.up.left"), .init("orb", "Trackball Orb", symbol: "circle.circle"),
            .init("joystick", "Joystick", symbol: "gamecontroller"), .init("off", "Off", symbol: "power")], customColour: false),
                    synonyms: "trackpad trackball joystick pointer mouse pad cursor off"),
        SettingSpec("holo_tpad_discreet", key: "holo_tpad_discreet", .trackpad, group: "Cursor Control", "Discreet holo trackpad", .toggle(false),
                    visibleWhen: .stringIs("key_style", ["holo"], def: "soft")),
        SettingSpec("pad_bloom", key: "pad_bloom", .trackpad, group: "Precision Bloom", "Precision Bloom", .choice("keyboard", [
            .init("keyboard", "Whole Keyboard"), .init("pad", "Gridlined Pad"), .init("off", "Off")], customColour: false),
                    synonyms: "dot grid magnifier overlay zoom fine control"),
        SettingSpec("pad_bloom_size", key: "pad_bloom_size", .trackpad, group: "Precision Bloom", "Bloom size",
                    .floatSlider(2.4, min: 1.5, max: 4.0, step: 0.1), visibleWhen: .stringIsNot("pad_bloom", ["off"], def: "keyboard")),
        SettingSpec("pad_corner_radius", key: "pad_corner_radius", .trackpad, group: "Corner radius", "Corner radius", .custom("cornerRadius"),
                    synonyms: "round square corners"),
        SettingSpec("pad_gap_top", key: "pad_gap_top", .trackpad, group: "Trackpad Row Spacing", "Space above the row",
                    .intSlider(0, min: 0, max: 120, step: 1, unit: nil), synonyms: "gap padding breathing room row height"),
        SettingSpec("pad_gap_bottom", key: "pad_gap_bottom", .trackpad, group: "Trackpad Row Spacing", "Space below the row",
                    .intSlider(0, min: 0, max: 120, step: 1, unit: nil)),
        SettingSpec("tp_click_mode", key: "tp_click_mode", .trackpad, group: "Click Buttons", "Click Buttons", .choice("", [
            .init("", "Ask when needed"), .init("mouse", "Mouse clicks"), .init("shortcuts", "Copy / Paste")], customColour: false),
                    synonyms: "left right click buttons mouse copy paste", availability: .unavailable(whyNoPointer + " The click buttons act as Copy / Paste.")),
        SettingSpec("pad_sens", key: "pad_sens", .trackpad, group: "Cursor Feel", "Sensitivity", .floatSlider(1.0, min: 0.4, max: 2.2, step: 0.1),
                    synonyms: "sensitivity speed acceleration fast slow", visibleWhen: .stringIsNot("port_cursor", ["off"], def: "pad")),
        SettingSpec("pad_accel", key: "pad_accel", .trackpad, group: "Cursor Feel", "Acceleration", .floatSlider(0.5, min: 0.0, max: 1.0, step: 0.1),
                    visibleWhen: .stringIs("port_cursor", ["pad", "orb"], def: "pad")),
        SettingSpec("pad_select_gestures", key: "pad_select_gestures", .trackpad, group: "Cursor Feel", "Select gestures", .toggle(true),
                    visibleWhen: .stringIs("port_cursor", ["pad", "orb"], def: "pad")),
        SettingSpec("joy_style", key: "joy_style", .trackpad, group: "Joystick Style", "Joystick Style", .choice("analog", [
            .init("metal_amber", "Metal · Amber"), .init("reactor", "Reactor Orb"), .init("analog", "Analog"),
            .init("halo", "Halo Dimple"), .init("metal_green", "Metal · Green"), .init("chrome", "Chrome Dome")], customColour: false),
                    synonyms: "nub analog reactor halo chrome skin", visibleWhen: .stringIs("port_cursor", ["joystick"], def: "pad")),
        SettingSpec("trackball_lively", key: "trackball_lively", .trackpad, group: "Cursor Feel", "Lively trackball colour", .toggle(false),
                    pro: .pro("The lively trackball finish"), visibleWhen: .stringIs("port_cursor", ["orb"], def: "pad")),
        SettingSpec("pad_shape", key: "pad_shape", .trackpad, group: "Cursor Feel", "Trackpad shape", .choice("rounded", [
            .init("rounded", "Rounded"), .init("boxy", "Boxy")], customColour: false),
                    visibleWhen: .stringIs("port_cursor", ["pad"], def: "pad")),
        SettingSpec("cursorDevice", key: "cursor_color", .trackpad, group: "Colour & Bezel", "Colour & Bezel", .custom("cursorDevice"),
                    synonyms: "orb colour color luminous glow ring marble bezel trim", pro: .customColour,
                    visibleWhen: .stringIs("port_cursor", ["pad", "orb"], def: "pad")),
    ]

    static func gesture(_ key: String, _ group: String, _ title: String, _ def: String) -> SettingSpec {
        SettingSpec(key, key: key, .gestures, group: group, title, .choice(def, gestureActions, customColour: false),
                    synonyms: "undo redo copy paste select all hide keyboard emoji tools one handed word jump")
    }

    static let gestures: [SettingSpec] = [
        SettingSpec("multi_gestures", key: "multi_gestures", .gestures, group: nil, "Multi-finger gestures", .toggle(true),
                    synonyms: "multitouch two finger three finger"),
        SettingSpec("one_hand_gesture", key: "one_hand_gesture", .gestures, group: "One-handed", "Swipe trackpad row to toggle", .toggle(false)),
        gesture("gest_2up", "Two-finger Swipes", "Swipe up", "volume"),
        gesture("gest_2down", "Two-finger Swipes", "Swipe down", "volume"),
        gesture("gest_2left", "Two-finger Swipes", "Swipe left", "wordjump"),
        gesture("gest_2right", "Two-finger Swipes", "Swipe right", "wordjump"),
        gesture("gest_pinch_in", "Pinch", "Pinch in", "none"),
        gesture("gest_pinch_out", "Pinch", "Pinch out", "none"),
        gesture("gest_3up", "Three-finger Swipes", "Swipe up", "none"),
        gesture("gest_3down", "Three-finger Swipes", "Swipe down", "none"),
    ]

    static let typing: [SettingSpec] = [
        SettingSpec("autocap_on", key: "autocap_on", .typing, group: nil, "Auto-capitalize sentences", .toggle(true), synonyms: "capital letters shift"),
        SettingSpec("dblspace_on", key: "dblspace_on", .typing, group: nil, "Double-space inserts period", .toggle(true), synonyms: "full stop"),
        SettingSpec("autocorrect_on", key: "autocorrect_on", .typing, group: nil, "Auto-replace spelling mistakes", .toggle(true),
                    synonyms: "spelling correction typos fix words strength aggressive gentle autocorrect"),
        SettingSpec("fix_casing", key: "fix_casing", .typing, group: nil, "Fix acronyms & names", .toggle(true), synonyms: "usa casing capitals"),
        SettingSpec("microslop", key: "microslop", .typing, group: nil, "Microsoft → Microslop", .toggle(true)),
        SettingSpec("auto_pair", key: "auto_pair", .typing, group: nil, "Auto-close brackets", .toggle(true), synonyms: "brackets quotes pair"),
        SettingSpec("list_continue", key: "list_continue", .typing, group: nil, "Continue lists", .toggle(true), synonyms: "bullet numbered list"),
        SettingSpec("auto_indent", key: "auto_indent", .typing, group: nil, "Auto-indent", .toggle(true),
                    synonyms: "code editor indentation bracket brace enter newline whitespace developer"),
        SettingSpec("smart_paste", key: "smart_paste", .typing, group: nil, "Smart paste cleanup", .toggle(true),
                    synonyms: "clean paste trim quotes dashes url tracking params utm strip"),
        SettingSpec("inline_calc", key: "inline_calc", .typing, group: nil, "Inline calculator", .toggle(true),
                    synonyms: "math equation compute solve unit convert km mi kg lb celsius fahrenheit offline"),
        SettingSpec("ac_strength", key: "ac_strength", .typing, group: nil, "Correction strength", .choice("balanced", [
            .init("gentle", "Gentle"), .init("balanced", "Balanced"), .init("aggressive", "Aggressive")], customColour: false),
                    synonyms: "autocorrect strength aggressive gentle"),
        SettingSpec("speech_echo", key: "speech_echo", .typing, group: "Spoken Feedback", "Spoken Feedback", .choice("off", [
            .init("off", "Off"), .init("char", "Character"), .init("word", "Word")], customColour: false),
                    synonyms: "text to speech tts speak echo accessibility screen reader read aloud character word"),
        SettingSpec("smart_chips", key: "smart_chips", .typing, group: "Spoken Feedback", "Smart action chips", .toggle(true),
                    synonyms: "phone email date address call maps calendar copy detect suggestion chip contextual"),
        SettingSpec("dict_tech", key: "dict_tech", .typing, group: "Extra Dictionaries", "Tech & coding terms", .toggle(false),
                    synonyms: "tech slang names words packs vocabulary"),
        SettingSpec("dict_slang", key: "dict_slang", .typing, group: "Extra Dictionaries", "Internet slang", .toggle(false)),
        SettingSpec("dict_names", key: "dict_names", .typing, group: "Extra Dictionaries", "Common names", .toggle(false)),
        SettingSpec("vernacular_on", key: "vernacular_on", .typing, group: "Your Vernacular", "Learn my vernacular", .toggle(true),
                    synonyms: "learn words learned vernacular slang personal",
                    info: "A word you type 3 times stops being autocorrected; nothing is learned in password fields. Learned words are included in Settings backups."),
        SettingSpec("vernacular_pairs_on", key: "vernacular_pairs_on", .typing, group: "Your Vernacular", "Learn my phrasing", .toggle(true)),
        SettingSpec("state_glyphs", key: "state_glyphs", .typing, group: "Your Vernacular", "Etched spacebar glyphs", .toggle(false)),
        SettingSpec("learned_words", key: "learned_words", .typing, group: "Your Vernacular", "What Clackpad learned", .custom("learnedWords"),
                    synonyms: "forget learned words vernacular export import"),
        SettingSpec("user_words", key: "user_words", .typing, group: "Personal Dictionary", "Personal Dictionary", .custom("userWords"),
                    synonyms: "my words custom add learn vocabulary"),
        SettingSpec("no_correct", key: "no_correct", .typing, group: "Never Correct", "Never Correct", .custom("neverCorrect"),
                    synonyms: "exceptions dont change ignore words blacklist"),
        SettingSpec("user_corrections", key: "user_corrections", .typing, group: "Never Correct", "My corrections", .custom("userCorrections"),
                    synonyms: "typo fix rules corrections replace teh the"),
        SettingSpec("proofread_on", key: "proofread_on", .typing, group: "Typing Intelligence", "Local proofreading", .toggle(true), synonyms: "grammar proofread"),
        SettingSpec("touch_cal_on", key: "touch_cal_on", .typing, group: "Typing Intelligence", "Adaptive touch calibration", .toggle(true), synonyms: "touch accuracy calibrate"),
        SettingSpec("lang2", key: "lang2", .typing, group: "Second Language", "Second Language", .choice("off", secondLanguages, customColour: false),
                    synonyms: "bilingual spanish french german hindi tagalog tamil malayalam japanese korean chinese language multilingual hinglish spanglish taglish tanglish manglish japanglish konglish chinglish code-switching code-mixing mixed"),
        SettingSpec("voice_hold_mode", key: "voice_hold_mode", .typing, group: "Voice, Stickers & Sign", "Voice Input",
                    .boolChoice(false, falseLabel: "Tap to talk", trueLabel: "Press & hold"),
                    synonyms: "dictation speech speak microphone sign signature stickers", availability: .unavailable(whyNoMic)),
        SettingSpec("dictate", key: nil, .typing, group: "Voice, Stickers & Sign", "Dictate in Clackpad", .link("dictate"),
                    synonyms: "dictation speech speak microphone voice typing"),
        SettingSpec("nav_label_mode", key: "nav_label_mode", .typing, group: "Tools Panel Nav", "Tab labels", .choice("both", [
            .init("both", "Icon + Text"), .init("icon", "Icon Only"), .init("text", "Text Only")], customColour: false),
                    synonyms: "tools panel tabs navigation bar labels"),
        SettingSpec("nav_bar_layout", key: "nav_bar_layout", .typing, group: "Tools Panel Nav", "Tab bar layout", .choice("hfixed", [
            .init("hscroll", "Horizontal Scroll"), .init("vscroll", "Vertical Scroll"), .init("hfixed", "Horizontal Fixed")], customColour: false)),
        SettingSpec("nav_fixed_tabs", key: "nav_fixed_tabs", .typing, group: "Tools Panel Nav", "Fixed tabs", .custom("navTabs"),
                    synonyms: "transform macros generator dictionary jot tabs", visibleWhen: .stringIs("nav_bar_layout", ["hfixed"], def: "hfixed")),
        SettingSpec("snippets", key: "snippets", .typing, group: "Snippets", "Snippets", .custom("snippets"),
                    synonyms: "text expansion shortcuts abbreviation macros templates"),
    ]

    static let feedback: [SettingSpec] = [
        SettingSpec("popup_on", key: "popup_on", .feedback, group: nil, "Key press popup", .toggle(true), synonyms: "bubble preview letter popup show"),
        SettingSpec("vibrate_on", key: "vibrate_on", .feedback, group: nil, "Vibrate on keypress", .toggle(true),
                    synonyms: "haptics buzz vibrate vibration feedback touch", availability: .needsFullAccess("iOS only allows keyboard haptics with Full Access.")),
        SettingSpec("haptics_intensity_int", key: "haptics_intensity_int", .feedback, group: nil, "Haptics intensity",
                    .intSlider(7, min: 0, max: 10, step: 1, unit: nil), synonyms: "vibration strength power buzz level"),
        SettingSpec("haptic_effect", key: "haptic_effect", .feedback, group: "Haptic effect", "Haptic effect",
                    .choice("auto", hapticStyles, customColour: false), synonyms: "vibration style feel click tick double heavy soft buzz type"),
        SettingSpec("hap_key", key: "hap_key", .feedback, group: "Per-Action Haptics", "Typing keys", .intSlider(10, min: 0, max: 10, step: 1, unit: nil),
                    synonyms: "vibration delete enter trackpad different individual custom buzz per key"),
        SettingSpec("hap_style_key", key: "hap_style_key", .feedback, group: "Per-Action Haptics", "Typing keys style", .custom("hapStyle")),
        SettingSpec("hap_del", key: "hap_del", .feedback, group: "Per-Action Haptics", "Delete", .intSlider(10, min: 0, max: 10, step: 1, unit: nil)),
        SettingSpec("hap_style_del", key: "hap_style_del", .feedback, group: "Per-Action Haptics", "Delete style", .custom("hapStyle")),
        SettingSpec("hap_enter", key: "hap_enter", .feedback, group: "Per-Action Haptics", "Enter / action key", .intSlider(10, min: 0, max: 10, step: 1, unit: nil)),
        SettingSpec("hap_style_enter", key: "hap_style_enter", .feedback, group: "Per-Action Haptics", "Enter style", .custom("hapStyle")),
        SettingSpec("hap_suggest", key: "hap_suggest", .feedback, group: "Per-Action Haptics", "Suggestion pick", .intSlider(10, min: 0, max: 10, step: 1, unit: nil)),
        SettingSpec("hap_style_suggest", key: "hap_style_suggest", .feedback, group: "Per-Action Haptics", "Suggestion style", .custom("hapStyle")),
        SettingSpec("hap_trackpad", key: "hap_trackpad", .feedback, group: "Per-Action Haptics", "Trackpad", .intSlider(2, min: 0, max: 10, step: 1, unit: nil)),
        SettingSpec("hap_style_trackpad", key: "hap_style_trackpad", .feedback, group: "Per-Action Haptics", "Trackpad style", .custom("hapStyle")),
        SettingSpec("hap_trackball", key: "hap_trackball", .feedback, group: "Per-Action Haptics", "Trackball / joystick", .intSlider(5, min: 0, max: 10, step: 1, unit: nil)),
        SettingSpec("hap_style_trackball", key: "hap_style_trackball", .feedback, group: "Per-Action Haptics", "Trackball style", .custom("hapStyle")),
        SettingSpec("vibrate_autocorrect", key: "vibrate_autocorrect", .feedback, group: "Per-Action Haptics", "Vibrate on autocorrect", .toggle(false)),
        SettingSpec("workbench", key: "custom_haptic", .feedback, group: "Audio Effects & Haptics Workbench", "Audio Effects & Haptics Workbench",
                    .link("workbench"), synonyms: "workbench import json waveform designer vibration pattern audio sound design custom haptic",
                    pro: .pro("The Audio Effects & Haptics Workbench")),
        SettingSpec("key_sound", key: "key_sound", .feedback, group: "Key Click Sound", "Key Click Sound", .custom("keySound"),
                    synonyms: "audio click typewriter sound effects volume custom wav thock clack"),
    ]

    static let whyNoGifService = "Google closed the Tenor API on 30 June 2026 (TenorSearch.serviceAvailable)."

    static let gifs: [SettingSpec] = [
        SettingSpec("myGifs", key: nil, .gifs, group: "My GIFs", "My GIFs", .custom("gifLibrary"), synonyms: "animations import clips media"),
        SettingSpec("myStickers", key: nil, .gifs, group: "My Stickers", "My Stickers", .custom("stickerLibrary"), synonyms: "stickers images import custom stamps"),
        SettingSpec("tenor_key", key: "tenor_key", .gifs, group: "Search GIFs Online", "Tenor API key", .custom("secretField"),
                    synonyms: "tenor internet web online search gif api key", availability: .hidden(whyNoGifService)),
        SettingSpec("gif_online_enabled", key: "gif_online_enabled", .gifs, group: "Search GIFs Online", "Search GIFs online", .toggle(false),
                    availability: .hidden(whyNoGifService)),
    ]

    static let ai: [SettingSpec] = [
        SettingSpec("aiStatus", key: nil, .ai, group: nil, "On-device AI", .custom("aiStatus"),
                    synonyms: "apple intelligence foundation model on device gemini nano"),
        SettingSpec("aiFeatures", key: nil, .ai, group: nil, "AI rewrite tools", .custom("aiFeatures"),
                    synonyms: "rewrite rephrase shorten formal casual grammar tone", pro: .pro("AI rewrite tools")),
        SettingSpec("ai_predict", key: "ai_predict", .ai, group: nil, "AI next-word predictions", .toggle(true),
                    synonyms: "suggestions next word ai autocomplete sentence"),
        SettingSpec("ai_complete", key: "ai_complete", .ai, group: nil, "Smart sentence complete", .toggle(false)),
        SettingSpec("translate_lang", key: "translate_lang", .ai, group: "Inline Translation", "Translate to",
                    .choice("es", translateLanguages, customColour: false),
                    synonyms: "translate translation language spanish french german on device"),
        SettingSpec("auto_translate", key: "auto_translate", .ai, group: "Translate As You Type", "Translate As You Type", .choice("off", [
            .init("off", "Off"), .init("sentence", "Each sentence · on-device"), .init("paragraph", "Each paragraph · on-device")], customColour: false),
                    synonyms: "auto translate automatic sentence paragraph live as you type", pro: .pro("Translate as you type")),
        SettingSpec("noozModels", key: nil, .ai, group: "Nooz Models", "Model catalogue", .custom("modelCatalogue"),
                    synonyms: "nooz download model catalogue free on device llm gguf qwen gemma phi llama",
                    availability: .unavailable(whyNoLocalModel)),
        SettingSpec("byo_enabled", key: "byo_enabled", .ai, group: "Bring Your Own AI", "Use my own AI endpoint", .toggle(false),
                    synonyms: "llm api remote model gpt custom rewrite key",
                    availability: .needsFullAccess("The keyboard needs Full Access to reach your endpoint."),
                    info: "Off by default. Text goes only to your own endpoint, only when you tap an AI action, and your key stays on this device."),
        SettingSpec("byoCard", key: nil, .ai, group: "Bring Your Own AI", "Endpoint, key and model", .custom("byoCard")),
        SettingSpec("localmodel_url", key: "localmodel_url", .ai, group: "Downloadable On-device Model", "Downloadable on-device model",
                    .custom("none"), synonyms: "local llm download gemma offline private task", availability: .unavailable(whyNoLocalModel)),
        SettingSpec("localmodel_enabled", key: "localmodel_enabled", .ai, group: "Downloadable On-device Model", "Use my downloaded model",
                    .toggle(false), availability: .hidden(whyNoLocalModel)),
    ]

    static let privacy: [SettingSpec] = [
        SettingSpec("clip_expiry", key: "clip_expiry", .privacy, group: "Clipboard history", "Clipboard history", .choice("24h", [
            .init("off", "Keep until cleared"), .init("1h", "1 Hour"), .init("24h", "24 Hours"), .init("7d", "7 Days")], customColour: false),
                    synonyms: "clipboard retention expiry delete paste history keep clear",
                    availability: .needsFullAccess("The keyboard can only read the clipboard with Full Access.")),
        SettingSpec("recovery_window", key: "recovery_window", .privacy, group: "Text recovery", "Text recovery", .choice("off", [
            .init("off", "Off"), .init("60s", "1 Minute"), .init("5m", "5 Minutes")], customColour: false),
                    synonyms: "restore deleted typed lost text undo history memory",
                    info: "Keeps your last 5 deleted typed texts in memory only, hidden until tapped, and clears them when the keyboard restarts. Password fields are never captured."),
        SettingSpec("analytics", key: nil, .privacy, group: "Analytics & Trends", "Analytics & Trends", .link("analytics"),
                    synonyms: "analytics trends count typing remember words delete analytics data frequent words suggestions ai rewrites export collection master switch"),
        SettingSpec("widget_words_hidden", key: "widget_words_hidden", .privacy, group: "Widgets", "Widgets: counts only", .toggle(false),
                    synonyms: "home screen widget launcher words hide hidden counts wordbook due cards"),
        SettingSpec("app_privacy_rules", key: "app_privacy_rules", .privacy, group: "Per-app rules", "Per-app rules", .custom("none"),
                    synonyms: "incognito never learn private apps password manager block clipboard",
                    availability: .unavailable(whyNoHostApp + " Password fields are always private.")),
        SettingSpec("curatedPresets", key: nil, .privacy, group: "Per-app rules", "Check for known sensitive apps", .custom("none"),
                    availability: .hidden(whyNoHostApp)),
        SettingSpec("fullAccessExplainer", key: nil, .privacy, group: "Full Access", "What Full Access allows", .link("fullAccess"),
                    synonyms: "full access allow trust permission network privacy"),
        SettingSpec("network_audit_log", key: "network_audit_log", .privacy, group: "Network activity", "Network activity", .custom("none"),
                    availability: .hidden("The Android egress log is kept by the Android service; the iOS keyboard keeps none.")),
    ]

    static let advanced: [SettingSpec] = [
        SettingSpec("perpetual_on", key: "perpetual_on", .advanced, group: nil, "Keep keyboard open", .toggle(false),
                    synonyms: "perpetual always show stay dismiss collapse hide never auto-hide", availability: .unavailable(whyNoKeepOpen)),
        SettingSpec("preview_collapsed", key: "preview_collapsed", .advanced, group: nil, "Collapse keyboard preview", .toggle(false)),
        SettingSpec("preview_autohide", key: "preview_autohide", .advanced, group: nil, "Auto-hide preview while scrolling", .toggle(false),
                    availability: .hidden("The iOS preview sits at the top of its section and scrolls away by itself.")),
        SettingSpec("preview_enabled", key: "preview_enabled", .advanced, group: nil, "Show live preview", .toggle(true), synonyms: "preview keyboard"),
        SettingSpec("wordbook_new_limit", key: "wordbook_new_limit", .advanced, group: "Wordbook Review", "New words per day", .choice("20", [
            .init("5", "5"), .init("10", "10"), .init("20", "20"), .init("40", "40"), .init("0", "No limit")], customColour: false),
                    synonyms: "review flashcards spaced repetition srs fsrs wordbook vocabulary daily limit new cards leitner study"),
        SettingSpec("wordbook_review_limit", key: "wordbook_review_limit", .advanced, group: "Wordbook Review", "Reviews per day", .choice("200", [
            .init("50", "50"), .init("100", "100"), .init("200", "200"), .init("500", "500"), .init("0", "No limit")], customColour: false)),
        SettingSpec("dict_landing_fx", key: "dict_landing_fx", .advanced, group: "Wordbook Review", "Dictionary landing effect", .choice("drift", [
            .init("matrix", "Matrix"), .init("matrix_green", "Matrix (green)"), .init("drift", "Drift"), .init("off", "Off")], customColour: false)),
        SettingSpec("backup", key: nil, .advanced, group: "Backup & Restore", "Backup & Restore", .custom("backup"),
                    synonyms: "export import settings save transfer config json"),
        SettingSpec("versionHistory", key: nil, .advanced, group: "Version History", "Version History", .custom("versionHistory"),
                    synonyms: "undo revert restore previous version defaults reset"),
        SettingSpec("games", key: nil, .advanced, group: "Play", "Play", .custom("games"),
                    synonyms: "game typing speed test culture wpm play"),
        SettingSpec("native_keyboard", key: "native_keyboard", .advanced, group: "Keyboard Engine", "Native keyboard", .toggle(true),
                    synonyms: "no webview native engine", availability: .hidden(whyAndroidEngine)),
        SettingSpec("force_fallback_keyboard", key: "force_fallback_keyboard", .advanced, group: "Troubleshooting", "Use simple keyboard",
                    .toggle(false), availability: .hidden(whyAndroidEngine)),
        SettingSpec("crashHistory", key: nil, .advanced, group: "Troubleshooting", "View crash history", .link("crashHistory"),
                    synonyms: "crash report history crash log bug error diagnostics email send mail"),
        SettingSpec("pro", key: "pro_unlocked", .advanced, group: "Clackpad Pro", "Clackpad Pro", .link("pro"),
                    synonyms: "purchase unlock premium buy upgrade billing restore"),
    ]

    static let about: [SettingSpec] = [
        SettingSpec("aboutHero", key: nil, .about, group: nil, "About Clackpad", .custom("aboutHero"),
                    synonyms: "version links privacy policy website contact asystemofcells house suite apps"),
        SettingSpec("app_lang", key: "app_lang", .about, group: "Interface Language", "Interface Language", .link("systemLanguage"),
                    synonyms: "language english hindi spanish german locale"),
        SettingSpec("house", key: nil, .about, group: "The house", "The house", .link("house"),
                    synonyms: "asystemofcells apps suite family nooz odyssey crocodyl animalcules hyle cells"),
        SettingSpec("licences", key: nil, .about, group: "Licences & attribution", "Licences & attribution", .link("licences"),
                    synonyms: "licences licenses attribution wordnet princeton credits open source dictionary thesaurus fsrs spaced repetition mit noto inter fonts kanjivg jmdict llama"),
        SettingSpec("privacyPolicy", key: nil, .about, group: "Links", "Privacy", .link("privacy"),
                    synonyms: "privacy policy data collected nothing"),
    ]

    /// Every key the schema writes, for the backup/restore defaults list.
    public static var allKeys: [String] { Array(Set(all.compactMap { $0.key })).sorted() }
}
