import Foundation

/// The chin background pref (`chin_bg`) and the emoji stickers on the chin (`chin_stickers`).
/// Port of CasePainter.kt `renderChinSkin` / `BUILTIN_CHIN_SKINS` / `fretChinFill` /
/// `chinSkinTextColor` / `parseChinStickers` / `drawChinStickers`. Pure data and maths; the
/// board view decodes photos and draws.
public enum ChinSkin: Equatable, Sendable {
    /// `chin_bg` empty: the case colourway's own chin.
    case none
    /// The fret colourway's metal gradient.
    case fret
    /// Brushed dark metal.
    case metal
    /// One of the five bundled photos (`skins/<name>.jpg`).
    case photo(String)
    /// A user-imported photo: the raw base64 payload of `url(data:image/jpeg;base64,...)`.
    case customImage(base64: String)
    /// A raw colour (`#8f1f14`).
    case color(UInt32)

    /// The five bundled photo textures (CHIN_SKINS in keyboard.html).
    public static let builtinPhotos = ["leather", "carbon", "marble", "wood", "glass"]

    /// Parses a `chin_bg` value. Anything unparseable (a CSS gradient string from an imported
    /// Studio config) is `.none`, which draws the colourway chin, as Android does.
    public static func parse(_ raw: String) -> ChinSkin {
        let bg = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if bg.isEmpty { return .none }
        if bg == "fret" { return .fret }
        if bg == "metal" { return .metal }
        if builtinPhotos.contains(bg) { return .photo(bg) }
        if bg.hasPrefix("url(data:image") {
            let marker = "base64,"
            guard let r = bg.range(of: marker) else { return .none }
            var payload = String(bg[r.upperBound...])
            while payload.hasSuffix(")") || payload.hasSuffix("\"") || payload.hasSuffix("'") { payload.removeLast() }
            return payload.isEmpty ? .none : .customImage(base64: payload)
        }
        if let c = BoardColor.hexOrNil(bg) { return .color(c) }
        return .none
    }

    /// The asset path of a bundled photo.
    public static func assetPath(_ name: String) -> String { "skins/\(name).jpg" }

    /// The scrim drawn over a bundled photo (CSS gradient angle 180).
    public static func scrim(_ name: String) -> SkinFill? {
        func fill(_ a: UInt32, _ b: UInt32) -> SkinFill { .linear(angle: 180, stops: [GradientStop(0, a), GradientStop(1, b)]) }
        switch name {
        case "leather", "carbon": return fill(SkinTokens.rgba(0, 0, 0, 0.10), SkinTokens.rgba(0, 0, 0, 0.34))
        case "marble": return fill(SkinTokens.rgba(255, 255, 255, 0.10), SkinTokens.rgba(255, 255, 255, 0.02))
        case "wood": return fill(SkinTokens.rgba(0, 0, 0, 0.06), SkinTokens.rgba(0, 0, 0, 0.30))
        case "glass": return fill(SkinTokens.rgba(190, 214, 232, 0.30), SkinTokens.rgba(34, 52, 72, 0.42))
        default: return nil
        }
    }

    /// The brushed-metal base gradient.
    public static let metalFill: SkinFill = .linear(angle: 180, stops: [
        GradientStop(0, SkinTokens.hex("#3d4046")), GradientStop(0.55, SkinTokens.hex("#23262b")), GradientStop(1, SkinTokens.hex("#15171a"))])

    /// `fretChinFill`: the fret colourway's 3-stop gradient and its engraved-text colour.
    public static func fretFill(_ fretColorway: String) -> (fill: SkinFill, text: UInt32) {
        let s: (String, String, String)
        switch fretColorway {
        case "black": s = ("#3a3a3a", "#2a2a2a", "#151515")
        case "violet": s = ("#8e80f0", "#6a5bd0", "#3a2d80")
        case "forest": s = ("#6cba6e", "#4a8a4c", "#244a26")
        case "gold": s = ("#fbe89a", "#d4ad48", "#8a6b22")
        default: s = ("#e2e2e2", "#b0b0b0", "#6e6e6e")
        }
        let fill = SkinFill.linear(angle: 180, stops: [GradientStop(0, SkinTokens.hex(s.0)), GradientStop(0.5, SkinTokens.hex(s.1)), GradientStop(1, SkinTokens.hex(s.2))])
        let text = (fretColorway == "silver" || fretColorway == "gold") ? SkinTokens.hex("#1a1a1a") : SkinTokens.hex("#ffffff")
        return (fill, text)
    }

    /// `chinSkinTextColor`: the engraved-label colour a matched skin declares (fret, metal, a bundled
    /// photo); nil for none / a raw colour / a custom photo, which keep the colourway's own text.
    public func textColor(fretColorway: String) -> UInt32? {
        switch self {
        case .fret: return ChinSkin.fretFill(fretColorway).text
        case .metal: return SkinTokens.hex("#f0f2f5")
        case .photo(let n):
            switch n {
            case "leather": return SkinTokens.hex("#efe7dc")
            case "carbon": return SkinTokens.hex("#eef0f6")
            case "marble": return SkinTokens.hex("#26262c")
            case "wood": return SkinTokens.hex("#fbeede")
            default: return SkinTokens.hex("#f0f5fb")
            }
        default: return nil
        }
    }

    /// CSS `background-size: cover; background-position: center bottom`: the drawn image rect for an
    /// image of `imageW x imageH` over `rect`.
    public static func coverRect(imageW: Double, imageH: Double, in rect: LRect) -> LRect {
        guard imageW > 0, imageH > 0 else { return rect }
        let s = max(rect.width / imageW, rect.height / imageH)
        let dw = imageW * s, dh = imageH * s
        let dx = rect.left + (rect.width - dw) / 2
        let dy = rect.bottom - dh
        return LRect(dx, dy, dx + dw, dy + dh)
    }
}

/// One emoji sticker on the chin.
public struct ChinSticker: Equatable, Sendable {
    public var emoji: String
    /// Fraction of the board width.
    public var x: Double
    /// Fraction of the chin band's height.
    public var y: Double
    public var scale: Double
    /// Degrees, clockwise.
    public var rotation: Double

    public init(emoji: String, x: Double = 0.5, y: Double = 0.5, scale: Double = 1, rotation: Double = 0) {
        self.emoji = emoji; self.x = x; self.y = y; self.scale = scale; self.rotation = rotation
    }

    /// `.cpsticker{font-size:46px}`.
    public static let fontSize = 46.0
    /// `text-shadow: 0 2px 4px rgba(0,0,0,.5)`.
    public static let shadowDy = 2.0, shadowBlur = 4.0, shadowAlpha = 0.5

    /// `parseChinStickers`: tolerant JSON array of `{e,x,y,s,r}`; missing fields default to
    /// (.5, .5, 1, 0); entries with an empty emoji are dropped; bad JSON gives [].
    public static func parse(_ json: String) -> [ChinSticker] {
        let t = json.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty, let d = t.data(using: .utf8),
              let arr = (try? JSONSerialization.jsonObject(with: d)) as? [Any] else { return [] }
        func num(_ v: Any?, _ def: Double) -> Double {
            if let n = v as? NSNumber, !(v is Bool) { let x = n.doubleValue; return x.isFinite ? x : def }
            return def
        }
        return arr.compactMap { item in
            guard let o = item as? [String: Any], let e = o["e"] as? String, !e.isEmpty else { return nil }
            return ChinSticker(emoji: e, x: num(o["x"], 0.5), y: num(o["y"], 0.5), scale: num(o["s"], 1), rotation: num(o["r"], 0))
        }
    }

    /// `drawChinStickers`: the sticker's centre in design units. `left = x * KBW`, `top = chinTop + y * chinH`.
    public func center(boardWidth: Double, chin: LRect) -> (x: Double, y: Double) {
        (x * boardWidth, chin.top + y * chin.height)
    }
}
