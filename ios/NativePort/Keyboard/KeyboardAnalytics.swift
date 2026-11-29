import Foundation

final class KeyboardAnalytics {
    private let writer = DispatchQueue(label: "clackpad.analytics", qos: .utility)
    private var settings: AnalyticsSettings?
    private var data: TypingAnalytics?
    private var lastSettingsCheck = -Double.infinity
    private var pending: DispatchWorkItem?
    private var session = false
    private var scope = LearningScope.general
    private var lastKey: TimeInterval?
    private var burstCharacters = 0
    private var burstTime = 0.0
    private var wordRanks: [TypingAnalytics.Rank] = []
    private var wordRanksDirty = true

    func updateAccess(_ allowed: Bool, immediately: Bool = false) {
        guard allowed else {
            settings = nil
            data = nil
            lastSettingsCheck = -.infinity
            pending?.cancel()
            pending = nil
            endSession()
            return
        }
        let now = ProcessInfo.processInfo.systemUptime
        guard immediately || now - lastSettingsCheck >= 2 else { return }
        lastSettingsCheck = now
        let latest = AnalyticsStorage.settings()
        guard latest != settings else { return }
        settings = latest
        wordRanksDirty = true
        guard let latest else { data = nil; return }
        if data == nil { data = AnalyticsStorage.snapshot(.keyboard, settings: latest) }
        data?.apply(latest)
        if !latest.enabled { endSession() }
    }

    func setScope(_ scope: LearningScope) {
        if self.scope != scope { endSession() }
        self.scope = scope
    }

    func key(_ delta: Int) {
        guard settings?.enabled == true else { return }
        beginSession()
        let now = ProcessInfo.processInfo.systemUptime
        if let lastKey, now - lastKey <= 2 {
            let elapsed = now - lastKey
            burstTime += elapsed
            add(.activeMilliseconds, Int((elapsed * 1_000).rounded()))
        } else {
            clearBurst()
        }
        lastKey = now
        burstCharacters = max(0, burstCharacters + delta)
        add(.characters, delta)
        clearBurstIfEligible()
    }

    private func clearBurstIfEligible() {
        if burstTime >= 3, burstCharacters >= 15 {
            add(.bestBurst, Int((Double(burstCharacters) * 120 / burstTime).rounded()))
        }
    }

    private func clearBurst() {
        lastKey = nil
        burstTime = 0
        burstCharacters = 0
    }

    func word(_ text: String, language: String) {
        guard settings?.enabled == true, let value = TypingAnalytics.word(text) else { return }
        beginSession()
        add(.words)
        add(.language, label: language)
        add(.word, label: value)
        wordRanksDirty = true
    }

    func correction(typed: String, final: String, reversed: Bool = false) {
        guard let raw = TypingAnalytics.word(typed), let corrected = TypingAnalytics.word(final), raw != corrected else { return }
        add(reversed ? .reversals : .corrections)
        add(reversed ? .revertedMistake : .mistake, label: raw + " → " + corrected)
        if reversed, settings?.remembersWords == true {
            add(.word, -1, label: corrected)
            add(.word, label: raw)
            wordRanksDirty = true
        }
    }

    func suggestion(word: String, prefixLength: Int, language: String) {
        self.word(word, language: language)
        add(.suggestions)
        add(.savedKeys, max(0, word.count - prefixLength))
    }

    func emoji(_ value: String) {
        add(.emojiUses)
        add(.emoji, label: value)
    }

    func shortcut(_ name: String) {
        add(.shortcuts)
        add(.shortcut, label: name)
    }

    func learned(_ word: String) {
        add(.learnedWord, label: word)
    }

    func suggestions(prefix: String) -> [String] {
        guard let settings, settings.enabled, settings.remembersWords, settings.suggestFrequentWords,
              !prefix.isEmpty else { return [] }
        if wordRanksDirty {
            wordRanks = TypingAnalytics.rank(.word, in: data?.inRange(30) ?? [], except: TypingAnalytics.commonWords)
            wordRanksDirty = false
        }
        return TypingAnalytics.vocabulary(wordRanks, prefix: prefix)
    }

    func endSession() {
        session = false
        clearBurst()
        flush()
    }

    func stopBurst() { clearBurst() }

    func flush() {
        guard pending != nil else { return }
        pending?.cancel()
        pending = nil
        guard let snapshot = data, settings?.enabled == true else { return }
        writer.async {
            guard let latest = AnalyticsStorage.settings(), latest.enabled,
                  latest.generation == snapshot.generation else { return }
            var filtered = snapshot
            filtered.apply(latest)
            try? AnalyticsStorage.write(filtered, to: .keyboard)
        }
    }

    private func beginSession() {
        guard !session else { return }
        session = true
        add(.sessions)
        add(.profile, label: scope.rawValue)
    }

    private func add(_ metric: TypingAnalytics.Metric, _ count: Int = 1, label: String = "") {
        guard let settings, settings.enabled, count != 0, !metric.containsWords || settings.remembersWords else { return }
        data?.add(metric, count, label: label)
        guard pending == nil else { return }
        let work = DispatchWorkItem { [weak self] in self?.flush() }
        pending = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 2, execute: work)
    }
}
