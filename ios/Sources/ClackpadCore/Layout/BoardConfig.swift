import Foundation

/// Every appearance / layout / gesture pref the keyboard surface reads, with Android's keys and
/// defaults (KbConfig.kt `buildPreviewJson`, NativeKeyboardView.applyPrefs, NativeTrackpad.applyPrefs,
/// NativeFunctionRow.applyPrefs). One snapshot per `reloadConfig`.
public struct BoardConfig: Equatable, Sendable {
    // Case / skin
    public var colorway = "black"
    public var fretColorway = "silver"
    public var keyStyle = "soft"
    public var legendStyle = "printed"
    public var capSize = 1.0
    public var primaryColor: UInt32 = 0xFFF2F2F2
    public var primaryEffect = "none"
    public var altColor: UInt32?
    public var altEffect = "none"
    public var glowColor: UInt32 = 0xFF8E7BFF
    public var glyphBright = 1.0
    public var capsOnKeys = true
    public var showAltGlyphs = true
    public var modTint = false
    public var iconGlow = true
    public var rails = false
    public var railShape = "round"
    public var stateGlyphs = false
    // Geometry
    public var layout = "qwerty"
    public var layoutGeometry = "staggered"
    public var customGrid: [String] = []
    public var keymap: KeymapModel.Keymap?
    public var fretH = 28
    public var rowGap = 8
    public var keyH = 1.2
    public var suggRow = true
    public var suggSize = 1.0
    public var oneHandMult = 0
    public var oneHandSide = "right"
    public var oneHandGesture = false
    public var padGapTop = 0
    public var padGapBottom = 0
    public var adaptiveRow = false
    public var symRow = false
    public var puncRow = false
    public var chinOn = false
    /// iOS default chin height (design units on the 1637-wide canvas). Android's is 64, which is ~15 pt on a
    /// phone; iOS needs a taller chin: it keeps the key rows clear of the system's globe/dictation bar and the
    /// home indicator, and gives the thumb a resting strip. An explicit `chin_h` (including one restored
    /// from an Android backup) always wins; this is only the fallback.
    public static let defaultChinH = 120
    public var chinH = BoardConfig.defaultChinH
    public var chinMode = "off"
    public var chinText = ""
    public var chinHints = true
    /// `chin_bg`: "", "fret", "metal", a bundled photo name, a data-URL photo or a raw colour (see `ChinSkin`).
    public var chinBg = ""
    /// `chin_stickers`: JSON array of `{e,x,y,s,r}` (see `ChinSticker`).
    public var chinStickers = "[]"
    public var proUnlocked = false
    public var capsBar = true
    public var capsMode = "battery"
    public var capsColor: UInt32 = 0xFF3DA5FF
    public var battHighColor: UInt32 = 0xFF54E0B0
    public var battMidColor: UInt32 = 0xFFFFA43D
    public var battLowColor: UInt32 = 0xFFFF5C5C
    public var battHigh = 60
    public var battLow = 25
    // Landscape
    public var landLayout = "console"
    public var landSplit = 1.0
    // Function row
    public var rowItems: [String] = FunctionRowModel.parseTokens(nil)
    public var rowQuickGestures = false
    public var quickPullFx = "smoke"
    // Trackpad
    public var portCursor = "pad"
    public var trackpadMode = "optical"
    public var trackpadColorway = "dark"
    public var trackballChrome = "silver"
    public var trackballColor: UInt32?
    public var trackballLively = false
    public var padTint: UInt32?
    public var cursorColor: UInt32?
    public var cursorFinish: String?
    public var cursorRing: UInt32?
    public var padSens = 1.0
    public var padAccel = 0.5
    public var padSelectGestures = true
    public var padBloom = "keyboard"
    public var padBloomSize = 0.0
    public var padCornerPct = -1
    public var padShape = "rounded"
    public var holoTpadDiscreet = false
    public var joyStyle = "analog"
    // Behaviour
    public var longPressMs = 400
    public var dblTapMs = 300
    public var popupOn = true
    public var altGesture = "hold"
    public var glideColor: UInt32?
    public var glideLen = 1.0
    public var swipeAcross = "glide"
    /// Wipe-to-delete on backspace (`swipe_across != "off"`).
    public var scrubDelete: Bool { swipeAcross != "off" }
    /// Glide typing (`swipe_across == "glide"`).
    public var glideEnabled: Bool { swipeAcross == "glide" }
    public var reducedMotion = false
    public var spaceAnim = "none"
    public var keyLightEffect = "none"
    public var keyLightColor: UInt32?
    public var gestures = GestureConfig()
    public var ctrlCombos: [String: String] = ["a": "selectall", "c": "copy", "v": "paste", "x": "cut", "z": "undo", "y": "redo"]
    public var numpadScope = "payments"
    public var numpadStyle = "classic"

    public init() {}

    public static let keyStyles: Set<String> = ["soft", "sharp", "angled", "candy", "jelly", "holo", "stone", "chalk", "slate", "katli"]
    public static let legendStyles: Set<String> = ["printed", "blank", "braille", "stealth"]
    public static let glyphEffects: Set<String> = ["none", "glow", "gradient", "shimmer", "shift"]
    public static let spaceAnims: Set<String> = ["none", "glow", "pulse", "fire", "burst", "scene"]
    public static let keyLightEffects: Set<String> = ["none", "breathing", "splash", "gradient", "swirl"]
    public static let chinModes: Set<String> = ["off", "text", "marquee", "clock", "word", "meter", "eq"]
    public static let altGestures: Set<String> = ["hold", "doubletap", "swipe", "off"]
    public static let geometries: Set<String> = ["staggered", "ortho", "custom"]

    static func pick(_ v: String, _ allowed: Set<String>, _ def: String) -> String { allowed.contains(v) ? v : def }
    static func color(_ p: Prefs, _ key: String) -> UInt32? {
        let s = p.string(key, "").trimmingCharacters(in: .whitespaces)
        return s.isEmpty ? nil : BoardColor.hexOrNil(s)
    }

    public init(prefs p: Prefs) {
        colorway = p.string("colorway", "black")
        fretColorway = p.string("fret_colorway", "silver")
        keyStyle = Self.pick(p.string("key_style", "soft"), Self.keyStyles, "soft")
        legendStyle = Self.pick(p.string("legend_style", "printed"), Self.legendStyles, "printed")
        capSize = kclamp(p.float("cap_size", 1.0), 0.75, 1.15)
        primaryColor = Self.color(p, "primary_color") ?? 0xFFF2F2F2
        primaryEffect = Self.pick(p.string("primary_effect", "none"), Self.glyphEffects, "none")
        altColor = Self.color(p, "alt_color")
        altEffect = Self.pick(p.string("alt_effect", "none"), Self.glyphEffects, "none")
        glowColor = Self.color(p, "glow_color") ?? 0xFF8E7BFF
        glyphBright = kclamp(p.float("glyph_bright", 1.0), 0.3, 1.0)
        capsOnKeys = p.bool("caps_on_keys", true)
        showAltGlyphs = p.bool("os7_sym", true)
        modTint = p.bool("mod_tint", false)
        iconGlow = p.bool("icon_glow", true)
        rails = p.bool("rails_on", false)
        railShape = p.string("rail_shape", "round")
        stateGlyphs = p.bool("state_glyphs", false)

        layout = p.string("layout", "qwerty")
        let geo = Self.pick(p.string("layout_geometry", "staggered"), Self.geometries, "staggered")
        let grid = Self.customGridRows(p)
        if geo == "custom" && grid.isEmpty {
            let before = p.optionalString("layout_geometry_before_custom")
            layoutGeometry = (before == "staggered" || before == "ortho") ? before! : geo
        } else {
            layoutGeometry = geo
        }
        customGrid = layoutGeometry == "custom" ? grid : []
        if p.bool(KeymapModel.prefOn, false) {
            let raw = p.string(KeymapModel.prefKey, "")
            if !raw.trimmingCharacters(in: .whitespaces).isEmpty { keymap = KeymapModel.parse(raw).keymap }
        }
        fretH = p.int("fret_h", 28)
        rowGap = kclamp(p.int("row_gap", 8), 0, 60)
        keyH = p.float("key_h", 1.2)
        suggRow = p.bool("sugg_row", true)
        suggSize = p.float("sugg_size", 1.0)
        oneHandMult = p.int("one_hand_mult", 0)
        oneHandSide = p.string("one_hand_side", "right") == "left" ? "left" : "right"
        oneHandGesture = p.bool("one_hand_gesture", false)
        padGapTop = kclamp(p.int("pad_gap_top", 0), 0, 120)
        padGapBottom = kclamp(p.int("pad_gap_bottom", 0), 0, 120)
        adaptiveRow = p.bool("adaptive_row", false)
        symRow = p.bool("sym_row", false)
        puncRow = p.bool("punc_row", false)
        chinOn = p.bool("chin_on", false)
        chinH = p.int("chin_h", Self.defaultChinH)
        chinMode = Self.pick(p.string("chin_mode", "off"), Self.chinModes, "off")
        proUnlocked = p.bool("pro_unlocked", false)
        chinText = proUnlocked ? p.string("chin_text", "") : ""
        chinHints = p.bool("chin_hints", true)
        chinBg = p.string("chin_bg", "")
        chinStickers = p.string("chin_stickers", "[]")
        capsBar = p.bool("caps_bar", true)
        capsMode = p.string("caps_mode", "battery")
        capsColor = Self.color(p, "caps_color") ?? 0xFF3DA5FF
        battHighColor = Self.color(p, "batt_high_color") ?? 0xFF54E0B0
        battMidColor = Self.color(p, "batt_mid_color") ?? 0xFFFFA43D
        battLowColor = Self.color(p, "batt_low_color") ?? 0xFFFF5C5C
        battHigh = p.int("batt_high", 60)
        battLow = p.int("batt_low", 25)

        landLayout = p.string("land_layout", "console") == "linear" ? "linear" : "console"
        landSplit = kclamp(p.float("land_split", 1.0), 0.7, 1.3)

        portCursor = p.string("port_cursor", "pad")
        var tokens = FunctionRowModel.parseTokens(FunctionRowModel.rowItems(p))
        if portCursor == "off" { tokens.removeAll { $0 == "pad" } }
        rowItems = tokens
        rowQuickGestures = p.bool("row_quick_gestures", false)
        let qpDefault = colorway == "black" ? "smoke" : (colorway == "silver" ? "fog" : "glow")
        let qp = p.string("quick_pull_fx", qpDefault)
        quickPullFx = ["fog", "glow", "smoke", "material"].contains(qp) ? qp : "fog"

        trackpadMode = p.string("trackpad_mode", "optical")
        trackpadColorway = p.string("trackpad_colorway", "dark")
        trackballChrome = p.string("trackball_chrome", "silver")
        trackballColor = Self.color(p, "trackball_color")
        trackballLively = proUnlocked && p.bool("trackball_lively", false)
        padTint = Self.color(p, "pad_tint")
        let rawCursor = p.optionalString("cursor_color")
        if let rc = rawCursor, rc.hasPrefix("marble:") {
            cursorFinish = proUnlocked ? (rc.hasPrefix("marble:onyx") ? "onyx" : "pearl") : nil
            cursorColor = nil
        } else {
            cursorColor = Self.color(p, "cursor_color")
        }
        cursorRing = Self.color(p, "cursor_ring")
        padSens = kclamp(p.float("pad_sens", 1.0), 0.4, 2.2)
        padAccel = kclamp(p.float("pad_accel", 0.5), 0, 1)
        padSelectGestures = p.bool("pad_select_gestures", true)
        padBloom = TrackpadMath.normalizePadBloomMode(p.string("pad_bloom", "keyboard"))
        padBloomSize = p.float("pad_bloom_size", 0)
        let pct = p.contains("pad_corner_radius") ? p.int("pad_corner_radius", -1) : -1
        padCornerPct = (0...100).contains(pct) ? pct : -1
        padShape = p.string("pad_shape", "rounded") == "boxy" ? "boxy" : "rounded"
        holoTpadDiscreet = p.bool("holo_tpad_discreet", false)
        joyStyle = p.string("joy_style", "analog")

        longPressMs = kclamp(p.int("longpress_ms", 400), 150, 1200)
        dblTapMs = p.int("dbltap_ms", 300)
        popupOn = p.bool("popup_on", true)
        altGesture = Self.pick(p.string("alt_gesture", "hold"), Self.altGestures, "hold")
        glideColor = Self.color(p, "glide_color")
        glideLen = p.float("glide_len", 1.0)
        swipeAcross = p.string("swipe_across", "glide")
        reducedMotion = p.bool("reduced_motion", false)
        spaceAnim = Self.pick(p.string("space_anim", "none"), Self.spaceAnims, "none")
        keyLightEffect = Self.pick(p.string("key_light_effect", "none"), Self.keyLightEffects, "none")
        keyLightColor = Self.color(p, "key_light_color")
        gestures = GestureConfig(prefs: p)
        ctrlCombos = Self.ctrlCombos(p.string("ctrl_combos", ""))
        numpadScope = p.string("numpad_scope", "payments")
        numpadStyle = p.string("numpad_style", "classic")
    }

    /// `KbConfig.customGridRows`: the `custom_grid` JSON array, only when valid.
    public static func customGridRows(_ p: Prefs) -> [String] {
        let raw = p.string("custom_grid", "")
        guard !raw.trimmingCharacters(in: .whitespaces).isEmpty, let data = raw.data(using: .utf8),
              let arr = try? JSONSerialization.jsonObject(with: data) as? [Any] else { return [] }
        let rows = arr.map { ($0 as? String) ?? "" }
        return PortraitKeyPlan.validateCustomGrid(rows).0 ? rows : []
    }

    /// `KbConfig.ctrlCombosJson`, parsed.
    public static func ctrlCombos(_ raw: String) -> [String: String] {
        let def: [String: String] = ["a": "selectall", "c": "copy", "v": "paste", "x": "cut", "z": "undo", "y": "redo"]
        guard !raw.trimmingCharacters(in: .whitespaces).isEmpty, let data = raw.data(using: .utf8),
              let o = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return def }
        let actions: Set<String> = ["selectall", "copy", "paste", "cut", "undo", "redo"]
        var ok: [String: String] = [:]
        for (k, v) in o {
            let l = k.lowercased()
            if l.count == 1, let c = l.first, c >= "a", c <= "z", let a = v as? String, actions.contains(a) { ok[l] = a }
        }
        return ok.isEmpty ? def : ok
    }

    /// Whether the chin is drawn (`chinShown()`: chin_on, or always for non-Pro).
    public var chinShown: Bool { chinOn || !proUnlocked }

    /// The text the board types and shows uses this layout's three rows.
    public var letterRows: [[String]] { KeyLayouts.forName(layout).rows() }

    public func portraitInput(oneHandMult: Int? = nil, oneHandSide: String? = nil) -> PortraitGeometryInput {
        var i = PortraitGeometryInput()
        i.keyStyle = keyStyle; i.fretH = fretH; i.rowGap = rowGap; i.keyH = keyH
        i.suggRow = suggRow; i.suggSize = suggSize; i.rails = rails
        i.oneHandMult = oneHandMult ?? self.oneHandMult; i.oneHandSide = oneHandSide ?? self.oneHandSide
        i.padGapTop = padGapTop; i.padGapBottom = padGapBottom
        i.adaptiveRow = adaptiveRow; i.symRow = symRow; i.puncRow = puncRow
        i.layoutGeometry = layoutGeometry; i.chinShown = chinShown; i.chinH = chinH
        i.capsBar = capsBar; i.chinMode = chinMode
        return i
    }

    public func landportInput() -> LandportInput {
        var i = LandportInput()
        i.landLayout = landLayout; i.landSplit = landSplit
        i.portCursor = portCursor == "off" ? "off" : (portCursor == "orb" ? "orb" : "pad")
        let flat = customGrid.isEmpty ? nil : Self.flattenCustomGridForLandscape(customGrid)
        i.rows = flat ?? letterRows
        i.keyH = keyH
        i.quickRow = !LandportQuickRow.forConsole(rowItems).isEmpty
        return i
    }

    /// `KbConfig.flattenCustomGridForLandscape`.
    public static func flattenCustomGridForLandscape(_ rows: [String]) -> [[String]]? {
        if rows.isEmpty || !PortraitKeyPlan.validateCustomGrid(rows).0 { return nil }
        let flat = rows.flatMap(PortraitKeyPlan.customGridCells).filter { $0.count == 1 && $0.first!.isASCII && $0.first!.isUppercase }
        if flat.count != 26 { return nil }
        return [Array(flat[0..<10]), Array(flat[10..<19]), Array(flat[19..<26])]
    }

    /// The caps-lock LED / battery lamp colour (NativeKeyboardView.currentCapsTabColor).
    public func capsTabColor(batteryLevel: Double, capsLocked: Bool) -> UInt32 {
        guard capsMode == "battery", !capsLocked, batteryLevel >= 0 else { return capsColor }
        let pct = Int((batteryLevel * 100).rounded())
        if pct >= battHigh { return battHighColor }
        if pct <= battLow { return battLowColor }
        return battMidColor
    }
}
