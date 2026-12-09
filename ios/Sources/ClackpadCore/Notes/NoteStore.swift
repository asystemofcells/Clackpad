import Foundation
#if canImport(Glibc)
import Glibc
#elseif canImport(Darwin)
import Darwin
#endif

/// File helpers shared by the data-layer stores (atomic replace with fsync, mtimes in ms).
enum DataFiles {
    /// Test seam: replaces the tmp-file write (NoteStoreDiskFullTest's `openOutput`).
    nonisolated(unsafe) static var writeHook: ((URL, Data) throws -> Void)?

    static func atomicWrite(_ target: URL, _ data: Data) throws {
        let tmp = target.deletingLastPathComponent().appendingPathComponent(target.lastPathComponent + ".tmp")
        do {
            if let hook = writeHook {
                try hook(tmp, data)
            } else {
                _ = FileManager.default.createFile(atPath: tmp.path, contents: nil)
                let h = try FileHandle(forWritingTo: tmp)
                defer { try? h.close() }
                try h.truncate(atOffset: 0)
                try h.write(contentsOf: data)
                try h.synchronize()
            }
            if rename(tmp.path, target.path) != 0 {
                throw CocoaError(.fileWriteUnknown, userInfo: [NSFilePathErrorKey: target.path])
            }
        } catch {
            try? FileManager.default.removeItem(at: tmp)
            throw error
        }
    }

    static func mtime(_ url: URL) -> Int64 {
        guard let d = (try? FileManager.default.attributesOfItem(atPath: url.path))?[.modificationDate] as? Date else { return 0 }
        return Int64((d.timeIntervalSince1970 * 1000).rounded(.down))
    }
    static func setMtime(_ url: URL, _ ms: Int64) {
        try? FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: Double(ms) / 1000 + 0.0000001)], ofItemAtPath: url.path)
    }
    static func size(_ url: URL) -> Int64 {
        ((try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? NSNumber)?.int64Value ?? 0
    }
    static func isFile(_ url: URL) -> Bool {
        var dir: ObjCBool = false
        return FileManager.default.fileExists(atPath: url.path, isDirectory: &dir) && !dir.boolValue
    }
    static func isDir(_ url: URL) -> Bool {
        var dir: ObjCBool = false
        return FileManager.default.fileExists(atPath: url.path, isDirectory: &dir) && dir.boolValue
    }
    static func exists(_ url: URL) -> Bool { FileManager.default.fileExists(atPath: url.path) }
    static func list(_ dir: URL) -> [URL] {
        ((try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []).map { dir.appendingPathComponent($0) }
    }
    /// Move replacing the destination (`Files.move(REPLACE_EXISTING)`).
    static func move(_ from: URL, _ to: URL) throws {
        if rename(from.path, to.path) != 0 {
            if exists(to) { try FileManager.default.removeItem(at: to) }
            try FileManager.default.moveItem(at: from, to: to)
        }
    }
}

/// Markdown notes on disk, one `<id>.md` per note, a `.trash/` folder kept for 7 days and a
/// `.canvas.json` sidecar for the board layout. Same format and file names as Android, under
/// `AppGroup.directory(.notes)`. Kotlin source: NoteStore.kt.
public final class NoteStore {
    public static let maxBytes = 2 * 1024 * 1024
    public static let trashKeepMs: Int64 = 7 * 24 * 60 * 60 * 1000
    private static let tmp = ".tmp"
    private static let trash = ".trash"
    private static let canvasName = ".canvas.json"
    private static let canvasMaxBytes: Int64 = 8 * 1024 * 1024

    public let dir: URL
    private let clock: () -> Int64
    private let lock = NSRecursiveLock()
    public private(set) var changeStamp: Int64 = 0

    public init(dir: URL, clock: @escaping () -> Int64 = DataClock.nowMs) {
        self.dir = dir
        self.clock = clock
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    nonisolated(unsafe) private static var _shared: NoteStore?
    /// The app-group store (recovered and trash-purged on first use).
    public static var shared: NoteStore {
        get {
            let d = AppGroup.directory(.notes)
            if let s = _shared, s.dir == d { return s }
            let s = NoteStore(dir: d)
            _ = s.recover()
            _ = s.purgeTrash()
            _shared = s
            return s
        }
        set { _shared = newValue }
    }

    private func touched() { changeStamp += 1 }
    private var trashDir: URL { dir.appendingPathComponent(NoteStore.trash, isDirectory: true) }
    private func file(_ id: String) -> URL { dir.appendingPathComponent(id + NoteFormat.ext) }
    private func validId(_ id: String) -> Bool {
        !id.isEmpty && !id.contains(where: { $0 == "/" || $0 == "\\" || $0 == "\u{0}" }) && !id.hasPrefix(".")
    }
    private func withLock<T>(_ f: () throws -> T) rethrows -> T { lock.lock(); defer { lock.unlock() }; return try f() }

    @discardableResult
    public func recover() -> Int {
        withLock {
            var n = 0
            for f in DataFiles.list(dir) where DataFiles.isFile(f) {
                let name = f.lastPathComponent
                if name == NoteStore.canvasName + NoteStore.tmp {
                    try? FileManager.default.removeItem(at: f); n += 1
                } else if name.hasSuffix(NoteFormat.ext + NoteStore.tmp) {
                    let real = dir.appendingPathComponent(String(name.dropLast(NoteStore.tmp.count)))
                    if DataFiles.exists(real) { try? FileManager.default.removeItem(at: f) } else { try? DataFiles.move(f, real) }
                    n += 1
                }
            }
            return n
        }
    }

    private func write(_ target: URL, _ text: String) throws {
        let data = Data(text.utf8)
        guard data.count <= NoteStore.maxBytes else { throw CocoaError(.fileWriteOutOfSpace) }
        try DataFiles.atomicWrite(target, data)
    }

    private func read(_ f: URL) -> Note? {
        guard DataFiles.isFile(f), DataFiles.size(f) <= Int64(NoteStore.maxBytes),
              let data = try? Data(contentsOf: f) else { return nil }
        let id = String(f.lastPathComponent.dropLast(NoteFormat.ext.count))
        let (meta, order, body) = NoteFormat.parse(String(decoding: data, as: UTF8.self))
        let modified = DataFiles.mtime(f)
        return Note(id: id, body: body, created: NoteFormat.createdFromId(id) ?? modified, modified: modified, meta: meta, metaOrder: order)
    }

    /// Creates a note. Returns nil when it would exceed 2 MiB; throws on a disk error.
    @discardableResult
    public func create(_ body: String, meta: [String: String] = [:], metaOrder: [String]? = nil,
                       createdAt: Int64? = nil, modifiedAt: Int64? = nil) throws -> Note? {
        try withLock {
            let now = createdAt ?? clock()
            let base = NoteFormat.idFor(now, body: body, titleHint: meta[NoteFormat.keyTitle])
            var id = base
            var n = 2
            while DataFiles.exists(file(id)) || DataFiles.exists(trashDir.appendingPathComponent(id + NoteFormat.ext)) {
                id = base + "-" + String(n); n += 1
            }
            let text = NoteFormat.serialize(body, meta: meta, order: metaOrder ?? Note(id: "", body: "", created: 0, modified: 0, meta: meta).metaOrder)
            if text.utf8.count > NoteStore.maxBytes { return nil }
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            try write(file(id), text)
            if let m = modifiedAt { DataFiles.setMtime(file(id), m) }
            touched()
            return read(file(id))
        }
    }

    @discardableResult
    public func update(_ id: String, body: String, meta: [String: String]? = nil) throws -> Note? {
        try withLock {
            guard validId(id) else { return nil }
            let f = file(id)
            guard let current = read(f) else { return nil }
            let m = meta ?? current.meta
            let order = meta == nil ? current.metaOrder : Note(id: "", body: "", created: 0, modified: 0, meta: m).metaOrder
            let text = NoteFormat.serialize(body, meta: m, order: order)
            if text.utf8.count > NoteStore.maxBytes { return nil }
            try write(f, text)
            touched()
            return read(f)
        }
    }

    public func get(_ id: String) -> Note? { withLock { validId(id) ? read(file(id)) : nil } }

    /// Fixed cross-area name: same as `get`.
    public func load(_ id: String) -> Note? { get(id) }

    /// Fixed cross-area name: updates `id` when given and present, otherwise creates a note.
    @discardableResult
    public func save(id: String? = nil, body: String, meta: [String: String]? = nil) throws -> Note? {
        if let id, get(id) != nil { return try update(id, body: body, meta: meta) }
        return try create(body, meta: meta ?? [:])
    }

    /// All notes, newest first (by created, then id).
    public func list() -> [Note] {
        withLock {
            DataFiles.list(dir)
                .filter { $0.lastPathComponent.hasSuffix(NoteFormat.ext) && !$0.lastPathComponent.hasPrefix(".") && DataFiles.isFile($0) }
                .compactMap { read($0) }
                .sorted { $0.created != $1.created ? $0.created > $1.created : $0.id > $1.id }
        }
    }

    /// Moves the note to the trash; returns it for undo.
    @discardableResult
    public func delete(_ id: String) -> Note? {
        withLock {
            guard validId(id) else { return nil }
            let f = file(id)
            guard let note = read(f) else { return nil }
            try? FileManager.default.createDirectory(at: trashDir, withIntermediateDirectories: true)
            let dest = trashDir.appendingPathComponent(f.lastPathComponent)
            guard (try? DataFiles.move(f, dest)) != nil else { return nil }
            DataFiles.setMtime(dest, clock())
            touched()
            return note
        }
    }

    @discardableResult
    public func restore(_ note: Note) -> Note? {
        withLock {
            guard validId(note.id) else { return nil }
            let dest = file(note.id)
            let trashed = trashDir.appendingPathComponent(dest.lastPathComponent)
            if DataFiles.exists(dest) { return read(dest) }
            if DataFiles.exists(trashed) {
                guard (try? DataFiles.move(trashed, dest)) != nil else { return nil }
                DataFiles.setMtime(dest, note.modified)
            } else {
                guard (try? write(dest, NoteFormat.serialize(note.body, meta: note.meta, order: note.metaOrder))) != nil else { return nil }
                DataFiles.setMtime(dest, note.modified)
            }
            touched()
            return read(dest)
        }
    }

    public func peekTrash(_ id: String) -> Note? {
        withLock { validId(id) ? read(trashDir.appendingPathComponent(id + NoteFormat.ext)) : nil }
    }

    @discardableResult
    public func restoreFromTrash(_ id: String) -> Note? {
        withLock {
            guard validId(id) else { return nil }
            let dest = file(id)
            let trashed = trashDir.appendingPathComponent(dest.lastPathComponent)
            if DataFiles.exists(dest) { return read(dest) }
            guard DataFiles.exists(trashed), (try? DataFiles.move(trashed, dest)) != nil else { return nil }
            touched()
            return read(dest)
        }
    }

    @discardableResult
    public func purgeTrash(maxAgeMs: Int64 = NoteStore.trashKeepMs) -> Int {
        withLock {
            let cutoff = clock() - maxAgeMs
            var n = 0
            for f in DataFiles.list(trashDir) where DataFiles.isFile(f) && DataFiles.mtime(f) < cutoff {
                if (try? FileManager.default.removeItem(at: f)) != nil { n += 1 }
            }
            return n
        }
    }

    private var canvasFile: URL { dir.appendingPathComponent(NoteStore.canvasName) }

    public func loadCanvas() -> CanvasState {
        withLock {
            let f = canvasFile
            guard DataFiles.isFile(f) else { return CanvasState() }
            let text: String? = DataFiles.size(f) > NoteStore.canvasMaxBytes ? nil
                : (try? Data(contentsOf: f)).map { String(decoding: $0, as: UTF8.self) }
            if let s = CanvasJson.parse(text ?? "") { return s }
            try? DataFiles.move(f, dir.appendingPathComponent(NoteStore.canvasName + ".bad"))
            return CanvasState()
        }
    }

    public func saveCanvas(_ state: CanvasState) {
        withLock { try? DataFiles.atomicWrite(canvasFile, Data(CanvasJson.write(state).utf8)) }
    }

    /// Every whitespace-separated term must match; `#tag` matches a tag exactly or by prefix.
    public func search(_ query: String, notes: [Note]? = nil) -> [Note] {
        let all = notes ?? list()
        let terms = query.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        if terms.isEmpty { return all }
        return all.filter { n in
            let hay = (n.title + "\n" + n.body).lowercased()
            let tags = n.tags
            return terms.allSatisfy { t in
                if t.hasPrefix("#") && t.count > 1 {
                    let tag = String(t.dropFirst()).lowercased()
                    return tags.contains { $0 == tag || $0.hasPrefix(tag) }
                }
                let q = t.lowercased()
                return hay.contains(q) || tags.contains { $0.contains(q) }
            }
        }
    }
}
