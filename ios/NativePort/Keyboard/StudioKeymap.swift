import Foundation

struct StudioKeymap {
    static let punctuation: [String: Character] = [
        "comma": ",", "period": ".", "question": "?", "exclaim": "!", "apostrophe": "'",
        "colon": ":", "semicolon": ";", "hyphen": "-", "at": "@", "hash": "#",
    ]
    private static let customTokens = Set(["space", "bksp", "enter", "shift"] + punctuation.keys)

    enum Operation: String {
        case momentary = "mo"
        case toggle = "tg"
        case switchTo = "to"
        case oneShot = "osl"
    }

    struct LayerCommand: Equatable {
        let operation: Operation
        let target: String

        init?(_ cell: String) {
            let parts = cell.split(separator: ":", omittingEmptySubsequences: false)
            guard parts.count == 2, let operation = Operation(rawValue: String(parts[0])),
                  !parts[1].isEmpty else { return nil }
            self.operation = operation
            target = String(parts[1])
        }
    }

    private struct Document: Decodable {
        let schema: String
        let layers: [Layer]
    }

    struct Layer: Decodable {
        let id: String
        let name: String?
        let rows: [[String]]?

        var label: String { name.flatMap { $0.isEmpty ? nil : $0 } ?? id }
    }

    private let layers: [Layer]
    var home: Layer { layers[0] }

    init?(_ text: String?) {
        guard let text, text.utf8.count <= 128_000,
              let document = try? JSONDecoder().decode(Document.self, from: Data(text.utf8)),
              document.schema == "clackpad-keymap/1", (1...8).contains(document.layers.count) else { return nil }
        let ids = Set(document.layers.map(\.id))
        guard ids.count == document.layers.count,
              document.layers.enumerated().allSatisfy({ index, layer in
                  layer.id.range(of: "^[a-z][a-z0-9_-]{0,15}$", options: .regularExpression) != nil
                    && (layer.rows.map(Self.isGrid) ?? (index == 0))
              }) else { return nil }
        if let rows = document.layers[0].rows, !Self.hasAlphabet(rows) { return nil }
        layers = document.layers
    }

    func layer(_ id: String?) -> Layer {
        layers.first { $0.id == id } ?? home
    }

    func resolvedRows(for layer: Layer) -> [[String]]? {
        layer.rows?.enumerated().map { rowIndex, row in
            row.enumerated().map { column, cell in
                guard cell == "trans" else { return cell }
                guard layer.id != home.id, let base = home.rows,
                      base.indices.contains(rowIndex), base[rowIndex].indices.contains(column),
                      base[rowIndex][column] != "trans" else { return "" }
                return base[rowIndex][column]
            }
        }
    }

    static func customRows(_ text: String?) -> [[String]]? {
        guard let text, text.utf8.count <= 4_096,
              let encoded = try? JSONDecoder().decode([String].self, from: Data(text.utf8)) else { return nil }
        let rows = encoded.map {
            $0.contains("|") ? $0.components(separatedBy: "|") : $0.map { $0 == " " ? "" : String($0) }
        }
        guard isGrid(rows), hasAlphabet(rows) else { return nil }
        for (index, row) in rows.enumerated() {
            let tokenMode = encoded[index].contains("|")
            guard row.allSatisfy({ cell in
                cell.isEmpty || isLetter(cell) || (tokenMode && customTokens.contains(cell))
            }) else { return nil }
        }
        return rows
    }

    static func landscapeCustomRows(_ rows: [[String]]) -> [[String]] {
        let letters = rows.flatMap { $0 }.filter(isLetter)
        return [Array(letters.prefix(10)), Array(letters.dropFirst(10).prefix(9)), Array(letters.suffix(7))]
    }

    static func isLetter(_ cell: String) -> Bool {
        cell.count == 1 && "ABCDEFGHIJKLMNOPQRSTUVWXYZ".contains(cell)
    }

    private static func isGrid(_ rows: [[String]]) -> Bool {
        (1...8).contains(rows.count) &&
            rows.allSatisfy { (1...12).contains($0.count) && $0.allSatisfy { $0.utf8.count <= 256 } }
    }

    private static func hasAlphabet(_ rows: [[String]]) -> Bool {
        let letters = rows.flatMap { $0 }.filter(isLetter)
        return letters.count == 26 && Set(letters).count == 26
    }
}

struct StudioLayerState {
    private var persistent: String?
    private var oneShot: String?
    private var held: String?
    var active: String? { held ?? oneShot ?? persistent }

    mutating func select(_ command: StudioKeymap.LayerCommand, held: Bool = false) {
        if held {
            self.held = command.target
            return
        }
        switch command.operation {
        case .toggle:
            persistent = persistent == command.target ? nil : command.target
            oneShot = nil
        case .switchTo:
            persistent = command.target
            oneShot = nil
        case .oneShot, .momentary:
            oneShot = command.target
        }
    }

    mutating func release() {
        held = nil
    }

    mutating func consumeOneShot() -> Bool {
        guard held == nil, oneShot != nil else { return false }
        oneShot = nil
        return true
    }
}
