import Foundation

/// Where an enabled extension's themes go. Kotlin source: ExtensionStore.kt (`ThemeSink`) + ExtensionThemes.kt (`RegistryThemeSink`).
public protocol ThemeSink: AnyObject {
    func register(extId: String, packJson: String)
    func unregister(extId: String)
}
public final class RegistryThemeSink: ThemeSink {
    public init() {}
    public func register(extId: String, packJson: String) {
        guard let pack = ThemeParser.parseJson(packJson).pack else { return }
        ThemeRegistry.register(pack, source: .extension, owner: extId)
    }
    public func unregister(extId: String) { ThemeRegistry.unregisterOwner(extId) }
}
public final class NoOpThemeSink: ThemeSink {
    public init() {}
    public func register(extId: String, packJson: String) {}
    public func unregister(extId: String) {}
}
public enum ThemeSinks {
    nonisolated(unsafe) public static var current: ThemeSink = RegistryThemeSink()
}

/// String prefs the store keeps per extension (`ext.<id>.<key>`, `ext_catalog_url`, `theme_active`).
/// Kotlin source: ExtensionStore.kt (`ExtPrefs`, `SharedExtPrefs`, `MemoryExtPrefs`).
public protocol ExtPrefs: AnyObject {
    func get(_ key: String) -> String?
    func put(_ key: String, _ value: String?)
    func keys(_ prefix: String) -> [String]
}
public final class PrefsExtPrefs: ExtPrefs {
    let p: Prefs
    public init(_ p: Prefs) { self.p = p }
    public func get(_ key: String) -> String? { p.optionalString(key) }
    public func put(_ key: String, _ value: String?) { if let value { p.set(key, value) } else { p.remove(key) } }
    public func keys(_ prefix: String) -> [String] { p.store.allEntries().keys.filter { $0.hasPrefix(prefix) }.sorted() }
}
public final class MemoryExtPrefs: ExtPrefs {
    public var map: [String: String] = [:]
    public init() {}
    public func get(_ key: String) -> String? { map[key] }
    public func put(_ key: String, _ value: String?) { map[key] = value }
    public func keys(_ prefix: String) -> [String] { map.keys.filter { $0.hasPrefix(prefix) }.sorted() }
}

/// Kotlin source: ExtensionStore.kt (`ExtSource`).
public enum ExtSource: String {
    case sideload, url, catalog
    public var wire: String { rawValue }
    public static func of(_ s: String?) -> ExtSource { s.flatMap(ExtSource.init(rawValue:)) ?? .sideload }
}

/// Kotlin source: ExtensionStore.kt (`ExtRecord`).
public struct ExtRecord: Equatable {
    public var id: String, version: String, enabled: Bool, source: ExtSource, status: String, sha256: String
    public var installedAt: Int64, failures: Int, disabledReason: String?, permissions: [String]
}

/// Kotlin source: ExtensionStore.kt (`InstalledExtension`).
public struct InstalledExtension {
    public let record: ExtRecord, manifest: ExtensionManifest, dir: URL
    public var id: String { record.id }
    public var iconFile: URL? { manifest.icon.map { dir.appendingPathComponent($0) }.flatMap { DataFiles.isFile($0) ? $0 : nil } }
}

/// Kotlin source: ExtensionStore.kt (`InstallOutcome`).
public enum InstallOutcome: Equatable {
    case installed(id: String, replacedVersion: String?, keptEnabled: Bool)
    case failed(String)
}

/// Installed extensions under `AppGroup.directory(.extensions)/<id>/`, their registry (`registry.json`: records, safe
/// mode) and the snapshot the keyboard reads (`snapshot.json`: enabled manifests, resolved options, theme JSON).
/// Installs are staged and swapped atomically; an update asking for new permissions is installed disabled.
/// Kotlin source: ExtensionStore.kt.
public final class ExtensionStore {
    public static let FAILURE_LIMIT = 5
    public static let PREF_CATALOG_URL = "ext_catalog_url"
    public static let DEFAULT_CATALOG_URL = "https://raw.githubusercontent.com/mbaliga/asystemofcells/main/extensions/clackpad/index.json"
    static let idOk = DataText.regex("[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)+")
    public static let SNAPSHOT = "snapshot.json"
    public static let REGISTRY = "registry.json"

    public let root: URL
    private let prefs: ExtPrefs
    private let releaseGrant: (String) -> Void
    private let hostVersion: Int
    private let clock: () -> Int64
    private let lock = NSRecursiveLock()
    private var listeners: [() -> Void] = []

    public init(root: URL, prefs: ExtPrefs, releaseGrant: @escaping (String) -> Void = { _ in }, hostVersion: Int = Int.max,
                clock: @escaping () -> Int64 = DataClock.nowMs) {
        self.root = root; self.prefs = prefs; self.releaseGrant = releaseGrant; self.hostVersion = hostVersion; self.clock = clock
    }

    nonisolated(unsafe) private static var _shared: ExtensionStore?
    nonisolated(unsafe) private static var recovered = Set<String>()
    /// The app-group store over `Prefs.shared` (recovers an interrupted install once per process).
    public static var shared: ExtensionStore {
        get {
            let d = AppGroup.directory(.extensions)
            if let s = _shared, s.root == d { return s }
            let s = ExtensionStore(root: d, prefs: PrefsExtPrefs(Prefs.shared))
            if recovered.insert(d.path).inserted { s.recover() }
            _shared = s
            return s
        }
        set { _shared = newValue }
    }

    private func locked<T>(_ f: () -> T) -> T { lock.lock(); defer { lock.unlock() }; return f() }
    public func addListener(_ l: @escaping () -> Void) { locked { listeners.append(l) } }

    private var snapshotFile: URL { root.appendingPathComponent(ExtensionStore.SNAPSHOT) }
    private var registryFile: URL { root.appendingPathComponent(ExtensionStore.REGISTRY) }
    public func snapshotPath() -> URL { snapshotFile }

    private struct Reg { var safe = false; var rec: [ExtRecord] = []
        subscript(id: String) -> ExtRecord? {
            get { rec.first { $0.id == id } }
            set {
                if let i = rec.firstIndex(where: { $0.id == id }) { if let v = newValue { rec[i] = v } else { rec.remove(at: i) } }
                else if let v = newValue { rec.append(v) }
            }
        }
    }

    private func loadReg() -> Reg {
        var out = Reg()
        guard let d = try? Data(contentsOf: registryFile), let o = try? DJParser.object(d) else { return out }
        out.safe = o.optBoolean("safe", false)
        for v in o.optArray("ext") ?? [] {
            guard let e = v.objectValue, let id = e.string("id"), DataText.matches(ExtensionStore.idOk, id) else { continue }
            let perms = (e.optArray("permissions") ?? []).compactMap(\.stringValue)
            let dr = e.optString("disabledReason")
            out[id] = ExtRecord(id: id, version: e.optString("version"), enabled: e.optBoolean("enabled"), source: ExtSource.of(e.optString("source")),
                                status: e.optString("status", "sideloaded"), sha256: e.optString("sha256"), installedAt: e.optLong("installedAt"),
                                failures: e.optInt("failures"), disabledReason: dr.isEmpty ? nil : dr, permissions: perms)
        }
        return out
    }

    private func saveReg(_ r: Reg) throws {
        let a: [DJValue] = r.rec.map { e in
            .object(DJObject([("id", .string(e.id)), ("version", .string(e.version)), ("enabled", .bool(e.enabled)), ("source", .string(e.source.wire)),
                              ("status", .string(e.status)), ("sha256", .string(e.sha256)), ("installedAt", .int(e.installedAt)),
                              ("failures", .int(Int64(e.failures))), ("disabledReason", .string(e.disabledReason ?? "")),
                              ("permissions", .array(e.permissions.map { .string($0) }))]))
        }
        try DataFiles.atomicWrite(registryFile, Data(DJWriter.write(DJObject([("v", .int(1)), ("safe", .bool(r.safe)), ("ext", .array(a))])).utf8))
    }

    private func dir(_ id: String) -> URL { root.appendingPathComponent(id, isDirectory: true) }
    private func rm(_ u: URL) { try? FileManager.default.removeItem(at: u) }

    /// Cleans up after an install that was interrupted (stage/old folders, temp files, a registry out of step).
    @discardableResult
    public func recover() -> Int {
        locked {
            var n = 0
            for f in DataFiles.list(root) {
                let name = f.lastPathComponent
                if DataFiles.isDir(f) && name.hasPrefix(".stage-") { rm(f); n += 1 }
                else if DataFiles.isDir(f) && name.hasPrefix(".old-") {
                    let id = String(name.dropFirst(5))
                    if DataText.matches(ExtensionStore.idOk, id) && !DataFiles.exists(dir(id)) { try? DataFiles.move(f, dir(id)) } else { rm(f) }
                    n += 1
                } else if DataFiles.isFile(f) && name.hasSuffix(".tmp") { rm(f); n += 1 }
            }
            if !DataFiles.isFile(registryFile) { return n }
            var reg = loadReg()
            var changed = false
            for r in reg.rec {
                guard let inst = load(r) else { rm(dir(r.id)); reg[r.id] = nil; changed = true; continue }
                let perms = inst.manifest.permissions
                let askedMore = !perms.allSatisfy { r.permissions.contains($0) }
                if askedMore || inst.manifest.version != r.version {
                    var nr = r
                    nr.version = inst.manifest.version; nr.permissions = perms
                    nr.enabled = r.enabled && !askedMore
                    nr.disabledReason = r.enabled && askedMore ? "update was interrupted and asks for new permissions" : r.disabledReason
                    reg[r.id] = nr
                    changed = true
                }
            }
            if changed { try? persist(reg); n += 1 }
            return n
        }
    }

    public var safeMode: Bool { locked { loadReg().safe } }
    public func list() -> [InstalledExtension] { locked { loadReg().rec.compactMap { load($0) } } }
    public func get(_ id: String) -> InstalledExtension? { locked { loadReg()[id].flatMap { load($0) } } }

    private func load(_ r: ExtRecord) -> InstalledExtension? {
        let d = dir(r.id)
        guard let data = try? Data(contentsOf: d.appendingPathComponent("extension.json")),
              let m = ExtensionManifestParser.parse(String(decoding: data, as: UTF8.self)).manifest else { return nil }
        return InstalledExtension(record: r, manifest: m, dir: d)
    }

    public func install(_ pkg: ExtensionPackage, source: ExtSource, status: String) -> InstallOutcome {
        locked {
            let m = pkg.manifest
            if !DataText.matches(ExtensionStore.idOk, m.id) { return .failed("bad id") }
            var reg = loadReg()
            let old = reg[m.id]
            let stage = root.appendingPathComponent(".stage-\(m.id)", isDirectory: true)
            let finalDir = dir(m.id)
            let oldDir = root.appendingPathComponent(".old-\(m.id)", isDirectory: true)
            rm(stage)
            do {
                try FileManager.default.createDirectory(at: stage, withIntermediateDirectories: true)
                let canon = stage.standardizedFileURL.path + "/"
                for name in pkg.fileOrder {
                    let f = stage.appendingPathComponent(name)
                    if !f.standardizedFileURL.path.hasPrefix(canon) { rm(stage); return .failed("unsafe path") }
                    try FileManager.default.createDirectory(at: f.deletingLastPathComponent(), withIntermediateDirectories: true)
                    try Data(pkg.files[name] ?? []).write(to: f)
                }
                rm(oldDir)
                if DataFiles.exists(finalDir) {
                    do { try DataFiles.move(finalDir, oldDir) } catch { rm(stage); return .failed("could not replace the old version") }
                }
                do { try DataFiles.move(stage, finalDir) } catch {
                    if DataFiles.exists(oldDir) { try? DataFiles.move(oldDir, finalDir) }
                    rm(stage)
                    return .failed("could not write the package")
                }
                rm(oldDir)
            } catch {
                rm(stage)
                return .failed("could not write the package")
            }
            let keep = old != nil && old!.enabled && Set(m.permissions).allSatisfy { old!.permissions.contains($0) }
            reg[m.id] = ExtRecord(id: m.id, version: m.version, enabled: keep, source: source, status: status, sha256: pkg.sha256,
                                  installedAt: clock(), failures: 0,
                                  disabledReason: old != nil && old!.enabled && !keep ? "update asks for new permissions" : nil, permissions: m.permissions)
            do { try persist(reg) } catch {
                if old == nil { rm(finalDir) }
                return .failed("could not save the extension registry")
            }
            return .installed(id: m.id, replacedVersion: old?.version, keptEnabled: keep)
        }
    }

    public func setEnabled(_ id: String, on: Bool) {
        locked {
            var reg = loadReg()
            guard var r = reg[id] else { return }
            if on { r.enabled = true; r.failures = 0; r.disabledReason = nil } else { r.enabled = false }
            reg[id] = r
            try? persist(reg)
        }
    }

    public func setSafeMode(_ on: Bool) { locked { var reg = loadReg(); reg.safe = on; try? persist(reg) } }

    public func uninstall(_ id: String) {
        locked {
            var reg = loadReg()
            if let inst = reg[id].flatMap({ load($0) }) {
                for f in inst.manifest.config where f.type == .folder {
                    if let v = prefs.get(prefKey(id, f.key)), !v.isEmpty { releaseGrant(v) }
                }
            }
            for k in prefs.keys("ext.\(id).") { prefs.put(k, nil) }
            rm(dir(id))
            reg[id] = nil
            let before = extensionThemeIds()
            ThemeSinks.current.unregister(extId: id)
            try? persist(reg)
            fallBackIfActiveGone(before)
        }
    }

    public func recordFailure(_ id: String, reason: String) {
        locked {
            var reg = loadReg()
            guard var r = reg[id] else { return }
            r.failures += 1
            if r.failures >= ExtensionStore.FAILURE_LIMIT && r.enabled { r.enabled = false; r.disabledReason = "stopped after repeated errors: \(DataText.take(reason, 80))" }
            reg[id] = r
            try? persist(reg)
        }
    }

    public func disableForCrash(_ id: String) {
        locked {
            var reg = loadReg()
            guard var r = reg[id], r.enabled else { return }
            r.enabled = false; r.disabledReason = "stopped after a crash"
            reg[id] = r
            try? persist(reg)
        }
    }

    public func recordSuccess(_ id: String) {
        locked {
            var reg = loadReg()
            guard var r = reg[id], r.failures != 0 else { return }
            r.failures = 0; reg[id] = r
            try? saveReg(reg)
        }
    }

    private func prefKey(_ id: String, _ key: String) -> String { "ext.\(id).\(key)" }

    /// The extension's options: stored value, else the manifest default.
    public func config(_ id: String) -> [String: String] {
        locked {
            guard let m = loadReg()[id].flatMap({ load($0) })?.manifest else { return [:] }
            return configOf(id, m)
        }
    }
    private func configOf(_ id: String, _ m: ExtensionManifest) -> [String: String] {
        var out: [String: String] = [:]
        for f in m.config { if let v = prefs.get(prefKey(id, f.key)) ?? f.defaultValue { out[f.key] = v } }
        return out
    }
    private func configPairs(_ id: String, _ m: ExtensionManifest) -> [(String, DJValue)] {
        m.config.compactMap { f in (prefs.get(prefKey(id, f.key)) ?? f.defaultValue).map { (f.key, DJValue.string($0)) } }
    }

    /// Sets (or with nil clears) one option; false when the value does not fit the field.
    @discardableResult
    public func setConfig(_ id: String, key: String, value: String?) -> Bool {
        locked {
            guard let m = loadReg()[id].flatMap({ load($0) })?.manifest, let f = m.field(key) else { return false }
            if let v = value, !fits(f, v) { return false }
            let old = prefs.get(prefKey(id, key))
            if f.type == .folder, let old, !old.isEmpty, old != value { releaseGrant(old) }
            prefs.put(prefKey(id, key), value)
            persistSnapshotOnly(nil)
            return true
        }
    }

    private static let colorRe = DataText.regex("#[0-9A-Fa-f]{6}")
    /// A folder value is an Android tree URI (`content://`, from an imported config) or, on iOS, a `file://` URL or a
    /// `bookmark:` security-scoped bookmark (base64).
    public func fits(_ f: ConfigField, _ v: String) -> Bool {
        switch f.type {
        case .toggle: return v == "true" || v == "false"
        case .choice: return f.choices.contains { $0.value == v }
        case .text:
            return DataText.len(v) <= f.maxLength && !v.utf16.contains { $0 < 0x20 && $0 != 0x0A } && (!f.template || ExtTemplate.restrictedProblems(v).isEmpty)
        case .number:
            guard let n = Double(DataChars.trim(v)), n.isFinite else { return false }
            return (f.min.map { n >= $0 } ?? true) && (f.max.map { n <= $0 } ?? true)
        case .color: return DataText.matches(ExtensionStore.colorRe, v)
        case .folder: return (v.hasPrefix("content://") || v.hasPrefix("file://") || v.hasPrefix("bookmark:")) && v.count < 1000 * (v.hasPrefix("bookmark:") ? 8 : 1)
        }
    }

    public func catalogUrl() -> String {
        if let u = prefs.get(ExtensionStore.PREF_CATALOG_URL), !DataChars.trim(u).isEmpty { return u }
        return ExtensionStore.DEFAULT_CATALOG_URL
    }
    public func setCatalogUrl(_ url: String?) {
        let t = url.map(DataChars.trim)
        prefs.put(ExtensionStore.PREF_CATALOG_URL, (t?.isEmpty ?? true) ? nil : t)
    }

    private func persist(_ reg: Reg) throws {
        try saveReg(reg)
        persistSnapshotOnly(reg)
    }

    private func themeJson(_ inst: InstalledExtension, _ t: ThemeContribution) -> String? {
        if let j = t.inlineJson { return j }
        guard let f = t.file, let d = try? Data(contentsOf: inst.dir.appendingPathComponent(f)) else { return nil }
        return String(decoding: d, as: UTF8.self)
    }

    private func persistSnapshotOnly(_ regIn: Reg?) {
        let reg = regIn ?? loadReg()
        var ext: [DJValue] = []
        if !reg.safe {
            for r in reg.rec where r.enabled {
                guard let inst = load(r),
                      let md = try? Data(contentsOf: inst.dir.appendingPathComponent("extension.json")),
                      let mo = try? DJParser.object(md) else { continue }
                let themes: [DJValue] = inst.manifest.themes.compactMap { themeJson(inst, $0).map { .string($0) } }
                ext.append(.object(DJObject([("id", .string(r.id)), ("status", .string(r.status)), ("manifest", .object(mo)),
                                             ("config", .object(DJObject(configPairs(r.id, inst.manifest)))), ("themes", .array(themes))])))
            }
        }
        try? DataFiles.atomicWrite(snapshotFile, Data(DJWriter.write(DJObject([("v", .int(1)), ("safe", .bool(reg.safe)), ("ext", .array(ext))])).utf8))
        let before = extensionThemeIds()
        syncThemes(reg)
        fallBackIfActiveGone(before)
        for l in listeners { l() }
    }

    private func extensionThemeIds() -> Set<String> { Set(ThemeRegistry.all().filter { $0.source == .extension }.map(\.pack.id)) }

    private func fallBackIfActiveGone(_ before: Set<String>) {
        guard let active = prefs.get(ThemeStore.ACTIVE_KEY), !DataChars.trim(active).isEmpty else { return }
        if before.contains(active) && ThemeRegistry.get(active) == nil { prefs.put(ThemeStore.ACTIVE_KEY, nil) }
    }

    private func syncThemes(_ reg: Reg) {
        let sink = ThemeSinks.current
        for r in reg.rec {
            let inst = load(r)
            sink.unregister(extId: r.id)
            guard let inst, r.enabled, !reg.safe else { continue }
            for t in inst.manifest.themes { if let j = themeJson(inst, t) { sink.register(extId: r.id, packJson: j) } }
        }
    }
}

/// Where the registry reads the snapshot from. Kotlin source: ExtensionRegistry.kt (`SnapshotSource`, `FileSnapshotSource`).
public protocol SnapshotSource: AnyObject {
    func stamp() -> Int64
    func read() -> String?
}
public final class FileSnapshotSource: SnapshotSource {
    let file: URL
    public init(_ file: URL) { self.file = file }
    public func stamp() -> Int64 { DataFiles.isFile(file) ? DataFiles.mtime(file) * 31 + DataFiles.size(file) + 1 : 0 }
    public func read() -> String? { (try? Data(contentsOf: file)).map { String(decoding: $0, as: UTF8.self) } }
}

/// The keyboard-side view of the enabled extensions, read from the snapshot (never from the package folders):
/// their tools tabs (a "quick" tab for quick actions when an extension declares none), actions, suggestion
/// surfaces and themes. Kotlin source: ExtensionRegistry.kt.
public enum ExtensionRegistry {
    /// Kotlin source: ExtensionRegistry.kt (`TabEntry`).
    public struct TabEntry { public let extId: String, extName: String, tab: ToolsTabSpec
        public var navId: String { "\(NAV_PREFIX)\(extId):\(tab.id)" } }
    public struct ActionEntry { public let extId: String, spec: ActionSpec }
    public struct SurfaceEntry { public let extId: String, spec: SuggestionSurfaceSpec }
    public struct ThemeEntry { public let extId: String, packJson: String }
    /// Kotlin source: ExtensionRegistry.kt (`Live`).
    public struct Live {
        public let extId: String, status: String, manifest: ExtensionManifest, config: [String: String], themes: [String]
        public init(extId: String, status: String, manifest: ExtensionManifest, config: [String: String], themes: [String]) {
            self.extId = extId; self.status = status; self.manifest = manifest; self.config = config; self.themes = themes
        }
        public var name: String { manifest.displayName(Locale.current.identifier.replacingOccurrences(of: "_", with: "-")) }
    }
    private struct State { var live: [Live] = [], tabs: [TabEntry] = [], actions: [ActionEntry] = [], surfaces: [SurfaceEntry] = [], themes: [ThemeEntry] = [], safe = false, empty = true }

    public static let NAV_PREFIX = "ext:"
    private static let lock = NSRecursiveLock()
    nonisolated(unsafe) private static var state = State()
    nonisolated(unsafe) private static var source: SnapshotSource?
    nonisolated(unsafe) private static var lastStamp: Int64 = -1
    nonisolated(unsafe) public private(set) static var generation = 0

    /// Points the registry at `<root>/snapshot.json` (once; a test's own source is never replaced).
    public static func attach(_ root: URL = AppGroup.directory(.extensions)) {
        lock.lock(); defer { lock.unlock() }
        if source != nil { return }
        source = FileSnapshotSource(root.appendingPathComponent(ExtensionStore.SNAPSHOT)); lastStamp = -1
    }
    public static func setSource(_ s: SnapshotSource?) { lock.lock(); source = s; lastStamp = -1; lock.unlock() }

    public static func refreshIfChanged() {
        lock.lock(); defer { lock.unlock() }
        guard let s = source else { return }
        let st = s.stamp()
        if st == lastStamp { return }
        lastStamp = st
        load(st == 0 ? nil : s.read())
    }
    public static func resetForTest() { lock.lock(); source = nil; lastStamp = -1; state = State(); generation += 1; lock.unlock() }

    static func load(_ json: String?) {
        lock.lock(); defer { lock.unlock() }
        let next = json.map(parse) ?? State()
        if next.empty && state.empty && !next.safe && !state.safe { return }
        state = next; generation += 1
    }

    private static func parse(_ json: String) -> State {
        guard let root = try? DJParser.object(json) else { return State() }
        if root.optBoolean("safe", false) { var s = State(); s.safe = true; s.empty = false; return s }
        guard let arr = root.optArray("ext") else { return State() }
        var live: [Live] = []
        for v in arr {
            guard let e = v.objectValue, let mo = e.optObject("manifest"),
                  let m = ExtensionManifestParser.parse(DJWriter.write(mo)).manifest, m.id == e.optString("id") else { continue }
            var cfg: [String: String] = [:]
            if let c = e.optObject("config") { for k in c.keys { cfg[k] = c.optString(k) } }
            let th = (e.optArray("themes") ?? []).compactMap(\.stringValue)
            live.append(Live(extId: m.id, status: e.optString("status", "sideloaded"), manifest: m, config: cfg, themes: th))
        }
        if live.isEmpty { return State() }
        var s = State(); s.empty = false; s.live = live
        for l in live {
            let m = l.manifest
            for t in m.toolsTabs { s.tabs.append(TabEntry(extId: l.extId, extName: l.name, tab: t)) }
            let quick = m.actions.filter(\.quick)
            if m.toolsTabs.isEmpty && !quick.isEmpty {
                let ui: [UiNode] = quick.map { .button(UiButton(label: $0.label.isEmpty ? $0.id : $0.label, action: $0.id, params: [:], primary: false)) }
                s.tabs.append(TabEntry(extId: l.extId, extName: l.name, tab: ToolsTabSpec(id: "quick", title: DataText.take(l.name, 14), icon: DataText.take(l.name, 1).uppercased(), ui: ui)))
            }
            for a in m.actions { s.actions.append(ActionEntry(extId: l.extId, spec: a)) }
            for sp in m.suggestionSurfaces { s.surfaces.append(SurfaceEntry(extId: l.extId, spec: sp)) }
            for t in l.themes { s.themes.append(ThemeEntry(extId: l.extId, packJson: t)) }
        }
        return s
    }

    private static func read<T>(_ f: (State) -> T) -> T { lock.lock(); defer { lock.unlock() }; return f(state) }
    public static func toolsTabs() -> [TabEntry] { read { $0.tabs } }
    public static func actions() -> [ActionEntry] { read { $0.actions } }
    public static func suggestionSurfaces() -> [SurfaceEntry] { read { $0.surfaces } }
    public static func themes() -> [ThemeEntry] { read { $0.themes } }
    public static func enabled() -> [Live] { read { $0.live } }
    public static var safeMode: Bool { read { $0.safe } }
    public static func isEmpty() -> Bool { read { $0.empty } }
    public static func tab(_ navId: String) -> TabEntry? { read { $0.tabs.first { $0.navId == navId } } }
    public static func live(_ extId: String) -> Live? { read { $0.live.first { $0.extId == extId } } }
    public static func action(_ extId: String, _ id: String) -> ActionSpec? { live(extId)?.manifest.action(id) }
    public static func surfaceFor(_ surface: String) -> SurfaceEntry? { read { $0.surfaces.first { $0.spec.surface == surface } } }
}

/// Keeps [ThemeRegistry]'s extension themes in step with the snapshot (in the keyboard process, where the store's own
/// sink never ran). Kotlin source: ExtensionThemes.kt.
public enum ExtensionThemes {
    nonisolated(unsafe) private static var syncedGeneration = -1
    private static let lock = NSLock()
    public static func sync(root: URL? = nil) {
        lock.lock(); defer { lock.unlock() }
        ExtensionRegistry.attach(root ?? AppGroup.directory(.extensions))
        ExtensionRegistry.refreshIfChanged()
        let gen = ExtensionRegistry.generation
        if gen == syncedGeneration { return }
        syncedGeneration = gen
        let want = ExtensionRegistry.themes()
        let owners = Set(want.map(\.extId))
        for e in ThemeRegistry.all() where e.source == .extension && !owners.contains(e.owner) { ThemeRegistry.unregisterOwner(e.owner) }
        for t in want {
            guard let pack = ThemeParser.parseJson(t.packJson).pack else { continue }
            let cur = ThemeRegistry.get(pack.id)
            if cur == nil || cur!.source != .extension || cur!.pack != pack { ThemeRegistry.register(pack, source: .extension, owner: t.extId) }
        }
    }
    public static func resetForTest() { lock.lock(); syncedGeneration = -1; lock.unlock() }
}
