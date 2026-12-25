#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Key and strip planning. Port of NativeKeyboardView.rebuildKeys / setSuggestions /
/// strip layout, using PortraitKeyPlan, LandportLayout and StripChipMath from ClackpadCore.
extension ClackpadBoardView {
    var shiftOn: Bool { state.shift != .off }
    var showNumpad: Bool {
        guard !landscape else { return false }
        return state.layer == .numpad || (state.layer == .letters && NumpadPolicy.wantsPaymentKeypad(scope: cfg.numpadScope, field: state.field, landscape: false))
    }
    var onSymbols: Bool { state.layer == .symbols || state.layer == .symbols2 }
    var adaptiveMode: String { state.field.wantsNumeric ? "numeric" : "letters" }

    func cgRect(_ r: LRect) -> CGRect { CGRect(x: r.left, y: r.top, width: r.width, height: r.height) }

    func rebuildKeys() {
        keys = []
        numpadCells = []
        tiles = []
        rowGeo = nil
        fretLayoutStale = true
        if landscape { buildLandscapeKeys(); return }
        let g = geo
        let slots: [PortraitKeyPlan.KeySlot]
        if cfg.keyStyle == "katli" {
            slots = PortraitKeyPlan.planDiamond(g)
        } else if let km = cfg.keymap {
            slots = PortraitKeyPlan.planKeymap(g, km, layerIndex: layerState.active(km.layers.count), adaptiveMode: adaptiveMode)
        } else {
            let custom = cfg.layoutGeometry == "custom" ? cfg.customGrid : nil
            slots = PortraitKeyPlan.plan(g, rows: cfg.letterRows, ortho: PortraitLayout.isOrtho(cfg.keyStyle, cfg.layoutGeometry),
                                         customRows: custom, adaptiveMode: adaptiveMode)
        }
        for s in slots { keys.append(makeKey(s)) }
        if state.needsGlobe { addGlobeIfRoom() }
        // Function row.
        let rg = FunctionRowModel.computeGeometry(tokens: cfg.rowItems, colX: g.colX, keyW: g.keyW, funcH: g.funcH)
        rowGeo = rg
        tiles = rg.tiles.map { FunctionRowModel.Tile(token: $0.token, rect: $0.rect.offsetBy(0, Double(g.funcY))) }
        if showNumpad { buildNumpad() }
    }

    func makeKey(_ s: PortraitKeyPlan.KeySlot) -> BKey {
        let rect = CGRect(x: s.x, y: s.y, width: s.w, height: s.h)
        switch s.kind {
        case .letter:
            if cfg.keyStyle == "katli" && s.label.count > 1 {
                return BKey(rect: rect, role: .punc, label: s.label, output: s.label, alt: nil, col: s.col, row: s.row, right: s.right, capKind: .punc, a11y: s.label)
            }
            if onSymbols {
                let rows = KeyLayouts.symRows
                var sym = s.row < rows.count && s.idxInRow < rows[s.row].count ? rows[s.row][s.idxInRow] : s.label
                let twin = KeyLayouts.symVar[sym]
                if state.layer == .symbols2, let t = twin { sym = t }
                let alt = state.layer == .symbols2 ? nil : twin
                return BKey(rect: rect, role: .letter, label: sym, output: sym, alt: alt, col: s.col, row: s.row, right: s.right, capKind: .sym, a11y: a11yName(sym))
            }
            let lower = s.label.lowercased(), upper = s.label.uppercased()
            let out = shiftOn ? upper : lower
            let shown = cfg.capsOnKeys ? upper : out
            let alt = cfg.showAltGlyphs && cfg.keymap == nil ? KeyLayouts.altFor(row: s.row, idx: s.idxInRow) : nil
            return BKey(rect: rect, role: .letter, label: shown, output: out, alt: alt, col: s.col, row: s.row, right: s.right, capKind: .letter, a11y: out)
        case .bksp: return BKey(rect: rect, role: .bksp, label: "⌫", output: "", alt: nil, col: nil, row: s.row, right: true, capKind: .bksp, a11y: "Delete")
        case .enter: return BKey(rect: rect, role: .enter, label: enterGlyph, output: "\n", alt: nil, col: nil, row: s.row, right: true, capKind: .enter, a11y: enterName)
        case .space: return BKey(rect: rect, role: .space, label: "", output: " ", alt: nil, col: nil, row: s.row, right: s.right, capKind: .space, a11y: "Space")
        case .punc: return BKey(rect: rect, role: .punc, label: s.label, output: s.label, alt: KeyLayouts.symVar[s.label], col: s.col, row: s.row, right: s.right, capKind: .punc, a11y: a11yName(s.label))
        case .sym: return BKey(rect: rect, role: .sym, label: s.label, output: s.label, alt: s.alt.isEmpty ? nil : s.alt, col: s.col, row: s.row, right: s.right, capKind: .sym, a11y: a11yName(s.label))
        case .adaptive: return BKey(rect: rect, role: .adaptive, label: s.label, output: s.label, alt: s.alt.isEmpty ? nil : s.alt, col: s.col, row: s.row, right: s.right, capKind: .sym, a11y: a11yName(s.label))
        case .tools: return BKey(rect: rect, role: .tools, label: "⌘", output: "", alt: nil, col: s.col, row: s.row, right: s.right, capKind: .fn, action: "tools", a11y: "Tools")
        case .cursorLeft: return BKey(rect: rect, role: .cursorLeft, label: s.label, output: "", alt: nil, col: s.col, row: s.row, right: s.right, capKind: .fn, a11y: "Cursor left")
        case .wordLeft: return BKey(rect: rect, role: .wordLeft, label: s.label, output: "", alt: nil, col: s.col, row: s.row, right: s.right, capKind: .fn, a11y: "Word left")
        case .shift: return BKey(rect: rect, role: .shift, label: "⇧", output: "", alt: nil, col: s.col, row: s.row, right: s.right, capKind: .shift, a11y: "Shift")
        case .action:
            let label = s.label.isEmpty ? "·" : s.label
            return BKey(rect: rect, role: .action, label: label, output: "", alt: nil, col: s.col, row: s.row, right: s.right, capKind: .fn, action: s.action, a11y: label)
        }
    }

    /// iOS shows the globe only when the system asks (`needsInputModeSwitchKey`). The port puts
    /// it on the punctuation row's first cell when that row exists, otherwise it rides the
    /// function row as a `globe` tile (see buildFunctionRow).
    func addGlobeIfRoom() {
        if let i = keys.firstIndex(where: { $0.role == .punc && $0.row == 3 && $0.col == 0 }) {
            keys[i].role = .globe; keys[i].label = "🌐"; keys[i].output = ""; keys[i].alt = nil; keys[i].a11y = "Next keyboard"; keys[i].capKind = .fn
        }
    }

    func buildNumpad() {
        let g = geo
        let top = Double(g.lipY + 10), bottom = Double(g.bezelY - 10)
        let panel = LRect(Double(g.keyAreaL) + 20, top, Double(g.keyAreaL + g.keyAreaW) - 20, bottom)
        let cells = NumpadGeometry.cells(panel, gap: 18)
        let labels = NumpadGeometry.keysFor(cfg.numpadStyle)
        for (i, c) in cells.enumerated() where i < labels.count {
            let l = labels[i]
            let isBk = l == "Backspace"
            keys.removeAll { $0.rect.intersects(cgRect(c)) && $0.role != .space }
            numpadCells.append(BKey(rect: cgRect(c), role: isBk ? .bksp : .numpad, label: isBk ? "⌫" : l, output: isBk ? "" : l, alt: nil,
                                    col: i % 3, row: i / 3, right: i % 3 == 2, capKind: isBk ? .fn : .number, a11y: isBk ? "Delete" : l))
        }
    }

    func buildLandscapeKeys() {
        guard let g = land else { return }
        var lk = g.keys
        if let km = cfg.keymap, let planned = LandportKeymapPlan.plan(g, km, layerState.active(km.layers.count)) { lk = planned }
        for k in lk {
            let rect = CGRect(x: k.x, y: k.y, width: k.w, height: k.h)
            switch k.kind {
            case .letter:
                let r = max(0, k.row - 1)
                if onSymbols {
                    let rows = KeyLayouts.symRows
                    let idx = k.col ?? 0
                    var sym = r < rows.count && idx < rows[r].count ? rows[r][idx] : k.label
                    if state.layer == .symbols2, let t = KeyLayouts.symVar[sym] { sym = t }
                    keys.append(BKey(rect: rect, role: .letter, label: sym, output: sym, alt: KeyLayouts.symVar[sym], col: k.col, row: r, right: k.right, capKind: .sym, a11y: a11yName(sym)))
                } else {
                    let out = shiftOn ? k.label.uppercased() : k.label.lowercased()
                    keys.append(BKey(rect: rect, role: .letter, label: cfg.capsOnKeys ? k.label.uppercased() : out, output: out,
                                     alt: cfg.showAltGlyphs ? (k.alt ?? KeyLayouts.altFor(row: r, idx: k.col ?? 0)) : nil,
                                     col: k.col, row: r, right: k.right, capKind: .letter, a11y: out))
                }
            case .bksp: keys.append(BKey(rect: rect, role: .bksp, label: "⌫", output: "", alt: nil, col: nil, row: k.row, right: true, capKind: .bksp, a11y: "Delete"))
            case .enter: keys.append(BKey(rect: rect, role: .enter, label: enterGlyph, output: "\n", alt: nil, col: nil, row: k.row, right: true, capKind: .enter, a11y: enterName))
            case .space: keys.append(BKey(rect: rect, role: .space, label: "", output: " ", alt: nil, col: nil, row: k.row, right: k.right, capKind: .space, a11y: "Space"))
            case .punc: keys.append(BKey(rect: rect, role: .punc, label: k.label, output: k.label, alt: k.alt, col: k.col, row: k.row, right: k.right, capKind: .punc, a11y: a11yName(k.label)))
            case .action: keys.append(BKey(rect: rect, role: .action, label: k.label, output: "", alt: nil, col: k.col, row: k.row, right: k.right, capKind: .fn, action: k.action, a11y: k.label))
            }
        }
        // Modifier chips and the mode toggle.
        keys.append(BKey(rect: cgRect(g.shiftRect), role: .shift, label: "⇧", output: "", alt: nil, col: nil, row: 0, right: false, capKind: .fn, a11y: "Shift"))
        keys.append(BKey(rect: cgRect(g.ctrlRect), role: .modifier, label: "ctrl", output: "", alt: nil, col: nil, row: 0, right: false, capKind: .fn, action: "ctrl", a11y: "Control"))
        keys.append(BKey(rect: cgRect(g.altRect), role: .modifier, label: "alt", output: "", alt: nil, col: nil, row: 0, right: false, capKind: .fn, action: "alt", a11y: "Alt"))
        keys.append(BKey(rect: cgRect(g.modeTogRect), role: .action, label: "?123", output: "", alt: nil, col: nil, row: 0, right: false, capKind: .fn, action: "sym", a11y: "Symbols"))
        if state.needsGlobe {
            keys.append(BKey(rect: cgRect(g.clickLeftRect), role: .globe, label: "🌐", output: "", alt: nil, col: nil, row: 0, right: false, capKind: .fn, a11y: "Next keyboard"))
            keys.append(BKey(rect: cgRect(g.clickRightRect), role: .action, label: "⋯", output: "", alt: nil, col: nil, row: 0, right: false, capKind: .fn, action: "tools", a11y: "Tools"))
        } else {
            keys.append(BKey(rect: cgRect(g.clickboxRect), role: .action, label: "⋯", output: "", alt: nil, col: nil, row: 0, right: false, capKind: .fn, action: "tools", a11y: "Tools"))
        }
    }

    var enterGlyph: String {
        switch state.returnKey {
        case .go, .route: return "→"
        case .search, .google, .yahoo: return "⌕"
        case .send: return "➤"
        case .next, .continue: return "⇥"
        case .done, .join: return "✓"
        default: return "⏎"
        }
    }
    var enterName: String {
        switch state.returnKey {
        case .default: return "Return"
        case .emergencyCall: return "Emergency call"
        default: return state.returnKey.rawValue.capitalized
        }
    }

    func a11yName(_ s: String) -> String {
        let names: [String: String] = [",": "comma", ".": "period", "?": "question mark", "!": "exclamation mark", "'": "apostrophe",
                                       "\"": "quote", ":": "colon", ";": "semicolon", "-": "hyphen", "@": "at", "#": "number sign",
                                       "$": "dollar", "&": "ampersand", "+": "plus", "=": "equals", "(": "left parenthesis",
                                       ")": "right parenthesis", "/": "slash", "*": "asterisk", "%": "percent", "~": "tilde",
                                       "^": "caret", "|": "vertical bar", "[": "left bracket", "]": "right bracket",
                                       "{": "left brace", "}": "right brace", "\\": "backslash", "_": "underscore"]
        return names[s] ?? s
    }

    // MARK: strip

    var stripBand: (left: Double, right: Double, top: Double, h: Double) {
        if let g = land {
            return (g.stripRect.left, g.stripRect.right, g.stripRect.top, g.stripRect.height)
        }
        return (Double(geo.keyAreaL), Double(geo.keyAreaL + geo.keyAreaW), 0, Double(geo.suggH))
    }

    func rebuildStrip() {
        stripItems = []
        // The query readout owns the band while a search runs (drawSearchStrip).
        if searching { return }
        let b = stripBand
        guard b.h > 0 else { return }
        func shared(_ n: Int) -> [CGRect] {
            if landscape {
                let chipH = min(76.0, (b.h - 24 - Double(max(n - 1, 0)) * 14) / Double(max(n, 1)))
                return (0..<n).map { i in CGRect(x: b.left + 16, y: b.top + 12 + Double(i) * (chipH + 14), width: b.right - b.left - 32, height: chipH) }
            }
            return StripChipMath.shared(n, b.left, b.right, b.h).map { CGRect(x: $0.left, y: $0.top + b.top, width: $0.width, height: $0.height) }
        }
        if state.flash != nil {
            stripItems = [StripItem(rect: CGRect(x: b.left, y: b.top, width: b.right - b.left, height: b.h), kind: .flash, text: state.flash ?? "", style: .neutral, emphasis: 0)]
            return
        }
        if onSymbols && !landscape {
            let n = KeyLayouts.numStrip.count
            let w = (b.right - b.left) / Double(n)
            stripItems = KeyLayouts.numStrip.enumerated().map { i, d in
                StripItem(rect: CGRect(x: b.left + Double(i) * w, y: b.top, width: w, height: b.h), kind: .number(d), text: d, style: .neutral, emphasis: 0)
            }
            return
        }
        if let pc = state.pendingChoice {
            let r = shared(2)
            stripItems = [StripItem(rect: r[0], kind: .pendingKeep, text: pc.from, style: pc.picked ? .noted : .soft, emphasis: 0),
                          StripItem(rect: r[1], kind: .pendingTake, text: pc.to, style: .primary, emphasis: 1)]
            return
        }
        if let ga = state.glideAlternatives, !ga.cands.isEmpty {
            let words = Array(ga.cands.prefix(landscape ? 3 : 4))
            let r = shared(words.count)
            stripItems = words.enumerated().map { i, w in
                StripItem(rect: r[i], kind: .glideAlt(w), text: ga.cased(w), style: i == 0 ? .primary : .soft, emphasis: i == 0 ? 1 : 0)
            }
            return
        }
        if !state.actionChips.isEmpty {
            let r = shared(min(state.actionChips.count, 4))
            stripItems = state.actionChips.prefix(4).enumerated().map { i, l in
                StripItem(rect: r[i], kind: .action(l), text: l, style: i == 0 ? .primary : .neutral, emphasis: 0)
            }
            return
        }
        let words = state.suggestions
        guard !words.isEmpty else { return }
        // `replaceStrip`: the frets show these words, so the chips give way.
        if fretReplacesStrip { return }
        if landscape {
            let n = min(words.count, max(1, Int((b.h - 24) / 90)))
            let r = shared(n)
            stripItems = (0..<n).map { i in StripItem(rect: r[i], kind: .suggestion(words[i]), text: words[i], style: .neutral, emphasis: i == bestIndex ? 1 : 0) }
            return
        }
        let width = b.right - b.left
        let n = min(words.count, max(1, Int(width / 300)))
        let w = width / Double(n)
        let sel = selectedIndex
        stripItems = (0..<n).map { i in
            StripItem(rect: CGRect(x: b.left + Double(i) * w, y: b.top, width: w, height: b.h), kind: .suggestion(words[i]), text: words[i],
                      style: .neutral, emphasis: i == sel ? 2 : (i == bestIndex ? 1 : 0))
        }
    }

    /// Port of bestSuggIndex: the first candidate right of the typed word, else the head.
    var bestIndex: Int { state.wordPrefix.isEmpty ? 0 : (state.suggestions.count > 1 ? 1 : 0) }
    var selectedIndex: Int {
        let typed = state.wordPrefix + state.wordTail
        guard !typed.isEmpty else { return -1 }
        return state.suggestions.firstIndex { $0.caseInsensitiveCompare(typed) == .orderedSame } ?? -1
    }
}
#endif
