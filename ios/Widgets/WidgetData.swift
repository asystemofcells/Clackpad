import Foundation
import ClackpadCore

/// The widgets' only door into the shared data: the Wordbook and the word of the day, read from the App Group.
/// Kotlin source: ClackpadWidgets.kt (the providers' `Wordbook.rows` / `WordOfDay.pick` calls).
/// Reconcile with ios/docs/port/data-api.md: Wordbook / WordOfDay / DefineLookup are the data agent's names.
enum WidgetData {
    struct Unavailable: Error {}

    nonisolated(unsafe) private static var prepared = false

    /// The extension has its own process: point Prefs at the App Group store before anything reads it.
    private static func prepare() {
        guard !prepared else { return }
        prepared = true
        Prefs.shared = Prefs(store: AppGroup.prefStore())
    }

    /// Every Wordbook card (throws when the store cannot be read, so the widget shows its "can't read" face).
    static func cards() throws -> [WidgetCard] {
        prepare()
        guard AppGroup.isShared else { throw Unavailable() }      // no App Group entitlement: nothing shared to read
        return Wordbook.shared.loadEntries().map { WidgetCard(word: $0.word, box: $0.box, dueAt: $0.dueAt) }
    }

    /// Due times, for the timeline's next refresh.
    static func dueTimes() -> [Int64] { ((try? cards()) ?? []).map(\.dueAt) }

    /// Settings > Widgets "Hide words on widgets" (lock-screen privacy).
    static func wordsHidden() -> Bool {
        prepare()
        return Prefs.shared.bool("widget_words_hidden", false)
    }

    static func wordOfDay() -> WordCard? {
        prepare()
        guard let e = WordOfDay.pick(resources: Resources.shared) else { return nil }
        let senses = e.senses.map { WidgetSense(pos: $0.pos, gloss: $0.gloss, syn: $0.syn, ant: $0.ant) }
        return WordCard.from(word: e.word, senses: senses)
    }

    static func wordOfDayHeadword() -> String? {
        guard !wordsHidden(), let w = wordOfDay()?.word else { return nil }
        return WidgetPrivacy.headword(w)
    }
}
