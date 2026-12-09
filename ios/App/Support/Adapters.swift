import Foundation
import ClackpadCore
import ClackpadKit

// Every call from the container app into another agent's API that is NOT one of the
// names fixed by PORT_GUIDE.md lives here, so a signature drift is a one-file fix.
// Fixed names used directly elsewhere: ClackpadBoardView(), SettingsBackup.exportJSON/
// importJSON, the app-sections views, GifStore/StickerStore, NoteStore, AIService,
// SecretStore. LEAD: if the Xcode build fails in this file, align it with the owner's
// API note (ios/docs/port/<agent>-api.md); nothing else in App/ should need to change.

enum Adapters {
    // MARK: typing agent (docs/port/typing-api.md)

    /// "My corrections": UserCorrections keeps them in AppGroup/corrections (JSONBlobFile,
    /// migrating the `user_corrections` pref in), so the editor goes through its load/save.
    static func loadCorrections() -> [(typo: String, fix: String)] {
        UserCorrections.load().entries.map { (typo: $0.0, fix: $0.1) }
    }
    /// Adds or replaces a rule; returns the problem text when the rule is rejected.
    static func addCorrection(typo: String, fix: String) -> String? {
        let (next, problem) = UserCorrections.with(UserCorrections.load(), typo, fix)
        guard let next else {
            switch problem {
            case .BAD_TYPO?: return "The typo must be a single word (letters, ' or -)."
            case .BAD_FIX?: return "The fix must be a single word (letters, ' or -)."
            case .SAME?: return "The typo and the fix are the same."
            case .FULL?: return "You can keep up to \(UserCorrections.MAX_ENTRIES) corrections."
            case nil: return "That rule can't be saved."
            }
        }
        UserCorrections.save(.corrections(), next)
        DarwinNotify.post()
        return nil
    }
    static func removeCorrection(_ typo: String) {
        UserCorrections.save(.corrections(), UserCorrections.without(UserCorrections.load(), typo))
        DarwinNotify.post()
    }

    /// Never-correct list (`no_correct` pref, `[a-z']{1,32}` words), through UserCorrections.
    static func neverWords(_ p: Prefs) -> [String] { UserCorrections.neverWords(p) }
    @discardableResult static func addNever(_ p: Prefs, _ w: String) -> Bool { UserCorrections.addNever(p, w) }
    static func removeNever(_ p: Prefs, _ w: String) { UserCorrections.removeNever(p, w) }

    /// Learned vernacular (VernacularStore: AppGroup/vernacular, JSONBlobFile).
    static func learnedWords() -> [(word: String, count: Int)] { VernacularStore.list() }
    static func forgetWord(_ w: String) { VernacularStore.forget(w); DarwinNotify.post() }
    static func forgetAllLearned() { VernacularStore.forgetAll(); DarwinNotify.post() }
    static func exportLearned() -> String { VernacularStore.exportJSON() }
    static func importLearned(_ json: String) -> Bool {
        let ok = VernacularStore.mergeImport(json)
        DarwinNotify.post()
        return ok
    }

    // MARK: data agent

    static func exportSettings(_ prefs: Prefs) -> Data { SettingsBackup.exportJSON(prefs: prefs) }
    static func importSettings(_ data: Data, into prefs: Prefs) throws { try SettingsBackup.importJSON(data, into: prefs) }

    /// The house (assets/suite.json). Parsed here from the bundled asset rather than through
    /// SuiteData so About never depends on that type's exact shape; same fields as SuiteData.kt.
    struct SuiteApp: Identifiable, Hashable {
        let id: String, name: String, group: String, blurb: String?, status: String?, url: URL?, accent: String?, isSelf: Bool
    }
    struct SuiteGroup: Identifiable, Hashable { let id: String, title: String, blurb: String? }
    struct Suite { let tagline: String?, fetched: String?, groups: [SuiteGroup], apps: [SuiteApp] }

    static func suite() -> Suite? {
        guard let d = Resources.shared.data("suite.json"),
              let root = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any] else { return nil }
        let groups = (root["groups"] as? [[String: Any]] ?? []).compactMap { g -> SuiteGroup? in
            guard let id = g["id"] as? String else { return nil }
            return SuiteGroup(id: id, title: g["title"] as? String ?? id, blurb: g["blurb"] as? String)
        }
        let apps = (root["apps"] as? [[String: Any]] ?? []).compactMap { a -> SuiteApp? in
            guard let id = a["id"] as? String, let name = a["name"] as? String else { return nil }
            return SuiteApp(id: id, name: name, group: a["group"] as? String ?? "", blurb: a["blurb"] as? String,
                            status: a["status"] as? String, url: (a["url"] as? String).flatMap(URL.init(string:)),
                            accent: a["accent"] as? String, isSelf: (a["self"] as? Bool) ?? (id == "clackpad"))
        }
        return Suite(tagline: root["tagline"] as? String, fetched: root["fetched"] as? String, groups: groups, apps: apps)
    }

    /// Licences: assets/licences/ holds one text file per licence (LicencesActivity reads the
    /// same folder through LicenceCatalog). Listed straight from the bundled folder.
    struct Licence: Identifiable, Hashable { let id: String, title: String, path: String }
    static func licences() -> [Licence] {
        let dir = Resources.shared.url("licences")
        let files = (try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []
        return files.filter { !$0.hasPrefix(".") }.sorted().map { f in
            let base = (f as NSString).deletingPathExtension
            let title = base.replacingOccurrences(of: "_", with: " ").replacingOccurrences(of: "-", with: " ")
            return Licence(id: f, title: title.prefix(1).uppercased() + title.dropFirst(), path: "licences/" + f)
        }
    }

    /// Save dictation as a note (NoteStore.shared, Markdown files in AppGroup/notes).
    @discardableResult
    static func saveNote(_ text: String) -> Bool { ((try? NoteStore.shared.save(body: text)) ?? nil) != nil }

    // MARK: app-sections hand-off (no-argument views; see docs/port/app-settings-api.md)

    /// `clackpad://dictionary/<word>`: DictionaryHomeView() takes no arguments, so the word is
    /// left in this pref for it to pick up (and clear) on appear.
    static let pendingLookupKey = "dict_pending_lookup"
    /// `clackpad://notes/new`: NotesHomeView() opens its editor on a new note when set.
    static let pendingNewNoteKey = "notes_pending_new"
    /// `clackpad://notes/<id>`: NotesHomeView() opens the note with this id when set.
    static let pendingOpenNoteKey = "notes_pending_open"
}
