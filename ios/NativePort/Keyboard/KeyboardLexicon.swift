import ClackpadCore
import Foundation

struct KeyboardLexicon: Equatable {
    enum Language: String, CaseIterable {
        case off, hi, es, fr, de, it, pt, nl, pl, tr, id, ro

        var title: String {
            switch self {
            case .off: return "Off"
            case .hi: return "Hindi"
            case .es: return "Español"
            case .fr: return "Français"
            case .de: return "Deutsch"
            case .it: return "Italiano"
            case .pt: return "Português"
            case .nl: return "Nederlands"
            case .pl: return "Polski"
            case .tr: return "Türkçe"
            case .id: return "Bahasa Indonesia"
            case .ro: return "Română"
            }
        }
    }

    let language: Language
    let userWords: [String]
    let noCorrection: Set<String>
    let packs: [String]

    init(profile: StudioKeyboardProfile?, language: Language) {
        self.language = language
        userWords = Self.words(profile?.personalWords)
        noCorrection = Set(Self.words(profile?.protectedWords))
        packs = [
            profile?.technicalWords == true ? "tech" : nil,
            profile?.slangWords == true ? "slang" : nil,
            profile?.names == true ? "names" : nil
        ].compactMap { $0 }
    }

    func load(from bundle: Bundle) -> (engine: TypingEngine, protectedWords: Set<String>, priority: Suggest, dictionary: Set<String>) {
        let url = bundle.url(forResource: "dict_full_en", withExtension: "txt")
        let base = url.flatMap { try? Suggest.loadWords(from: $0) } ?? []
        let casingURL = bundle.url(forResource: "casing_en", withExtension: "txt")
        let casing = casingURL.flatMap { try? String(contentsOf: $0, encoding: .utf8) } ?? ""
        let languageWords = language == .off ? [] : list("lang_" + language.rawValue, bundle: bundle)
        let custom = userWords + packs.flatMap { list("pack_" + $0, bundle: bundle) }
        let extra = custom + languageWords
        let autocorrect = Autocorrect()
        autocorrect.setDictionary(baseWords: base, extraWords: extra)
        var engine = TypingEngine(autocorrect: autocorrect,
                                  casing: CasingRules(table: CasingRules.parseTable(casing)),
                                  suggest: Suggest(words: autocorrect.words()))
        engine.autocapEnabled = false
        return (engine, noCorrection.union(languageWords).union(userWords), Suggest(words: languageWords + userWords),
                autocorrect.wordSet())
    }

    private static func words(_ text: String?) -> [String] {
        guard let text else { return [] }
        let parts = text.prefix(32_000).split { $0.isWhitespace || $0 == "," }
        return parts.prefix(2_000).filter { $0.count <= 64 }.map { $0.lowercased() }
    }

    private func list(_ name: String, bundle: Bundle) -> [String] {
        guard let url = bundle.url(forResource: name, withExtension: "json", subdirectory: "dicts"),
              let data = try? Data(contentsOf: url),
              let words = try? JSONDecoder().decode([String].self, from: data) else { return [] }
        return words
    }
}
