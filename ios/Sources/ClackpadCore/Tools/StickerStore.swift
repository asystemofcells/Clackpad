import Foundation

/// The user's stickers: images in `AppGroup.directory(.stickers)` (png/webp/jpg/jpeg), newest
/// first, plus seeded bundled packs and favourites. Ports HorizKeebService.kt `doStickerList`,
/// `ToolsTabStickers.kt` (StickerFavorites, StickerKeywords) and `DefaultStickers.kt`.
///
/// iOS: inserting = copying the PNG to the pasteboard (Full Access) and asking the user to paste.
public final class StickerStore {
    nonisolated(unsafe) public static var shared = StickerStore(directory: AppGroup.directory(.stickers))

    public static let exts: Set<String> = ["png", "webp", "jpg", "jpeg"]
    public static let favKey = "clackpad_favs_sticker"

    public let directory: URL
    private let prefs: () -> Prefs
    private let lock = NSLock()

    public init(directory: URL, prefs: @escaping () -> Prefs = { Prefs.shared }) {
        self.directory = directory
        self.prefs = prefs
    }

    public func list() -> [String] {
        let fm = FileManager.default
        guard let names = try? fm.contentsOfDirectory(atPath: directory.path) else { return [] }
        return names.filter { StickerStore.exts.contains(($0 as NSString).pathExtension.lowercased()) }
            .map { n -> (String, Date) in
                let d = (try? fm.attributesOfItem(atPath: directory.appendingPathComponent(n).path)[.modificationDate] as? Date) ?? nil
                return (n, d ?? .distantPast)
            }
            .sorted { $0.1 != $1.1 ? $0.1 > $1.1 : $0.0 < $1.0 }.map { $0.0 }
    }

    public func url(_ name: String) -> URL { directory.appendingPathComponent(name) }
    public func data(_ name: String) -> Data? { try? Data(contentsOf: url(name), options: .mappedIfSafe) }

    /// Saves a new sticker (the editor's PNG, or a container-app import). Returns its file name.
    @discardableResult
    public func add(pngData: Data, suggestedName: String = "sticker") throws -> String {
        lock.lock(); defer { lock.unlock() }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var base = String(suggestedName.lowercased().map { $0.isLetter || $0.isNumber ? $0 : "_" })
        if base.isEmpty || base.hasPrefix("default_") { base = "sticker" }
        var name = "\(base)_\(Int64(Date().timeIntervalSince1970 * 1000)).png", n = 2
        while FileManager.default.fileExists(atPath: url(name).path) { name = "\(base)_\(n).png"; n += 1 }
        try pngData.write(to: url(name), options: [.atomic])
        return name
    }

    public func delete(_ name: String) {
        try? FileManager.default.removeItem(at: url(name))
        if isFavourite(name) { _ = toggleFavourite(name) }
    }

    // MARK: favourites (JSON array pref, Android key `clackpad_favs_sticker`)

    public func favourites() -> [String] {
        guard let raw = prefs().optionalString(StickerStore.favKey),
              let a = (try? JSONSerialization.jsonObject(with: Data(raw.utf8))) as? [Any] else { return [] }
        return a.compactMap { $0 as? String }
    }
    public func isFavourite(_ name: String) -> Bool { favourites().contains(name) }

    /// Returns true when it became a favourite.
    @discardableResult
    public func toggleFavourite(_ name: String) -> Bool {
        var f = favourites()
        let became: Bool
        if let i = f.firstIndex(of: name) { f.remove(at: i); became = false } else { f.append(name); became = true }
        if let d = try? JSONSerialization.data(withJSONObject: f) { prefs().set(StickerStore.favKey, String(decoding: d, as: UTF8.self)) }
        return became
    }

    // MARK: keywords from `default_stickers/manifest.json` (packs > categories > stickers)

    nonisolated(unsafe) private static var keywordCache: (URL, [String: [String]])?

    public static func parseKeywords(_ json: String) -> [String: [String]] {
        guard let root = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [String: Any],
              let packs = root["packs"] as? [[String: Any]] else { return [:] }
        var out: [String: [String]] = [:]
        for p in packs {
            for c in p["categories"] as? [[String: Any]] ?? [] {
                for s in c["stickers"] as? [[String: Any]] ?? [] {
                    guard let file = s["file"] as? String else { continue }
                    var words: [String] = []
                    if let n = s["name"] as? String, !n.isEmpty { words.append(n) }
                    words += (s["keywords"] as? [Any])?.compactMap { $0 as? String } ?? []
                    out[DefaultStickers.destName(file)] = words
                }
            }
        }
        return out
    }

    public static func keywords(_ name: String, resources: Resources = .shared) -> [String] {
        if let c = keywordCache, c.0 == resources.baseURL { return c.1[name] ?? [] }
        let m = resources.text("default_stickers/manifest.json").map(parseKeywords) ?? [:]
        keywordCache = (resources.baseURL, m)
        return m[name] ?? []
    }

    public func seedDefaultsIfNeeded(resources: Resources = .shared) {
        lock.lock(); defer { lock.unlock() }
        DefaultStickers.seed(resources: resources, prefs: prefs(), dir: directory)
    }
}

/// Sticker categories (the chip row). Ports `StickerCatalog.kt`.
public enum StickerCatalog {
    public struct Chip: Equatable, Sendable { public let id: String; public let label: String; public let prefix: String? }

    public static let cats: [Chip] = [
        Chip(id: "all", label: "All", prefix: nil),
        Chip(id: "originals", label: "Originals", prefix: "default_bao_00-originals_"),
        Chip(id: "emotions", label: "Emotions", prefix: "default_bao_01-core-emotions_"),
        Chip(id: "chat", label: "Chat", prefix: "default_bao_02-conversation_"),
        Chip(id: "love", label: "Love", prefix: "default_bao_03-affection-support_"),
        Chip(id: "life", label: "Life", prefix: "default_bao_04-everyday-life_"),
        Chip(id: "fauna", label: "Fauna", prefix: "default_fauna_"),
        Chip(id: "flora", label: "Flora", prefix: "default_flora_"),
        Chip(id: "mine", label: "Mine", prefix: nil),
    ]
    public static let mineId = "mine"
    public static let allId = "all"

    public static func category(of name: String) -> String {
        let n = name.lowercased()
        for c in cats { if let p = c.prefix, n.hasPrefix(p) { return c.id } }
        return mineId
    }

    public static func visibleChips(_ names: [String]) -> [Chip] {
        var counts: [String: Int] = [:]
        for n in names { counts[category(of: n), default: 0] += 1 }
        return cats.filter { $0.id == allId || (counts[$0.id] ?? 0) > 0 }
    }

    public static func resolveChip(_ names: [String], requested: String) -> String {
        visibleChips(names).contains { $0.id == requested } ? requested : allId
    }

    public static func showCreateTile(chip: String, query: String, favOnly: Bool) -> Bool {
        query.isEmpty && !favOnly && (chip == allId || chip == mineId)
    }

    public static func filter(_ names: [String], chip: String, query: String, favOnly: Bool,
                              isFav: (String) -> Bool, keywords: (String) -> [String] = { _ in [] }) -> [String] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        return names.filter { n in
            (q.isEmpty || n.lowercased().contains(q) || keywords(n).contains { $0.lowercased().contains(q) })
                && (!favOnly || isFav(n)) && (chip == allId || category(of: n) == chip)
        }
    }

    /// With no stickers at all, the tab falls back to big emoji (All chip, no query only).
    public static func filterFallbackEmoji(_ emoji: [String], chip: String, query: String, favOnly: Bool, isFav: (String) -> Bool) -> [String] {
        if !query.isEmpty || chip != allId { return [] }
        return emoji.filter { !favOnly || isFav($0) }
    }
}

/// Seeding of bundled sticker packs (`assets/default_stickers/<pack>/...png`). Ports `DefaultStickers.kt`.
public enum DefaultStickers {
    public static let seedVersion = 5
    public static let removedPacks: Set<String> = ["toolz"]
    static let removedIn = 5
    public static let prefVersion = "default_stickers_seed_version"
    public static let legacyPref = "default_stickers_seeded"
    public static let legacyNames: Set<String> = Set([
        "annoyed_crossed", "bird_friend", "celebrate_cheer", "content_blush", "crying",
        "daydream", "excited_fistpump", "giggle_shy", "grateful_heart", "greeting_garland",
        "happy_determined", "headache", "hug_self", "loving_heart", "pondering", "reading",
        "sad", "shrug_question", "shy_blush", "sleepy", "spa_mask", "surprised",
        "thinking_hmm", "thumbsup", "wave_hello",
    ].map { "default_\($0).png" })

    public static func destName(_ rel: String) -> String { "default_" + rel.replacingOccurrences(of: "/", with: "_") }

    public struct Copy: Equatable, Sendable { public let assetRelPath: String; public let destName: String; public let index: Int }
    public struct SeedPlan: Equatable, Sendable { public let deletes: [String]; public let copies: [Copy] }

    public static func plan(assetPaths: [String], existing: Set<String>, storedVersion: Int) -> SeedPlan {
        if storedVersion >= seedVersion { return SeedPlan(deletes: [], copies: []) }
        let legacy = legacyNames.filter { existing.contains($0) }.sorted()
        let refresh = (1...2).contains(storedVersion)
            ? existing.filter { $0.hasPrefix("default_bao_") || $0.hasPrefix("default_fauna_") }.sorted() : []
        let removed = storedVersion < removedIn
            ? existing.filter { n in removedPacks.contains { n.hasPrefix("default_\($0)_") } }.sorted() : []
        var seen = Set<String>()
        let deletes = (legacy + refresh + removed).filter { seen.insert($0).inserted }
        let after = existing.subtracting(deletes)
        var copies: [Copy] = []
        for (i, p) in assetPaths.enumerated() {
            if !p.hasSuffix(".png") { continue }
            if removedPacks.contains(where: { p.hasPrefix("\($0)/") }) { continue }
            let d = destName(p)
            if after.contains(d) { continue }
            copies.append(Copy(assetRelPath: p, destName: d, index: i))
        }
        return SeedPlan(deletes: deletes, copies: copies)
    }

    /// Every file under `default_stickers/`, relative, sorted per directory (Android `listAssetsRecursively`).
    public static func assetPaths(resources: Resources) -> [String] {
        let root = resources.url("default_stickers")
        var out: [String] = []
        func walk(_ dir: URL, _ rel: String) {
            let names = ((try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []).sorted()
            for n in names {
                let u = dir.appendingPathComponent(n)
                var isDir: ObjCBool = false
                FileManager.default.fileExists(atPath: u.path, isDirectory: &isDir)
                let r = rel.isEmpty ? n : "\(rel)/\(n)"
                if isDir.boolValue { walk(u, r) } else { out.append(r) }
            }
        }
        walk(root, "")
        return out
    }

    public static func seed(resources: Resources, prefs: Prefs, dir: URL) {
        let stored = prefs.contains(prefVersion) ? prefs.int(prefVersion, 0) : (prefs.bool(legacyPref, false) ? 1 : 0)
        if stored >= seedVersion { return }
        // A bundle without the packs has nothing to seed: leave the version alone, so a build that has them still does.
        let assets = assetPaths(resources: resources)
        if !assets.contains(where: { $0.hasSuffix(".png") }) { return }
        let fm = FileManager.default
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        let existing = Set((try? fm.contentsOfDirectory(atPath: dir.path)) ?? [])
        let p = plan(assetPaths: assets, existing: existing, storedVersion: stored)
        for d in p.deletes { try? fm.removeItem(at: dir.appendingPathComponent(d)) }
        let seedTime = Date()
        var all = true
        for c in p.copies {
            let dst = dir.appendingPathComponent(c.destName), tmp = dir.appendingPathComponent(c.destName + ".seeding.tmp")
            guard let data = resources.data("default_stickers/\(c.assetRelPath)"), (try? data.write(to: tmp)) != nil else { all = false; continue }
            try? fm.removeItem(at: dst)
            if (try? fm.moveItem(at: tmp, to: dst)) == nil { all = false; try? fm.removeItem(at: tmp); continue }
            try? fm.setAttributes([.modificationDate: seedTime.addingTimeInterval(-Double(c.index))], ofItemAtPath: dst.path)
        }
        if all { prefs.set(prefVersion, seedVersion) }
    }
}

/// Sticker editor geometry (text / emoji layers with move, pinch-scale and rotate).
/// Ports `StickerEditorMath.kt`.
public enum StickerEditorMath {
    public struct Point: Equatable, Sendable { public var x: Double; public var y: Double; public init(_ x: Double, _ y: Double) { self.x = x; self.y = y } }

    public struct Layer: Equatable, Sendable {
        public var id: String
        public var type: String   // "text" | "emoji"
        public var content: String
        public var x: Double, y: Double
        public var s: Double = 1
        public var r: Double = 0
        public init(id: String, type: String, content: String, x: Double, y: Double, s: Double = 1, r: Double = 0) {
            self.id = id; self.type = type; self.content = content; self.x = x; self.y = y; self.s = s; self.r = r
        }
    }

    public static let typeText = "text"
    public static let typeEmoji = "emoji"
    public static let minScale = 0.4
    public static let maxScale = 4.0
    public static let layerPad = 8.0

    public static func boxSize(_ w: Double, _ h: Double) -> Point { Point(w + layerPad * 2, h + layerPad * 2) }

    public static func rotateDeg(_ x: Double, _ y: Double, _ deg: Double) -> Point {
        let rad = deg * .pi / 180, c = cos(rad), s = sin(rad)
        return Point(x * c - y * s, x * s + y * c)
    }

    public static func cornerWorld(_ l: Layer, _ lx: Double, _ ly: Double) -> Point {
        let r = rotateDeg(lx * l.s, ly * l.s, l.r)
        return Point(l.x + r.x, l.y + r.y)
    }

    public static func worldToLocal(_ l: Layer, _ wx: Double, _ wy: Double) -> Point {
        let u = rotateDeg(wx - l.x, wy - l.y, -l.r)
        let s = l.s == 0 ? 1 : l.s
        return Point(u.x / s, u.y / s)
    }

    public static func hitTest(_ l: Layer, boxW: Double, boxH: Double, _ wx: Double, _ wy: Double) -> Bool {
        let p = worldToLocal(l, wx, wy)
        return abs(p.x) <= boxW / 2 && abs(p.y) <= boxH / 2
    }

    public static func distance(_ cx: Double, _ cy: Double, _ px: Double, _ py: Double) -> Double { hypot(px - cx, py - cy) }
    public static func angleRad(_ cx: Double, _ cy: Double, _ px: Double, _ py: Double) -> Double { atan2(py - cy, px - cx) }

    /// Two-finger gesture -> (scale clamped to 0.4...4, rotation in whole degrees).
    public static func gestureTransform(baseS: Double, baseRDeg: Double, baseDist: Double, baseAngRad: Double,
                                        curDist: Double, curAngRad: Double) -> Point {
        let safe = baseDist == 0 ? 1 : baseDist
        let s = min(maxScale, max(minScale, baseS * (curDist / safe)))
        let r = baseRDeg + (curAngRad - baseAngRad) * 180 / .pi
        return Point(s, r.rounded(.toNearestOrAwayFromZero))
    }

    public struct CompositeScale: Equatable, Sendable { public let sx: Double, sy: Double, sMin: Double }

    public static func compositeScale(stageW: Double, stageH: Double, out: Double) -> CompositeScale {
        let sx = stageW <= 0 ? 1 : out / stageW, sy = stageH <= 0 ? 1 : out / stageH
        return CompositeScale(sx: sx, sy: sy, sMin: min(sx, sy))
    }

    public static func compositePosition(_ l: Layer, _ s: CompositeScale) -> Point { Point(l.x * s.sx, l.y * s.sy) }

    public struct ContainRect: Equatable, Sendable { public let x, y, w, h: Double }

    public static func objectFitContain(boxW: Double, boxH: Double, contentW: Double, contentH: Double) -> ContainRect {
        if contentW <= 0 || contentH <= 0 || boxW <= 0 || boxH <= 0 { return ContainRect(x: 0, y: 0, w: boxW, h: boxH) }
        let k = min(boxW / contentW, boxH / contentH)
        let w = contentW * k, h = contentH * k
        return ContainRect(x: (boxW - w) / 2, y: (boxH - h) / 2, w: w, h: h)
    }

    /// Sticker export size in pixels (Android exports 512 x 512).
    public static let exportSize = 512.0
}
