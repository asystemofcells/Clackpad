import Foundation
import XCTest
@testable import ClackpadCore

/// Port of SuiteDataTest.kt (StoreBadge rules included).
final class SuiteDataTests: XCTestCase {
    private lazy var suite: Suite = try! SuiteData.load(DT.resources)

    func testGroups() {
        XCTAssertEqual(["Daily cells", "Ambient cells", "Maker cells", "Connective tissue"], suite.groups.map(\.title))
        XCTAssertEqual(["daily", "ambient", "maker", "connective"], suite.groups.map(\.id))
        XCTAssertTrue(suite.groups.allSatisfy { !($0.blurb ?? "").isEmpty })
    }

    func testRosterOrder() {
        XCTAssertEqual(["Clackpad", "Nooz", "Odyssey", "Crocodyl"], suite.appsIn("daily").map(\.name))
        XCTAssertEqual(["Animalcules", "Globe", "Timely"], suite.appsIn("ambient").map(\.name))
        XCTAssertEqual(["Fonebrew", "Haptics Workbench", "Figma Suite", "Ebbflow", "Tools"], suite.appsIn("maker").map(\.name))
        XCTAssertEqual(["Hyle", "Hyle Deco", "Asom"], suite.appsIn("connective").map(\.name))
        XCTAssertEqual(15, suite.apps.count)
        XCTAssertEqual(15, suite.groups.map { suite.appsIn($0.id).count }.reduce(0, +))
    }

    func testAccents() {
        let by = Dictionary(uniqueKeysWithValues: suite.apps.map { ($0.name, $0) })
        XCTAssertEqual(0xFFE8A33D, by["Clackpad"]!.accent); XCTAssertEqual(0xFF3A4A5A, by["Nooz"]!.accent)
        XCTAssertEqual(0xFFE6398C, by["Animalcules"]!.accent); XCTAssertEqual(0xFF8E7BFF, by["Tools"]!.accent)
        XCTAssertEqual(0xFF7C5CFC, by["Asom"]!.accent)
    }

    func testSelfStatusesLinks() {
        XCTAssertEqual(["clackpad"], suite.apps.filter(\.isSelf).map(\.id))
        XCTAssertEqual(HouseBrand.CLACKPAD_URL, suite.apps.first(where: \.isSelf)!.url)
        let by = Dictionary(uniqueKeysWithValues: suite.apps.map { ($0.name, $0) })
        XCTAssertEqual("beta", by["Clackpad"]!.status); XCTAssertEqual("soon", by["Odyssey"]!.status)
        XCTAssertEqual("live", by["Hyle"]!.status); XCTAssertNil(by["Tools"]!.status)
        XCTAssertTrue(suite.apps.allSatisfy { $0.url.hasPrefix("https://") })
        XCTAssertTrue(suite.apps.filter { !$0.external }.allSatisfy { $0.url.hasPrefix(HouseBrand.SITE + "/") })
        XCTAssertEqual(["Animalcules", "Fonebrew"], Set(suite.apps.filter(\.external).map(\.name)))
        XCTAssertTrue(suite.apps.filter { !$0.external }.allSatisfy { !($0.blurb ?? "").isEmpty })
    }

    func testDatedAndSourced() {
        XCTAssertTrue(DT.matches("\\d{4}-\\d{2}-\\d{2}", suite.fetched))
        XCTAssertEqual("\(HouseBrand.SITE)/", suite.source)
        XCTAssertEqual(HouseBrand.TAGLINE, suite.tagline)
    }

    func testStoreBadges() {
        for a in suite.apps { XCTAssertEqual(StoreBadges.resolve(a)?.ageRating, a.play == nil ? nil : a.ageRating?.age) }
        for a in suite.apps { if let p = a.play, p.state == .LIVE { XCTAssertFalse((p.url ?? "").isEmpty, a.id) } }
        XCTAssertTrue(suite.apps.allSatisfy { StoreBadges.resolve($0)?.state != .ON_PLAY })
        XCTAssertEqual(.BETA, StoreBadges.resolve(suite.apps.first(where: \.isSelf)!)?.state)
        let by = Dictionary(uniqueKeysWithValues: suite.apps.map { ($0.id, $0) })
        for id in ["figma-suite", "hyle", "hyle-deco", "tools", "animalcules", "fonebrew"] { XCTAssertNil(StoreBadges.resolve(by[id]!), id) }
        XCTAssertEqual("H", by["hyle"]!.monogram); XCTAssertEqual("H", by["hyle-deco"]!.monogram); XCTAssertEqual("F", by["figma-suite"]!.monogram)
    }

    private func json(_ app: String, group: String = "daily") -> String {
        #"{"schema":1,"source":"https://asystemofcells.com/","fetched":"2026-10-28","tagline":null,"groups":[{"id":"\#(group)","title":"G","blurb":null}],"apps":[\#(app)]}"#
    }
    private func app(_ extra: String = "", url: String = "https://asystemofcells.com/a", status: String = "\"beta\"", group: String = "daily") -> String {
        ##"{"id":"a","name":"A","group":"\##(group)","accent":"#112233","blurb":null,"status":\##(status),"url":"\##(url)","external":false,"self":false\##(extra)}"##
    }

    func testParserReadsPlayAndAge() throws {
        let a = try SuiteData.parse(json(app(#","play":{"state":"live","url":"https://play.google.com/store/apps/details?id=a"},"ageRating":{"age":12,"asOf":"2026-10-01"}"#))).apps[0]
        XCTAssertEqual(.LIVE, a.play?.state)
        XCTAssertEqual(SuiteAgeRating(age: 12, asOf: "2026-10-01"), a.ageRating)
        XCTAssertEqual(12, StoreBadges.resolve(a)?.ageRating)
        let b = try SuiteData.parse(json(app())).apps[0]
        XCTAssertNil(b.play); XCTAssertNil(b.ageRating)
        let c = try SuiteData.parse(json(app(#","play":null,"ageRating":null"#))).apps[0]
        XCTAssertNil(c.play); XCTAssertNil(c.ageRating)
    }

    func testParserRefusesBadData() {
        for (label, body) in [("http link", json(app(url: "http://asystemofcells.com/a"))), ("unknown status", json(app(status: "\"gold\""))),
                              ("unknown group", json(app(group: "nope"))), ("age without date", json(app(#","ageRating":{"age":12,"asOf":""}"#))),
                              ("age not a tier", json(app(#","ageRating":{"age":13,"asOf":"2026-10-01"}"#))),
                              ("unknown play state", json(app(#","play":{"state":"maybe","url":null}"#)))] {
            XCTAssertThrowsError(try SuiteData.parse(body), label)
        }
    }
}

/// Port of LicenceCatalogTest.kt (reads the asset texts in place and the repo's NOTICE.md).
final class LicenceCatalogTests: XCTestCase {
    private func norm(_ s: String) -> String {
        DataChars.trim(DataText.replace(DataText.regex("\\s+"), s, " ").replacingOccurrences(of: "*", with: ""))
    }
    private var notice: String? {
        for base in [DT.repoRoot, DT.repoRoot.appendingPathComponent("repo")] {
            let f = base.appendingPathComponent("NOTICE.md")
            if DT.exists(f) { return DT.read(f) }
        }
        return nil
    }
    private func full(_ id: String) -> String { LicenceCatalog.fullText(LicenceCatalog.all.first { $0.id == id }!, resources: DT.resources) }

    func testRows() {
        for c in LicenceCatalog.all {
            XCTAssertFalse(c.name.isEmpty); XCTAssertFalse(c.tag.isEmpty); XCTAssertLessThanOrEqual(c.tag.count, 20, c.id)
            XCTAssertFalse(c.whatFor.isEmpty); XCTAssertTrue(!c.whatFor.contains("\n") && c.whatFor.count <= 70, c.id)
        }
        XCTAssertEqual(LicenceCatalog.all.count, Set(LicenceCatalog.all.map(\.id)).count)
    }

    /// `vendor/g6-LICENSE.txt` is not in this checkout (the G6 bundle is not committed): reported in data-parity.md.
    private let absentInCheckout: Set<String> = ["antv-g6"]

    func testFullTexts() {
        for c in LicenceCatalog.all where !absentInCheckout.contains(c.id) || DT.resources.exists(c.textAsset) {
            let t = LicenceCatalog.fullText(c, resources: DT.resources)
            XCTAssertGreaterThanOrEqual(t.count, 80, "\(c.id): \(c.textAsset)")
            XCTAssertTrue(norm(t).contains(norm(c.copyright)), "\(c.id): '\(c.copyright)' missing")
        }
    }

    func testNotice() throws {
        guard let notice else { throw XCTSkip("NOTICE.md not reachable from this checkout") }
        let n = norm(notice)
        for c in LicenceCatalog.all {
            XCTAssertTrue(notice.contains("`\(c.id)`"), c.id)
            XCTAssertTrue(n.contains(norm(c.copyright)), c.id)
        }
        let re = DataText.regex("^\\| `([a-z0-9-]+)` \\|", .anchorsMatchLines)
        let ids = Set(DataText.all(re, notice).compactMap { DataText.group($0, 1, notice) })
        XCTAssertEqual(Set(LicenceCatalog.all.map(\.id)), ids)
    }

    func testGroupsAndRequired() {
        XCTAssertEqual(["Dictionary data", "Fonts", "Graph", "AI models", "Stickers & art", "Code"], LicenceGroup.allCases.map(\.title))
        XCTAssertTrue(LicenceGroup.allCases.allSatisfy { !LicenceCatalog.inGroup($0).isEmpty })
        let required: Set<String> = ["wordnet", "wordfreq", "ngram-corpora", "jmdict", "cc-cedict", "kanjivg", "wiktextract", "noto-sans", "inter",
                                     "antv-g6", "fsrs", "llama-cpp", "models", "mlkit", "stickers", "default-gifs", "streamline", "lucide"]
        XCTAssertTrue(required.isSubset(of: Set(LicenceCatalog.all.map(\.id))))
    }

    func testVerbatimLicences() {
        XCTAssertTrue(full("wordnet").contains("The name of Princeton University or Princeton may not be used in"))
        XCTAssertTrue(full("wordnet").contains("ALL copies"))
        if DT.resources.exists("vendor/g6-LICENSE.txt") { XCTAssertTrue(full("antv-g6").hasPrefix("MIT License") && full("antv-g6").contains("Alipay.inc")) }
        XCTAssertTrue(full("noto-sans").contains("SIL OPEN FONT LICENSE Version 1.1") && full("noto-sans").contains("PERMISSION & CONDITIONS"))
        XCTAssertTrue(full("inter").contains("SIL OPEN FONT LICENSE Version 1.1"))
        for id in ["fsrs", "llama-cpp"] {
            XCTAssertTrue(full(id).contains("Permission is hereby granted, free of charge"), id)
            XCTAssertTrue(full(id).contains("THE SOFTWARE IS PROVIDED \"AS IS\""), id)
        }
        XCTAssertTrue(full("jmdict").contains("Electronic Dictionary Research and Development Group"))
    }
}
