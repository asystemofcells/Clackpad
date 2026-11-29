enum AutoPair {
    enum Edit {
        case insert(String)
        case stepOver
    }

    private static let pairs: [Character: Character] = ["(": ")", "[": "]", "{": "}", "\"": "\""]

    static func edit(for character: Character, in context: KeyboardContext) -> Edit? {
        guard !context.hasSelection else { return nil }
        let next = context.after?.first
        if pairs.values.contains(character), next == character { return .stepOver }
        guard let closer = pairs[character] else { return nil }
        if character == "\"" {
            if let previous = context.before?.last, !previous.isWhitespace, !"([{\"".contains(previous) {
                return nil
            }
        } else if let next, !next.isWhitespace, !")]}>,.;:!?'\"".contains(next) {
            return nil
        }
        return .insert(String(character) + String(closer))
    }

    static func canDeleteEmptyPair(in context: KeyboardContext) -> Bool {
        guard !context.hasSelection, let previous = context.before?.last,
              let closer = pairs[previous] else { return false }
        return context.after?.first == closer
    }
}
