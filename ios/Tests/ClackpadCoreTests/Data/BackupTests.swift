import Foundation
import XCTest
@testable import ClackpadCore

/// SettingsBackup (Android `configJson` / `applyConfigJsonText`) and PrefSanitizer. Kotlin sources: SettingsActivity.kt,
/// PrefSanitizer.kt; cases follow SettingsActivityConfigSnapshotOomTest.kt and the import comments.
final class SettingsBackupTests: XCTestCase {
    private func fresh(_ v: [String: Any] = [:]) -> Prefs { Prefs(store: InMemoryPrefStore(v)) }
    private func json(_ d: Data) -> DJObject { try! DJParser.object(d) }

    func testExportFormatAndExclusions() {
        let p = fresh(["words": true, "fret_h": 28, "key_h": 1.1, "cfg_hist_1_ts": Int64(5), "accent": "violet", "ts_long": Int64(1 << 40),
                       "pro_unlocked": true, "byo_key": "sk-secret", "cfg_hist_1": "{}", "analytics_on": true, "analytics_consent_seen": true,
                       "some_set": ["a", "b"], "bad_float": Double.nan, "ext.com.example.x.vault": "Main"])
        let d = SettingsBackup.exportJSON(prefs: p)
        let text = String(decoding: d, as: UTF8.self)
        XCTAssertTrue(text.hasPrefix("{\n  \"clackpad_config\": 1,\n  \"prefs\": {"), text)
        let o = json(d)
        XCTAssertEqual(1, o.optInt("clackpad_config"))
        let prefs = o.optObject("prefs")!
        XCTAssertEqual(["accent", "ext.com.example.x.vault", "fret_h", "key_h", "ts_long", "words"], prefs.keys.sorted())
        func item(_ k: String) -> (String, DJValue) { let i = prefs.optObject(k)!; return (i.optString("t"), i["v"]!) }
        XCTAssertEqual("b", item("words").0); XCTAssertEqual(.bool(true), item("words").1)
        XCTAssertEqual("i", item("fret_h").0); XCTAssertEqual(.int(28), item("fret_h").1)
        XCTAssertEqual("f", item("key_h").0); XCTAssertEqual(1.1, item("key_h").1.doubleValue!, accuracy: 1e-9)
        XCTAssertEqual("l", item("ts_long").0)
        XCTAssertEqual("s", item("accent").0)
        XCTAssertFalse(SettingsBackup.exportJSON(prefs: p, skipKeys: ["accent"]).isEmpty)
        XCTAssertNil(json(SettingsBackup.exportJSON(prefs: p, skipKeys: ["accent"])).optObject("prefs")!.optObject("accent"))
    }

    func testRoundTrip() throws {
        let a = fresh(["words": false, "fret_h": 40, "key_h": 1.25, "accent": "pink", "cfg_hist_2_ts": Int64(99)])
        let b = fresh()
        let r = try SettingsBackup.importJSON(SettingsBackup.exportJSON(prefs: a), into: b)
        XCTAssertEqual(4, r.applied)
        XCTAssertEqual(false, b.bool("words", true)); XCTAssertEqual(40, b.int("fret_h", 0))
        XCTAssertEqual(1.25, b.float("key_h", 0)); XCTAssertEqual("pink", b.string("accent", ""))
        XCTAssertFalse(b.contains("cfg_hist_2_ts"))
    }

    /// A file as Android writes it (Float exported through toDouble, an entitlement someone hand-added).
    func testAndroidFileImport() throws {
        let android = #"""
        {
          "clackpad_config": 1,
          "prefs": {
            "key_h": {"t": "f", "v": 1.100000023841858},
            "fret_h": {"t": "i", "v": 999},
            "words": {"t": "b", "v": true},
            "first_run_ms": {"t": "l", "v": 1767225600000},
            "accent": {"t": "s", "v": "vio\u0001let\nok"},
            "pro_unlocked": {"t": "b", "v": true},
            "tenor_key": {"t": "s", "v": "abc"},
            "analytics_on": {"t": "b", "v": true},
            "chin_h": {"t": "s", "v": "28"},
            "longpress_ms": {"t": "i", "v": 300}
          }
        }
        """#
        let p = fresh(["longpress_ms": "300"])   // this device stores it as a String: the file's Int is refused
        let r = try SettingsBackup.importJSON(Data(android.utf8), into: p)
        XCTAssertEqual(1, r.wrongType); XCTAssertEqual(3, r.refused)
        XCTAssertEqual(1.100000023841858, p.float("key_h", 0), accuracy: 1e-12)
        XCTAssertEqual(80, p.int("fret_h", 0), "clamped into the slider's bounds")
        XCTAssertTrue(p.bool("words", false))
        XCTAssertEqual(1767225600000, p.long("first_run_ms", 0))
        XCTAssertEqual("violet\nok", p.string("accent", ""))
        XCTAssertFalse(p.contains("pro_unlocked")); XCTAssertFalse(p.contains("tenor_key")); XCTAssertFalse(p.contains("analytics_on"))
        XCTAssertFalse(p.contains("chin_h"), "a String where the keyboard reads an Int is dropped by the sanitizer")
        XCTAssertGreaterThanOrEqual(r.sanitized, 2)
    }

    func testStringCaps() throws {
        let long = String(repeating: "x", count: 200_000)
        let file = DJObject([("clackpad_config", .int(1)), ("prefs", .object(DJObject([
            ("accent", .object(DJObject([("t", .string("s")), ("v", .string(long))]))),
            ("snippets", .object(DJObject([("t", .string("s")), ("v", .string(long))]))),
            ("learned_words", .object(DJObject([("t", .string("s")), ("v", .string(long))]))),
        ])))])
        let p = fresh()
        try SettingsBackup.importJSON(Data(DJWriter.write(file).utf8), into: p)
        XCTAssertEqual(4096, p.string("accent", "").count)
        XCTAssertEqual(65536, p.string("snippets", "").count)
        XCTAssertEqual(131072, p.string("learned_words", "").count)
    }

    func testNotAConfig() {
        XCTAssertThrowsError(try SettingsBackup.importJSON(Data("nope".utf8), into: fresh()))
        XCTAssertThrowsError(try SettingsBackup.importJSON(Data(#"{"clackpad_config":1}"#.utf8), into: fresh()))
    }

    func testHistoryNeverEmbedsItself() {
        let p = fresh(["a_setting": true])
        for i in 0..<20 {
            p.set("a_setting", i % 2 == 0)
            ConfigHistory.snapshot(prefs: p, export: SettingsBackup.exportJSON(prefs: p))
        }
        XCTAssertLessThan(p.string("cfg_hist_1", "").count, 500)
        XCTAssertFalse(String(decoding: SettingsBackup.exportJSON(prefs: p), as: UTF8.self).contains("cfg_hist"))
    }

    func testVernacularExportAndMerge() {
        let a = fresh(["learned_words": #"{"en":{"yall":3,"gonna":5},"_offApps":["com.bank"],"_pairs":{"en":{"gonna go":2}}}"#])
        let file = String(decoding: SettingsBackup.exportVernacular(prefs: a), as: UTF8.self)
        XCTAssertEqual(5, SettingsBackup.extractLearnedWords(file)?.optObject("en")?.optInt("gonna"))
        let b = fresh(["learned_words": #"{"en":{"gonna":9,"wanna":1},"_offApps":["com.chat"],"_pairs":{"en":{"gonna go":1}}}"#])
        XCTAssertTrue(SettingsBackup.mergeVernacular(file, into: b))
        XCTAssertTrue(SettingsBackup.mergeVernacular(file, into: b), "merging twice never inflates")
        let m = try! DJParser.object(b.string("learned_words", ""))
        XCTAssertEqual(9, m.optObject("en")?.optInt("gonna")); XCTAssertEqual(3, m.optObject("en")?.optInt("yall")); XCTAssertEqual(1, m.optObject("en")?.optInt("wanna"))
        XCTAssertEqual(["com.chat", "com.bank"], m.optArray("_offApps")?.compactMap(\.stringValue))
        XCTAssertEqual(2, m.optObject("_pairs")?.optObject("en")?.optInt("gonna go"))
        XCTAssertFalse(SettingsBackup.mergeVernacular(#"{"unrelated":1}"#, into: b))
        XCTAssertNotNil(SettingsBackup.extractLearnedWords(#"{"_offApps":[]}"#))
    }

    func testSanitizer() {
        let p = fresh(["key_h": Double.infinity, "words": "yes", "fret_h": -5, "pad_sens": 9.0, "keymap_v1": "not a keymap",
                       "user_corrections": "garbage", "unknown_key": Double.nan, "accent": "ok"])
        let n = PrefSanitizer.sanitize(p)
        XCTAssertFalse(p.contains("key_h")); XCTAssertFalse(p.contains("words")); XCTAssertFalse(p.contains("keymap_v1"))
        XCTAssertEqual(12, p.int("fret_h", 0)); XCTAssertEqual(2.2, p.float("pad_sens", 0))
        XCTAssertFalse(p.contains("user_corrections"))
        XCTAssertTrue(p.contains("unknown_key"), "keys outside the table are left alone")
        XCTAssertEqual("ok", p.string("accent", ""))
        XCTAssertEqual(6, n)
        XCTAssertEqual(0, PrefSanitizer.sanitize(p), "idempotent")
    }
}

/// Port of CrashRedactorTest.kt and CrashLoopGuardTest.kt (pure parts), plus SafeMode apply / undo.
final class CrashSafetyTests: XCTestCase {
    private func r(_ s: String, _ secrets: [String] = []) -> String { CrashRedactor.redact(s, secrets: secrets) }
    private let M = CrashRedactor.MASK

    func testExactSecrets() {
        let out = r("boom with weird-KEY_value.123 inside and again weird-KEY_value.123", ["weird-KEY_value.123"])
        XCTAssertFalse(out.contains("weird-KEY")); XCTAssertEqual(2, out.components(separatedBy: M).count - 1)
        XCTAssertFalse(r("\tat com.x.Y.z(Y.kt:1) // sk-live-123456789012", ["sk-live-123456789012"]).contains("sk-live"))
    }

    func testKeyShapes() {
        for t in ["sk-proj-abcdefghijklmnop1234", "AIzaSyA-abcdefghijklmnopqrstuvwxyz1", "Bearer abc.def.ghi-jkl", "api_key=hunter2hunter2", "token: abc123",
                  "Authorization: Basic Zm9vOmJhcg==", "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dBjftJeZ4CVP",
                  "0123456789abcdef0123456789abcdef0123456789abcdef"] {
            let out = r("java.io.IOException: request failed (\(t))")
            XCTAssertTrue(out.contains(M), "\(t) leaked: \(out)")
            let tail = String(t.split(separator: " ").last!).components(separatedBy: "=").dropFirst().first ?? String(t.split(separator: " ").last!)
            if tail.count > 8 { XCTAssertFalse(out.contains(tail), "\(t) leaked: \(out)") }
        }
    }

    func testUrlsAndPaths() {
        let u = r("java.io.IOException: https://api.tenor.com/v2/search?q=cat&key=ABCDEFG failed")
        XCTAssertTrue(u.contains("https://api.tenor.com/v2/search?")); XCTAssertFalse(u.contains("ABCDEFG")); XCTAssertFalse(u.contains("q=cat"))
        let c = r("SecurityException: Permission Denial: content://com.android.externalstorage.documents/tree/primary%3AVault%2FPrivate and file:///sdcard/Notes/secret.md")
        XCTAssertFalse(c.contains("Vault")); XCTAssertFalse(c.contains("secret.md")); XCTAssertTrue(c.contains("content://\(M)"))
        let a = r("java.io.FileNotFoundException: /data/user/0/xyz.mdhv.clackpad/files/notes/My bank pin.md: open failed: ENOENT")
        XCTAssertFalse(a.contains("bank pin")); XCTAssertTrue(a.contains("/data/user/0/xyz.mdhv.clackpad/files/"))
        XCTAssertFalse(r("java.io.IOException: /storage/emulated/0/Documents/Journal/2026.md").contains("Journal"))
        let i = r("NSCocoaErrorDomain: /private/var/mobile/Containers/Shared/AppGroup/0A1B2C3D-0000-1111-2222-333344445555/notes/My bank pin.md: no such file")
        XCTAssertFalse(i.contains("bank pin")); XCTAssertTrue(i.contains(M)); XCTAssertTrue(i.hasSuffix(": no such file"))
    }

    func testFreeText() {
        XCTAssertFalse(r(#"java.lang.IllegalArgumentException: no such word "correct horse battery""#).contains("horse"))
        XCTAssertFalse(r("java.lang.NumberFormatException: For input string: \"my private text\"").contains("private"))
        XCTAssertFalse(r("org.json.JSONException: Value my typed sentence of type java.lang.String cannot be converted to JSONObject").contains("typed"))
        XCTAssertFalse(r("org.json.JSONException: Unterminated object at character 15 of {\"note\":\"dear diary").contains("diary"))
        XCTAssertLessThanOrEqual(r("java.lang.IllegalStateException: " + String(repeating: "x", count: 500)).count, CrashRedactor.MAX_LINE + 1)
        let frame = "\tat a.b.C.d(C.kt:1)" + String(repeating: "y", count: 300)
        XCTAssertEqual(frame, r(frame))
        let s = "java.lang.IllegalStateException: index 5 out of range for length 3\n\tat xyz.mdhv.clackpad.HorizKeebService.onKey(HorizKeebService.kt:123)\nCaused by: java.lang.NullPointerException"
        XCTAssertEqual(s, r(s))
        XCTAssertEqual("java.lang.IllegalStateException: Unexpected token here", r("java.lang.IllegalStateException: Unexpected token here"))
    }

    func testSecretsFrom() {
        let p = Prefs(store: InMemoryPrefStore(["byo_key": " sk-abc-12345 ", "tenor_key": "abc", "ext.com.x.dir": "content://tree/Vault", "other": "zzzz"]))
        XCTAssertEqual(["content://tree/Vault", "sk-abc-12345"], CrashRedactor.secretsFrom(p))
    }

    private let now: Int64 = 10_000_000
    private func times(_ s: Int...) -> [Int64] { s.map { now - Int64($0) * 1000 }.sorted(by: >) }

    func testLoopRule() {
        XCTAssertFalse(CrashLoopGuard.isLoop([], now: now))
        XCTAssertFalse(CrashLoopGuard.isLoop(times(5, 20), now: now)); XCTAssertTrue(CrashLoopGuard.isLoop(times(5, 20, 40), now: now))
        XCTAssertTrue(CrashLoopGuard.isLoop(times(5, 55, 105), now: now)); XCTAssertFalse(CrashLoopGuard.isLoop(times(5, 20, 81), now: now))
        XCTAssertFalse(CrashLoopGuard.isLoop(times(660, 670, 680), now: now)); XCTAssertTrue(CrashLoopGuard.isLoop(times(540, 550, 560), now: now))
        XCTAssertFalse(CrashLoopGuard.isLoop([now + 5_000, now + 1_000, now - 1_000], now: now))
        let t = times(5, 20, 40)
        XCTAssertFalse(CrashLoopGuard.isLoop(t, now: now, after: now - 5_000)); XCTAssertFalse(CrashLoopGuard.isLoop(t, now: now, after: now - 30_000))
        XCTAssertTrue(CrashLoopGuard.isLoop(t, now: now, after: now - 41_000))
        XCTAssertTrue(CrashLoopGuard.isLoop(times(5, 20, 40, 7200, 7210, 7220), now: now))
        XCTAssertFalse(SafeMode.extensionsNeedSafeMode(wasSafe: false, anyEnabled: false))
        XCTAssertTrue(SafeMode.extensionsNeedSafeMode(wasSafe: false, anyEnabled: true))
        XCTAssertFalse(SafeMode.extensionsNeedSafeMode(wasSafe: true, anyEnabled: true))
    }

    func testSafeModeApplyAndUndo() {
        ThemeSinks.current = NoOpThemeSink()
        defer { ThemeSinks.current = RegistryThemeSink() }
        let p = Prefs(store: InMemoryPrefStore([ThemeStore.ACTIVE_KEY: "stone", AnalyticsSettings.KEY_ON: true]))
        let store = ExtensionStore(root: DT.tempDir("safe"), prefs: MemoryExtPrefs(), hostVersion: 100)
        _ = store.install(EK.readOk(EK.packageBytes()), source: .sideload, status: "sideloaded")
        store.setEnabled("com.example.full", on: true)
        XCTAssertFalse(SafeMode.applyIfLooping(p, store: store, now: now, times: times(5, 20)))
        XCTAssertTrue(SafeMode.applyIfLooping(p, store: store, now: now, times: times(5, 20, 40)))
        XCTAssertFalse(SafeMode.applyIfLooping(p, store: store, now: now, times: times(5, 20, 40)), "one loop is answered once")
        XCTAssertEqual(SafeMode.Result(extensionsOff: true, themeReset: true, analyticsOff: true), SafeMode.lastResult(p))
        XCTAssertTrue(store.safeMode); XCTAssertEqual("", p.string(ThemeStore.ACTIVE_KEY, "x")); XCTAssertFalse(AnalyticsSettings.isOn(p))
        XCTAssertTrue(SafeMode.noticeDue(p)); SafeMode.markNoticeSeen(p); XCTAssertFalse(SafeMode.noticeDue(p))
        SafeMode.undo(p, store: store)
        XCTAssertFalse(store.safeMode); XCTAssertEqual("stone", p.string(ThemeStore.ACTIVE_KEY, "")); XCTAssertTrue(AnalyticsSettings.isOn(p))
        XCTAssertNil(SafeMode.lastResult(p))
        XCTAssertFalse(String(decoding: SettingsBackup.exportJSON(prefs: p), as: UTF8.self).contains("safe_mode_"))
    }
}
