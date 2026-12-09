import XCTest
@testable import ClackpadCore

/// Port of ContractionPolicyTest.kt.
final class ContractionPolicyTests: XCTestCase {
    let A = "\u{2019}"
    func fx(_ w: String, _ prev: String = "", sentenceStart: Bool = false, prev2: String = "") -> String? {
        ContractionPolicy.fixFor(w, prev: prev, sentenceStart: sentenceStart, prev2: prev2)
    }

    func testUnambiguousStemsAreRestoredWhateverPrecedesThem() {
        let e: [(String, String)] = [
            ("dont", "don\(A)t"), ("doesnt", "doesn\(A)t"), ("didnt", "didn\(A)t"), ("isnt", "isn\(A)t"),
            ("wasnt", "wasn\(A)t"), ("arent", "aren\(A)t"), ("werent", "weren\(A)t"), ("hasnt", "hasn\(A)t"),
            ("havent", "haven\(A)t"), ("hadnt", "hadn\(A)t"), ("couldnt", "couldn\(A)t"), ("wouldnt", "wouldn\(A)t"),
            ("shouldnt", "shouldn\(A)t"), ("im", "I\(A)m"), ("ive", "I\(A)ve"), ("youre", "you\(A)re"),
            ("youll", "you\(A)ll"), ("theyre", "they\(A)re"), ("thats", "that\(A)s"), ("whats", "what\(A)s"),
            ("theres", "there\(A)s"), ("hes", "he\(A)s"), ("shes", "she\(A)s"), ("itll", "it\(A)ll"),
            ("couldve", "could\(A)ve"), ("howve", "how\(A)ve"), ("aint", "ain\(A)t"), ("yall", "y\(A)all"),
        ]
        for (t, f) in e {
            XCTAssertEqual(fx(t), f, t)
            XCTAssertEqual(fx(t, "random"), f, t)
        }
    }

    func testCantAndWontUnlessANounReading() {
        XCTAssertEqual(fx("cant", "i"), "can\(A)t")
        XCTAssertEqual(fx("wont", "it"), "won\(A)t")
        XCTAssertEqual(fx("wont"), "won\(A)t")
        XCTAssertNil(fx("wont", "his"))
        XCTAssertNil(fx("cant", "the"))
    }

    func testIllIsIllExceptAfterAnAdjectiveCue() {
        for p in ["and", "that", "think", "okay", "but", "so", "guess", "maybe", "if", "me", "later", "sure", "tom", "you"] {
            XCTAssertEqual(fx("ill", p), "I\(A)ll", p)
        }
        XCTAssertEqual(fx("ill", "", sentenceStart: true), "I\(A)ll")
        for p in ["feel", "was", "is", "been", "very", "too", "get", "fell", "the", "an", "mentally", "seriously", "tom\(A)s", "tom's", "or"] {
            XCTAssertNil(fx("ill", p), p)
        }
        XCTAssertNil(fx("ill"))
    }

    func testIllAfterContractedBeNotOrDegreeWord() {
        for p in ["i'm", "i\(A)m", "im", "you're", "you\(A)re", "youre", "they're", "theyre", "we're", "she's", "he\(A)s", "hes", "that's", "it's",
                  "isn't", "isnt", "wasn't", "wasnt", "aren\(A)t", "weren't", "ain't",
                  "not", "really", "still", "pretty", "bit", "taken", "stay", "stayed", "remain"] {
            XCTAssertNil(fx("ill", p), p)
        }
        for p in ["so", "all", "just", "also", "always", "don't", "dont", "can't", "won't", "didn\(A)t", "hasn't"] {
            XCTAssertEqual(fx("ill", p), "I\(A)ll", p)
        }
    }

    func testIllAfterSoDependsOnTheWordBeforeTheSo() {
        for p2 in ["was", "is", "am", "i'm", "im", "you\(A)re", "looked", "feel", "feeling", "got", "become", "isn't", "not", "really"] {
            XCTAssertNil(fx("ill", "so", prev2: p2), p2)
        }
        for p2 in ["", "me", "text", "call", "ok", "that", "and", "think", "dont"] {
            XCTAssertEqual(fx("ill", "so", prev2: p2), "I\(A)ll", p2)
        }
        XCTAssertEqual(fx("ill", "", sentenceStart: true, prev2: "was"), "I\(A)ll")
    }

    func testLetsItsHellIdShedWed() {
        XCTAssertEqual(fx("lets", sentenceStart: true), "let\(A)s")
        XCTAssertEqual(fx("lets", "so"), "let\(A)s")
        XCTAssertNil(fx("lets", "she")); XCTAssertNil(fx("lets", "and"))
        XCTAssertEqual(fx("its", "maybe"), "it\(A)s")
        XCTAssertEqual(fx("its", "course"), "it\(A)s")
        XCTAssertEqual(fx("its", "sometimes"), "it\(A)s")
        for p in ["think", "if", "when", "because", "so", "but", "know", "whether", "now", "of", "wagged", "and"] { XCTAssertNil(fx("its", p), p) }
        XCTAssertNil(fx("its", sentenceStart: true))
        for p in ["think", "that", "said", "says", "when", "sure", "the", "to"] { XCTAssertNil(fx("hell", p), p) }
        XCTAssertNil(fx("hell", sentenceStart: true))
        XCTAssertEqual(fx("id", sentenceStart: true), "I\(A)d")
        XCTAssertEqual(fx("id", "if"), "I\(A)d")
        XCTAssertNil(fx("id", "user")); XCTAssertNil(fx("id", "photo"))
        XCTAssertEqual(fx("shed", "said"), "she\(A)d")
        XCTAssertNil(fx("shed", "garden")); XCTAssertNil(fx("shed", sentenceStart: true))
        XCTAssertEqual(fx("wed", "that"), "we\(A)d")
        XCTAssertNil(fx("wed", sentenceStart: true)); XCTAssertNil(fx("wed", "on"))
    }

    func testWereAndWellAreNeverRewritten() {
        for p in ["", "and", "so", "that", "what", "they"] { XCTAssertNil(fx("were", p)); XCTAssertNil(fx("well", p)) }
        XCTAssertNil(fx("were", sentenceStart: true)); XCTAssertNil(fx("well", sentenceStart: true))
    }

    func testAllCapsGetsTheUnambiguousFormsOnly() {
        XCTAssertEqual(ContractionPolicy.fixForAllCaps("dont"), "don\(A)t")
        XCTAssertNil(ContractionPolicy.fixForAllCaps("im"))
        XCTAssertNil(ContractionPolicy.fixForAllCaps("ive"))
        XCTAssertNil(ContractionPolicy.fixForAllCaps("ill"))
    }

    func testCapitaliseI() {
        XCTAssertEqual(ContractionPolicy.capitaliseI("i'm"), "I'm")
        XCTAssertEqual(ContractionPolicy.capitaliseI("i'll"), "I'll")
        XCTAssertEqual(ContractionPolicy.capitaliseI("i've"), "I've")
        XCTAssertEqual(ContractionPolicy.capitaliseI("i'd"), "I'd")
        XCTAssertEqual(ContractionPolicy.capitaliseI("i\(A)m"), "I\(A)m")
        XCTAssertNil(ContractionPolicy.capitaliseI("i'x")); XCTAssertNil(ContractionPolicy.capitaliseI("it's")); XCTAssertNil(ContractionPolicy.capitaliseI("i"))
    }

    func testEveryStemIsLowerCaseAndKeepsItsLetters() {
        for (stem, fix) in ContractionPolicy.ALWAYS {
            XCTAssertTrue(stem.allSatisfy { ("a"..."z").contains($0) }, stem)
            XCTAssertEqual(fix.lowercased().replacingOccurrences(of: A, with: ""), stem)
        }
        XCTAssertTrue(["dont", "im", "thats"].allSatisfy { ContractionPolicy.STEMS.contains($0) })
        XCTAssertFalse(ContractionPolicy.STEMS.contains("its"))
    }

    func testTheShippedAssetsParseAndHonourTheirOwnRules() throws {
        let r = Resources.forTests()
        let dict = Set(try XCTUnwrap(r.text("dict_full_en.txt")).components(separatedBy: "\n"))
        func lines(_ n: String) throws -> [String] {
            try XCTUnwrap(r.text(n)).components(separatedBy: "\n").filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty && !$0.hasPrefix("#") }
        }
        let typo = try lines("typo_map_en.txt")
        XCTAssertTrue((40...400).contains(typo.count))
        for l in typo {
            let p = l.components(separatedBy: "\t")
            XCTAssertEqual(p.count, 2, l)
            XCTAssertFalse(dict.contains(p[0]), p[0])
            XCTAssertNil(Autocorrect.TYPO[p[0]], p[0])
            XCTAssertTrue(p[0].allSatisfy { ("a"..."z").contains($0) })
            XCTAssertTrue(p[1].components(separatedBy: " ").allSatisfy { dict.contains($0) }, p[1])
        }
        let chat = try lines("chat_words_en.txt")
        XCTAssertEqual(chat.count, Set(chat).count)
        XCTAssertTrue(chat.allSatisfy { $0 == $0.lowercased() && !$0.isEmpty })
        let loan = try lines("loan_words_en.txt")
        XCTAssertTrue((80...400).contains(loan.count))
        XCTAssertEqual(loan.count, Set(loan).count)
        XCTAssertTrue(loan.allSatisfy { $0.allSatisfy { ("a"..."z").contains($0) } })
        XCTAssertTrue(loan.allSatisfy { !dict.contains($0) && !chat.contains($0) })
        XCTAssertTrue(loan.allSatisfy { w in !typo.contains { $0.hasPrefix(w + "\t") } })
        let table = CasingRules.parseTable(try XCTUnwrap(r.text("casing_en.txt")))
        XCTAssertTrue(table.count > 1000)
        XCTAssertNil(table["microsoft"])
        XCTAssertEqual(table["tom"]?.canonical, "Tom")
        XCTAssertEqual(table["tom"]?.flag, .always)
        XCTAssertNotEqual(table["will"]?.flag, .always)
        for w in ["victor", "dame", "grande", "mesa", "mustang", "hart", "cole", "sigma", "prof", "rev", "realty", "soundproofing",
                  "uncategorized", "scr", "hfs", "matic", "slm", "huf", "bhk", "lol", "omg", "brb", "ttyl", "thx", "np", "tbh", "imo", "imho", "wtf"] {
            XCTAssertNil(table[w], w)
        }
        XCTAssertEqual(table["asap"]?.canonical, "ASAP")
        XCTAssertTrue(table.keys.allSatisfy { !CasingRules.NEVER_RECASE.contains($0) })
    }
}

/// Port of UserCorrectionsTest.kt (minus PrefSanitizer and the Settings CorrectionRows, which
/// are not typing code). Storage is the `user_corrections.json` file on iOS.
final class UserCorrectionsTests: TypingTestCase {
    func testCleanFoldsAndTrims() {
        XCTAssertEqual(UserCorrections.clean("  Don\u{2019}t "), "don't")
        XCTAssertEqual(UserCorrections.clean("E-Mail"), "e-mail")
        XCTAssertEqual(UserCorrections.clean("a"), "a")
        XCTAssertEqual(UserCorrections.clean(String(repeating: "X", count: 32)), String(repeating: "x", count: 32))
    }
    func testCleanRejectsNonWords() {
        for bad in ["", "   ", String(repeating: "x", count: 33), "two words", "a1", "a_b", "'", "-", "a/b", "http://x", "a\nb", "💥"] {
            XCTAssertNil(UserCorrections.clean(bad), bad)
        }
        XCTAssertNil(UserCorrections.clean(nil))
    }
    func testPair() {
        XCTAssertEqual(UserCorrections.pair("Teh", "the").map { [$0.0, $0.1] }, ["teh", "the"])
        XCTAssertNil(UserCorrections.pair("the", "THE"))
        XCTAssertNil(UserCorrections.pair("teh", "th e"))
        XCTAssertNil(UserCorrections.pair("", "the"))
    }
    func testParseKeepsValidPairsInOrder() {
        let raw = #"{"teh":"the","Bad Key":"x","same":"same","num":5,"nul":null,"UP":"Fixed","ok-ok":"fine"}"#
        XCTAssertEqual(UserCorrections.parse(raw).entries.map { "\($0.0)=\($0.1)" }, ["teh=the", "up=fixed", "ok-ok=fine"])
        for junk in [nil, "", "  ", "not json", "[1,2]", "\"x\"", "{"] { XCTAssertTrue(UserCorrections.parse(junk).isEmpty, junk ?? "nil") }
    }
    func testParseIsCapped() {
        var parts: [String] = []
        let letters = Array("abcdefghij")
        for i in 0..<600 {
            let k = "w" + String(letters[i % 10]) + String(repeating: "x", count: i / 10 % 5) + String(repeating: "z", count: i / 50 + 1)
            parts.append("\"\(k)\":\"fixed\"")
        }
        XCTAssertLessThanOrEqual(UserCorrections.parse("{" + parts.joined(separator: ",") + "}").count, UserCorrections.MAX_ENTRIES)
    }
    func testSanitizeIsIdempotent() {
        let once = UserCorrections.sanitize(#"{"Teh":"The","bad key":"x"}"#)
        XCTAssertEqual(once, #"{"teh":"the"}"#)
        XCTAssertTrue(UserCorrections.isCanonical(once))
        XCTAssertEqual(UserCorrections.sanitize(once), once)
        XCTAssertEqual(UserCorrections.sanitize("garbage"), "{}")
    }
    func testWithAndWithout() {
        let one = UserCorrections.with(OrderedRules(), "Teh", "The").0!
        XCTAssertEqual(one, OrderedRules([("teh", "the")]))
        XCTAssertEqual(UserCorrections.with(one, "teh", "tha").0, OrderedRules([("teh", "tha")]))
        XCTAssertEqual(UserCorrections.with(one, "t h", "x").1, .BAD_TYPO)
        XCTAssertEqual(UserCorrections.with(one, "abc", "a b").1, .BAD_FIX)
        XCTAssertEqual(UserCorrections.with(one, "abc", "ABC").1, .SAME)
        let letters = Array("abcdefghijklmnopqrstuvwxyz")
        let full = OrderedRules((0..<UserCorrections.MAX_ENTRIES).map { ("t\(letters[$0 % 26])" + String(repeating: "b", count: $0 / 26 + 1), "fixed") })
        XCTAssertEqual(full.count, UserCorrections.MAX_ENTRIES)
        XCTAssertEqual(UserCorrections.with(full, "brandnew", "fixed").1, .FULL)
        XCTAssertNil(UserCorrections.with(full, full.keys[0], "other").1)
        XCTAssertTrue(UserCorrections.without(one, "TEH").isEmpty)
    }
    func testSaveAndLoadRoundTripThroughTheFile() {
        let blob = JSONBlobFile.corrections(prefs: newPrefs())
        UserCorrections.save(blob, OrderedRules([("teh", "the"), ("frend", "friend")]))
        XCTAssertEqual(UserCorrections.load(blob), OrderedRules([("teh", "the"), ("frend", "friend")]))
        UserCorrections.save(blob, OrderedRules())
        XCTAssertTrue(UserCorrections.load(blob).isEmpty)
    }
    func testNeverListEditing() {
        let p = newPrefs(["no_correct": "ok"])
        XCTAssertTrue(UserCorrections.addNever(p, "Teh"))
        XCTAssertFalse(UserCorrections.addNever(p, "teh"))
        XCTAssertFalse(UserCorrections.addNever(p, "a b"))
        XCTAssertEqual(UserCorrections.neverWords(p), ["ok", "teh"])
        NeverCorrectStats.bump(p, "teh")
        UserCorrections.removeNever(p, "teh")
        XCTAssertEqual(UserCorrections.neverWords(p), ["ok"])
        XCTAssertEqual(NeverCorrectStats.count(NeverCorrectStats.load(p), "teh"), 0)
    }
}

/// Port of NeverCorrectStatsTest.kt.
final class NeverCorrectStatsTests: TypingTestCase {
    private func store(_ j: String) -> OrderedJSONObject { OrderedJSONObject.parseOrEmpty(j) }

    func testCountsReadsEachWordsOwnCount() {
        let s = store(#"{"teh":{"count":5,"lastMs":1},"ok":{"count":1,"lastMs":2}}"#)
        XCTAssertEqual(NeverCorrectStats.counts(s).map { "\($0.0)=\($0.1)" }, ["teh=5", "ok=1"])
    }
    func testCountIsZeroWithNoEntry() { XCTAssertEqual(NeverCorrectStats.count(store("{}"), "nope"), 0) }
    func testBumpOnANewWordStartsAtOne() {
        let s = store("{}")
        NeverCorrectStats.bump(s, "fresh", nowMs: 42)
        XCTAssertEqual(NeverCorrectStats.count(s, "fresh"), 1)
        XCTAssertEqual(s.optJSONObject("fresh")?.optInt("lastMs"), 42)
    }
    func testBumpIncrements() {
        let s = store(#"{"teh":{"count":3,"lastMs":100}}"#)
        NeverCorrectStats.bump(s, "teh", nowMs: 500)
        XCTAssertEqual(NeverCorrectStats.count(s, "teh"), 4)
        XCTAssertEqual(s.optJSONObject("teh")?.optInt("lastMs"), 500)
    }
    func testBumpTrimsAndLowercases() {
        let s = store("{}")
        NeverCorrectStats.bump(s, "  TEH  ")
        XCTAssertEqual(NeverCorrectStats.count(s, "teh"), 1)
        XCTAssertEqual(s.keys, ["teh"])
    }
    func testBumpOnABlankWordIsANoOp() {
        let s = store("{}")
        NeverCorrectStats.bump(s, "   ")
        XCTAssertTrue(s.keys.isEmpty)
    }
    func testRemove() {
        let s = store(#"{"teh":{"count":2,"lastMs":1}}"#)
        NeverCorrectStats.remove(s, "teh")
        XCTAssertNil(s.opt("teh"))
        NeverCorrectStats.remove(s, "nope")
    }
    func testBumpEvictsTheWeakestPastTheCap() {
        var parts: [String] = []
        for i in 1...NeverCorrectStats.MAX_ENTRIES { parts.append("\"w\(i)\":{\"count\":\(i),\"lastMs\":0}") }
        let s = store("{" + parts.joined(separator: ",") + "}")
        XCTAssertEqual(s.keys.count, NeverCorrectStats.MAX_ENTRIES)
        NeverCorrectStats.bump(s, "fresh")
        XCTAssertEqual(s.keys.count, NeverCorrectStats.KEEP_ENTRIES)
        XCTAssertNotNil(s.opt("w\(NeverCorrectStats.MAX_ENTRIES)"))
        XCTAssertNil(s.opt("w1"))
    }
    func testSaveLoadAndPrefsBump() {
        let p = newPrefs()
        let s = store("{}")
        NeverCorrectStats.bump(s, "teh", nowMs: 7)
        NeverCorrectStats.save(p, s)
        XCTAssertEqual(NeverCorrectStats.count(NeverCorrectStats.load(p), "teh"), 1)
        NeverCorrectStats.bump(p, "teh")
        XCTAssertEqual(NeverCorrectStats.count(NeverCorrectStats.load(p), "teh"), 2)
    }
}

/// Port of LangGuessTest.kt.
final class LangGuessTests: XCTestCase {
    let english: Set<String> = ["the", "hello", "work", "was", "in"]
    let german: Set<String> = ["und", "nicht", "ich", "was", "in"]
    func guess(_ w: String, _ lang2: String = "de") -> String {
        LangGuess.of(w, isEnglish: { self.english.contains($0) }, lang2: lang2, isLang2: { self.german.contains($0) })
    }
    func testWordLists() {
        XCTAssertEqual(guess("hello"), "en")
        XCTAssertEqual(guess("was"), "en")
        XCTAssertEqual(guess("nicht"), "de")
        XCTAssertEqual(guess("nicht", "off"), "?")
        XCTAssertEqual(guess("zxqv"), LangGuess.UNKNOWN)
    }
    func testScripts() {
        let e = [("नमस्ते", "Deva"), ("привет", "Cyrl"), ("你好", "Hani"), ("ありがとう", "Kana"), ("안녕", "Hang"),
                 ("مرحبا", "Arab"), ("γειά", "Grek"), ("שלום", "Hebr"), ("สวัสดี", "Thai")]
        for (w, s) in e { XCTAssertEqual(guess(w), "script:\(s)", w) }
        XCTAssertNil(LangGuess.script("café")); XCTAssertNil(LangGuess.script("don't")); XCTAssertNil(LangGuess.script("123"))
    }
    func testLabels() {
        XCTAssertEqual(LangGuess.label("en"), "English")
        XCTAssertEqual(LangGuess.label("hi"), "Hindi (romanised)")
        XCTAssertEqual(LangGuess.label("de"), "Deutsch")
        XCTAssertEqual(LangGuess.label("script:Deva"), "Devanagari script")
        XCTAssertTrue(LangGuess.label("?").hasPrefix("Not recognised"))
        XCTAssertEqual(LangGuess.label("zz"), "zz")
    }
}

/// Port of DictAssetsTest.kt.
final class DictAssetsTests: TypingTestCase {
    func testPacksAndLanguagesParse() {
        for n in ["tech", "slang", "names"] {
            let w = DictAssets.pack(n, TypingTestCase.res)
            XCTAssertFalse(w.isEmpty, n)
            XCTAssertTrue(w.allSatisfy { $0 == $0.lowercased() }, n)
        }
        let hi = DictAssets.lang("hi", TypingTestCase.res)
        XCTAssertFalse(hi.isEmpty)
        XCTAssertTrue(hi.allSatisfy { $0 == $0.lowercased() })
    }
    func testUnknownNamesDegradeToEmpty() {
        XCTAssertTrue(DictAssets.pack("does_not_exist", TypingTestCase.res).isEmpty)
        XCTAssertTrue(DictAssets.lang("xx", TypingTestCase.res).isEmpty)
    }
    func testResultsAreCached() {
        XCTAssertEqual(DictAssets.pack("tech", TypingTestCase.res), DictAssets.pack("tech", TypingTestCase.res))
    }
}
