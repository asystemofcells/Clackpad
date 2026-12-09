import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Kotlin source: ExtensionHttp.kt (`TransportResult`).
public enum TransportResult {
    public enum Kind: String { case BAD_URL, NO_NETWORK, TIMEOUT, TLS, HTTP, TOO_LARGE, IO }
    case ok([UInt8])
    case failure(Kind, httpCode: Int)
}

/// The seam the catalog and install-from-link fetch through; tests substitute a fake. Kotlin source: ExtensionHttp.kt.
public protocol ExtTransport: AnyObject {
    func get(_ url: String, maxBytes: Int, onProgress: @escaping (Int64) -> Void) -> TransportResult
    /// Like `get`, but every hop must stay on `hosts`.
    func getFromHosts(_ url: String, maxBytes: Int, hosts: Set<String>) -> TransportResult
}
public extension ExtTransport {
    func getFromHosts(_ url: String, maxBytes: Int, hosts: Set<String>) -> TransportResult { get(url, maxBytes: maxBytes, onProgress: { _ in }) }
}

/// The ONE HTTP client for extensions: https only (redirects too, at most 3), a hard byte cap while reading, no
/// cookies/credentials/cache, identity encoding, neutral User-Agent. Runs only on an explicit user action (Browse,
/// Check for updates, Fetch from link). Synchronous: call it off the main thread. Kotlin source: ExtensionHttp.kt.
public final class ExtensionHttp: ExtTransport {
    public static let MAX_REDIRECTS = 3
    private let audit: (String) -> Void
    public init(audit: @escaping (String) -> Void = { _ in }) { self.audit = audit }

    /// A URL this client will fetch: https, with a host, no credentials, no whitespace/controls, at most 2000 chars.
    public static func parseHttps(_ s: String) -> URL? {
        if DataText.len(s) > 2000 || s.utf16.contains(where: { $0 <= 0x20 }) { return nil }
        guard let u = URL(string: s), u.scheme?.lowercased() == "https", let h = u.host, !h.isEmpty, u.user == nil, u.password == nil else { return nil }
        return u
    }

    public func get(_ url: String, maxBytes: Int, onProgress: @escaping (Int64) -> Void) -> TransportResult {
        fetch(url, maxBytes, onProgress) { _ in true }
    }
    public func getFromHosts(_ url: String, maxBytes: Int, hosts: Set<String>) -> TransportResult {
        fetch(url, maxBytes, { _ in }) { hosts.contains($0) }
    }

    private func fetch(_ url: String, _ maxBytes: Int, _ onProgress: @escaping (Int64) -> Void, _ hostOk: (String) -> Bool) -> TransportResult {
        var current = url
        for _ in 0...ExtensionHttp.MAX_REDIRECTS {
            guard let u = ExtensionHttp.parseHttps(current), let host = u.host?.lowercased(), hostOk(host) else { return .failure(.BAD_URL, httpCode: 0) }
            audit(host)
            let hop = Hop(maxBytes: maxBytes, onProgress: onProgress)
            let r = hop.run(u)
            switch r {
            case .redirect(let code, let loc):
                guard let loc else { return .failure(.HTTP, httpCode: code) }
                guard let next = URL(string: loc, relativeTo: u)?.absoluteURL.absoluteString else { return .failure(.BAD_URL, httpCode: 0) }
                current = next
            case .done(let t): return t
            }
        }
        return .failure(.HTTP, httpCode: 310)
    }

    private enum HopResult { case redirect(Int, String?), done(TransportResult) }

    private final class Hop: NSObject, URLSessionDataDelegate, @unchecked Sendable {
        let maxBytes: Int, onProgress: (Int64) -> Void
        var data = Data(), code = 0, location: String?, tooLarge = false, error: Error?
        let done = DispatchSemaphore(value: 0)
        init(maxBytes: Int, onProgress: @escaping (Int64) -> Void) { self.maxBytes = maxBytes; self.onProgress = onProgress }

        func run(_ u: URL) -> HopResult {
            let cfg = URLSessionConfiguration.ephemeral
            cfg.httpCookieStorage = nil; cfg.urlCache = nil; cfg.httpShouldSetCookies = false
            cfg.timeoutIntervalForRequest = 20
            cfg.requestCachePolicy = .reloadIgnoringLocalCacheData
            let session = URLSession(configuration: cfg, delegate: self, delegateQueue: nil)
            var req = URLRequest(url: u, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 20)
            req.httpMethod = "GET"
            req.setValue("Clackpad-Extensions/1", forHTTPHeaderField: "User-Agent")
            req.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
            session.dataTask(with: req).resume()
            done.wait()
            session.finishTasksAndInvalidate()
            if tooLarge { return .done(.failure(.TOO_LARGE, httpCode: 0)) }
            if (300...399).contains(code) { return .redirect(code, location) }
            if let e = error as? URLError {
                switch e.code {
                case .notConnectedToInternet, .cannotFindHost, .dnsLookupFailed, .dataNotAllowed, .internationalRoamingOff: return .done(.failure(.NO_NETWORK, httpCode: 0))
                case .timedOut: return .done(.failure(.TIMEOUT, httpCode: 0))
                case .secureConnectionFailed, .serverCertificateUntrusted, .serverCertificateHasBadDate, .serverCertificateNotYetValid,
                     .serverCertificateHasUnknownRoot, .clientCertificateRejected, .clientCertificateRequired:
                    return .done(.failure(.TLS, httpCode: 0))
                default: return .done(.failure(.IO, httpCode: 0))
                }
            }
            if error != nil { return .done(.failure(.IO, httpCode: 0)) }
            if !(200...299).contains(code) { return .done(.failure(.HTTP, httpCode: code)) }
            return .done(.ok([UInt8](data)))
        }

        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            code = response.statusCode
            location = response.allHeaderFields.first { ($0.key as? String)?.lowercased() == "location" }?.value as? String
            completionHandler(nil)
        }
        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
            let h = response as? HTTPURLResponse
            code = h?.statusCode ?? 0
            if (300...399).contains(code) {
                location = h?.allHeaderFields.first { ($0.key as? String)?.lowercased() == "location" }?.value as? String
                completionHandler(.cancel); return
            }
            if (200...299).contains(code) && response.expectedContentLength > Int64(maxBytes) { tooLarge = true; completionHandler(.cancel); return }
            completionHandler(.allow)
        }
        func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive d: Data) {
            if tooLarge { return }
            if data.count + d.count > maxBytes { tooLarge = true; dataTask.cancel(); return }
            data.append(d)
            onProgress(Int64(data.count))
        }
        func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
            if let e = error as? URLError, e.code == .cancelled { self.error = nil } else { self.error = error }
            done.signal()
        }
    }
}

/// One `clackpad-catalog/1` entry. Kotlin source: CatalogClient.kt (`CatalogEntry`).
public struct CatalogEntry: Equatable {
    public let id: String, name: String, version: String, author: String, description: String
    public let permissions: [String]
    public let packageUrl: String, sha256: String
    public let homepage: String?, iconUrl: String?
    public let status: String
    public let noncommercial: Bool
    public let minClackpad: Int
    public let category: String?
    public let tags: [String]
    public let sizeBytes: Int?
    public init(id: String, name: String, version: String, author: String, description: String, permissions: [String], packageUrl: String,
                sha256: String, homepage: String? = nil, iconUrl: String? = nil, status: String, noncommercial: Bool = false, minClackpad: Int = 1,
                category: String? = nil, tags: [String] = [], sizeBytes: Int? = nil) {
        self.id = id; self.name = name; self.version = version; self.author = author; self.description = description
        self.permissions = permissions; self.packageUrl = packageUrl; self.sha256 = sha256; self.homepage = homepage; self.iconUrl = iconUrl
        self.status = status; self.noncommercial = noncommercial; self.minClackpad = minClackpad; self.category = category
        self.tags = tags; self.sizeBytes = sizeBytes
    }
}

/// Kotlin source: CatalogClient.kt (`CatalogResult`).
public enum CatalogResult {
    case ok([CatalogEntry], skipped: Int)
    case offline
    case unavailable
}

/// Kotlin source: CatalogClient.kt (`DownloadResult`).
public enum DownloadResult {
    case ok(ExtensionPackage)
    case hashMismatch
    case entryMismatch
    case failed(TransportResult.Kind)
    case rejected([ExtIssue])
}

/// The public extension catalog (a static `index.json`): parser, size caps, sha256 check before unpacking, entry vs
/// package cross-check. Nothing here runs unless the user opened Browse, tapped Check for updates or Fetch.
/// Kotlin source: CatalogClient.kt.
public final class CatalogClient {
    public static let SCHEMA = "clackpad-catalog/1"
    public static let INDEX_MAX_BYTES = 1024 * 1024
    public static let MAX_ENTRIES = 500
    public static let STATUSES: Set<String> = ["official", "community", "fan-made"]
    public static let MAX_TAGS = 5
    public static let MAX_TAG_LEN = 24
    static let idRe = DataText.regex("[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)+")
    static let semverRe = DataText.regex("(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(-[0-9A-Za-z]+(\\.[0-9A-Za-z]+)*)?")
    static let shaRe = DataText.regex("[0-9a-f]{64}")

    private let transport: ExtTransport
    private let isOnline: (() -> Bool)?
    private let hostVersion: Int

    /// `isOnline` nil (iOS default): a "no network" transport failure itself means Offline (adapted: iOS has no
    /// synchronous connectivity query without the Network framework; URLSession reports notConnectedToInternet).
    public init(transport: ExtTransport, isOnline: (() -> Bool)? = nil, hostVersion: Int = Int.max) {
        self.transport = transport; self.isOnline = isOnline; self.hostVersion = hostVersion
    }
    nonisolated(unsafe) public static var shared = CatalogClient(transport: ExtensionHttp())

    public static func effectiveStatus(_ catalogUrl: String, _ status: String) -> String {
        status == "official" && catalogUrl != ExtensionStore.DEFAULT_CATALOG_URL ? "community" : status
    }

    public static func isNewer(_ candidate: String, _ installed: String) -> Bool {
        func core(_ v: String) -> [Int] {
            let c = v.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? v
            return c.split(separator: ".", omittingEmptySubsequences: false).map { Int(String($0)).flatMap { Int32(exactly: $0) }.map(Int.init) ?? 0 }
        }
        let a = core(candidate), b = core(installed)
        for i in 0..<3 {
            let x = i < a.count ? a[i] : 0, y = i < b.count ? b[i] : 0
            if x != y { return x > y }
        }
        func pre(_ v: String) -> String { v.firstIndex(of: "-").map { String(v[v.index(after: $0)...]) } ?? "" }
        return !pre(installed).isEmpty && pre(candidate).isEmpty
    }

    public static func parse(_ text: String, hostVersion: Int = Int.max) -> CatalogResult {
        guard let root = try? DJParser.object(text) else { return .unavailable }
        if root.optString("schema") != SCHEMA { return .unavailable }
        guard let arr = root.optArray("extensions") else { return .unavailable }
        var out: [CatalogEntry] = []
        var skipped = 0
        var seen = Set<String>()
        for v in arr.prefix(MAX_ENTRIES) {
            guard let e = v.objectValue, let en = entry(e), en.minClackpad <= hostVersion, seen.insert(en.id).inserted else { skipped += 1; continue }
            out.append(en)
        }
        if arr.count > MAX_ENTRIES { skipped += arr.count - MAX_ENTRIES }
        return .ok(out, skipped: skipped)
    }

    private static func javaInt(_ v: DJValue?) -> Int? {
        if case .int(let i)? = v, let x = Int32(exactly: i) { return Int(x) }
        return nil
    }

    private static func entry(_ e: DJObject) -> CatalogEntry? {
        func s(_ k: String, _ max: Int) -> String? {
            guard let v = e[k]?.stringValue, !DataChars.trim(v).isEmpty, DataText.len(v) <= max, !v.utf16.contains(where: { $0 < 0x20 }) else { return nil }
            return v
        }
        guard let id = s("id", 64), DataText.matches(idRe, id),
              let version = s("version", 32), DataText.matches(semverRe, version),
              let name = s("name", 40), let author = s("author", 60), let desc = s("description", 140),
              let url = s("package", 500), ExtensionHttp.parseHttps(url) != nil,
              let sha = s("sha256", 64)?.lowercased(), DataText.matches(shaRe, sha),
              let status = s("status", 12), STATUSES.contains(status) else { return nil }
        var perms: [String] = []
        for p in e.optArray("permissions") ?? [] { guard let ps = p.stringValue else { return nil }; perms.append(ps) }
        if perms.contains(where: { !ExtPerm.isKnown($0) }) { return nil }
        let home = s("homepage", 200).flatMap { $0.hasPrefix("https://") ? $0 : nil }
        let icon = s("icon", 500).flatMap { ExtensionHttp.parseHttps($0) != nil ? $0 : nil }
        let min = javaInt(e["minClackpad"]) ?? 1
        let category = e["category"]?.stringValue.flatMap { CatalogBrowse.CATEGORIES.contains($0) ? $0 : nil }
        var tags: [String] = []
        var seenTags = Set<String>()
        for t in e.optArray("tags") ?? [] {
            guard let ts = t.stringValue, !DataChars.trim(ts).isEmpty, DataText.len(ts) <= MAX_TAG_LEN,
                  !ts.utf16.contains(where: { $0 < 0x20 || $0 == 0x7F }) else { continue }
            if seenTags.insert(ts.lowercased()).inserted { tags.append(ts) }
        }
        tags = Array(tags.prefix(MAX_TAGS))
        var size: Int? = nil
        if case .int(let i)? = e["size"], i <= Int64(Int32.max), i >= 0 { size = Int(i) }
        return CatalogEntry(id: id, name: name, version: version, author: author, description: desc, permissions: perms, packageUrl: url,
                            sha256: sha, homepage: home, iconUrl: icon, status: status, noncommercial: e.optBoolean("noncommercial", false),
                            minClackpad: min, category: category, tags: tags, sizeBytes: size)
    }

    private var online: Bool { isOnline?() ?? true }

    /// Fetches and parses an index. Synchronous (blocks on the network): call off the main thread, or use the async overload.
    public func fetch(_ url: String) -> CatalogResult {
        if ExtensionHttp.parseHttps(url) == nil { return .unavailable }
        if !online { return .offline }
        switch transport.get(url, maxBytes: CatalogClient.INDEX_MAX_BYTES, onProgress: { _ in }) {
        case .ok(let b): return CatalogClient.parse(String(decoding: b, as: UTF8.self), hostVersion: hostVersion)
        case .failure(let kind, _): return kind == .NO_NETWORK && (isOnline == nil || !online) ? .offline : .unavailable
        }
    }
    public func fetch(_ url: String) async -> CatalogResult { await Self.background { self.fetch(url) } }

    /// Downloads an entry's package; checks the sha256 BEFORE unpacking, then that it matches the entry.
    public func download(_ entry: CatalogEntry, onProgress: @escaping (Int64) -> Void = { _ in }) -> DownloadResult {
        let bytes: [UInt8]
        switch transport.get(entry.packageUrl, maxBytes: ExtensionLimits.PACKAGE_MAX_BYTES, onProgress: onProgress) {
        case .failure(let k, _): return .failed(k)
        case .ok(let b): bytes = b
        }
        if DataSHA256.hex(bytes) != entry.sha256 { return .hashMismatch }
        switch ExtensionPackageReader.read(bytes, hostVersion: hostVersion) {
        case .rejected(let issues): return .rejected(issues)
        case .ok(let pkg):
            let m = pkg.manifest
            if m.id != entry.id || m.version != entry.version || !Set(m.permissions).isSubset(of: Set(entry.permissions)) { return .entryMismatch }
            return .ok(pkg)
        }
    }
    public func download(_ entry: CatalogEntry) async -> DownloadResult { await Self.background { self.download(entry) } }

    /// Install-from-link: no catalog, no expected hash (the UI shows size + sha256 and a stronger warning).
    public func downloadLink(_ url: String, onProgress: @escaping (Int64) -> Void = { _ in }) -> DownloadResult {
        if ExtensionHttp.parseHttps(url) == nil { return .failed(.BAD_URL) }
        if !online { return .failed(.NO_NETWORK) }
        switch transport.get(url, maxBytes: ExtensionLimits.PACKAGE_MAX_BYTES, onProgress: onProgress) {
        case .failure(let k, _): return .failed(k)
        case .ok(let b):
            switch ExtensionPackageReader.read(b, hostVersion: hostVersion) {
            case .rejected(let issues): return .rejected(issues)
            case .ok(let pkg): return .ok(pkg)
            }
        }
    }
    public func downloadLink(_ url: String) async -> DownloadResult { await Self.background { self.downloadLink(url) } }

    private static func background<T>(_ f: @escaping () -> T) async -> T {
        await withCheckedContinuation { (c: CheckedContinuation<T, Never>) in
            DispatchQueue.global(qos: .userInitiated).async { c.resume(returning: f()) }
        }
    }
}

/// The pure logic behind Browse: search, category chips, ordering, readable sizes. Kotlin source: CatalogBrowse.kt.
public enum CatalogBrowse {
    public static let CATEGORIES = ["typing", "writing", "productivity", "appearance", "accessibility", "developer"]

    public static func categoriesPresent(_ entries: [CatalogEntry]) -> [String] {
        let used = Set(entries.compactMap(\.category))
        return CATEGORIES.filter { used.contains($0) }
    }

    private static let ws = DataText.regex("[ \\t\\n\\u000B\\f\\r]+")
    public static func matches(_ e: CatalogEntry, _ query: String) -> Bool {
        let words = DataText.split(ws, DataChars.trim(query).lowercased()).filter { !$0.isEmpty }
        if words.isEmpty { return true }
        let hay = ([e.name, e.description] + e.tags).joined(separator: "\n").lowercased()
        return words.allSatisfy { hay.contains($0) }
    }

    /// Matching entries (category nil = All), updates first, otherwise the catalog's order (stable).
    public static func visible(_ entries: [CatalogEntry], query: String, category: String?, hasUpdate: (CatalogEntry) -> Bool) -> [CatalogEntry] {
        let f = entries.filter { (category == nil || $0.category == category) && matches($0, query) }
        return f.filter(hasUpdate) + f.filter { !hasUpdate($0) }
    }

    /// "812 B", "6.7 KB", "1.2 MB".
    public static func humanSize(_ bytes: Int64) -> String {
        if bytes < 1024 { return "\(bytes) B" }
        if bytes < 1024 * 1024 { return String(format: "%.1f KB", Double(bytes) / 1024.0) }
        return String(format: "%.1f MB", Double(bytes) / 1048576.0)
    }
}
