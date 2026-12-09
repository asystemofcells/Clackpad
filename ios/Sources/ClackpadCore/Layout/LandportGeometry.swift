import Foundation

/// One landscape key. Port of `LandportKey` (LandportGeometry.kt).
public struct LandportKey: Equatable, Sendable {
    public enum Kind: String, Sendable { case letter, bksp, enter, space, punc, action }
    public var x, y, w, h: Double
    public var kind: Kind
    public var label: String
    public var alt: String?
    public var row: Int
    public var col: Int?
    public var right: Bool
    public var action = ""
    public var rect: LRect { LRect(x: x, y: y, w: w, h: h) }
    public init(_ x: Double, _ y: Double, _ w: Double, _ h: Double, _ kind: Kind, _ label: String, _ alt: String?,
                _ row: Int, _ col: Int?, _ right: Bool, action: String = "") {
        self.x = x; self.y = y; self.w = w; self.h = h; self.kind = kind; self.label = label; self.alt = alt
        self.row = row; self.col = col; self.right = right; self.action = action
    }
}

public struct LandportTrackpad: Equatable, Sendable {
    public let isBall: Bool
    public let rest: LRect
    public let engaged: LRect
}

public struct LandportInput: Equatable, Sendable {
    public var landLayout = "console"
    public var landSplit = 1.0
    public var portCursor = "pad"
    public var rows: [[String]] = KeyLayouts.forName(KeyLayouts.defaultLayout).rows()
    public var keyH = 1.0
    public var quickRow = false
    public init() {}
}

public struct LandportGeometry: Equatable, Sendable {
    public var kbw: Int
    public var kbh: Int
    public var landLayout: String
    public var keys: [LandportKey]
    public var lipRects: [LRect]
    public var bezelRects: [LRect]
    public var fretRects: [LRect]
    public var dividerRects: [LRect]
    public var centerPanelRect: LRect?
    public var stripRect: LRect
    public var quickRowRect: LRect?
    public var stripFullRect: LRect
    public var trackpad: LandportTrackpad?
    public var modeTogRect: LRect
    public var shiftRect: LRect
    public var ctrlRect: LRect
    public var altRect: LRect
    public var clickboxRect: LRect
    public var clickLeftRect: LRect
    public var clickRightRect: LRect
}

/// Landscape console / linear maths on the 3200-unit canvas. Port of `LandportLayout`.
public enum LandportLayout {
    public static let LW = 3200
    public static let LKH = 390
    static let LIPL = 10.0, FRL = 14.0
    static let baseR1 = 108.0, baseR2 = 104.0, baseR3 = 108.0
    static let BEZELL = 18.0, LIPY = 0.0
    static let modRowFrac = 0.40, conTpMaxFrac = 0.27, conRcFrac = 0.348, conTogFrac = 0.40
    static let GAP = 8.0, clearMin = 5.0, clearMax = 8.0
    static let linBottomClear = FRL
    static let quickRowFrac = 0.40
    public static let quickMinH = 158.0
    static let quickMaxH = 190.0
    static let touchMinH = quickMinH
    static let linQuickSugW = 490.0, linModH = 145.0, linModMaxFrac = 0.45

    struct RowGeom {
        let r1hl, r2hl, r3hl, fr1Y, r1Y, fr2Y, r2Y, fr3Y, r3Y, bezelY: Double
        let lkh: Int
        init(_ keyH: Double) {
            r1hl = Double(kround(baseR1 * keyH)); r2hl = Double(kround(baseR2 * keyH)); r3hl = Double(kround(baseR3 * keyH))
            fr1Y = LIPY + LIPL; r1Y = fr1Y + FRL; fr2Y = r1Y + r1hl; r2Y = fr2Y + FRL; fr3Y = r2Y + r2hl; r3Y = fr3Y + FRL
            bezelY = r3Y + r3hl
            lkh = kround(bezelY + BEZELL)
        }
    }

    public static func quickRowHeight(_ colH: Double) -> Double { kclamp(Double(kround(colH * quickRowFrac)), quickMinH, quickMaxH) }
    public static func consoleClear(_ cH: Double) -> Double { kclamp(Double(kround((cH - 2 * FRL - (2 * touchMinH + GAP)) / 2)), clearMin, clearMax) }

    public static func compute(_ input: LandportInput) -> LandportGeometry {
        let rg = RowGeom(input.keyH)
        return input.landLayout == "linear" ? computeLinear(input, rg) : computeConsole(input, rg)
    }

    static let r1Alt = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"]
    static let r2Alt = ["@", "#", "$", "_", "&", "-", "+", "(", ")", "/"]
    static let r3LeftAlt = ["*", "\"", "'", "!"]
    static let r3RightAlt = [":", ";", "?"]

    static func buildKeys(_ rows: [[String]], _ lx: (Int) -> Double, _ rx: (Int) -> Double, _ kw: Double, _ rg: RowGeom) -> [LandportKey] {
        precondition(rows.count == 3, "landport rows must be [r1(10), r2(9), r3(7)]")
        let r1 = rows[0], r2 = rows[1], r3 = rows[2]
        var k: [LandportKey] = []
        for i in 0..<5 { k.append(LandportKey(lx(i), rg.r1Y, kw, rg.r1hl, .letter, r1[i], r1Alt[i], 1, i, false)) }
        for i in 0..<5 { k.append(LandportKey(rx(i), rg.r1Y, kw, rg.r1hl, .letter, r1[5 + i], r1Alt[5 + i], 1, 5 + i, true)) }
        for i in 0..<5 { k.append(LandportKey(lx(i), rg.r2Y, kw, rg.r2hl, .letter, r2[i], r2Alt[i], 2, i, false)) }
        for i in 0..<4 { k.append(LandportKey(rx(i), rg.r2Y, kw, rg.r2hl, .letter, r2[5 + i], r2Alt[5 + i], 2, 5 + i, true)) }
        k.append(LandportKey(rx(4), rg.r2Y, kw, rg.r2hl, .bksp, "", nil, -1, nil, true))
        for i in 0..<4 { k.append(LandportKey(lx(i), rg.r3Y, kw, rg.r3hl, .letter, r3[i], r3LeftAlt[i], 3, i, false)) }
        k.append(LandportKey(lx(4), rg.r3Y, kw, rg.r3hl, .space, "", nil, -1, 3, false))
        k.append(LandportKey(rx(0), rg.r3Y, kw, rg.r3hl, .space, "", nil, -1, 6, true))
        for i in 0..<3 { k.append(LandportKey(rx(1 + i), rg.r3Y, kw, rg.r3hl, .letter, r3[4 + i], r3RightAlt[i], 3, 6 + i, true)) }
        k.append(LandportKey(rx(4), rg.r3Y, kw, rg.r3hl, .enter, "", nil, -1, nil, true))
        return k
    }

    static func computeConsole(_ input: LandportInput, _ rg: RowGeom) -> LandportGeometry {
        let split = kclamp(input.landSplit, 0.7, 1.3)
        let cw = Double(kround(1560 * split))
        let hw = (Double(LW) - cw) / 2
        let cgx = hw, rx0 = hw + cw
        let lp = 14.0, kgap = 10.0
        let kw5 = ((hw - 2 * lp - 4 * kgap) / 5).rounded(.down)
        let lx: (Int) -> Double = { lp + Double($0) * (kw5 + kgap) }
        let rx: (Int) -> Double = { rx0 + lp + Double($0) * (kw5 + kgap) }
        let lipRects = [LRect(x: 0, y: LIPY, w: hw, h: LIPL), LRect(x: rx0, y: LIPY, w: hw, h: LIPL)]
        let bezelRects = [LRect(x: 0, y: rg.bezelY, w: hw, h: BEZELL), LRect(x: rx0, y: rg.bezelY, w: hw, h: BEZELL)]
        var fretRects: [LRect] = []
        for fy in [rg.fr1Y, rg.fr2Y, rg.fr3Y] {
            fretRects.append(LRect(x: 0, y: fy, w: hw, h: FRL)); fretRects.append(LRect(x: rx0, y: fy, w: hw, h: FRL))
        }
        let dividerH = rg.bezelY + BEZELL - LIPY
        let dividerRects = [LRect(x: hw, y: LIPY, w: 2, h: dividerH), LRect(x: rx0 - 2, y: LIPY, w: 2, h: dividerH)]
        let cTop = LIPY + LIPL, cBot = rg.bezelY, cH = cBot - cTop
        let centerPanelRect = LRect(x: cgx, y: cTop, w: cw, h: cH)
        fretRects.append(LRect(x: cgx, y: cTop, w: cw, h: FRL))
        fretRects.append(LRect(x: cgx, y: cBot - FRL, w: cw, h: FRL))
        fretRects.append(LRect(x: cgx, y: cTop, w: FRL, h: cBot - cTop))
        fretRects.append(LRect(x: rx0 - FRL, y: cTop, w: FRL, h: cBot - cTop))
        let clear = consoleClear(cH)
        let conTop = cTop + FRL + clear, conBot = cBot - FRL - clear, conH = conBot - conTop
        let padIn = 26.0, colG = 26.0
        let cursorOff = input.portCursor == "off"
        let isBall = input.portCursor == "orb"
        let padSlack = isBall ? 28.0 : 8.0
        let tpw = cursorOff ? 0 : min(Double(kround(cw * conTpMaxFrac)), conH + padSlack)
        let rcw = Double(kround(cw * conRcFrac))
        let midX = cursorOff ? cgx + padIn : cgx + padIn + tpw + colG
        let midW = cursorOff ? cw - 2 * padIn - rcw - colG : cw - 2 * padIn - tpw - rcw - 2 * colG
        let rcx = cgx + cw - padIn - rcw
        var trackpad: LandportTrackpad?
        if !cursorOff {
            let s = tpw - padSlack
            let rest = LRect(x: cgx + padIn + (tpw - s) / 2, y: conTop + (conH - s) / 2, w: s, h: s)
            let engaged = isBall ? LRect(x: cgx + (cw - conH) / 2, y: conTop, w: conH, h: conH) : LRect(x: cgx + padIn, y: conTop, w: cw - 2 * padIn, h: conH)
            trackpad = LandportTrackpad(isBall: isBall, rest: rest, engaged: engaged)
        }
        let stripFullRect = LRect(x: midX, y: conTop, w: midW, h: conH)
        let quickH = quickRowHeight(conH)
        let quickRowRect: LRect? = input.quickRow ? LRect(x: midX, y: conBot - quickH, w: midW, h: quickH) : nil
        let stripRect = quickRowRect != nil ? LRect(x: midX, y: conTop, w: midW, h: conH - quickH - GAP) : stripFullRect
        let avail = conH - GAP
        let modH = avail >= 2 * touchMinH ? kclamp(Double(kround(conH * modRowFrac)), touchMinH, avail - touchMinH) : Double(kround(avail / 2))
        let chipW = ((rcw - 2 * GAP) / 3).rounded(.down)
        let shiftRect = LRect(x: rcx, y: conTop, w: chipW, h: modH)
        let ctrlRect = LRect(x: rcx + chipW + GAP, y: conTop, w: chipW, h: modH)
        let altRect = LRect(x: rcx + 2 * (chipW + GAP), y: conTop, w: rcw - 2 * (chipW + GAP), h: modH)
        let rowTop = conTop + modH + GAP, rowH = conBot - rowTop
        let tgW = Double(kround(rcw * conTogFrac))
        let modeTogRect = LRect(x: rcx, y: rowTop, w: tgW, h: rowH)
        let clickbox = LRect(x: rcx + tgW + GAP, y: rowTop, w: rcw - tgW - GAP, h: rowH)
        let half = clickbox.width / 2
        return LandportGeometry(
            kbw: LW, kbh: rg.lkh, landLayout: "console", keys: buildKeys(input.rows, lx, rx, kw5, rg),
            lipRects: lipRects, bezelRects: bezelRects, fretRects: fretRects, dividerRects: dividerRects,
            centerPanelRect: centerPanelRect, stripRect: stripRect, quickRowRect: quickRowRect, stripFullRect: stripFullRect,
            trackpad: trackpad, modeTogRect: modeTogRect, shiftRect: shiftRect, ctrlRect: ctrlRect, altRect: altRect,
            clickboxRect: clickbox, clickLeftRect: LRect(x: clickbox.left, y: clickbox.top, w: half, h: clickbox.height),
            clickRightRect: LRect(x: clickbox.left + half, y: clickbox.top, w: clickbox.width - half, h: clickbox.height))
    }

    static func computeLinear(_ input: LandportInput, _ rg: RowGeom) -> LandportGeometry {
        let pad = 26.0, gap = 20.0, kgap = 10.0, tbw = 450.0, frw = 338.0
        let sugw = input.quickRow ? linQuickSugW : 390.0
        let kwl = ((Double(LW) - 2 * pad - 4 * gap - tbw - sugw - frw - 8 * kgap) / 10).rounded(.down)
        let leftW = 5 * kwl + 4 * kgap
        let xTB = pad, xL = xTB + tbw + gap, xSUG = xL + leftW + gap, xR = xSUG + sugw + gap, xFR = xR + leftW + gap
        let lxk: (Int) -> Double = { xL + Double($0) * (kwl + kgap) }
        let rxk: (Int) -> Double = { xR + Double($0) * (kwl + kgap) }
        let lipRects = [LRect(x: 0, y: LIPY, w: Double(LW), h: LIPL)]
        let bezelRects = [LRect(x: 0, y: rg.bezelY, w: Double(LW), h: BEZELL)]
        var fretRects: [LRect] = []
        for fy in [rg.fr1Y, rg.fr2Y, rg.fr3Y] {
            fretRects.append(LRect(x: xL, y: fy, w: leftW, h: FRL)); fretRects.append(LRect(x: xR, y: fy, w: leftW, h: FRL))
        }
        let colY = rg.r1Y, colH = rg.bezelY - linBottomClear - rg.r1Y
        let cursorOff = input.portCursor == "off"
        let modH = cursorOff ? colH : min(linModH, Double(kround(colH * linModMaxFrac)))
        let tbAreaH = cursorOff ? 0 : colH - modH - GAP
        var trackpad: LandportTrackpad?
        if !cursorOff {
            let isBall = input.portCursor == "orb"
            let s = isBall ? min(tbw - 28, tbAreaH - 12) : min(tbw - 8, tbAreaH - 8)
            let rest = LRect(x: xTB + (tbw - s) / 2, y: colY + (tbAreaH - s) / 2, w: s, h: s)
            let engaged = isBall ? LRect(x: max(6, xTB + tbw / 2 - tbAreaH / 2), y: colY, w: tbAreaH, h: tbAreaH) : LRect(x: xTB, y: colY, w: tbw, h: tbAreaH)
            trackpad = LandportTrackpad(isBall: isBall, rest: rest, engaged: engaged)
        }
        let modTop = cursorOff ? colY : colY + tbAreaH + GAP
        let chipW = ((tbw - 2 * GAP) / 3).rounded(.down)
        let shiftRect = LRect(x: xTB, y: modTop, w: chipW, h: modH)
        let ctrlRect = LRect(x: xTB + chipW + GAP, y: modTop, w: chipW, h: modH)
        let altRect = LRect(x: xTB + 2 * (chipW + GAP), y: modTop, w: tbw - 2 * (chipW + GAP), h: modH)
        let stripFullRect = LRect(x: xSUG, y: colY, w: sugw, h: colH)
        let quickH = quickRowHeight(colH)
        let quickRowRect: LRect? = input.quickRow ? LRect(x: xSUG, y: colY + colH - quickH, w: sugw, h: quickH) : nil
        let stripRect = quickRowRect != nil ? LRect(x: xSUG, y: colY, w: sugw, h: colH - quickH - GAP) : stripFullRect
        let togH2 = Double(kround(colH * 0.34))
        let modeTogRect = LRect(x: xFR, y: colY, w: frw, h: togH2)
        let clkTop = colY + togH2 + GAP
        let clickbox = LRect(x: xFR, y: clkTop, w: frw, h: colY + colH - clkTop)
        let half = clickbox.width / 2
        return LandportGeometry(
            kbw: LW, kbh: rg.lkh, landLayout: "linear", keys: buildKeys(input.rows, lxk, rxk, kwl, rg),
            lipRects: lipRects, bezelRects: bezelRects, fretRects: fretRects, dividerRects: [],
            centerPanelRect: nil, stripRect: stripRect, quickRowRect: quickRowRect, stripFullRect: stripFullRect,
            trackpad: trackpad, modeTogRect: modeTogRect, shiftRect: shiftRect, ctrlRect: ctrlRect, altRect: altRect,
            clickboxRect: clickbox, clickLeftRect: LRect(x: clickbox.left, y: clickbox.top, w: half, h: clickbox.height),
            clickRightRect: LRect(x: clickbox.left + half, y: clickbox.top, w: clickbox.width - half, h: clickbox.height))
    }
}

/// The katli diamond clusters in landscape. Port of `LandportKatli`.
public enum LandportKatli {
    static let keptRows = [0, 2, 4]
    public static func diamondKeys(_ g: LandportGeometry) -> [LandportKey] {
        cluster(g.keys.filter { !$0.right }, colOffset: 0, right: false) + cluster(g.keys.filter { $0.right }, colOffset: 5, right: true)
    }
    static func cluster(_ ks: [LandportKey], colOffset: Int, right: Bool) -> [LandportKey] {
        guard !ks.isEmpty else { return [] }
        let x0 = ks.map { $0.x }.min()!, x1 = ks.map { $0.x + $0.w }.max()!
        let y0 = ks.map { $0.y }.min()!, y1 = ks.map { $0.y + $0.h }.max()!
        let pitch = min((x1 - x0) / 5, (y1 - y0) / 3)
        let half = pitch / 2
        var out: [LandportKey] = []
        for r in keptRows {
            let cy = y0 + half + Double(r) * half
            for i in 0..<5 {
                let col = colOffset + i
                let cell = PortraitKeyPlan.diamondCell(r, col)
                let alt = PortraitKeyPlan.diamondCell(r + 1, col)
                let kind: LandportKey.Kind = (r == 2 && cell == "DEL") ? .bksp : (r == 4 && cell == "↵") ? .enter : (r == 4 && cell == "SPACE") ? .space : .letter
                let cx = x0 + Double(i) * pitch + half
                out.append(LandportKey(cx - half, cy - half, pitch, pitch, kind, cell, alt, r, col, right))
            }
        }
        return out
    }
}
