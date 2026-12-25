import Foundation

/// The maker's house brand: names, links and the design tokens About / The House / Licences borrow from the site.
/// Constants only; nothing is fetched. Colours are 0xAARRGGBB. Kotlin source: HouseBrand.kt.
public enum HouseBrand {
    public static let NAME = "asystemofcells"
    public static let TAGLINE = "small, quiet apps, on your device"
    public static let STEM_LINE = "Cells interlinked within one stem."
    public static let SITE = "https://asystemofcells.com"
    public static let CLACKPAD_URL = "\(SITE)/clackpad"
    public static let ABOUT_URL = "\(SITE)/about"
    public static let PRIVACY_URL = "\(SITE)/privacy"
    public static let TERMS_URL = "\(SITE)/clackpad/terms"
    public static let CONTACT_URL = "\(SITE)/contact"
    public static let TIP_JAR_URL = "https://ko-fi.com/asystemofcells"
    public static let SUPPORT_EMAIL = "clackpad@asystemofcells.com"
    public static let BG: UInt32 = 0xFF0B0B0C
    public static let SURFACE: UInt32 = 0xFF121212
    public static let INK: UInt32 = 0xFFF0EDE6
    public static let INK_MUTED: UInt32 = 0x9EF0EDE6   // .62
    public static let INK_FAINT: UInt32 = 0x57F0EDE6   // .34
    public static let HAIRLINE: UInt32 = 0x1FF0EDE6    // .12
    public static let RADIUS_DP: Float = 10
    public static let PILL_RADIUS_DP: Float = 999
    public static let CLACKPAD_ACCENT: UInt32 = 0xFFE8A33D
    public static let MARK_AMBER: UInt32 = 0xFFE0A458
    public static let STATUS_LIVE: UInt32 = 0xFF3DDC84
    public static let STATUS_BETA: UInt32 = 0xFF08FED5
}

/// Kotlin source: SuiteData.kt.
public enum PlayState: String { case LIVE, BETA, NONE }
/// Kotlin source: SuiteData.kt.
public struct SuitePlay: Equatable { public let state: PlayState, url: String? }
/// A recorded Play content rating; never inferred. Kotlin source: SuiteData.kt.
public struct SuiteAgeRating: Equatable {
    public let age: Int, asOf: String
    public init(age: Int, asOf: String) { self.age = age; self.asOf = asOf }
    public static let AGES: Set<Int> = [3, 7, 12, 16, 18]
}
/// Kotlin source: SuiteData.kt.
public struct SuiteGroup: Equatable { public let id: String, title: String, blurb: String? }
/// Kotlin source: SuiteData.kt.
public struct SuiteApp: Equatable {
    public let id: String, name: String, group: String
    public let accent: UInt32
    public let blurb: String?, status: String?
    public let url: String
    public let external: Bool, isSelf: Bool
    public let play: SuitePlay?, ageRating: SuiteAgeRating?
    public var monogram: String { name.first.map { String($0).uppercased() } ?? "" }
}
/// Kotlin source: SuiteData.kt.
public struct Suite: Equatable {
    public let schema: Int, source: String, fetched: String, tagline: String?
    public let groups: [SuiteGroup], apps: [SuiteApp]
    public func appsIn(_ groupId: String) -> [SuiteApp] { apps.filter { $0.group == groupId } }
}

public struct SuiteDataError: Error, CustomStringConvertible { public let description: String }

/// The bundled house list (`assets/suite.json`), static and dated; parsing is strict so bad data fails a test.
/// Kotlin source: SuiteData.kt.
public enum SuiteData {
    public static let ASSET = "suite.json"
    public static let STATUSES: Set<String> = ["beta", "soon", "live"]

    public static func load(_ resources: Resources = .shared) throws -> Suite {
        guard let t = resources.text(ASSET) else { throw SuiteDataError(description: "\(ASSET) missing") }
        return try parse(t)
    }

    public static func parse(_ json: String) throws -> Suite {
        func fail(_ s: String) -> SuiteDataError { SuiteDataError(description: s) }
        let root: DJObject
        do { root = try DJParser.object(json) } catch { throw fail("not JSON") }
        func str(_ o: DJObject, _ k: String) throws -> String { guard let s = o[k]?.stringValue else { throw fail("\(k) missing") }; return s }
        func optStr(_ o: DJObject, _ k: String) -> String? {
            guard let s = o[k]?.stringValue, !DataChars.trim(s).isEmpty else { return nil }; return s
        }
        func int(_ o: DJObject, _ k: String) throws -> Int {
            guard let v = o[k], v.isNumber, let i = v.int64Value else { throw fail("\(k) is not a number") }; return Int(i)
        }
        guard let ga = root.optArray("groups") else { throw fail("groups missing") }
        let groups = try ga.map { v -> SuiteGroup in
            guard let g = v.objectValue else { throw fail("bad group") }
            return SuiteGroup(id: try str(g, "id"), title: try str(g, "title"), blurb: optStr(g, "blurb"))
        }
        if Set(groups.map(\.id)).count != groups.count { throw fail("duplicate group id") }
        let gids = Set(groups.map(\.id))
        guard let aa = root.optArray("apps") else { throw fail("apps missing") }
        let apps = try aa.map { v -> SuiteApp in
            guard let o = v.objectValue else { throw fail("bad app") }
            let id = try str(o, "id"), group = try str(o, "group")
            if !gids.contains(group) { throw fail("\(id): unknown group \(group)") }
            let url = try str(o, "url")
            if !url.hasPrefix("https://") { throw fail("\(id): url must be https (\(url))") }
            let status = optStr(o, "status")
            if let status, !STATUSES.contains(status) { throw fail("\(id): unknown status \(status)") }
            guard let accent = parseColor(try str(o, "accent")) else { throw fail("\(id): bad accent") }
            var play: SuitePlay? = nil
            if let p = o["play"], !p.isNull {
                guard let po = p.objectValue else { throw fail("\(id): bad play") }
                let s = try str(po, "state")
                guard let st = ["live": PlayState.LIVE, "beta": .BETA, "none": .NONE][s] else { throw fail("\(id): unknown play state \(s)") }
                play = SuitePlay(state: st, url: optStr(po, "url"))
            }
            var age: SuiteAgeRating? = nil
            if let r = o["ageRating"], !r.isNull {
                guard let ro = r.objectValue else { throw fail("\(id): bad ageRating") }
                let a = SuiteAgeRating(age: try int(ro, "age"), asOf: try str(ro, "asOf"))
                if !SuiteAgeRating.AGES.contains(a.age) { throw fail("\(id): age rating \(a.age) is not a Play tier") }
                if DataChars.trim(a.asOf).isEmpty { throw fail("\(id): age rating needs an asOf date") }
                age = a
            }
            return SuiteApp(id: id, name: try str(o, "name"), group: group, accent: accent, blurb: optStr(o, "blurb"), status: status, url: url,
                            external: o.optBoolean("external", false), isSelf: o.optBoolean("self", false), play: play, ageRating: age)
        }
        if Set(apps.map(\.id)).count != apps.count { throw fail("duplicate app id") }
        return Suite(schema: try int(root, "schema"), source: try str(root, "source"), fetched: try str(root, "fetched"),
                     tagline: optStr(root, "tagline"), groups: groups, apps: apps)
    }

    /// Android `Color.parseColor` for `#RRGGBB` / `#AARRGGBB`.
    static func parseColor(_ s: String) -> UInt32? {
        guard s.hasPrefix("#"), let v = UInt32(s.dropFirst(), radix: 16) else { return nil }
        switch s.count { case 7: return 0xFF000000 | v; case 9: return v; default: return nil }
    }
}

/// What a suite card says about Google Play, from the bundled data only. Kotlin source: StoreBadge.kt.
public enum StoreState { case ON_PLAY, BETA, NOT_YET }
/// Kotlin source: StoreBadge.kt.
public struct StoreBadge: Equatable {
    public let state: StoreState, label: String, linkUrl: String?, ageRating: Int?, description: String
}
/// Kotlin source: StoreBadge.kt.
public enum StoreBadges {
    public static func resolve(_ app: SuiteApp) -> StoreBadge? {
        guard let play = app.play else { return nil }
        if play.state == .LIVE, let u = play.url, !DataChars.trim(u).isEmpty {
            return StoreBadge(state: .ON_PLAY, label: "On Google Play", linkUrl: u, ageRating: age(app), description: "Google Play: on Google Play" + speech(app))
        }
        if play.state == .BETA {
            let link = play.url.flatMap { DataChars.trim($0).isEmpty ? nil : $0 } ?? app.url
            return StoreBadge(state: .BETA, label: "Beta", linkUrl: link, ageRating: age(app), description: "Google Play: beta" + speech(app))
        }
        return StoreBadge(state: .NOT_YET, label: "Not yet", linkUrl: nil, ageRating: nil, description: "Google Play: not available yet")
    }
    private static func age(_ a: SuiteApp) -> Int? {
        guard let r = a.ageRating, SuiteAgeRating.AGES.contains(r.age), !DataChars.trim(r.asOf).isEmpty else { return nil }
        return r.age
    }
    private static func speech(_ a: SuiteApp) -> String { age(a).map { ". Rated for ages \($0) and over" } ?? "" }
}

/// Kotlin source: LicenceCatalog.kt (`LicenceGroup`).
public enum LicenceGroup: CaseIterable {
    case DICTIONARY, FONTS, GRAPH, AI, ART, CODE
    public var title: String {
        switch self {
        case .DICTIONARY: return "Dictionary data"
        case .FONTS: return "Fonts"
        case .GRAPH: return "Graph"
        case .AI: return "AI models"
        case .ART: return "Stickers & art"
        case .CODE: return "Code"
        }
    }
}

/// Kotlin source: LicenceCatalog.kt (`LicenceComponent`).
public struct LicenceComponent: Equatable {
    public let id: String, group: LicenceGroup, name: String, tag: String, whatFor: String, url: String?, textAsset: String, copyright: String
}

/// Every third-party component whose notice the app carries; full texts are assets (read through `Resources`).
/// Kotlin source: LicenceCatalog.kt.
public enum LicenceCatalog {
    private static func c(_ id: String, _ g: LicenceGroup, _ name: String, _ tag: String, _ whatFor: String, _ url: String?, _ asset: String, _ copy: String) -> LicenceComponent {
        LicenceComponent(id: id, group: g, name: name, tag: tag, whatFor: whatFor, url: url, textAsset: asset, copyright: copy)
    }
    public static let all: [LicenceComponent] = [
        c("wordnet", .DICTIONARY, "WordNet 3.0", "WordNet", "Word meanings, synonyms, antonyms", "https://wordnet.princeton.edu",
          "defs/WORDNET-LICENSE.txt", "WordNet 3.0 Copyright 2006 by Princeton University"),
        c("wordfreq", .DICTIONARY, "wordfreq and english-words", "Apache-2.0", "Word frequency list for suggestions", "https://github.com/rspeer/wordfreq",
          "licences/wordfreq.txt", "Apache License 2.0"),
        c("ngram-corpora", .DICTIONARY, "Next-word corpora", "Mixed open", "Word-pair statistics (counts only, no text)", "https://doi.org/10.24432/C5CC84",
          "licences/ngram-corpora.txt", "doi:10.24432/C5CC84"),
        c("jmdict", .DICTIONARY, "JMdict and KANJIDIC2", "CC BY-SA 4.0", "Japanese dictionary", "https://www.edrdg.org/edrdg/licence.html",
          "licences/jmdict.txt", "James William BREEN"),
        c("cc-cedict", .DICTIONARY, "CC-CEDICT", "CC BY-SA 4.0", "Chinese dictionary", "https://www.mdbg.net/chinese/dictionary?page=cc-cedict",
          "licences/cc-cedict.txt", "mdbg.net/chinese/dictionary?page=cc-cedict"),
        c("kanjivg", .DICTIONARY, "KanjiVG", "CC BY-SA 3.0", "Stroke-order graphics", "https://kanjivg.tagaini.net",
          "licences/kanjivg.txt", "Copyright Ulrich Apel"),
        c("wiktextract", .DICTIONARY, "Wiktionary via Wiktextract", "CC BY-SA 4.0", "German, French, Italian, Spanish, Korean, Arabic", "https://kaikki.org",
          "licences/wiktextract.txt", "Tatu Ylonen"),
        c("noto-sans", .FONTS, "Noto Sans", "OFL-1.1", "Letters on the language tiles", "https://openfontlicense.org",
          "licences/noto-sans.txt", "Copyright 2022 The Noto Project Authors"),
        c("inter", .FONTS, "Inter", "OFL-1.1", "Labels on the AI tab's tone cards", "https://github.com/rsms/inter",
          "fonts/Inter-OFL.txt", "Copyright 2016 The Inter Project Authors"),
        c("keypad-fonts", .FONTS, "Numpad typefaces", "OFL-1.1", "Digits on the payment keypad", "https://openfontlicense.org",
          "licences/keypad-fonts.txt", "Copyright 2020 The Arimo Project Authors"),
        c("antv-g6", .GRAPH, "AntV G6", "MIT", "Draws the Notes graph and the word graph", "https://g6.antv.antgroup.com",
          "vendor/g6-LICENSE.txt", "Copyright (c) 2018 Alipay.inc"),
        c("asoc-viz", .GRAPH, "ASOC viz-kit", "Apache-2.0", "Draws the charts on Analytics & Trends", "https://github.com/mbaliga/Shared-Libraries-asoc",
          "licences/asoc-viz.txt", "Apache License, Version 2.0"),
        c("mlkit", .AI, "Google ML Kit and MediaPipe", "Google / Apache", "On-device smart reply, translation, handwriting, rewriting",
          "https://developers.google.com/ml-kit/terms", "licences/mlkit.txt", "developers.google.com/ml-kit/terms"),
        c("models", .AI, "Downloadable models", "Per model", "Optional on-device models you choose to download", "https://ai.google.dev/gemma/terms",
          "licences/models.txt", "Gemma Terms of Use"),
        c("stickers", .ART, "Bao and Fauna sticker packs", "Original", "The built-in sticker packs", nil,
          "licences/stickers.txt", "original artwork supplied by the project owner"),
        c("default-gifs", .ART, "Starter GIFs", "Third-party", "The 16 GIFs seeded on first run", nil,
          "licences/default-gifs.txt", "licence to them is granted"),
        c("streamline", .ART, "Streamline “Sharp” icons", "CC BY 4.0", "Interface icons", "https://streamlinehq.com",
          "licences/streamline.txt", "Streamline"),
        c("lucide", .ART, "Lucide icons", "CC BY 4.0", "Interface icons", "https://lucide.dev", "licences/lucide.txt", "Lucide"),
        c("fsrs", .CODE, "FSRS-6 (py-fsrs)", "MIT", "Flashcard scheduling in the Wordbook", "https://github.com/open-spaced-repetition/py-fsrs",
          "licences/fsrs.txt", "Copyright (c) 2022 Open Spaced Repetition"),
        c("llama-cpp", .CODE, "llama.cpp and ggml", "MIT", "Runs downloaded .gguf models on the device", "https://github.com/ggml-org/llama.cpp",
          "licences/llama-cpp.txt", "Copyright (c) 2023-2024 The ggml authors"),
        c("android-libs", .CODE, "AndroidX, Guava, Shizuku API", "Apache-2.0", "Core Android, utility and pointer-control libraries",
          "https://www.apache.org/licenses/LICENSE-2.0", "licences/android-libs.txt", "Apache License, Version 2.0"),
    ]

    /// Parts of the Android app the iOS app does not contain: it draws its own graph and charts, uses Apple's frameworks for AI
    /// and translation, runs no downloaded models and types on its own number pad.
    public static let androidOnly: Set<String> = ["antv-g6", "asoc-viz", "mlkit", "models", "llama-cpp", "android-libs", "keypad-fonts"]
    public static let ios: [LicenceComponent] = all.filter { !androidOnly.contains($0.id) }

    public static func inGroup(_ g: LicenceGroup) -> [LicenceComponent] { all.filter { $0.group == g } }

    /// The full required text, trimmed; "" if the asset cannot be read.
    public static func fullText(_ c: LicenceComponent, resources: Resources = .shared) -> String {
        resources.text(c.textAsset).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) } ?? ""
    }
}
