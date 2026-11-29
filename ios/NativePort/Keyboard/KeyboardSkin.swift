import UIKit

// Native treatments use the palette and material families of the Android
// SkinTokens, KeycapPainter and keyboard.html.
struct KeyboardSkin {
    private enum CaseColor: String { case black, silver, violet, forest, red, grey }
    private enum Style: String { case soft, sharp, angled, candy, jelly, holo, stone, chalk, slate, katli }

    private let caseColor: CaseColor
    private let style: Style

    init(caseColor: String?, style: String?) {
        self.caseColor = caseColor.flatMap(CaseColor.init(rawValue:)) ?? .black
        self.style = style.flatMap(Style.init(rawValue:)) ?? .soft
    }

    var boardColor: UIColor {
        switch style {
        case .chalk, .katli: return Self.color(0xdad6cc)
        case .candy where caseColor != .black, .jelly where caseColor != .black: return Self.color(0xb9bcc2)
        case .holo: return Self.color(0x08070d)
        default: break
        }
        switch caseColor {
        case .black: return Self.color(0x09090b)
        case .silver: return Self.color(0x2d2d2d)
        case .violet: return Self.color(0x160f38)
        case .forest: return Self.color(0x0e1e10)
        case .red: return Self.color(0x1a0503)
        case .grey: return Self.color(0x242424)
        }
    }

    var roleInk: UIColor {
        switch style {
        case .chalk, .katli: return Self.color(0x282522)
        case .candy where caseColor != .black, .jelly where caseColor != .black: return Self.color(0x33383f)
        default: break
        }
        switch caseColor {
        case .black: return Self.color(0xcfcfcf)
        case .silver: return Self.color(0xcfcfd4)
        case .violet: return Self.color(0xd4ccff)
        case .forest: return Self.color(0xc8e8ca)
        case .red: return Self.color(0xffd8d0)
        case .grey: return Self.color(0xc8c8cc)
        }
    }

    var letterInk: UIColor {
        switch style {
        case .chalk, .katli: return Self.color(0x2b2927)
        case .candy where caseColor != .black, .jelly where caseColor != .black: return Self.color(0x303035)
        default: return Self.color(0xf2f2f2)
        }
    }

    var roleFill: UIColor {
        if style == .holo { return .clear }
        return boardColor.withAlphaComponent(0.88)
    }

    private var tint: UIColor? {
        switch caseColor {
        case .black: return UIColor.black.withAlphaComponent(0.55)
        case .silver: return nil
        case .violet: return Self.color(0x6e56ff).withAlphaComponent(0.22)
        case .forest: return Self.color(0x3c9646).withAlphaComponent(0.22)
        case .red: return Self.color(0xbe2314).withAlphaComponent(0.72)
        case .grey: return Self.color(0x6e6e6e).withAlphaComponent(0.30)
        }
    }

    func face() -> UIView {
        let colors: [UInt32]
        let radius: CGFloat
        let stroke: UInt32?
        switch style {
        case .holo: return UIView()
        case .soft: (colors, radius, stroke) = ([0x727272, 0x4a4a4a, 0x2a2a2a, 0x181818], 4, nil)
        case .sharp: (colors, radius, stroke) = ([0x565661, 0x41414a, 0x26262c, 0x17171b], 2, nil)
        case .angled: (colors, radius, stroke) = ([0x74747c, 0x4a4a52, 0x2c2c33, 0x161619], 3, nil)
        case .candy, .jelly:
            let dark = caseColor == .black
            colors = dark ? [0x67676a, 0x3a3a3e, 0x29292d, 0x1d1d20] : [0xfcfcfc, 0xf4f5f7, 0xe2e4e8, 0xc4c7cd]
            radius = style == .candy ? 13 : 12
            stroke = dark ? 0x18181d : 0x4a4a4c
        case .stone: (colors, radius, stroke) = ([0x57535a, 0x3b383e, 0x242329, 0x161419], 5, 0x464047)
        case .chalk: (colors, radius, stroke) = ([0xffffff, 0xf5f3ed, 0xe8e3d9, 0xd1cabe], 4, 0x9b9387)
        case .slate: (colors, radius, stroke) = ([0x34343c, 0x2a2a33, 0x22222a, 0x17171d], 3, 0x42424d)
        case .katli: (colors, radius, stroke) = ([0xfffff8, 0xf1eee3, 0xe0dacf, 0xc9c0b1], 6, 0xa69c8b)
        }
        let surface = KeyFace()
        surface.isUserInteractionEnabled = false
        surface.layer.cornerRadius = radius
        surface.layer.masksToBounds = true
        surface.gradient.colors = colors.map { Self.color($0).cgColor }
        if style == .angled {
            surface.gradient.startPoint = CGPoint(x: 0.15, y: 0)
            surface.gradient.endPoint = CGPoint(x: 0.9, y: 0.85)
        }
        if let stroke {
            surface.layer.borderWidth = 1
            surface.layer.borderColor = Self.color(stroke).cgColor
        }
        if style != .chalk, style != .katli, let tint {
            let overlay = CALayer()
            overlay.backgroundColor = tint.cgColor
            surface.layer.addSublayer(overlay)
            surface.tintLayer = overlay
        }
        return surface
    }

    private static func color(_ hex: UInt32) -> UIColor {
        UIColor(red: CGFloat((hex >> 16) & 0xff) / 255,
                green: CGFloat((hex >> 8) & 0xff) / 255,
                blue: CGFloat(hex & 0xff) / 255, alpha: 1)
    }
}

private final class KeyFace: UIView {
    override class var layerClass: AnyClass { CAGradientLayer.self }
    var gradient: CAGradientLayer { layer as! CAGradientLayer }
    var tintLayer: CALayer?

    override func layoutSubviews() {
        super.layoutSubviews()
        tintLayer?.frame = bounds
    }
}
