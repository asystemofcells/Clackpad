import XCTest
@testable import ClackpadCore

final class SettingsModelSchemaTests: XCTestCase {
    func testIdsAreUnique() {
        let ids = SettingsSchema.all.map(\.id)
        XCTAssertEqual(ids.count, Set(ids).count, "duplicate ids: \(ids.filter { id in ids.filter { $0 == id }.count > 1 })")
    }

    func testEverySectionHasRows() {
        for s in SettingsSection.allCases { XCTAssertFalse(SettingsSchema.specs(in: s).isEmpty, s.rawValue) }
    }

    /// Defaults and slider bounds match the Android sources (PrefTypes.RANGES, KbConfig defaults).
    func testAndroidDefaultsAndRanges() {
        let p = Prefs(store: InMemoryPrefStore())
        func def(_ k: String) -> Any? { SettingsSchema.effectiveDefault(SettingsSchema.spec(forKey: k)!, prefs: p) }
        XCTAssertEqual(def("key_h") as? Double, 1.2)
        XCTAssertEqual(def("longpress_ms") as? Int, 400)
        XCTAssertEqual(def("dbltap_ms") as? Int, 300)
        XCTAssertEqual(def("haptics_intensity_int") as? Int, 7)
        XCTAssertEqual(def("colorway") as? String, "black")
        XCTAssertEqual(def("glow_color") as? String, "#8E7BFF")
        XCTAssertEqual(def("translate_lang") as? String, "es")
        XCTAssertEqual(def("clip_expiry") as? String, "24h")
        XCTAssertEqual(def("vernacular_on") as? Bool, true)
        XCTAssertEqual(def("gest_2up") as? String, "volume")
        let androidRanges: [String: ClosedRange<Double>] = [
            "batt_high": 30...90, "batt_low": 5...40, "cap_size": 0.75...1.15, "chin_h": 24...200, "dbltap_ms": 150...500,
            "fret_h": 12...80, "glide_len": 0.4...2.0, "glyph_bright": 0.3...1.0, "hap_del": 0...10, "hap_key": 0...10,
            "haptics_intensity_int": 0...10, "key_h": 0.6...2.0, "land_split": 0.7...1.3, "longpress_ms": 150...600,
            "pad_accel": 0...1, "pad_bloom_size": 1.5...4.0, "pad_gap_bottom": 0...120, "pad_gap_top": 0...120,
            "pad_sens": 0.4...2.2, "row_gap": 0...60, "sugg_mag": 0...1.6, "sugg_size": 0.8...1.6,
        ]
        for (k, r) in androidRanges { XCTAssertEqual(SettingsSchema.spec(forKey: k)?.range, r, k) }
    }

    func testDynamicDefaults() {
        let p = Prefs(store: InMemoryPrefStore())
        let qp = SettingsSchema.spec(forKey: "quick_pull_fx")!
        XCTAssertEqual(SettingsSchema.effectiveDefault(qp, prefs: p) as? String, "smoke")
        p.set("colorway", "silver")
        XCTAssertEqual(SettingsSchema.effectiveDefault(qp, prefs: p) as? String, "fog")
        p.set("colorway", "red")
        XCTAssertEqual(SettingsSchema.effectiveDefault(qp, prefs: p) as? String, "glow")
        let bloom = SettingsSchema.spec(forKey: "pad_bloom_size")!
        XCTAssertEqual(SettingsSchema.effectiveDefault(bloom, prefs: p) as? Double, 2.4)
        p.set("pad_bloom", "pad")
        XCTAssertEqual(SettingsSchema.effectiveDefault(bloom, prefs: p) as? Double, 3.2)
    }

    func testVisibilityConditions() {
        let p = Prefs(store: InMemoryPrefStore())
        let fret = SettingsSchema.spec("fret_h")!, gap = SettingsSchema.spec("row_gap")!
        XCTAssertTrue(fret.visibleWhen.holds(p)); XCTAssertFalse(gap.visibleWhen.holds(p))
        p.set("key_style", "holo")
        XCTAssertFalse(fret.visibleWhen.holds(p)); XCTAssertTrue(gap.visibleWhen.holds(p))
        let caps = SettingsSchema.spec("caps_color")!
        XCTAssertFalse(caps.visibleWhen.holds(p))
        p.set("caps_mode", "caps")
        XCTAssertTrue(caps.visibleWhen.holds(p))
    }

    func testImpossibleSettingsCarryAReason() {
        for s in SettingsSchema.all where !s.availability.isUsable {
            XCTAssertNotNil(s.availability.reason, s.id)
            XCTAssertFalse(s.availability.reason!.isEmpty, s.id)
        }
        XCTAssertFalse(SettingsSchema.spec("float_mode")!.availability.isUsable)
        XCTAssertFalse(SettingsSchema.spec("perpetual_on")!.availability.isUsable)
        XCTAssertFalse(SettingsSchema.spec("app_profiles")!.availability.isUsable)
        XCTAssertFalse(SettingsSchema.spec("native_keyboard")!.availability.isShown)
        // Volume is not offered as a gesture action on iOS.
        if case let .choice(_, opts, _) = SettingsSchema.spec("gest_2up")!.kind {
            XCTAssertFalse(opts.contains { $0.value == "volume" })
        } else { XCTFail() }
    }

    func testProGating() {
        let glow = SettingsSchema.spec("glow_color")!
        XCTAssertFalse(ProPerks.requiresPro(glow, value: "#5aa0ff"))  // preset, any case
        XCTAssertTrue(ProPerks.requiresPro(glow, value: "#123456"))   // custom colour
        XCTAssertTrue(ProPerks.requiresPro(SettingsSchema.spec("auto_translate")!, value: "sentence"))
        XCTAssertFalse(ProPerks.requiresPro(SettingsSchema.spec("layout")!, value: "dvorak"))
        XCTAssertTrue(ProPerks.requiresPro(SettingsSchema.spec("chin_on")!, value: nil))
    }
}

final class SettingsModelSearchTests: XCTestCase {
    func testSynonymFindsHaptics() {
        let hits = SettingsSearch.search("vibration")
        XCTAssertTrue(hits.contains { $0.title == "Vibrate on keypress" })
        XCTAssertTrue(hits.contains { $0.title == "Haptics intensity" })
    }

    func testPrefixAndAllWordsMustMatch() {
        XCTAssertTrue(SettingsSearch.search("dvor").contains { $0.title == "Keyboard Layout" })
        XCTAssertTrue(SettingsSearch.search("colour blind").contains { $0.title == "Colour-Blind Preview" })
        XCTAssertTrue(SettingsSearch.search("zzzz qwerty").isEmpty)
    }

    func testTitleMatchesRankFirst() {
        let hits = SettingsSearch.search("snippets")
        XCTAssertEqual(hits.first?.title, "Snippets")
    }

    func testOtherScreensAreSearchable() {
        XCTAssertEqual(SettingsSearch.search("thesaurus").first?.destination, .dictionary)
        XCTAssertTrue(SettingsSearch.search("wpm").contains { $0.destination == .analytics })
        XCTAssertTrue(SettingsSearch.search("purchase").contains { $0.destination == .pro })
    }

    func testUnavailableResultsSayWhy() {
        let hit = SettingsSearch.search("floating keyboard").first { $0.title == "Floating keyboard" }
        XCTAssertNotNil(hit?.unavailableReason)
    }

    func testEmptyQuery() { XCTAssertTrue(SettingsSearch.search("   ").isEmpty) }
}

final class SettingsModelCodecTests: XCTestCase {
    func testWordLists() {
        XCTAssertEqual(WordListCodec.fromLines("Clackpad\nbad word\nasystemofcells\nclackpad\n"), "clackpad,asystemofcells")
        XCTAssertEqual(WordListCodec.adding("Gonna", to: "ok"), "ok,gonna")
        XCTAssertNil(WordListCodec.adding("ok", to: "ok"))
        XCTAssertNil(WordListCodec.adding("n0pe", to: ""))
        XCTAssertEqual(WordListCodec.removing("ok", from: "ok,gonna"), "gonna")
    }

    func testCorrectionRules() {
        var rules = CorrectionRulesCodec.parse(#"{"teh":"the","bad 1":"x","same":"same","Definately":"definitely"}"#)
        XCTAssertEqual(rules.map(\.typo), ["definately", "teh"])
        switch CorrectionRulesCodec.with(rules, typo: "adn", fix: "and") {
        case .success(let r): rules = r
        case .failure: XCTFail()
        }
        XCTAssertEqual(rules.count, 3)
        if case .failure(let e) = CorrectionRulesCodec.with(rules, typo: "x", fix: "x") { XCTAssertEqual(e.problem, .same) } else { XCTFail() }
        if case .failure(let e) = CorrectionRulesCodec.with(rules, typo: "a b", fix: "x") { XCTAssertEqual(e.problem, .badTypo) } else { XCTFail() }
        let json = CorrectionRulesCodec.encode(CorrectionRulesCodec.without(rules, typo: "teh"))
        XCTAssertEqual(json, #"{"adn":"and","definately":"definitely"}"#)
    }

    func testCtrlCombos() {
        let order = CtrlComboCodec.ctrlCommands.map(\.action)
        var m = CtrlComboCodec.letters("", shiftTier: false)
        XCTAssertEqual(m["copy"], "c")
        let r = CtrlComboCodec.assign("c", to: "paste", in: m, order: order)
        m = r.map
        XCTAssertNil(m["copy"]); XCTAssertEqual(m["paste"], "c")
        XCTAssertEqual(CtrlComboCodec.letters(r.json, shiftTier: false)["paste"], "c")
        XCTAssertTrue(CtrlComboCodec.letters("", shiftTier: true).isEmpty)
    }

    func testRowItems() {
        XCTAssertEqual(RowItemsCodec.current(rowItems: "", stripOrder: nil), RowItemsCodec.defaultRow.split(separator: ",").map(String.init))
        XCTAssertEqual(RowItemsCodec.current(rowItems: "shift,sym,emoji,tools,pad,clip,punct,ctrl,alt", stripOrder: nil).last, "alt")
        XCTAssertTrue(RowItemsCodec.current(rowItems: "shift,sym,emoji,tools,pad,clip,punct,ctrl,alt", stripOrder: nil).contains("fn"))
        let row = RowItemsCodec.current(rowItems: "", stripOrder: nil)
        XCTAssertTrue(RowItemsCodec.placementOK(row))
        // The default row is full: 4 tiles each side of the pad.
        XCTAssertNil(RowItemsCodec.adding("gif", to: row))
        // Free a left slot: "gif" cannot go at the end (right side full), so it lands left of the pad.
        let lighter = RowItemsCodec.removing(at: row.firstIndex(of: "sym")!, from: row)
        let added = RowItemsCodec.adding("gif", to: lighter)!
        XCTAssertTrue(RowItemsCodec.placementOK(added))
        XCTAssertLessThan(added.firstIndex(of: "gif")!, added.firstIndex(of: "pad")!)
        XCTAssertNil(RowItemsCodec.adding("gif", to: lighter + []).flatMap { RowItemsCodec.adding("gif", to: $0) })   // no duplicates
        XCTAssertNil(RowItemsCodec.moving(from: 0, to: 8, in: row))                       // 3 left + 5 right breaks the rule
        XCTAssertNotNil(RowItemsCodec.moving(from: 0, to: 2, in: row))
        let noPad = RowItemsCodec.removing(at: row.firstIndex(of: "pad")!, from: row)
        XCTAssertEqual(noPad.count, 10)
        XCTAssertFalse(noPad.contains("pad"))
    }

    func testNavTabs() {
        XCTAssertEqual(NavTabsCodec.current(""), NavTabsCodec.defaultTabs)
        let full = NavTabsCodec.current("")
        XCTAssertEqual(NavTabsCodec.toggling("jot", in: full), full)            // already 7
        XCTAssertEqual(NavTabsCodec.toggling("clip", in: full).count, 6)
    }

    func testSnippets() {
        let s = SnippetsCodec.decode("/addr=221B Baker Street\nbad line\n=x\n/sig = Sent {date}")
        XCTAssertEqual(s.count, 2)
        XCTAssertEqual(s[1].expansion, "Sent {date}")
        XCTAssertEqual(SnippetsCodec.encode(s), "/addr=221B Baker Street\n/sig=Sent {date}")
    }

    func testCustomGrid() {
        let def = CustomGridCodec.defaultGrid(layout: "qwerty", ortho: false)
        XCTAssertEqual(def[2], "Z|X|C|V|space|space|B|N|M|enter")
        XCTAssertTrue(CustomGridCodec.validate(def).0)
        XCTAssertEqual(CustomGridCodec.validate(["ABC"]).1, "23 letters unplaced: D,E,F,G,H,I,J,K,L,M,N,O,P,Q,R,S,T,U,V,W,X,Y,Z")
        XCTAssertEqual(CustomGridCodec.validate(["AA"]).1, "letter A appears more than once")
        XCTAssertEqual(CustomGridCodec.validate(["A|foo"]).1, "invalid cell \"foo\"")
        XCTAssertEqual(CustomGridCodec.decode(CustomGridCodec.encode(def)), def)
    }

    func testChinStickers() {
        let s = ChinStickerCodec.adding("⭐", to: "[]")
        XCTAssertEqual(ChinStickerCodec.count(s), 1)
        XCTAssertEqual(ChinStickerCodec.count(ChinStickerCodec.adding("🔥", to: s)), 2)
    }

    func testCompanionWrites() {
        let p = Prefs(store: InMemoryPrefStore())
        p.set("layout_geometry", "ortho")
        let c = SettingsEffects.companions(key: "layout_geometry", value: "custom", prefs: p)
        XCTAssertEqual(c.first?.0, "layout_geometry_before_custom"); XCTAssertEqual(c.first?.1 as? String, "ortho")
        XCTAssertEqual(SettingsEffects.companions(key: "gest_3up", value: "undo", prefs: p).first?.0, "gest_3up_action")
        XCTAssertTrue(SettingsEffects.companions(key: "gest_3up", value: "none", prefs: p).isEmpty)
    }
}

final class SettingsModelLifecycleTests: XCTestCase {
    func export(_ prefs: [String: Any]) -> Data {
        try! JSONSerialization.data(withJSONObject: ["clackpad_config": 1, "prefs": prefs])
    }

    func testHistoryRotatesAndStripsBookkeeping() {
        let p = Prefs(store: InMemoryPrefStore())
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        XCTAssertTrue(ConfigHistory.snapshot(prefs: p, export: export(["colorway": ["t": "s", "v": "red"]]), now: t0))
        XCTAssertFalse(ConfigHistory.snapshot(prefs: p, export: export(["colorway": ["t": "s", "v": "red"]]), now: t0))
        let withHist = export(["colorway": ["t": "s", "v": "grey"], "cfg_hist_1": ["t": "s", "v": "x"], "pro_unlocked": ["t": "b", "v": true]])
        XCTAssertTrue(ConfigHistory.snapshot(prefs: p, export: withHist, now: t0.addingTimeInterval(60)))
        let cps = ConfigHistory.checkpoints(prefs: p)
        XCTAssertEqual(cps.count, 2)
        XCTAssertTrue(cps[0].json.contains("grey")); XCTAssertFalse(cps[0].json.contains("cfg_hist")); XCTAssertFalse(cps[0].json.contains("pro_unlocked"))
        XCTAssertTrue(cps[1].json.contains("red"))
        XCTAssertEqual(cps[1].date, t0)
    }

    func testRestoreDefaultsKeepsEntitlement() {
        let p = Prefs(store: InMemoryPrefStore(["pro_unlocked": true, "colorway": "red", "kb_seen": NSNumber(value: 5)]))
        ConfigHistory.restoreDefaults(prefs: p)
        XCTAssertTrue(p.bool("pro_unlocked", false)); XCTAssertNil(p.optionalString("colorway")); XCTAssertEqual(p.long("kb_seen", 0), 5)
    }

    func testRelativeTime() {
        let now = Date(timeIntervalSince1970: 100_000)
        XCTAssertEqual(ConfigHistory.relativeTime(now, now: now), "just now")
        XCTAssertEqual(ConfigHistory.relativeTime(now.addingTimeInterval(-3 * 3600), now: now), "3 hours ago")
        XCTAssertEqual(ConfigHistory.relativeTime(nil, now: now), "previously")
    }

    func testFarewellPolicy() {
        let p = Prefs(store: InMemoryPrefStore())
        let start = Date(timeIntervalSince1970: 1_000_000)
        XCTAssertFalse(FarewellPolicy.update(prefs: p, enabled: true, now: start))
        XCTAssertTrue(p.bool("ime_ever_enabled", false))
        // Turned off within the first hour: no farewell.
        XCTAssertFalse(FarewellPolicy.update(prefs: p, enabled: false, now: start.addingTimeInterval(60)))
        XCTAssertFalse(FarewellPolicy.update(prefs: p, enabled: true, now: start.addingTimeInterval(120)))
        XCTAssertTrue(FarewellPolicy.update(prefs: p, enabled: false, now: start.addingTimeInterval(7200)))
        p.set("farewell_shown_ms", Int64(start.addingTimeInterval(7200).timeIntervalSince1970 * 1000))
        p.set("farewell_pending", false)
        XCTAssertFalse(FarewellPolicy.update(prefs: p, enabled: false, now: start.addingTimeInterval(7300)))
    }

    func testKeyboardEnablement() {
        XCTAssertTrue(KeyboardEnablement.isListed(appleKeyboards: ["en_US@sw=QWERTY", "com.asoc.clackpad.keyboard"], extensionBundleID: "com.asoc.clackpad.keyboard"))
        XCTAssertFalse(KeyboardEnablement.isListed(appleKeyboards: ["en_US"], extensionBundleID: "com.asoc.clackpad.keyboard"))
        XCTAssertEqual(KeyboardEnablement.state(listed: true, seenMs: 0, fullAccessReported: false), .addedNoFullAccess)
        XCTAssertEqual(KeyboardEnablement.state(listed: nil, seenMs: 9, fullAccessReported: true), .ready)
        XCTAssertEqual(KeyboardEnablement.state(listed: false, seenMs: 0, fullAccessReported: false), .notAdded)
    }

    func testDeepLinks() {
        func r(_ s: String) -> DeepLinkRoute { DeepLinkRoute.parse(URL(string: s)!) }
        XCTAssertEqual(r("clackpad://settings/appearance"), .settings(.appearance, anchor: nil))
        XCTAssertEqual(r("clackpad://settings/keys/Custom%20Grid"), .settings(.keys, anchor: "Custom Grid"))
        XCTAssertEqual(r("clackpad://settings?search=haptics"), .search("haptics"))
        XCTAssertEqual(r("clackpad://dictionary/serendipity"), .dictionary(word: "serendipity"))
        XCTAssertEqual(r("clackpad://dictionary"), .dictionary(word: nil))
        XCTAssertEqual(r("clackpad://dictate?note=1"), .dictate(saveAsNote: true))
        XCTAssertEqual(r("clackpad://pro"), .pro)
        XCTAssertEqual(r("clackpad://settings/pro"), .pro)
        XCTAssertEqual(r("clackpad://notes/new"), .newNote)
        XCTAssertEqual(r("clackpad://notes"), .notes)
        XCTAssertEqual(r("clackpad://notes/n123"), .openNote("n123"))
        XCTAssertEqual(r("clackpad://settings/fullaccess"), .fullAccess)
        XCTAssertEqual(r("clackpad://settings/recovery"), .settings(.privacy, anchor: "Text recovery"))
        XCTAssertEqual(r("clackpad://settings/ai"), .settings(.ai, anchor: nil))
        XCTAssertEqual(r("clackpad://gifs"), .settings(.gifs, anchor: nil))
        XCTAssertEqual(r("clackpad://games/culture"), .cultureGame)
        XCTAssertEqual(r("clackpad://typing"), .settings(.typing, anchor: nil))
        XCTAssertEqual(r("https://example.com"), .home)
        XCTAssertEqual(r("clackpad://nonsense"), .home)
    }
}

final class SettingsModelLooksTests: XCTestCase {
    func testQuickThemesApplyAndMatch() {
        let p = Prefs(store: InMemoryPrefStore())
        XCTAssertTrue(QuickTheme.all.first { $0.id == "classic" }!.matches(p))   // defaults == Classic
        let playful = QuickTheme.all.first { $0.id == "playful" }!
        playful.apply(to: p)
        XCTAssertTrue(playful.matches(p))
        XCTAssertEqual(p.string("port_cursor", "pad"), "orb")
        XCTAssertEqual(QuickTheme.all.filter { $0.matches(p) }.count, 1)
    }

    func testColorBlind() {
        XCTAssertNil(ColorBlindMatrix.matrix("none"))
        let (r, g, b) = ColorBlindMatrix.apply("deuteranopia", r: 1, g: 0, b: 0)
        XCTAssertEqual(r, 0.625, accuracy: 1e-9); XCTAssertEqual(g, 0.7, accuracy: 1e-9); XCTAssertEqual(b, 0, accuracy: 1e-9)
    }

    func testHexAndContrast() {
        XCTAssertEqual(HexColor.format(r: 1, g: 0.5, b: 0), "#FF8000")
        XCTAssertNotNil(HexColor.parse("#abc"))
        XCTAssertNil(HexColor.parse("nope"))
        XCTAssertEqual(HexColor.contrast("#000000", "#FFFFFF")!, 21, accuracy: 0.01)
    }

    func testModelCatalogueParsesBundledAsset() throws {
        let data = try XCTUnwrap(Resources.forTests().data("models_catalogue.json"))
        let entries = ModelCatalogueEntry.parse(data)
        XCTAssertGreaterThan(entries.count, 5)
        XCTAssertFalse(entries[0].name.isEmpty)
    }
}

final class SettingsModelWorkbenchTests: XCTestCase {
    func testClickRendersNormalisedDeterministicWav() {
        let d = ClickSoundDesign.presets[0]
        let a = d.render(), b = d.render()
        XCTAssertEqual(a, b)
        XCTAssertGreaterThan(a.count, 1000)
        XCTAssertEqual(Double(a.map { abs($0) }.max()!), d.gain, accuracy: 1e-4)
        let wav = d.wavData()
        XCTAssertEqual(String(data: wav.prefix(4), encoding: .ascii), "RIFF")
        XCTAssertEqual(wav.count, 44 + a.count * 2)
    }

    func testClampingUntrustedDesign() {
        var d = ClickSoundDesign.presets[1]
        d.decayMs = .infinity; d.toneHz = -5
        let c = d.clamped()
        XCTAssertEqual(c.toneHz, 40); XCTAssertEqual(c.decayMs, 3)
        XCTAssertFalse(d.render().isEmpty)
    }

    func testHapticCurveRoundTripsAndroidFormat() {
        let c = HapticCurve.presets[1]
        let json = c.androidJSON()
        let o = try! JSONSerialization.jsonObject(with: json.data(using: .utf8)!) as! [String: Any]
        let timings = o["timings"] as! [Int], amps = o["amplitudes"] as! [Int]
        XCTAssertEqual(timings.count, amps.count)
        XCTAssertEqual(timings.reduce(0, +), 60)
        XCTAssertTrue(amps.allSatisfy { (0...255).contains($0) })
        let back = HapticCurve.fromAndroidJSON(json)!
        XCTAssertEqual(back.segments().map(\.amplitude), c.segments().map(\.amplitude))
        // An Android Workbench export without sharpness still imports.
        let android = HapticCurve.fromAndroidJSON(#"{"name":"buzz","timings":[20,10,30],"amplitudes":[255,0,128]}"#)!
        XCTAssertEqual(android.events().count, 2)
        XCTAssertEqual(android.events()[1].time, 0.03, accuracy: 1e-9)
        XCTAssertNil(HapticCurve.fromAndroidJSON("{}"))
    }
}
