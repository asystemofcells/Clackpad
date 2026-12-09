import Foundation

/// One clipboard-history entry. Same JSON shape as Android's `clip_history`
/// (`{"id","text","at","sensitive","pinned"}`, HorizKeebService.kt `saveClipHistory`).
public struct ClipItem: Codable, Equatable, Sendable {
    public var id: String
    public var text: String
    /// Capture time, epoch milliseconds.
    public var at: Int64
    public var sensitive: Bool
    public var pinned: Bool
    public init(id: String, text: String, at: Int64, sensitive: Bool, pinned: Bool = false) {
        self.id = id; self.text = text; self.at = at; self.sensitive = sensitive; self.pinned = pinned
    }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        text = try c.decode(String.self, forKey: .text)
        id = (try? c.decode(String.self, forKey: .id)) ?? ""
        at = (try? c.decode(Int64.self, forKey: .at)) ?? 0
        sensitive = (try? c.decode(Bool.self, forKey: .sensitive)) ?? false
        pinned = (try? c.decode(Bool.self, forKey: .pinned)) ?? false
    }
}

/// On-device clipboard history. Ports HorizKeebService.kt's clip block (`pushClip`,
/// `purgeExpiredClips`, `doClipPin`, `doClipDelete`, `doClipClear`, `loadClipHistory`).
///
/// iOS: there is no clipboard-change listener for a keyboard. The keyboard controller calls
/// `record(text:)` when it notices `UIPasteboard.changeCount` moved (Full Access only), and
/// the container app may do the same while it is in front. Persisted as JSON at
/// `AppGroup.directory(.clips)/history.json`, so the app and the keyboard share it.
public final class ClipStore {
    public static let maxItems = 20

    nonisolated(unsafe) public static var shared = ClipStore(directory: AppGroup.directory(.clips))

    public let fileURL: URL
    private let prefs: () -> Prefs
    private let now: () -> Int64
    private let lock = NSLock()
    private var items: [ClipItem] = []
    private var loaded = false
    private var seq: Int64 = 0

    public init(directory: URL, prefs: @escaping () -> Prefs = { Prefs.shared },
                now: @escaping () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }) {
        self.fileURL = directory.appendingPathComponent("history.json")
        self.prefs = prefs
        self.now = now
    }

    private func nextId() -> String { seq += 1; return "\(now())-\(seq)" }

    /// `clipExpiryMillis()`: "off" -> nil; "1h"; "7d"; anything else (incl. "24h") -> 24 h.
    public static func expiryMillis(_ setting: String) -> Int64? {
        switch setting {
        case "off": return nil
        case "1h": return 60 * 60_000
        case "7d": return 7 * 24 * 60 * 60_000
        default: return 24 * 60 * 60_000
        }
    }

    // MARK: public API

    /// Capture copied text (`pushClip`). Trims, skips empty, dedupes by text (carrying the
    /// pinned flag forward), newest first, capped at 20. Nothing is captured when `isPrivate`.
    public func record(text: String, isPrivate: Bool = false) {
        if isPrivate { return }
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.isEmpty { return }
        locked {
            purgeLocked()
            let wasPinned = items.first { $0.text == t }?.pinned ?? false
            items.removeAll { $0.text == t }
            items.insert(ClipItem(id: nextId(), text: t, at: now(), sensitive: ClipSensitivity.isSensitive(t), pinned: wasPinned), at: 0)
            if items.count > ClipStore.maxItems { items.removeLast(items.count - ClipStore.maxItems) }
            saveLocked()
        }
    }

    /// History newest first, expired unpinned entries purged first (`clipHistory()`).
    public func list() -> [ClipItem] { locked { purgeLocked(); return items } }

    /// Pin/unpin by id. Pinning a sensitive clip is refused unless the panel has revealed it.
    public func pin(id: String, pinned: Bool, revealed: Bool = true) {
        locked {
            guard let i = items.firstIndex(where: { $0.id == id }) else { return }
            if pinned && items[i].sensitive && !revealed { return }
            items[i].pinned = pinned
            saveLocked()
        }
    }

    public func delete(id: String) { locked { items.removeAll { $0.id == id }; saveLocked() } }

    /// Wipes everything, pinned included.
    public func clear() { locked { items.removeAll(); saveLocked() } }

    /// Re-read the file (the other process may have written it).
    public func reload() { locked { loaded = false; loadLocked() } }

    // MARK: internals

    private func locked<T>(_ body: () -> T) -> T {
        lock.lock(); defer { lock.unlock() }
        if !loaded { loadLocked() }
        return body()
    }

    private func loadLocked() {
        loaded = true
        items = []
        guard let data = try? Data(contentsOf: fileURL), !data.isEmpty else { return }
        if let parsed = try? JSONDecoder().decode([Lenient<ClipItem>].self, from: data) {
            items = parsed.compactMap { $0.value }.filter { !$0.text.isEmpty }.prefix(ClipStore.maxItems).map {
                var c = $0
                if c.id.isEmpty { c.id = nextId() }
                return c
            }
        }
    }

    private func saveLocked() {
        guard let data = try? JSONEncoder().encode(items) else { return }
        try? FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: fileURL, options: [.atomic])
    }

    private func purgeLocked() {
        guard let ttl = ClipStore.expiryMillis(prefs().string("clip_expiry", "24h")) else { return }
        let cutoff = now() - ttl
        let before = items.count
        items.removeAll { !$0.pinned && $0.at < cutoff }
        if items.count != before { saveLocked() }
    }
}

/// "Does this clipboard text look like a secret?" Ports `ClipSensitivity.kt` exactly:
/// Luhn-valid card numbers, bare 4-8 digit OTPs, long high-entropy tokens.
public enum ClipSensitivity {
    static func luhnValid(_ digits: [Int]) -> Bool {
        if digits.isEmpty { return false }
        var sum = 0, alt = false
        for d in digits.reversed() {
            var n = d
            if alt { n *= 2; if n > 9 { n -= 9 } }
            sum += n; alt.toggle()
        }
        return sum % 10 == 0
    }

    private static func isAsciiDigit(_ c: Character) -> Bool { c >= "0" && c <= "9" }

    static func looksLikeCardNumber(_ t: String) -> Bool {
        guard let f = t.first, let l = t.last, isAsciiDigit(f), isAsciiDigit(l) else { return false }
        guard t.allSatisfy({ isAsciiDigit($0) || $0 == " " || $0 == "-" }) else { return false }
        let digits = t.filter(isAsciiDigit).compactMap { Int(String($0)) }
        guard (13...19).contains(digits.count) else { return false }
        return luhnValid(digits)
    }

    static func looksLikeOtp(_ t: String) -> Bool { (4...8).contains(t.count) && t.allSatisfy(isAsciiDigit) }

    static func looksLikeToken(_ t: String) -> Bool {
        if t.count <= 20 { return false }
        if t.contains(where: { $0.isWhitespace }) { return false }
        let lower = t.lowercased()
        if lower.hasPrefix("http://") || lower.hasPrefix("https://") || lower.hasPrefix("www.") { return false }
        let hasUpper = t.contains { $0.isUppercase }, hasLower = t.contains { $0.isLowercase }
        let hasDigit = t.contains { $0.isNumber }
        if [hasUpper, hasLower, hasDigit].filter({ $0 }).count < 2 { return false }
        let allowed = Set("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/_.=-")
        return t.allSatisfy { allowed.contains($0) }
    }

    public static func isSensitive(_ text: String) -> Bool {
        if text.isEmpty { return false }
        return looksLikeCardNumber(text) || looksLikeOtp(text) || looksLikeToken(text)
    }
}

/// Clipboard tab data shaping and coverflow geometry. Ports `ClipFlowMath.kt` (design units).
public enum ClipFlowMath {
    // MARK: categories / filters

    /// `classifyClip`: "link" | "email" | "number" | "text".
    public static func classify(_ text: String) -> String {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.isEmpty { return "text" }
        if matches(t, "^(https?://|www\\.)\\S+$", caseInsensitive: true) { return "link" }
        if matches(t, "^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$") { return "email" }
        if matches(t, "^[+]?[0-9()\\-.\\s]+$") && t.contains(where: { $0.isASCII && $0.isNumber }) { return "number" }
        return "text"
    }

    private static func matches(_ s: String, _ pattern: String, caseInsensitive: Bool = false) -> Bool {
        guard let re = try? NSRegularExpression(pattern: pattern, options: caseInsensitive ? [.caseInsensitive] : []) else { return false }
        let r = NSRange(s.startIndex..., in: s)
        guard let m = re.firstMatch(in: s, options: [.anchored], range: r) else { return false }
        return m.range == r
    }

    public static let categories: [(id: String, label: String)] = [
        ("all", "All"), ("link", "Link"), ("number", "Number"), ("email", "Email"), ("text", "Text"),
    ]

    /// Pinned first, stable within each group.
    public static func sortPinnedFirst(_ clips: [ClipItem]) -> [ClipItem] {
        clips.filter { $0.pinned } + clips.filter { !$0.pinned }
    }
    public static func filter(_ clips: [ClipItem], category: String) -> [ClipItem] {
        category == "all" ? clips : clips.filter { classify($0.text) == category }
    }
    public static func filter(_ clips: [ClipItem], search: String) -> [ClipItem] {
        search.isEmpty ? clips : clips.filter { $0.text.lowercased().contains(search.lowercased()) }
    }

    /// Empty-state tips (renderClipTab SAMPLES), adapted: "copy in any app" needs Full Access on iOS.
    public static let samples: [(title: String, tip: String)] = [
        ("How it works", "Copy text in any app and it lands here automatically, newest first."),
        ("Paste", "Tap a card, or swipe it up, to drop that text into what you're typing."),
        ("Tidy up", "Swipe a card down to forget it. Everything stays on your device."),
        ("Stay hidden", "Card numbers, one-time codes and long token-looking pastes show as •••• until you tap to reveal them. Nothing is captured at all while a password field is focused."),
        ("Find fast", "Search the box above, filter by Link / Number / Email / Text, or tap the pin to keep a card forever (once it's not hidden)."),
    ]
    public static let samplesCompact: [String: String] = [
        "How it works": "Copy text in any app: it lands here, newest first.",
        "Paste": "Tap a card, or swipe it up, to paste it.",
        "Tidy up": "Swipe a card down to forget it.",
        "Stay hidden": "Card numbers and codes show as •••• until you tap.",
        "Find fast": "Filter with the tabs, or pin a card to keep it.",
    ]

    public static let mask = "••••••••"

    // MARK: coverflow geometry (design units)

    public static let cardW: Double = 642
    public static let cardHeightFrac: Double = 0.88
    public static let falloff: Double = 0.886
    public static let minScale: Double = 0.34
    public static let visibleSlots: Double = 2
    public static let pitch: Double = 337
    public static let sidePitch: Double = 196

    public static func cardOffset(_ signedSlots: Double) -> Double {
        let t = abs(signedSlots)
        let mag = t <= 1 ? t * pitch : pitch + (t - 1) * sidePitch
        return signedSlots < 0 ? -mag : mag
    }

    /// JS `Math.round` (half toward +inf) of non-negative values.
    public static func centerPad(_ flowWidth: Double) -> Double { max(24, ((flowWidth - pitch) / 2).rounded(.toNearestOrAwayFromZero)) }

    public struct CardFrame: Equatable, Sendable {
        public let index: Int
        public let centerX: Double
        public let width: Double
        public let height: Double
        public let opacity: Double
        public let distance: Double
        public let isCenter: Bool
    }

    public static func cardFrames(count: Int, flowWidth: Double, flowHeight: Double, scrollLeft: Double) -> [CardFrame] {
        guard count > 0 else { return [] }
        let pad = centerPad(flowWidth)
        let vc = scrollLeft + flowWidth / 2
        var centerIndex = 0, best = Double.greatestFiniteMagnitude
        var signed = [Double](repeating: 0, count: count)
        for i in 0..<count {
            let slotCenter = pad + Double(i) * pitch + pitch / 2
            signed[i] = (slotCenter - vc) / pitch
            let d = abs(slotCenter - vc)
            if d < best { best = d; centerIndex = i }
        }
        let baseH = flowHeight * cardHeightFrac
        return (0..<count).map { i in
            let dist = abs(signed[i])
            let scale = max(minScale, pow(falloff, dist))
            return CardFrame(index: i, centerX: flowWidth / 2 + cardOffset(signed[i]), width: cardW * scale,
                             height: baseH * scale, opacity: min(1, max(0, 1 - (dist - visibleSlots))),
                             distance: dist, isCenter: i == centerIndex)
        }
    }

    public static func scrollLeftForCentered(index: Int, flowWidth: Double) -> Double {
        centerPad(flowWidth) + Double(index) * pitch + pitch / 2 - flowWidth / 2
    }

    public static func shouldLoop(_ setLen: Int) -> Bool { setLen > 1 }
    public static func renderCount(_ setLen: Int) -> Int { shouldLoop(setLen) ? setLen * 3 : setLen }
    public static func startIndex(_ setLen: Int) -> Int { shouldLoop(setLen) ? setLen : 0 }

    public static func wrappedScrollLeft(_ scrollLeft: Double, flowWidth: Double, setLen: Int) -> Double {
        guard shouldLoop(setLen) else { return scrollLeft }
        let oneSet = Double(setLen) * pitch
        let pad = centerPad(flowWidth)
        let midStart = pad + Double(setLen) * pitch
        let midEnd = pad + Double(2 * setLen) * pitch
        let center = scrollLeft + flowWidth / 2
        if center < midStart { return scrollLeft + oneSet }
        if center > midEnd { return scrollLeft - oneSet }
        return scrollLeft
    }

    /// The index the viewport centre is on (nearest slot), for a given scroll.
    public static func centeredIndex(count: Int, flowWidth: Double, scrollLeft: Double) -> Int {
        guard count > 0 else { return 0 }
        let pad = centerPad(flowWidth)
        let i = ((scrollLeft + flowWidth / 2 - pad - pitch / 2) / pitch).rounded()
        return min(count - 1, max(0, Int(i)))
    }
}

/// Decodes one array element, yielding nil instead of failing the whole array
/// (Android's "skip the bad entry, keep the rest").
struct Lenient<T: Decodable>: Decodable {
    let value: T?
    init(from decoder: Decoder) throws { value = try? T(from: decoder) }
}
