#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Core Graphics interpreter for the skin data in ClackpadCore/Layout/SkinTokens.swift.
/// Ported from SkinShaders.kt, the KeycapPainter.kt cap-bitmap pipeline and the CasePainter.kt
/// case fills. Shadows and inset bands are drawn the way Android approximates CSS:
/// blurred outer shadows use Core Graphics shadows, and blurred inset bands use a gradient fade.
public enum BoardSkinRenderer {
    public static func color(_ argb: UInt32) -> UIColor {
        UIColor(red: CGFloat((argb >> 16) & 0xFF) / 255, green: CGFloat((argb >> 8) & 0xFF) / 255,
                blue: CGFloat(argb & 0xFF) / 255, alpha: CGFloat((argb >> 24) & 0xFF) / 255)
    }
    public static func cg(_ argb: UInt32) -> CGColor { color(argb).cgColor }
    static let space = CGColorSpaceCreateDeviceRGB()

    static func gradient(_ stops: [GradientStop]) -> CGGradient? {
        guard !stops.isEmpty else { return nil }
        let s = stops.sorted { $0.pos < $1.pos }
        return CGGradient(colorsSpace: space, colors: s.map { cg($0.color) } as CFArray, locations: s.map { CGFloat($0.pos) })
    }

    /// Fill the current clip with `fill`, laid out over `box`.
    public static func paint(_ fill: SkinFill, in ctx: CGContext, box: CGRect) {
        switch fill {
        case .solid(let c):
            ctx.setFillColor(cg(c)); ctx.fill(box.insetBy(dx: -4000, dy: -4000))
        case .linear(let angle, let stops):
            guard let g = gradient(stops) else { return }
            let l = SkinTokens.cssGradientLine(Double(box.width), Double(box.height), angle)
            ctx.drawLinearGradient(g, start: CGPoint(x: box.minX + CGFloat(l.0), y: box.minY + CGFloat(l.1)),
                                   end: CGPoint(x: box.minX + CGFloat(l.2), y: box.minY + CGFloat(l.3)),
                                   options: [.drawsBeforeStartLocation, .drawsAfterEndLocation])
        case .radial(let cx, let cy, let rx, let ry, let stops):
            guard let g = gradient(stops) else { return }
            let rX = max(CGFloat(rx) * box.width, 0.01), rY = max(CGFloat(ry) * box.height, 0.01)
            ctx.saveGState()
            ctx.translateBy(x: box.minX + CGFloat(cx) * box.width, y: box.minY + CGFloat(cy) * box.height)
            ctx.scaleBy(x: 1, y: rY / rX)
            ctx.drawRadialGradient(g, startCenter: .zero, startRadius: 0, endCenter: .zero, endRadius: rX, options: [.drawsAfterEndLocation])
            ctx.restoreGState()
        }
    }

    /// Fill `path` with `fill`.
    public static func fill(_ path: CGPath, _ fill: SkinFill, in ctx: CGContext, box: CGRect? = nil) {
        ctx.saveGState()
        ctx.addPath(path); ctx.clip()
        paint(fill, in: ctx, box: box ?? path.boundingBoxOfPath)
        ctx.restoreGState()
    }

    /// One CSS inset shadow as a band hugging one edge (side 0 top, 1 right, 2 bottom, 3 left).
    static func insetBand(_ path: CGPath, bounds b: CGRect, side: Int, thickness: CGFloat, blur: CGFloat, color: UInt32, in ctx: CGContext) {
        ctx.saveGState()
        ctx.addPath(path); ctx.clip()
        let depth = thickness + blur / 2
        let r: CGRect
        switch side {
        case 0: r = CGRect(x: b.minX, y: b.minY, width: b.width, height: depth)
        case 1: r = CGRect(x: b.maxX - depth, y: b.minY, width: depth, height: b.height)
        case 2: r = CGRect(x: b.minX, y: b.maxY - depth, width: b.width, height: depth)
        default: r = CGRect(x: b.minX, y: b.minY, width: depth, height: b.height)
        }
        if blur <= 0 {
            ctx.setFillColor(cg(color)); ctx.fill(r)
        } else {
            let solidTo = max(thickness - blur / 2, 0) / max(depth, 0.001)
            let clear = color & 0x00FF_FFFF
            let g = gradient([GradientStop(0, color), GradientStop(Double(solidTo), color), GradientStop(1, clear)])!
            let (s, e): (CGPoint, CGPoint)
            switch side {
            case 0: (s, e) = (CGPoint(x: r.minX, y: r.minY), CGPoint(x: r.minX, y: r.maxY))
            case 1: (s, e) = (CGPoint(x: r.maxX, y: r.minY), CGPoint(x: r.minX, y: r.minY))
            case 2: (s, e) = (CGPoint(x: r.minX, y: r.maxY), CGPoint(x: r.minX, y: r.minY))
            default: (s, e) = (CGPoint(x: r.minX, y: r.minY), CGPoint(x: r.maxX, y: r.minY))
            }
            ctx.clip(to: r)
            ctx.drawLinearGradient(g, start: s, end: e, options: [])
        }
        ctx.restoreGState()
    }

    // MARK: shapes

    static func roundRect(_ r: CGRect, _ rx: CGFloat, _ ry: CGFloat) -> CGPath {
        let cw = min(max(rx, 0), r.width / 2 - 0.001), ch = min(max(ry, 0), r.height / 2 - 0.001)
        if cw <= 0 || ch <= 0 { return CGPath(rect: r, transform: nil) }
        return CGPath(roundedRect: r, cornerWidth: cw, cornerHeight: ch, transform: nil)
    }

    static func polygon(_ pts: [CGPoint], corner: CGFloat) -> CGPath {
        let p = CGMutablePath()
        let n = pts.count
        let start = CGPoint(x: (pts[0].x + pts[1].x) / 2, y: (pts[0].y + pts[1].y) / 2)
        p.move(to: start)
        for i in 1...n {
            let a = pts[i % n], b = pts[(i + 1) % n]
            p.addArc(tangent1End: a, tangent2End: b, radius: corner)
        }
        p.closeSubpath()
        return p
    }

    static func jellySpacePath(_ w: Double, _ h: Double) -> CGPath {
        func m(_ x: Double, _ y: Double) -> CGPoint { let q = CapGeometry.jellySpaceMapPoint(x, y, w, h); return CGPoint(x: q.0, y: q.1) }
        let p = CGMutablePath()
        p.move(to: m(115, 0))
        p.addQuadCurve(to: m(587, 0), control: m(351, 13))
        p.addQuadCurve(to: m(702, 115), control: m(702, 0))
        p.addLine(to: m(702, 315))
        p.addQuadCurve(to: m(587, 430), control: m(702, 430))
        p.addQuadCurve(to: m(115, 430), control: m(351, 443))
        p.addQuadCurve(to: m(0, 315), control: m(0, 430))
        p.addLine(to: m(0, 115))
        p.addQuadCurve(to: m(115, 0), control: m(0, 0))
        p.closeSubpath()
        return p
    }

    static func shapePath(_ s: KeycapRecipe.Shape, w: Double, h: Double) -> CGPath {
        let box = CGRect(x: 0, y: 0, width: w, height: h)
        switch s {
        case .roundRect(let r): return roundRect(box, CGFloat(r), CGFloat(r))
        case .ellipseRect(let r, let rx, let ry):
            return roundRect(CGRect(x: r.left, y: r.top, width: r.width, height: r.height), CGFloat(rx), CGFloat(ry))
        case .trapezoid(let c):
            return polygon([CGPoint(x: 0, y: 0), CGPoint(x: w, y: 0), CGPoint(x: w * 0.915, y: h), CGPoint(x: w * 0.085, y: h)], corner: CGFloat(c))
        case .jellySpace: return jellySpacePath(w, h)
        case .diamond:
            let p = CGMutablePath()
            p.addLines(between: [CGPoint(x: w / 2, y: 0), CGPoint(x: w, y: h / 2), CGPoint(x: w / 2, y: h), CGPoint(x: 0, y: h / 2)])
            p.closeSubpath(); return p
        }
    }

    // MARK: keycap

    /// Draw a cap recipe into `ctx` at the origin (design units). `k` is the device-pixel
    /// factor of the current CTM, used to scale shadows (Core Graphics shadows ignore the CTM).
    public static func drawCap(_ r: KeycapRecipe.Recipe, w: Double, h: Double, keyTint: UInt32?, k: CGFloat, in ctx: CGContext) {
        ctx.saveGState()
        if case .centre(let s, let rot, let skx, let sky, let dy, let preDy) = r.transform {
            ctx.translateBy(x: 0, y: CGFloat(preDy))
            ctx.translateBy(x: CGFloat(w / 2), y: CGFloat(h / 2))
            ctx.scaleBy(x: CGFloat(s), y: CGFloat(s))
            if skx != 0 || sky != 0 {
                ctx.concatenate(CGAffineTransform(a: 1, b: CGFloat(tan(sky * .pi / 180)), c: CGFloat(tan(skx * .pi / 180)), d: 1, tx: 0, ty: 0))
            }
            if rot != 0 { ctx.rotate(by: CGFloat(rot * .pi / 180)) }
            ctx.translateBy(x: CGFloat(-w / 2), y: CGFloat(-h / 2))
            ctx.translateBy(x: 0, y: CGFloat(dy))
        }
        let path = shapePath(r.shape, w: w, h: h)
        let bounds = path.boundingBoxOfPath
        let box = CGRect(x: 0, y: 0, width: w, height: h)
        if r.dim < 1 { ctx.beginTransparencyLayer(auxiliaryInfo: nil) }
        for op in r.ops {
            switch op {
            case .shadow(let dx, let dy, let blur, let c, let clipOut):
                ctx.saveGState()
                if clipOut {
                    ctx.addRect(box.insetBy(dx: -200, dy: -200)); ctx.addPath(path); ctx.clip(using: .evenOdd)
                }
                ctx.setShadow(offset: CGSize(width: CGFloat(dx) * k, height: CGFloat(dy) * k), blur: CGFloat(blur) * k, color: cg(c))
                ctx.addPath(path); ctx.setFillColor(cg(c)); ctx.fillPath()
                ctx.restoreGState()
            case .fill(let f, let bh):
                fill(path, f, in: ctx, box: CGRect(x: bounds.minX, y: bounds.minY, width: bounds.width, height: bounds.height * CGFloat(bh)))
            case .keyTint:
                if let t = keyTint, (t >> 24) != 0 { ctx.addPath(path); ctx.setFillColor(cg(t)); ctx.fillPath() }
            case .inset(let side, let th, let blur, let c):
                insetBand(path, bounds: bounds, side: side, thickness: CGFloat(th), blur: CGFloat(blur), color: c, in: ctx)
            case .border(let bw, let c):
                ctx.saveGState()
                ctx.addPath(path); ctx.clip()
                ctx.addPath(path); ctx.setStrokeColor(cg(c)); ctx.setLineWidth(CGFloat(bw) * 2); ctx.strokePath()
                ctx.restoreGState()
            case .outset(let by, let rad, let c):
                ctx.addPath(roundRect(box.insetBy(dx: -CGFloat(by), dy: -CGFloat(by)), CGFloat(rad), CGFloat(rad)))
                ctx.setFillColor(cg(c)); ctx.fillPath()
            case .solid(let c):
                ctx.addPath(path); ctx.setFillColor(cg(c)); ctx.fillPath()
            case .stoneNub:
                let nub = CGRect(x: w / 2 - 52, y: h / 2 - 22, width: 104, height: 44)
                let np = roundRect(nub, 22, 22)
                ctx.saveGState()
                ctx.setShadow(offset: .zero, blur: 20 * k, color: cg(SkinTokens.rgba(216, 130, 112, 0.32)))
                ctx.addPath(np); ctx.setFillColor(cg(SkinTokens.rgba(216, 130, 112, 0.32))); ctx.fillPath()
                ctx.restoreGState()
                fill(np, .radial(cx: 0.5, cy: 0.45, rx: 0.9, ry: 0.8, stops: [GradientStop(0, SkinTokens.hex("#dcb0aa")), GradientStop(0.4, SkinTokens.hex("#bd8788")),
                                                                             GradientStop(0.68, SkinTokens.hex("#9c6a64")), GradientStop(0.88, SkinTokens.hex("#5f3c36")), GradientStop(1, SkinTokens.hex("#452c27"))]), in: ctx)
                ctx.saveGState(); ctx.addPath(np); ctx.clip()
                ctx.setFillColor(cg(SkinTokens.rgba(52, 22, 18, 0.35)))
                var x = nub.minX; while x < nub.maxX { ctx.fill(CGRect(x: x, y: nub.minY, width: 2, height: nub.height)); x += 8 }
                ctx.setFillColor(cg(SkinTokens.rgba(52, 22, 18, 0.22)))
                var y = nub.minY; while y < nub.maxY { ctx.fill(CGRect(x: nub.minX, y: y, width: nub.width, height: 1.6)); y += 5.5 }
                ctx.restoreGState()
            }
        }
        if r.dim < 1 {
            // filter:brightness(dim): darken every drawn pixel, keep alpha.
            ctx.setBlendMode(.sourceAtop)
            ctx.setFillColor(UIColor(white: 0, alpha: CGFloat(1 - r.dim)).cgColor)
            ctx.fill(box.insetBy(dx: -200, dy: -200))
            ctx.setBlendMode(.normal)
            ctx.endTransparencyLayer()
        }
        ctx.restoreGState()
    }

    // MARK: case

    public static func drawCase(_ ops: [CaseRecipe.Op], rect: CGRect, in ctx: CGContext) {
        let path = CGPath(rect: rect, transform: nil)
        for op in ops {
            switch op {
            case .fill(let f): fill(path, f, in: ctx, box: rect)
            case .hardLine(let side, let w, let c):
                insetBand(path, bounds: rect, side: side, thickness: CGFloat(w), blur: 0, color: c, in: ctx)
            case .edgeFade(let side, let depth, let c):
                insetBand(path, bounds: rect, side: side, thickness: 0, blur: CGFloat(depth) * 2, color: c, in: ctx)
            case .ring(let w, let c):
                ctx.setStrokeColor(cg(c)); ctx.setLineWidth(CGFloat(w)); ctx.stroke(rect.insetBy(dx: CGFloat(w) / 2, dy: CGFloat(w) / 2))
            case .stripes(_, let period, let light, _):
                ctx.saveGState(); ctx.clip(to: rect)
                ctx.setFillColor(cg(light))
                var x = rect.minX; while x < rect.maxX { ctx.fill(CGRect(x: x, y: rect.minY, width: CGFloat(period) * 0.4, height: rect.height)); x += CGFloat(period) * 4 }
                ctx.restoreGState()
            case .grain:
                // Granite speckle: a fixed pseudo-random sprinkle (deterministic, cheap).
                ctx.saveGState(); ctx.clip(to: rect)
                var seed: UInt32 = 0x2545F491
                let n = Int(rect.width * rect.height / 900)
                for _ in 0..<min(n, 4000) {
                    seed = seed &* 1664525 &+ 1013904223
                    let x = rect.minX + CGFloat(seed % 10000) / 10000 * rect.width
                    seed = seed &* 1664525 &+ 1013904223
                    let y = rect.minY + CGFloat(seed % 10000) / 10000 * rect.height
                    let light = seed & 1 == 0
                    ctx.setFillColor(light ? UIColor(white: 1, alpha: 0.035).cgColor : UIColor(white: 0, alpha: 0.12).cgColor)
                    ctx.fill(CGRect(x: x, y: y, width: 2, height: 2))
                }
                ctx.restoreGState()
            }
        }
    }
}

/// Cached keycap bitmaps, one per (style, kind, column, hand, pressed, size, colourway, cap size).
/// Port of KeycapPainter.capBitmap's LruCache. Holo has no cap art (nil).
final class KeycapImageCache {
    private let cache = NSCache<NSString, UIImage>()
    static let pad: Double = 30
    init() { cache.countLimit = 160 }
    func purge() { cache.removeAllObjects() }

    func image(style: String, kind: KeycapRecipe.CapKind, col: Int?, right: Bool, pressed: Bool,
               w: Double, h: Double, colorway: String, capSize: Double, keyStyle: String, boardScale: CGFloat, screenScale: CGFloat) -> UIImage? {
        let key = "\(style)|\(kind.rawValue)|\(col ?? -1)|\(right)|\(pressed)|\(Int(w))x\(Int(h))|\(colorway)|\(capSize)|\(boardScale)" as NSString
        if let img = cache.object(forKey: key) { return img }
        guard let recipe = KeycapRecipe.recipe(style: style, kind: kind, col: col, right: right, pressed: pressed,
                                               w: w, h: h, colorway: colorway, capSize: capSize) else { return nil }
        let p = Self.pad
        let k = boardScale * screenScale
        let size = CGSize(width: ceil(CGFloat(w + 2 * p) * k), height: ceil(CGFloat(h + 2 * p) * k))
        guard size.width >= 1, size.height >= 1 else { return nil }
        let fmt = UIGraphicsImageRendererFormat()
        fmt.scale = 1
        fmt.opaque = false
        let tint: UInt32? = KeycapRecipe.keyTintApplies(keyStyle: keyStyle, colorway: colorway) ? SkinTokens.caseTokens(colorway).keyTint : nil
        let raw = UIGraphicsImageRenderer(size: size, format: fmt).image { rc in
            let ctx = rc.cgContext
            ctx.scaleBy(x: k, y: k)
            ctx.translateBy(x: CGFloat(p), y: CGFloat(p))
            BoardSkinRenderer.drawCap(recipe, w: w, h: h, keyTint: tint, k: k, in: ctx)
        }
        guard let cgi = raw.cgImage else { return nil }
        let img = UIImage(cgImage: cgi, scale: screenScale, orientation: .up)
        cache.setObject(img, forKey: key)
        return img
    }
}
#endif
