import Foundation

/// The trackpad editing-mode overlay: layout and the events it sends. Port of NativeEditOverlay.kt
/// (`layoutContent`, `fireArrow`, the button rows and the Recent-clips strip). Everything is in
/// points (Android's dp), with horizontal metrics converted from the 1637-wide design canvas by
/// `scale = width / KBW`; the touch-target height floor is `minTarget` (40 pt) as on Android.
public enum EditOverlayMath {
    public static let minTarget = 40.0
    public static let repeatHoldMs = 380
    public static let repeatIntervalMs = 90
    public static let scrollSlop = 8.0
    public static let maxClips = 8

    public enum Unit: String, Equatable, Sendable { case char, word, line, doc }

    /// What a body button does.
    public enum Action: Equatable, Sendable {
        case home, end, pageUp, pageDown
        case selectWord, selectLine, selectParagraph, selectAll
        /// Negative: the word before the caret, otherwise after.
        case deleteWord(Int)
        case deleteLine
        /// "c" "x" "v" "z" "y", or "note".
        case clipboard(String)
    }

    public struct Button: Equatable, Sendable {
        public var rect: LRect
        public var label: String
        public var aria: String
        public var action: Action
        public var danger = false
    }

    public struct Layout: Equatable, Sendable {
        public var scale = 1.0
        public var padH = 0.0
        public var done = LRect.zero
        public var modeChips: [(rect: LRect, id: String)] = []
        public var unitChips: [(rect: LRect, id: Unit)] = []
        public var arrows: [String: LRect] = [:]
        public var jump: [Button] = []
        public var select: [Button] = []
        public var delete: [Button] = []
        public var clipboard: [Button] = []
        public var selectLabelY = 0.0, deleteLabelY = 0.0, clipboardLabelY = 0.0, clipsLabelY = 0.0
        public var sublabelLineH = 0.0
        public var clipStrip = LRect.zero
        public var clipItems: [LRect] = []
        public var clipPadH = 0.0
        public var clipContentWidth = 0.0, clipMaxScroll = 0.0
        public var bodyStartY = 0.0, contentHeight = 0.0
        public var sheetHeight = 0.0, sheetTop = 0.0, maxScroll = 0.0
        /// The unit in force after the layout (a Select-mode `doc` folds to `line`).
        public var unit = Unit.char

        public var allButtons: [Button] { jump + select + delete + clipboard }

        public static func == (a: Layout, b: Layout) -> Bool {
            a.scale == b.scale && a.done == b.done && a.contentHeight == b.contentHeight && a.sheetTop == b.sheetTop
                && a.clipItems == b.clipItems && a.unit == b.unit
        }
    }

    /// `layoutContent`. `clips` are the recent clip strings (at most `maxClips` are used);
    /// `textWidth` measures a clip at the 12 pt body size.
    public static func layout(width w: Double, boardHeight boardH: Double, selectMode: Bool, unit u0: Unit,
                              clips: [String], textWidth: (String) -> Double) -> Layout {
        var L = Layout()
        let s = w > 0 ? w / Double(PortraitLayout.KBW) : 1
        L.scale = s
        func u(_ v: Double) -> Double { v * s }
        let padH = u(26)
        L.padH = padH
        let padV = 16.0
        var y = 18.0
        let doneW = u(84), doneH = minTarget
        L.done = LRect(w - padH - doneW, y, w - padH, y + doneH)
        y += doneH + 14
        L.bodyStartY = y

        let segH = minTarget
        let segGap = u(8)
        let segW = (w - padH * 2 - segGap) / 2
        L.modeChips = [(LRect(padH, y, padH + segW, y + segH), "move"),
                       (LRect(padH + segW + segGap, y, padH + segW * 2 + segGap, y + segH), "select")]
        y += segH + 14

        let units: [Unit] = selectMode ? [.char, .word, .line] : [.char, .word, .line, .doc]
        let n = Double(units.count)
        let chipGap = u(8)
        let chipW = (w - padH * 2 - chipGap * (n - 1)) / n
        L.unitChips = units.enumerated().map { i, id in
            let l = padH + Double(i) * (chipW + chipGap)
            return (LRect(l, y, l + chipW, y + segH), id)
        }
        var unit = u0
        if selectMode && unit == .doc { unit = .line }
        L.unit = unit
        y += segH + 18

        let arrow = max(minTarget, 58.0)
        let arrowGap = 8.0
        let clusterW = arrow * 3 + arrowGap * 2
        let left = (w - clusterW) / 2
        let row1 = y, row2 = y + arrow + arrowGap
        L.arrows["up"] = LRect(left + arrow + arrowGap, row1, left + arrow * 2 + arrowGap, row1 + arrow)
        L.arrows["left"] = LRect(left, row2, left + arrow, row2 + arrow)
        L.arrows["down"] = LRect(left + arrow + arrowGap, row2, left + arrow * 2 + arrowGap, row2 + arrow)
        L.arrows["right"] = LRect(left + arrow * 2 + arrowGap * 2, row2, left + arrow * 3 + arrowGap * 2, row2 + arrow)
        y = row2 + arrow + 18

        let rowGap = u(12)
        let sectionGap = 18.0, toRowGap = 8.0
        L.sublabelLineH = 22
        func row(_ labels: [String], _ rowY: Double, _ actions: [Action], danger: Bool = false, aria: [String]? = nil) -> [Button] {
            let n = Double(labels.count)
            let cellW = (w - padH * 2 - rowGap * (n - 1)) / n
            return labels.indices.map { i in
                let l = padH + Double(i) * (cellW + rowGap)
                return Button(rect: LRect(l, rowY, l + cellW, rowY + minTarget), label: labels[i], aria: aria?[i] ?? labels[i],
                              action: actions[i], danger: danger)
            }
        }
        L.jump = row(["Home", "End", "Pg Up", "Pg Dn"], y, [.home, .end, .pageUp, .pageDown])
        y += minTarget + 18

        L.selectLabelY = y
        y += L.sublabelLineH + toRowGap
        L.select = row(["Word", "Line", "Paragraph", "All"], y, [.selectWord, .selectLine, .selectParagraph, .selectAll],
                       aria: ["select word", "select line", "select paragraph", "select all"])
        y += minTarget + sectionGap

        L.deleteLabelY = y
        y += L.sublabelLineH + toRowGap
        L.delete = row(["Word ←", "Word →", "Line"], y, [.deleteWord(-1), .deleteWord(1), .deleteLine], danger: true,
                       aria: ["delete word before cursor", "delete word after cursor", "delete line"])
        y += minTarget + sectionGap

        L.clipboardLabelY = y
        y += L.sublabelLineH + toRowGap
        L.clipboard = row(["Copy", "Cut", "Paste", "Undo", "Redo", "Note"], y,
                          [.clipboard("c"), .clipboard("x"), .clipboard("v"), .clipboard("z"), .clipboard("y"), .clipboard("note")],
                          aria: ["Copy", "Cut", "Paste", "Undo", "Redo", "Save selection or field as a note"])
        y += minTarget + sectionGap

        L.clipsLabelY = y
        y += L.sublabelLineH + toRowGap
        let stripH = minTarget
        L.clipStrip = LRect(padH, y, w - padH, y + stripH)
        let itemGap = u(10)
        L.clipPadH = u(20)
        let maxItemW = u(260), minItemW = u(60)
        var cx = padH
        L.clipItems = []
        for c in clips.prefix(maxClips) {
            let itemW = kclamp(textWidth(c) + L.clipPadH * 2, minItemW, maxItemW)
            L.clipItems.append(LRect(cx, y, cx + itemW, y + stripH))
            cx += itemW + itemGap
        }
        L.clipContentWidth = L.clipItems.isEmpty ? 0 : cx - itemGap - padH
        L.clipMaxScroll = max(L.clipContentWidth - (w - padH * 2), 0)
        y += minTarget + padV

        L.contentHeight = y
        L.sheetHeight = min(L.contentHeight, boardH)
        L.sheetTop = max(boardH - L.sheetHeight, 0)
        L.maxScroll = max(L.contentHeight - L.sheetHeight, 0)
        return L
    }

    /// `contentY`: the header never scrolls; the body does.
    public static func contentY(_ sheetLocalY: Double, bodyStartY: Double, scrollY: Double) -> Double {
        sheetLocalY < bodyStartY ? sheetLocalY : sheetLocalY + scrollY
    }

    // MARK: events

    /// `fireArrow` as board events. Move mode: characters and lines go through `.cursorMove`; word and
    /// document jumps use the `edit:` tokens (the contract has no word/document move). Select mode
    /// sends `.selectDrag` so the controller can extend a selection when the host allows it.
    public static func arrowEvents(_ dir: String, selecting: Bool, unit: Unit) -> [BoardEvent] {
        let vertical = dir == "up" || dir == "down"
        let sign = (dir == "left" || dir == "up") ? -1 : 1
        let eff: Unit = vertical ? .line : (unit == .line ? .char : unit)
        if selecting {
            return [.selectDrag(granularity: eff == .doc ? "line" : eff.rawValue, direction: sign)]
        }
        switch eff {
        case .char: return [vertical ? .cursorMove(dx: 0, dy: sign) : .cursorMove(dx: sign, dy: 0)]
        case .line: return [.cursorMove(dx: 0, dy: sign)]
        case .word: return [.token("edit:word:\(sign)")]
        case .doc: return [.token("edit:doc:\(sign < 0 ? "start" : "end")")]
        }
    }

    /// A body button as board events (the overlay closes itself for Note). Select mode extends the
    /// selection for Home/End/Pg Up/Pg Dn; the contract has no such key, so those use `edit:` tokens.
    public static func events(_ a: Action, selecting: Bool) -> [BoardEvent] {
        switch a {
        case .home: return selecting ? [.token("edit:select:home")] : [.fnKey("home")]
        case .end: return selecting ? [.token("edit:select:end")] : [.fnKey("end")]
        case .pageUp: return selecting ? [.token("edit:select:pgup")] : [.fnKey("pgup")]
        case .pageDown: return selecting ? [.token("edit:select:pgdn")] : [.fnKey("pgdn")]
        case .selectWord: return [.selectWordTap]
        case .selectLine: return [.token("edit:select:line")]
        case .selectParagraph: return [.token("edit:select:paragraph")]
        case .selectAll: return [.ctrlCombo("a")]
        case .deleteWord(let d): return [.token("edit:delete:word:\(d < 0 ? -1 : 1)")]
        case .deleteLine: return [.token("edit:delete:line")]
        case .clipboard(let c):
            if c == "note" { return [.token("edit:note")] }
            return [.ctrlCombo(c)]
        }
    }

    /// Tapping a recent clip pastes it (the quick-pull `clip` path).
    public static func pasteEvent(_ text: String) -> BoardEvent { .quickPullPicked(token: "clip", value: text) }
}
