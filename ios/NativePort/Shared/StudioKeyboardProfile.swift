import Foundation

struct StudioKeyboardProfile: Codable, Equatable {
    let layout: String?
    let primaryColor: String?
    let accentColor: String?
    let caseColor: String?
    let keyStyle: String?
    let cursorStyle: String?
    let cursorSensitivity: Double?
    let suggestions: Bool?
    let autocapitalization: Bool?
    let autocorrection: Bool?
    let correctionStrength: String?
    let doubleSpace: Bool?
    let autoPair: Bool?
    let geometry: String?
    let punctuationRow: Bool?
    let numberRow: Bool?
    let customGrid: String?
    let layersEnabled: Bool?
    let layerMap: String?
    let secondLanguage: String?
    let personalWords: String?
    let protectedWords: String?
    let technicalWords: Bool?
    let slangWords: Bool?
    let names: Bool?
    let inlineCalculator: Bool?
    let continueLists: Bool?
    let autoIndent: Bool?
    let multiGestures: Bool?
    let twoUp: String?
    let twoDown: String?
    let twoLeft: String?
    let twoRight: String?
    let pinchIn: String?
    let pinchOut: String?
    let threeUp: String?
    let threeDown: String?

    private static let groupIdentifier = "group.xyz.mdhv.clackpad.ios"

    private enum CodingKeys: String, CodingKey {
        case layout
        case primaryColor = "primary_color"
        case accentColor = "glow_color"
        case caseColor = "colorway"
        case keyStyle = "key_style"
        case cursorStyle = "port_cursor"
        case cursorSensitivity = "pad_sens"
        case suggestions = "sugg_row"
        case autocapitalization = "autocap_on"
        case autocorrection = "autocorrect_on"
        case correctionStrength = "ac_strength"
        case doubleSpace = "dblspace_on"
        case autoPair = "auto_pair"
        case geometry = "layout_geometry"
        case punctuationRow = "punc_row"
        case numberRow = "sym_row"
        case customGrid = "custom_grid"
        case layersEnabled = "keymap_on"
        case layerMap = "keymap_v1"
        case secondLanguage = "lang2"
        case personalWords = "user_words"
        case protectedWords = "no_correct"
        case technicalWords = "dict_tech"
        case slangWords = "dict_slang"
        case names = "dict_names"
        case inlineCalculator = "inline_calc"
        case continueLists = "list_continue"
        case autoIndent = "auto_indent"
        case multiGestures = "multi_gestures"
        case twoUp = "gest_2up"
        case twoDown = "gest_2down"
        case twoLeft = "gest_2left"
        case twoRight = "gest_2right"
        case pinchIn = "gest_pinch_in"
        case pinchOut = "gest_pinch_out"
        case threeUp = "gest_3up"
        case threeDown = "gest_3down"
    }

    private struct ProfileUnavailable: Error {}

    static func load() -> Self? {
        guard let url = sharedURL(),
              let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(Self.self, from: data)
    }

    func save() throws {
        guard let url = Self.sharedURL() else { throw ProfileUnavailable() }
        try JSONEncoder().encode(self).write(to: url, options: .atomic)
    }

    private static func sharedURL() -> URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: groupIdentifier)?
            .appendingPathComponent("StudioKeyboardProfile.json", isDirectory: false)
    }
}
