import Foundation

/// The App Group shared by the container app and the keyboard extension, and the
/// on-disk layout inside it. Every persistent store (notes, vernacular, analytics,
/// clipboard history, GIFs, stickers, macros, extensions, wordbook) lives under
/// `AppGroup.directory(_:)` so the app and the keyboard see the same files.
///
/// Apple rule: a keyboard extension only gets the shared container when the user turned
/// on Full Access. Without it `containerURL` is nil in the extension; stores must then
/// fall back to `AppGroup.fallbackRoot` (the extension's own sandbox, invisible to the app)
/// and the app shows what needs Full Access.
public enum AppGroup {
    /// Must match the `com.apple.security.application-groups` entitlement of both targets
    /// (ios/project.yml sets it from CLACKPAD_APP_GROUP).
    public static let identifier = "group.com.asoc.clackpad"

    /// Overridable root for tests (set to a temp directory).
    nonisolated(unsafe) public static var rootOverride: URL?

    public static var sharedContainer: URL? {
        #if os(Linux)
        return nil
        #else
        return FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: identifier)
        #endif
    }

    public static var fallbackRoot: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("Clackpad", isDirectory: true)
    }

    /// The root every store uses.
    public static var root: URL { rootOverride ?? sharedContainer ?? fallbackRoot }

    /// Whether the shared container is reachable (false in the extension without Full Access).
    public static var isShared: Bool { rootOverride != nil || sharedContainer != nil }

    public enum Area: String, CaseIterable {
        case notes, vernacular, analytics, clips, gifs, stickers, macros, extensions,
             wordbook, themes, crashes, snippets, models, sounds, corrections, cache
    }

    /// `root/<area>/`, created on first use.
    public static func directory(_ area: Area) -> URL {
        let url = root.appendingPathComponent(area.rawValue, isDirectory: true)
        try? FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    /// The preference store to use for this process.
    public static func prefStore() -> PrefStore {
        if rootOverride == nil, let d = UserDefaults(suiteName: identifier), sharedContainer != nil {
            return UserDefaultsPrefStore(d)
        }
        return UserDefaultsPrefStore(.standard)
    }
}
