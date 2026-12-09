import SwiftUI
import UIKit
import ClackpadCore

/// The dark palette and small building blocks every content section shares (Notes, Dictionary,
/// Analytics, Extensions, games). Colours are the Android screens' own constants
/// (NotesActivity.kt / DictionaryActivity.kt / AnalyticsActivity.kt / ExtensionsActivity.kt).
enum SectionsTheme {
    static let bg = Color(hex: 0x000000)
    static let card = Color(hex: 0x14131E)
    static let card2 = Color(hex: 0x1B1830)
    static let seg = Color(hex: 0x15131D)
    static let segSelected = Color(hex: 0x241F37)
    static let fg = Color(hex: 0xF2F2F2)
    static let sub = Color(hex: 0x8B8BA0)
    static let accent = Color(hex: 0x8E7BFF)
    static let border = Color(hex: 0x23202F)
    static let borderDict = Color(hex: 0x2A2740)
    static let link = Color(hex: 0x7FB4FF)
    static let warn = Color(hex: 0xF6AD55)
    static let bad = Color(hex: 0xFC8181)
    static let red = Color(hex: 0xE5484D)
    static let green = Color(hex: 0x3DD68C)
    static let amber = Color(hex: 0xE8A33D)
    static let blue = Color(hex: 0x6CB6FF)
    static let pink = Color(hex: 0xF687B3)
    static let teal = Color(hex: 0x4FD1C5)
    static let reviewCard = Color(hex: 0x101018)

    /// Chart series colours (Android `ChartPalette.series(i)`).
    static let series: [Color] = [accent, blue, green, amber, pink, teal]
    static func series(_ i: Int) -> Color { series[((i % series.count) + series.count) % series.count] }
}

extension Color {
    /// `0xRRGGBB`.
    init(hex: UInt32, alpha: Double = 1) {
        self.init(.sRGB,
                  red: Double((hex >> 16) & 0xFF) / 255,
                  green: Double((hex >> 8) & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255,
                  opacity: alpha)
    }

    /// `#RRGGBB` / `#AARRGGBB`; nil when malformed.
    init?(hexString: String) {
        var s = hexString.trimmingCharacters(in: .whitespaces)
        if s.hasPrefix("#") { s.removeFirst() }
        guard let v = UInt32(s, radix: 16) else { return nil }
        if s.count == 6 { self.init(hex: v) }
        else if s.count == 8 { self.init(hex: v & 0xFFFFFF, alpha: Double((v >> 24) & 0xFF) / 255) }
        else { return nil }
    }
}

// MARK: - Small views

/// A rounded card with a hairline border (the Android `GradientDrawable` card).
struct SectionCard<Content: View>: View {
    var title: String? = nil
    var stroke: Color = SectionsTheme.border
    @ViewBuilder var content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let title {
                Text(title.uppercased())
                    .font(.system(size: 12, weight: .bold))
                    .tracking(0.9)
                    .foregroundColor(SectionsTheme.sub)
                    .accessibilityAddTraits(.isHeader)
            }
            content()
        }
        .padding(.horizontal, 16).padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 14).fill(SectionsTheme.card))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(stroke, lineWidth: 1))
    }
}

/// A small outlined status chip.
struct StatusChip: View {
    let text: String
    let color: Color
    var body: some View {
        Text(text)
            .font(.system(size: 11, weight: .bold))
            .lineLimit(1)
            .foregroundColor(color)
            .padding(.horizontal, 8).padding(.vertical, 2)
            .overlay(RoundedRectangle(cornerRadius: 10).stroke(color, lineWidth: 1))
    }
}

/// A 48pt pill button: primary (accent fill), plain (card2 fill) or danger (red label).
struct PillButton: View {
    let title: String
    var primary = false
    var danger = false
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 14, weight: .bold))
                .lineLimit(1)
                .foregroundColor(primary ? .white : (danger ? SectionsTheme.bad : SectionsTheme.fg))
                .frame(maxWidth: .infinity, minHeight: 48)
                .padding(.horizontal, 10)
                .background(RoundedRectangle(cornerRadius: 14).fill(primary ? SectionsTheme.accent : SectionsTheme.card2))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(primary ? Color.clear : SectionsTheme.border, lineWidth: 1))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
    }
}

/// An accent text button with a 48pt target.
struct AccentTextButton: View {
    let title: String
    var accessibility: String? = nil
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            Text(title)
                .font(.system(size: 14, weight: .bold))
                .foregroundColor(SectionsTheme.accent)
                .frame(minWidth: 56, minHeight: 48)
                .padding(.horizontal, 6)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(accessibility ?? title)
    }
}

/// A word chip (Dictionary synonyms, Notes link strip, catalog tags).
struct WordChip: View {
    let text: String
    var tappable = true
    var color: Color? = nil
    var action: (() -> Void)? = nil
    var body: some View {
        let label = Text(text)
            .font(.system(size: 13.5))
            .lineLimit(1)
            .foregroundColor(color ?? (tappable ? SectionsTheme.accent : SectionsTheme.sub))
            .padding(.horizontal, 12).padding(.vertical, 6)
            .background(RoundedRectangle(cornerRadius: 16).fill(SectionsTheme.seg))
        if tappable, let action {
            Button(action: action) { label }.buttonStyle(.plain)
        } else {
            label
        }
    }
}

/// A transient message at the bottom of a screen, optionally with one action ("Undo").
struct SnackMessage: Identifiable, Equatable {
    let id = UUID()
    let text: String
    var actionTitle: String? = nil
    var seconds: Double = 4
    static func == (a: SnackMessage, b: SnackMessage) -> Bool { a.id == b.id }
}

/// Shows a [SnackMessage] over the bottom of the content; `onAction` runs the action, the bar hides itself
/// after `seconds` (Android: the Undo bar's 7 s, toasts ~3.5 s).
struct SnackBar: ViewModifier {
    @Binding var message: SnackMessage?
    var onAction: (() -> Void)? = nil

    func body(content: Content) -> some View {
        content.overlay(alignment: .bottom) {
            if let m = message {
                HStack(spacing: 8) {
                    Text(m.text)
                        .font(.system(size: 14))
                        .foregroundColor(SectionsTheme.fg)
                        .lineLimit(2)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    if let a = m.actionTitle {
                        Button(a) { onAction?(); message = nil }
                            .font(.system(size: 13.5, weight: .bold))
                            .foregroundColor(SectionsTheme.accent)
                            .frame(minWidth: 72, minHeight: 48)
                    }
                }
                .padding(.leading, 16).padding(.trailing, 6)
                .frame(minHeight: 48)
                .background(RoundedRectangle(cornerRadius: 14).fill(SectionsTheme.segSelected))
                .padding(.horizontal, 14).padding(.bottom, 8)
                .transition(.move(edge: .bottom).combined(with: .opacity))
                .task(id: m.id) {
                    try? await Task.sleep(nanoseconds: UInt64(m.seconds * 1_000_000_000))
                    if message?.id == m.id { withAnimation { message = nil } }
                }
            }
        }
        .animation(.easeOut(duration: 0.2), value: message)
    }
}

extension View {
    func snackBar(_ message: Binding<SnackMessage?>, onAction: (() -> Void)? = nil) -> some View {
        modifier(SnackBar(message: message, onAction: onAction))
    }

    /// The black section background and light text the Android screens use, whatever the system appearance.
    func sectionScreen() -> some View {
        self
            .background(SectionsTheme.bg.ignoresSafeArea())
            .preferredColorScheme(.dark)
            .tint(SectionsTheme.accent)
    }
}

/// A wrapping row of views (synonym chips, tags). iOS 16 `Layout`.
struct FlowLayout: Layout {
    var spacing: CGFloat = 8
    var lineSpacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxW = proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, lineH: CGFloat = 0, widest: CGFloat = 0
        for v in subviews {
            let s = v.sizeThatFits(.unspecified)
            if x > 0 && x + s.width > maxW { y += lineH + lineSpacing; x = 0; lineH = 0 }
            x += s.width + spacing
            lineH = max(lineH, s.height)
            widest = max(widest, x - spacing)
        }
        return CGSize(width: min(widest, maxW), height: y + lineH)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, lineH: CGFloat = 0
        for v in subviews {
            let s = v.sizeThatFits(.unspecified)
            if x > bounds.minX && x + s.width > bounds.maxX { y += lineH + lineSpacing; x = bounds.minX; lineH = 0 }
            v.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(s))
            x += s.width + spacing
            lineH = max(lineH, s.height)
        }
    }
}

/// Text for a relative time ("just now", "5 min ago", "3 h ago", "2 days ago"); DictionaryActivity.relTime.
enum RelativeTimeText {
    static func describe(_ epochMillis: Int64, now: Date = Date()) -> String {
        if epochMillis <= 0 { return "previously" }
        let mins = Int((now.timeIntervalSince1970 * 1000 - Double(epochMillis)) / 60_000)
        switch mins {
        case ..<1: return "just now"
        case ..<60: return "\(mins) min ago"
        case ..<1440: let h = mins / 60; return h == 1 ? "1 hour ago" : "\(h) hours ago"
        default: let d = mins / 1440; return d == 1 ? "1 day ago" : "\(d) days ago"
        }
    }
}

/// The haptic level the keyboard uses (`vibrate_on`, `haptics_intensity_int`), for the games' feedback.
enum SectionsHaptics {
    static func play(_ kind: String) {
        let p = Prefs.shared
        guard p.bool("vibrate_on", true) else { return }
        let lvl = p.int("haptics_intensity_int", 7)
        guard lvl > 0 else { return }
        let intensity = CGFloat(min(10, lvl)) / 10
        let style: UIImpactFeedbackGenerator.FeedbackStyle
        switch kind {
        case "thock": style = .heavy
        case "del": style = .medium
        default: style = .light
        }
        let g = UIImpactFeedbackGenerator(style: style)
        g.impactOccurred(intensity: max(0.15, intensity))
    }
}
