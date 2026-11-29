import XCTest

final class ParityTests: XCTestCase {
    private let created = Date(timeIntervalSince1970: 1_780_000_000)

    func testAndroidSpacePullThresholds() {
        XCTAssertEqual(SpacePull.release(x: 29, y: 2), .comma)
        XCTAssertEqual(SpacePull.release(x: -28, y: 4), .period)
        XCTAssertEqual(SpacePull.release(x: 10, y: 34), .language)
        XCTAssertEqual(SpacePull.release(x: -10, y: -34), .learning)
        XCTAssertEqual(SpacePull.release(x: 30, y: 30), .cancelled)
        XCTAssertEqual(SpacePull.release(x: 3, y: -4), .tap)
    }

    func testMultifingerPinchPrecedesTwoFingerSwipe() {
        XCTAssertEqual(KeyboardGesture.classify(fingers: 2, x: 55, y: 0, pinch: 65), .pinchOut)
        XCTAssertEqual(KeyboardGesture.classify(fingers: 2, x: -42, y: 10, pinch: 6), .twoLeft)
        XCTAssertEqual(KeyboardGesture.classify(fingers: 3, x: 20, y: -45, pinch: 66), .threeUp)
        XCTAssertNil(KeyboardGesture.classify(fingers: 3, x: 65, y: 8, pinch: 90))
        XCTAssertNil(KeyboardGesture.classify(fingers: 1, x: 60, y: -90, pinch: 0))
    }

    func testPhraseThresholdAndProfilePreference() {
        var general = LearnedPhrases()
        var work = LearnedPhrases()
        let empty = LearnedPhrases()
        for _ in 0..<3 { general.observe("tea", "mug") }
        for _ in 0..<2 { work.observe("tea", "meeting") }
        XCTAssertEqual(work.continuations(after: "tea", prefix: "", fallback: general, limit: 3), ["mug"])
        work.observe("tea", "meeting")
        work.observe("tea", "someone@example.com")
        XCTAssertEqual(work.continuations(after: "tea", prefix: "m", fallback: general, limit: 3), ["meeting", "mug"])
        XCTAssertEqual(empty.continuations(after: "tea", prefix: "", fallback: general, limit: 3), ["mug"])
        XCTAssertEqual(general.continuations(after: "tea", prefix: "mug", fallback: empty, limit: 3), [])
    }

    func testAnalyticsFiltersWordsButRetainsCountsAndTestRuns() throws {
        var settings = AnalyticsSettings()
        let day = created
        var report = TypingAnalytics(settings: settings)
        for _ in 0..<5 {
            report.add(.words, at: day)
            report.add(.word, label: "mug", at: day)
        }
        report.add(.profile, label: "Work", at: day)
        report.add(.characters, 150, at: day)
        report.add(.activeMilliseconds, 30_000, at: day)
        report.add(.bestBurst, 780, at: day)
        report.add(.bestBurst, 780, at: day)
        report.finish(.init(kind: "Speed test", netWPM: 58, accuracy: 98, seconds: 21, score: nil))
        let elapsed = report.inRange(1, before: day)
        XCTAssertEqual(elapsed.first?.speed, 60)
        XCTAssertEqual(elapsed.first?[.bestBurst], 780)
        XCTAssertEqual(TypingAnalytics.vocabulary(TypingAnalytics.rank(.word, in: elapsed), prefix: "mu"), ["mug"])
        XCTAssertNil(TypingAnalytics.word("abc123"))
        XCTAssertNil(TypingAnalytics.word("safe@example.com"))
        XCTAssertEqual(TypingAnalytics.word("Déjà"), "déjà")
        settings.wordGeneration = UUID()
        report.apply(settings)
        let stripped = report.inRange(1, before: day)
        XCTAssertEqual(stripped.first?[.words], 5)
        XCTAssertEqual(TypingAnalytics.rank(.profile, in: stripped).first?.label, "Work")
        XCTAssertTrue(TypingAnalytics.rank(.word, in: stripped).isEmpty)
        XCTAssertEqual(report.tests.count, 1)
        let json = try AnalyticsDocument.json([report], range: 7)
        XCTAssertTrue(String(decoding: json, as: UTF8.self).contains("\"containsWords\" : false"))
        report.add(.shortcut, label: "=5+5", at: day)
        let csv = String(decoding: AnalyticsDocument.csv([report]), as: UTF8.self)
        XCTAssertTrue(csv.contains("\"'=5+5\""))
        settings.generation = UUID()
        report.apply(settings)
        XCTAssertTrue(report.days.isEmpty)
        XCTAssertTrue(report.tests.isEmpty)
    }

    func testAnalyticsRollsUpOlderDaysAndKeepsTheHighestBurst() throws {
        let later = try XCTUnwrap(Calendar.current.date(byAdding: .day, value: 95, to: created))
        var report = TypingAnalytics(settings: AnalyticsSettings())
        report.add(.word, 6, label: "mug", at: created)
        report.add(.bestBurst, 75, at: created)
        report.add(.bestBurst, 58, at: created.addingTimeInterval(86_400))
        report.add(.words, 1, at: later)
        XCTAssertEqual(report.days.count, 1)
        XCTAssertEqual(report.older?[.bestBurst], 75)
        XCTAssertEqual(report.older?.metrics[.word]?["mug"], 6)
    }

    func testVaultExportsAndReimportsAndroidFormats() throws {
        let first = JotpadNote(id: "first", created: created, modified: created, markdown: """
        # Trip
        [[Packing: list]] #travel

        `[[Packing: list]]`
        """, importedTitle: nil)
        let second = JotpadNote(id: "second", created: created.addingTimeInterval(60), modified: created,
                               markdown: "# Packing: list\n\nPassport", importedTitle: nil)
        for format in JotpadVault.Format.allCases {
            let bytes = try JotpadVault.export([second, first], placements: [:], as: format)
            let notes = JotpadVault.importNotes(try VaultArchive.decode(bytes))
            XCTAssertEqual(notes.map(\.title), ["Trip", "Packing list"], format.rawValue)
            XCTAssertTrue(notes[0].body.contains("#travel"))
            XCTAssertTrue(notes[0].body.contains("`[[Packing: list]]`"))
            if format != .markdown { XCTAssertEqual(notes[0].created, created) }
            if format == .logseq {
                XCTAssertTrue(notes[0].body.contains("[Packing: list]([[Packing list]])"))
            } else {
                XCTAssertTrue(notes[0].body.contains("[[Packing list|Packing: list]]"))
            }
        }
    }

    func testVaultRejectsDamagedEntriesAndSkipsUnsafePaths() throws {
        let entries: [VaultArchive.Entry] = [
            .init(path: "../outside.md", contents: Data("hidden".utf8)),
            .init(path: ".obsidian/hidden.md", contents: Data("hidden".utf8)),
            .init(path: "vault/Fresh.md", contents: Data("# Fresh".utf8)),
        ]
        let archive = try VaultArchive.encode(entries)
        XCTAssertEqual(try VaultArchive.decode(archive).map(\.path), ["vault/Fresh.md"])
        XCTAssertThrowsError(try VaultArchive.decode(archive.dropLast()))
        var corrupt = archive
        let bytes = Data("# Fresh".utf8)
        let range = try XCTUnwrap(corrupt.range(of: bytes))
        corrupt[range.lowerBound] = 0
        XCTAssertThrowsError(try VaultArchive.decode(corrupt))
    }

    func testLogseqImportKeepsUserJournalEntries() {
        let entries: [VaultArchive.Entry] = [
            .init(path: "pages/Trip.md", contents: Data("- Pack for the trip".utf8)),
            .init(path: "journals/2026_11_29.md", contents: Data("- Booked a train".utf8)),
            .init(path: "journals/2026_11_30.md", contents: Data("clackpad-index:: true\n- [[Trip]]".utf8)),
        ]
        let notes = JotpadVault.importNotes(entries)
        XCTAssertEqual(notes.map(\.title), ["Trip", "2026_11_29"])
        XCTAssertTrue(notes[1].body.contains("Booked a train"))
    }

    func testVernacularPromotesRepeatedUnknownWords() {
        var learner = Vernacular()
        for _ in 0..<2 { learner.observe("zorbalo", dictionary: ["hello"]) }
        XCTAssertFalse(learner.protects("zorbalo"))
        learner.observe("zorbalo", dictionary: ["hello"])
        learner.observe("code123", dictionary: [])
        learner.observe("hello", dictionary: ["hello"])
        XCTAssertTrue(learner.protects("zorbalo"))
        XCTAssertEqual(learner.completions(for: "zorb", limit: 3), ["zorbalo"])
        XCTAssertNil(learner.counts["code123"])
        XCTAssertNil(learner.counts["hello"])
    }

    func testActivityCountsOnlyActiveTypingIntervals() {
        var activity = KeyboardActivity()
        for index in 0..<24 { activity.key(1, wallTime: created, uptime: TimeInterval(index)) }
        activity.key(-1, wallTime: created, uptime: 60)
        activity.recordWord(at: created)
        XCTAssertEqual(activity.days.first?.value.characters, 23)
        XCTAssertEqual(activity.days.first?.value.activeSeconds, 23)
        XCTAssertEqual(activity.days.first?.value.words, 1)
        XCTAssertEqual(activity.days.first?.value.wordsPerMinute, 12)
    }

    func testExtensionPackageParsesOnlySupportedTextActions() throws {
        let manifest = Data(#"""
        {
          "schema": "clackpad-extension/1", "id": "com.example.greeting",
          "name": "Greeting", "description": "Inserts a greeting.", "author": "Example",
          "version": "1.0.0", "permissions": [],
          "config": [{"type": "text", "key": "name", "default": "world"}],
          "contributes": {"action": [
            {"id": "hello", "type": "insertText", "template": "Hello, {{config.name}}!"},
            {"id": "blocked", "type": "insertText", "template": "{{clipboard}}"},
            {"id": "web", "type": "openUri", "uriTemplate": "https://example.com"}
          ]}
        }
        """#.utf8)
        let package = try VaultArchive.encode([.init(path: "extension.json", contents: manifest)])
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".cpx")
        defer { try? FileManager.default.removeItem(at: url) }
        try package.write(to: url)
        let installed = try ExtensionInstaller.package(at: url)
        XCTAssertFalse(installed.enabled)
        XCTAssertEqual(installed.actions.map(\.id), ["hello"])
        XCTAssertEqual(installed.actions.first?.render(values: installed.values), "Hello, world!")
        let permissions = String(decoding: manifest, as: UTF8.self)
            .replacingOccurrences(of: #""permissions": []"#, with: #""permissions": ["clipboard"]"#)
        XCTAssertThrowsError(try ExtensionInstaller.parse(Data(permissions.utf8)))
    }
}
