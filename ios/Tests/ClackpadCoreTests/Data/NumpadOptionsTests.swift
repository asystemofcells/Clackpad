import XCTest
@testable import ClackpadCore

/// Port of NumpadOptionsTest.kt: only known keys and values ever survive, in `NumpadOptions` and in `PrefSanitizer`.
final class NumpadOptionsTests: XCTestCase {
    private let defaults = #"{"style":"classic","digits":"arimo","period":"period","del":"outline","haptic":"click","glow":"cyan"}"#
    private func fresh(_ v: [String: Any] = [:]) -> Prefs { Prefs(store: InMemoryPrefStore(v)) }

    func testNothingOrGarbageBecomesDefaults() {
        for bad in [nil, "", "{}", "[]", "not json", "null", "\"x\"", "{", "[1,2"] as [String?] {
            XCTAssertEqual(defaults, NumpadOptions.sanitize(bad), bad ?? "nil")
        }
    }

    func testKnownValuesKeptInCanonicalOrder() {
        let j = #"{"glow":"amber","haptic":"thock","style":"holo","del":"arrow","period":"comma","digits":"sora"}"#
        XCTAssertEqual(#"{"style":"holo","digits":"sora","period":"comma","del":"arrow","haptic":"thock","glow":"amber"}"#, NumpadOptions.sanitize(j))
    }

    func testGlowPresetsAccentAndCustomColour() {
        for v in ["cyan", "accent", "violet", "magenta", "amber", "green", "white"] {
            let j = NumpadOptions.with(nil, "glow", v)
            XCTAssertEqual(v, NumpadOptions.valueOf(j, "glow"))
            XCTAssertTrue(NumpadOptions.isCanonical(j))
        }
        let custom = NumpadOptions.with(NumpadOptions.with(nil, "style", "holo"), "glow", "#12ab9F")
        XCTAssertEqual("#12AB9F", NumpadOptions.valueOf(custom, "glow"))
        XCTAssertEqual("holo", NumpadOptions.valueOf(custom, "style"))
        XCTAssertTrue(NumpadOptions.isCanonical(custom))
        XCTAssertEqual(custom, NumpadOptions.sanitize(custom))
        XCTAssertEqual("#12AB9F", NumpadOptions.valueOf(##"{"glow":"#12ab9f"}"##, "glow"))
    }

    func testGlowJunkIsRejected() {
        for bad in ["#12345", "#1234567", "12AB9F", "#GGGGGG", " #12AB9F", "#12AB9F ", "rgb(1,2,3)", "red", "Cyan", "", "#fff", "<script>", "#12AB9F;x"] {
            XCTAssertEqual("cyan", NumpadOptions.valueOf(NumpadOptions.sanitize("{\"glow\":\"\(bad)\"}"), "glow"), bad)
        }
        XCTAssertEqual("cyan", NumpadOptions.valueOf(#"{"glow":1193046}"#, "glow"))
        let amber = NumpadOptions.with(nil, "glow", "amber")
        for bad in ["#12345", "nope", "#ZZZZZZ"] { XCTAssertEqual(amber, NumpadOptions.with(amber, "glow", bad)) }
        // a hex colour is only a glow value, never another key's
        XCTAssertEqual("classic", NumpadOptions.valueOf(NumpadOptions.with(nil, "style", "#FFFFFF"), "style"))
        XCTAssertFalse(NumpadOptions.isCanonical(##"{"style":"classic","digits":"arimo","period":"period","del":"outline","haptic":"click","glow":"#abcdef"}"##))
    }

    func testGlowColoursResolve() {
        XCTAssertEqual(0x37E6FF, NumpadOptions.glowRGB("cyan", accentHex: nil))
        XCTAssertEqual(0x12AB9F, NumpadOptions.glowRGB("#12AB9F", accentHex: nil))
        XCTAssertEqual(0xFF7AB6, NumpadOptions.glowRGB("accent", accentHex: "#FF7AB6"))
        XCTAssertEqual(0x8E7BFF, NumpadOptions.glowRGB("accent", accentHex: nil))
        XCTAssertEqual(0x8E7BFF, NumpadOptions.glowRGB("accent", accentHex: "not a colour"))
        let glow = NumpadOptions.SCHEMA.first { $0.key == "glow" }!.values
        for p in NumpadOptions.GLOW_PRESETS { XCTAssertTrue(glow.contains(p.name), p.name) }
        XCTAssertEqual("cyan", NumpadOptions.defaultValue("glow"))
    }

    func testEveryAllowedValueSurvives() {
        for (k, vals) in NumpadOptions.SCHEMA {
            for v in vals { XCTAssertEqual(v, NumpadOptions.valueOf("{\"\(k)\":\"\(v)\"}", k), "\(k)=\(v)") }
        }
    }

    func testUnknownValuesWrongTypesAndKeysDropped() {
        let j = #"{"style":"neon","digits":7,"period":null,"del":["x"],"haptic":"BUZZ","extra":"<script>","__proto__":{"a":1}}"#
        XCTAssertEqual(defaults, NumpadOptions.sanitize(j))
        let partly = NumpadOptions.sanitize(#"{"style":"holo","digits":"comic sans","evil":true}"#)
        XCTAssertEqual("holo", NumpadOptions.valueOf(partly, "style"))
        XCTAssertEqual("arimo", NumpadOptions.valueOf(partly, "digits"))
        XCTAssertFalse(partly.contains("evil"))
    }

    func testCaseMattersAndValuesAreNotTrimmed() {
        XCTAssertEqual(defaults, NumpadOptions.sanitize(#"{"style":"Holo","digits":" inter"}"#))
    }

    func testOversizeRefusedBeforeParsing() {
        let big = #"{"style":"holo","pad":"\#(String(repeating: "x", count: NumpadOptions.MAX_JSON))"}"#
        XCTAssertEqual(defaults, NumpadOptions.sanitize(big))
    }

    func testSanitizeIsIdempotent() {
        let once = NumpadOptions.sanitize(#"{"style":"holo"}"#)
        XCTAssertEqual(once, NumpadOptions.sanitize(once))
        XCTAssertTrue(NumpadOptions.isCanonical(once))
        XCTAssertFalse(NumpadOptions.isCanonical(#"{"style":"holo"}"#))
        XCTAssertFalse(NumpadOptions.isCanonical(nil))
    }

    func testWithChangesOneKeyAndRefusesUnknown() {
        let a = NumpadOptions.with(nil, "style", "holo")
        XCTAssertEqual("holo", NumpadOptions.valueOf(a, "style"))
        XCTAssertEqual(a, NumpadOptions.with(a, "style", "neon"))
        XCTAssertEqual(a, NumpadOptions.with(a, "bogus", "x"))
        XCTAssertEqual("thock", NumpadOptions.valueOf(NumpadOptions.with(a, "haptic", "thock"), "haptic"))
    }

    func testScopeFallsBackToPayment() {
        XCTAssertEqual("payment", NumpadOptions.scopeOf(nil))
        XCTAssertEqual("payment", NumpadOptions.scopeOf("everything"))
        for s in NumpadOptions.SCOPES { XCTAssertEqual(s, NumpadOptions.scopeOf(s)) }
    }

    func testSchemaMatchesSettingsChoices() {
        func vals(_ k: String) -> [String] { NumpadOptions.SCHEMA.first { $0.key == k }!.values }
        XCTAssertEqual(["classic", "holo"], vals("style"))
        XCTAssertEqual(["arimo", "inter", "dmsans", "figtree", "geist", "sora"], vals("digits"))
        XCTAssertEqual(["period", "middot", "bullet", "comma"], vals("period"))
        XCTAssertEqual(["outline", "solid", "arrow", "text"], vals("del"))
        XCTAssertEqual(Set(["off", "tick", "click", "thock"]), Set(vals("haptic")))
        XCTAssertEqual("click", NumpadOptions.defaultValue("haptic"))
        XCTAssertEqual(["cyan", "accent", "violet", "magenta", "amber", "green", "white"], vals("glow"))
    }

    // PrefSanitizer

    func testSanitizerRepairsHandEditedOptionsAndUnknownScope() {
        let p = fresh([NumpadOptions.KEY_OPTIONS: ##"{"style":"holo","digits":"nope","x":1,"glow":"#abc"}"##, NumpadOptions.KEY_SCOPE: "everything"])
        XCTAssertGreaterThanOrEqual(PrefSanitizer.sanitize(p), 2)
        XCTAssertEqual(#"{"style":"holo","digits":"arimo","period":"period","del":"outline","haptic":"click","glow":"cyan"}"#, p.string(NumpadOptions.KEY_OPTIONS, ""))
        XCTAssertFalse(p.contains(NumpadOptions.KEY_SCOPE))
    }

    func testSanitizerUppercasesCustomGlow() {
        let p = fresh([NumpadOptions.KEY_OPTIONS: ##"{"style":"holo","glow":"#a1b2c3"}"##])
        PrefSanitizer.sanitize(p)
        XCTAssertEqual("#A1B2C3", NumpadOptions.valueOf(p.string(NumpadOptions.KEY_OPTIONS, ""), "glow"))
        XCTAssertTrue(NumpadOptions.isCanonical(p.string(NumpadOptions.KEY_OPTIONS, "")))
    }

    func testOlderFiveKeyOptionsGainDefaultGlow() {
        let old = #"{"style":"holo","digits":"sora","period":"comma","del":"arrow","haptic":"thock"}"#
        XCTAssertEqual(#"{"style":"holo","digits":"sora","period":"comma","del":"arrow","haptic":"thock","glow":"cyan"}"#, NumpadOptions.sanitize(old))
    }

    func testSanitizerDropsUnknownScopeOnItsOwn() {
        let p = fresh([NumpadOptions.KEY_SCOPE: "everything"])
        PrefSanitizer.sanitize(p)
        XCTAssertFalse(p.contains(NumpadOptions.KEY_SCOPE))
    }

    func testSanitizerDropsWrongTypedOptionsAndLeavesValidAlone() {
        let p = fresh([NumpadOptions.KEY_OPTIONS: 5, NumpadOptions.KEY_SCOPE: "all"])
        PrefSanitizer.sanitize(p)
        XCTAssertFalse(p.contains(NumpadOptions.KEY_OPTIONS))
        XCTAssertEqual("all", p.string(NumpadOptions.KEY_SCOPE, ""))
        let good = NumpadOptions.with(nil, "style", "holo")
        p.set(NumpadOptions.KEY_OPTIONS, good)
        XCTAssertEqual(0, PrefSanitizer.sanitize(p))
        XCTAssertEqual(good, p.string(NumpadOptions.KEY_OPTIONS, ""))
    }
}
