import XCTest
@testable import ClackpadCore

/// Search band, chin skins and stickers, fret surface metrics, the edit overlay and the landscape
/// quick row / height cap.
final class LayoutBoardExtrasTests: XCTestCase {
    // MARK: search band

    func testCloseRectSitsAtTrailingEnd() {
        let band = LRect(0, 0, 1000, 120)
        let c = SearchBandMath.closeRect(band: band)
        XCTAssertEqual(c.right, 1000 - SearchBandMath.padX)
        XCTAssertEqual(c.width, SearchBandMath.closeBox)
        XCTAssertEqual(c.centerY, 60, accuracy: 0.001)
        // A band shorter than the box shrinks it.
        XCTAssertEqual(SearchBandMath.closeRect(band: LRect(0, 0, 1000, 50)).height, 50)
        XCTAssertLessThan(SearchBandMath.textRight(band: band), c.left)
        XCTAssertEqual(SearchBandMath.textLeft(band: band), SearchBandMath.padX * 2 + SearchBandMath.iconW)
    }

    func testTailEllipsizeKeepsTheEnd() {
        let w: (String) -> Double = { Double($0.count) * 10 }
        XCTAssertEqual(SearchBandMath.tailEllipsize("short", maxWidth: 100, width: w), "short")
        let t = SearchBandMath.tailEllipsize("abcdefghijklmnop", maxWidth: 60, width: w)
        XCTAssertTrue(t.hasPrefix("…"))
        XCTAssertTrue(t.hasSuffix("nop"))
        XCTAssertLessThanOrEqual(w(t), 60)
    }

    func testKindFromMode() {
        XCTAssertNil(SearchBandMath.kind(forMode: ""))
        XCTAssertEqual(SearchBandMath.kind(forMode: "emoji"), .emoji)
        XCTAssertEqual(SearchBandMath.kind(forMode: "jot"), .jot)
        XCTAssertNil(SearchBandMath.kind(forMode: "nonsense"))
        XCTAssertEqual(SearchBandMath.cellStyle(.gif), .image)
        XCTAssertEqual(SearchBandMath.cellStyle(.dict), .pill)
    }

    func testEmojiResultsAreSquareAndScrollable() {
        let band = LRect(0, 1000, 800, 1138)
        let results = (0..<20).map { String($0) }
        let lay = SearchBandMath.layoutResults(kind: .emoji, results: results, band: band, duPerDp: 1) { _ in 0 }
        XCTAssertEqual(lay.rects.count, 20)
        let h = 138 - 2 * SearchBandMath.cellInset
        XCTAssertEqual(lay.rects[0].width, h, accuracy: 0.001)
        XCTAssertEqual(lay.rects[0].height, h, accuracy: 0.001)
        XCTAssertEqual(lay.rects[0].top, 1000 + SearchBandMath.cellInset)
        XCTAssertGreaterThan(lay.totalWidth, 800)
        let scroll = SearchBandMath.dragScroll(startScroll: 0, dx: -100, total: lay.totalWidth, viewport: 800)
        XCTAssertEqual(scroll, -100)
        XCTAssertEqual(SearchBandMath.dragScroll(startScroll: 0, dx: 100, total: lay.totalWidth, viewport: 800), 0)
        let mid = lay.rects[3]
        XCTAssertEqual(SearchBandMath.resultAt(lay, kind: .emoji, scroll: 0, x: mid.centerX, y: mid.centerY, duPerDp: 1), 3)
        XCTAssertEqual(SearchBandMath.resultAt(lay, kind: .emoji, scroll: -100, x: mid.centerX - 100, y: mid.centerY, duPerDp: 1), 3)
        XCTAssertEqual(SearchBandMath.resultAt(lay, kind: .emoji, scroll: 0, x: mid.centerX, y: 5, duPerDp: 1), -1)
    }

    func testPillResultsFollowTextWidth() {
        let band = LRect(0, 1000, 800, 1138)
        let lay = SearchBandMath.layoutResults(kind: .dict, results: ["a", "bbbb"], band: band, duPerDp: 1) { Double($0.count) * 20 }
        XCTAssertEqual(lay.rects[0].width, 20 + 2 * SearchBandMath.pillPadX, accuracy: 0.001)
        XCTAssertEqual(lay.rects[1].width, 80 + 2 * SearchBandMath.pillPadX, accuracy: 0.001)
        XCTAssertEqual(lay.rects[0].left, SearchModeMath.rowPad)
        XCTAssertTrue(SearchBandMath.layoutResults(kind: .dict, results: [], band: band, duPerDp: 1) { _ in 1 }.rects.isEmpty)
    }

    func testJotResultsUseTheJotLayout() {
        let band = LRect(0, 1000, 800, 1138)
        let lay = SearchBandMath.layoutResults(kind: .jot, results: ["Save", "Undo", "Done"], band: band, duPerDp: 2) { Double($0.count) * 10 }
        XCTAssertEqual(lay.rects.count, 3)
        XCTAssertGreaterThan(lay.jotFontDu, 0)
        XCTAssertLessThan(lay.rects[0].right, lay.rects[1].left)
    }

    // MARK: chin skin and stickers

    func testChinSkinParsing() {
        XCTAssertEqual(ChinSkin.parse(""), .none)
        XCTAssertEqual(ChinSkin.parse("fret"), .fret)
        XCTAssertEqual(ChinSkin.parse("metal"), .metal)
        XCTAssertEqual(ChinSkin.parse("leather"), .photo("leather"))
        XCTAssertEqual(ChinSkin.parse("#8f1f14"), .color(0xFF8F1F14))
        XCTAssertEqual(ChinSkin.parse("url(data:image/jpeg;base64,AAAA)"), .customImage(base64: "AAAA"))
        XCTAssertEqual(ChinSkin.parse("linear-gradient(red, blue)"), .none)
        XCTAssertEqual(ChinSkin.parse("url(data:image/png;nonsense)"), .none)
    }

    func testChinSkinTextAndScrim() {
        XCTAssertEqual(ChinSkin.photo("leather").textColor(fretColorway: "silver"), SkinTokens.hex("#efe7dc"))
        XCTAssertEqual(ChinSkin.photo("marble").textColor(fretColorway: "silver"), SkinTokens.hex("#26262c"))
        XCTAssertEqual(ChinSkin.metal.textColor(fretColorway: "silver"), SkinTokens.hex("#f0f2f5"))
        XCTAssertEqual(ChinSkin.fret.textColor(fretColorway: "gold"), SkinTokens.hex("#1a1a1a"))
        XCTAssertEqual(ChinSkin.fret.textColor(fretColorway: "violet"), SkinTokens.hex("#ffffff"))
        XCTAssertNil(ChinSkin.none.textColor(fretColorway: "silver"))
        XCTAssertNil(ChinSkin.color(0xFF000000).textColor(fretColorway: "silver"))
        for n in ChinSkin.builtinPhotos {
            XCTAssertNotNil(ChinSkin.scrim(n))
            XCTAssertTrue(FileManager.default.fileExists(atPath: Resources.forTests().url(ChinSkin.assetPath(n)).path), n)
        }
        XCTAssertNil(ChinSkin.scrim("nope"))
    }

    func testCoverRectIsBottomAnchoredAndCentred() {
        let chin = LRect(0, 100, 1000, 220)
        let r = ChinSkin.coverRect(imageW: 500, imageH: 500, in: chin)
        XCTAssertEqual(r.width, 1000, accuracy: 0.001)
        XCTAssertEqual(r.bottom, 220, accuracy: 0.001)
        XCTAssertEqual(r.left, 0, accuracy: 0.001)
        let wide = ChinSkin.coverRect(imageW: 4000, imageH: 100, in: chin)
        XCTAssertEqual(wide.height, 120, accuracy: 0.001)
        XCTAssertEqual(wide.centerX, 500, accuracy: 0.001)
    }

    func testStickerParsingAndPlacement() {
        XCTAssertTrue(ChinSticker.parse("").isEmpty)
        XCTAssertTrue(ChinSticker.parse("not json").isEmpty)
        let s = ChinSticker.parse(#"[{"e":"⭐","x":0.25,"y":0.75,"s":1.5,"r":30},{"e":""},{"e":"🔥"},{"x":1}]"#)
        XCTAssertEqual(s.count, 2)
        XCTAssertEqual(s[0], ChinSticker(emoji: "⭐", x: 0.25, y: 0.75, scale: 1.5, rotation: 30))
        XCTAssertEqual(s[1], ChinSticker(emoji: "🔥"))
        let c = s[0].center(boardWidth: 1637, chin: LRect(0, 700, 1637, 820))
        XCTAssertEqual(c.x, 0.25 * 1637, accuracy: 0.001)
        XCTAssertEqual(c.y, 700 + 0.75 * 120, accuracy: 0.001)
        // The codec the settings app writes round-trips.
        let raw = ChinStickerCodec.adding("🎮", to: "[]")
        XCTAssertEqual(ChinSticker.parse(raw).first?.emoji, "🎮")
    }

    func testBoardConfigReadsChinPrefs() {
        let p = Prefs(store: InMemoryPrefStore())
        p.set("chin_bg", "carbon"); p.set("chin_stickers", #"[{"e":"⭐"}]"#)
        let c = BoardConfig(prefs: p)
        XCTAssertEqual(ChinSkin.parse(c.chinBg), .photo("carbon"))
        XCTAssertEqual(ChinSticker.parse(c.chinStickers).count, 1)
        XCTAssertEqual(BoardConfig().chinStickers, "[]")
    }

    // MARK: frets

    func portrait() -> PortraitGeometry { PortraitLayout.compute(PortraitGeometryInput()) }

    func testFretLayoutBuilder() {
        let g = portrait()
        let keys = [FretBoard.LetterKey(letter: "Q", row: 0, centerX: 100), FretBoard.LetterKey(letter: "a", row: 1, centerX: 200),
                    FretBoard.LetterKey(letter: "m", row: 2, centerX: 300), FretBoard.LetterKey(letter: "1", row: 0, centerX: 5),
                    FretBoard.LetterKey(letter: "z", row: 7, centerX: 5)]
        let lay = FretBoard.layout(g, keyStyle: "soft", letters: keys, scale: 0.5)
        XCTAssertEqual(lay.bands.count, 3)
        XCTAssertEqual(lay.bands[0].y, Double(g.fr1Y))
        XCTAssertEqual(lay.bands[2].belowH, Double(g.r3H))
        XCTAssertEqual(lay.letterBand[16], 0)   // q
        XCTAssertEqual(lay.letterCx[16], 100)
        XCTAssertEqual(lay.letterBand[0], 1)    // a
        XCTAssertEqual(lay.letterBand[12], 2)   // m
        XCTAssertEqual(lay.letterBand[25], -1)  // z had an invalid row
        XCTAssertEqual(lay.minSegW, 88, accuracy: 0.001)   // 44 pt at 0.5 pt per du
        XCTAssertGreaterThan(lay.bands[0].x0, Double(g.keyAreaL))
        XCTAssertTrue(FretBoard.layout(g, keyStyle: "katli", letters: keys, scale: 0.5).bands.isEmpty)
        XCTAssertTrue(FretBoard.layout(g, keyStyle: "soft", letters: keys, scale: 0).bands.isEmpty)
    }

    func testFretPlacementEndToEnd() {
        let g = portrait()
        let keys = "qwertyuiop".enumerated().map { FretBoard.LetterKey(letter: Character(String($1)), row: 0, centerX: Double(g.keyAreaL + 100 + $0 * 130)) }
        let lay = FretBoard.layout(g, keyStyle: "soft", letters: keys, scale: 0.4)
        let cfg = FretSuggestionModel.FretConfig()
        let segs = FretSuggestionModel.assign(["the", "that"], prefixLen: 1, layout: lay, cfg: cfg) { Double($0.count) * 30 }
        XCTAssertEqual(segs.count, 2)
        let plate = FretBoard.plateRect(segs[0], lay, cfg, scale: 0.4)
        let hit = FretBoard.tapHit(segs, lay, cfg, scale: 0.4, x: plate.centerX, y: plate.centerY)
        XCTAssertEqual(hit, 0)
        XCTAssertEqual(FretBoard.tapHit(segs, lay, cfg, scale: 0.4, x: plate.centerX, y: plate.bottom + 300), -1)
        var flick = cfg; flick.gesture = "flick-up"
        XCTAssertEqual(FretBoard.tapHit(segs, lay, flick, scale: 0.4, x: plate.centerX, y: plate.centerY), -1)
        XCTAssertEqual(FretBoard.tapHit(segs, lay, flick, scale: 0.4, x: plate.centerX, y: plate.centerY, anyGesture: true), 0)
    }

    func testFretConfigFromSpecAndCandidates() {
        var spec = SuggestionSurfaceSpec(surface: "frets", fontSizeSp: 14, colorRole: "accent", maxCandidates: 9, placement: [0, 2],
                                         gesture: "both", showOnLandscape: false, acceptSource: "strip")
        spec.keepStrip = false; spec.look = "text"
        let c = FretSuggestionModel.FretConfig(spec: spec)
        XCTAssertEqual(c.fontSize, 14)
        XCTAssertEqual(c.maxCandidates, FretSuggestionModel.maxCandidates)
        XCTAssertEqual(c.placement, [0, 2])
        XCTAssertTrue(c.replaceStrip); XCTAssertTrue(c.textLook); XCTAssertTrue(c.tapEnabled); XCTAssertTrue(c.flickEnabled)
        XCTAssertEqual(FretBoard.candidates(["Hello", "help", "held"], typed: "hello"), ["help", "held"])
        XCTAssertEqual(FretBoard.candidates(["a", "b"], typed: ""), ["a", "b"])
    }

    func testFretPlateMetricsAreBounded() {
        let cfg = FretSuggestionModel.FretConfig()
        let h = FretBoard.plateHeightPt(cfg, bandH: 28, scale: 0.5)
        XCTAssertGreaterThanOrEqual(h, 14); XCTAssertLessThanOrEqual(h, 14 + FretBoard.extraPt)
        let extra = FretBoard.extraTotalDu(cfg, bandH: 28, scale: 0.5)
        XCTAssertGreaterThanOrEqual(extra, 0); XCTAssertLessThanOrEqual(extra, FretBoard.extraPt / 0.5)
        var text = cfg; text.look = "text"
        XCTAssertGreaterThanOrEqual(FretBoard.upDu(text, bandH: 28, scale: 0.5), extra / 2)
        XCTAssertTrue(FretBoard.isFlick(cfg, dx: 2, dy: -60, scale: 0.5))
        XCTAssertFalse(FretBoard.isFlick(cfg, dx: 80, dy: -60, scale: 0.5))
    }

    // MARK: edit overlay

    func testEditOverlayLayoutFitsTheSheet() {
        let L = EditOverlayMath.layout(width: 400, boardHeight: 800, selectMode: false, unit: .char, clips: ["one", "two"]) { Double($0.count) * 7 }
        XCTAssertEqual(L.scale, 400.0 / 1637.0, accuracy: 0.0001)
        XCTAssertEqual(L.sheetTop + L.sheetHeight, 800, accuracy: 0.001)
        XCTAssertEqual(L.unitChips.count, 4)
        XCTAssertEqual(L.arrows.count, 4)
        XCTAssertEqual(L.jump.count, 4); XCTAssertEqual(L.select.count, 4); XCTAssertEqual(L.delete.count, 3); XCTAssertEqual(L.clipboard.count, 6)
        for b in L.allButtons { XCTAssertGreaterThanOrEqual(b.rect.height, EditOverlayMath.minTarget); XCTAssertLessThanOrEqual(b.rect.right, 400) }
        XCTAssertEqual(L.clipItems.count, 2)
        XCTAssertEqual(L.maxScroll, max(L.contentHeight - 800, 0), accuracy: 0.001)
        // A short board scrolls.
        let short = EditOverlayMath.layout(width: 400, boardHeight: 200, selectMode: false, unit: .char, clips: []) { _ in 0 }
        XCTAssertEqual(short.sheetHeight, 200)
        XCTAssertGreaterThan(short.maxScroll, 0)
        XCTAssertEqual(short.sheetTop, 0)
    }

    func testEditOverlaySelectModeDropsDoc() {
        let L = EditOverlayMath.layout(width: 400, boardHeight: 800, selectMode: true, unit: .doc, clips: []) { _ in 0 }
        XCTAssertEqual(L.unitChips.map { $0.id }, [.char, .word, .line])
        XCTAssertEqual(L.unit, .line)
        let many = EditOverlayMath.layout(width: 400, boardHeight: 800, selectMode: false, unit: .char,
                                          clips: (0..<12).map { "clip number \($0)" }) { Double($0.count) * 9 }
        XCTAssertEqual(many.clipItems.count, EditOverlayMath.maxClips)
        XCTAssertGreaterThan(many.clipMaxScroll, 0)
    }

    func testEditOverlayContentY() {
        XCTAssertEqual(EditOverlayMath.contentY(10, bodyStartY: 70, scrollY: 30), 10)
        XCTAssertEqual(EditOverlayMath.contentY(100, bodyStartY: 70, scrollY: 30), 130)
    }

    func testEditOverlayEvents() {
        XCTAssertEqual(EditOverlayMath.arrowEvents("left", selecting: false, unit: .char), [.cursorMove(dx: -1, dy: 0)])
        XCTAssertEqual(EditOverlayMath.arrowEvents("right", selecting: false, unit: .line), [.cursorMove(dx: 1, dy: 0)])
        XCTAssertEqual(EditOverlayMath.arrowEvents("down", selecting: false, unit: .word), [.cursorMove(dx: 0, dy: 1)])
        XCTAssertEqual(EditOverlayMath.arrowEvents("left", selecting: false, unit: .word), [.token("edit:word:-1")])
        XCTAssertEqual(EditOverlayMath.arrowEvents("right", selecting: false, unit: .doc), [.token("edit:doc:end")])
        XCTAssertEqual(EditOverlayMath.arrowEvents("up", selecting: true, unit: .word), [.selectDrag(granularity: "line", direction: -1)])
        XCTAssertEqual(EditOverlayMath.arrowEvents("right", selecting: true, unit: .word), [.selectDrag(granularity: "word", direction: 1)])
        XCTAssertEqual(EditOverlayMath.events(.home, selecting: false), [.fnKey("home")])
        XCTAssertEqual(EditOverlayMath.events(.pageDown, selecting: true), [.token("edit:select:pgdn")])
        XCTAssertEqual(EditOverlayMath.events(.selectAll, selecting: false), [.ctrlCombo("a")])
        XCTAssertEqual(EditOverlayMath.events(.clipboard("v"), selecting: false), [.ctrlCombo("v")])
        XCTAssertEqual(EditOverlayMath.events(.clipboard("note"), selecting: false), [.token("edit:note")])
        XCTAssertEqual(EditOverlayMath.events(.deleteWord(-1), selecting: false), [.token("edit:delete:word:-1")])
        XCTAssertEqual(EditOverlayMath.pasteEvent("hi"), .quickPullPicked(token: "clip", value: "hi"))
    }

    // MARK: landscape quick row and height cap

    func testQuickRowTokensAndLayout() {
        XCTAssertEqual(LandportQuickRow.forConsole(["shift", "emoji", "ctrl", "tools", "emoji", "sym", "pad", "clip"]), ["emoji", "tools", "clip"])
        let lay = LandportQuickRow.Layout(tokenCount: 3, rowW: 1000, rowH: 100)
        XCTAssertFalse(lay.scrolls)
        XCTAssertEqual(lay.tileW, LandportQuickRow.maxTileW)
        XCTAssertEqual(lay.tileAt(lay.tileRect(1).centerX), 1)
        XCTAssertEqual(lay.tileAt(2), -1)
        let wide = LandportQuickRow.Layout(tokenCount: 12, rowW: 1000, rowH: 100)
        XCTAssertTrue(wide.scrolls)
        XCTAssertTrue(wide.moreRight(0)); XCTAssertFalse(wide.moreLeft(0))
        XCTAssertTrue(wide.shown(0)); XCTAssertFalse(wide.shown(11))
        XCTAssertEqual(wide.clamp(10_000), wide.maxScroll)
        XCTAssertTrue(wide.shown(11, scroll: wide.scrollToReveal(11, 0)))
    }

    func testQuickRowGeometryCarvesTheStrip() {
        var i = LandportInput(); i.quickRow = true
        let g = LandportLayout.compute(i)
        XCTAssertNotNil(g.quickRowRect)
        XCTAssertLessThan(g.stripRect.height, g.stripFullRect.height)
        XCTAssertLessThanOrEqual(g.stripRect.bottom, g.quickRowRect!.top)
        var lin = i; lin.landLayout = "linear"
        XCTAssertNotNil(LandportLayout.compute(lin).quickRowRect)
        XCTAssertNil(LandportLayout.compute(LandportInput()).quickRowRect)
    }

    func testLandscapeHeightCap() {
        var i = LandportInput(); i.keyH = 2.0
        let full = LandportLayout.compute(i)
        let scale = 400.0 / Double(LandportLayout.LW)
        // Plenty of screen: untouched.
        XCTAssertEqual(LandportLayout.computeCapped(i, scale: scale, screenHeight: 5000).kbh, full.kbh)
        // A short screen: capped to 70% of it, not below the old maximum.
        let screen = 100.0
        let capped = LandportLayout.computeCapped(i, scale: scale, screenHeight: screen)
        XCTAssertLessThan(capped.kbh, full.kbh)
        XCTAssertLessThanOrEqual(Double(capped.kbh) * scale, screen * LandportLayout.maxScreenFrac + 1)
        var old = LandportInput(); old.keyH = LandportLayout.oldKeyHMax
        XCTAssertEqual(LandportLayout.computeCapped(old, scale: scale, screenHeight: 10).kbh, LandportLayout.compute(old).kbh)
        var tiny = i
        let floor = LandportLayout.computeCapped(tiny, scale: scale, screenHeight: 1)
        tiny.keyH = LandportLayout.oldKeyHMax
        XCTAssertEqual(floor.kbh, LandportLayout.compute(tiny).kbh)
    }
}
