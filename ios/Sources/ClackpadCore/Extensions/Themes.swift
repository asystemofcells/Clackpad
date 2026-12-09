import Foundation

/// WCAG contrast helpers for text on an accent / surface colour (ARGB `UInt32`). Kotlin source: AccentInk.kt.
public enum AccentInk {
    public static let MIN_CONTRAST = 3.0
    public static let SMALL_TEXT_CONTRAST = 4.5
    public static let NEAR_BLACK: UInt32 = 0xFF0B0B10
    public static let BLACK: UInt32 = 0xFF000000
    public static let WHITE: UInt32 = 0xFFFFFFFF
    private static func channel(_ c: UInt32) -> Double {
        let s = Double(c) / 255.0
        return s <= 0.03928 ? s / 12.92 : pow((s + 0.055) / 1.055, 2.4)
    }
    public static func luminance(_ color: UInt32) -> Double {
        0.2126 * channel((color >> 16) & 0xFF) + 0.7152 * channel((color >> 8) & 0xFF) + 0.0722 * channel(color & 0xFF)
    }
    public static func contrast(_ a: UInt32, _ b: UInt32) -> Double {
        let la = luminance(a), lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
    public static func onAccent(_ accent: UInt32) -> UInt32 { contrast(WHITE, accent) >= MIN_CONTRAST ? WHITE : NEAR_BLACK }
    public static func onAccentSmallText(_ accent: UInt32) -> UInt32 {
        if contrast(WHITE, accent) >= SMALL_TEXT_CONTRAST { return WHITE }
        if contrast(NEAR_BLACK, accent) >= SMALL_TEXT_CONTRAST { return NEAR_BLACK }
        return BLACK
    }
}

/// A validated `clackpad-theme/1` pack (colours are opaque ARGB after parsing). Kotlin source: ThemePack.kt.
public struct ThemePack: Equatable {
    public struct Palette: Equatable {
        public var background: UInt32? = nil, surface: UInt32? = nil, ink: UInt32? = nil
        public var accent: UInt32? = nil, accentInk: UInt32? = nil
        public var danger: UInt32? = nil, success: UInt32? = nil, warning: UInt32? = nil, hairline: UInt32? = nil
    }
    public struct Parametric: Equatable { public let form: String; public let radius: Float, depth: Float, bevel: Float }
    public struct Roles: Equatable {
        public var letters: UInt32? = nil, alt: UInt32? = nil, modifiers: UInt32? = nil
        public var cursor: UInt32? = nil, function: UInt32? = nil, space: UInt32? = nil
    }
    public struct Keys: Equatable {
        public var style: String? = nil
        public var parametric: Parametric? = nil
        public var colorway: String? = nil, fret: String? = nil, legend: String? = nil
        public var roles = Roles()
    }
    public struct Board: Equatable {
        public var texture: String? = nil, color: UInt32? = nil, image: String? = nil, imageDataUri: String? = nil
    }
    public struct Glow: Equatable { public var accent: UInt32? = nil, glide: UInt32? = nil, caps: UInt32? = nil }
    public struct Typography: Equatable { public var family: String? = nil }
    public struct Motion: Equatable {
        public var reduce = false, finish: String? = nil, tint: UInt32? = nil, calmMs: Int? = nil
    }

    public let id: String, name: String
    public var author = "", version = "1", description = ""
    public var palette = Palette(), keys = Keys(), board = Board(), glow = Glow(), type = Typography(), motion = Motion()

    public init(id: String, name: String) { self.id = id; self.name = name }

    public func resolvedKeyStyle() -> String? { keys.style ?? keys.parametric.map(ThemeLimits.quantise) }
    public func swatchColor() -> UInt32 {
        palette.accent ?? palette.surface ?? keys.colorway.flatMap { ThemeLimits.COLORWAY_SWATCH[$0] } ?? 0xFF8E7BFF
    }

    /// The keyboard prefs this theme overrides (Android `toPrefOverrides`), keys as in `clackpad_prefs`.
    public func toPrefOverrides() -> [String: Any] {
        var o: [String: Any] = [:]
        let hex = ThemeColor.hex
        if let c = glow.accent ?? palette.accent { o["glow_color"] = hex(c) }
        if let c = glow.glide ?? glow.accent ?? palette.accent { o["glide_color"] = hex(c) }
        if let c = glow.caps ?? keys.roles.modifiers { o["caps_color"] = hex(c) }
        if let c = keys.roles.letters ?? palette.ink { o["primary_color"] = hex(c) }
        if let c = keys.roles.alt { o["alt_color"] = hex(c) }
        if let c = keys.roles.cursor { o["cursor_color"] = hex(c) }
        if let c = palette.danger { o["batt_low_color"] = hex(c) }
        if let c = palette.warning { o["batt_mid_color"] = hex(c) }
        if let c = palette.success { o["batt_high_color"] = hex(c) }
        if let s = resolvedKeyStyle() { o["key_style"] = s }
        if let s = keys.colorway { o["colorway"] = s }
        if let s = keys.fret { o["fret_colorway"] = s }
        if let s = keys.legend { o["legend_style"] = s }
        if let u = board.imageDataUri { o["chin_bg"] = u }
        else if let t = board.texture { o["chin_bg"] = t }
        else if let c = board.color { o["chin_bg"] = hex(c) }
        else if let c = palette.surface { o["chin_bg"] = hex(c) }
        switch motion.finish {
        case "radiant":
            o["space_anim"] = "pulse"; o["key_light_effect"] = "breathing"
            if let c = motion.tint ?? glow.accent ?? palette.accent { o["key_light_color"] = hex(c) }
        case "reflective":
            o["space_anim"] = "none"; o["key_light_effect"] = "none"
        default: break
        }
        if motion.reduce { o["reduced_motion"] = true }
        return o
    }

    public static func parse(_ json: String) -> ThemeResult { ThemeParser.parseJson(json) }
    public static func fromDtcg(_ tokensJson: String, _ mapping: String) -> ThemeResult { ThemeDtcg.convert(tokensJson, mapping) }
}

/// Kotlin source: ThemePack.kt (`ThemeResult`).
public struct ThemeResult {
    public let pack: ThemePack?, errors: [String], warnings: [String]
    public var ok: Bool { pack != nil }
}

/// Kotlin source: ThemePack.kt (`ThemeLimits`) + KbConfig.kt (`KEY_STYLES`, `LIGHT_BOARD_STYLES`).
public enum ThemeLimits {
    public static let FORMAT = "clackpad-theme/1"
    public static let MAX_JSON_BYTES = 64 * 1024
    public static let MAX_IMAGE_BYTES = 200 * 1024
    public static let MAX_IMAGES = 2
    public static let MAX_ZIP_ENTRIES = 8
    public static let MAX_BUNDLE_BYTES = 512 * 1024
    public static let MIN_RADIUS: Float = 0
    public static let MAX_RADIUS: Float = 16
    public static let MAX_CALM_MS = 2000
    public static let MIN_INK_CONTRAST = 4.5
    public static let ID_PATTERN = "^[a-z0-9][a-z0-9._-]{1,47}$"
    static let idRe = DataText.regex(ID_PATTERN)
    static let imagePathRe = DataText.regex("^images/[A-Za-z0-9._-]{1,60}\\.(png|jpg|jpeg|webp)$")
    public static let COLORWAYS: Set<String> = ["silver", "black", "violet", "forest", "red", "grey"]
    public static let FRETS: Set<String> = ["silver", "black", "violet", "forest", "gold"]
    public static let CHIN_TEXTURES: Set<String> = ["leather", "carbon", "marble", "wood", "metal", "glass", "fret"]
    public static let LEGENDS: Set<String> = ["printed", "blank", "braille", "stealth"]
    public static let FINISHES: Set<String> = ["reflective", "radiant"]
    public static let FONT_FAMILIES: Set<String> = ["sans", "serif", "mono"]
    public static let FORMS: Set<String> = ["flat", "raised"]
    public static let KEY_STYLES: Set<String> = ["soft", "sharp", "angled", "candy", "jelly", "holo", "stone", "chalk", "slate", "katli"]
    public static let LIGHT_BOARD_STYLES: Set<String> = ["chalk", "katli"]
    public static let COLORWAY_SWATCH: [String: UInt32] = [
        "black": 0xFF161616, "silver": 0xFFC9C9C9, "violet": 0xFF8E7BFF, "forest": 0xFF3F7D56, "red": 0xFFC0392B, "grey": 0xFF7A7A7A,
    ]
    public static func isValidId(_ id: String) -> Bool { DataText.matches(idRe, id) }
    public static func quantise(_ p: ThemePack.Parametric) -> String {
        if p.form == "flat" { return p.radius <= 3 ? "sharp" : "soft" }
        if p.radius > 8 && p.depth >= 0.5 { return "jelly" }
        if p.radius <= 3 && p.bevel >= 0.5 { return "angled" }
        return "soft"
    }
    public static func faceFor(_ style: String?) -> UInt32 {
        if let s = style, LIGHT_BOARD_STYLES.contains(s) { return 0xFFF5F3ED }
        return 0xFF1A1A1C
    }
}

/// CSS-ish colour parsing and compositing. Kotlin source: ThemePack.kt (`ThemeColor`).
public enum ThemeColor {
    private static let rgbaRe = DataText.regex("^rgba?\\(\\s*(\\d{1,3})\\s*[, ]\\s*(\\d{1,3})\\s*[, ]\\s*(\\d{1,3})\\s*(?:[,/]\\s*([0-9]*\\.?[0-9]+)\\s*)?\\)$")

    public static func parse(_ s: String) -> UInt32? {
        let t = DataChars.trim(s).lowercased()
        if t.hasPrefix("#") {
            let h = Array(t.dropFirst())
            guard h.allSatisfy({ ("0"..."9").contains($0) || ("a"..."f").contains($0) }) else { return nil }
            func dbl(_ cs: ArraySlice<Character>) -> String { cs.map { "\($0)\($0)" }.joined() }
            let x: String
            switch h.count {
            case 3: x = "ff" + dbl(h[0..<3])
            case 4: x = "\(h[3])\(h[3])" + dbl(h[0..<3])
            case 6: x = "ff" + String(h)
            case 8: x = String(h[6..<8]) + String(h[0..<6])
            default: return nil
            }
            return UInt32(x, radix: 16)
        }
        guard let m = DataText.first(rgbaRe, t), DataText.matches(rgbaRe, t) else { return nil }
        guard let r = Int(DataText.group(m, 1, t) ?? ""), let g = Int(DataText.group(m, 2, t) ?? ""), let b = Int(DataText.group(m, 3, t) ?? "") else { return nil }
        if r > 255 || g > 255 || b > 255 { return nil }
        var a: Float = 1
        if let s = DataText.group(m, 4, t), !s.isEmpty { a = Float(s) ?? 1 }
        if a < 0 || a > 1 { return nil }
        let alpha = UInt32(truncatingIfNeeded: Int((a * 255 + 0.5).rounded(.down)))
        return (alpha << 24) | (UInt32(r) << 16) | (UInt32(g) << 8) | UInt32(b)
    }
    public static func hex(_ argb: UInt32) -> String { String(format: "#%06X", argb & 0xFFFFFF) }
    /// [fg] composited over opaque [bg].
    public static func over(_ fg: UInt32, _ bg: UInt32) -> UInt32 {
        let a = Float(fg >> 24) / 255
        func ch(_ shift: UInt32) -> UInt32 {
            let f = Float((fg >> shift) & 0xFF), b = Float((bg >> shift) & 0xFF)
            return UInt32(max(0, Int((f * a + b * (1 - a) + 0.5).rounded(.down))))
        }
        return 0xFF00_0000 | (ch(16) << 16) | (ch(8) << 8) | ch(0)
    }
}

/// Java/org.json number helpers shared by the theme and extension validators.
enum DJNum {
    /// `v is Int` (a JSON integer that fits in 32 bits).
    static func jint(_ v: DJValue?) -> Int? {
        if case .int(let i)? = v, i >= Int64(Int32.min), i <= Int64(Int32.max) { return Int(i) }
        return nil
    }
}

/// Parses and validates `clackpad-theme/1` JSON or `.cptheme` zip bundles, with contrast auto-correction.
/// Kotlin source: ThemePack.kt (`ThemeParser`).
public enum ThemeParser {
    public static func parseBundle(_ bytes: [UInt8]) -> ThemeResult {
        if bytes.count > ThemeLimits.MAX_BUNDLE_BYTES { return ThemeResult(pack: nil, errors: ["file is larger than \(ThemeLimits.MAX_BUNDLE_BYTES / 1024) KB"], warnings: []) }
        let isZip = bytes.count > 4 && bytes[0] == 0x50 && bytes[1] == 0x4B
        if !isZip { return parseJson(String(decoding: bytes, as: UTF8.self)) }
        var warnings: [String] = []
        var json: String?
        var images: [String: [UInt8]] = [:]
        var total = 0
        guard let zip = try? DataZipReader(bytes: bytes) else { return ThemeResult(pack: nil, errors: ["not a readable .cptheme archive"], warnings: warnings) }
        var n = 0
        for e in zip.entries {
            n += 1
            if n > ThemeLimits.MAX_ZIP_ENTRIES { return ThemeResult(pack: nil, errors: ["too many files in the theme (max \(ThemeLimits.MAX_ZIP_ENTRIES))"], warnings: warnings) }
            if e.name.hasSuffix("/") { continue }
            let name = e.name
            let cap: Int
            if name == "theme.json" { cap = ThemeLimits.MAX_JSON_BYTES }
            else if DataText.matches(ThemeLimits.imagePathRe, name) && images.count < ThemeLimits.MAX_IMAGES { cap = ThemeLimits.MAX_IMAGE_BYTES }
            else { warnings.append("file '\(name)' ignored"); continue }
            let data: [UInt8]
            do { data = try zip.read(e, limit: cap) } catch {
                if case DataInflateError.tooLarge = error { return ThemeResult(pack: nil, errors: ["'\(name)' is larger than \(cap / 1024) KB"], warnings: warnings) }
                return ThemeResult(pack: nil, errors: ["not a readable .cptheme archive"], warnings: warnings)
            }
            total += data.count
            if data.count > cap { return ThemeResult(pack: nil, errors: ["'\(name)' is larger than \(cap / 1024) KB"], warnings: warnings) }
            if total > ThemeLimits.MAX_BUNDLE_BYTES { return ThemeResult(pack: nil, errors: ["theme expands past \(ThemeLimits.MAX_BUNDLE_BYTES / 1024) KB"], warnings: warnings) }
            if name == "theme.json" { json = String(decoding: data, as: UTF8.self) } else { images[name] = data }
        }
        guard let j = json else { return ThemeResult(pack: nil, errors: ["theme.json missing from the archive"], warnings: warnings) }
        let r = parseJson(j, images: images)
        return ThemeResult(pack: r.pack, errors: r.errors, warnings: warnings + r.warnings)
    }

    private final class Ctx {
        var errors: [String] = []
        var warnings: [String] = []
        func known(_ o: DJObject, _ prefix: String, _ keys: Set<String>) {
            for k in o.keys where !keys.contains(k) { warnings.append("unknown key '\(prefix)\(k)' ignored") }
        }
        func expectObjectOrAbsent(_ root: DJObject, _ key: String) {
            if let v = root[key], v.objectValue == nil { errors.append("\(key): expected an object") }
        }
        func isISOControl(_ s: String) -> Bool { s.utf16.contains { $0 < 0x20 || ($0 >= 0x7F && $0 <= 0x9F) } }
        func str(_ o: DJObject, _ key: String, _ max: Int, required: Bool = false, path: String? = nil) -> String? {
            let path = path ?? key
            guard let v = o[key], !v.isNull else { if required { errors.append("\(path): required") }; return nil }
            guard let s = v.stringValue else { errors.append("\(path): expected a string"); return nil }
            if DataText.len(s) > max { errors.append("\(path): longer than \(max) characters"); return nil }
            if isISOControl(s) { errors.append("\(path): control characters"); return nil }
            return s
        }
        func color(_ o: DJObject, _ path: String, _ key: String) -> UInt32? {
            guard let v = o[key], !v.isNull else { return nil }
            guard let s = v.stringValue else { errors.append("\(path): expected a colour string"); return nil }
            guard let c = ThemeColor.parse(s) else { errors.append("\(path): '\(s)' is not a colour (#rgb, #rrggbb, #rrggbbaa, rgb(), rgba())"); return nil }
            return c
        }
        func enumv(_ o: DJObject, _ path: String, _ key: String, _ allowed: Set<String>) -> String? {
            guard let v = o[key], !v.isNull else { return nil }
            guard let s = v.stringValue, allowed.contains(s) else {
                errors.append("\(path): must be one of [\(allowed.sorted().joined(separator: ", "))]"); return nil
            }
            return s
        }
        func num(_ o: DJObject, _ path: String, _ key: String, _ lo: Float, _ hi: Float) -> Float? {
            guard let v = o[key], !v.isNull else { return nil }
            guard let d = v.doubleValue, !Float(d).isNaN, Float(d) >= lo, Float(d) <= hi else {
                errors.append("\(path): number in \(jfloat(lo))..\(jfloat(hi))"); return nil
            }
            return Float(d)
        }
        func jfloat(_ f: Float) -> String { f == f.rounded() ? String(format: "%.1f", f) : "\(f)" }
    }

    public static func parseJson(_ text: String, images: [String: [UInt8]] = [:]) -> ThemeResult {
        if text.utf8.count > ThemeLimits.MAX_JSON_BYTES { return ThemeResult(pack: nil, errors: ["theme.json is larger than \(ThemeLimits.MAX_JSON_BYTES / 1024) KB"], warnings: []) }
        let root: DJObject
        do { root = try DJParser.object(text) } catch {
            if case DJError.tooDeep = error { return ThemeResult(pack: nil, errors: ["nested too deeply"], warnings: []) }
            return ThemeResult(pack: nil, errors: ["not valid JSON"], warnings: [])
        }
        let c = Ctx()
        c.known(root, "", ["format", "id", "name", "author", "version", "description", "palette", "keys", "board", "glow", "type", "motion"])
        let fmt = root.optString("format", "")
        if fmt != ThemeLimits.FORMAT { return ThemeResult(pack: nil, errors: ["unsupported format '\(fmt)', expected \(ThemeLimits.FORMAT)"], warnings: c.warnings) }
        let id = c.str(root, "id", 48, required: true)
        if let id, !ThemeLimits.isValidId(id) { c.errors.append("id: must match \(ThemeLimits.ID_PATTERN)") }
        let name = c.str(root, "name", 40, required: true).map(DataChars.trim)
        if let name, name.isEmpty { c.errors.append("name: empty") }
        let author = c.str(root, "author", 60) ?? ""
        let version = c.str(root, "version", 16) ?? "1"
        let description = c.str(root, "description", 140) ?? ""

        var pal = ThemePack.Palette()
        if let o = root.optObject("palette") {
            c.known(o, "palette.", ["background", "surface", "ink", "accent", "accent-ink", "danger", "success", "warning", "hairline"])
            pal.background = c.color(o, "palette.background", "background"); pal.surface = c.color(o, "palette.surface", "surface")
            pal.ink = c.color(o, "palette.ink", "ink"); pal.accent = c.color(o, "palette.accent", "accent")
            pal.accentInk = c.color(o, "palette.accent-ink", "accent-ink")
            pal.danger = c.color(o, "palette.danger", "danger"); pal.success = c.color(o, "palette.success", "success")
            pal.warning = c.color(o, "palette.warning", "warning"); pal.hairline = c.color(o, "palette.hairline", "hairline")
        } else { c.expectObjectOrAbsent(root, "palette") }

        var keys = ThemePack.Keys()
        if let o = root.optObject("keys") {
            c.known(o, "keys.", ["style", "colorway", "fret", "legend", "roles"])
            var style: String?
            var param: ThemePack.Parametric?
            switch o["style"] {
            case nil, .null?: break
            case .string(let s)?:
                if ThemeLimits.KEY_STYLES.contains(s) { style = s } else { c.errors.append("keys.style: '\(s)' is not one of [\(ThemeLimits.KEY_STYLES.sorted().joined(separator: ", "))]") }
            case .object(let s)?:
                c.known(s, "keys.style.", ["type", "form", "radius", "depth", "bevel"])
                if s.optString("type") != "parametric" { c.errors.append("keys.style.type: must be \"parametric\"") }
                let form = s.optString("form", "")
                if !ThemeLimits.FORMS.contains(form) { c.errors.append("keys.style.form: must be flat or raised") }
                let r = c.num(s, "keys.style.radius", "radius", ThemeLimits.MIN_RADIUS, ThemeLimits.MAX_RADIUS)
                let d = c.num(s, "keys.style.depth", "depth", 0, 1) ?? 0
                let b = c.num(s, "keys.style.bevel", "bevel", 0, 1) ?? 0
                if r == nil && !s.has("radius") { c.errors.append("keys.style.radius: required") }
                if ThemeLimits.FORMS.contains(form), let r { param = ThemePack.Parametric(form: form, radius: r, depth: d, bevel: b) }
            default: c.errors.append("keys.style: expected a name or a parametric object")
            }
            var roles = ThemePack.Roles()
            if let r = o.optObject("roles") {
                c.known(r, "keys.roles.", ["letters", "alt", "modifiers", "cursor", "function", "space"])
                roles.letters = c.color(r, "keys.roles.letters", "letters"); roles.alt = c.color(r, "keys.roles.alt", "alt")
                roles.modifiers = c.color(r, "keys.roles.modifiers", "modifiers"); roles.cursor = c.color(r, "keys.roles.cursor", "cursor")
                roles.function = c.color(r, "keys.roles.function", "function"); roles.space = c.color(r, "keys.roles.space", "space")
            }
            keys = ThemePack.Keys(style: style, parametric: param,
                                  colorway: c.enumv(o, "keys.colorway", "colorway", ThemeLimits.COLORWAYS),
                                  fret: c.enumv(o, "keys.fret", "fret", ThemeLimits.FRETS),
                                  legend: c.enumv(o, "keys.legend", "legend", ThemeLimits.LEGENDS), roles: roles)
        } else { c.expectObjectOrAbsent(root, "keys") }

        var board = ThemePack.Board()
        if let o = root.optObject("board") {
            c.known(o, "board.", ["texture", "color", "image"])
            let texture = c.enumv(o, "board.texture", "texture", ThemeLimits.CHIN_TEXTURES)
            let color = c.color(o, "board.color", "color")
            let image = c.str(o, "image", 80, path: "board.image")
            var uri: String?
            if let image {
                if !DataText.matches(ThemeLimits.imagePathRe, image) {
                    c.errors.append("board.image: must be a bundled path like images/chin.png (no URLs, no '..')")
                } else if let bytes = images[image] {
                    if bytes.count > ThemeLimits.MAX_IMAGE_BYTES { c.errors.append("board.image: \(bytes.count / 1024) KB exceeds \(ThemeLimits.MAX_IMAGE_BYTES / 1024) KB") }
                    else if let mime = sniffImage(bytes) { uri = "url(data:\(mime);base64," + Data(bytes).base64EncodedString() + ")" }
                    else { c.errors.append("board.image: not a PNG/JPEG/WebP file") }
                } else { c.errors.append("board.image: '\(image)' is not in the bundle") }
            }
            if [texture as Any?, color as Any?, image as Any?].compactMap({ $0 }).count > 1 {
                c.warnings.append("board: texture, color and image are alternatives; the image wins, then texture, then color")
            }
            board = ThemePack.Board(texture: texture, color: color, image: image, imageDataUri: uri)
        } else { c.expectObjectOrAbsent(root, "board") }

        var glow = ThemePack.Glow()
        if let o = root.optObject("glow") {
            c.known(o, "glow.", ["accent", "glide", "caps"])
            glow = ThemePack.Glow(accent: c.color(o, "glow.accent", "accent"), glide: c.color(o, "glow.glide", "glide"), caps: c.color(o, "glow.caps", "caps"))
        } else { c.expectObjectOrAbsent(root, "glow") }

        var type = ThemePack.Typography()
        if let o = root.optObject("type") {
            c.known(o, "type.", ["family"])
            type = ThemePack.Typography(family: c.enumv(o, "type.family", "family", ThemeLimits.FONT_FAMILIES))
        } else { c.expectObjectOrAbsent(root, "type") }

        var motion = ThemePack.Motion()
        if let o = root.optObject("motion") {
            c.known(o, "motion.", ["reduce", "finish", "tint", "calm-ms"])
            var reduce = false
            if let r = o["reduce"] { if let b = r.boolValue { reduce = b } else { c.errors.append("motion.reduce: expected true/false") } }
            var calm: Int?
            if let cv = o["calm-ms"] {
                if let n = cv.doubleValue, n >= 0, n <= Double(ThemeLimits.MAX_CALM_MS) { calm = Int(n) } else { c.errors.append("motion.calm-ms: 0..\(ThemeLimits.MAX_CALM_MS)") }
            }
            motion = ThemePack.Motion(reduce: reduce, finish: c.enumv(o, "motion.finish", "finish", ThemeLimits.FINISHES), tint: c.color(o, "motion.tint", "tint"), calmMs: calm)
        } else { c.expectObjectOrAbsent(root, "motion") }

        if !c.errors.isEmpty { return ThemeResult(pack: nil, errors: c.errors, warnings: c.warnings) }

        let resolvedStyle = keys.style ?? keys.parametric.map(ThemeLimits.quantise)
        let canvas = ThemeColor.over(pal.background ?? 0xFF000000, 0xFF000000)
        let surfaceOpaque = pal.surface.map { ThemeColor.over($0, canvas) }
        if let pink = pal.ink, let surf = surfaceOpaque {
            let ink = ThemeColor.over(pink, surf)
            let cr = AccentInk.contrast(ink, surf)
            if cr < ThemeLimits.MIN_INK_CONTRAST {
                let fixed = AccentInk.onAccentSmallText(surf)
                c.warnings.append("palette.ink: \(fmt2(cr)):1 on palette.surface is under \(ThemeLimits.MIN_INK_CONTRAST):1; auto-corrected to \(ThemeColor.hex(fixed))")
                pal.ink = fixed
            }
        }
        if let legendInk = keys.roles.letters ?? pal.ink {
            let face = ThemeLimits.faceFor(resolvedStyle)
            let ink = ThemeColor.over(legendInk, face)
            let cr = AccentInk.contrast(ink, face)
            if cr < AccentInk.MIN_CONTRAST {
                let fixed = AccentInk.onAccentSmallText(face)
                c.warnings.append("legend ink \(ThemeColor.hex(legendInk)): \(fmt2(cr)):1 on the \(resolvedStyle ?? "default") key face is under \(AccentInk.MIN_CONTRAST):1; auto-corrected to \(ThemeColor.hex(fixed))")
                if keys.roles.letters != nil { keys.roles.letters = fixed } else { pal.ink = fixed }
            }
        }
        if let accent = glow.accent ?? pal.accent {
            let opaque = ThemeColor.over(accent, canvas)
            if let given = pal.accentInk.map({ ThemeColor.over($0, opaque) }), AccentInk.contrast(given, opaque) < AccentInk.MIN_CONTRAST {
                let fixed = AccentInk.onAccent(opaque)
                c.warnings.append("palette.accent-ink: under \(AccentInk.MIN_CONTRAST):1 on the accent; auto-corrected to \(ThemeColor.hex(fixed))")
                pal.accentInk = fixed
            }
        }
        func solid(_ x: UInt32?) -> UInt32? { x.map { ThemeColor.over($0, canvas) } }
        pal.ink = pal.ink.map { ThemeColor.over($0, surfaceOpaque ?? canvas) }
        pal.surface = surfaceOpaque
        pal.accent = solid(pal.accent); pal.danger = solid(pal.danger); pal.success = solid(pal.success); pal.warning = solid(pal.warning)
        glow = ThemePack.Glow(accent: solid(glow.accent), glide: solid(glow.glide), caps: solid(glow.caps))
        keys.roles = ThemePack.Roles(letters: solid(keys.roles.letters), alt: solid(keys.roles.alt), modifiers: solid(keys.roles.modifiers),
                                     cursor: solid(keys.roles.cursor), function: solid(keys.roles.function), space: solid(keys.roles.space))
        board.color = solid(board.color)
        motion.tint = solid(motion.tint)
        var pack = ThemePack(id: id!, name: name!)
        pack.author = author; pack.version = version; pack.description = description
        pack.palette = pal; pack.keys = keys; pack.board = board; pack.glow = glow; pack.type = type; pack.motion = motion
        return ThemeResult(pack: pack, errors: [], warnings: c.warnings)
    }

    private static func fmt2(_ d: Double) -> String { String(format: "%.2f", d) }

    static func sniffImage(_ b: [UInt8]) -> String? {
        if b.count > 8 && b[0] == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47 { return "image/png" }
        if b.count > 3 && b[0] == 0xFF && b[1] == 0xD8 && b[2] == 0xFF { return "image/jpeg" }
        if b.count > 12 && b[0..<4].elementsEqual("RIFF".utf8) && b[8..<12].elementsEqual("WEBP".utf8) { return "image/webp" }
        return nil
    }
}

/// Converts W3C design tokens (DTCG) plus a mapping into a `clackpad-theme/1` pack. Kotlin source: ThemeDtcg.kt.
public enum ThemeDtcg {
    public static func convert(_ tokensJson: String, _ mapping: String) -> ThemeResult {
        var warnings: [String] = []
        let tokens: DJObject, map: DJObject
        do { tokens = try DJParser.object(tokensJson) } catch {
            return ThemeResult(pack: nil, errors: [isDeep(error) ? "tokens: nested too deeply" : "tokens: not valid JSON"], warnings: warnings)
        }
        do { map = try DJParser.object(mapping) } catch {
            return ThemeResult(pack: nil, errors: [isDeep(error) ? "mapping: nested too deeply" : "mapping: not valid JSON"], warnings: warnings)
        }
        var pack = DJObject([("format", .string(ThemeLimits.FORMAT))])
        if let m = map.optObject("meta") {
            for k in ["id", "name", "author", "version", "description"] { if let v = m[k] { pack[k] = v } }
        }
        if let m = map.optObject("map") {
            for target in m.keys {
                let src = m.optString(target)
                guard let token = lookup(tokens, src) else { warnings.append("map: token '\(src)' not found (for \(target))"); continue }
                guard let v = value(tokens, token, target, &warnings) else { warnings.append("map: token '\(src)' could not be converted for \(target)"); continue }
                setPath(&pack, target.split(separator: ".", omittingEmptySubsequences: false).map(String.init), v)
            }
        }
        if let s = map.optObject("set") {
            for (k, v) in s.entries { setPath(&pack, k.split(separator: ".", omittingEmptySubsequences: false).map(String.init), v) }
        }
        if var keys = pack.optObject("keys"), var st = keys.optObject("style") {
            if !st.has("type") { st.put("type", "parametric") }
            if !st.has("form") { st.put("form", "flat") }
            keys["style"] = .object(st); pack["keys"] = .object(keys)
        }
        let r = ThemeParser.parseJson(DJWriter.write(pack))
        return ThemeResult(pack: r.pack, errors: r.errors, warnings: warnings + r.warnings)
    }

    private static func isDeep(_ e: Error) -> Bool { if case DJError.tooDeep = e { return true }; return false }

    private static func lookup(_ root: DJObject, _ path: String) -> DJObject? {
        var cur = root
        for seg in path.split(separator: ".", omittingEmptySubsequences: false) {
            guard let n = cur.optObject(String(seg)) else { return nil }
            cur = n
        }
        return cur.has("$value") ? cur : nil
    }

    private static let numRe = DataText.regex("-?\\d+(?:\\.\\d+)?")

    private static func value(_ root: DJObject, _ token: DJObject, _ target: String, _ warnings: inout [String]) -> DJValue? {
        var t = token
        var hops = 0
        while true {
            if let raw = t["$value"]?.stringValue, raw.hasPrefix("{"), raw.hasSuffix("}") {
                hops += 1
                if hops > 8 { return nil }
                guard let n = lookup(root, String(raw.dropFirst().dropLast())) else { return nil }
                t = n
            } else { break }
        }
        let raw = t["$value"]
        let type = t.optString("$type", "")
        switch type {
        case "color": return raw?.stringValue.map { .string($0) }
        case "dimension", "duration", "number", "fontWeight":
            if let d = raw?.doubleValue { return .double(d) }
            if var s = raw?.stringValue.map(DataChars.trim) {
                if s.hasSuffix("px") { s.removeLast(2) }
                if s.hasSuffix("ms") { s.removeLast(2) }
                return Double(s).map { .double($0) }
            }
            return nil
        case "shadow":
            var lengths = raw?.stringValue ?? ""
            if let r = lengths.range(of: "rgba") { lengths = String(lengths[..<r.lowerBound]) }
            if let r = lengths.range(of: "#") { lengths = String(lengths[..<r.lowerBound]) }
            let nums = DataText.all(numRe, lengths).compactMap { Double((lengths as NSString).substring(with: $0.range)) }
            if nums.count < 3 { return nil }
            return .double(min(1, max(0, nums[2] / 32.0)))
        case "fontFamily":
            let first = String((raw?.stringValue ?? "").lowercased().split(separator: ",", omittingEmptySubsequences: false).first ?? "")
            if first.contains("mono") { return .string("mono") }
            if first.contains("serif") && !first.contains("sans") { return .string("serif") }
            return .string("sans")
        default:
            warnings.append("map: unsupported $type '\(type)' for \(target)")
            return nil
        }
    }

    private static func setPath(_ obj: inout DJObject, _ segs: [String], _ v: DJValue) {
        guard let first = segs.first else { return }
        if segs.count == 1 { obj[first] = v; return }
        var child = obj.optObject(first) ?? DJObject()
        setPath(&child, Array(segs.dropFirst()), v)
        obj[first] = .object(child)
    }
}

/// Kotlin source: ThemeRegistry.kt (`ThemeSource`).
public enum ThemeSource { case builtin, imported, `extension` }

/// Kotlin source: ThemeRegistry.kt (`ThemeEntry`).
public final class ThemeEntry {
    public let pack: ThemePack, source: ThemeSource, owner: String
    public lazy var overrides: [String: Any] = pack.toPrefOverrides()
    init(_ pack: ThemePack, _ source: ThemeSource, _ owner: String = "") { self.pack = pack; self.source = source; self.owner = owner }
}

/// Every known theme pack by id: the built-ins, imported `.cptheme` files and extension themes.
/// Kotlin source: ThemeRegistry.kt.
public enum ThemeRegistry {
    public static let DEFAULT_ID = "default"
    private static let lock = NSRecursiveLock()
    nonisolated(unsafe) private static var entries: [String: ThemeEntry] = [:]
    nonisolated(unsafe) private static var order: [String] = []
    nonisolated(unsafe) private static var booted = false
    nonisolated(unsafe) public private(set) static var version = 0
    private static let FMT = "\"format\":\"\(ThemeLimits.FORMAT)\""
    static let BUILTIN_JSON = [
        "{\(FMT),\"id\":\"default\",\"name\":\"Default\"}",
        "{\(FMT),\"id\":\"stone\",\"name\":\"Stone\",\"keys\":{\"style\":\"stone\",\"colorway\":\"black\"}}",
        "{\(FMT),\"id\":\"candy\",\"name\":\"Candy\",\"keys\":{\"style\":\"candy\",\"colorway\":\"silver\"}}",
        "{\(FMT),\"id\":\"chalk\",\"name\":\"Chalk\",\"keys\":{\"style\":\"chalk\"}}",
    ]

    private static func boot() {
        if booted { return }
        booted = true
        for j in BUILTIN_JSON { if let p = ThemeParser.parseJson(j).pack { put(ThemeEntry(p, .builtin)) } }
    }
    private static func put(_ e: ThemeEntry) {
        if entries[e.pack.id] == nil { order.append(e.pack.id) }
        entries[e.pack.id] = e
    }
    private static func locked<T>(_ f: () -> T) -> T { lock.lock(); defer { lock.unlock() }; boot(); return f() }

    @discardableResult
    public static func register(_ pack: ThemePack, source: ThemeSource, owner: String = "") -> Bool {
        locked {
            if !ThemeLimits.isValidId(pack.id) { return false }
            if let old = entries[pack.id], old.source == .builtin || old.owner != owner || old.source != source { return false }
            put(ThemeEntry(pack, source, owner))
            version += 1
            return true
        }
    }
    @discardableResult
    public static func unregister(_ id: String) -> Bool {
        locked {
            guard let e = entries[id], e.source != .builtin else { return false }
            entries[id] = nil; order.removeAll { $0 == id }; version += 1
            return true
        }
    }
    @discardableResult
    public static func unregisterOwner(_ owner: String) -> Int {
        locked {
            let ids = order.filter { entries[$0]?.source == .extension && entries[$0]?.owner == owner }
            for id in ids { entries[id] = nil }
            order.removeAll { ids.contains($0) }
            if !ids.isEmpty { version += 1 }
            return ids.count
        }
    }
    public static func get(_ id: String) -> ThemeEntry? { locked { entries[id] } }
    public static func all() -> [ThemeEntry] { locked { order.compactMap { entries[$0] } } }

    /// Test seam: back to the built-ins only.
    static func resetForTest() { lock.lock(); entries = [:]; order = []; booted = false; version += 1; lock.unlock() }
}

/// Kotlin source: ThemeStore.kt (`InstallResult`).
public struct ThemeInstallResult {
    public let pack: ThemePack?, errors: [String], warnings: [String]
    public var ok: Bool { pack != nil }
}

/// Imported `.cptheme` files in `AppGroup.directory(.themes)`, registered with [ThemeRegistry].
/// Kotlin source: ThemeStore.kt.
public final class ThemeStore {
    public static let EXT = ".cptheme"
    public static let MAX_INSTALLED = 32
    public static let ACTIVE_KEY = "theme_active"
    public let dir: URL
    public init(dir: URL) { self.dir = dir }
    public static func shared() -> ThemeStore { ThemeStore(dir: AppGroup.directory(.themes)) }

    private func file(_ id: String) -> URL { dir.appendingPathComponent(id + ThemeStore.EXT) }

    public func install(_ bytes: [UInt8], source: ThemeSource = .imported, owner: String = "") -> ThemeInstallResult {
        if source == .builtin { return ThemeInstallResult(pack: nil, errors: ["built-in themes cannot be installed"], warnings: []) }
        let r = ThemeParser.parseBundle(bytes)
        guard let pack = r.pack else { return ThemeInstallResult(pack: nil, errors: r.errors, warnings: r.warnings) }
        if source == .imported && count() >= ThemeStore.MAX_INSTALLED && !DataFiles.exists(file(pack.id)) {
            return ThemeInstallResult(pack: nil, errors: ["too many installed themes (max \(ThemeStore.MAX_INSTALLED)); delete one first"], warnings: r.warnings)
        }
        if !ThemeRegistry.register(pack, source: source, owner: owner) {
            return ThemeInstallResult(pack: nil, errors: ["id '\(pack.id)' is taken by a built-in or another theme"], warnings: r.warnings)
        }
        if source == .imported {
            if (try? DataFiles.atomicWrite(file(pack.id), Data(bytes))) == nil {
                ThemeRegistry.unregister(pack.id)
                return ThemeInstallResult(pack: nil, errors: ["could not save the theme"], warnings: r.warnings)
            }
        }
        return ThemeInstallResult(pack: pack, errors: [], warnings: r.warnings)
    }

    @discardableResult
    public func uninstall(_ id: String) -> Bool {
        let removed = ThemeRegistry.unregister(id)
        try? FileManager.default.removeItem(at: file(id))
        return removed
    }

    private func files() -> [URL] {
        DataFiles.list(dir).filter { $0.lastPathComponent.hasSuffix(ThemeStore.EXT) }.sorted { $0.lastPathComponent < $1.lastPathComponent }
    }

    @discardableResult
    public func loadAll() -> Int {
        var n = 0
        for f in files().prefix(ThemeStore.MAX_INSTALLED) {
            if DataFiles.size(f) > Int64(ThemeLimits.MAX_BUNDLE_BYTES) { continue }
            guard let d = try? Data(contentsOf: f), let p = ThemeParser.parseBundle([UInt8](d)).pack else { continue }
            if ThemeRegistry.register(p, source: .imported) { n += 1 }
        }
        return n
    }
    private func count() -> Int { files().count }

    nonisolated(unsafe) private static var loadedStamp: Int64 = -1
    /// Loads the imported themes once per change of the themes folder.
    public static func ensureLoaded(dir: URL = AppGroup.directory(.themes)) {
        let stamp = DataFiles.mtime(dir)
        if stamp == loadedStamp { return }
        ThemeStore(dir: dir).loadAll()
        loadedStamp = stamp
    }
}

/// The active theme's pref overrides (Android `ThemeApply.overlay`, which wraps SharedPreferences): the caller reads
/// a pref from `overrides` first, then from `Prefs`. Kotlin source: ThemeStore.kt (`ThemeApply`).
public enum ThemeApply {
    public static func overrides(_ p: Prefs = .shared, themesDir: URL? = nil, extensionsRoot: URL? = nil) -> [String: Any] {
        let id = p.string(ThemeStore.ACTIVE_KEY, "")
        if DataChars.trim(id).isEmpty || id == ThemeRegistry.DEFAULT_ID { return [:] }
        ThemeStore.ensureLoaded(dir: themesDir ?? AppGroup.directory(.themes))
        var entry = ThemeRegistry.get(id)
        if entry == nil || entry?.source == .extension {
            ExtensionThemes.sync(root: extensionsRoot)
            entry = ThemeRegistry.get(id)
        }
        return entry?.overrides ?? [:]
    }
}
