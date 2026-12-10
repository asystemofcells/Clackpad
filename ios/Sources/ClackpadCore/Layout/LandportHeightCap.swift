import Foundation

extension LandportLayout {
    /// The Key Height maximum before the range was widened to 0.6-2.0: at or under it the landscape
    /// board is never height-capped (NativeLandscapeKeyboardView.OLD_KEY_H_MAX).
    public static let oldKeyHMax = 1.5
    /// Above `oldKeyHMax` the landscape board is shrunk, through the effective key height, to at most this
    /// share of the screen height (LAND_MAX_SCREEN_FRAC).
    public static let maxScreenFrac = 0.7

    /// `updateGeometry`: the landscape geometry with the key height lowered, by bisection, until the
    /// board is at most `maxScreenFrac` of `screenHeight` tall at `scale` points per design unit, never
    /// below `oldKeyHMax`.
    public static func computeCapped(_ input: LandportInput, scale: Double, screenHeight: Double) -> LandportGeometry {
        let g = compute(input)
        let maxBoardH = screenHeight * maxScreenFrac
        guard scale > 0, input.keyH > oldKeyHMax, maxBoardH > 0, Double(g.kbh) * scale > maxBoardH else { return g }
        var lo = oldKeyHMax, hi = input.keyH
        for _ in 0..<10 {
            let mid = (lo + hi) / 2
            var i = input; i.keyH = mid
            if Double(compute(i).kbh) * scale > maxBoardH { hi = mid } else { lo = mid }
        }
        var i = input; i.keyH = lo
        return compute(i)
    }
}
