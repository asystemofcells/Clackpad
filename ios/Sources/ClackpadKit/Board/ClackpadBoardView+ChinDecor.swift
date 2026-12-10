#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Chin skins (`chin_bg`) and emoji stickers (`chin_stickers`). Port of CasePainter.renderChinSkin /
/// drawChinPhoto / drawChinStickers. The background is part of the cached deck image; the stickers
/// and the skin's engraved-text colour are drawn live by `drawChin`.
extension ClackpadBoardView {
    /// The image behind a photo skin: one of the bundled `skins/*.jpg` or the user's imported photo.
    func chinImage() -> UIImage? {
        switch chinSkin {
        case .photo(let name):
            if let i = chinPhotos[name] { return i }
            guard let d = Resources.shared.data(ChinSkin.assetPath(name)), let i = UIImage(data: d) else { return nil }
            chinPhotos[name] = i
            return i
        case .customImage(let b64):
            if let i = chinPhotos["custom"] { return i }
            guard let d = Data(base64Encoded: b64, options: .ignoreUnknownCharacters), let i = UIImage(data: d) else { return nil }
            chinPhotos["custom"] = i
            return i
        default:
            return nil
        }
    }

    /// Fills the chin band `r` for a non-empty `chin_bg`. Returns false when there is no skin (the
    /// caller draws the colourway chin). An unreadable photo falls back to the colourway's chin colour.
    @discardableResult
    func drawChinSkinBackground(_ ctx: CGContext, rect r: CGRect) -> Bool {
        let path = CGPath(rect: r, transform: nil)
        let fallback = { [self] in
            ctx.setFillColor(C.cg(caseTokens.chinBg)); ctx.fill(r)
        }
        switch chinSkin {
        case .none:
            return false
        case .fret:
            C.fill(path, ChinSkin.fretFill(cfg.fretColorway).fill, in: ctx)
        case .metal:
            C.fill(path, ChinSkin.metalFill, in: ctx)
            // Brushed hairlines: 1 du lines every 4 du.
            ctx.setFillColor(C.cg(SkinTokens.rgba(255, 255, 255, 0.06)))
            var x = r.minX
            while x < r.maxX { ctx.fill(CGRect(x: x, y: r.minY, width: 1, height: r.height)); x += 4 }
        case .photo(let name):
            guard let img = chinImage() else { fallback(); return true }
            drawChinPhoto(ctx, img, in: r)
            if let scrim = ChinSkin.scrim(name) { C.fill(path, scrim, in: ctx) }
        case .customImage:
            guard let img = chinImage() else { fallback(); return true }
            drawChinPhoto(ctx, img, in: r)
        case .color(let c):
            ctx.setFillColor(C.cg(c)); ctx.fill(r)
        }
        return true
    }

    /// CSS `cover`, bottom-anchored.
    func drawChinPhoto(_ ctx: CGContext, _ img: UIImage, in r: CGRect) {
        let cr = ChinSkin.coverRect(imageW: Double(img.size.width), imageH: Double(img.size.height),
                                    in: LRect(Double(r.minX), Double(r.minY), Double(r.maxX), Double(r.maxY)))
        ctx.saveGState()
        ctx.clip(to: r)
        img.draw(in: CGRect(x: cr.left, y: cr.top, width: cr.width, height: cr.height))
        ctx.restoreGState()
    }

    /// The engraved-label colour a matched skin declares, else nil.
    var chinSkinTextColor: UInt32? { chinSkin.textColor(fretColorway: cfg.fretColorway) }

    /// `drawChinStickers`: emoji at (x * board width, chin top + y * chin height), rotated then scaled about
    /// their own centre. Only drawn when no dot-matrix mode owns the band.
    func drawChinStickers(_ ctx: CGContext, chin r: CGRect) {
        guard !chinStickerList.isEmpty else { return }
        let lr = LRect(Double(r.minX), Double(r.minY), Double(r.maxX), Double(r.maxY))
        for st in chinStickerList {
            let c = st.center(boardWidth: Double(geo.kbw), chin: lr)
            ctx.saveGState()
            ctx.translateBy(x: CGFloat(c.x), y: CGFloat(c.y))
            ctx.rotate(by: CGFloat(st.rotation * .pi / 180))
            ctx.scaleBy(x: CGFloat(st.scale), y: CGFloat(st.scale))
            drawText(ctx, st.emoji, size: CGFloat(ChinSticker.fontSize), bold: false, color: 0xFFFFFFFF, alpha: 1, center: .zero,
                     shadow: SkinTokens.rgba(0, 0, 0, ChinSticker.shadowAlpha), shadowBlur: CGFloat(ChinSticker.shadowBlur))
            ctx.restoreGState()
        }
    }
}
#endif
