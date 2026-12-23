import AppKit
import SwiftUI
import ClackpadCore

/// Clackpad's own look, from the same tokens the phones' board is painted with: a dark metal case, or
/// chalk in light mode, and one violet accent.
public struct Look {
    public let dark: Bool
    public init(dark: Bool) { self.dark = dark }
    public init(_ a: NSAppearance) { dark = a.bestMatch(from: [.aqua, .darkAqua]) == .darkAqua }

    static func ns(_ argb: UInt32) -> NSColor {
        NSColor(srgbRed: CGFloat((argb >> 16) & 0xFF) / 255, green: CGFloat((argb >> 8) & 0xFF) / 255, blue: CGFloat(argb & 0xFF) / 255,
                alpha: CGFloat((argb >> 24) & 0xFF) / 255)
    }
    static func ns(_ hex: String) -> NSColor { ns(SkinTokens.hex(hex)) }

    var body: [NSColor] { dark ? [Look.ns("#34343a"), Look.ns("#242428"), Look.ns("#1b1b1e")] : [Look.ns("#fbfaf6"), Look.ns("#f0eee7"), Look.ns("#e4e2da")] }
    var lip: [NSColor] { dark ? [Look.ns("#8c8c92"), Look.ns("#4a4a50"), Look.ns("#0c0c0e")] : [Look.ns("#ffffff"), Look.ns("#cfcdc5"), Look.ns("#a9a79f")] }
    var ink: NSColor { dark ? Look.ns("#eceaf6") : Look.ns("#26262c") }
    var softInk: NSColor { dark ? Look.ns("#b9b7c6") : Look.ns("#5a5a5c") }
    var faintInk: NSColor { dark ? Look.ns("#7f7d8c") : Look.ns("#8b8983") }
    var hairline: NSColor { dark ? NSColor(white: 1, alpha: 0.10) : NSColor(white: 0, alpha: 0.10) }
    var hover: NSColor { dark ? NSColor(white: 1, alpha: 0.08) : NSColor(white: 0, alpha: 0.06) }
    /// The phones' violet, darkened on chalk until it reads as text.
    var accent: NSColor { dark ? Look.ns("#a596ff") : Look.ns("#5a45d8") }
    var page: NSColor { dark ? Look.ns("#141416") : Look.ns("#f6f4ee") }
    var side: NSColor { dark ? Look.ns("#0d0d0f") : Look.ns("#eceae2") }
}

extension Color { init(_ look: KeyPath<Look, NSColor>, _ scheme: ColorScheme) { self.init(nsColor: Look(dark: scheme == .dark)[keyPath: look]) } }

func gradient(_ colors: [NSColor]) -> LinearGradient {
    LinearGradient(colors: colors.map { Color(nsColor: $0) }, startPoint: .top, endPoint: .bottom)
}

/// Clackpad's key: a dark cap with a lighter face cut across it, over a metal bar.
struct KeyLogo: View {
    var size: CGFloat
    var body: some View {
        VStack(spacing: size * 0.045) {
            ZStack {
                RoundedRectangle(cornerRadius: size * 0.075).fill(gradient([Look.ns("#0a0a0a"), Look.ns("#151515")]))
                GlossCut().fill(Color(nsColor: Look.ns("#323234"))).padding(.bottom, size * 0.07)
                    .clipShape(RoundedRectangle(cornerRadius: size * 0.05))
                Image(systemName: "asterisk").font(.system(size: size * 0.36, weight: .medium)).foregroundStyle(.white)
                    .shadow(color: .white.opacity(0.45), radius: size * 0.05)
            }
            .frame(width: size, height: size * 0.89)
            .shadow(color: .black.opacity(0.25), radius: size * 0.05, y: size * 0.03)
            RoundedRectangle(cornerRadius: size * 0.04).fill(gradient([Look.ns("#cfcfcf"), Look.ns("#9b9b9b"), Look.ns("#7c7c7c")]))
                .frame(width: size, height: size * 0.11)
        }
    }
    private struct GlossCut: Shape {
        func path(in r: CGRect) -> Path {
            var p = Path()
            p.move(to: r.origin)
            p.addLine(to: CGPoint(x: r.minX + r.width * 0.72, y: r.minY))
            p.addLine(to: CGPoint(x: r.minX + r.width * 0.62, y: r.maxY))
            p.addLine(to: CGPoint(x: r.minX, y: r.maxY))
            return p
        }
    }
}

/// A push button that is a keycap: it sinks when pressed.
struct KeycapButton: ButtonStyle {
    var prominent = false
    @Environment(\.colorScheme) private var scheme
    @Environment(\.isEnabled) private var enabled
    func makeBody(configuration c: Configuration) -> some View {
        let look = Look(dark: scheme == .dark)
        c.label
            .font(.system(size: 12.5, weight: .semibold))
            .foregroundStyle(prominent ? Color.white : Color(nsColor: look.ink))
            .padding(.horizontal, 14).padding(.vertical, 6.5)
            .background {
                RoundedRectangle(cornerRadius: 8)
                    .fill(prominent ? gradient([Look.ns("#7d69f2"), Look.ns("#5f4bdc")]) : gradient(look.dark ? [Look.ns("#3a3a40"), Look.ns("#2a2a2e")] : [Look.ns("#ffffff"), Look.ns("#f1efe8")]))
                    .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(gradient(prominent ? [NSColor(white: 1, alpha: 0.35), NSColor(white: 0, alpha: 0.2)] : look.lip), lineWidth: 1).opacity(look.dark || prominent ? 0.7 : 1))
                    .shadow(color: .black.opacity(c.isPressed ? 0 : 0.22), radius: 1.5, y: 1.5)
            }
            .offset(y: c.isPressed ? 1.5 : 0)
            .opacity(enabled ? 1 : 0.45)
    }
}

/// A metal thumb in a slot that lights up.
struct MetalSwitch: ToggleStyle {
    func makeBody(configuration c: Configuration) -> some View { Slot(c: c) }
    private struct Slot: View {
        let c: Configuration
        @Environment(\.colorScheme) private var scheme
        var body: some View {
            let look = Look(dark: scheme == .dark)
            Button { withAnimation(.easeOut(duration: 0.12)) { c.isOn.toggle() } } label: {
                ZStack(alignment: c.isOn ? .trailing : .leading) {
                    Capsule().fill(c.isOn ? gradient([Look.ns("#5f4bdc"), Look.ns("#7d69f2")]) : gradient(look.dark ? [Look.ns("#0a0a0b"), Look.ns("#2c2c30")] : [Look.ns("#cbc8be"), Look.ns("#dedbd2")]))
                    Circle().fill(gradient([Look.ns("#ffffff"), Look.ns("#c9c9cd")])).padding(2).shadow(color: .black.opacity(0.35), radius: 1, y: 1)
                }
                .frame(width: 36, height: 21).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityRepresentation { Toggle(isOn: c.$isOn) { c.label } }
        }
    }
}

/// A row of keys with one held down.
struct KeyChoice<Value: Hashable>: View {
    let options: [(Value, String)]
    @Binding var value: Value
    var label: String
    @Environment(\.colorScheme) private var scheme
    var body: some View {
        let look = Look(dark: scheme == .dark)
        HStack(spacing: 2) {
            ForEach(options, id: \.0) { o in
                let on = o.0 == value
                Button { value = o.0 } label: {
                    Text(o.1).font(.system(size: 12, weight: on ? .semibold : .medium))
                        .foregroundStyle(Color(nsColor: on ? look.ink : look.softInk))
                        .padding(.horizontal, 11).padding(.vertical, 5)
                        .background {
                            if on {
                                RoundedRectangle(cornerRadius: 6).fill(gradient(look.dark ? [Look.ns("#46464d"), Look.ns("#35353a")] : [Look.ns("#ffffff"), Look.ns("#fbfaf6")]))
                                    .shadow(color: .black.opacity(0.25), radius: 1, y: 1)
                            }
                        }
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        }
        .padding(2)
        .background(RoundedRectangle(cornerRadius: 8).fill(Color(nsColor: look.hover)))
        .accessibilityElement(children: .contain).accessibilityLabel(label)
        .fixedSize()
    }
}
