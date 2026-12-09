#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Clipboard history capture. Port of HorizKeebService.registerClipListener / pushClip.
/// Android gets a callback for every copy on the device; iOS keyboards get none, and may
/// only read `UIPasteboard` with Full Access. So while the keyboard is on screen this
/// polls `changeCount` (reading it shows no paste prompt) and reads the string once per
/// real change, recording it in `ClipStore` (which classifies sensitivity, dedupes,
/// expires). Copies made while the keyboard was hidden are picked up when it next appears
/// (only the latest one). Nothing is recorded while the focused field is private.
public final class PasteboardWatcher {
    public var hasFullAccess = false
    public var isPrivateField: () -> Bool = { false }
    private var lastChange = -1
    private var timer: Timer?

    public init() {}

    public func start() {
        guard hasFullAccess else { return }
        check()
        timer?.invalidate()
        let t = Timer(timeInterval: 1.0, repeats: true) { [weak self] _ in self?.check() }
        RunLoop.main.add(t, forMode: .common)
        timer = t
    }

    public func stop() { timer?.invalidate(); timer = nil }

    /// Our own writes: record directly and mark the change as seen (no read needed).
    public func noteOwnCopy(_ text: String?) {
        lastChange = UIPasteboard.general.changeCount
        if let text, !isPrivateField() { ClipStore.shared.record(text: text) }
    }

    func check() {
        guard hasFullAccess else { return }
        let pb = UIPasteboard.general
        let c = pb.changeCount
        guard c != lastChange else { return }
        lastChange = c
        guard pb.hasStrings, let s = pb.string else { return }
        ClipStore.shared.record(text: s, isPrivate: isPrivateField())
    }
}

/// Battery level / charging for the caps bar (`caps_mode == "battery"`). Port of
/// HorizKeebService.pushBattery (ACTION_BATTERY_CHANGED sticky intent).
public final class BatteryMonitor {
    public var onChange: ((Double, Bool) -> Void)?
    private var tokens: [NSObjectProtocol] = []
    public init() {}

    public func start() {
        let d = UIDevice.current
        d.isBatteryMonitoringEnabled = true
        if tokens.isEmpty {
            let nc = NotificationCenter.default
            for n in [UIDevice.batteryLevelDidChangeNotification, UIDevice.batteryStateDidChangeNotification] {
                tokens.append(nc.addObserver(forName: n, object: nil, queue: .main) { [weak self] _ in self?.push() })
            }
        }
        push()
    }

    public func stop() {
        tokens.forEach { NotificationCenter.default.removeObserver($0) }
        tokens.removeAll()
        UIDevice.current.isBatteryMonitoringEnabled = false
    }

    public var level: Double { Double(UIDevice.current.batteryLevel) }   // -1 unknown
    public var charging: Bool { [.charging, .full].contains(UIDevice.current.batteryState) }

    private func push() { onChange?(level, charging) }
}
#endif
