#if canImport(UIKit)
import Foundation
import ClackpadCore

/// The controller's analytics hooks: ports `HorizKeebService.analyticsKey / analyticsBackspace /
/// analyticsSafe` and the `AnalyticsCollector.onFieldStart / onKeyboardHidden` call sites, and is
/// the typing engine's `TypingAnalytics` sink (`NativeTypingEngine.analytics`).
///
/// This is the ONLY file that calls the data agent's `AnalyticsCollector`, so a signature change
/// there is fixed here. Privacy: nothing is forwarded while the field is private
/// (`JotCapture.blocked`'s iOS equivalent is `FieldInfo.isPrivate`) or while the master switch
/// (`analytics_on`, default off, mirroring `AnalyticsSettings.KEY_ON`) is off.
final class AnalyticsHooks: TypingAnalytics {
    static let shared = AnalyticsHooks()

    /// iOS keyboards cannot learn the host app; the collector still needs a non-empty "package"
    /// to count sessions, so every host is one anonymous bucket.
    static let anonymousHost = "ios.host"

    private var on = false
    private var blocked = true

    private var active: Bool { on && !blocked }

    private static func uptimeMs() -> Int64 { Int64(ProcessInfo.processInfo.systemUptime * 1000) }

    func fieldStart(_ f: FieldInfo, prefs: Prefs, restarting: Bool = false) {
        on = prefs.bool("analytics_on", false)
        blocked = f.isPrivate
        guard on else { return }
        AnalyticsCollector.shared.onFieldStart(pkg: Self.anonymousHost, blocked: blocked, restarting: restarting)
    }

    func keyboardShown(field: FieldInfo, prefs: Prefs) {
        on = prefs.bool("analytics_on", false)
        blocked = field.isPrivate
    }

    func keyboardHidden() {
        guard on else { return }
        AnalyticsCollector.shared.onKeyboardHidden()
    }

    func key(field: FieldInfo) {
        guard active, !field.isPrivate else { return }
        AnalyticsCollector.shared.onKey(nowUptimeMs: Self.uptimeMs())
    }

    func backspace(field: FieldInfo) {
        guard active, !field.isPrivate else { return }
        AnalyticsCollector.shared.onBackspace(nowUptimeMs: Self.uptimeMs())
    }

    func used(_ key: String) {
        guard active else { return }
        AnalyticsCollector.shared.used(key: key)
    }

    // MARK: TypingAnalytics

    func wordTyped(_ word: String, lang: String) {
        guard active else { return }
        AnalyticsCollector.shared.wordTyped(word: word, lang: lang)
    }

    func spellingFix(from: String, to: String, reverted: Bool) {
        guard active else { return }
        AnalyticsCollector.shared.spellingFix(typo: from, fix: to, reverted: reverted)
    }

    func wordReverted(from: String, to: String) {
        guard active else { return }
        AnalyticsCollector.shared.wordReverted(typed: from, fix: to)
    }

    func suggestionTaken(_ word: String, typedPrefixLen: Int) {
        guard active else { return }
        AnalyticsCollector.shared.suggestionTaken(word: word, typedPrefixLen: typedPrefixLen)
    }

    func snippet(_ key: String) {
        guard active else { return }
        AnalyticsCollector.shared.snippet(key: key)
    }
}
#endif
