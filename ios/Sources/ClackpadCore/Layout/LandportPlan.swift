import Foundation

/// Lays a keymap layer onto the landscape halves. Port of LandportKeymapPlan.kt.
public enum LandportKeymapPlan {
    public static let maxRows = 4
    public static let maxCols = 12
    static let defaultGap = 10.0

    public static func plan(_ g: LandportGeometry, _ km: KeymapModel.Keymap, _ layerIndex: Int) -> [LandportKey]? {
        guard layerIndex >= 0, layerIndex < km.layers.count, let rows = km.layers[layerIndex].rows else { return nil }
        if rows.isEmpty || rows.count > maxRows { return nil }
        let colCount = rows.map { $0.count }.max() ?? 0
        if colCount < 1 || colCount > maxCols { return nil }
        let live = g.keys
        let lefts = live.filter { !$0.right }, rights = live.filter { $0.right }
        if lefts.isEmpty || rights.isEmpty { return nil }
        let lx0 = lefts.map { $0.x }.min()!, lx1 = lefts.map { $0.x + $0.w }.max()!
        let rx0 = rights.map { $0.x }.min()!, rx1 = rights.map { $0.x + $0.w }.max()!
        let top = live.map { $0.y }.min()!, bottom = live.map { $0.y + $0.h }.max()!
        let firstRow = lefts.filter { $0.kind == .letter && $0.row == 1 }.sorted { $0.x < $1.x }
        let gap = firstRow.count >= 2 ? firstRow[1].x - (firstRow[0].x + firstRow[0].w) : defaultGap
        let n = (colCount + 1) / 2
        let leftW = (lx1 - lx0 - Double(n - 1) * gap) / Double(n)
        let rightW = (rx1 - rx0 - Double(n - 1) * gap) / Double(n)
        var bandY = [Double](repeating: 0, count: rows.count), bandH = bandY
        let liveRows = (1...3).map { r in lefts.first { $0.kind == .letter && $0.row == r } }
        if rows.count == 3 && liveRows.allSatisfy({ $0 != nil }) {
            for i in 0..<3 { bandY[i] = liveRows[i]!.y; bandH[i] = liveRows[i]!.h }
        } else {
            let h = (bottom - top) / Double(rows.count)
            for i in rows.indices { bandY[i] = top + Double(i) * h; bandH[i] = h }
        }
        var out: [LandportKey] = []
        var placed = Set<LandportKey.Kind>()
        for ri in rows.indices {
            var col = 0
            while col < rows[ri].count {
                let a = KeymapModel.resolve(km, layerIndex, ri, col)
                if a == .blank { col += 1; continue }
                var span = 1
                if a == .token("space") {
                    let stop = col < n ? min(n, rows[ri].count) : rows[ri].count
                    while col + span < stop && KeymapModel.resolve(km, layerIndex, ri, col + span) == a { span += 1 }
                }
                let right = col >= n
                let inCluster = right ? col - n : col
                let colW = right ? rightW : leftW
                let x = (right ? rx0 : lx0) + Double(inCluster) * (colW + gap)
                let w = Double(span) * colW + Double(span - 1) * gap
                let styleCol = right ? 5 + min(inCluster, 4) : min(inCluster, 4)
                func key(_ kind: LandportKey.Kind, _ label: String = "", _ action: String = "") -> LandportKey {
                    LandportKey(x, bandY[ri], w, bandH[ri], kind, label, nil, -1, styleCol, right, action: action)
                }
                switch a {
                case .letter(let c): out.append(key(.letter, String(c)))
                case .literal(let t): out.append(key(.punc, t))
                case .none, .unknown: out.append(key(.action))
                case .token(let name):
                    switch name {
                    case "space": out.append(key(.space)); placed.insert(.space)
                    case "bksp": out.append(key(.bksp)); placed.insert(.bksp)
                    case "enter": out.append(key(.enter)); placed.insert(.enter)
                    case "shift", "ctrl", "alt": out.append(key(.action, name, name))
                    case "tools": out.append(key(.action, "⌘", "tools"))
                    case "sym": out.append(key(.action))
                    default: if let p = KeymapModel.puncTokens[name] { out.append(key(.punc, p)) }
                    }
                case .switchLayer(let op, let id):
                    let t = km.layers.first { $0.id == id }
                    out.append(key(.action, (t?.name.isEmpty == false) ? t!.name : id, "\(op):\(id)"))
                case .blank, .trans: break
                }
                col += span
            }
        }
        if layerIndex == 0 {
            for kind in [LandportKey.Kind.bksp, .space, .enter] where !placed.contains(kind) {
                out.append(contentsOf: live.filter { $0.kind == kind })
            }
        }
        return out
    }
}

/// Landscape layer state wrapper. Port of LandportLayers.kt.
public final class LandportLayers {
    public let keymap: KeymapModel.Keymap
    public let state = LayerState()
    private var carried: [Int: LandportKey] = [:]
    private var announced = -1
    public init(_ keymap: KeymapModel.Keymap) { self.keymap = keymap }
    public func activeLayer() -> Int { state.active(keymap.layers.count) }
    public func plan(_ g: LandportGeometry) -> [LandportKey]? {
        let i = activeLayer()
        let p = LandportKeymapPlan.plan(g, keymap, i)
        if p != nil || i == 0 { return p }
        state.reset()
        return LandportKeymapPlan.plan(g, keymap, 0)
    }
    @discardableResult public func reset() -> Bool { announced = -1; carried.removeAll(); return state.reset() }
    func indexOfAction(_ action: String) -> (String, Int)? {
        guard let colon = action.firstIndex(of: ":"), colon != action.startIndex else { return nil }
        let idx = KeymapModel.indexOf(keymap, String(action[action.index(after: colon)...]))
        return idx < 0 ? nil : (String(action[..<colon]), idx)
    }
    public func beginHold(_ action: String, _ pointerId: Int) -> Int {
        guard action.hasPrefix("mo:"), let (_, idx) = indexOfAction(action) else { return -1 }
        return state.beginHold(pointerId) ? idx : -1
    }
    @discardableResult public func fire(_ action: String) -> Bool {
        guard let (op, idx) = indexOfAction(action) else { return false }
        return state.fire(op, idx)
    }
    public func isLit(_ k: LandportKey) -> Bool {
        guard k.kind == .action, let (op, idx) = indexOfAction(k.action) else { return false }
        return state.isLit(op, idx)
    }
    @discardableResult public func afterKey(_ k: LandportKey) -> Bool { state.afterKey(wasLayerKey: k.kind == .action) }
    public func announcementIfChanged() -> String? {
        let i = activeLayer()
        if i == announced { return nil }
        announced = i
        let l = keymap.layers[i]
        return l.name.isEmpty ? l.id : l.name
    }
    public func carryable(_ k: LandportKey, consumed: Bool, repeated: Bool) -> Bool {
        !(k.kind == .action && k.action == "shift") && !consumed && !(k.kind == .bksp && repeated)
    }
    public func carry(_ pointerId: Int, _ k: LandportKey) { carried[pointerId] = k }
    public func clearCarried() { carried.removeAll() }
    public func hasCarried() -> Bool { !carried.isEmpty }
    public func take(_ pointerId: Int) -> LandportKey? { carried.removeValue(forKey: pointerId) }
}

/// The landscape quick-access button strip. Port of LandportQuickRow.kt.
public enum LandportQuickRow {
    public static let ownControls: Set<String> = ["shift", "ctrl", "alt", "pad"]
    public static let notOnThisBoard: Set<String> = ["sym", "punct", "hand", "blank", "fn"]
    public static var excluded: Set<String> { ownControls.union(notOnThisBoard) }
    public static let longPressTokens: Set<String> = ["tools"]
    public static func forConsole(_ rowItems: [String]) -> [String] {
        var seen = Set<String>()
        return rowItems.filter { !excluded.contains($0) && seen.insert($0).inserted }
    }
    public static func label(_ token: String) -> String { FunctionRowModel.names[token] ?? token.prefix(1).uppercased() + token.dropFirst() }
    public static let minTileW = 158.0, maxTileW = 212.0, padX = 8.0, iconFrac = 0.5, sepW = 2.0, sepHFrac = 0.30
    public static let edgeClearW = 32.0, chevronInset = 24.0, inkHalfFrac = 0.31, dragSlop = 28.0

    public struct Layout {
        static let eps = 0.01
        public let tokenCount: Int, rowW: Double, rowH: Double
        public let tileW, contentW, startX, maxScroll: Double
        let inkHalf: Double
        public init(tokenCount: Int, rowW: Double, rowH: Double) {
            self.tokenCount = tokenCount; self.rowW = rowW; self.rowH = rowH
            let innerW = max(rowW - 2 * padX, 0)
            let n = max(tokenCount, 1)
            if Double(n) * minTileW <= innerW {
                tileW = min(maxTileW, innerW / Double(n)); contentW = tileW * Double(tokenCount)
                startX = padX + (innerW - contentW) / 2; maxScroll = 0
            } else {
                tileW = minTileW; contentW = tileW * Double(tokenCount); startX = padX; maxScroll = contentW - innerW
            }
            inkHalf = min(tileW, rowH) * inkHalfFrac
        }
        public var scrolls: Bool { maxScroll > 0 }
        public func clamp(_ s: Double) -> Double { kclamp(s, 0, maxScroll) }
        public func tileRect(_ i: Int, scroll: Double = 0) -> LRect { LRect(x: startX + Double(i) * tileW - scroll, y: 0, w: tileW, h: rowH) }
        public func shown(_ i: Int, scroll: Double = 0) -> Bool {
            guard i >= 0, i < tokenCount else { return false }
            let cx = startX + Double(i) * tileW + tileW / 2 - scroll
            let lo = moreLeft(scroll) ? edgeClearW : 0
            let hi = rowW - (moreRight(scroll) ? edgeClearW : 0)
            return cx - inkHalf >= lo - Self.eps && cx + inkHalf <= hi + Self.eps
        }
        public func tileAt(_ x: Double, scroll: Double = 0) -> Int {
            if tokenCount == 0 || x < padX || x > rowW - padX { return -1 }
            if moreLeft(scroll) && x < edgeClearW { return -1 }
            if moreRight(scroll) && x > rowW - edgeClearW { return -1 }
            let i = Int(((x + scroll - startX) / tileW).rounded(.down))
            return (i >= 0 && i < tokenCount && shown(i, scroll: scroll)) ? i : -1
        }
        public func scrollToReveal(_ i: Int, _ scroll: Double) -> Double {
            let cur = clamp(scroll)
            if !scrolls || i < 0 || i >= tokenCount || shown(i, scroll: cur) { return cur }
            if i == 0 { return 0 }
            if i == tokenCount - 1 { return maxScroll }
            let centre = startX + Double(i) * tileW + tileW / 2
            let alignLeft = clamp(centre - inkHalf - edgeClearW)
            let alignRight = clamp(centre + inkHalf + edgeClearW - rowW)
            return [alignLeft, alignRight].filter { shown(i, scroll: $0) }.min { abs($0 - cur) < abs($1 - cur) } ?? alignLeft
        }
        public func moreLeft(_ s: Double) -> Bool { scrolls && s > 0.5 }
        public func moreRight(_ s: Double) -> Bool { scrolls && s < maxScroll - 0.5 }
    }
}

/// The function (trackpad) row's tokens and zones. Port of NativeFunctionRow.kt's companion object
/// and `computeGeometry`.
public enum FunctionRowModel {
    public static let rowDefault = "shift,sym,emoji,tools,pad,clip,fn,ctrl,alt"
    public static let rowDefaultV1 = "shift,sym,emoji,tools,pad,clip,punct,ctrl,alt"
    public static let quickRecentTokens: Set<String> = ["clip", "emoji", "sym", "punct", "fn"]
    public static let moveExcluded: Set<String> = ["shift", "ctrl", "alt", "pad", "blank"]
    public static let quickPullTokens: Set<String> = ["clip", "emoji", "sym", "punct", "hand", "fn"]
    public static let quickPullWideTokens: Set<String> = ["emoji", "sym", "punct"]
    public static let glyph: [String: String] = [
        "shift": "⇧", "sym": "?123", "emoji": "☺", "tools": "⋯", "hand": "✋", "punct": ".,?", "ctrl": "ctrl", "alt": "alt",
        "collapse": "⌄", "clip": "CLIP", "gif": "GIF", "ai": "✦", "xform": "Tt", "macro": "●", "sticker": "STK", "voice": "MIC",
        "sign": "SIGN", "pwgen": "ID", "define": "DEF", "jot": "✎", "fn": "Fn",
    ]
    public static let names: [String: String] = [
        "shift": "Shift", "sym": "Symbols", "emoji": "Emoji", "tools": "Tools", "hand": "One-handed", "punct": "Punctuation",
        "ctrl": "Ctrl", "alt": "Alt", "pad": "Trackpad", "blank": "Blank", "collapse": "Collapse keyboard", "clip": "Clipboard",
        "gif": "GIFs", "ai": "AI", "xform": "Transform", "macro": "Macros", "sticker": "Stickers", "voice": "Voice", "sign": "Sign",
        "pwgen": "Generator", "define": "Dictionary", "jot": "Jot (save as note)", "fn": "Fn keys",
    ]
    /// SF Symbol stand-ins for Android's `ic_fn_*` vector drawables.
    public static let sfSymbol: [String: String] = [
        "shift": "shift", "emoji": "face.smiling", "tools": "square.grid.2x2", "hand": "hand.raised", "collapse": "keyboard.chevron.compact.down",
        "clip": "doc.on.clipboard", "ai": "sparkles", "sticker": "seal", "voice": "mic", "sign": "signature", "define": "book", "jot": "square.and.pencil",
        "gif": "photo.on.rectangle", "macro": "record.circle", "xform": "textformat", "pwgen": "key",
    ]
    public static let FKW = 110.0, iconSize = 70.0, sepW = 2.0, sepH = 42.0

    public static func parseTokens(_ csv: String?) -> [String] {
        let items = (csv ?? "").split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        return items.isEmpty ? rowDefault.split(separator: ",").map(String.init) : items
    }
    /// (left ≤4, right ≤4, hasPad), or (first 10, [], false) without a pad.
    public static func placeZones(_ items: [String]) -> ([String], [String], Bool) {
        guard let padIdx = items.firstIndex(of: "pad") else { return (Array(items.prefix(10)), [], false) }
        let left = Array(items[0..<padIdx].suffix(4))
        let right = Array(items[min(padIdx + 1, items.count)...].prefix(4))
        return (left, right, true)
    }
    /// `KbConfig.rowItems`: the row_items pref with the legacy strip_order migration.
    public static func rowItems(_ p: Prefs) -> String {
        let ri = p.string("row_items", "")
        if !ri.trimmingCharacters(in: .whitespaces).isEmpty {
            return ri.trimmingCharacters(in: .whitespaces) == rowDefaultV1 ? rowDefault : ri
        }
        let so = p.string("strip_order", "shift,sym,emoji,tools,clip,fn").split(separator: ",")
            .map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        let s = so.count == 6 ? so : ["shift", "sym", "emoji", "tools", "clip", "fn"]
        return (Array(s[0..<4]) + ["pad"] + Array(s[4..<6]) + ["ctrl", "alt"]).joined(separator: ",")
    }

    public struct Tile: Equatable, Sendable {
        public let token: String; public let rect: LRect
        public init(token: String, rect: LRect) { self.token = token; self.rect = rect }
    }
    public struct RowGeometry: Equatable, Sendable {
        public var tiles: [Tile]
        public var seps: [Double]
        public var padRect: LRect?
        public var hasPad: Bool
    }
    /// Tile rects in DESIGN units relative to the row's top (row height = funcH).
    public static func computeGeometry(tokens: [String], colX: [Int], keyW: Int, funcH: Int) -> RowGeometry {
        let rowH = Double(funcH)
        let kw = Double(keyW)
        let pitch = colX.count > 1 ? Double(colX[1] - colX[0]) : kw
        var tiles: [Tile] = [], seps: [Double] = []
        let (left, right, hasPad) = placeZones(tokens)
        func zone(_ list: [String], _ c0: Int, _ cols: Int) {
            let n = min(list.count, cols)
            let startCol = Double(c0) + Double(cols - n) / 2
            for i in 0..<n {
                let t = list[i]
                let x = Double(colX[0]) + (startCol + Double(i)) * pitch
                if t != "blank" { tiles.append(Tile(token: t, rect: LRect(x, 0, x + kw, rowH))) }
                if i > 0 && list[i - 1] != "blank" && t != "blank" { seps.append(x - (pitch - kw) / 2) }
            }
        }
        var padRect: LRect?
        if hasPad {
            zone(left, 0, 4); zone(right, 6, 4)
            let sz = Double(kround(Double(funcH) * 0.94))
            let cx = PortraitLayout.padCenterX(colX, keyW)
            padRect = LRect(cx - sz / 2, rowH / 2 - sz / 2, cx + sz / 2, rowH / 2 + sz / 2)
        } else {
            zone(left, 0, 10)
        }
        return RowGeometry(tiles: tiles, seps: seps, padRect: padRect, hasPad: hasPad)
    }
}
