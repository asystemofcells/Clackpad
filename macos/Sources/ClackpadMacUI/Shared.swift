import AppKit
import ClackpadCore
import ClackpadMacCore

/// Bundle ids and version, from Info.plist (written there by scripts/build.sh out of Config/identifiers.conf).
public enum Identifiers {
    private static func value(_ key: String) -> String { Bundle.main.object(forInfoDictionaryKey: key) as? String ?? "" }
    public static var app: String { value("ClackpadAppID") }
    public static var input: String { value("ClackpadInputID") }
    public static var inputMode: String { value("ClackpadInputModeID") }
    public static var shared: String { value("ClackpadSharedID") }
    public static var version: String { value("CFBundleShortVersionString") }
    public static var build: String { value("CFBundleVersion") }
}

/// What the settings app and the input method share: one folder and one set of preferences, both only on this Mac.
/// Neither process is sandboxed (macOS runs input methods from the Input Methods folder), so no App Group is needed.
public enum Shared {
    public static var folder: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Clackpad", isDirectory: true)
    }
    private static var changed: Notification.Name { Notification.Name(Identifiers.shared + ".changed") }
    private static var observers: [NSObjectProtocol] = []

    /// Call once at launch, before anything reads a setting or a word list.
    public static func start(prefs: PrefStore? = nil, folder: URL? = nil) {
        AppGroup.rootOverride = folder ?? Shared.folder
        if let prefs {
            Prefs.shared = Prefs(store: prefs)
        } else if let d = UserDefaults(suiteName: Identifiers.shared) {
            Prefs.shared = Prefs(store: UserDefaultsPrefStore(d))
        }
        ClipStore.shared = ClipStore(directory: AppGroup.directory(.clips))
    }

    public enum Change: String { case settings, learnedWords, clipboard }

    /// Tells the other process that something it holds in memory changed.
    public static func post(_ c: Change) {
        CFPreferencesAppSynchronize(Identifiers.shared as CFString)
        DistributedNotificationCenter.default().postNotificationName(changed, object: String(getpid()), userInfo: ["what": c.rawValue], deliverImmediately: true)
    }

    /// Changes made by the other process.
    public static func onChange(_ f: @escaping (Change) -> Void) {
        observers.append(DistributedNotificationCenter.default().addObserver(forName: changed, object: nil, queue: .main) { n in
            guard n.object as? String != String(getpid()), let what = (n.userInfo?["what"] as? String).flatMap(Change.init(rawValue:)) else { return }
            CFPreferencesAppSynchronize(Identifiers.shared as CFString)
            f(what)
        })
        // Settings changed here reach the other side.
        observers.append(NotificationCenter.default.addObserver(forName: Prefs.didChange, object: nil, queue: .main) { _ in post(.settings) })
    }
}

public extension ClipboardRecorder.Source {
    static func system(_ pb: NSPasteboard = .general) -> ClipboardRecorder.Source {
        .init(changeCount: { pb.changeCount },
              types: { (pb.types ?? []).map(\.rawValue) },
              origin: { pb.types?.contains(NSPasteboard.PasteboardType("org.nspasteboard.source")) == true ? pb.string(forType: NSPasteboard.PasteboardType("org.nspasteboard.source")) : nil },
              string: { pb.string(forType: .string) })
    }
}

/// Whether macOS lets this process read the clipboard without asking (macOS 15.4 and later can refuse).
public enum ClipboardAccess {
    public static var isDenied: Bool {
        if #available(macOS 15.4, *) { return NSPasteboard.general.accessBehavior == .alwaysDeny }
        return false
    }
}
