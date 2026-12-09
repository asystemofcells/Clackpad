import SwiftUI
import ClackpadCore

/// SettingsActivity's palette (BG/CARD/FG/SUB/ACCENT) and HouseBrand's tokens.
enum Theme {
    static let bg = Color.black
    static let card = Color(hex: "#101018")
    static let seg = Color(hex: "#15131D")
    static let fg = Color(hex: "#F2F2F2")
    static let sub = Color(hex: "#8B8BA0")
    static let accent = Color(hex: "#8E7BFF")
    static let red = Color(hex: "#E5484D")
    static let amber = Color(hex: "#FFA43D")

    enum House {
        static let surface = Color(hex: "#121212")
        static let ink = Color(hex: "#F0EDE6")
        static let inkMuted = Color(hex: "#F0EDE6").opacity(0.62)
        static let inkFaint = Color(hex: "#F0EDE6").opacity(0.34)
        static let hairline = Color(hex: "#F0EDE6").opacity(0.12)
        static let clackpadAccent = Color(hex: "#E8A33D")
        static let live = Color(hex: "#3DDC84")
        static let beta = Color(hex: "#08FED5")
        static let name = "asystemofcells"
        static let tagline = "small, quiet apps, on your device"
        static let stemLine = "Cells interlinked within one stem."
        static let site = URL(string: "https://asystemofcells.com")!
        static let clackpadURL = URL(string: "https://asystemofcells.com/clackpad")!
        static let aboutURL = URL(string: "https://asystemofcells.com/about")!
        static let privacyURL = URL(string: "https://asystemofcells.com/privacy")!
        static let termsURL = URL(string: "https://asystemofcells.com/clackpad/terms")!
        static let contactURL = URL(string: "https://asystemofcells.com/contact")!
        static let tipJarURL = URL(string: "https://ko-fi.com/asystemofcells")!
        static let supportEmail = "clackpad@asystemofcells.com"
    }
}

extension Color {
    /// `#RRGGBB` (Android's stored colour format); falls back to the accent.
    init(hex: String) {
        let c = HexColor.parse(hex) ?? (0.557, 0.482, 1.0)
        self.init(.sRGB, red: c.r, green: c.g, blue: c.b, opacity: 1)
    }
}

extension UIColor {
    var hexString: String {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        getRed(&r, green: &g, blue: &b, alpha: &a)
        return HexColor.format(r: Double(r), g: Double(g), b: Double(b))
    }
}

/// App version line ("1.0.0 (1)"), the same "name (code)" shape Android's About shows.
enum AppInfo {
    static var version: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "" }
    static var build: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "" }
    static var versionLine: String { "Version \(version) (\(build))" }
}
