import Foundation

/// A checked `.cpx` package (a zip with `extension.json` at its root). Kotlin source: ExtensionPackage.kt.
public final class ExtensionPackage {
    public let manifest: ExtensionManifest
    public let files: [String: [UInt8]]
    public let fileOrder: [String]
    public let sha256: String
    public let sizeBytes: Int
    init(_ m: ExtensionManifest, _ files: [String: [UInt8]], _ order: [String], _ sha: String, _ size: Int) {
        manifest = m; self.files = files; fileOrder = order; sha256 = sha; sizeBytes = size
    }

    /// Reads and validates a package. Kotlin: `ExtensionPackageReader.read`.
    public static func read(_ bytes: [UInt8], hostVersion: Int = Int.max) -> PackageResult { ExtensionPackageReader.read(bytes, hostVersion: hostVersion) }
}

/// Kotlin source: ExtensionPackage.kt (`PackageResult`).
public enum PackageResult {
    case ok(ExtensionPackage)
    case rejected([ExtIssue])
    public var package: ExtensionPackage? { if case .ok(let p) = self { return p }; return nil }
    public var issues: [ExtIssue] { if case .rejected(let i) = self { return i }; return [] }
}

/// The hostile-input checks of a `.cpx`: size and entry caps, no zip64, no encryption, no symlinks, no traversal,
/// no duplicate (case-folded) names, declared sizes enforced while inflating, no native/Dalvik code, a valid
/// manifest, every referenced file present, a PNG icon, valid theme files. Kotlin source: ExtensionPackage.kt
/// (`ExtensionPackageReader`). Entries are read through the central directory (Android streams local headers and
/// cross-checks the two; here a local-only entry is simply never read).
public enum ExtensionPackageReader {
    private static func u16(_ b: [UInt8], _ o: Int) -> Int { Int(b[o]) | (Int(b[o + 1]) << 8) }
    private static func u32(_ b: [UInt8], _ o: Int) -> Int64 { Int64(u16(b, o)) | (Int64(u16(b, o + 2)) << 16) }

    public static func read(_ bytes: [UInt8], hostVersion: Int = Int.max) -> PackageResult {
        var bad: [ExtIssue] = []
        func reject(_ msg: String) -> PackageResult { .rejected(bad + [ExtIssue("", msg)]) }
        if bytes.count > ExtensionLimits.PACKAGE_MAX_BYTES { return reject("package is larger than 5 MB") }
        if bytes.count < 22 { return reject("not a zip file") }
        var eocd = -1
        var i = bytes.count - 22
        let stop = max(0, bytes.count - 22 - 65535)
        while i >= stop { if u32(bytes, i) == 0x06054b50 { eocd = i; break }; i -= 1 }
        if eocd < 0 { return reject("not a zip file") }
        let total = u16(bytes, eocd + 10)
        let cdSize = u32(bytes, eocd + 12)
        let cdOff = u32(bytes, eocd + 16)
        if total == 0xFFFF || cdSize == 0xFFFFFFFF || cdOff == 0xFFFFFFFF { return reject("Zip64 packages are not accepted") }
        if total > ExtensionLimits.MAX_ENTRIES { return reject("more than \(ExtensionLimits.MAX_ENTRIES) entries") }
        if total == 0 { return reject("package is empty") }
        if cdOff + cdSize > Int64(eocd) { return reject("corrupt zip directory") }
        var names: [String] = []
        var declared: [String: Int64] = [:]
        var p = Int(cdOff)
        var declaredTotal: Int64 = 0
        var seen = Set<String>()
        for _ in 0..<total {
            if p + 46 > bytes.count || u32(bytes, p) != 0x02014b50 { return reject("corrupt zip directory") }
            let madeBy = u16(bytes, p + 4)
            let flags = u16(bytes, p + 8)
            let method = u16(bytes, p + 10)
            let uncomp = u32(bytes, p + 24)
            let nameLen = u16(bytes, p + 28)
            let extraLen = u16(bytes, p + 30)
            let commentLen = u16(bytes, p + 32)
            let ext = u32(bytes, p + 38)
            if p + 46 + nameLen > bytes.count { return reject("corrupt zip directory") }
            let name = String(decoding: bytes[(p + 46)..<(p + 46 + nameLen)], as: UTF8.self)
            p += 46 + nameLen + extraLen + commentLen
            if flags & 1 != 0 { return reject("encrypted entries are not accepted") }
            if method != 0 && method != 8 { return reject("\"\(name)\" uses an unsupported compression method") }
            if (madeBy >> 8) == 3 && ((ext >> 16) & 0xF000) == 0xA000 { return reject("\"\(name)\" is a symbolic link") }
            let isDir = name.hasSuffix("/")
            if let why = nameProblem(name, isDir: isDir) { return reject("\"\(DataText.take(name, 60))\" \(why)") }
            if !seen.insert(name.lowercased()).inserted { return reject("\"\(name)\" appears twice") }
            if uncomp > Int64(ExtensionLimits.MAX_ENTRY_BYTES) { return reject("\"\(name)\" is larger than 5 MB unpacked") }
            declaredTotal += uncomp
            if declaredTotal > Int64(ExtensionLimits.MAX_UNPACKED_BYTES) { return reject("package unpacks to more than 16 MB") }
            if !isDir { names.append(name); declared[name] = uncomp }
        }
        guard let zip = try? DataZipReader(bytes: bytes) else { return reject("corrupt zip data") }
        var files: [String: [UInt8]] = [:]
        var budget = Int64(ExtensionLimits.MAX_UNPACKED_BYTES)
        for name in names {
            guard let e = zip.entry(name) else { return reject("\"\(DataText.take(name, 60))\" is not in the zip directory") }
            let cap = min(declared[name] ?? 0, budget, Int64(ExtensionLimits.MAX_ENTRY_BYTES))
            do {
                let d = try zip.read(e, limit: Int(cap))
                budget -= Int64(d.count)
                files[name] = d
            } catch DataInflateError.tooLarge {
                return reject("\"\(name)\" unpacks to more than its declared size")
            } catch {
                return reject("corrupt zip data")
            }
        }
        for name in names where looksLikeCode(files[name] ?? []) {
            return reject("\"\(name)\" contains native or Dalvik code, which extensions may never ship")
        }
        guard let mBytes = files["extension.json"] else { return reject("extension.json is missing at the package root") }
        let result = ExtensionManifestParser.parse(String(decoding: mBytes, as: UTF8.self), hostVersion: hostVersion)
        bad += result.issues
        guard let m = result.manifest else { return .rejected(bad.isEmpty ? [ExtIssue("", "extension.json is invalid")] : bad) }
        for ref in m.referencedFiles where files[ref] == nil { bad.append(ExtIssue(ref, "is referenced by the manifest but is not in the package")) }
        if let ic = m.icon, let d = files[ic] {
            if d.count > ExtensionLimits.ICON_MAX_BYTES { bad.append(ExtIssue("icon", "is larger than 64 KB")) }
            if d.count < 8 || d[0] != 0x89 || d[1] != 0x50 || d[2] != 0x4E || d[3] != 0x47 { bad.append(ExtIssue("icon", "is not a PNG image")) }
        }
        for t in m.themes {
            guard let f = t.file, let d = files[f] else { continue }
            let r = ThemeParser.parseJson(String(decoding: d, as: UTF8.self))
            if r.pack == nil { bad.append(ExtIssue(f, "is not a clackpad-theme/1 JSON file" + (r.errors.first.map { ": \($0)" } ?? ""))) }
        }
        if !bad.isEmpty { return .rejected(bad) }
        return .ok(ExtensionPackage(m, files, names, DataSHA256.hex(bytes), bytes.count))
    }

    /// Why an entry name is unsafe, or nil.
    public static func nameProblem(_ name: String, isDir: Bool) -> String? {
        let n = isDir ? String(name.dropLast()) : name
        if n.isEmpty { return "has an empty name" }
        if DataText.len(name) > ExtensionLimits.MAX_PATH_CHARS { return "has a path longer than \(ExtensionLimits.MAX_PATH_CHARS) characters" }
        if n.hasPrefix("/") || n.contains("\\") || n.contains(":") ||
            n.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7F || $0.properties.generalCategory == .format }) {
            return "is not a safe relative path"
        }
        if n.split(separator: "/", omittingEmptySubsequences: false).contains(where: { $0 == ".." || $0 == "." || $0.isEmpty }) {
            return "uses a path traversal or empty segment"
        }
        if !isDir {
            let last = n.split(separator: "/", omittingEmptySubsequences: false).last.map(String.init) ?? n
            let parts = last.split(separator: ".", omittingEmptySubsequences: false).dropFirst().map { $0.lowercased() }
            if parts.contains(where: { ExtensionLimits.FORBIDDEN_EXTENSIONS.contains($0) }) { return "has a forbidden file type (no .dex/.so/.apk/.jar)" }
        }
        return nil
    }

    static func looksLikeCode(_ d: [UInt8]) -> Bool {
        if d.count < 4 { return false }
        if d[0] == 0x7F && d[1] == 0x45 && d[2] == 0x4C && d[3] == 0x46 { return true }       // ELF
        if d[0] == 0x64 && d[1] == 0x65 && d[2] == 0x78 && d[3] == 0x0A { return true }       // dex\n
        if d[0] == 0x50 && d[1] == 0x4B && d[2] == 3 && d[3] == 4 { return true }             // nested zip/apk/jar
        if d[0] == 0xCA && d[1] == 0xFE && d[2] == 0xBA && d[3] == 0xBE { return true }       // class / fat Mach-O
        return false
    }
}
