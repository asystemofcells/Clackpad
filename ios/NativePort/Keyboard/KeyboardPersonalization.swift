import Foundation

final class KeyboardPersonalization {
    private let defaults = UserDefaults.standard
    private var buckets: [String: [String: Int]]
    private(set) var vernacular = Vernacular()
    private(set) var activity: KeyboardActivity
    private var language = "off"
    private var pendingKeys = 0

    init() {
        buckets = UserDefaults.standard.dictionary(forKey: "clackpad.vernacular") as? [String: [String: Int]] ?? [:]
        if let data = UserDefaults.standard.data(forKey: "clackpad.typingActivity"),
           let activity = try? JSONDecoder().decode(KeyboardActivity.self, from: data) {
            self.activity = activity
        } else {
            activity = KeyboardActivity()
        }
        vernacular = Vernacular(counts: buckets[language] ?? [:])
    }

    var learnsWords: Bool {
        get { defaults.bool(forKey: "clackpad.learnWords") }
        set { defaults.set(newValue, forKey: "clackpad.learnWords") }
    }

    var measuresActivity: Bool {
        get { defaults.bool(forKey: "clackpad.measureActivity") }
        set {
            endSession()
            defaults.set(newValue, forKey: "clackpad.measureActivity")
        }
    }

    func changeLanguage(_ code: String) {
        guard language != code else { return }
        language = code
        vernacular = Vernacular(counts: buckets[language] ?? [:])
    }

    func observe(_ word: String, dictionary: Set<String>, weight: Int = 1) {
        guard learnsWords else { return }
        let before = vernacular.counts[word]
        vernacular.observe(word, dictionary: dictionary, weight: weight)
        if before != vernacular.counts[word] {
            buckets[language] = vernacular.counts
            defaults.set(buckets, forKey: "clackpad.vernacular")
        }
    }

    func clearWords() {
        buckets = [:]
        vernacular = Vernacular()
        defaults.removeObject(forKey: "clackpad.vernacular")
    }

    func key(_ delta: Int) {
        guard measuresActivity else { return }
        activity.key(delta)
        pendingKeys += 1
        if pendingKeys >= 15 { saveActivity() }
    }

    func recordWord() {
        guard measuresActivity else { return }
        activity.recordWord()
        pendingKeys += 1
        saveActivity()
    }

    func endSession() {
        activity.breakSession()
        if pendingKeys > 0 { saveActivity() }
    }

    func clearActivity() {
        activity = KeyboardActivity()
        pendingKeys = 0
        defaults.removeObject(forKey: "clackpad.typingActivity")
    }

    private func saveActivity() {
        if let data = try? JSONEncoder().encode(activity) {
            defaults.set(data, forKey: "clackpad.typingActivity")
            pendingKeys = 0
        }
    }
}
