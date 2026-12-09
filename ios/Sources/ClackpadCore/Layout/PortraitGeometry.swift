import Foundation

/// Inputs of the portrait canvas maths. Port of `PortraitGeometryInput` (PortraitGeometry.kt).
public struct PortraitGeometryInput: Equatable, Sendable {
    public var keyStyle = "soft"
    public var fretH = 28
    public var rowGap = 8
    public var keyH = 1.2
    public var suggRow = true
    public var suggSize = 1.0
    public var rails = false
    public var oneHandMult = 0
    public var oneHandSide = "right"
    public var floatMode = false
    public var padGapTop = 0
    public var padGapBottom = 0
    public var adaptiveRow = false
    public var symRow = false
    public var puncRow = false
    public var layoutGeometry = "staggered"
    public var chinShown = true
    public var chinH = 64
    public var capsBar = true
    public var chinMode = "off"
    public init() {}
}

/// Every field is a design-unit value on the fixed `KBW = 1637` canvas.
/// Port of `PortraitGeometry` (PortraitGeometry.kt).
public struct PortraitGeometry: Equatable, Sendable {
    public var kbw, suggH, funcH, funcY, lipY, caseTop, railCur, ohW, keyW: Int
    public var colX: [Int]
    public var keyAreaL, keyAreaW, fh: Int
    public var adpRowH, symRowH, frAdpY, adpY, frSymY, symY: Int
    public var fr1Y, r1Y, r1H, fr2Y, r2Y, r2H, fr3Y, r3Y, r3H: Int
    public var spX, spY, spW, spH: Int
    public var fr4Y, puncY, puncRowH, bezelY, bezel, kbh: Int
    /// `[x, y, w, h]` of the caps-lock LED tab, or nil.
    public var capsTab: [Int]?
    /// `[x, y, w, h]` per fret bar.
    public var fretRects: [[Int]]

    /// The centre of the key area: where the trackpad orb and the strip divider stand.
    public var padCenterX: Double { PortraitLayout.padCenterX(colX, keyW) }
}

/// Port of `PortraitLayout` (PortraitGeometry.kt): `computeLayout()` of keyboard.html.
public enum PortraitLayout {
    public static let KBW = 1637
    public static let BEZEL = 40
    public static let RAIL = 62
    public static let OH_UNIT = 120
    public static let COL_GAP = 14
    public static let MIN_POP_CLEARANCE = 140
    public static let FUNC_H = 138

    public static let noFretStyles: Set<String> = ["candy", "jelly", "jellybean", "blocky", "holo", "stone", "chalk", "slate", "katli"]
    public static func fretsOn(_ keyStyle: String) -> Bool { !noFretStyles.contains(keyStyle) }

    public static func isOrtho(_ keyStyle: String, _ layoutGeometry: String) -> Bool {
        switch keyStyle {
        case "chalk": return false
        case "slate": return true
        default: return layoutGeometry == "ortho"
        }
    }

    public static func padCenterX(_ colX: [Int], _ keyW: Int) -> Double { Double(colX[0] + colX[9] + keyW) / 2.0 }

    public static func compute(_ i: PortraitGeometryInput) -> PortraitGeometry {
        let fretsOn = fretsOn(i.keyStyle)
        let fh = fretsOn ? i.fretH : kclamp(i.rowGap, 0, 60)
        let kh = i.keyH
        let ss = kclamp(i.suggSize, 1.0, 1.7)
        let suggH = !i.suggRow ? 0 : kround(62.0 * ss) + 44
        let funcH = FUNC_H
        let th = suggH
        let railCur = i.rails ? RAIL : 0
        let ohW = (i.oneHandMult > 0 && !i.floatMode) ? i.oneHandMult * OH_UNIT : 0
        let leftPad = railCur + ((ohW != 0 && i.oneHandSide == "left") ? ohW : 0)
        let rightPad = railCur + ((ohW != 0 && i.oneHandSide == "right") ? ohW : 0)
        let usable = KBW - leftPad - rightPad
        let keyW = Int((Double(usable - 9 * COL_GAP) / 10.0).rounded(.down))
        let colX = (0..<10).map { leftPad + $0 * (keyW + COL_GAP) }
        let keyAreaL = leftPad
        let keyAreaW = usable

        let r1H = kround(112 * kh), r2H = kround(108 * kh), r3H = kround(112 * kh)
        let padTop = max(0, i.padGapTop), padBot = max(0, i.padGapBottom)
        let funcY = max(th + padTop, MIN_POP_CLEARANCE)
        let lipY = funcY + funcH + padBot
        let caseTop = lipY
        let adpRowH = i.adaptiveRow ? kround(84 * kh) : 0
        let symRowH = i.symRow ? kround(88 * kh) : 0

        var topY = lipY
        let frAdpY = topY
        let adpY = topY + (i.adaptiveRow ? fh : 0)
        topY = adpY + adpRowH
        let frSymY = topY
        let symY = topY + (i.symRow ? fh : 0)
        topY = symY + symRowH
        let fr1Y = topY
        let r1Y = fr1Y + fh
        let fr2Y = r1Y + r1H
        let r2Y = fr2Y + fh
        let fr3Y = r2Y + r2H
        let r3Y = fr3Y + fh

        let halfGap = kround(Double(COL_GAP) * 1.3)
        let spX: Int, spW: Int
        if isOrtho(i.keyStyle, i.layoutGeometry) {
            spX = colX[7]
            spW = colX[9] - kround(Double(COL_GAP) * 0.6) - spX
        } else {
            spX = colX[3] + keyW + halfGap
            spW = colX[6] - kround(Double(COL_GAP) * 0.6) - spX
        }
        let spY = r3Y + 4
        let spH = r3H - 8

        let puncRowH = i.puncRow ? kround(80 * kh) : 0
        let fr4Y = r3Y + r3H
        let puncY = fr4Y + (i.puncRow ? fh : 0)
        let bezelYNormal = puncY + puncRowH
        let bezelY: Int
        if i.keyStyle == "katli" {
            let half = Double(keyAreaW) / 20.0
            bezelY = max(bezelYNormal, Int((Double(r1Y) + 7 * half + Double(fh)).rounded(.up)))
        } else {
            bezelY = bezelYNormal
        }
        let kbh = bezelY + BEZEL + (i.chinShown ? i.chinH : 0)

        var fretRects: [[Int]] = []
        if fretsOn {
            fretRects.append([keyAreaL, fr1Y, keyAreaW, i.fretH])
            fretRects.append([keyAreaL, fr2Y, keyAreaW, i.fretH])
            fretRects.append([keyAreaL, fr3Y, keyAreaW, i.fretH])
            if i.adaptiveRow { fretRects.append([keyAreaL, frAdpY, keyAreaW, i.fretH]) }
            if i.symRow { fretRects.append([keyAreaL, frSymY, keyAreaW, i.fretH]) }
            if i.puncRow { fretRects.append([keyAreaL, fr4Y, keyAreaW, i.fretH]) }
        }

        var capsTab: [Int]?
        if i.capsBar && (i.chinMode.isEmpty || i.chinMode == "off") {
            let spDrop = i.keyStyle == "jelly" ? 38 : 0
            let cw = kround(Double(spW) * 0.34)
            let cx = kround(Double(spX) + Double(spW - cw) / 2.0)
            let cy = spY + spH + spDrop
            let ternary = (BEZEL + spY + spH < bezelY) ? BEZEL : 22
            let ch = kclamp(ternary, 14, 26)
            capsTab = [cx, cy, cw, ch]
        }

        return PortraitGeometry(
            kbw: KBW, suggH: suggH, funcH: funcH, funcY: funcY, lipY: lipY, caseTop: caseTop,
            railCur: railCur, ohW: ohW, keyW: keyW, colX: colX, keyAreaL: keyAreaL, keyAreaW: keyAreaW, fh: fh,
            adpRowH: adpRowH, symRowH: symRowH, frAdpY: frAdpY, adpY: adpY, frSymY: frSymY, symY: symY,
            fr1Y: fr1Y, r1Y: r1Y, r1H: r1H, fr2Y: fr2Y, r2Y: r2Y, r2H: r2H, fr3Y: fr3Y, r3Y: r3Y, r3H: r3H,
            spX: spX, spY: spY, spW: spW, spH: spH,
            fr4Y: fr4Y, puncY: puncY, puncRowH: puncRowH, bezelY: bezelY, bezel: BEZEL, kbh: kbh,
            capsTab: capsTab, fretRects: fretRects)
    }
}
