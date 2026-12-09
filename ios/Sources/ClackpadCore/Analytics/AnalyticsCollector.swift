import Foundation

/// Analytics & Trends switches and small state. Android keeps them in their own preferences file
/// (`clackpad_analytics`, excluded from backup and from the config export); iOS keeps them in the shared `Prefs`
/// under the same names prefixed `analytics_` (`analytics_on`, `analytics_words`, ...), and `SettingsBackup` skips
/// that prefix, so consent still never travels in an exported config. Everything defaults to OFF.
/// Kotlin source: AnalyticsSettings.kt.
public enum AnalyticsSettings {
    public static let PREFIX = "analytics_"
    public static let KEY_ON = "analytics_on"
    public static let KEY_WORDS = "analytics_words"
    public static let KEY_USE_WORDS = "analytics_use_words"
    public static let KEY_CONSENT_SEEN = "analytics_consent_seen"
    public static let KEY_HIDE_COMMON = "analytics_hide_common"
    public static let KEY_RANGE = "analytics_range_days"

    public static func isOn(_ p: Prefs = .shared) -> Bool { p.bool(KEY_ON, false) }
    /// Word-level collection is only ever on when the master switch is on too.
    public static func wordLevel(_ p: Prefs = .shared) -> Bool { isOn(p) && p.bool(KEY_WORDS, false) }
    public static func useWords(_ p: Prefs = .shared) -> Bool { wordLevel(p) && p.bool(KEY_USE_WORDS, false) }
    public static func consentSeen(_ p: Prefs = .shared) -> Bool { p.bool(KEY_CONSENT_SEEN, false) }
    public static func hideCommon(_ p: Prefs = .shared) -> Bool { p.bool(KEY_HIDE_COMMON, true) }
    public static func rangeDays(_ p: Prefs = .shared) -> Int {
        let v = p.int(KEY_RANGE, 30)
        return v == 7 || v == 90 ? v : 30
    }

    public static func setOn(_ on: Bool, _ p: Prefs = .shared) { p.set(KEY_ON, on); changed(p, wiped: !on) }
    public static func setWordLevel(_ on: Bool, _ p: Prefs = .shared) { p.set(KEY_WORDS, on); changed(p) }
    public static func setUseWords(_ on: Bool, _ p: Prefs = .shared) { p.set(KEY_USE_WORDS, on); changed(p) }
    public static func setConsentSeen(_ p: Prefs = .shared) { p.set(KEY_CONSENT_SEEN, true) }
    public static func setHideCommon(_ on: Bool, _ p: Prefs = .shared) { p.set(KEY_HIDE_COMMON, on) }
    public static func setRangeDays(_ days: Int, _ p: Prefs = .shared) { p.set(KEY_RANGE, days) }

    private static func changed(_ p: Prefs, wiped: Bool = false) {
        AnalyticsCollector.shared.refreshConfig(discardPending: wiped)
        AnalyticsBoost.refreshConfig(p)
    }

    /// "Delete all analytics data": pending events, the store, insight dismissals/snoozes, the boost list.
    public static func deleteAll(_ p: Prefs = .shared, store: AnalyticsStore? = nil) {
        AnalyticsCollector.shared.discardPending()
        (store ?? AnalyticsStore.shared).deleteAll()
        for k in p.store.allEntries().keys where k.hasPrefix(AnalyticsInsights.PREF_DISMISS) || k.hasPrefix(AnalyticsInsights.PREF_SNOOZE) {
            p.remove(k)
        }
        AnalyticsBoost.clear()
    }
}

/// The write side of Analytics & Trends. Gates (checked on every call): the master switch, the field gate
/// (`onFieldStart(blocked:)`: nothing at all is recorded in a private field; blocked until the first field starts) and
/// word-level (without it the words, typo pairs and lookup terms are never even queued). Per-key methods do a flag
/// read and a few additions; everything else queues one event, flushed on a background queue 20 s after the first
/// pending event, at 96 pending, or when the keyboard hides. The queue is capped at 6000. Never throws.
/// `onKey`/`onBackspace`/`onFieldStart`/`onKeyboardHidden` are main-thread only (like the Android IME thread).
/// Kotlin source: AnalyticsCollector.kt.
public final class AnalyticsCollector {
    public static let FLUSH_DELAY_MS: Int64 = 20_000
    public static let PENDING_FLUSH = 96
    public static let QUEUE_CAP = 6_000
    public static let DRAIN_EVERY: Int64 = 60
    public static let LOOKUP_DEDUPE_MS: Int64 = 30_000
    public static let SESSION_GAP_MS: Int64 = 60_000
    /// Android `ctx.packageName`: sessions in Clackpad's own screens are not counted as an app.
    public static let OWN_PACKAGE = "xyz.mdhv.clackpad"
    private static let wordOk = DataText.regex("^[\\p{L}][\\p{L}\\p{M}'’-]{0,31}$")

    public static func validWord(_ w: String) -> Bool { DataText.matches(wordOk, w) }

    private enum Kind { case word, count, sample, test, session, adjust, fix, lookup }
    private struct Ev {
        let kind: Kind; let day: Int
        var a = "", b = "", c = ""
        var n: Int64 = 1, n2: Int64 = 0, n3: Int64 = 0
        var test: AnalyticsTestRow? = nil
    }

    nonisolated(unsafe) private static var _shared: AnalyticsCollector?
    private static let sharedLock = NSLock()
    public static var shared: AnalyticsCollector {
        get {
            sharedLock.lock(); defer { sharedLock.unlock() }
            if let s = _shared { return s }
            let s = AnalyticsCollector(store: { AnalyticsStore.shared }, prefs: { Prefs.shared })
            s.refreshConfig()
            _shared = s
            return s
        }
        set { sharedLock.lock(); _shared = newValue; sharedLock.unlock() }
    }

    private let store: () -> AnalyticsStore
    private let prefs: () -> Prefs
    private let clock: () -> Int64
    private let uptime: () -> Int64
    private let zone: () -> TimeZone
    private let autoFlush: Bool
    private let flushQueue = DispatchQueue(label: "clackpad-analytics", qos: .background)
    private let qlock = NSLock()
    private var queue: [Ev] = []
    private var timerArmed = false

    private var counts = false
    private var words = false
    private var blocked = true
    private var pkg = ""
    private var active = false
    private var configOverride: (Bool, Bool)?

    private let meter = WpmMath.Meter()
    private var keyTaps: Int64 = 0
    private var backs: Int64 = 0
    private var lastSessionPkg = ""
    private var lastSessionAt: Int64 = 0
    private var lastLookup: [String: Int64] = [:]

    public init(store: @escaping () -> AnalyticsStore, prefs: @escaping () -> Prefs = { .shared },
                clock: @escaping () -> Int64 = DataClock.nowMs,
                uptime: @escaping () -> Int64 = { Int64(ProcessInfo.processInfo.systemUptime * 1000) },
                zone: @escaping () -> TimeZone = { .current }, autoFlush: Bool = true) {
        self.store = store; self.prefs = prefs; self.clock = clock; self.uptime = uptime; self.zone = zone; self.autoFlush = autoFlush
    }

    private func recompute() { active = counts && !blocked }

    public func refreshConfig(discardPending wiped: Bool = false) {
        if let o = configOverride { counts = o.0; words = o.1 } else {
            let p = prefs()
            counts = AnalyticsSettings.isOn(p); words = AnalyticsSettings.wordLevel(p)
        }
        recompute()
        if !counts || wiped { discardPending() }
    }

    /// Test seam: pin the switches instead of reading preferences.
    func setConfigForTest(counts: Bool, words: Bool) {
        configOverride = (counts, words && counts)
        self.counts = counts; self.words = words && counts; recompute()
    }

    // MARK: field state

    /// A field got focus. [blocked] is `FieldInfo.isPrivate` (plus never-learn / incognito); [restarting] is the same field again.
    public func onFieldStart(pkg: String, blocked: Bool, restarting: Bool) {
        refreshConfig()
        drainMeter()
        self.blocked = blocked
        self.pkg = pkg
        recompute()
        if !active || restarting || DataChars.trim(pkg).isEmpty || pkg == AnalyticsCollector.OWN_PACKAGE { return }
        let now = uptime()
        if pkg != lastSessionPkg || now - lastSessionAt > AnalyticsCollector.SESSION_GAP_MS {
            lastSessionPkg = pkg; lastSessionAt = now
            enqueue(Ev(kind: .session, day: today(), c: pkg))
        }
    }

    public func onKeyboardHidden() {
        meter.finish()
        drainMeter()
        lastSessionPkg = ""
        flushAsync()
    }

    // MARK: key path

    public func onKey(nowUptimeMs: Int64) {
        if !active { return }
        meter.key(nowUptimeMs); keyTaps += 1
        if keyTaps + backs >= AnalyticsCollector.DRAIN_EVERY { drainMeter() }
    }

    public func onBackspace(nowUptimeMs: Int64) {
        if !active { return }
        meter.backspace(nowUptimeMs); backs += 1
        if keyTaps + backs >= AnalyticsCollector.DRAIN_EVERY { drainMeter() }
    }

    private func drainMeter() {
        let s = meter.drain()
        let k = keyTaps, b = backs
        keyTaps = 0; backs = 0
        if !active || (s.isEmpty && k == 0 && b == 0) { return }
        enqueue(Ev(kind: .sample, day: today(), a: String(k), b: String(b), n: s.chars, n2: s.activeMs, n3: s.bestWpm10))
    }

    // MARK: word-boundary rate

    public func wordTyped(word: String, lang: String) {
        if !active { return }
        enqueue(Ev(kind: .word, day: today(), a: word, b: lang, c: pkg, n: 1, n2: words && AnalyticsCollector.validWord(word) ? 1 : 0))
    }

    public func wordReverted(typed: String, fix: String) {
        if !active || !words { return }
        if AnalyticsCollector.validWord(typed) { enqueue(Ev(kind: .adjust, day: today(), a: typed, n: 1)) }
        if AnalyticsCollector.validWord(fix) { enqueue(Ev(kind: .adjust, day: today(), a: fix, n: -1)) }
    }

    public func spellingFix(typo: String, fix: String, reverted: Bool) {
        if !active { return }
        enqueue(Ev(kind: .fix, day: today(), a: typo, b: fix, n2: reverted ? 1 : 0,
                   n3: words && AnalyticsCollector.validWord(typo) && AnalyticsCollector.validWord(fix) ? 1 : 0))
    }

    /// PORT_GUIDE alias of `spellingFix(reverted: false)`.
    public func correctionApplied(typo: String, fix: String) { spellingFix(typo: typo, fix: fix, reverted: false) }
    /// PORT_GUIDE alias of `spellingFix(reverted: true)`.
    public func correctionReverted(typo: String, fix: String) { spellingFix(typo: typo, fix: fix, reverted: true) }

    public func suggestionTaken(word: String, typedPrefixLen: Int) {
        if !active { return }
        let saved = Int64(max(0, DataText.len(word) - typedPrefixLen))
        enqueue(Ev(kind: .count, day: today(), a: AnalyticsKeys.SUGG_TAPS, n: 1))
        if saved > 0 { enqueue(Ev(kind: .count, day: today(), a: AnalyticsKeys.SUGG_SAVED, n: saved)) }
    }

    /// A dictionary/thesaurus lookup or keyboard search. From the app ([fromApp]) only the master switch applies.
    public func lookup(term: String, kind: String, fromApp: Bool = false) {
        if !counts || (!fromApp && blocked) { return }
        let t = DataChars.trim(term).lowercased()
        if t.isEmpty { return }
        let now = uptime()
        qlock.lock()
        if let prev = lastLookup[t], now - prev < AnalyticsCollector.LOOKUP_DEDUPE_MS { qlock.unlock(); return }
        if lastLookup.count > 64 { lastLookup.removeAll() }
        lastLookup[t] = now
        qlock.unlock()
        enqueue(Ev(kind: .lookup, day: today(), a: DataText.take(t, 64), b: kind, n3: words && AnalyticsCollector.validWord(t) ? 1 : 0))
    }

    /// One use of something without text: gif, sticker, macro.
    public func used(key: String) {
        if !active { return }
        enqueue(Ev(kind: .count, day: today(), a: key, n: 1))
    }

    public func emoji(glyph: String) {
        if !active { return }
        enqueue(Ev(kind: .count, day: today(), a: AnalyticsKeys.EMOJI_N, n: 1))
        if words && !glyph.isEmpty && DataText.len(glyph) <= 16 { enqueue(Ev(kind: .count, day: today(), a: AnalyticsKeys.EMOJI, b: glyph, n: 1)) }
    }

    public func snippet(key: String) {
        if !active { return }
        enqueue(Ev(kind: .count, day: today(), a: AnalyticsKeys.SNIPPET_N, n: 1))
        if words && !key.isEmpty && DataText.len(key) <= 32 { enqueue(Ev(kind: .count, day: today(), a: AnalyticsKeys.SNIPPET, b: key.lowercased(), n: 1)) }
    }

    /// A speed-test or game result (the user's own action in the app: only the master switch applies).
    public func testResult(kind: String, wpm: Double, gross: Double, accuracy: Double, seconds: Double, extra: Int64 = 0) {
        if !counts { return }
        enqueue(Ev(kind: .test, day: today(), test: AnalyticsTestRow(ts: clock(), kind: kind, wpm: wpm, gross: gross, accuracy: accuracy, seconds: seconds, extra: extra)))
    }

    // MARK: queue and flush

    private func today() -> Int { AnalyticsStore.dayOf(clock(), tz: zone()) }

    private func enqueue(_ e: Ev) {
        qlock.lock()
        if queue.count >= AnalyticsCollector.QUEUE_CAP { qlock.unlock(); return }
        queue.append(e)
        let n = queue.count
        qlock.unlock()
        if !autoFlush { return }
        if n >= AnalyticsCollector.PENDING_FLUSH { flushAsync() } else { scheduleTimer() }
    }

    private func scheduleTimer() {
        qlock.lock()
        if timerArmed { qlock.unlock(); return }
        timerArmed = true
        qlock.unlock()
        flushQueue.asyncAfter(deadline: .now() + .milliseconds(Int(AnalyticsCollector.FLUSH_DELAY_MS))) { [weak self] in
            guard let self else { return }
            self.qlock.lock(); self.timerArmed = false; self.qlock.unlock()
            self.flushOnce()
        }
    }

    public func flushAsync() {
        if pendingCount() == 0 { return }
        flushQueue.async { [weak self] in self?.flushOnce() }
    }

    /// Flush and wait (tests, app going to background).
    public func flushBlocking() { flushQueue.sync { flushOnce() } }

    public func discardPending() {
        qlock.lock(); queue.removeAll(); qlock.unlock()
        meter.finish(); _ = meter.drain(); keyTaps = 0; backs = 0
    }

    public func pendingCount() -> Int { qlock.lock(); defer { qlock.unlock() }; return queue.count }

    private func flushOnce() {
        qlock.lock()
        let events = queue
        queue.removeAll()
        qlock.unlock()
        if events.isEmpty || !counts { return }
        let batch = AnalyticsBatch()
        for e in events { apply(batch, e) }
        if !batch.isEmpty {
            store().write(batch)
            AnalyticsBoost.onFlushed(prefs(), store: store())
        }
    }

    private func apply(_ b: AnalyticsBatch, _ e: Ev) {
        let day = e.day
        let own = AnalyticsCollector.OWN_PACKAGE
        switch e.kind {
        case .word:
            b.add(day, AnalyticsKeys.WORDS, "", e.n)
            if !e.b.isEmpty { b.add(day, AnalyticsKeys.LANG, e.b, e.n) }
            if !e.c.isEmpty && e.c != own { b.add(day, AnalyticsKeys.APP_WORDS, e.c, e.n) }
            if e.n2 == 1 && words { b.add(day, AnalyticsKeys.WORD, e.a, e.n) }
        case .adjust:
            if words { b.add(day, AnalyticsKeys.WORD, e.a, e.n) }
        case .count:
            if AnalyticsKeys.WORD_LEVEL.contains(e.a) && !words { return }
            b.add(day, e.a, e.b, e.n)
        case .sample:
            if e.n != 0 { b.add(day, AnalyticsKeys.TYPED_CHARS, "", e.n) }
            if e.n2 != 0 { b.add(day, AnalyticsKeys.ACTIVE_MS, "", e.n2) }
            if e.n3 != 0 { b.max(day, AnalyticsKeys.BEST_BURST, "", e.n3) }
            if let k = Int64(e.a), k > 0 { b.add(day, AnalyticsKeys.KEYS, "", k) }
            if let x = Int64(e.b), x > 0 { b.add(day, AnalyticsKeys.BACKSPACES, "", x) }
        case .session:
            b.add(day, AnalyticsKeys.SESSIONS, "", 1)
            if !e.c.isEmpty && e.c != own { b.add(day, AnalyticsKeys.APP_SESSIONS, e.c, 1) }
        case .fix:
            let rev = e.n2 == 1
            b.add(day, rev ? AnalyticsKeys.FIX_REV_N : AnalyticsKeys.FIX_AUTO_N, "", 1)
            if e.n3 == 1 && words {
                b.add(day, rev ? AnalyticsKeys.FIX_REV : AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair(e.a.lowercased(), e.b.lowercased()), 1)
            }
        case .lookup:
            b.add(day, AnalyticsKeys.LOOKUP_KIND, e.b, 1)
            if e.n3 == 1 && words { b.add(day, AnalyticsKeys.LOOKUP, e.a, 1) }
        case .test:
            if let t = e.test { b.test(t) }
        }
    }
}

/// Very common words hidden from the top-words list and never boosted. Kotlin source: AnalyticsBoost.kt (`CommonWords`).
public enum CommonWords {
    public static let SET: Set<String> = Set((
        "a an and are as at be but by can do for from had has have he her his i if in is it its me my no not of on or our " +
        "she so that the their them then there they this to up us was we were what when who will with you your im ill " +
        "dont cant just like get got go going know ok okay yes yeah oh u ur its it's i'm i'll don't can't that's what's " +
        "all been about would could should one out how why also too very more some than now").split(separator: " ").map(String.init))
    public static func isCommon(_ w: String) -> Bool { SET.contains(w) }
}

/// The user's frequent words for suggestions and the local AI hint, only with master + word-level + "use my words".
/// Kotlin source: AnalyticsBoost.kt.
public enum AnalyticsBoost {
    public static let TOP_N = 60
    public static let MIN_COUNT: Int64 = 5
    public static let HINT_WORDS = 20
    static let RELOAD_GAP_MS: Int64 = 60_000
    private static let lock = NSLock()
    nonisolated(unsafe) private static var enabled = false
    nonisolated(unsafe) private static var frequent: [String] = []
    nonisolated(unsafe) private static var loadedAt: Int64 = 0

    public static func isEnabled() -> Bool { lock.lock(); defer { lock.unlock() }; return enabled }

    public static func refreshConfig(_ p: Prefs = .shared, store: AnalyticsStore? = nil) {
        let on = AnalyticsSettings.useWords(p)
        lock.lock()
        enabled = on
        if !on { frequent = []; loadedAt = 0; lock.unlock(); return }
        let need = frequent.isEmpty && DataClock.nowMs() - loadedAt > RELOAD_GAP_MS
        lock.unlock()
        if need { reload(p, store: store) }
    }

    public static func onFlushed(_ p: Prefs, store: AnalyticsStore) {
        lock.lock()
        let go = enabled && DataClock.nowMs() - loadedAt >= RELOAD_GAP_MS
        lock.unlock()
        if go { reload(p, store: store) }
    }

    public static func reload(_ p: Prefs = .shared, store: AnalyticsStore? = nil) {
        guard AnalyticsSettings.useWords(p) else { lock.lock(); frequent = []; lock.unlock(); return }
        let words = pick((store ?? AnalyticsStore.shared).topWords(TOP_N * 3))
        lock.lock(); frequent = words; loadedAt = DataClock.nowMs(); lock.unlock()
    }

    static func pick(_ counts: [(String, Int64)]) -> [String] {
        Array(counts.lazy.filter { w, n in n >= MIN_COUNT && DataText.len(w) >= 3 && !CommonWords.isCommon(w) && AnalyticsCollector.validWord(w) }
            .map { $0.0 }.prefix(TOP_N))
    }

    public static func clear() { lock.lock(); frequent = []; loadedAt = 0; lock.unlock() }

    static func setForTest(_ on: Bool, _ words: [String]) { lock.lock(); enabled = on; frequent = on ? words : []; lock.unlock() }

    /// Frequent words that extend [prefix] (longer than it), at most [max].
    public static func matches(_ prefix: String, _ max: Int) -> [String] {
        lock.lock(); let on = enabled; let list = frequent; lock.unlock()
        if !on || prefix.isEmpty || max <= 0 || list.isEmpty { return [] }
        return Array(list.lazy.filter { DataText.len($0) > DataText.len(prefix) && DataChars.startsWith($0, prefix) }.prefix(max))
    }

    public static func topWords(_ n: Int) -> [String] {
        lock.lock(); defer { lock.unlock() }
        return enabled ? Array(frequent.prefix(n)) : []
    }

    public static func vocabularyHint() -> String {
        let ws = topWords(HINT_WORDS)
        if ws.isEmpty { return "" }
        return " The writer often uses these words; keep them spelled exactly as written: \(ws.joined(separator: ", "))."
    }
}
