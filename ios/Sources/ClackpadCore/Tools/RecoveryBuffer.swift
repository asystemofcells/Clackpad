import Foundation

/// Typed-content recovery ("put back text you typed and then deleted"). Ports the P8.1 block
/// of HorizKeebService.kt (authorship ledger, coalesced losses, memory-only entries with a
/// 60 s / 5 min expiry) and `RecoveryHelpers.kt` (card state, empty text).
///
/// THE IDEA (kept from Android): the buffer can only contain text this keyboard authored,
/// because its sole data source is the ledger fed by `noteAuthored`. Deletions report only
/// how MANY ledger characters died; the field is never read.
///
/// Wiring (keyboard controller): `noteAuthored(text)` for every character it commits by typing
/// (not pastes), `noteBackwardLoss(n)` when backspace / word-delete removes n characters,
/// `noteSelectionLoss(sel)` when a selection is deleted, `clearAuthored()` when the caret moves
/// externally or a paste happens, `captureFieldLeave()` when the field ends, and
/// `setScope(_:isPrivate:)` on every field start. Memory only; nothing is persisted.
public final class RecoveryBuffer {
    nonisolated(unsafe) public static var shared = RecoveryBuffer()

    public static let ledgerMax = 2000
    public static let maxEntries = 5
    public static let minDelete = 12
    public static let minLeave = 40
    public static let coalesceMs: Int64 = 1200

    public struct Item: Equatable, Sendable {
        public let id: String
        public let text: String
        public let at: Int64
        /// "delete" or "leave".
        public let kind: String
        let scope: String
    }

    private let lock = NSLock()
    private let now: () -> Int64
    private var authored = ""
    private var pending = ""
    private var pendingAt: Int64 = 0
    private var items: [Item] = []
    private var seq = 0
    private var scope = ""
    private var isPrivate = false
    /// Retention in ms; 0 = feature off (the default).
    public private(set) var ttlMs: Int64 = 0

    public init(now: @escaping () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }) { self.now = now }

    /// `recovery_window` pref: "60s" | "5m" | anything else = off (and off wipes).
    public static func ttl(_ setting: String) -> Int64 {
        switch setting { case "60s": return 60_000; case "5m": return 5 * 60_000; default: return 0 }
    }

    public func refresh(prefs: Prefs) {
        let t = RecoveryBuffer.ttl(prefs.string("recovery_window", "off"))
        lock.lock(); ttlMs = t; if t == 0 { wipeLocked() } else { purgeLocked() }; lock.unlock()
    }

    /// iOS has no host package; the controller may pass any per-field scope it can derive
    /// (empty string is fine: then every field shares one scope).
    public func setScope(_ s: String, isPrivate: Bool) {
        lock.lock(); defer { lock.unlock() }
        scope = s; self.isPrivate = isPrivate
    }

    private var armed: Bool { ttlMs != 0 && !isPrivate }

    public func noteAuthored(_ text: String) {
        lock.lock(); defer { lock.unlock() }
        guard !text.isEmpty, armed else { return }
        sealLocked()
        appendLocked(text)
    }

    /// A swipe-delete put `text` back: un-record it if it is the head of the open loss.
    public func noteRestored(_ text: String) {
        lock.lock(); defer { lock.unlock() }
        guard !text.isEmpty, armed else { return }
        if pending.count >= text.count && pending.hasPrefix(text) {
            pending.removeFirst(text.count)
            if pending.isEmpty { pendingAt = 0 }
        } else { sealLocked() }
        appendLocked(text)
    }

    public func noteBackwardLoss(_ n: Int) {
        lock.lock(); defer { lock.unlock() }
        guard n > 0, armed else { return }
        let k = min(n, authored.count)
        if k > 0 {
            let lost = String(authored.suffix(k))
            authored.removeLast(k)
            recordLossLocked(lost)
        }
    }

    public func noteWholeLedgerLost() { noteBackwardLoss(Int.max) }

    /// Captured only if `sel` is exactly a suffix of the ledger; anything else drops the ledger.
    public func noteSelectionLoss(_ sel: String) {
        lock.lock(); defer { lock.unlock() }
        guard !sel.isEmpty, armed else { return }
        if authored.hasSuffix(sel) {
            authored.removeLast(sel.count)
            recordLossLocked(sel)
        } else {
            sealLocked(); authored = ""
        }
    }

    /// Provenance lost (external caret move, paste, new field). Always allowed.
    public func clearAuthored() {
        lock.lock(); defer { lock.unlock() }
        sealLocked(); authored = ""
    }

    public func captureFieldLeave() {
        lock.lock(); defer { lock.unlock() }
        sealLocked()
        if ttlMs != 0 && !isPrivate && authored.count >= RecoveryBuffer.minLeave { pushLocked(authored, kind: "leave") }
        authored = ""
        purgeLocked()
    }

    /// Entries for the current scope, newest first (seals the open window first).
    public func list() -> [Item] {
        lock.lock(); defer { lock.unlock() }
        if isPrivate || ttlMs == 0 { return [] }
        sealLocked(); purgeLocked()
        return items.filter { $0.scope == scope }
    }

    public func delete(id: String) { lock.lock(); items.removeAll { $0.id == id }; lock.unlock() }
    public func wipe() { lock.lock(); wipeLocked(); lock.unlock() }

    // MARK: internals

    private func wipeLocked() { authored = ""; pending = ""; pendingAt = 0; items.removeAll() }

    private func appendLocked(_ t: String) {
        authored += t
        if authored.count > RecoveryBuffer.ledgerMax { authored.removeFirst(authored.count - RecoveryBuffer.ledgerMax) }
    }

    private func recordLossLocked(_ t: String) {
        let n = now()
        if !pending.isEmpty && n - pendingAt > RecoveryBuffer.coalesceMs { sealLocked() }
        pending = t + pending
        if pending.count > RecoveryBuffer.ledgerMax { pending.removeFirst(pending.count - RecoveryBuffer.ledgerMax) }
        pendingAt = n
    }

    private func sealLocked() {
        if pending.isEmpty { pendingAt = 0; return }
        let t = pending
        pending = ""; pendingAt = 0
        if t.count >= RecoveryBuffer.minDelete { pushLocked(t, kind: "delete") }
    }

    private func pushLocked(_ text: String, kind: String) {
        if ttlMs == 0 || isPrivate || text.isEmpty { return }
        let t = text.count > RecoveryBuffer.ledgerMax ? String(text.suffix(RecoveryBuffer.ledgerMax)) : text
        purgeLocked()
        seq += 1
        items.insert(Item(id: "r\(now())-\(seq)", text: t, at: now(), kind: kind, scope: scope), at: 0)
        if items.count > RecoveryBuffer.maxEntries { items.removeLast(items.count - RecoveryBuffer.maxEntries) }
    }

    private func purgeLocked() {
        if ttlMs <= 0 { items.removeAll(); return }
        let cutoff = now() - ttlMs
        items.removeAll { $0.at < cutoff }
    }

    // MARK: RecoveryHelpers.kt

    public struct CardState: Equatable, Sendable { public let masked: Bool; public let body: String; public let foot: String; public let label: String }

    public static func cardState(_ item: Item, revealed: Set<String>) -> CardState {
        let masked = !revealed.contains(item.id)
        return CardState(masked: masked, body: masked ? "••••••••••" : item.text,
                         foot: masked ? "tap to reveal · swipe up restores" : "up restores · down deletes",
                         label: masked ? "hidden recovered text, tap to reveal" : "restore text: " + String(item.text.prefix(60)))
    }

    public static func emptyText(_ window: String) -> String {
        "Nothing to recover. Text you type here and then delete shows up for " + (window == "5m" ? "5 minutes" : "60 seconds") + "."
    }

    public static func enabled(_ window: String) -> Bool { window == "60s" || window == "5m" }
}
