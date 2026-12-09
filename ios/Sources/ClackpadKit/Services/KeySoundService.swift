#if canImport(UIKit)
import UIKit
import AudioToolbox
import ClackpadCore

/// Key click sounds. Port of HorizKeebService.playKeySound / ensureSoundPool.
/// - "system": `UIDevice.playInputClick()`, which needs the input view to adopt
///   `UIInputViewAudioFeedback` (ClackpadInputView does) and honours the user's
///   Settings > Sounds > Keyboard Clicks switch. Works without Full Access.
/// - "clack" / "thock" / "tick" / "click" / "type" / "soft": the Android `snd_<name>.wav`
///   files when the target bundles them (`Resources.shared`), else a synthesized click
///   (`KeySoundSynth`), played as a system sound. System sounds from a keyboard need Full
///   Access (Apple rule), so without it these fall back to the input click.
/// - "custom" (Pro): `key_sound_custom`, a file in `AppGroup.directory(.sounds)`.
public final class KeySoundService {
    public var hasFullAccess = false
    private var ids: [String: SystemSoundID] = [:]
    private var customPath: String?
    private var customId: SystemSoundID = 0
    private let resources: Resources

    public init(resources: Resources = .shared) { self.resources = resources }

    public func play(_ choice: String, prefs: Prefs) {
        if choice == "system" || !hasFullAccess { UIDevice.current.playInputClick(); return }
        if choice == "custom" {
            let id = customSound(prefs)
            if id != 0 { AudioServicesPlaySystemSound(id) } else { UIDevice.current.playInputClick() }
            return
        }
        let id = builtIn(choice)
        if id != 0 { AudioServicesPlaySystemSound(id) }
    }

    private func builtIn(_ name: String) -> SystemSoundID {
        if let id = ids[name] { return id }
        var url: URL? = nil
        let bundled = "snd_\(name).wav"
        if resources.exists(bundled) { url = resources.url(bundled) }
        else if KeySoundSynth.styles.contains(name) {
            let f = FileManager.default.temporaryDirectory.appendingPathComponent("clackpad_\(name).wav")
            if !FileManager.default.fileExists(atPath: f.path) {
                try? KeySoundSynth.wav(style: name).write(to: f)
            }
            url = f
        }
        var id: SystemSoundID = 0
        if let u = url { AudioServicesCreateSystemSoundID(u as CFURL, &id) }
        ids[name] = id
        return id
    }

    private func customSound(_ prefs: Prefs) -> SystemSoundID {
        let raw = prefs.optionalString("key_sound_custom")
        if raw == customPath { return customId }
        customPath = raw
        if customId != 0 { AudioServicesDisposeSystemSoundID(customId); customId = 0 }
        guard let raw, !raw.isEmpty else { return 0 }
        var url = URL(fileURLWithPath: raw)
        if !FileManager.default.fileExists(atPath: url.path) {
            url = AppGroup.directory(.sounds).appendingPathComponent(url.lastPathComponent)
        }
        guard FileManager.default.fileExists(atPath: url.path) else { return 0 }
        AudioServicesCreateSystemSoundID(url as CFURL, &customId)
        return customId
    }

    /// Memory warning / teardown.
    public func releaseAll() {
        for id in ids.values where id != 0 { AudioServicesDisposeSystemSoundID(id) }
        ids.removeAll()
        if customId != 0 { AudioServicesDisposeSystemSoundID(customId); customId = 0 }
        customPath = nil
    }
}
#endif
