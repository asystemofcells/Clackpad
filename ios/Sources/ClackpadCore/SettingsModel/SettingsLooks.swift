import Foundation

/// Guided setup's quick themes. Port of SettingsActivity.quickThemePresets: each preset
/// writes the FULL set of look-defining prefs so the result is deterministic.
public struct QuickTheme: Equatable, Sendable {
    public let id: String
    public let label: String
    public let blurb: String
    public let swatch: String
    public let colorway: String, keyStyle: String, fret: String, effect: String
    public let cursor: String, chinBg: String, ring: String, lively: Bool

    public static let rowDefault = RowItemsCodec.defaultRow

    public static let all: [QuickTheme] = [
        QuickTheme(id: "ortho", label: "Ortho", blurb: "All black, no shapes or frets", swatch: "#0E0E0E",
                   colorway: "black", keyStyle: "holo", fret: "silver", effect: "none", cursor: "pad", chinBg: "", ring: "", lively: false),
        QuickTheme(id: "classic", label: "Classic", blurb: "Silver frets, black keys, trackpad", swatch: "#1A1A1A",
                   colorway: "black", keyStyle: "soft", fret: "silver", effect: "none", cursor: "pad", chinBg: "", ring: "", lively: false),
        QuickTheme(id: "playful", label: "Playful", blurb: "Palm keys, trackball, shifting colours", swatch: "#E8E8EC",
                   colorway: "silver", keyStyle: "candy", fret: "silver", effect: "shift", cursor: "orb", chinBg: "", ring: "", lively: true),
        QuickTheme(id: "fast", label: "Fast", blurb: "Red keys, black frets, red chin, angled", swatch: "#C0392B",
                   colorway: "red", keyStyle: "angled", fret: "black", effect: "none", cursor: "pad", chinBg: "#8f1f14", ring: "", lively: false),
        QuickTheme(id: "vintage", label: "Vintage", blurb: "Grey, curve keys, silver-trim trackpad", swatch: "#7A7A7A",
                   colorway: "grey", keyStyle: "jelly", fret: "silver", effect: "none", cursor: "pad", chinBg: "", ring: "#c8c8cc", lively: false),
    ]

    public func apply(to p: Prefs) {
        p.set("colorway", colorway); p.set("key_style", keyStyle); p.set("fret_colorway", fret)
        p.set("chin_bg", chinBg); p.set("row_items", QuickTheme.rowDefault); p.set("port_cursor", cursor)
        p.set("cursor_ring", ring); p.set("cursor_color", ""); p.set("trackball_lively", lively)
        p.set("primary_effect", effect); p.set("alt_effect", effect)
    }

    public func matches(_ p: Prefs) -> Bool {
        p.string("colorway", "black") == colorway && p.string("key_style", "soft") == keyStyle
            && p.string("fret_colorway", "silver") == fret && p.string("port_cursor", "pad") == cursor
            && p.bool("trackball_lively", false) == lively && p.string("primary_effect", "none") == effect
    }
}

/// Colour-blind simulation matrices for the Settings preview only (never the real keyboard).
/// Verbatim from keyboard.html's feColorMatrix filters (Machado/Oliveira/Fairchild, sRGB).
public enum ColorBlindMatrix {
    /// Row-major 3x3 RGB matrix, or nil for "none".
    public static func matrix(_ mode: String) -> [Double]? {
        switch mode {
        case "deuteranopia": return [0.625, 0.375, 0, 0.7, 0.3, 0, 0, 0.3, 0.7]
        case "protanopia": return [0.567, 0.433, 0, 0.558, 0.442, 0, 0, 0.242, 0.758]
        case "tritanopia": return [0.95, 0.05, 0, 0, 0.433, 0.567, 0, 0.475, 0.525]
        default: return nil
        }
    }
    public static func apply(_ mode: String, r: Double, g: Double, b: Double) -> (Double, Double, Double) {
        guard let m = matrix(mode) else { return (r, g, b) }
        func c(_ v: Double) -> Double { min(1, max(0, v)) }
        return (c(m[0] * r + m[1] * g + m[2] * b), c(m[3] * r + m[4] * g + m[5] * b), c(m[6] * r + m[7] * g + m[8] * b))
    }
}

/// `#RRGGBB` helpers for the colour pickers (Android stores `String.format("#%06X")`).
public enum HexColor {
    public static func parse(_ s: String) -> (r: Double, g: Double, b: Double)? {
        var h = s.trimmingCharacters(in: .whitespaces)
        if h.hasPrefix("#") { h.removeFirst() }
        if h.count == 3 { h = h.map { "\($0)\($0)" }.joined() }
        if h.count == 8 { h = String(h.suffix(6)) }
        guard h.count == 6, let v = UInt32(h, radix: 16) else { return nil }
        return (Double((v >> 16) & 0xFF) / 255, Double((v >> 8) & 0xFF) / 255, Double(v & 0xFF) / 255)
    }
    public static func format(r: Double, g: Double, b: Double) -> String {
        func c(_ v: Double) -> Int { Int((min(1, max(0, v)) * 255).rounded()) }
        return String(format: "#%02X%02X%02X", c(r), c(g), c(b))
    }
    /// WCAG relative luminance and contrast ratio (SettingsActivity.contrastCheckHint).
    public static func luminance(_ s: String) -> Double? {
        guard let (r, g, b) = parse(s) else { return nil }
        func lin(_ c: Double) -> Double { c <= 0.03928 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4) }
        return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
    }
    public static func contrast(_ a: String, _ b: String) -> Double? {
        guard let la = luminance(a), let lb = luminance(b) else { return nil }
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
}

/// Clackpad Pro: the product, the perk list and the gate (BillingManager.kt + FEATURES.md §15).
public enum ProPerks {
    /// App Store product id (non-consumable). Android: Play SKU "clackpad_pro".
    public static let productID = "com.asoc.clackpad.pro"
    public static let prefKey = "pro_unlocked"
    public static let fallbackPrice = "$4.99"

    public static let perks: [String] = [
        "Hide the chin watermark, or engrave your own name",
        "Custom chin skins & your own background image",
        "Custom colours everywhere (keys, glow, trackball, caps LED)",
        "Custom key-press sounds",
        "Design your own key sounds and haptics in the Audio Effects & Haptics Workbench",
        "Marble & glowing trackball finishes",
        "On-device AI tools where supported, including translate as you type",
    ]

    public static func isPro(_ p: Prefs) -> Bool { p.bool(prefKey, false) }

    /// Whether a write of `value` to `spec` needs Pro (a custom colour = a value outside the presets).
    public static func requiresPro(_ spec: SettingSpec, value: String?) -> Bool {
        switch spec.pro {
        case .free: return false
        case .pro: return true
        case .customColour:
            guard let value else { return true }
            if case let .choice(_, opts, _) = spec.kind { return !opts.contains { $0.value.caseInsensitiveCompare(value) == .orderedSame } }
            return true
        }
    }

    /// Trackball finishes (SettingsActivity.cursorPlusPicker); `marble:*` are Pro.
    public static let trackballColours: [SettingOption] = [
        .init("#8E7BFF", "Violet", swatch: "#8E7BFF"), .init("#6e6e6e", "Graphite", swatch: "#6E6E6E"),
        .init("#E53935", "Red", swatch: "#E53935"), .init("#1E88E5", "Blue", swatch: "#1E88E5"),
        .init("#43A047", "Green", swatch: "#43A047"), .init("#F9A825", "Gold", swatch: "#F9A825"),
        .init("marble:pearl", "Pearl", swatch: "#EDEAF2"), .init("marble:onyx", "Onyx", swatch: "#1B1B22"),
    ]
    public static let padColours: [SettingOption] = [
        .init("#1c1c1c", "Black", swatch: "#1C1C1C"), .init("#3a3a3a", "Dark Grey", swatch: "#3A3A3A"),
        .init("#C9C9C9", "Silver", swatch: "#C9C9C9"), .init("#1E88E5", "Blue", swatch: "#1E88E5"),
        .init("#43A047", "Green", swatch: "#43A047"), .init("#8E7BFF", "Violet", swatch: "#8E7BFF"),
        .init("#D4AF37", "Gold", swatch: "#D4AF37"),
    ]
    public static let rings: [SettingOption] = [
        .init("#C9C9C9", "Silver", swatch: "#C9C9C9"), .init("#D4AF37", "Gold", swatch: "#D4AF37"),
        .init("#E8B4B8", "Rose", swatch: "#E8B4B8"), .init("#4A6FA5", "Cobalt", swatch: "#4A6FA5"),
        .init("#43A047", "Forest", swatch: "#43A047"), .init("#8E7BFF", "Violet", swatch: "#8E7BFF"),
    ]
}

/// The bundled Nooz model catalogue (assets/models_catalogue.json), shown as information
/// only: iOS has no runtime for these files. Port of ModelCatalogue.parseTiles' fields.
public struct ModelCatalogueEntry: Equatable, Sendable {
    public let id: String, name: String, kind: String
    public let params: String?, quant: String?, license: String?
    public let sizeBytes: Int64
    public let note: String

    public static func parse(_ data: Data) -> [ModelCatalogueEntry] {
        guard let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let models = root["models"] as? [[String: Any]] else { return [] }
        return models.compactMap { o in
            guard let id = o["id"] as? String, let name = o["name"] as? String else { return nil }
            return ModelCatalogueEntry(id: id, name: name, kind: o["kind"] as? String ?? "",
                                       params: o["params"] as? String, quant: o["quant"] as? String,
                                       license: o["license"] as? String,
                                       sizeBytes: (o["sizeBytes"] as? NSNumber)?.int64Value ?? 0,
                                       note: o["note"] as? String ?? "")
        }
    }

    public var sizeLabel: String {
        if sizeBytes <= 0 { return "size unknown" }
        let mb = Double(sizeBytes) / 1_000_000
        return mb >= 1000 ? String(format: "%.1f GB", mb / 1000) : String(format: "%.0f MB", mb)
    }
}
