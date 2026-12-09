import Foundation

/// Whether Clackpad Pro is unlocked. The container app's StoreKit code writes the
/// `pro_unlocked` pref (Android: BillingManager.kt writes the same key); the keyboard
/// only ever reads it. Swift twin of the `p.getBoolean("pro_unlocked", false)` checks
/// scattered through HorizKeebService.kt.
public enum ProStatus {
    /// Test seam: when set, wins over the pref.
    nonisolated(unsafe) public static var overrideForTests: Bool?

    public static var isUnlocked: Bool { isUnlocked(Prefs.shared) }

    public static func isUnlocked(_ prefs: Prefs) -> Bool {
        overrideForTests ?? prefs.bool("pro_unlocked", false)
    }
}
