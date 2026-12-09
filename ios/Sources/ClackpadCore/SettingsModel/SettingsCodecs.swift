import Foundation

// Pure codecs for the string-encoded prefs that Settings edits with bespoke editors.
// Each one stores exactly what the Android app stores, so backups move both ways.

/// Minimal JSON string escaping for hand-written, insertion-ordered JSON objects
/// (JSONSerialization does not keep key order; Android's org.json does).
enum SettingsJSON {
    static func quote(_ s: String) -> String {
        var out = "\""
        for u in s.unicodeScalars {
            switch u {
            case "\"": out += "\\\""
            case "\\": out += "\\\\"
            case "\n": out += "\\n"
            case "\r": out += "\\r"
            case "\t": out += "\\t"
            default:
                if u.value < 0x20 { out += String(format: "\\u%04x", u.value) } else { out.unicodeScalars.append(u) }
            }
        }
        return out + "\""
    }

    static func object(_ pairs: [(String, String)]) -> String {
        "{" + pairs.map { quote($0.0) + ":" + quote($0.1) }.joined(separator: ",") + "}"
    }

    static func parseObject(_ raw: String) -> [String: Any]? {
        guard let d = raw.data(using: .utf8), !raw.isEmpty else { return nil }
        return (try? JSONSerialization.jsonObject(with: d)) as? [String: Any]
    }
}

/// Comma-separated word lists: `user_words` (Personal Dictionary) and `no_correct`
/// (Never Correct). Port of SettingsActivity's personal-dictionary watcher and
/// UserCorrections.neverWords / addNever / removeNever.
public enum WordListCodec {
    /// What both lists accept (`[a-z']{1,32}` after trim + lower-case).
    public static func clean(_ raw: String) -> String? {
        let w = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().replacingOccurrences(of: "’", with: "'")
        guard !w.isEmpty, w.count <= 32, w.allSatisfy({ ($0 >= "a" && $0 <= "z") || $0 == "'" }) else { return nil }
        return w
    }
    public static func decode(_ csv: String) -> [String] {
        var seen = Set<String>(); var out: [String] = []
        for part in csv.split(separator: ",") {
            let w = part.trimmingCharacters(in: .whitespaces)
            if !w.isEmpty, seen.insert(w).inserted { out.append(w) }
        }
        return out
    }
    public static func encode(_ words: [String]) -> String {
        var seen = Set<String>()
        return words.filter { seen.insert($0).inserted }.joined(separator: ",")
    }
    /// Personal Dictionary editor: one word per line in, CSV of the valid ones out.
    public static func fromLines(_ text: String) -> String {
        encode(text.split(whereSeparator: { $0 == "\n" || $0 == "," }).compactMap { clean(String($0)) })
    }
    public static func adding(_ word: String, to csv: String) -> String? {
        guard let w = clean(word) else { return nil }
        let have = decode(csv)
        if have.contains(w) { return nil }
        return encode(have + [w])
    }
    public static func removing(_ word: String, from csv: String) -> String {
        let w = word.trimmingCharacters(in: .whitespaces).lowercased()
        return encode(decode(csv).filter { $0 != w })
    }
}

/// "My corrections" (`user_corrections`): typo -> fix JSON object. Port of UserCorrections.kt.
public enum CorrectionRulesCodec {
    public static let key = "user_corrections"
    public static let maxEntries = 500
    public static let maxLen = 32

    public enum Problem: Equatable, Sendable { case badTypo, badFix, same, full }

    public static func clean(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let w = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().replacingOccurrences(of: "’", with: "'")
        guard !w.isEmpty, w.count <= maxLen else { return nil }
        var letters = 0
        for c in w {
            if c.isLetter { letters += 1 } else if c != "'" && c != "-" { return nil }
        }
        return letters > 0 ? w : nil
    }

    /// Valid rules from a stored value, sorted by typo (JSON objects carry no order on iOS).
    public static func parse(_ raw: String?) -> [(typo: String, fix: String)] {
        guard let raw, let obj = SettingsJSON.parseObject(raw) else { return [] }
        var out: [(String, String)] = []
        for k in obj.keys.sorted() {
            guard out.count < maxEntries, let v = obj[k] as? String,
                  let t = clean(k), let f = clean(v), t != f, !out.contains(where: { $0.0 == t }) else { continue }
            out.append((t, f))
        }
        return out.map { (typo: $0.0, fix: $0.1) }
    }

    public static func encode(_ rules: [(typo: String, fix: String)]) -> String {
        SettingsJSON.object(rules.map { ($0.typo, $0.fix) })
    }

    /// Adds or replaces the rule for `typo`; the new list or why it was refused.
    public static func with(_ rules: [(typo: String, fix: String)], typo: String, fix: String)
        -> Result<[(typo: String, fix: String)], ProblemError> {
        guard let t = clean(typo) else { return .failure(ProblemError(.badTypo)) }
        guard let f = clean(fix) else { return .failure(ProblemError(.badFix)) }
        if t == f { return .failure(ProblemError(.same)) }
        if !rules.contains(where: { $0.typo == t }) && rules.count >= maxEntries { return .failure(ProblemError(.full)) }
        var out = rules.filter { $0.typo != t }
        out.append((typo: t, fix: f))
        out.sort { $0.typo < $1.typo }
        return .success(out)
    }

    public static func without(_ rules: [(typo: String, fix: String)], typo: String) -> [(typo: String, fix: String)] {
        let t = typo.trimmingCharacters(in: .whitespaces).lowercased()
        return rules.filter { $0.typo != t }
    }

    public struct ProblemError: Error, Equatable {
        public let problem: Problem
        init(_ p: Problem) { problem = p }
        public var message: String {
            switch problem {
            case .badTypo: return "The typo must be one word: letters, apostrophes or hyphens."
            case .badFix: return "The fix must be one word: letters, apostrophes or hyphens."
            case .same: return "The typo and the fix are the same word."
            case .full: return "You have \(CorrectionRulesCodec.maxEntries) corrections, the most Clackpad keeps."
            }
        }
    }
}

/// Ctrl combo maps (`ctrl_combos`, `ctrl_shift_combos`): JSON letter -> action.
/// Port of SettingsActivity.ctrlComboEditor / ctrlShiftComboEditor and KbConfig.ctrlCombosJson.
public enum CtrlComboCodec {
    public static let ctrlCommands: [(action: String, label: String, defLetter: String)] = [
        ("copy", "Copy", "c"), ("paste", "Paste", "v"), ("cut", "Cut", "x"),
        ("selectall", "Select all", "a"), ("undo", "Undo", "z"), ("redo", "Redo", "y"),
    ]
    public static let ctrlShiftCommands: [(action: String, label: String)] = [
        ("copy", "Copy"), ("paste", "Paste"), ("cut", "Cut"), ("selectall", "Select all"), ("undo", "Undo"),
        ("redo", "Redo"), ("hidekb", "Hide keyboard"), ("emoji", "Open emoji"), ("tools", "Open tools"),
        ("onehand", "One-handed mode"),
    ]

    /// action -> letter, from a stored letter -> action object. The plain tier falls back
    /// to the built-in letters when nothing (valid) is stored, like the Android editor.
    public static func letters(_ raw: String, shiftTier: Bool) -> [String: String] {
        var out: [String: String] = [:]
        if let o = SettingsJSON.parseObject(raw) {
            for (k, v) in o {
                guard let a = v as? String else { continue }
                let l = k.lowercased()
                if l.count == 1, let c = l.first, c >= "a", c <= "z" { out[a] = l }
            }
        }
        if out.isEmpty && !shiftTier { for c in ctrlCommands { out[c.action] = c.defLetter } }
        return out
    }

    /// Assign `letter` (or "" to clear) to `action`; a letter runs only one command, so it is
    /// taken off any other action first. Returns the stored JSON.
    public static func assign(_ letter: String, to action: String, in current: [String: String], order: [String]) -> (map: [String: String], json: String) {
        var m = current
        let l = letter.trimmingCharacters(in: .whitespaces).lowercased()
        if l.count == 1, let c = l.first, c >= "a", c <= "z" {
            for (a, v) in m where v == l && a != action { m[a] = nil }
            m[action] = l
        } else {
            m[action] = nil
        }
        let pairs = order.compactMap { a in m[a].map { ($0, a) } }
        return (m, SettingsJSON.object(pairs))
    }
}

/// The Trackpad Row (`row_items`, CSV of tokens). Port of SettingsActivity.rowEditor's rules
/// and KbConfig.rowItems.
public enum RowItemsCodec {
    public static let defaultRow = "shift,sym,emoji,tools,pad,clip,fn,ctrl,alt"
    static let defaultV1 = "shift,sym,emoji,tools,pad,clip,punct,ctrl,alt"
    /// SettingsActivity.ROW_ALL, in palette order.
    public static let allTokens = ["shift", "sym", "emoji", "tools", "clip", "hand", "punct", "ctrl", "alt", "collapse",
                                   "gif", "ai", "xform", "macro", "sticker", "voice", "sign", "pwgen", "define", "jot", "fn",
                                   "pad", "blank"]
    public static func label(_ t: String) -> String {
        switch t {
        case "shift": return "Shift"; case "sym": return "Symbols"; case "emoji": return "Emoji"; case "tools": return "Tools"
        case "clip": return "Clipboard"; case "hand": return "One-handed"; case "punct": return "Punctuation"
        case "ctrl": return "Ctrl"; case "alt": return "Alt"; case "collapse": return "Hide keyboard"; case "gif": return "GIFs"
        case "ai": return "AI"; case "xform": return "Transform"; case "macro": return "Macros"; case "sticker": return "Stickers"
        case "voice": return "Voice"; case "sign": return "Sign"; case "pwgen": return "Generator"; case "define": return "Dictionary"
        case "jot": return "Jot"; case "fn": return "Fn keys"; case "pad": return "Trackpad"; case "blank": return "Blank"
        default: return t
        }
    }
    public static func symbol(_ t: String) -> String {
        switch t {
        case "shift": return "shift"; case "sym": return "number"; case "emoji": return "face.smiling"; case "tools": return "square.grid.2x2"
        case "clip": return "doc.on.clipboard"; case "hand": return "hand.raised"; case "punct": return "textformat.abc.dottedunderline"
        case "ctrl": return "control"; case "alt": return "option"; case "collapse": return "keyboard.chevron.compact.down"
        case "gif": return "photo.on.rectangle"; case "ai": return "sparkles"; case "xform": return "textformat"
        case "macro": return "record.circle"; case "sticker": return "seal"; case "voice": return "mic"; case "sign": return "signature"
        case "pwgen": return "key"; case "define": return "book"; case "jot": return "square.and.pencil"; case "fn": return "fn"
        case "pad": return "rectangle.and.hand.point.up.left"; case "blank": return "square.dashed"
        default: return "questionmark"
        }
    }

    /// The row in effect (KbConfig.rowItems): stored row, an untouched v1 default upgraded,
    /// or the legacy 6-icon `strip_order` expanded.
    public static func current(rowItems: String, stripOrder: String?) -> [String] {
        let ri = rowItems.trimmingCharacters(in: .whitespaces)
        let csv: String
        if !ri.isEmpty { csv = ri == defaultV1 ? defaultRow : ri } else {
            let so = (stripOrder ?? "shift,sym,emoji,tools,clip,fn").split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
            let s = so.count == 6 ? so : ["shift", "sym", "emoji", "tools", "clip", "fn"]
            csv = (Array(s[0..<4]) + ["pad"] + Array(s[4..<6]) + ["ctrl", "alt"]).joined(separator: ",")
        }
        return csv.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }

    /// At most 4 tiles each side of the trackpad, or 10 across without it.
    public static func placementOK(_ list: [String]) -> Bool {
        guard let pad = list.firstIndex(of: "pad") else { return list.count <= 10 }
        return pad <= 4 && (list.count - pad - 1) <= 4
    }

    /// Tap-to-add: at the end, or the first legal slot walking back. nil if it cannot fit.
    public static func adding(_ token: String, to list: [String]) -> [String]? {
        if token != "blank" && list.contains(token) { return nil }
        for idx in stride(from: list.count, through: 0, by: -1) {
            var cand = list; cand.insert(token, at: idx)
            if placementOK(cand) { return cand }
        }
        return nil
    }

    /// Remove one tile; taking the trackpad out backfills spares so the row reads "wider".
    public static func removing(at idx: Int, from list: [String]) -> [String] {
        guard list.indices.contains(idx) else { return list }
        var items = list
        let removed = items.remove(at: idx)
        if removed == "pad" {
            for t in allTokens where t != "pad" && t != "blank" && !items.contains(t) {
                if items.count >= 10 { break }
                items.append(t)
            }
        }
        return items
    }

    /// Reorder; nil when the move would break the 4-per-side rule.
    public static func moving(from: Int, to: Int, in list: [String]) -> [String]? {
        guard list.indices.contains(from) else { return nil }
        var items = list
        let t = items.remove(at: from)
        items.insert(t, at: max(0, min(to, items.count)))
        return placementOK(items) ? items : nil
    }

    public static func encode(_ list: [String]) -> String { list.joined(separator: ",") }
}

/// Tools-panel fixed tabs (`nav_fixed_tabs`). Port of SettingsActivity.navTabsPicker.
public enum NavTabsCodec {
    public static let allTabs: [(id: String, label: String)] = [
        ("clip", "Clipboard"), ("gif", "GIFs"), ("sym", "Symbols"), ("ai", "AI"), ("xform", "Transform"),
        ("macro", "Macros"), ("sticker", "Stickers"), ("voice", "Voice"), ("sign", "Sign"), ("pwgen", "Generator"),
        ("define", "Dictionary"), ("jot", "Jot"),
    ]
    public static let defaultTabs = ["clip", "gif", "sym", "ai", "sticker", "voice", "define"]
    public static let max = 7
    public static func current(_ csv: String) -> [String] {
        let l = csv.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        return l.isEmpty ? defaultTabs : l
    }
    /// Tap a tab: removes it if present, adds it if fewer than 7 are picked, else no change.
    public static func toggling(_ id: String, in list: [String]) -> [String] {
        if list.contains(id) { return list.filter { $0 != id } }
        return list.count < max ? list + [id] : list
    }
}

/// Snippets (`snippets`): "shortcut=expansion" lines. Port of KbConfig.snippetsJson's parse.
public enum SnippetsCodec {
    public static func decode(_ raw: String) -> [(shortcut: String, expansion: String)] {
        raw.split(separator: "\n", omittingEmptySubsequences: true).compactMap { line in
            guard let i = line.firstIndex(of: "=") , i != line.startIndex else { return nil }
            let k = line[..<i].trimmingCharacters(in: .whitespaces)
            let v = line[line.index(after: i)...].trimmingCharacters(in: .whitespaces)
            return (k.isEmpty || v.isEmpty) ? nil : (k, v)
        }
    }
    public static func encode(_ items: [(shortcut: String, expansion: String)]) -> String {
        items.map { "\($0.shortcut)=\($0.expansion)" }.joined(separator: "\n")
    }
}

/// Custom grid (`custom_grid`): JSON array of row strings. Port of KbConfig.validateCustomGrid,
/// customGridCells and defaultCustomGrid.
public enum CustomGridCodec {
    public static let specialTokens: Set<String> = ["space", "bksp", "enter", "shift"]
    public static let punctuationTokens: [String: String] = [
        "comma": ",", "period": ".", "question": "?", "exclaim": "!", "apostrophe": "'",
        "colon": ":", "semicolon": ";", "hyphen": "-", "at": "@", "hash": "#",
    ]
    static let layouts: [String: (String, String, String)] = [
        "qwerty": ("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM"), "qwertz": ("QWERTZUIOP", "ASDFGHJKL", "YXCVBNM"),
        "azerty": ("AZERTYUIOP", "QSDFGHJKL", "WXCVBNM"), "dvorak": ("PYFGCRLWVZ", "AOEUIDHTN", "QJKXBMS"),
        "colemak": ("QWFPGJLUYO", "ARSTDHNEI", "ZXCVBKM"),
    ]

    public static func isToken(_ cell: String) -> Bool { specialTokens.contains(cell) || punctuationTokens[cell] != nil }

    public static func cells(_ row: String) -> [String] {
        if row.contains("|") { return row.components(separatedBy: "|") }
        return row.map { $0 == " " ? "" : String($0) }
    }

    /// (valid, message), with Android's exact wording.
    public static func validate(_ rows: [String]) -> (Bool, String) {
        if rows.isEmpty { return (false, "no rows") }
        var seen = Set<Character>()
        for row in rows {
            if row.contains("|") {
                for cell in row.components(separatedBy: "|") where !cell.isEmpty {
                    if cell.count == 1, let c = cell.first, c >= "A", c <= "Z" {
                        if !seen.insert(c).inserted { return (false, "letter \(c) appears more than once") }
                    } else if !isToken(cell) {
                        return (false, "invalid cell \"\(cell)\"")
                    }
                }
            } else {
                for ch in row where ch != " " {
                    guard ch >= "A", ch <= "Z" else { return (false, "invalid character \"\(ch)\"") }
                    if !seen.insert(ch).inserted { return (false, "letter \(ch) appears more than once") }
                }
            }
        }
        let missing = "ABCDEFGHIJKLMNOPQRSTUVWXYZ".filter { !seen.contains($0) }
        if !missing.isEmpty {
            return (false, "\(missing.count) letter\(missing.count == 1 ? "" : "s") unplaced: \(missing.map(String.init).joined(separator: ","))")
        }
        return (true, "26/26 letters placed")
    }

    public static func defaultGrid(layout: String, ortho: Bool) -> [String] {
        let l = layouts[layout] ?? layouts["qwerty"]!
        let r1 = l.0.map(String.init), r2 = l.1.map(String.init) + ["bksp"], r3 = l.2.map(String.init)
        let row3 = ortho ? r3 + ["space", "space", "enter"] : Array(r3.prefix(4)) + ["space", "space"] + Array(r3.dropFirst(4)) + ["enter"]
        return [r1.joined(separator: "|"), r2.joined(separator: "|"), row3.joined(separator: "|")]
    }

    public static func decode(_ raw: String) -> [String]? {
        guard let d = raw.data(using: .utf8), let a = (try? JSONSerialization.jsonObject(with: d)) as? [Any] else { return nil }
        return a.map { $0 as? String ?? "" }
    }

    public static func encode(_ rows: [String]) -> String {
        "[" + rows.map(SettingsJSON.quote).joined(separator: ",") + "]"
    }
}

/// Chin stickers (`chin_stickers`): JSON array of {e,x,y,s,r}. Port of SettingsActivity.addSticker.
public enum ChinStickerCodec {
    /// SettingsActivity.STICKER_EMOJI.
    public static let palette = ["⭐", "🔥", "💜", "✨", "🌙", "☀️", "🌈", "❤️", "😎", "👑", "🎮", "🎧", "☕", "🌸", "🍀",
                                 "⚡", "💎", "🚀", "🦄", "🎯", "🏁", "🎲", "🐱", "🐶", "🌵", "🍕", "🎸", "📎", "✅", "💯"]
    public static func count(_ raw: String) -> Int {
        guard let d = raw.data(using: .utf8), let a = (try? JSONSerialization.jsonObject(with: d)) as? [Any] else { return 0 }
        return a.count
    }
    public static func adding(_ emoji: String, to raw: String) -> String {
        var arr: [Any] = []
        if let d = raw.data(using: .utf8), let a = (try? JSONSerialization.jsonObject(with: d)) as? [Any] { arr = a }
        arr.append(["e": emoji, "x": 0.5, "y": 0.5, "s": 1.0, "r": 0] as [String: Any])
        guard let out = try? JSONSerialization.data(withJSONObject: arr, options: [.sortedKeys]),
              let s = String(data: out, encoding: .utf8) else { return raw }
        return s
    }
}

/// Writes that ride along with a pref change (Android did these in onPick callbacks).
public enum SettingsEffects {
    /// Extra (key, value) writes to make after `key` is set to `value`; nil value = remove.
    public static func companions(key: String, value: Any?, prefs: Prefs) -> [(String, Any?)] {
        switch key {
        case "layout_geometry":
            // Round 22: remember the geometry Custom was chosen from; forget it otherwise.
            guard let v = value as? String else { return [] }
            let before = prefs.string("layout_geometry", "staggered")
            if v == "custom" && before != "custom" { return [("layout_geometry_before_custom", before)] }
            if v != "custom" { return [("layout_geometry_before_custom", nil)] }
            return []
        case _ where key.hasPrefix("gest_") && !key.hasSuffix("_action"):
            // gestureToggleWheel remembers the last real action under "<key>_action".
            if let v = value as? String, v != "none" { return [(key + "_action", v)] }
            return []
        default:
            return []
        }
    }
}
