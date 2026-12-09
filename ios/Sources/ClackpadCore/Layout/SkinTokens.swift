import Foundation

// Ported from SkinTokens.kt, the keycap recipes in KeycapPainter.kt and the
// case colours in CasePainter.kt. Pure data: the Kit painters interpret it.

/// Ported from SkinTokens.kt (GradientStop).
public struct GradientStop: Equatable, Sendable {
    public var pos: Double
    public var color: UInt32
    public init(_ pos: Double, _ color: UInt32) { self.pos = pos; self.color = color }
}

/// Ported from SkinTokens.kt (Fill). Linear angles are CSS degrees (0 = to top,
/// 90 = to right, 180 = to bottom). Radial centre and radii are fractions of the box.
public enum SkinFill: Equatable, Sendable {
    case solid(UInt32)
    case linear(angle: Double, stops: [GradientStop])
    case radial(cx: Double, cy: Double, rx: Double, ry: Double, stops: [GradientStop])
}

/// Ported from SkinTokens.kt (CaseTokens).
public struct CaseTokens: Equatable, Sendable {
    public var lip: SkinFill, bezel: SkinFill, railBg: SkinFill
    public var toolBg: UInt32, toolIc: UInt32, toolChip: UInt32
    public var chinBg: UInt32, chinTxt: UInt32, keyTint: UInt32
    public var qgMat: UInt32, qgMatInk: UInt32, qgGlow: UInt32, qgDeep: UInt32, qgInk: UInt32
}

/// Ported from SkinTokens.kt (FretTokens).
public struct FretTokens: Equatable, Sendable {
    public var fretBg: SkinFill, fretTxt: UInt32, fretBest: UInt32
}

/// Ported from SkinTokens.kt.
public enum SkinTokens {
    public static func hex(_ s: String) -> UInt32 { BoardColor.hexOrNil(s) ?? 0xFF000000 }
    public static func rgba(_ r: Int, _ g: Int, _ b: Int, _ a: Double) -> UInt32 {
        let ai = UInt32(kround(kclamp(a, 0, 1) * 255))
        return (ai << 24) | (UInt32(r & 0xFF) << 16) | (UInt32(g & 0xFF) << 8) | UInt32(b & 0xFF)
    }
    public static let ink = hex("#ECEAF6")
    public static let dim = hex("#8E89A8")
    public static let violet = hex("#8E7BFF")
    public static let glyph = hex("#f2f2f2")
    public static let cwOrder = ["silver", "black", "violet", "forest", "red", "grey"]
    public static let fretOrder = ["silver", "black", "violet", "forest", "gold"]

    static func stops(_ e: [(Double, String)]) -> [GradientStop] { e.map { GradientStop($0.0, hex($0.1)) } }
    static func even(_ c: [String]) -> [GradientStop] {
        c.enumerated().map { GradientStop(c.count == 1 ? 0 : Double($0.offset) / Double(c.count - 1), hex($0.element)) }
    }

    static let caseSilver = CaseTokens(
        lip: .linear(angle: 180, stops: stops([(0, "#cfcfcf"), (0.55, "#a6a6a6"), (0.85, "#6a6a6a"), (1, "#3a3a3a")])),
        bezel: .linear(angle: 180, stops: stops([(0, "#3f3f3f"), (0.60, "#2d2d2d"), (1, "#202020")])),
        railBg: .linear(angle: 90, stops: stops([(0, "#727272"), (0.55, "#4a4a4a"), (1, "#2a2a2a")])),
        toolBg: hex("#101012"), toolIc: hex("#cfcfd4"), toolChip: rgba(255, 255, 255, 0.10),
        chinBg: hex("#0d0d10"), chinTxt: hex("#cfcfcf"), keyTint: 0,
        qgMat: rgba(198, 198, 204, 1), qgMatInk: rgba(24, 24, 32, 1),
        qgGlow: rgba(250, 249, 255, 1), qgDeep: rgba(238, 236, 250, 1), qgInk: rgba(33, 28, 58, 1))
    static let caseBlack = CaseTokens(
        lip: .linear(angle: 180, stops: even(["#0a0a0a", "#000000"])),
        bezel: .solid(hex("#000000")), railBg: .solid(hex("#000000")),
        toolBg: hex("#000000"), toolIc: hex("#cfcfcf"), toolChip: rgba(255, 255, 255, 0.05),
        chinBg: hex("#000000"), chinTxt: hex("#cfcfcf"), keyTint: rgba(0, 0, 0, 0.74),
        qgMat: rgba(23, 23, 27, 1), qgMatInk: rgba(224, 224, 232, 1),
        qgGlow: rgba(202, 204, 214, 1), qgDeep: rgba(168, 170, 184, 1), qgInk: rgba(16, 16, 22, 1))
    static let caseViolet = CaseTokens(
        lip: .linear(angle: 180, stops: stops([(0, "#b9acff"), (0.60, "#6a57c8"), (1, "#3a2d80")])),
        bezel: .linear(angle: 180, stops: even(["#2a1f5e", "#160f38"])),
        railBg: .linear(angle: 90, stops: stops([(0, "#5a4ba8"), (0.55, "#2a1f5e"), (1, "#160f38")])),
        toolBg: hex("#150e34"), toolIc: hex("#d4ccff"), toolChip: rgba(142, 123, 255, 0.18),
        chinBg: hex("#120b2c"), chinTxt: hex("#d4ccff"), keyTint: rgba(110, 86, 255, 0.22),
        qgMat: rgba(106, 91, 208, 1), qgMatInk: rgba(245, 242, 255, 1),
        qgGlow: rgba(206, 192, 255, 1), qgDeep: rgba(178, 160, 248, 1), qgInk: rgba(30, 20, 74, 1))
    static let caseForest = CaseTokens(
        lip: .linear(angle: 180, stops: stops([(0, "#a9d8ab"), (0.60, "#4f8a52"), (1, "#244a26")])),
        bezel: .linear(angle: 180, stops: even(["#1e3a20", "#0e1e10"])),
        railBg: .linear(angle: 90, stops: stops([(0, "#3a6a3c"), (0.55, "#1e3a20"), (1, "#0e1e10")])),
        toolBg: hex("#0d1a0e"), toolIc: hex("#c8e8ca"), toolChip: rgba(80, 170, 90, 0.18),
        chinBg: hex("#0a160b"), chinTxt: hex("#c8e8ca"), keyTint: rgba(60, 150, 70, 0.22),
        qgMat: rgba(74, 138, 76, 1), qgMatInk: rgba(238, 250, 239, 1),
        qgGlow: rgba(186, 228, 190, 1), qgDeep: rgba(152, 206, 158, 1), qgInk: rgba(14, 42, 18, 1))
    static let caseRed = CaseTokens(
        lip: .linear(angle: 180, stops: stops([(0, "#ff8a72"), (0.58, "#d13a24"), (1, "#6e150a")])),
        bezel: .linear(angle: 180, stops: even(["#3a0f0a", "#1a0503"])),
        railBg: .linear(angle: 90, stops: stops([(0, "#a83224"), (0.55, "#5a150d"), (1, "#2a0805")])),
        toolBg: hex("#1a0503"), toolIc: hex("#ffd8d0"), toolChip: rgba(255, 90, 60, 0.18),
        chinBg: hex("#210704"), chinTxt: hex("#ffd8d0"), keyTint: rgba(190, 35, 20, 0.72),
        qgMat: caseSilver.qgMat, qgMatInk: caseSilver.qgMatInk,
        qgGlow: caseSilver.qgGlow, qgDeep: caseSilver.qgDeep, qgInk: caseSilver.qgInk)
    static let caseGrey = CaseTokens(
        lip: .linear(angle: 180, stops: stops([(0, "#a2a2a2"), (0.55, "#727272"), (0.85, "#454545"), (1, "#282828")])),
        bezel: .linear(angle: 180, stops: stops([(0, "#3a3a3a"), (0.60, "#242424"), (1, "#161616")])),
        railBg: .linear(angle: 90, stops: stops([(0, "#6a6a6a"), (0.55, "#434343"), (1, "#242424")])),
        toolBg: hex("#161616"), toolIc: hex("#c8c8cc"), toolChip: rgba(255, 255, 255, 0.08),
        chinBg: hex("#161616"), chinTxt: hex("#c8c8cc"), keyTint: rgba(110, 110, 110, 0.30),
        qgMat: caseSilver.qgMat, qgMatInk: caseSilver.qgMatInk,
        qgGlow: caseSilver.qgGlow, qgDeep: caseSilver.qgDeep, qgInk: caseSilver.qgInk)
    static let caseChalk = CaseTokens(
        lip: .linear(angle: 135, stops: stops([(0, "#f5f3ed"), (1, "#dddcd6")])),
        bezel: .linear(angle: 135, stops: stops([(0, "#f5f3ed"), (1, "#dddcd6")])),
        railBg: .linear(angle: 135, stops: stops([(0, "#f5f3ed"), (1, "#dddcd6")])),
        toolBg: hex("#f5f3ed"), toolIc: hex("#393b38"), toolChip: rgba(0, 0, 0, 0.06),
        chinBg: hex("#eeece5"), chinTxt: hex("#60625e"), keyTint: 0,
        qgMat: hex("#e9e7e0"), qgMatInk: hex("#393b38"),
        qgGlow: hex("#f8f6ef"), qgDeep: hex("#dddcd6"), qgInk: hex("#393b38"))
    static let caseKatli = CaseTokens(
        lip: .solid(hex("#eeefed")), bezel: .solid(hex("#eeefed")), railBg: .solid(hex("#eeefed")),
        toolBg: hex("#eeefed"), toolIc: hex("#666b67"), toolChip: rgba(0, 0, 0, 0.06),
        chinBg: hex("#eeefed"), chinTxt: hex("#666b67"), keyTint: 0,
        qgMat: hex("#e4e5e2"), qgMatInk: hex("#666b67"),
        qgGlow: hex("#f6f7f5"), qgDeep: hex("#daddda"), qgInk: hex("#666b67"))

    public static func caseTokens(_ colorway: String) -> CaseTokens {
        switch colorway {
        case "silver": return caseSilver
        case "violet": return caseViolet
        case "forest": return caseForest
        case "red": return caseRed
        case "grey": return caseGrey
        default: return caseBlack
        }
    }
    public static func caseForStyle(_ keyStyle: String, _ colorway: String) -> CaseTokens {
        switch keyStyle {
        case "chalk": return caseChalk
        case "katli": return caseKatli
        default: return caseTokens(colorway)
        }
    }

    public static func fret(_ fretColorway: String) -> FretTokens {
        switch fretColorway {
        case "black": return FretTokens(fretBg: .linear(angle: 180, stops: stops([(0, "#1c1c1c"), (0.5, "#2c2c2c"), (1, "#151515")])),
                                        fretTxt: hex("#d2d2d2"), fretBest: hex("#6fe08a"))
        case "violet": return FretTokens(fretBg: .linear(angle: 180, stops: stops([(0, "#3a2d80"), (0.44, "#6a5bd0"), (0.5, "#7e70e0"), (0.6, "#5a4bc0"), (1, "#2a1f5e")])),
                                         fretTxt: hex("#f3f0ff"), fretBest: hex("#b6ffc2"))
        case "forest": return FretTokens(fretBg: .linear(angle: 180, stops: stops([(0, "#244a26"), (0.44, "#4a8a4c"), (0.5, "#5aa05c"), (0.6, "#3a6a3c"), (1, "#1e3a20")])),
                                         fretTxt: hex("#eefaef"), fretBest: hex("#d6ffd8"))
        case "gold": return FretTokens(fretBg: .linear(angle: 180, stops: stops([(0, "#6b521b"), (0.26, "#caa53e"), (0.44, "#f2d878"), (0.5, "#fbe89a"), (0.6, "#d4ad48"), (0.78, "#8a6b22"), (1, "#4a3712")])),
                                       fretTxt: hex("#2a2008"), fretBest: hex("#0a6b1e"))
        default: return FretTokens(fretBg: .linear(angle: 180, stops: stops([(0, "#4e4e4e"), (0.26, "#8a8a8a"), (0.44, "#b8b8b8"), (0.5, "#c6c6c6"), (0.6, "#a8a8a8"), (0.78, "#6e6e6e"), (1, "#383838")])),
                                   fretTxt: hex("#1a1a1a"), fretBest: hex("#0a6b1e"))
        }
    }

    /// Battery-lamp glow: the caps colour at alpha 0x66.
    public static func capsGlow(_ capsColorHex: String) -> UInt32 { (0x66 << 24) | (hex(capsColorHex) & 0x00FF_FFFF) }

    /// CSS gradient line for an angle inside a w×h box: (x0, y0, x1, y1).
    public static func cssGradientLine(_ w: Double, _ h: Double, _ angleDeg: Double) -> (Double, Double, Double, Double) {
        let rad = angleDeg * .pi / 180
        let s = sin(rad), c = cos(rad)
        let half = (abs(w * s) + abs(h * c)) / 2
        let dx = s, dy = -c
        return (w / 2 - dx * half, h / 2 - dy * half, w / 2 + dx * half, h / 2 + dy * half)
    }
}

/// Case background layers per key style. Ported from CasePainter.kt renderCaseBg*.
public enum CaseRecipe {
    public enum Op: Equatable, Sendable {
        case fill(SkinFill)
        /// A hard 1-sided inset line (side 0 top, 1 right, 2 bottom, 3 left).
        case hardLine(side: Int, width: Double, color: UInt32)
        /// A soft inset fade from the edge inward.
        case edgeFade(side: Int, depth: Double, color: UInt32)
        /// A 1-px ring all round.
        case ring(width: Double, color: UInt32)
        /// Fine diagonal stripes (candy).
        case stripes(angle: Double, period: Double, light: UInt32, dark: UInt32)
        /// Granite speckle (stone).
        case grain
    }

    static let radialSheen = SkinFill.radial(cx: 0.5, cy: 0, rx: 1.2, ry: 0.7,
        stops: [GradientStop(0, SkinTokens.rgba(255, 255, 255, 0.05)), GradientStop(0.6, SkinTokens.rgba(255, 255, 255, 0))])

    public static func ops(keyStyle: String, colorway: String, rails: Bool, railShape: String) -> [Op] {
        let flat = rails && railShape == "flat"
        let r = SkinTokens.rgba, h = SkinTokens.hex
        let kt = SkinTokens.caseTokens(colorway).keyTint
        let tint: [Op] = (kt >> 24) != 0 ? [.fill(.solid(kt))] : []
        func darkTail(_ withCheeks: Bool) -> [Op] {
            var o: [Op] = [.hardLine(side: 0, width: 2, color: r(255, 255, 255, 0.07))]
            if withCheeks { o += [.edgeFade(side: 3, depth: 80, color: r(0, 0, 0, 0.9)), .edgeFade(side: 1, depth: 80, color: r(0, 0, 0, 0.9))] }
            o.append(.edgeFade(side: 2, depth: 90, color: r(0, 0, 0, 0.85)))
            return o
        }
        switch keyStyle {
        case "holo":
            if colorway == "black" { return [.fill(.solid(h("#000000")))] }
            return [.fill(.solid(h("#0a0a0c"))), .fill(radialSheen)] + tint + darkTail(rails && !flat)
        case "candy":
            if colorway == "black" { return [.fill(.solid(h("#000000")))] }
            return [.fill(.linear(angle: 177, stops: SkinTokens.stops([(0, "#dfe1e5"), (0.42, "#cccfd4"), (1, "#b9bcc2")]))),
                    .stripes(angle: 91, period: 2.5, light: r(255, 255, 255, 0.12), dark: r(0, 0, 0, 0.035))] + tint +
                [.hardLine(side: 0, width: 2, color: r(255, 255, 255, 0.75)), .ring(width: 1, color: r(0, 0, 0, 0.20)),
                 .edgeFade(side: 2, depth: 90, color: r(0, 0, 0, 0.18))]
        case "jelly":
            if colorway == "black" { return [.fill(.solid(h("#000000")))] }
            return [.fill(.linear(angle: 178, stops: SkinTokens.stops([(0, "#f4f4f4"), (0.45, "#e9e9e9"), (1, "#dbdbdb")])))] + tint +
                [.hardLine(side: 0, width: 2, color: h("#ffffff")), .ring(width: 1, color: r(0, 0, 0, 0.12)),
                 .edgeFade(side: 2, depth: 90, color: r(0, 0, 0, 0.14))]
        case "stone":
            return [.fill(.linear(angle: 180, stops: SkinTokens.stops([(0, "#38373c"), (0.25, "#302f34"), (0.43, "#252428"), (0.61, "#1e1d21"), (0.79, "#18171a"), (0.98, "#111013")]))),
                    .fill(.radial(cx: 0.5, cy: 1, rx: 1.4, ry: 1, stops: [GradientStop(0, r(0, 0, 0, 0.5)), GradientStop(0.6, r(0, 0, 0, 0))])),
                    .fill(.radial(cx: 0.5, cy: 0, rx: 1.2, ry: 0.9, stops: [GradientStop(0, r(255, 255, 255, 0.03)), GradientStop(0.55, r(255, 255, 255, 0))]))] +
                tint + [.grain] + darkTail(rails && !flat)
        case "chalk":
            let b = h("#c8c7c0")
            return [.fill(SkinTokens.caseForStyle("chalk", colorway).lip)] + (0..<4).map { .hardLine(side: $0, width: 2, color: b) }
        case "katli":
            return [.fill(SkinTokens.caseForStyle("katli", colorway).lip)]
        case "slate":
            let b = h("#5b5e5b")
            return [.fill(.linear(angle: 145, stops: SkinTokens.stops([(0, "#464846"), (1, "#242625")])))] + (0..<4).map { .hardLine(side: $0, width: 3, color: b) }
        default:
            var o: [Op] = [.fill(.solid(h("#0a0a0c")))]
            if flat {
                o.append(.fill(.linear(angle: 90, stops: [GradientStop(0, r(0, 0, 0, 0.5)), GradientStop(0.06, r(0, 0, 0, 0)), GradientStop(0.94, r(0, 0, 0, 0)), GradientStop(1, r(0, 0, 0, 0.5))])))
            } else {
                o.append(.fill(radialSheen))
                if rails { o.append(.fill(.linear(angle: 90, stops: [GradientStop(0, r(0, 0, 0, 0.85)), GradientStop(0.07, r(0, 0, 0, 0)), GradientStop(0.93, r(0, 0, 0, 0)), GradientStop(1, r(0, 0, 0, 0.85))]))) }
            }
            return o + darkTail(rails && !flat)
        }
    }

    /// Light decks need dark ink on the strip/function row.
    public static func isLightDeck(keyStyle: String, colorway: String) -> Bool {
        switch keyStyle {
        case "chalk", "katli": return true
        case "candy", "jelly": return colorway != "black"
        default: return false
        }
    }
}

/// Keycap art recipes. Ported from KeycapPainter.kt render* functions.
public enum KeycapRecipe {
    public enum Shape: Equatable, Sendable {
        case roundRect(radius: Double)
        /// A round rect inside the cap box with elliptical radii (candy).
        case ellipseRect(rect: LRect, rx: Double, ry: Double)
        /// Trapezoid (space-generic): (0,0) (w,0) (.915w,h) (.085w,h), corners rounded by `corner`.
        case trapezoid(corner: Double)
        /// Jelly's pillow space bar path (702×443 viewbox mapped to the cap).
        case jellySpace
        /// Katli's rotated square.
        case diamond
    }
    public enum Transform: Equatable, Sendable {
        case none
        /// Translate to centre, scale, rotate (deg), skew-x (deg), back; then translate (0, dy).
        case centre(scale: Double, rotate: Double, skewX: Double, skewY: Double, dy: Double, preDy: Double)
    }
    public enum Op: Equatable, Sendable {
        case shadow(dx: Double, dy: Double, blur: Double, color: UInt32, clipOut: Bool)
        /// Fill the shape; `boundsH` limits the gradient box height fraction (1 = whole cap).
        case fill(SkinFill, boundsH: Double)
        case keyTint
        case inset(side: Int, thickness: Double, blur: Double, color: UInt32)
        /// A border drawn inside the shape (CSS border-box).
        case border(width: Double, color: UInt32)
        /// A round rect outset around the shape (stone's halo rings).
        case outset(by: Double, radius: Double, color: UInt32)
        /// Stone's copper nub on the space bar.
        case stoneNub
        case solid(UInt32)
    }
    public struct Recipe: Equatable, Sendable {
        public var shape: Shape
        public var transform: Transform
        public var ops: [Op]
        /// Art dim applied to the whole cap image when pressed (1 = none).
        public var dim: Double
    }

    /// Key families as KeycapPainter.CapKind.
    public enum CapKind: String, Sendable { case letter, punc, fn, sym, bksp, enter, shift, space, number }

    /// Ported from KeycapPainter.effectiveStyle.
    public static func effectiveStyle(_ ks: String, _ kind: CapKind) -> String {
        let six: Set<String> = ["holo", "candy", "jelly", "stone", "chalk", "slate"]
        switch kind {
        case .number: return "numpad"
        case .space: return six.contains(ks) ? ks : "space-generic"
        case .letter: return ks
        case .bksp, .enter, .shift: return six.contains(ks) ? ks : "soft"
        case .punc, .fn, .sym: return ["holo", "stone", "chalk", "slate"].contains(ks) ? ks : "soft"
        }
    }
    /// Ported from KeycapPainter.pressDropFor.
    public static func pressDrop(_ style: String) -> Double {
        switch style {
        case "blocky": return 2
        case "chalk": return 1
        case "slate": return 2
        case "jelly", "stone", "holo", "katli": return 0
        default: return 3
        }
    }
    static let pressedDimTable: [String: Double] = [
        "soft": 0.72, "sharp": 0.70, "angled": 0.72, "jellybean": 0.76, "blocky": 0.74,
        "space-generic": 0.72, "numpad": 0.72, "candy": 0.90, "jelly": 0.86, "stone": 0.85,
        "chalk": 0.90, "slate": 0.82,
    ]
    /// Ported from KeycapPainter.pressedDim.
    public static func pressedDim(_ style: String, _ kind: CapKind) -> Double {
        if style == "candy" { return 0.648 }
        if style == "jelly" && kind == .space { return 0.6192 }
        return pressedDimTable[style] ?? 1
    }
    /// Ported from KeycapPainter.elementDim (legend brightness when pressed).
    public static func elementDim(_ style: String, _ kind: CapKind) -> Double {
        switch style {
        case "sharp": return 0.70
        case "angled": return 0.72
        case "jellybean": return 0.76
        case "blocky": return 0.74
        case "stone": return 0.85
        case "chalk": return 0.90
        case "holo": return 1.35
        case "jelly" where [.letter, .bksp, .enter, .shift].contains(kind): return 0.86
        default: return 0.72
        }
    }

    private static let r = SkinTokens.rgba
    private static func s(_ p: Double, _ hx: String) -> GradientStop { GradientStop(p, SkinTokens.hex(hx)) }
    private static func a(_ p: Double, _ r: Int, _ g: Int, _ b: Int, _ al: Double) -> GradientStop { GradientStop(p, SkinTokens.rgba(r, g, b, al)) }

    /// Build the recipe for one cap. Returns nil for holo (drawn live, no cap art).
    public static func recipe(style: String, kind: CapKind, col: Int?, right: Bool, pressed: Bool,
                              w: Double, h: Double, colorway: String, capSize: Double) -> Recipe? {
        let black = colorway == "black"
        let dim = pressed ? pressedDim(style, kind) : 1
        let liftShadows: [Op] = [
            .shadow(dx: 0, dy: 7, blur: 12, color: r(0, 0, 0, 0.55), clipOut: false),
            .shadow(dx: 0, dy: 4, blur: 5, color: r(0, 0, 0, 0.66), clipOut: false),
            .shadow(dx: 0, dy: 1, blur: 1, color: r(255, 255, 255, 0.06), clipOut: false),
        ]
        let pressedTail: [Op] = [
            .inset(side: 0, thickness: 4.5, blur: 9, color: r(0, 0, 0, 0.88)),
            .inset(side: 0, thickness: 1.5, blur: 0, color: r(255, 255, 255, 0.16)),
            .shadow(dx: 0, dy: 1, blur: 2, color: r(0, 0, 0, 0.5), clipOut: true),
        ]
        switch style {
        case "holo":
            return nil
        case "katli":
            return Recipe(shape: .diamond, transform: .none,
                          ops: [.solid(SkinTokens.hex(pressed ? "#daddda" : "#f1f2f0")), .border(width: 1.5 * (w / 120), color: SkinTokens.hex("#aeb2ad"))], dim: 1)
        case "sharp":
            var o: [Op] = pressed ? [] : [.shadow(dx: 0, dy: 6, blur: 11, color: r(0, 0, 0, 0.62), clipOut: false), .shadow(dx: 0, dy: 2, blur: 3, color: r(0, 0, 0, 0.7), clipOut: false)]
            o += [.fill(.linear(angle: 180, stops: [s(0, "#41414a"), s(0.52, "#26262c"), s(1, "#17171b")]), boundsH: 1),
                  .fill(.linear(angle: 123, stops: [a(0, 255, 255, 255, 0.07), a(0.4, 0, 0, 0, 0), a(0.56, 0, 0, 0, 0.42), a(0.74, 0, 0, 0, 0.8), a(1, 8, 8, 8, 0.96)]), boundsH: 1),
                  .fill(.linear(angle: 180, stops: [a(0, 255, 255, 255, 0.3), a(0.13, 255, 255, 255, 0)]), boundsH: 1), .keyTint]
            o += pressed ? pressedTail : [.inset(side: 2, thickness: 5, blur: 5, color: r(0, 0, 0, 0.72)), .inset(side: 3, thickness: 1, blur: 0, color: r(255, 255, 255, 0.14)), .inset(side: 0, thickness: 2, blur: 0, color: r(255, 255, 255, 0.6))]
            return Recipe(shape: .roundRect(radius: 5), transform: .none, ops: o, dim: dim)
        case "angled":
            var o: [Op] = pressed ? [] : [.shadow(dx: 0, dy: 6, blur: 11, color: r(0, 0, 0, 0.6), clipOut: false), .shadow(dx: 0, dy: 2, blur: 3, color: r(0, 0, 0, 0.7), clipOut: false)]
            o += [.fill(.linear(angle: 180, stops: [s(0, "#4a4a52"), s(0.55, "#2c2c33"), s(1, "#161619")]), boundsH: 1),
                  .fill(.linear(angle: right ? 254 : 106, stops: [a(0.53, 0, 0, 0, 0), a(0.565, 255, 255, 255, 0.55), a(0.61, 0, 0, 0, 0.62), a(0.8, 0, 0, 0, 0.92), s(1, "#050505")]), boundsH: 1),
                  .fill(.linear(angle: 180, stops: [a(0, 255, 255, 255, 0.36), a(0.15, 255, 255, 255, 0)]), boundsH: 1), .keyTint]
            o += pressed ? pressedTail : [.inset(side: 2, thickness: 6, blur: 6, color: r(0, 0, 0, 0.72)), .inset(side: right ? 1 : 3, thickness: 3, blur: 0, color: r(255, 255, 255, 0.14)), .inset(side: 0, thickness: 3, blur: 0, color: r(255, 255, 255, 0.65))]
            return Recipe(shape: .roundRect(radius: 7), transform: .none, ops: o, dim: dim)
        case "jellybean":
            var o: [Op] = pressed ? [] : [.shadow(dx: 0, dy: 6, blur: 12, color: r(0, 0, 0, 0.55), clipOut: false), .shadow(dx: 0, dy: 2, blur: 3, color: r(0, 0, 0, 0.6), clipOut: false)]
            o += [.fill(.radial(cx: 0.5, cy: 0.38, rx: 1.2, ry: 1.2, stops: [s(0, "#52525c"), s(0.46, "#3a3a42"), s(0.78, "#26262d"), s(1, "#1b1b21")]), boundsH: 1),
                  .fill(.radial(cx: 0.5, cy: 0, rx: 0.95, ry: 0.7, stops: [a(0, 255, 255, 255, 0.55), a(0.6, 255, 255, 255, 0)]), boundsH: 1), .keyTint]
            o += pressed ? [.inset(side: 2, thickness: 5, blur: 10, color: r(0, 0, 0, 0.7)), .inset(side: 0, thickness: 2, blur: 0, color: r(255, 255, 255, 0.22)), .shadow(dx: 0, dy: 1, blur: 2, color: r(0, 0, 0, 0.5), clipOut: true)]
                : [.inset(side: 2, thickness: 4.5, blur: 9, color: r(0, 0, 0, 0.42)), .inset(side: 0, thickness: 1.5, blur: 1, color: r(255, 255, 255, 0.72))]
            return Recipe(shape: .roundRect(radius: 30), transform: .none, ops: o, dim: dim)
        case "blocky":
            var o: [Op] = pressed ? [] : [.shadow(dx: 0, dy: 4, blur: 7, color: r(0, 0, 0, 0.5), clipOut: false), .shadow(dx: 0, dy: 2, blur: 3, color: r(0, 0, 0, 0.6), clipOut: false)]
            o += [.fill(.linear(angle: 180, stops: [s(0, "#3a3a40"), s(0.55, "#2a2a30"), s(1, "#1d1d22")]), boundsH: 1),
                  .fill(.linear(angle: 180, stops: [a(0, 255, 255, 255, 0.14), a(0.16, 255, 255, 255, 0)]), boundsH: 1), .keyTint]
            o += pressed ? [.inset(side: 2, thickness: 3.5, blur: 7, color: r(0, 0, 0, 0.78)), .inset(side: 0, thickness: 1, blur: 0, color: r(255, 255, 255, 0.14)), .shadow(dx: 0, dy: 1, blur: 2, color: r(0, 0, 0, 0.5), clipOut: true)]
                : [.inset(side: 2, thickness: 2, blur: 4, color: r(0, 0, 0, 0.5)), .inset(side: 0, thickness: 1, blur: 0, color: r(255, 255, 255, 0.3))]
            return Recipe(shape: .roundRect(radius: 4), transform: .none, ops: o, dim: dim)
        case "chalk":
            var o: [Op] = pressed ? [] : [.shadow(dx: 0, dy: 2, blur: 2, color: SkinTokens.hex("#b7b6af"), clipOut: false)]
            o += [.fill(.linear(angle: 100, stops: [s(0, "#f8f6ef"), s(1, "#e9e7e0")]), boundsH: 1), .border(width: 1, color: SkinTokens.hex("#c9c8c1"))]
            return Recipe(shape: .roundRect(radius: 5), transform: .none, ops: o, dim: dim)
        case "slate":
            return Recipe(shape: .roundRect(radius: 9), transform: .none, ops: [
                .shadow(dx: 0, dy: 5, blur: 7, color: r(0, 0, 0, 0.6), clipOut: false),
                .fill(.linear(angle: 180, stops: [s(0, "#313331"), s(1, "#222422")]), boundsH: 1),
                .inset(side: 0, thickness: 1, blur: 0, color: r(255, 255, 255, 0.08)),
                .border(width: 2, color: SkinTokens.hex("#101110")),
            ], dim: dim)
        case "candy":
            let isSpace = kind == .space
            let ins = isSpace ? CapGeometry.cssInset(w, h, 0.08, 0.04, 0.08, 0.04) : CapGeometry.cssInset(w, h, 0.02, 0.10, 0.02, 0.10)
            let rect = LRect(ins[0], ins[1], ins[2], ins[3])
            let rx = isSpace ? rect.width * 0.19 : rect.width * 0.46
            let ry = isSpace ? rect.height * 0.38 : rect.height * 0.40
            var o: [Op] = pressed ? [] : [.shadow(dx: 0, dy: 6, blur: 9, color: r(0, 0, 0, 0.4), clipOut: false)]
            o.append(.fill(black ? .linear(angle: 158, stops: [s(0, "#3a3a3e"), s(0.45, "#29292d"), s(1, "#1d1d20")])
                               : .linear(angle: 158, stops: [s(0, "#f4f5f7"), s(0.42, "#e2e4e8"), s(0.78, "#cfd2d7"), s(1, "#c4c7cd")]), boundsH: 1))
            if !black { o.append(.keyTint) }
            o += pressed ? [.inset(side: 2, thickness: 4.5, blur: 9, color: r(0, 0, 0, 0.3)), .inset(side: 0, thickness: 1, blur: 0, color: r(255, 255, 255, 0.4))]
                : [.inset(side: 2, thickness: 3, blur: 6, color: black ? r(0, 0, 0, 0.5) : r(0, 0, 0, 0.16)), .inset(side: 0, thickness: 6, blur: 5, color: black ? r(255, 255, 255, 0.14) : r(255, 255, 255, 0.85))]
            o.append(.border(width: 6, color: SkinTokens.hex(black ? "#0c0c0e" : "#2c2d2f")))
            if pressed { o.append(.shadow(dx: 0, dy: 1, blur: 2, color: r(0, 0, 0, 0.4), clipOut: true)) }
            return Recipe(shape: .ellipseRect(rect: rect, rx: rx, ry: ry),
                          transform: .centre(scale: capSize, rotate: isSpace ? 0 : 11, skewX: isSpace ? -11 : 0, skewY: 0, dy: 0, preDy: 0),
                          ops: o, dim: dim)
        case "jelly":
            let fillSpec: SkinFill = black ? .linear(angle: 168, stops: [s(0, "#232327"), s(1, "#17171a")]) : .linear(angle: 168, stops: [s(0, "#fbfbfb"), s(1, "#e9e9e9")])
            if kind == .space {
                var o: [Op] = [.fill(fillSpec, boundsH: 1)]
                if !black { o.append(.keyTint) }
                o.append(.border(width: CapGeometry.jellySpaceStrokeWidth(w, h), color: SkinTokens.hex("#4a4a4c")))
                return Recipe(shape: .jellySpace, transform: .centre(scale: capSize, rotate: 0, skewX: 0, skewY: 0, dy: 0, preDy: 38), ops: o, dim: dim)
            }
            let sk = CapGeometry.jellySkew(col)
            var o: [Op] = pressed ? [] : [.shadow(dx: 0, dy: 5, blur: 3, color: black ? r(0, 0, 0, 0.5) : r(0, 0, 0, 0.16), clipOut: false)]
            o.append(.fill(fillSpec, boundsH: 1))
            if !black { o.append(.keyTint) }
            o.append(.border(width: 7, color: SkinTokens.hex("#4a4a4c")))
            o += black ? [.inset(side: 0, thickness: 2.5, blur: 2, color: r(255, 255, 255, 0.07)), .inset(side: 2, thickness: 3.5, blur: 4, color: r(0, 0, 0, 0.4))]
                : [.inset(side: 0, thickness: 2.5, blur: 2, color: r(255, 255, 255, 0.9)), .inset(side: 2, thickness: 3.5, blur: 4, color: r(0, 0, 0, 0.05))]
            return Recipe(shape: .roundRect(radius: 50),
                          transform: .centre(scale: capSize, rotate: 0, skewX: 0, skewY: sk.skewDeg, dy: sk.offsetY, preDy: 0), ops: o, dim: dim)
        case "stone":
            let isSpace = kind == .space
            let rad = isSpace ? min(w, h) / 2 : 56
            var o: [Op] = pressed ? [] : [.shadow(dx: 0, dy: isSpace ? 0 : 14, blur: isSpace ? 0 : 22, color: r(0, 0, 0, 0.35), clipOut: false)]
            o += [.outset(by: 6, radius: rad + 6, color: r(94, 93, 100, 0.22)), .outset(by: 4, radius: rad + 4, color: SkinTokens.hex("#0d0c11"))]
            if isSpace { o.append(.fill(.radial(cx: 0.5, cy: 0.88, rx: 0.6, ry: 0.45, stops: [a(0, 58, 57, 64, 0.9), a(0.7, 58, 57, 64, 0)]), boundsH: 1)) }
            o += [.fill(.linear(angle: 180, stops: [s(0.02, "#0f0f13"), s(0.2, "#17161b"), s(0.45, "#1e1d24"), s(0.88, "#34333a"), s(0.96, "#2a2930"), s(1, "#0a090e")]), boundsH: 1),
                  .inset(side: 0, thickness: 3, blur: 3, color: r(140, 139, 150, 0.28)),
                  .inset(side: 2, thickness: 3, blur: 6, color: r(0, 0, 0, 0.55))]
            if isSpace { o.append(.stoneNub) }
            return Recipe(shape: .roundRect(radius: rad),
                          transform: pressed ? .centre(scale: 0.96, rotate: 0, skewX: 0, skewY: 0, dy: 0, preDy: 0) : .none, ops: o, dim: dim)
        case "space-generic":
            return Recipe(shape: .trapezoid(corner: 10), transform: .none, ops: [
                .shadow(dx: 0, dy: 3, blur: 4, color: r(0, 0, 0, 0.5), clipOut: false),
                .fill(.linear(angle: 180, stops: [s(0, "#a6a6a6"), s(0.09, "#6e6e6e"), s(0.34, "#565656"), s(0.64, "#4e4e4e"), s(1, "#454545")]), boundsH: 1),
                .keyTint,
                .fill(.linear(angle: 180, stops: [a(0, 255, 255, 255, 0.28), a(0.28, 0, 0, 0, 0)]), boundsH: 0.09),
                .inset(side: 2, thickness: 3, blur: 5, color: r(0, 0, 0, 0.5)),
                .inset(side: 0, thickness: 1, blur: 0, color: r(255, 255, 255, 0.4)),
            ], dim: dim)
        case "numpad":
            let isFn = kind == .fn
            var o: [Op] = pressed ? [] : liftShadows
            if isFn {
                o.append(.fill(.linear(angle: 180, stops: [s(0, "#2d2d32"), s(1, "#18181c")]), boundsH: 1))
            } else {
                o += [.fill(.radial(cx: 0.5, cy: 0.3, rx: 1.35, ry: 1.5, stops: [s(0, "#4a4a4a"), s(0.3, "#393939"), s(0.55, "#2a2a2a"), s(0.8, "#1d1d1d"), s(1, "#181818")]), boundsH: 1),
                      .fill(.radial(cx: 0.5, cy: 0.07, rx: 0.62, ry: 0.3, stops: [a(0, 255, 255, 255, 0.32), a(0.7, 255, 255, 255, 0)]), boundsH: 1)]
            }
            o.append(.keyTint)
            o += pressed ? [.inset(side: 0, thickness: 4.5, blur: 9, color: r(0, 0, 0, 0.85)), .inset(side: 0, thickness: 1.5, blur: 0, color: r(255, 255, 255, 0.18))]
                : [.inset(side: 2, thickness: 4.5, blur: 9, color: r(0, 0, 0, 0.46)), .inset(side: 2, thickness: 2, blur: 0, color: r(170, 170, 170, 0.2)), .inset(side: 0, thickness: 2, blur: 0, color: r(255, 255, 255, 0.78))]
            return Recipe(shape: .roundRect(radius: 10), transform: .none, ops: o, dim: dim)
        default: // soft
            var o: [Op] = pressed ? [] : liftShadows
            o += [.fill(.radial(cx: right ? 0.6 : 0.4, cy: 0.3, rx: 1.35, ry: 1.5, stops: [s(0, "#4a4a4a"), s(0.3, "#393939"), s(0.55, "#2a2a2a"), s(0.8, "#1d1d1d"), s(1, "#181818")]), boundsH: 1),
                  .fill(.linear(angle: right ? 263 : 97, stops: [a(0.64, 0, 0, 0, 0), a(0.67, 235, 235, 235, 0.07), a(0.715, 0, 0, 0, 0.48), a(0.77, 0, 0, 0, 0.82), a(0.87, 6, 6, 6, 0.97), s(1, "#141414")]), boundsH: 1),
                  .fill(.linear(angle: 180, stops: [a(0, 240, 240, 240, 0.58), a(0.1, 125, 125, 125, 0.14), a(0.24, 0, 0, 0, 0)]), boundsH: 1),
                  .fill(.radial(cx: right ? 0.78 : 0.22, cy: 0.04, rx: 0.98, ry: 0.84, stops: [a(0, 220, 220, 220, 0.5), a(0.34, 125, 125, 125, 0.13), a(0.6, 0, 0, 0, 0)]), boundsH: 1),
                  .fill(.radial(cx: right ? 0.7 : 0.3, cy: 0.07, rx: 0.62, ry: 0.3, stops: [a(0, 255, 255, 255, 0.34), a(0.7, 255, 255, 255, 0)]), boundsH: 1),
                  .keyTint]
            o += pressed ? [.inset(side: 0, thickness: 4.5, blur: 9, color: r(0, 0, 0, 0.85)), .inset(side: 0, thickness: 1.5, blur: 0, color: r(255, 255, 255, 0.18)), .shadow(dx: 0, dy: 1, blur: 2, color: r(0, 0, 0, 0.5), clipOut: true)]
                : [.inset(side: 2, thickness: 4.5, blur: 9, color: r(0, 0, 0, 0.46)), .inset(side: 2, thickness: 2, blur: 0, color: r(170, 170, 170, 0.2)),
                   .inset(side: right ? 1 : 3, thickness: 1.5, blur: 0, color: r(225, 225, 225, 0.4)), .inset(side: 0, thickness: 2, blur: 0, color: r(255, 255, 255, 0.78))]
            return Recipe(shape: .roundRect(radius: 10), transform: .none, ops: o, dim: dim)
        }
    }

    /// Whether the key tint applies for this style/colourway (KeycapPainter.keyTintOverlay).
    public static func keyTintApplies(keyStyle: String, colorway: String) -> Bool {
        if keyStyle == "stone" { return false }
        if colorway == "black" && (keyStyle == "candy" || keyStyle == "jelly") { return false }
        return (SkinTokens.caseTokens(colorway).keyTint >> 24) != 0
    }

    /// Legend look per style. Ported from KeycapPainter.drawStandardLegend and the
    /// per-style legend functions.
    public struct LegendSpec: Equatable, Sendable {
        public var size: Double
        public var color: UInt32
        public var bold: Bool
        public var altSize: Double
        public var altColor: UInt32
        /// 0 centred, 1 bottom-aligned (candy/jelly/chalk), 2 standard offset.
        public var placement: Int
        public var shadow: Bool
    }

    public static func legendSpec(style: String, kind: CapKind, colorway: String, stealth: Bool, braille: Bool,
                                  primary: UInt32, alt: UInt32) -> LegendSpec {
        let black = colorway == "black"
        let h = SkinTokens.hex
        switch style {
        case "candy":
            let c = stealth ? h(black ? "#333338" : "#c9ccd2") : h(black ? "#e9e9ed" : "#202224")
            return LegendSpec(size: braille ? 36 : 54, color: c, bold: true, altSize: braille ? 42 : 26, altColor: h(black ? "#8fb8e8" : "#2f63a6"), placement: 1, shadow: false)
        case "jelly":
            let c = stealth ? h(black ? "#2a2a2e" : "#dedede") : h(black ? "#e7e7eb" : "#3a3a3c")
            return LegendSpec(size: braille ? 32 : 48, color: c, bold: true, altSize: braille ? 42 : 25, altColor: h(black ? "#a2a2ab" : "#5a5a5c"), placement: 1, shadow: false)
        case "stone":
            return LegendSpec(size: 56, color: h("#b9b7c1"), bold: false, altSize: 56, altColor: h("#87868f"), placement: 0, shadow: true)
        case "chalk":
            return LegendSpec(size: 52, color: h("#393b38"), bold: false, altSize: 52 * 0.68, altColor: h("#e96c59"), placement: 1, shadow: false)
        case "slate":
            return LegendSpec(size: 80, color: h("#e1e3df"), bold: false, altSize: 36, altColor: h("#9a9c98"), placement: 0, shadow: false)
        case "katli":
            return LegendSpec(size: 0, color: h("#666b67"), bold: false, altSize: 0, altColor: h("#e53655"), placement: 0, shadow: false)
        default:
            let size: Double = braille ? 42 : (kind == .punc ? 58 : (kind == .number ? 80 : 63))
            let c = stealth ? BoardColor.withAlpha(h("#5c5c5c"), 230) : primary
            return LegendSpec(size: size, color: c, bold: false, altSize: 30, altColor: alt, placement: 2, shadow: true)
        }
    }

    /// Braille cells a–z. Ported from KeycapPainter.BRAILLE_MAP.
    public static func braille(_ text: String) -> String {
        let map: [Character: Character] = [
            "a": "⠁", "b": "⠃", "c": "⠉", "d": "⠙", "e": "⠑", "f": "⠋", "g": "⠛", "h": "⠓", "i": "⠊", "j": "⠚",
            "k": "⠅", "l": "⠇", "m": "⠍", "n": "⠝", "o": "⠕", "p": "⠏", "q": "⠟", "r": "⠗", "s": "⠎", "t": "⠞",
            "u": "⠥", "v": "⠧", "w": "⠺", "x": "⠭", "y": "⠽", "z": "⠵",
        ]
        return String(text.map { ch in map[Character(ch.lowercased())] ?? ch })
    }
}
