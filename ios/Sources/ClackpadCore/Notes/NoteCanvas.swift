import Foundation

/// Card size preset. Kotlin source: NoteCanvas.kt (`CardStyle`).
public enum CardStyle: String, CaseIterable {
    case postit, page
    public var key: String { rawValue }
    public var w: Float { self == .postit ? 150 : 200 }
    public var h: Float { self == .postit ? 150 : 250 }
    public static func of(_ key: String?) -> CardStyle { CardStyle(rawValue: key ?? "") ?? .postit }
}

/// Board background. Kotlin source: NoteCanvas.kt (`BoardBg`).
public enum BoardBg: String, CaseIterable {
    case dark, paper, grid, dots
    public var key: String { rawValue }
    public static func of(_ key: String?) -> BoardBg { BoardBg(rawValue: key ?? "") ?? .dark }
}

/// Kotlin source: NoteCanvas.kt (`CanvasCard`). Colours are ARGB; 0 means "default".
public struct CanvasCard: Equatable {
    public var id: String
    public var x: Float, y: Float, w: Float, h: Float
    public var style: CardStyle
    public var color: UInt32
    public var z: Int
    public var hidden: Bool
    public init(id: String, x: Float, y: Float, w: Float, h: Float, style: CardStyle, color: UInt32 = 0, z: Int = 0, hidden: Bool = false) {
        self.id = id; self.x = x; self.y = y; self.w = w; self.h = h; self.style = style; self.color = color; self.z = z; self.hidden = hidden
    }
    public var right: Float { x + w }
    public var bottom: Float { y + h }
    public var centerX: Float { x + w / 2 }
    public var centerY: Float { y + h / 2 }
}

/// Kotlin source: NoteCanvas.kt (`CanvasConfig`).
public struct CanvasConfig: Equatable {
    public var bg: BoardBg = .dark
    public var pageColor: UInt32 = CanvasPalette.cream
    public var ink: UInt32 = 0
    public init(bg: BoardBg = .dark, pageColor: UInt32 = CanvasPalette.cream, ink: UInt32 = 0) {
        self.bg = bg; self.pageColor = pageColor; self.ink = ink
    }
}

/// Kotlin source: NoteCanvas.kt (`CanvasCamera`).
public struct CanvasCamera: Equatable {
    public var tx: Float = 0, ty: Float = 0, zoom: Float = 1
    public init(tx: Float = 0, ty: Float = 0, zoom: Float = 1) { self.tx = tx; self.ty = ty; self.zoom = zoom }
}

/// Kotlin source: NoteCanvas.kt (`CanvasState`).
public struct CanvasState: Equatable {
    public var cards: [String: CanvasCard] = [:]
    public var config = CanvasConfig()
    public var camera = CanvasCamera()
    public init(cards: [String: CanvasCard] = [:], config: CanvasConfig = CanvasConfig(), camera: CanvasCamera = CanvasCamera()) {
        self.cards = cards; self.config = config; self.camera = camera
    }
}

/// Kotlin source: NoteCanvas.kt (`CanvasPalette`).
public enum CanvasPalette {
    public static let cream: UInt32 = 0xFFFBF6E9
    public static let white: UInt32 = 0xFFFFFFFF
    public static let postit: [UInt32] = [0xFFFFE680, 0xFFFFB3C7, 0xFFA8D8FF, 0xFFB8F0B0, 0xFFFFC799, 0xFFD6C2FF]
    public static let all: [UInt32] = postit + [cream, white]
    public static let inks: [UInt32] = [0, 0xFF1E1B16, 0xFF1F3A8A, 0xFF7A1F2B, 0xFF1F5B3A, 0xFFF2F2F2]

    public static func hex(_ c: UInt32) -> String { String(format: "#%06X", c & 0xFFFFFF) }
    public static func parseHex(_ s: String) -> UInt32? {
        var t = s.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.hasPrefix("#") { t.removeFirst() }
        if t.count == 3 { t = t.map { "\($0)\($0)" }.joined() }
        guard t.count == 6, t.allSatisfy({ $0.isHexDigit && $0.isASCII }), let v = UInt32(t, radix: 16) else { return nil }
        return 0xFF00_0000 | v
    }
    public static func luminance(_ c: UInt32) -> Float {
        let r = Float((c >> 16) & 255) / 255, g = Float((c >> 8) & 255) / 255, b = Float(c & 255) / 255
        return 0.299 * r + 0.587 * g + 0.114 * b
    }
    public static func autoInk(_ background: UInt32) -> UInt32 { luminance(background) > 0.55 ? 0xFF1E1B16 : 0xFFF2F2F2 }
}

/// Camera and placement maths for the notes board. Kotlin source: NoteCanvas.kt (`CanvasMath`).
public enum CanvasMath {
    public static let minZoom: Float = 0.25
    public static let maxZoom: Float = 3
    private static let fitMaxZoom: Float = 1.25
    public static let cell: Float = 190
    public static let columns = 4
    public static let nudge: Float = 40

    public static func clampZoom(_ z: Float) -> Float { min(max(z, minZoom), maxZoom) }
    public static func k(_ cam: CanvasCamera, _ density: Float) -> Float { cam.zoom * density }
    public static func toWorldX(_ cam: CanvasCamera, _ d: Float, _ sx: Float) -> Float { (sx - cam.tx) / k(cam, d) }
    public static func toWorldY(_ cam: CanvasCamera, _ d: Float, _ sy: Float) -> Float { (sy - cam.ty) / k(cam, d) }
    public static func toScreenX(_ cam: CanvasCamera, _ d: Float, _ wx: Float) -> Float { wx * k(cam, d) + cam.tx }
    public static func toScreenY(_ cam: CanvasCamera, _ d: Float, _ wy: Float) -> Float { wy * k(cam, d) + cam.ty }

    public static func hitTest(_ cards: [CanvasCard], _ wx: Float, _ wy: Float) -> CanvasCard? {
        cards.filter { !$0.hidden && wx >= $0.x && wx <= $0.right && wy >= $0.y && wy <= $0.bottom }
            .max { $0.z != $1.z ? $0.z < $1.z : $0.id < $1.id }
    }
    public static func zoomAbout(_ cam: CanvasCamera, _ d: Float, _ fx: Float, _ fy: Float, _ newZoom: Float) -> CanvasCamera {
        let z = clampZoom(newZoom)
        let wx = toWorldX(cam, d, fx), wy = toWorldY(cam, d, fy)
        let k2 = z * d
        return CanvasCamera(tx: fx - wx * k2, ty: fy - wy * k2, zoom: z)
    }
    public static func fitAll(_ cards: [CanvasCard], _ d: Float, _ viewW: Float, _ viewH: Float, padDp: Float = 24) -> CanvasCamera {
        let shown = cards.filter { !$0.hidden }
        if shown.isEmpty || viewW <= 0 || viewH <= 0 { return CanvasCamera(tx: viewW / 2, ty: viewH / 2, zoom: 1) }
        let l = shown.map(\.x).min()!, t = shown.map(\.y).min()!
        let r = shown.map(\.right).max()!, b = shown.map(\.bottom).max()!
        let pad = padDp * d
        let zx = (viewW - 2 * pad) / ((r - l) * d)
        let zy = (viewH - 2 * pad) / ((b - t) * d)
        let z = min(max(min(min(zx, zy), fitMaxZoom), minZoom), maxZoom)
        let kk = z * d
        return CanvasCamera(tx: viewW / 2 - (l + r) / 2 * kk, ty: viewH / 2 - (t + b) / 2 * kk, zoom: z)
    }
    public static func visibleWorld(_ cam: CanvasCamera, _ d: Float, _ viewW: Float, _ viewH: Float) -> [Float] {
        [toWorldX(cam, d, 0), toWorldY(cam, d, 0), toWorldX(cam, d, viewW), toWorldY(cam, d, viewH)]
    }
    public static func isVisible(_ c: CanvasCard, _ vis: [Float], margin: Float = 24) -> Bool {
        c.right + margin >= vis[0] && c.x - margin <= vis[2] && c.bottom + margin >= vis[1] && c.y - margin <= vis[3]
    }
    private static func overlaps(_ a: CanvasCard, _ x: Float, _ y: Float, _ w: Float, _ h: Float, gap: Float = 8) -> Bool {
        x < a.right + gap && x + w + gap > a.x && y < a.bottom + gap && y + h + gap > a.y
    }
    public static func autoPlace(_ existing: [CanvasCard], _ ids: [String], style: CardStyle = .postit, firstZ: Int = 0) -> [CanvasCard] {
        var occupied = existing.filter { !$0.hidden }
        var out: [CanvasCard] = []
        var cell = 0
        for (n, id) in ids.enumerated() {
            var x: Float = 0, y: Float = 0
            while true {
                x = Float(cell % columns) * CanvasMath.cell
                y = Float(cell / columns) * CanvasMath.cell
                cell += 1
                if !occupied.contains(where: { overlaps($0, x, y, style.w, style.h) }) { break }
            }
            let c = CanvasCard(id: id, x: x, y: y, w: style.w, h: style.h, style: style, color: 0, z: firstZ + n)
            occupied.append(c); out.append(c)
        }
        return out
    }
    public static func cardAt(_ id: String, _ wx: Float, _ wy: Float, _ style: CardStyle, _ z: Int) -> CanvasCard {
        CanvasCard(id: id, x: wx - style.w / 2, y: wy - style.h / 2, w: style.w, h: style.h, style: style, color: 0, z: z)
    }
    public static func moved(_ c: CanvasCard, _ dx: Float, _ dy: Float) -> CanvasCard {
        var m = c; m.x += dx; m.y += dy; return m
    }
    public static func frontZ(_ cards: [CanvasCard]) -> Int { (cards.map(\.z).max() ?? 0) + 1 }
    /// Small deterministic tilt in degrees from the Java `String.hashCode` of the id.
    public static func tilt(_ id: String) -> Float {
        let h = Int(DataText.javaHash(id))
        return Float(((h % 5) + 5) % 5 - 2) * 0.9
    }
}

/// Kotlin source: NoteCanvas.kt (`CanvasLink`).
public struct CanvasLink: Hashable {
    public enum Kind: Hashable { case link, tag }
    public let a: String, b: String, kind: Kind
}

/// Kotlin source: NoteCanvas.kt (`CanvasLinks`).
public enum CanvasLinks {
    public static func compute(_ notes: [Note]) -> [CanvasLink] {
        let graph = NoteGraph.build(notes)
        var out: [CanvasLink] = []
        var seen = Set<CanvasLink>()
        var tagOrder: [Int] = []
        var tagMembers: [Int: [String]] = [:]
        for e in graph.edges {
            guard let na = graph.node(e.a), let nb = graph.node(e.b) else { continue }
            switch e.rel {
            case .link, .from:
                if let ia = na.noteId, let ib = nb.noteId {
                    let (p, q) = ia < ib ? (ia, ib) : (ib, ia)
                    let l = CanvasLink(a: p, b: q, kind: .link)
                    if seen.insert(l).inserted { out.append(l) }
                }
            case .tag:
                if nb.kind == .tag, let id = na.noteId {
                    if tagMembers[e.b] == nil { tagOrder.append(e.b) }
                    tagMembers[e.b, default: []].append(id)
                }
            }
        }
        let linked = Set(out.map { [$0.a, $0.b] })
        for key in tagOrder {
            let sorted = tagMembers[key]!.sorted()
            if sorted.count < 2 { continue }
            for i in 0..<(sorted.count - 1) {
                let p = sorted[i], q = sorted[i + 1]
                if !linked.contains([p, q]) {
                    let l = CanvasLink(a: p, b: q, kind: .tag)
                    if seen.insert(l).inserted { out.append(l) }
                }
            }
        }
        return out
    }
}

/// `.canvas.json` sidecar format (version 1). Kotlin source: NoteCanvas.kt (`CanvasJson`).
public enum CanvasJson {
    public static let version = 1

    public static func write(_ s: CanvasState) -> String {
        var root = DJObject()
        root.put("version", version)
        root.put("bg", s.config.bg.key)
        root.put("pageColor", CanvasPalette.hex(s.config.pageColor))
        root.put("ink", s.config.ink == 0 ? "" : CanvasPalette.hex(s.config.ink))
        root.put("tx", Double(s.camera.tx)); root.put("ty", Double(s.camera.ty)); root.put("zoom", Double(s.camera.zoom))
        var arr: [DJValue] = []
        for c in s.cards.values.sorted(by: { $0.id < $1.id }) {
            var o = DJObject()
            o.put("id", c.id); o.put("x", Double(c.x)); o.put("y", Double(c.y))
            o.put("w", Double(c.w)); o.put("h", Double(c.h)); o.put("style", c.style.key)
            o.put("color", c.color == 0 ? "" : CanvasPalette.hex(c.color))
            o.put("z", c.z)
            if c.hidden { o.put("hidden", true) }
            arr.append(.object(o))
        }
        root.put("cards", arr)
        return DJWriter.write(root, indent: 1)
    }

    public static func parse(_ text: String) -> CanvasState? {
        guard let root = try? DJParser.object(text) else { return nil }
        var cards: [String: CanvasCard] = [:]
        for v in root.optArray("cards") ?? [] {
            guard let o = v.objectValue else { continue }
            let id = o.optString("id", "")
            if id.isEmpty { continue }
            let style = CardStyle.of(o.optString("style", ""))
            let x = o.optDouble("x", .nan), y = o.optDouble("y", .nan)
            if x.isNaN || y.isNaN || abs(x) > 1e7 || abs(y) > 1e7 { continue }
            let w = min(max(Float(o.optDouble("w", Double(style.w))), 40), 2000)
            let h = min(max(Float(o.optDouble("h", Double(style.h))), 40), 2000)
            cards[id] = CanvasCard(id: id, x: Float(x), y: Float(y), w: w.isNaN ? 40 : w, h: h.isNaN ? 40 : h, style: style,
                                   color: CanvasPalette.parseHex(o.optString("color", "")) ?? 0,
                                   z: o.optInt("z", 0), hidden: o.optBoolean("hidden", false))
        }
        let cfg = CanvasConfig(bg: BoardBg.of(root.optString("bg", "")),
                               pageColor: CanvasPalette.parseHex(root.optString("pageColor", "")) ?? CanvasPalette.cream,
                               ink: CanvasPalette.parseHex(root.optString("ink", "")) ?? 0)
        func fin(_ d: Double, _ def: Float) -> Float { let f = Float(d); return f.isFinite ? f : def }
        let cam = CanvasCamera(tx: fin(root.optDouble("tx", 0), 0), ty: fin(root.optDouble("ty", 0), 0),
                               zoom: CanvasMath.clampZoom(fin(root.optDouble("zoom", 1), 1)))
        return CanvasState(cards: cards, config: cfg, camera: cam)
    }
}

/// Places notes that have no card yet. Kotlin source: NoteCanvas.kt (`CanvasReconcile`).
public enum CanvasReconcile {
    public static let maxOrphans = 500

    public static func apply(_ state: CanvasState, _ notes: [Note], pendingAt: (Float, Float)? = nil) -> (CanvasState, Bool) {
        let ids = Set(notes.map(\.id))
        let orphans = state.cards.keys.filter { !ids.contains($0) }.count
        let kept = orphans > maxOrphans ? state.cards.filter { ids.contains($0.key) } : state.cards
        var changed = kept.count != state.cards.count
        let unplaced = notes.filter { kept[$0.id] == nil }.sorted { $0.created != $1.created ? $0.created < $1.created : $0.id < $1.id }
        var s = state
        if unplaced.isEmpty { s.cards = kept; return (s, changed) }
        changed = true
        var out = kept
        var z = CanvasMath.frontZ(Array(kept.values))
        var rest = unplaced
        if let p = pendingAt, let n = unplaced.last {
            out[n.id] = CanvasMath.cardAt(n.id, p.0, p.1, .postit, z); z += 1
            rest = Array(unplaced.dropLast())
        }
        let live = out.values.filter { ids.contains($0.id) }.sorted { $0.id < $1.id }
        for c in CanvasMath.autoPlace(live, rest.map(\.id), style: .postit, firstZ: z) { out[c.id] = c }
        s.cards = out
        return (s, changed)
    }
}
