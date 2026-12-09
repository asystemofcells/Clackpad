#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Typing haptics. Port of Haptics.kt (styles auto / click / tick / soft / heavy / double /
/// custom) and KeypadHaptics.kt (numpad modes tick / click / thock) onto UIKit's feedback
/// generators. iOS rule: a keyboard extension only gets haptics with Full Access, and the
/// Taptic Engine offers impact styles rather than raw amplitude/duration, so the styles map
/// to impact styles + intensity and the Android duration grading becomes intensity grading.
public final class HapticsService {
    public var hasFullAccess = false
    private lazy var light = UIImpactFeedbackGenerator(style: .light)
    private lazy var medium = UIImpactFeedbackGenerator(style: .medium)
    private lazy var heavy = UIImpactFeedbackGenerator(style: .heavy)
    private lazy var soft = UIImpactFeedbackGenerator(style: .soft)
    private lazy var rigid = UIImpactFeedbackGenerator(style: .rigid)
    private lazy var selection = UISelectionFeedbackGenerator()

    public init() {}

    /// Warm the generators before typing starts (viewWillAppear).
    public func prepare() {
        guard hasFullAccess else { return }
        light.prepare(); medium.prepare(); rigid.prepare()
    }

    public func play(_ h: FeedbackPlan.Haptic, customJSON: String?) {
        guard hasFullAccess else { return }
        let i = CGFloat(min(max(h.intensity, 0.05), 1))
        switch h.style {
        case "click": rigid.impactOccurred(intensity: i)
        case "tick": selection.selectionChanged()
        case "soft": soft.impactOccurred(intensity: i * 0.6)
        case "heavy": heavy.impactOccurred(intensity: min(1, i * 1.25))
        case "double":
            rigid.impactOccurred(intensity: i)
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.09) { [weak self] in self?.rigid.impactOccurred(intensity: i) }
        case "custom":
            if let wave = FeedbackPlan.customWaveform(customJSON, intensity: h.intensity) { playWave(wave) }
            else { playAuto(baseMs: h.baseMs, intensity: i) }
        default:
            playAuto(baseMs: h.baseMs, intensity: i)
        }
    }

    /// Haptics.playAuto: Android scales a one-shot's length; here longer bases pick a firmer impact.
    private func playAuto(baseMs: Int, intensity: CGFloat) {
        let g: UIImpactFeedbackGenerator = baseMs >= 20 ? medium : (baseMs <= 9 ? light : rigid)
        g.impactOccurred(intensity: intensity)
    }

    /// Haptics.playCustom: each "on" segment becomes one impact at its amplitude.
    private func playWave(_ wave: [(duration: Double, amplitude: Double)]) {
        var t = 0.0
        for seg in wave {
            if seg.amplitude > 0.01 {
                let a = CGFloat(seg.amplitude)
                DispatchQueue.main.asyncAfter(deadline: .now() + t) { [weak self] in self?.medium.impactOccurred(intensity: a) }
            }
            t += seg.duration
        }
    }

    /// KeypadHaptics.play: CLOCK_TICK / KEYBOARD_RELEASE are light ticks; otherwise the mode.
    public func playKeypad(name: String, key: String, mode: String) {
        guard hasFullAccess else { return }
        let del = key == "Backspace"
        switch name {
        case "CLOCK_TICK": selection.selectionChanged(); return
        case "KEYBOARD_RELEASE": light.impactOccurred(intensity: 0.4); return
        default: break
        }
        switch mode {
        case "tick": del ? rigid.impactOccurred(intensity: 0.7) : selection.selectionChanged()
        case "thock": heavy.impactOccurred(intensity: del ? 1 : 0.85)
        default: del ? heavy.impactOccurred(intensity: 0.8) : rigid.impactOccurred(intensity: 0.8)
        }
    }
}
#endif
