import Foundation

enum EditorActions {
    struct Edit {
        let delete: Int
        let insert: String
    }

    private static let bullet = try! NSRegularExpression(pattern: #"^([ \t]*)([-*•])[ \t]+(.*)$"#)
    private static let numbered = try! NSRegularExpression(pattern: #"^([ \t]*)([0-9]+)([.)])[ \t]+(.*)$"#)
    private static let conversion = try! NSRegularExpression(
        pattern: #"^(-?[0-9.]+)\s*([a-z]+)\s+to\s+([a-z]+)$"#, options: .caseInsensitive
    )
    private static let units: [String: (target: String, factor: Double)] = [
        "km": ("mi", 0.621371), "mi": ("km", 1.609344),
        "kg": ("lb", 2.20462), "lb": ("kg", 0.453592),
        "m": ("ft", 3.28084), "ft": ("m", 0.3048),
        "cm": ("in", 0.393701), "in": ("cm", 2.54),
        "l": ("gal", 0.264172), "gal": ("l", 3.78541),
    ]

    static func enter(before: String, continueList: Bool, indent: Bool) -> Edit? {
        let line = String(before.components(separatedBy: "\n").last ?? "")
        guard !line.isEmpty, line.count <= 220 else { return nil }
        if continueList {
            if let groups = match(bullet, line) {
                return continueItem(line: line, text: groups[3], marker: groups[1] + groups[2] + " ")
            }
            if let groups = match(numbered, line), let number = Int(groups[2]), number < Int.max {
                return continueItem(line: line, text: groups[4], marker: groups[1] + "\(number + 1)" + groups[3] + " ")
            }
        }
        guard indent else { return nil }
        var padding = String(line.prefix { $0 == " " || $0 == "\t" })
        if let final = line.trimmingCharacters(in: .whitespaces).last, "([{".contains(final) { padding += "  " }
        return padding.isEmpty ? nil : Edit(delete: 0, insert: "\n" + padding)
    }

    static func calculate(before: String) -> Edit? {
        let raw = before.components(separatedBy: "\n").last ?? ""
        guard (1...40).contains(raw.count) else { return nil }
        let expression = raw.trimmingCharacters(in: .whitespaces)
        if let groups = match(conversion, expression), let number = Double(groups[1]), number.isFinite {
            let from = groups[2].lowercased()
            let to = groups[3].lowercased()
            let output: String
            if from == "c", to == "f" {
                output = String(format: "%.1f°F", locale: Locale(identifier: "en_US_POSIX"), number * 9 / 5 + 32)
            } else if from == "f", to == "c" {
                output = String(format: "%.1f°C", locale: Locale(identifier: "en_US_POSIX"), (number - 32) * 5 / 9)
            } else if let unit = units[from], unit.target == to, let converted = formatted(number * unit.factor, decimals: 2) {
                output = converted + " " + to
            } else {
                return nil
            }
            return Edit(delete: raw.count, insert: output + " ")
        }
        var math = Arithmetic(expression)
        guard let value = math.value(), let output = formatted(value, decimals: 6) else { return nil }
        return Edit(delete: raw.count, insert: output + " ")
    }

    private static func continueItem(line: String, text: String, marker: String) -> Edit {
        if text.trimmingCharacters(in: .whitespaces).isEmpty { return Edit(delete: line.count, insert: "") }
        return Edit(delete: 0, insert: "\n" + marker)
    }

    private static func match(_ regex: NSRegularExpression, _ text: String) -> [String]? {
        guard let result = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)) else { return nil }
        return (0..<result.numberOfRanges).map { index in
            Range(result.range(at: index), in: text).map { String(text[$0]) } ?? ""
        }
    }

    private static func formatted(_ number: Double, decimals: Int) -> String? {
        guard number.isFinite, abs(number) < 1e15 else { return nil }
        let format = FloatingPointFormatStyle<Double>(locale: Locale(identifier: "en_US_POSIX"))
            .precision(.fractionLength(0...decimals)).grouping(.never)
        return (number == 0 ? 0.0 : number).formatted(format)
    }
}

private struct Arithmetic {
    private let text: [Character]
    private var cursor = 0

    init(_ expression: String) { text = Array(expression) }

    mutating func value() -> Double? {
        guard let result = sum(), peek == nil, result.isFinite else { return nil }
        return result
    }

    private mutating func sum() -> Double? {
        guard var result = product() else { return nil }
        while let token = peek, token == "+" || token == "-" {
            cursor += 1
            guard let operand = product() else { return nil }
            result = token == "+" ? result + operand : result - operand
        }
        return result
    }

    private mutating func product() -> Double? {
        guard var result = factor() else { return nil }
        while let token = peek, token == "*" || token == "/" {
            cursor += 1
            guard let operand = factor(), token != "/" || operand != 0 else { return nil }
            result = token == "*" ? result * operand : result / operand
        }
        return result
    }

    private mutating func factor() -> Double? {
        if take("+") { return factor() }
        if take("-") { return factor().map { -$0 } }
        if take("(") {
            guard let result = sum(), take(")") else { return nil }
            return result
        }
        _ = peek
        let start = cursor
        while cursor < text.count, "0123456789.".contains(text[cursor]) { cursor += 1 }
        return Double(String(text[start..<cursor]))
    }

    private var peek: Character? {
        mutating get {
            while cursor < text.count, text[cursor].isWhitespace { cursor += 1 }
            return cursor < text.count ? text[cursor] : nil
        }
    }

    private mutating func take(_ character: Character) -> Bool {
        guard peek == character else { return false }
        cursor += 1
        return true
    }
}
