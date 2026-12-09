import Foundation

/// The user-editable Ctrl / Ctrl+Shift letter maps. Port of KbConfig.ctrlCombosJson /
/// ctrlShiftCombosJson (KbConfig.kt) and HorizKeebService.hostKeyCombo's resolution.
public enum CtrlComboMap {
    /// Actions the plain Ctrl tier may bind (KbConfig.ctrlCombosJson's `actions`).
    public static let ctrlActions: Set<String> = ["selectall", "copy", "paste", "cut", "undo", "redo"]
    /// Ctrl+Shift tier (KbConfig.CTRL_SHIFT_ACTIONS).
    public static let ctrlShiftActions: Set<String> = ctrlActions.union(["hidekb", "emoji", "tools", "onehand"])
    /// Built-in default for the Ctrl tier.
    public static let defaultCtrl: [String: String] = ["a": "selectall", "c": "copy", "v": "paste", "x": "cut", "z": "undo", "y": "redo"]

    /// Parse `ctrl_combos`: invalid / empty JSON or no valid entry means the default map.
    public static func ctrl(_ raw: String) -> [String: String] {
        let m = parse(raw, allowed: ctrlActions)
        return m.isEmpty ? defaultCtrl : m
    }

    /// Parse `ctrl_shift_combos`: no defaults (unmapped letters do nothing).
    public static func ctrlShift(_ raw: String) -> [String: String] { parse(raw, allowed: ctrlShiftActions) }

    /// The action for Ctrl+`letter` (HorizKeebService.hostKeyCombo: an unmapped letter in a
    /// user map still falls back to the built-in default for a/c/v/x/z/y).
    public static func ctrlAction(letter: String, prefs: Prefs) -> String? {
        guard let c = letter.lowercased().first else { return nil }
        let key = String(c)
        return ctrl(prefs.string("ctrl_combos", ""))[key] ?? defaultCtrl[key]
    }

    public static func ctrlShiftAction(letter: String, prefs: Prefs) -> String? {
        guard let c = letter.lowercased().first else { return nil }
        return ctrlShift(prefs.string("ctrl_shift_combos", ""))[String(c)]
    }

    static func parse(_ raw: String, allowed: Set<String>) -> [String: String] {
        guard !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let data = raw.data(using: .utf8),
              let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return [:] }
        var out: [String: String] = [:]
        for (k, v) in obj {
            let letter = k.lowercased()
            guard letter.count == 1, let ch = letter.unicodeScalars.first, ("a"..."z").contains(ch),
                  let act = v as? String, allowed.contains(act) else { continue }
            out[letter] = act
        }
        return out
    }
}

/// Multi-touch gesture slots and their bound actions (the `gest_*` prefs SettingsActivity's
/// Gestures screen writes; defaults from KbConfig/HorizKeebService.buildConfigJson).
public enum GestureBindings {
    /// slot (BoardEvent.gesture vocabulary) -> (pref key, default action)
    public static let slots: [String: (key: String, def: String)] = [
        "2up": ("gest_2up", "volume"), "2down": ("gest_2down", "volume"),
        "2left": ("gest_2left", "wordjump"), "2right": ("gest_2right", "wordjump"),
        "pinchIn": ("gest_pinch_in", "none"), "pinchOut": ("gest_pinch_out", "none"),
        "3up": ("gest_3up", "none"), "3down": ("gest_3down", "none"),
    ]

    /// Every action name a slot can carry (GestureClassifier.kt's vocabulary).
    public static let actions: Set<String> = [
        "none", "volume", "wordjump", "undo", "redo", "copy", "paste", "cut", "selectall",
        "hidekb", "emoji", "tools", "onehand", "toggle_second_lang", "pause_vernacular",
    ]

    /// Resolves a `BoardEvent.gesture` payload: a slot name maps through its pref, an action
    /// name passes through. Returns nil when gestures are off (`multi_gestures`) or unbound.
    public static func action(for gesture: String, prefs: Prefs) -> String? {
        guard prefs.bool("multi_gestures", true) else { return nil }
        let act: String
        if let slot = slots[gesture] { act = prefs.string(slot.key, slot.def) }
        else { act = gesture }
        guard actions.contains(act), act != "none" else { return nil }
        return act
    }

    /// Direction of a slot for the continuous actions (volume / wordjump): +1 / -1.
    public static func direction(of gesture: String) -> Int {
        switch gesture { case "2up", "2right", "3up", "pinchOut": return 1; default: return -1 }
    }
}
