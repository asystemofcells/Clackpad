import Foundation

/// Turns a `PortraitGeometry` and a letter layout into the flat list of key slots.
/// Port of PortraitKeyPlan.kt (plus `KbConfig.customGridCells` / custom-grid tokens).
public enum PortraitKeyPlan {
    static let row3ColsStaggered = [0, 1, 2, 3, 6, 7, 8]
    static let row3ColsOrtho = [0, 1, 2, 3, 4, 5, 6]

    public static let puncChars = [",", ".", "?", "!", "'", ":", ";", "-", "@", "#"]
    public static let symChars = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"]
    public static let symAlt = ["!", "@", "#", "$", "%", "^", "&", "*", "(", ")"]
    public static let adaptiveNum: [(String, String)] = [
        ("1", "!"), ("2", "@"), ("3", "#"), ("4", "$"), ("5", "%"), ("6", "^"), ("7", "&"), ("8", "*"), ("9", "("), ("0", ")"),
    ]
    public static let adaptiveCode: [(String, String)] = [
        ("(", ")"), (")", "("), ("{", "}"), ("}", "{"), ("[", "]"), ("]", "["), ("<", ">"), (">", "<"), (";", ":"), ("/", "\\"),
    ]
    public static let adaptiveDefault: [(String, String)] = [
        (",", ";"), (".", ":"), ("?", "¿"), ("!", "¡"), ("'", "\""), ("\"", "'"), ("-", "_"), ("/", "\\"), ("@", "#"), ("&", "*"),
    ]
    public static func adaptiveChars(_ mode: String) -> [(String, String)] {
        switch mode {
        case "numeric": return adaptiveNum
        case "code": return adaptiveCode
        default: return adaptiveDefault
        }
    }

    public enum Kind: String, Sendable { case letter, bksp, enter, space, punc, sym, adaptive, tools, cursorLeft, wordLeft, shift, action }

    public struct KeySlot: Equatable, Sendable {
        public var kind: Kind
        public var row: Int
        public var col: Int
        public var idxInRow: Int
        public var right: Bool
        public var x: Double, y: Double, w: Double, h: Double
        public var label: String
        public var alt: String = ""
        public var gridCell = false
        public var action = ""
        public var rect: LRect { LRect(x: x, y: y, w: w, h: h) }
        public init(_ kind: Kind, _ row: Int, _ col: Int, _ idxInRow: Int, _ right: Bool,
                    _ x: Double, _ y: Double, _ w: Double, _ h: Double, _ label: String,
                    alt: String = "", gridCell: Bool = false, action: String = "") {
            self.kind = kind; self.row = row; self.col = col; self.idxInRow = idxInRow; self.right = right
            self.x = x; self.y = y; self.w = w; self.h = h; self.label = label
            self.alt = alt; self.gridCell = gridCell; self.action = action
        }
    }

    // MARK: custom grid (KbConfig.kt)

    public static let customGridTokens: Set<String> = ["space", "bksp", "enter", "shift"]
    public static var customGridPuncTokens: [String: String] { KeymapModel.puncTokens }
    public static func isCustomGridToken(_ cell: String) -> Bool { customGridTokens.contains(cell) || customGridPuncTokens[cell] != nil }

    /// `KbConfig.customGridCells`.
    public static func customGridCells(_ rowStr: String) -> [String] {
        if rowStr.contains("|") { return rowStr.split(separator: "|", omittingEmptySubsequences: false).map(String.init) }
        return rowStr.map { $0 == " " ? "" : String($0) }
    }

    /// `KbConfig.validateCustomGrid`.
    public static func validateCustomGrid(_ rows: [String]) -> (Bool, String) {
        if rows.isEmpty { return (false, "no rows") }
        var seen = Set<Character>()
        func isAZ(_ c: Character) -> Bool { c.isASCII && c >= "A" && c <= "Z" }
        for row in rows {
            if row.contains("|") {
                for cell in row.split(separator: "|", omittingEmptySubsequences: false).map(String.init) {
                    if cell.isEmpty { continue }
                    if cell.count == 1, let c = cell.first, isAZ(c) {
                        if !seen.insert(c).inserted { return (false, "letter \(c) appears more than once") }
                    } else if !isCustomGridToken(cell) {
                        return (false, "invalid cell \"\(cell)\"")
                    }
                }
            } else {
                for ch in row {
                    if ch == " " { continue }
                    if !isAZ(ch) { return (false, "invalid character \"\(ch)\"") }
                    if !seen.insert(ch).inserted { return (false, "letter \(ch) appears more than once") }
                }
            }
        }
        let missing = "ABCDEFGHIJKLMNOPQRSTUVWXYZ".filter { !seen.contains($0) }
        if !missing.isEmpty {
            return (false, "\(missing.count) letter\(missing.count == 1 ? "" : "s") unplaced: \(missing.map { String($0) }.joined(separator: ","))")
        }
        return (true, "26/26 letters placed")
    }

    /// `KbConfig.defaultCustomGrid`.
    public static func defaultCustomGrid(layoutName: String = KeyLayouts.defaultLayout, ortho: Bool = false) -> [String] {
        let l = KeyLayouts.forName(layoutName)
        let r1 = l.r1.map { String($0) }
        let r2 = l.r2.map { String($0) } + ["bksp"]
        let r3 = l.r3.map { String($0) }
        let row3 = ortho ? r3 + ["space", "space", "enter"] : Array(r3.prefix(4)) + ["space", "space"] + Array(r3.dropFirst(4)) + ["enter"]
        return [r1.joined(separator: "|"), r2.joined(separator: "|"), row3.joined(separator: "|")]
    }

    // MARK: plans

    private static func extraRows(_ g: PortraitGeometry, _ adaptiveMode: String, into out: inout [KeySlot]) {
        if g.adpRowH > 0 {
            for (i, pa) in adaptiveChars(adaptiveMode).enumerated() {
                out.append(KeySlot(.adaptive, 0, i, i, i >= 5, Double(g.colX[i]), Double(g.adpY), Double(g.keyW), Double(g.adpRowH), pa.0, alt: pa.1))
            }
        }
        if g.symRowH > 0 {
            for (i, ch) in symChars.enumerated() {
                out.append(KeySlot(.sym, 0, i, i, i >= 5, Double(g.colX[i]), Double(g.symY), Double(g.keyW), Double(g.symRowH), ch, alt: symAlt[i]))
            }
        }
    }

    private static func puncRow(_ g: PortraitGeometry, into out: inout [KeySlot]) {
        if g.puncRowH > 0 {
            for (i, ch) in puncChars.enumerated() {
                out.append(KeySlot(.punc, 3, i, i, i >= 5, Double(g.colX[i]), Double(g.puncY), Double(g.keyW), Double(g.puncRowH), ch))
            }
        }
    }

    private static func fixedKeys(_ g: PortraitGeometry, placed: Set<Kind>, into out: inout [KeySlot]) {
        if !placed.contains(.bksp) {
            out.append(KeySlot(.bksp, 1, 9, 9, true, Double(g.colX[9]), Double(g.r2Y), Double(g.keyW), Double(g.r2H), ""))
        }
        if !placed.contains(.space) {
            out.append(KeySlot(.space, 2, -1, -1, false, Double(g.spX), Double(g.spY), Double(g.spW), Double(g.spH), ""))
        }
        if !placed.contains(.enter) {
            out.append(KeySlot(.enter, 2, 9, 9, true, Double(g.colX[9]), Double(g.r3Y), Double(g.keyW), Double(g.r3H), ""))
        }
    }

    public static func plan(_ g: PortraitGeometry, rows: [[String]], ortho: Bool = false,
                            customRows: [String]? = nil, adaptiveMode: String = "letters") -> [KeySlot] {
        var out: [KeySlot] = []
        out.reserveCapacity(40)
        extraRows(g, adaptiveMode, into: &out)
        var placed = Set<Kind>()
        if let customRows, !customRows.isEmpty {
            let parsed = customRows.map(customGridCells)
            let colCount = parsed.map { $0.count }.max() ?? 0
            if colCount > 0 {
                let rowCount = parsed.count
                let areaX0 = Double(g.colX[0]), areaX1 = Double(g.colX[9] + g.keyW)
                let areaY0 = Double(g.r1Y), areaY1 = Double(g.r3Y + g.r3H)
                let colW = (areaX1 - areaX0) / Double(colCount)
                let rowH = (areaY1 - areaY0) / Double(rowCount)
                for (ri, cells) in parsed.enumerated() {
                    var col = 0
                    while col < cells.count {
                        let cell = cells[col]
                        if cell.isEmpty { col += 1; continue }
                        var span = 1
                        if cell == "space" { while col + span < cells.count && cells[col + span] == "space" { span += 1 } }
                        let right = (Double(col) + Double(span - 1) / 2.0) >= Double(colCount) / 2.0
                        let x = areaX0 + Double(col) * colW, y = areaY0 + Double(ri) * rowH, w = colW * Double(span)
                        if cell.count == 1, let c = cell.first, c.isASCII, c >= "A", c <= "Z" {
                            out.append(KeySlot(.letter, ri, col, col, right, x, y, w, rowH, cell))
                        } else if cell == "space" {
                            out.append(KeySlot(.space, ri, col, col, right, x, y, w, rowH, "")); placed.insert(.space)
                        } else if cell == "bksp" {
                            out.append(KeySlot(.bksp, ri, col, col, right, x, y, w, rowH, "")); placed.insert(.bksp)
                        } else if cell == "enter" {
                            out.append(KeySlot(.enter, ri, col, col, right, x, y, w, rowH, "")); placed.insert(.enter)
                        } else if cell == "shift" {
                            out.append(KeySlot(.shift, ri, col, col, right, x, y, w, rowH, ""))
                        } else if let p = customGridPuncTokens[cell] {
                            out.append(KeySlot(.punc, ri, col, col, right, x, y, w, rowH, p, gridCell: true))
                        }
                        col += span
                    }
                }
            }
        } else {
            let r1 = rows.count > 0 ? rows[0] : []
            for i in 0..<min(10, r1.count) {
                out.append(KeySlot(.letter, 0, i, i, i >= 5, Double(g.colX[i]), Double(g.r1Y), Double(g.keyW), Double(g.r1H), r1[i]))
            }
            let r2 = rows.count > 1 ? rows[1] : []
            for i in 0..<min(9, r2.count) {
                out.append(KeySlot(.letter, 1, i, i, i >= 5, Double(g.colX[i]), Double(g.r2Y), Double(g.keyW), Double(g.r2H), r2[i]))
            }
            let r3 = rows.count > 2 ? rows[2] : []
            let cols = ortho ? row3ColsOrtho : row3ColsStaggered
            for idx in 0..<min(cols.count, r3.count) {
                let col = cols[idx]
                out.append(KeySlot(.letter, 2, col, idx, col >= 5, Double(g.colX[col]), Double(g.r3Y), Double(g.keyW), Double(g.r3H), r3[idx]))
            }
        }
        fixedKeys(g, placed: placed, into: &out)
        puncRow(g, into: &out)
        return out
    }

    public static func planKeymap(_ g: PortraitGeometry, _ km: KeymapModel.Keymap, layerIndex: Int, adaptiveMode: String = "letters") -> [KeySlot] {
        var out: [KeySlot] = []
        extraRows(g, adaptiveMode, into: &out)
        var placed = Set<Kind>()
        if layerIndex >= 0, layerIndex < km.layers.count, let rows = km.layers[layerIndex].rows, !rows.isEmpty {
            let colCount = rows.map { $0.count }.max() ?? 1
            let rowCount = rows.count
            let areaX0 = Double(g.colX[0]), areaX1 = Double(g.colX[9] + g.keyW)
            let areaY0 = Double(g.r1Y), areaY1 = Double(g.r3Y + g.r3H)
            let colW = (areaX1 - areaX0) / Double(colCount)
            let rowH = (areaY1 - areaY0) / Double(rowCount)
            for ri in 0..<rowCount {
                var col = 0
                while col < rows[ri].count {
                    let a = KeymapModel.resolve(km, layerIndex, ri, col)
                    if a == .blank { col += 1; continue }
                    var span = 1
                    if a == .token("space") {
                        while col + span < rows[ri].count && KeymapModel.resolve(km, layerIndex, ri, col + span) == a { span += 1 }
                    }
                    let right = (Double(col) + Double(span - 1) / 2.0) >= Double(colCount) / 2.0
                    let x = areaX0 + Double(col) * colW, y = areaY0 + Double(ri) * rowH, w = colW * Double(span)
                    func slot(_ kind: Kind, _ label: String = "", gridCell: Bool = false, action: String = "") -> KeySlot {
                        KeySlot(kind, ri, col, col, right, x, y, w, rowH, label, gridCell: gridCell, action: action)
                    }
                    switch a {
                    case .letter(let c): out.append(slot(.letter, String(c)))
                    case .literal(let t): out.append(slot(.punc, t, gridCell: true))
                    case .none, .unknown: out.append(slot(.action))
                    case .token(let name):
                        switch name {
                        case "space": out.append(slot(.space)); placed.insert(.space)
                        case "bksp": out.append(slot(.bksp)); placed.insert(.bksp)
                        case "enter": out.append(slot(.enter)); placed.insert(.enter)
                        case "shift": out.append(slot(.shift))
                        case "tools": out.append(slot(.tools, "\u{2318}"))
                        case "sym": out.append(slot(.action, "?123", action: "sym"))
                        case "ctrl": out.append(slot(.action, "Ctrl", action: "ctrl"))
                        case "alt": out.append(slot(.action, "Alt", action: "alt"))
                        default: if let p = KeymapModel.puncTokens[name] { out.append(slot(.punc, p, gridCell: true)) }
                        }
                    case .switchLayer(let op, let id):
                        let target = km.layers.first { $0.id == id }
                        let name = (target?.name.isEmpty == false ? target!.name : id)
                        out.append(slot(.action, name, action: "\(op):\(id)"))
                    case .blank, .trans: break
                    }
                    col += span
                }
            }
        }
        if layerIndex == 0 { fixedKeys(g, placed: placed, into: &out) }
        puncRow(g, into: &out)
        return out
    }

    static let diamondRows: [[String]] = [
        ["Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"],
        ["•", "−", "$", "+", "−", "#", "/", "2", "3", "0"],
        ["A", "S", "D", "F", "G", "H", "J", "K", "L", "DEL"],
        [":", ";", "'", "*", "/", "=", "4", "5", "6", "←"],
        ["Z", "X", "C", "V", "SPACE", "⌘", "B", "N", "M", "↵"],
        ["(", ")", ",", "?", "·", "0", "7", "8", "9", "◀"],
    ]
    public static func diamondCell(_ row: Int, _ col: Int) -> String { diamondRows[row][col] }

    /// The katli diamond lattice.
    public static func planDiamond(_ g: PortraitGeometry) -> [KeySlot] {
        let pitch = Double(g.keyAreaW) / 10.0
        let half = pitch / 2.0
        let x0 = Double(g.keyAreaL), y0 = Double(g.r1Y)
        var out: [KeySlot] = []
        for (ri, row) in diamondRows.enumerated() {
            let altRow = ri % 2 == 1
            let cy = y0 + half + Double(ri) * half
            for (i, key) in row.enumerated() {
                let cx = x0 + Double(i) * pitch + (altRow ? half : 0)
                let kind: Kind
                switch (altRow, key) {
                case (false, "DEL"): kind = .bksp
                case (false, "↵"): kind = .enter
                case (false, "SPACE"): kind = .space
                case (false, "⌘"): kind = .tools
                case (true, "←"): kind = .cursorLeft
                case (true, "◀"): kind = .wordLeft
                case (false, _): kind = .letter
                default: kind = .punc
                }
                out.append(KeySlot(kind, ri, i, i, i >= 5, cx - half, cy - half, pitch, pitch, key))
            }
        }
        return out
    }
}
