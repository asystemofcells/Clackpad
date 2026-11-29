import Foundation

final class KeyboardPersonalization {
    private let defaults = UserDefaults.standard
    private var buckets: [String: [String: Int]]
    private var phraseBuckets: [String: [String: Int]]
    private var phrases = LearnedPhrases()
    private var generalPhrases = LearnedPhrases()
    private(set) var scope = LearningScope.general
    private(set) var previousWord: String?
    var paused = false
    private(set) var vernacular = Vernacular()
    private(set) var activity: KeyboardActivity
    private var language = "off"
    private var pendingKeys = 0

    init() {
        buckets = UserDefaults.standard.dictionary(forKey: "clackpad.vernacular") as? [String: [String: Int]] ?? [:]
        phraseBuckets = UserDefaults.standard.dictionary(forKey: "clackpad.phrases") as? [String: [String: Int]] ?? [:]
        if let data = UserDefaults.standard.data(forKey: "clackpad.typingActivity"),
           let activity = try? JSONDecoder().decode(KeyboardActivity.self, from: data) {
            self.activity = activity
        } else {
            activity = KeyboardActivity()
        }
        loadBucket()
    }

    var learnsWords: Bool {
        get { defaults.bool(forKey: "clackpad.learnWords") }
        set { defaults.set(newValue, forKey: "clackpad.learnWords") }
    }

    var learnsPhrases: Bool {
        get { defaults.bool(forKey: "clackpad.learnPhrases") }
        set { defaults.set(newValue, forKey: "clackpad.learnPhrases"); resetChain() }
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
        loadBucket()
    }

    func changeScope(_ scope: LearningScope) {
        guard self.scope != scope else { return }
        self.scope = scope
        loadBucket()
    }

    private var bucket: String { scope == .general ? language : language + "@" + scope.rawValue }

    private func loadBucket() {
        resetChain()
        vernacular = Vernacular(counts: buckets[bucket] ?? [:])
        phrases = LearnedPhrases(counts: phraseBuckets[bucket] ?? [:])
        generalPhrases = LearnedPhrases(counts: scope == .general ? [:] : phraseBuckets[language] ?? [:])
    }

    func resetChain() { previousWord = nil }

    func finishPhrase(_ word: String, continues: Bool, learn: Bool = true) {
        guard learnsPhrases, !paused, continues, Vernacular.accepts(word) else { resetChain(); return }
        if learn, let lead = previousWord {
            phrases.observe(lead, word)
            phraseBuckets[bucket] = phrases.counts
            defaults.set(phraseBuckets, forKey: "clackpad.phrases")
        }
        previousWord = word
    }

    func continuations(prefix: String) -> [String] {
        guard learnsPhrases, !paused, let previousWord else { return [] }
        return phrases.continuations(after: previousWord, prefix: prefix.lowercased(), fallback: generalPhrases, limit: 2)
    }

    func observe(_ word: String, dictionary: Set<String>, weight: Int = 1) {
        guard learnsWords, !paused else { return }
        let before = vernacular.counts[word]
        vernacular.observe(word, dictionary: dictionary, weight: weight)
        if before != vernacular.counts[word] {
            buckets[bucket] = vernacular.counts
            defaults.set(buckets, forKey: "clackpad.vernacular")
        }
    }

    func clearWords() {
        buckets = [:]
        phraseBuckets = [:]
        loadBucket()
        defaults.removeObject(forKey: "clackpad.vernacular")
        defaults.removeObject(forKey: "clackpad.phrases")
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
