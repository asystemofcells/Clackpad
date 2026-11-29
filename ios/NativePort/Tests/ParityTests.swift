import XCTest

final class ParityTests: XCTestCase {
    private let created = Date(timeIntervalSince1970: 1_780_000_000)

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
