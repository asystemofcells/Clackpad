import Foundation

/// A rectangle in board design units (UIKit-free stand-in for Android's `RectF`, which the
/// Kotlin layout maths uses everywhere). `left/top/right/bottom` like `RectF`.
public struct LRect: Equatable, Hashable, Sendable, CustomStringConvertible {
    public var left: Double
    public var top: Double
    public var right: Double
    public var bottom: Double
    public init(_ left: Double, _ top: Double, _ right: Double, _ bottom: Double) {
        self.left = left; self.top = top; self.right = right; self.bottom = bottom
    }
    public init(x: Double, y: Double, w: Double, h: Double) { self.init(x, y, x + w, y + h) }
    public static let zero = LRect(0, 0, 0, 0)
    public var width: Double { right - left }
    public var height: Double { bottom - top }
    public var centerX: Double { (left + right) / 2 }
    public var centerY: Double { (top + bottom) / 2 }
    public var isEmpty: Bool { left >= right || top >= bottom }
    /// Android `RectF.contains(x, y)`: left/top inclusive, right/bottom exclusive.
    public func contains(_ x: Double, _ y: Double) -> Bool {
        left < right && top < bottom && x >= left && x < right && y >= top && y < bottom
    }
    public func offsetBy(_ dx: Double, _ dy: Double) -> LRect { LRect(left + dx, top + dy, right + dx, bottom + dy) }
    public func insetBy(_ dx: Double, _ dy: Double) -> LRect { LRect(left + dx, top + dy, right - dx, bottom - dy) }
    public func scaled(_ s: Double) -> LRect { LRect(left * s, top * s, right * s, bottom * s) }
    public var description: String { "LRect(\(left), \(top), \(right), \(bottom))" }
}

/// Colour helpers shared by the board maths. Colours are Android-style packed ARGB `UInt32`
/// (`0xAARRGGBB`), the same ints the Kotlin sources use, so tables port verbatim.
/// Ports `SkinTokens.hex/rgba` (SkinTokens.kt) and `AccentInk` (AccentInk.kt).
public enum BoardColor {
    public static func alpha(_ c: UInt32) -> Int { Int((c >> 24) & 0xFF) }
    public static func red(_ c: UInt32) -> Int { Int((c >> 16) & 0xFF) }
    public static func green(_ c: UInt32) -> Int { Int((c >> 8) & 0xFF) }
    public static func blue(_ c: UInt32) -> Int { Int(c & 0xFF) }

    public static func argb(_ a: Int, _ r: Int, _ g: Int, _ b: Int) -> UInt32 {
        func c(_ v: Int) -> UInt32 { UInt32(max(0, min(255, v))) }
        return (c(a) << 24) | (c(r) << 16) | (c(g) << 8) | c(b)
    }
    public static func rgb(_ r: Int, _ g: Int, _ b: Int) -> UInt32 { argb(255, r, g, b) }

    /// `SkinTokens.rgba`: alpha as 0..1, rounded like `Math.round`.
    public static func rgba(_ r: Int, _ g: Int, _ b: Int, _ a: Double) -> UInt32 {
        let ai = Int((max(0, min(1, a)) * 255).rounded(.toNearestOrAwayFromZero))
        return argb(ai, r, g, b)
    }

    /// `SkinTokens.hex`: "#rgb" / "#rrggbb". Returns nil for anything else (Kotlin throws).
    public static func hexOrNil(_ s: String) -> UInt32? {
        var h = s
        if h.hasPrefix("#") { h.removeFirst() }
        let chars = Array(h)
        func v(_ str: String) -> Int? { Int(str, radix: 16) }
        switch chars.count {
        case 3:
            guard let r = v(String([chars[0], chars[0]])), let g = v(String([chars[1], chars[1]])),
                  let b = v(String([chars[2], chars[2]])) else { return nil }
            return argb(255, r, g, b)
        case 6:
            guard let r = v(String(chars[0...1])), let g = v(String(chars[2...3])), let b = v(String(chars[4...5])) else { return nil }
            return argb(255, r, g, b)
        case 8:
            // Android Color.parseColor's #AARRGGBB form (prefs such as key_light_color may hold it).
            guard let a = v(String(chars[0...1])), let r = v(String(chars[2...3])), let g = v(String(chars[4...5])),
                  let b = v(String(chars[6...7])) else { return nil }
            return argb(a, r, g, b)
        default: return nil
        }
    }
    public static func hex(_ s: String) -> UInt32 { hexOrNil(s) ?? 0xFF000000 }

    /// Color with replaced alpha byte.
    public static func withAlpha(_ c: UInt32, _ a: Int) -> UInt32 { (c & 0x00FFFFFF) | (UInt32(max(0, min(255, a))) << 24) }

    /// `StripChipMath.shade`: multiply RGB by k, keep alpha.
    public static func shade(_ color: UInt32, _ k: Double) -> UInt32 {
        argb(alpha(color), Int(Double(red(color)) * k), Int(Double(green(color)) * k), Int(Double(blue(color)) * k))
    }

    // MARK: AccentInk.kt

    public static let minContrast = 3.0
    public static let smallTextContrast = 4.5
    public static let nearBlack: UInt32 = 0xFF0B0B10
    public static let white: UInt32 = 0xFFFFFFFF
    public static let black: UInt32 = 0xFF000000

    private static func channel(_ c: Int) -> Double {
        let s = Double(c) / 255.0
        return s <= 0.03928 ? s / 12.92 : pow((s + 0.055) / 1.055, 2.4)
    }
    public static func luminance(_ color: UInt32) -> Double {
        0.2126 * channel(red(color)) + 0.7152 * channel(green(color)) + 0.0722 * channel(blue(color))
    }
    public static func contrast(_ a: UInt32, _ b: UInt32) -> Double {
        let la = luminance(a), lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
    /// `AccentInk.onAccent`.
    public static func onAccent(_ accent: UInt32) -> UInt32 {
        contrast(white, accent) >= minContrast ? white : nearBlack
    }
    /// `AccentInk.onAccentSmallText`.
    public static func onAccentSmallText(_ accent: UInt32) -> UInt32 {
        if contrast(white, accent) >= smallTextContrast { return white }
        if contrast(nearBlack, accent) >= smallTextContrast { return nearBlack }
        return black
    }

    /// Hue rotation (CSS `filter: hue-rotate`) used by glyph "shift" effects and the trackball loop.
    public static func rotateHue(_ color: UInt32, degrees: Double) -> UInt32 {
        let rad = degrees * .pi / 180
        let c = cos(rad), s = sin(rad)
        let r = Double(red(color)), g = Double(green(color)), b = Double(blue(color))
        let m: [Double] = [
            0.213 + c * 0.787 - s * 0.213, 0.715 - c * 0.715 - s * 0.715, 0.072 - c * 0.072 + s * 0.928,
            0.213 - c * 0.213 + s * 0.143, 0.715 + c * 0.285 + s * 0.140, 0.072 - c * 0.072 - s * 0.283,
            0.213 - c * 0.213 - s * 0.787, 0.715 - c * 0.715 + s * 0.715, 0.072 + c * 0.928 + s * 0.072,
        ]
        let nr = m[0] * r + m[1] * g + m[2] * b
        let ng = m[3] * r + m[4] * g + m[5] * b
        let nb = m[6] * r + m[7] * g + m[8] * b
        return argb(alpha(color), Int(nr.rounded()), Int(ng.rounded()), Int(nb.rounded()))
    }

    /// Linear blend a→b by t (0..1), alpha included.
    public static func mix(_ a: UInt32, _ b: UInt32, _ t: Double) -> UInt32 {
        let t = max(0, min(1, t))
        func l(_ x: Int, _ y: Int) -> Int { Int((Double(x) + (Double(y) - Double(x)) * t).rounded()) }
        return argb(l(alpha(a), alpha(b)), l(red(a), red(b)), l(green(a), green(b)), l(blue(a), blue(b)))
    }
}

/// Kotlin `Math.round(Float)`: half up (toward +infinity).
@inline(__always) func kround(_ v: Double) -> Int { Int((v + 0.5).rounded(.down)) }
@inline(__always) func kclamp<T: Comparable>(_ v: T, _ lo: T, _ hi: T) -> T { min(max(v, lo), hi) }
