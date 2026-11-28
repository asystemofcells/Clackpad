import Foundation

struct KeyboardContext: Equatable {
    let document: UUID
    let before: String?
    let after: String?
    let hasSelection: Bool

    var atWordEnd: Bool {
        guard !hasSelection else { return false }
        guard let next = after?.first else { return true }
        return !Self.isWordCharacter(next)
    }

    func endsWithWholeWord(_ word: String) -> Bool {
        guard atWordEnd, !word.isEmpty, let before, before.hasSuffix(word) else { return false }
        guard let preceding = before.dropLast(word.count).last else { return true }
        return !Self.isWordCharacter(preceding)
    }

    private static func isWordCharacter(_ character: Character) -> Bool {
        character.isLetter || character.isNumber || character == "'" || character == "’"
    }
}
