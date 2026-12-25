import Foundation

/// One drawing command of a stroke, in KanjiVG's 109 x 109 box (`MultiLangDict.strokeViewBox`).
public enum StrokeSegment: Equatable {
    case move(x: Double, y: Double)
    case line(x: Double, y: Double)
    case cubic(c1x: Double, c1y: Double, c2x: Double, c2y: Double, x: Double, y: Double)
    case quad(cx: Double, cy: Double, x: Double, y: Double)
    case close
}

/// Just enough SVG path parsing to render KanjiVG: M/m, L/l, H/h, V/v, C/c, S/s, Q/q, T/t, Z/z and nothing else (no arcs).
/// Anything unrecognised ends the parse rather than producing a mangled glyph. The UIKit-free half of
/// `StrokeOrderView.kt` (`SvgPath`); the App draws the segments with SwiftUI.
public enum StrokePath {
    public static func parse(_ d: String) -> [StrokeSegment] {
        var out: [StrokeSegment] = []
        var t = Tokenizer(Array(d.utf8))
        var cx = 0.0, cy = 0.0
        var sx = 0.0, sy = 0.0
        var lastCtrlX = 0.0, lastCtrlY = 0.0
        var prevCmd: UInt8 = 0x20
        var cmd: UInt8 = 0x20

        outer: while true {
            guard let c = t.command() else { break }
            if c != 0x20 { cmd = c }
            let ch = Character(Unicode.Scalar(cmd))
            switch ch {
            case "M", "m":
                let rel = ch == "m"
                guard let x = t.num(), let y = t.num() else { break outer }
                cx = rel ? cx + x : x; cy = rel ? cy + y : y
                out.append(.move(x: cx, y: cy)); sx = cx; sy = cy
                // A repeated coordinate pair after a moveto is an implicit lineto.
                cmd = rel ? UInt8(ascii: "l") : UInt8(ascii: "L")
            case "L", "l":
                let rel = ch == "l"
                guard let x = t.num(), let y = t.num() else { break outer }
                cx = rel ? cx + x : x; cy = rel ? cy + y : y
                out.append(.line(x: cx, y: cy))
            case "H", "h":
                guard let x = t.num() else { break outer }
                cx = ch == "h" ? cx + x : x
                out.append(.line(x: cx, y: cy))
            case "V", "v":
                guard let y = t.num() else { break outer }
                cy = ch == "v" ? cy + y : y
                out.append(.line(x: cx, y: cy))
            case "C", "c":
                let rel = ch == "c"
                guard let x1 = t.num(), let y1 = t.num(), let x2 = t.num(), let y2 = t.num(), let x = t.num(), let y = t.num() else { break outer }
                let ax1 = rel ? cx + x1 : x1, ay1 = rel ? cy + y1 : y1
                let ax2 = rel ? cx + x2 : x2, ay2 = rel ? cy + y2 : y2
                let ax = rel ? cx + x : x, ay = rel ? cy + y : y
                out.append(.cubic(c1x: ax1, c1y: ay1, c2x: ax2, c2y: ay2, x: ax, y: ay))
                lastCtrlX = ax2; lastCtrlY = ay2; cx = ax; cy = ay
            case "S", "s":
                let rel = ch == "s"
                guard let x2 = t.num(), let y2 = t.num(), let x = t.num(), let y = t.num() else { break outer }
                // First control point is the previous one reflected through the current point, but only when the
                // previous command was itself a cubic; otherwise it coincides with the current point.
                let smooth = "CcSs".utf8.contains(prevCmd)
                let ax1 = smooth ? 2 * cx - lastCtrlX : cx
                let ay1 = smooth ? 2 * cy - lastCtrlY : cy
                let ax2 = rel ? cx + x2 : x2, ay2 = rel ? cy + y2 : y2
                let ax = rel ? cx + x : x, ay = rel ? cy + y : y
                out.append(.cubic(c1x: ax1, c1y: ay1, c2x: ax2, c2y: ay2, x: ax, y: ay))
                lastCtrlX = ax2; lastCtrlY = ay2; cx = ax; cy = ay
            case "Q", "q":
                let rel = ch == "q"
                guard let x1 = t.num(), let y1 = t.num(), let x = t.num(), let y = t.num() else { break outer }
                let ax1 = rel ? cx + x1 : x1, ay1 = rel ? cy + y1 : y1
                let ax = rel ? cx + x : x, ay = rel ? cy + y : y
                out.append(.quad(cx: ax1, cy: ay1, x: ax, y: ay))
                lastCtrlX = ax1; lastCtrlY = ay1; cx = ax; cy = ay
            case "T", "t":
                let rel = ch == "t"
                guard let x = t.num(), let y = t.num() else { break outer }
                let smooth = "QqTt".utf8.contains(prevCmd)
                let ax1 = smooth ? 2 * cx - lastCtrlX : cx
                let ay1 = smooth ? 2 * cy - lastCtrlY : cy
                let ax = rel ? cx + x : x, ay = rel ? cy + y : y
                out.append(.quad(cx: ax1, cy: ay1, x: ax, y: ay))
                lastCtrlX = ax1; lastCtrlY = ay1; cx = ax; cy = ay
            case "Z", "z":
                out.append(.close); cx = sx; cy = sy
            default:
                break outer
            }
            prevCmd = cmd
        }
        return out
    }

    /// Where the brush lands: the first moveto, used to place the stroke's order number.
    public static func start(of segments: [StrokeSegment]) -> (x: Double, y: Double)? {
        for s in segments { if case .move(let x, let y) = s { return (x, y) } }
        return nil
    }

    /// Splits a `d` attribute into commands and numbers. SVG allows numbers to run together without separators
    /// ("1-2.5.5"), which is why this is a hand-rolled scanner rather than a split on whitespace.
    private struct Tokenizer {
        let s: [UInt8]
        var i = 0
        init(_ s: [UInt8]) { self.s = s }

        private mutating func skip() {
            while i < s.count, s[i] == 0x20 || s[i] == 0x2C || s[i] == 0x0A || s[i] == 0x0D || s[i] == 0x09 { i += 1 }
        }

        private static func isLetter(_ c: UInt8) -> Bool { (c >= 0x41 && c <= 0x5A) || (c >= 0x61 && c <= 0x7A) }
        private static func isDigit(_ c: UInt8) -> Bool { c >= 0x30 && c <= 0x39 }

        /// Next command letter, a space if the next token is a number (an implicit repeat of the previous command),
        /// or nil at the end of the input.
        mutating func command() -> UInt8? {
            skip()
            if i >= s.count { return nil }
            let c = s[i]
            if Tokenizer.isLetter(c) { i += 1; return c }
            return 0x20
        }

        mutating func num() -> Double? {
            skip()
            if i >= s.count { return nil }
            let start = i
            if s[i] == 0x2B || s[i] == 0x2D { i += 1 }
            var seenDot = false
            while i < s.count {
                let c = s[i]
                if Tokenizer.isDigit(c) { i += 1 }
                else if c == 0x2E && !seenDot { seenDot = true; i += 1 }
                else if (c == 0x65 || c == 0x45) && i + 1 < s.count { i += 1; if s[i] == 0x2B || s[i] == 0x2D { i += 1 } }
                else { break }
            }
            if i == start { return nil }
            return Double(String(decoding: s[start..<i], as: UTF8.self))
        }
    }
}
