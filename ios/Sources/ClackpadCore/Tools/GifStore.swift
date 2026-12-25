import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The user's GIF library ("My GIFs"): files in `AppGroup.directory(.gifs)`, newest first by
/// modification time, plus the bundled starter GIFs seeded into it once (`DefaultGifs`).
/// Ports HorizKeebService.kt `doGifList` / gifs dir handling and `DefaultGifs.kt`.
///
/// iOS: a keyboard cannot insert an image into the host field; the GIF tab copies the file to
/// the pasteboard (`ToolsHost.copyToPasteboard(imageData:uti:)`, Full Access) and asks the
/// user to paste. Importing new GIFs happens in the container app (a keyboard cannot present
/// a document picker), which writes into the same App Group folder.
public final class GifStore {
    nonisolated(unsafe) public static var shared = GifStore(directory: AppGroup.directory(.gifs))

    public let directory: URL
    private let prefs: () -> Prefs
    private let lock = NSLock()

    public init(directory: URL, prefs: @escaping () -> Prefs = { Prefs.shared }) {
        self.directory = directory
        self.prefs = prefs
    }

    /// GIF file names, newest first.
    public func list() -> [String] {
        let fm = FileManager.default
        guard let names = try? fm.contentsOfDirectory(atPath: directory.path) else { return [] }
        let gifs = names.filter { $0.lowercased().hasSuffix(".gif") && !$0.hasSuffix(DefaultGifs.tempSuffix) }
        let dated = gifs.map { n -> (String, Date) in
            let d = (try? fm.attributesOfItem(atPath: directory.appendingPathComponent(n).path)[.modificationDate] as? Date) ?? .distantPast
            return (n, d ?? .distantPast)
        }
        return dated.sorted { $0.1 != $1.1 ? $0.1 > $1.1 : $0.0 < $1.0 }.map { $0.0 }
    }

    public func url(_ name: String) -> URL { directory.appendingPathComponent(name) }

    /// Mapped file bytes (cheap: no copy until touched).
    public func data(_ name: String) -> Data? { try? Data(contentsOf: url(name), options: .mappedIfSafe) }

    /// Adds a GIF (container app import, or a Tenor result the user chose to keep).
    @discardableResult
    public func add(data: Data, suggestedName: String) throws -> String {
        lock.lock(); defer { lock.unlock() }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var base = suggestedName.lowercased().replacingOccurrences(of: ".gif", with: "")
        base = String(base.map { $0.isLetter || $0.isNumber || $0 == "-" ? $0 : "-" }).trimmingCharacters(in: CharacterSet(charactersIn: "-"))
        if base.isEmpty || base.hasPrefix(DefaultGifs.destPrefix) { base = "gif-\(Int(Date().timeIntervalSince1970))" }
        var name = base + ".gif", n = 2
        while FileManager.default.fileExists(atPath: url(name).path) { name = "\(base)-\(n).gif"; n += 1 }
        try data.write(to: url(name), options: [.atomic])
        return name
    }

    /// Deletes a GIF; a deleted starter GIF never comes back (`DefaultGifs.noteDeleted`).
    public func delete(_ name: String, resources: Resources = .shared) {
        try? FileManager.default.removeItem(at: url(name))
        DefaultGifs.noteDeleted(prefs(), name: name, resources: resources)
    }

    /// Seeds the starter GIFs if the stored seed version is behind (idempotent, cheap once done).
    @discardableResult
    public func seedDefaultsIfNeeded(resources: Resources = .shared) -> Bool {
        lock.lock(); defer { lock.unlock() }
        return DefaultGifs.seed(resources: resources, prefs: prefs(), dir: directory)
    }

    /// Search over the starter GIFs' titles/keywords and every file name.
    public func search(_ query: String, resources: Resources = .shared) -> [String] {
        let q = query.lowercased().trimmingCharacters(in: .whitespaces)
        if q.isEmpty { return list() }
        let index = DefaultGifs.searchIndex(resources: resources)
        return list().filter { n in
            DefaultGifs.matches(index[n], q) || n.lowercased().replacingOccurrences(of: "-", with: " ").contains(q)
        }
    }
}

/// Bundled starter GIFs (`assets/default_gifs/manifest.json`). Ports `DefaultGifs.kt`.
public enum DefaultGifs {
    public static let seedVersion = 2
    public static let prefVersion = "default_gifs_seed_version"
    public static let prefDeleted = "default_gifs_deleted"
    public static let assetDir = "default_gifs"
    public static let manifestAsset = "default_gifs/manifest.json"
    public static let destPrefix = "default_"
    public static let tempSuffix = ".seeding.tmp"
    public static let seedBaseMtimeMs: Int64 = 1_420_070_400_000
    public static let seedMtimeStepMs: Int64 = 1_000

    static let retiredV1: [String] = [
        "tom-and-cat-ring", "hamster-your-meme", "spongebob-toothbrush", "dark-room-red-glow",
        "simpsons-thats-the-joke", "ostrich-ahaha", "homer-brain-monkey", "this-is-fine-dog",
        "beaver-dam", "technically-correct", "nibbling-cage-bars", "anakin-padme-looks",
        "okay-this-is-crazy", "viva-la-resolution", "please-sir-some-less", "first-of-all-yikes",
    ].map { "\(destPrefix)\($0).gif" }

    public struct Entry: Equatable, Sendable {
        public let file: String
        public let title: String
        public let keywords: [String]
        public let since: Int
        public var destName: String { (try? DefaultGifs.destName(file)) ?? file }
    }

    public struct Copy: Equatable, Sendable {
        public let entry: Entry
        public let destName: String
        public let index: Int
        public let lastModified: Int64
    }

    public struct ManifestError: Error { public let reason: String }

    /// `01-signing-hands.gif` -> `default_signing-hands.gif`.
    public static func destName(_ file: String) throws -> String {
        guard let re = try? NSRegularExpression(pattern: "^(?:\\d+-)?([a-z0-9][a-z0-9-]*)\\.gif$"),
              let m = re.firstMatch(in: file, range: NSRange(location: 0, length: (file as NSString).length)),
              m.range.length == (file as NSString).length else {
            throw ManifestError(reason: "not a valid default GIF asset name: '\(file)'")
        }
        return destPrefix + (file as NSString).substring(with: m.range(at: 1)) + ".gif"
    }

    public static func lastModified(forIndex i: Int) -> Int64 { seedBaseMtimeMs - Int64(i) * seedMtimeStepMs }

    public static func parseManifest(_ json: String) throws -> [Entry] {
        guard let arr = try JSONSerialization.jsonObject(with: Data(json.utf8)) as? [Any] else { throw ManifestError(reason: "not an array") }
        var out: [Entry] = []
        var seen = Set<String>()
        for (i, e) in arr.enumerated() {
            guard let o = e as? [String: Any], let file = o["file"] as? String, let title = o["title"] as? String else {
                throw ManifestError(reason: "entry \(i) malformed")
            }
            let dest = try destName(file)
            guard !title.trimmingCharacters(in: .whitespaces).isEmpty else { throw ManifestError(reason: "entry \(i) blank title") }
            let since = (o["since"] as? NSNumber)?.intValue ?? 1
            guard since >= 1 else { throw ManifestError(reason: "entry \(i) since=\(since)") }
            guard seen.insert(dest).inserted else { throw ManifestError(reason: "entry \(i) duplicate \(dest)") }
            out.append(Entry(file: file, title: title, keywords: (o["keywords"] as? [Any])?.compactMap { $0 as? String } ?? [], since: since))
        }
        return out
    }

    /// Which entries to copy: newer than the stored version, not present, not deleted by the user.
    public static func plan(_ entries: [Entry], existing: Set<String>, storedVersion: Int,
                            deleted: Set<String> = [], targetVersion: Int = seedVersion) -> [Copy] {
        if storedVersion >= targetVersion { return [] }
        var planned = Set<String>()
        var out: [Copy] = []
        for (i, e) in entries.enumerated() {
            if e.since <= storedVersion { continue }
            let d = e.destName
            if existing.contains(d) || deleted.contains(d) || !planned.insert(d).inserted { continue }
            out.append(Copy(entry: e, destName: d, index: i, lastModified: lastModified(forIndex: i)))
        }
        return out
    }

    public static func buildSearchIndex(_ entries: [Entry]) -> [String: String] {
        Dictionary(entries.map { ($0.destName, ([$0.title] + $0.keywords).joined(separator: " ").lowercased()) }, uniquingKeysWith: { a, _ in a })
    }

    public static func matches(_ searchText: String?, _ queryLower: String) -> Bool {
        guard let s = searchText else { return false }
        let q = queryLower.trimmingCharacters(in: .whitespaces)
        if q.isEmpty { return false }
        if s.contains(q) { return true }
        let words = q.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        return words.count > 1 && words.allSatisfy { s.contains($0) }
    }

    nonisolated(unsafe) private static var cache: (base: URL, entries: [Entry])?

    public static func entries(resources: Resources) -> [Entry] {
        if let c = cache, c.base == resources.baseURL { return c.entries }
        let parsed = (resources.text(manifestAsset)).flatMap { try? parseManifest($0) } ?? []
        cache = (resources.baseURL, parsed)
        return parsed
    }

    public static func searchIndex(resources: Resources) -> [String: String] { buildSearchIndex(entries(resources: resources)) }

    public static func title(_ name: String, resources: Resources) -> String? {
        entries(resources: resources).first { $0.destName == name }?.title
    }

    public static func noteDeleted(_ prefs: Prefs, name: String, resources: Resources) {
        guard entries(resources: resources).contains(where: { $0.destName == name }) else { return }
        var s = prefs.stringSet(prefDeleted, [])
        if s.insert(name).inserted { prefs.set(prefDeleted, s) }
    }

    static func retireLegacy(dir: URL, storedVersion: Int) {
        if storedVersion >= 2 { return }
        for n in retiredV1 { try? FileManager.default.removeItem(at: dir.appendingPathComponent(n)) }
    }

    /// `seedLocked`: copy via a temp file, set the fixed mtimes (so starters sort below the
    /// user's own), never overwrite, record the version only when every copy landed.
    @discardableResult
    public static func seed(resources: Resources, prefs: Prefs, dir: URL) -> Bool {
        let stored = prefs.int(prefVersion, 0)
        if stored >= seedVersion { return true }
        let fm = FileManager.default
        guard let json = resources.text(manifestAsset), let entries = try? parseManifest(json) else { return false }
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        for e in entries { try? fm.removeItem(at: dir.appendingPathComponent(e.destName + tempSuffix)) }
        retireLegacy(dir: dir, storedVersion: stored)
        let existing = Set((try? fm.contentsOfDirectory(atPath: dir.path)) ?? [])
        var allLanded = true
        for c in plan(entries, existing: existing, storedVersion: stored, deleted: prefs.stringSet(prefDeleted, [])) {
            let dst = dir.appendingPathComponent(c.destName)
            let tmp = dir.appendingPathComponent(c.destName + tempSuffix)
            guard let data = resources.data("\(assetDir)/\(c.entry.file)"), !data.isEmpty,
                  (try? data.write(to: tmp)) != nil else { allLanded = false; continue }
            try? fm.setAttributes([.modificationDate: Date(timeIntervalSince1970: Double(c.lastModified) / 1000)], ofItemAtPath: tmp.path)
            if fm.fileExists(atPath: dst.path) { try? fm.removeItem(at: tmp); continue }
            if (try? fm.moveItem(at: tmp, to: dst)) == nil { allLanded = false; try? fm.removeItem(at: tmp) }
        }
        if allLanded { prefs.set(prefVersion, seedVersion) }
        return allLanded
    }
}

/// GIF tab masonry geometry (horizontal scrolling columns). Ports `GifMasonryMath.kt`.
public enum GifMasonryMath {
    public static let cellW: Double = 300
    public static let gap: Double = 16
    public static let padTop: Double = 16
    public static let padRight: Double = 16
    public static let padBottom: Double = 16
    public static let padLeft: Double = 0
    public static let cellHeights: [Double] = [210, 272, 320, 182, 250, 300, 224, 286, 190, 262, 306, 236]

    public struct Cell: Equatable, Sendable {
        public let index: Int, column: Int
        public let x: Double, y: Double, w: Double, h: Double
    }

    public static func height(for i: Int) -> Double { cellHeights[i % cellHeights.count] }

    public static func layout(count: Int, contentHeight: Double) -> [Cell] {
        layout(heights: (0..<max(0, count)).map(height(for:)), contentHeight: contentHeight)
    }

    public static func layout(heights: [Double], contentHeight: Double) -> [Cell] {
        let innerH = max(0, contentHeight - padTop - padBottom)
        var out: [Cell] = []
        var col = 0
        var consumed = 0.0
        for (i, h) in heights.enumerated() {
            if consumed > 0 && consumed + gap + h > innerH { col += 1; consumed = 0 }
            let y = padTop + consumed + (consumed > 0 ? gap : 0)
            let x = padLeft + Double(col) * (cellW + gap)
            out.append(Cell(index: i, column: col, x: x, y: y, w: cellW, h: h))
            consumed = (y - padTop) + h
        }
        return out
    }

    public static func contentWidth(_ cells: [Cell]) -> Double {
        guard let last = cells.map(\.column).max() else { return padLeft + padRight }
        return padLeft + Double(last + 1) * cellW + Double(last) * gap + padRight
    }
}

/// Optional online GIF search with the user's own Tenor key (`RemoteGif.kt`). Off unless
/// `gif_online_enabled` is on AND `tenor_key` is set: no request is ever made otherwise.
///
/// SWITCHED OFF: Google closed the Tenor API to other apps on 30 June 2026, so every request can only fail.
/// `serviceAvailable` keeps it out of Settings, the keyboard and the network until another provider is chosen.
public enum TenorSearch {
    public static let serviceAvailable = false

    public struct Hit: Equatable, Sendable { public let id: String; public let thumbURL: String; public let fullURL: String }

    /// `key`: the user's Tenor key (on iOS it lives in the controller's `SecretStore`, so Kit
    /// passes `SecretStore.get("tenor_key")`); nil falls back to the `tenor_key` pref.
    public static func enabled(_ prefs: Prefs, key: String? = nil, serviceAvailable: Bool = TenorSearch.serviceAvailable) -> Bool {
        serviceAvailable && prefs.bool("gif_online_enabled", false) && !(key ?? prefs.string("tenor_key", "")).trimmingCharacters(in: .whitespaces).isEmpty
    }

    public static func searchURL(query: String, key: String) -> URL? {
        var c = URLComponents(string: "https://tenor.googleapis.com/v2/search")
        c?.queryItems = [
            URLQueryItem(name: "q", value: query), URLQueryItem(name: "key", value: key),
            URLQueryItem(name: "client_key", value: "clackpad"), URLQueryItem(name: "media_filter", value: "gif,tinygif"),
            URLQueryItem(name: "limit", value: "30"),
        ]
        return c?.url
    }

    public static func parse(_ data: Data) -> [Hit] {
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let results = o["results"] as? [Any] else { return [] }
        return results.enumerated().compactMap { i, r in
            guard let r = r as? [String: Any], let f = r["media_formats"] as? [String: Any] else { return nil }
            let tiny = (f["tinygif"] as? [String: Any])?["url"] as? String
            let full = (f["gif"] as? [String: Any])?["url"] as? String
            guard let t = tiny, !t.isEmpty, let u = full, !u.isEmpty else { return nil }
            return Hit(id: r["id"] as? String ?? String(i), thumbURL: t, fullURL: u)
        }
    }

    /// Completion on an arbitrary queue; an off feature or blank query yields `[]` with no request.
    public static func search(_ query: String, prefs: Prefs, key: String? = nil, session: URLSession = .shared,
                              completion: @escaping (Result<[Hit], Error>) -> Void) {
        let key = (key ?? prefs.string("tenor_key", "")).trimmingCharacters(in: .whitespaces)
        guard enabled(prefs, key: key), !query.trimmingCharacters(in: .whitespaces).isEmpty,
              let url = searchURL(query: query, key: key) else { completion(.success([])); return }
        var req = URLRequest(url: url, timeoutInterval: 15)
        req.httpMethod = "GET"
        session.dataTask(with: req) { data, resp, err in
            if let err { completion(.failure(err)); return }
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            guard (200..<300).contains(code), let data else {
                completion(.failure(NSError(domain: "Tenor", code: code, userInfo: [NSLocalizedDescriptionKey: "HTTP \(code)"]))); return
            }
            completion(.success(parse(data)))
        }.resume()
    }

    public static func fetch(_ urlString: String, session: URLSession = .shared, completion: @escaping (Result<Data, Error>) -> Void) {
        guard let url = URL(string: urlString) else { completion(.failure(NSError(domain: "Tenor", code: -1))); return }
        session.dataTask(with: URLRequest(url: url, timeoutInterval: 20)) { data, resp, err in
            if let err { completion(.failure(err)); return }
            let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
            guard (200..<300).contains(code), let data else {
                completion(.failure(NSError(domain: "Tenor", code: code, userInfo: [NSLocalizedDescriptionKey: "HTTP \(code)"]))); return
            }
            completion(.success(data))
        }.resume()
    }
}
