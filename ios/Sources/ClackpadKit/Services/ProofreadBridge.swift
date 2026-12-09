#if canImport(UIKit)
import Foundation
import ClackpadCore

/// The "Fix typos" (Proofread) chip's two questions. Ports `HorizKeebService.doProofread` /
/// `probeProofread` (the VernacularGuard call sites), kept in one small file because it is the
/// only place the controller touches the typing agent's `VernacularGuard`.
///
/// The attested-pair predicate is `VernacularStore.isAttestedReduplication` over the learned-words
/// store (layer 2: a user's own "different different" survives, "the the" collapses). The store is
/// parsed once and cached until `invalidate()` (called on every prefs reload / field start).
enum ProofreadBridge {
    nonisolated(unsafe) private static var cached: OrderedJSONObject?

    static func invalidate() { cached = nil }

    private static func store() -> OrderedJSONObject {
        if let c = cached { return c }
        let s = VernacularStore.load(.vernacular())
        cached = s
        return s
    }

    private static func isAttestedPair(_ w: String) -> Bool {
        VernacularStore.isAttestedReduplication(store(), w)
    }

    /// Fixed text for `before`, or nil when nothing would change.
    static func fix(_ before: String, capitalise: Bool) -> String? {
        let out = VernacularGuard.deterministicProofread(before, isAttestedPair: isAttestedPair,
                                                         codeMode: false, capitalise: capitalise)
        return out == before ? nil : out
    }

    /// Whether the chip would change anything in what was just typed.
    static func wouldChange(_ recent: String, atFieldStart: Bool, capitalise: Bool) -> Bool {
        VernacularGuard.proofreadWouldChange(recent, atFieldStart: atFieldStart, isAttestedPair: isAttestedPair,
                                             codeMode: false, capitalise: capitalise)
    }
}
#endif
