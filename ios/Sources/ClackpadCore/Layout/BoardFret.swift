import Foundation

/// View-side maths of the fret-drawn suggestion surface. Port of FretSurface.kt (geometry and
/// plate metrics) and NativeKeyboardView.buildFretLayoutUnguarded; `FretSuggestionModel` already
/// holds the placement. Design units unless a name ends in `Pt`. One point is one dp on iOS.
extension FretSuggestionModel.FretConfig {
    /// `FretConfig.of(spec)`: the manifest entry with the user's options applied.
    public init(spec s: SuggestionSurfaceSpec) {
        self.init()
        fontSize = s.fontSizeSp
        colorRole = s.colorRole
        maxCandidates = kclamp(s.maxCandidates, 1, FretSuggestionModel.maxCandidates)
        placement = s.placement
        gesture = s.gesture
        showOnLandscape = s.showOnLandscape
        replaceStrip = s.replaceStrip
        layout = s.layout
        look = s.look
    }
}

public enum FretBoard {
    /// Most the tap zone may exceed the bar by (total, split above and below), in points.
    public static let extraPt = 14.0
    public static let minSegPt = 44.0
    public static let flickMinPt = 18.0
    static let padXPt = 7.0, gapPt = 5.0, edgePt = 6.0
    /// Key legend size in design units and the text look's share of it.
    static let legendDu = 50.0, textFrac = 0.6, textMinPt = 11.0, textMaxPt = 16.0

    /// A letter key's row (0..2) and centre x, as `buildFretLayoutUnguarded` collects them.
    public struct LetterKey: Equatable, Sendable {
        public var letter: Character, row: Int, centerX: Double
        public init(letter: Character, row: Int, centerX: Double) { self.letter = letter; self.row = row; self.centerX = centerX }
    }

    /// The three fret bars (one per row gap) and, per letter, the bar above its row and its key's centre.
    /// Empty (no bands) for the katli diamond board, which has no frets. `scale` is points per design unit.
    public static func layout(_ g: PortraitGeometry, keyStyle: String, letters: [LetterKey], scale: Double) -> FretSuggestionModel.FretLayout {
        guard scale > 0 else { return .empty() }
        let k = 1 / scale
        var lb = [Int](repeating: -1, count: 26)
        var lc = [Double](repeating: 0, count: 26)
        var bands: [FretSuggestionModel.Band] = []
        if keyStyle != "katli" {
            let e = edgePt * k
            let ys = [g.fr1Y, g.fr2Y, g.fr3Y], hs = [g.r1H, g.r2H, g.r3H]
            for i in 0..<3 {
                bands.append(FretSuggestionModel.Band(fret: i, x0: Double(g.keyAreaL) + e, x1: Double(g.keyAreaL + g.keyAreaW) - e,
                                                      y: Double(ys[i]), h: Double(g.fh), belowH: Double(hs[i])))
            }
            for l in letters where (0...2).contains(l.row) {
                guard let a = l.letter.lowercased().first?.asciiValue, a >= 97, a <= 122 else { continue }
                lb[Int(a) - 97] = l.row
                lc[Int(a) - 97] = l.centerX
            }
        }
        return FretSuggestionModel.FretLayout(bands: bands, letterBand: lb, letterCx: lc, minSegW: minSegPt * k, padX: padXPt * k, gap: gapPt * k)
    }

    /// The candidates the frets get: the strip's list without the typed word itself.
    public static func candidates(_ suggestions: [String], typed: String) -> [String] {
        suggestions.filter { typed.isEmpty || $0.caseInsensitiveCompare(typed) != .orderedSame }
    }

    /// Label text size in points: the configured size, held to what a plate of bar + `extraPt` can carry.
    public static func textPt(_ cfg: FretSuggestionModel.FretConfig, bandH: Double, scale: Double) -> Double {
        if cfg.textLook { return kclamp(legendDu * textFrac * scale, textMinPt, textMaxPt) }
        return min(Double(cfg.fontSize), (bandH * scale + extraPt) / 1.42)
    }

    /// Plate height in points. The text look keeps the plate look's tap geometry.
    public static func plateHeightPt(_ cfg: FretSuggestionModel.FretConfig, bandH: Double, scale: Double) -> Double {
        let t = cfg.textLook ? min(Double(cfg.fontSize), (bandH * scale + extraPt) / 1.42) : textPt(cfg, bandH: bandH, scale: scale)
        return kclamp(t * 1.42, bandH * scale, bandH * scale + extraPt)
    }

    /// Tap zone beyond the bar, in design units (total, split above and below).
    public static func extraTotalDu(_ cfg: FretSuggestionModel.FretConfig, bandH: Double, scale: Double) -> Double {
        kclamp(plateHeightPt(cfg, bandH: bandH, scale: scale) / scale - bandH, 0, extraPt / scale)
    }

    /// How far the tap zone reaches above the bar: half the extra, and for the text look the text box (at most `extraPt`).
    public static func upDu(_ cfg: FretSuggestionModel.FretConfig, bandH: Double, scale: Double) -> Double {
        let half = extraTotalDu(cfg, bandH: bandH, scale: scale) / 2
        if !cfg.textLook { return half }
        return max(half, min(textPt(cfg, bandH: bandH, scale: scale) / scale, extraPt / scale))
    }

    /// `FretSurface.tapHit`: nil gesture setting or no labels gives -1.
    public static func tapHit(_ segs: [FretSuggestionModel.Seg], _ layout: FretSuggestionModel.FretLayout,
                              _ cfg: FretSuggestionModel.FretConfig, scale: Double, x: Double, y: Double, anyGesture: Bool = false) -> Int {
        guard !segs.isEmpty, let b = layout.bands.first, anyGesture || cfg.tapEnabled else { return -1 }
        return FretSuggestionModel.tapHit(segs, layout, x, y, extraTotal: extraTotalDu(cfg, bandH: b.h, scale: scale),
                                          up: upDu(cfg, bandH: b.h, scale: scale))
    }

    /// `FretSurface.flickStart`.
    public static func flickStart(_ segs: [FretSuggestionModel.Seg], _ layout: FretSuggestionModel.FretLayout,
                                  _ cfg: FretSuggestionModel.FretConfig, x: Double, y: Double) -> Int {
        guard cfg.flickEnabled, !segs.isEmpty else { return -1 }
        return FretSuggestionModel.flickStartHit(segs, layout, x, y)
    }

    /// `FretSurface.isFlick`.
    public static func isFlick(_ cfg: FretSuggestionModel.FretConfig, dx: Double, dy: Double, scale: Double) -> Bool {
        FretSuggestionModel.isFlickUp(dx, dy, minUp: flickMinPt / scale)
    }

    /// `FretSurface.plateRect`: the label's plate in design units.
    public static func plateRect(_ s: FretSuggestionModel.Seg, _ layout: FretSuggestionModel.FretLayout,
                                 _ cfg: FretSuggestionModel.FretConfig, scale: Double) -> LRect {
        let b = layout.bands[s.band]
        let extra = extraTotalDu(cfg, bandH: b.h, scale: scale)
        if cfg.textLook {
            return LRect(s.x, max(0, b.y - upDu(cfg, bandH: b.h, scale: scale)), s.right, b.y + b.h + extra / 2)
        }
        let half = (b.h + extra) / 2
        let cy = b.y + b.h / 2
        let top = max(0, cy - half)
        return LRect(s.x, top, s.right, top + 2 * half)
    }
}
