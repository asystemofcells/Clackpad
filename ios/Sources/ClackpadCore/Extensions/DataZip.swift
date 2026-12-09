import Foundation

/// CRC-32 (IEEE 802.3), as `java.util.zip.CRC32`.
/// Kotlin source: java.util.zip.CRC32 (used by NoteExport.zip and ExtensionPackage).
public enum DataCRC32 {
    private static let table: [UInt32] = (0..<256).map { n -> UInt32 in
        var c = UInt32(n)
        for _ in 0..<8 { c = (c & 1) != 0 ? 0xEDB88320 ^ (c >> 1) : c >> 1 }
        return c
    }
    public static func checksum<S: Sequence>(_ bytes: S) -> UInt32 where S.Element == UInt8 {
        var c: UInt32 = 0xFFFF_FFFF
        for b in bytes { c = table[Int((c ^ UInt32(b)) & 0xFF)] ^ (c >> 8) }
        return c ^ 0xFFFF_FFFF
    }
}

public enum DataInflateError: Error { case corrupt(String), tooLarge }

/// Raw DEFLATE (RFC 1951) decoder in pure Swift.
///
/// The task brief suggested the Compression framework behind `#if canImport(Compression)`;
/// this pure decoder is used on every platform instead so the code that ships on iOS is the
/// same code the Linux tests exercise (the sample `.cpx` packages are deflate-compressed).
/// Kotlin source: java.util.zip.ZipInputStream / ZipFile inflation.
public enum DataInflate {
    public static func inflate(_ input: [UInt8], limit: Int = Int.max) throws -> [UInt8] {
        var s = State(input: input, limit: limit)
        var last = false
        repeat {
            last = try s.bits(1) == 1
            switch try s.bits(2) {
            case 0: try s.stored()
            case 1: try s.codes(State.fixedLit, State.fixedDist)
            case 2:
                let (l, d) = try s.dynamicTables()
                try s.codes(l, d)
            default: throw DataInflateError.corrupt("bad block type")
            }
        } while !last
        return s.out
    }

    struct Huffman {
        var counts = [Int](repeating: 0, count: 16)
        var symbols: [Int] = []
        init(lengths: [Int]) {
            for l in lengths { counts[l] += 1 }
            counts[0] = 0
            var offs = [Int](repeating: 0, count: 16)
            for i in 1..<16 { offs[i] = offs[i - 1] + counts[i - 1] }
            symbols = [Int](repeating: 0, count: lengths.count)
            for (sym, l) in lengths.enumerated() where l != 0 {
                symbols[offs[l]] = sym
                offs[l] += 1
            }
        }
    }

    struct State {
        let input: [UInt8]
        let limit: Int
        var pos = 0
        var bitBuf = 0
        var bitCnt = 0
        var out: [UInt8] = []
        init(input: [UInt8], limit: Int) { self.input = input; self.limit = limit }

        static let lBase = [3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258]
        static let lExtra = [0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0]
        static let dBase = [1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577]
        static let dExtra = [0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13]
        static let fixedLit: Huffman = {
            var l = [Int](repeating: 8, count: 288)
            for i in 144..<256 { l[i] = 9 }
            for i in 256..<280 { l[i] = 7 }
            return Huffman(lengths: l)
        }()
        static let fixedDist = Huffman(lengths: [Int](repeating: 5, count: 30))

        mutating func bits(_ need: Int) throws -> Int {
            var v = bitBuf
            while bitCnt < need {
                guard pos < input.count else { throw DataInflateError.corrupt("out of input") }
                v |= Int(input[pos]) << bitCnt
                pos += 1
                bitCnt += 8
            }
            bitBuf = v >> need
            bitCnt -= need
            return v & ((1 << need) - 1)
        }

        mutating func stored() throws {
            bitBuf = 0; bitCnt = 0
            guard pos + 4 <= input.count else { throw DataInflateError.corrupt("out of input") }
            let len = Int(input[pos]) | Int(input[pos + 1]) << 8
            let nlen = Int(input[pos + 2]) | Int(input[pos + 3]) << 8
            pos += 4
            guard len == (~nlen & 0xFFFF) else { throw DataInflateError.corrupt("stored length mismatch") }
            guard pos + len <= input.count else { throw DataInflateError.corrupt("out of input") }
            guard out.count + len <= limit else { throw DataInflateError.tooLarge }
            out.append(contentsOf: input[pos..<pos + len])
            pos += len
        }

        mutating func decode(_ h: Huffman) throws -> Int {
            var code = 0, first = 0, index = 0
            for len in 1..<16 {
                code |= try bits(1)
                let count = h.counts[len]
                if code - count < first { return h.symbols[index + (code - first)] }
                index += count
                first += count
                first <<= 1
                code <<= 1
            }
            throw DataInflateError.corrupt("bad code")
        }

        mutating func codes(_ lit: Huffman, _ dist: Huffman) throws {
            while true {
                var sym = try decode(lit)
                if sym < 256 {
                    guard out.count < limit else { throw DataInflateError.tooLarge }
                    out.append(UInt8(sym))
                } else if sym == 256 {
                    return
                } else {
                    sym -= 257
                    guard sym < 29 else { throw DataInflateError.corrupt("bad length") }
                    let len = State.lBase[sym] + (try bits(State.lExtra[sym]))
                    let ds = try decode(dist)
                    guard ds < 30 else { throw DataInflateError.corrupt("bad distance") }
                    let d = State.dBase[ds] + (try bits(State.dExtra[ds]))
                    guard d <= out.count else { throw DataInflateError.corrupt("distance too far") }
                    guard out.count + len <= limit else { throw DataInflateError.tooLarge }
                    let start = out.count - d
                    for k in 0..<len { out.append(out[start + k]) }
                }
            }
        }

        mutating func dynamicTables() throws -> (Huffman, Huffman) {
            let nlen = try bits(5) + 257
            let ndist = try bits(5) + 1
            let ncode = try bits(4) + 4
            guard nlen <= 286, ndist <= 30 else { throw DataInflateError.corrupt("bad counts") }
            let order = [16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15]
            var lengths = [Int](repeating: 0, count: 19)
            for i in 0..<ncode { lengths[order[i]] = try bits(3) }
            let lencode = Huffman(lengths: lengths)
            var all = [Int]()
            while all.count < nlen + ndist {
                let sym = try decode(lencode)
                if sym < 16 { all.append(sym); continue }
                var rep = 0, len = 0
                switch sym {
                case 16:
                    guard let p = all.last else { throw DataInflateError.corrupt("repeat with no length") }
                    len = p; rep = 3 + (try bits(2))
                case 17: rep = 3 + (try bits(3))
                default: rep = 11 + (try bits(7))
                }
                guard all.count + rep <= nlen + ndist else { throw DataInflateError.corrupt("too many lengths") }
                all.append(contentsOf: repeatElement(len, count: rep))
            }
            guard all[256] != 0 else { throw DataInflateError.corrupt("no end code") }
            return (Huffman(lengths: Array(all[0..<nlen])), Huffman(lengths: Array(all[nlen...])))
        }
    }
}

/// One central-directory entry of a zip archive.
public struct DataZipEntry: Equatable {
    public let name: String
    public let method: Int
    public let flags: Int
    public let crc: UInt32
    public let compressedSize: Int
    public let size: Int
    public let localHeaderOffset: Int
    public var isDirectory: Bool { name.hasSuffix("/") }
}

public enum DataZipError: Error, Equatable { case notZip(String), entry(String) }

/// Minimal zip reader (central directory, stored + deflate entries; no zip64, no encryption).
/// Kotlin source: java.util.zip.ZipFile / ZipInputStream as used by ExtensionPackage,
/// ThemeStore and NoteVaultImport.
public struct DataZipReader {
    public let bytes: [UInt8]
    public let entries: [DataZipEntry]
    public let comment: [UInt8]

    public init(_ data: Data) throws { try self.init(bytes: [UInt8](data)) }

    public init(bytes: [UInt8]) throws {
        self.bytes = bytes
        guard let eocd = DataZipReader.findEOCD(bytes) else { throw DataZipError.notZip("no end of central directory") }
        let count = Int(DataZipReader.u16(bytes, eocd + 10))
        let cdSize = Int(DataZipReader.u32(bytes, eocd + 12))
        let cdOff = Int(DataZipReader.u32(bytes, eocd + 16))
        let cLen = Int(DataZipReader.u16(bytes, eocd + 20))
        comment = Array(bytes[(eocd + 22)..<min(bytes.count, eocd + 22 + cLen)])
        guard cdOff + cdSize <= eocd else { throw DataZipError.notZip("central directory out of range") }
        var out: [DataZipEntry] = []
        var p = cdOff
        for _ in 0..<count {
            guard p + 46 <= bytes.count, DataZipReader.u32(bytes, p) == 0x02014b50 else {
                throw DataZipError.notZip("bad central directory")
            }
            let flags = Int(DataZipReader.u16(bytes, p + 8))
            let method = Int(DataZipReader.u16(bytes, p + 10))
            let crc = DataZipReader.u32(bytes, p + 16)
            let csize = Int(DataZipReader.u32(bytes, p + 20))
            let usize = Int(DataZipReader.u32(bytes, p + 24))
            let nlen = Int(DataZipReader.u16(bytes, p + 28))
            let xlen = Int(DataZipReader.u16(bytes, p + 30))
            let klen = Int(DataZipReader.u16(bytes, p + 32))
            let loc = Int(DataZipReader.u32(bytes, p + 42))
            guard p + 46 + nlen <= bytes.count else { throw DataZipError.notZip("bad central directory") }
            let name = String(decoding: bytes[(p + 46)..<(p + 46 + nlen)], as: UTF8.self)
            out.append(DataZipEntry(name: name, method: method, flags: flags, crc: crc, compressedSize: csize,
                                    size: usize, localHeaderOffset: loc))
            p += 46 + nlen + xlen + klen
        }
        entries = out
    }

    public func entry(_ name: String) -> DataZipEntry? { entries.first { $0.name == name } }

    /// Raw compressed bytes of an entry (after the local header).
    public func rawData(_ e: DataZipEntry) throws -> [UInt8] {
        let p = e.localHeaderOffset
        guard p + 30 <= bytes.count, DataZipReader.u32(bytes, p) == 0x04034b50 else {
            throw DataZipError.entry("bad local header for \(e.name)")
        }
        let nlen = Int(DataZipReader.u16(bytes, p + 26))
        let xlen = Int(DataZipReader.u16(bytes, p + 28))
        let start = p + 30 + nlen + xlen
        guard start + e.compressedSize <= bytes.count else { throw DataZipError.entry("truncated \(e.name)") }
        return Array(bytes[start..<(start + e.compressedSize)])
    }

    /// Decompressed bytes, CRC-checked. `limit` caps the inflated size.
    public func read(_ e: DataZipEntry, limit: Int = Int.max) throws -> [UInt8] {
        if (e.flags & 1) != 0 { throw DataZipError.entry("encrypted entry \(e.name)") }
        let raw = try rawData(e)
        let out: [UInt8]
        switch e.method {
        case 0:
            guard raw.count <= limit else { throw DataInflateError.tooLarge }
            out = raw
        case 8: out = try DataInflate.inflate(raw, limit: limit)
        default: throw DataZipError.entry("unsupported method \(e.method) for \(e.name)")
        }
        guard out.count == e.size else { throw DataZipError.entry("size mismatch for \(e.name)") }
        guard DataCRC32.checksum(out) == e.crc else { throw DataZipError.entry("CRC mismatch for \(e.name)") }
        return out
    }

    public static func findEOCD(_ b: [UInt8]) -> Int? {
        guard b.count >= 22 else { return nil }
        var i = b.count - 22
        let stop = max(0, b.count - 22 - 0xFFFF)
        while i >= stop {
            if b[i] == 0x50, b[i + 1] == 0x4b, b[i + 2] == 0x05, b[i + 3] == 0x06 { return i }
            i -= 1
        }
        return nil
    }
    static func u16(_ b: [UInt8], _ i: Int) -> UInt16 {
        guard i + 2 <= b.count else { return 0 }
        return UInt16(b[i]) | UInt16(b[i + 1]) << 8
    }
    static func u32(_ b: [UInt8], _ i: Int) -> UInt32 {
        guard i + 4 <= b.count else { return 0 }
        return UInt32(b[i]) | UInt32(b[i + 1]) << 8 | UInt32(b[i + 2]) << 16 | UInt32(b[i + 3]) << 24
    }
}

/// Deterministic stored (uncompressed) zip writer, byte-compatible with `NoteExport.zip`:
/// UTF-8 flag set, DOS time 0, DOS date 0x21 (1980-01-01), no extras.
/// Kotlin source: NoteExport.kt (`zip`).
public enum DataZipWriter {
    public static func stored(_ files: [(path: String, bytes: [UInt8])]) -> Data {
        var out = [UInt8]()
        var central = [UInt8]()
        func le16(_ v: Int, _ a: inout [UInt8]) { a.append(UInt8(v & 0xFF)); a.append(UInt8((v >> 8) & 0xFF)) }
        func le32(_ v: UInt32, _ a: inout [UInt8]) { for s in stride(from: 0, to: 32, by: 8) { a.append(UInt8((v >> UInt32(s)) & 0xFF)) } }
        for f in files {
            let name = Array(f.path.utf8)
            let crc = DataCRC32.checksum(f.bytes)
            let off = UInt32(out.count)
            le32(0x04034b50, &out); le16(20, &out); le16(0x0800, &out); le16(0, &out)
            le16(0, &out); le16(0x21, &out); le32(crc, &out)
            le32(UInt32(f.bytes.count), &out); le32(UInt32(f.bytes.count), &out)
            le16(name.count, &out); le16(0, &out)
            out += name
            out += f.bytes
            le32(0x02014b50, &central); le16(20, &central); le16(20, &central); le16(0x0800, &central); le16(0, &central)
            le16(0, &central); le16(0x21, &central); le32(crc, &central)
            le32(UInt32(f.bytes.count), &central); le32(UInt32(f.bytes.count), &central)
            le16(name.count, &central); le16(0, &central); le16(0, &central); le16(0, &central); le16(0, &central)
            le32(0, &central); le32(off, &central)
            central += name
        }
        let cdOff = UInt32(out.count)
        out += central
        le32(0x06054b50, &out); le16(0, &out); le16(0, &out)
        le16(files.count, &out); le16(files.count, &out)
        le32(UInt32(central.count), &out); le32(cdOff, &out); le16(0, &out)
        return Data(out)
    }
}

/// SHA-256 in pure Swift (CryptoKit is unavailable on Linux).
/// Kotlin source: java.security.MessageDigest("SHA-256") in ExtensionPackage.sha256Hex.
public enum DataSHA256 {
    private static let k: [UInt32] = [
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
    ]

    public static func hash(_ input: [UInt8]) -> [UInt8] {
        var h: [UInt32] = [0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19]
        var msg = input
        let bitLen = UInt64(input.count) * 8
        msg.append(0x80)
        while msg.count % 64 != 56 { msg.append(0) }
        for s in stride(from: 56, through: 0, by: -8) { msg.append(UInt8((bitLen >> UInt64(s)) & 0xFF)) }
        var w = [UInt32](repeating: 0, count: 64)
        for chunk in stride(from: 0, to: msg.count, by: 64) {
            for i in 0..<16 {
                let j = chunk + i * 4
                w[i] = UInt32(msg[j]) << 24 | UInt32(msg[j + 1]) << 16 | UInt32(msg[j + 2]) << 8 | UInt32(msg[j + 3])
            }
            for i in 16..<64 {
                let s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3)
                let s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10)
                w[i] = w[i - 16] &+ s0 &+ w[i - 7] &+ s1
            }
            var a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7]
            for i in 0..<64 {
                let s1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25)
                let ch = (e & f) ^ (~e & g)
                let t1 = hh &+ s1 &+ ch &+ k[i] &+ w[i]
                let s0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22)
                let maj = (a & b) ^ (a & c) ^ (b & c)
                let t2 = s0 &+ maj
                hh = g; g = f; f = e; e = d &+ t1; d = c; c = b; b = a; a = t1 &+ t2
            }
            h[0] = h[0] &+ a; h[1] = h[1] &+ b; h[2] = h[2] &+ c; h[3] = h[3] &+ d
            h[4] = h[4] &+ e; h[5] = h[5] &+ f; h[6] = h[6] &+ g; h[7] = h[7] &+ hh
        }
        var out = [UInt8]()
        for v in h { for s in stride(from: 24, through: 0, by: -8) { out.append(UInt8((v >> UInt32(s)) & 0xFF)) } }
        return out
    }
    public static func hex(_ input: [UInt8]) -> String { hash(input).map { String(format: "%02x", $0) }.joined() }
    private static func rotr(_ x: UInt32, _ n: UInt32) -> UInt32 { (x >> n) | (x << (32 - n)) }
}

/// `java.util.Random` (48-bit LCG), needed for WordOfDay's seeded pick and Fsrs fuzz parity.
/// Kotlin source: java.util.Random.
public struct DataJavaRandom {
    private var seed: Int64
    public init(seed: Int64) { self.seed = (seed ^ 0x5DEECE66D) & ((1 << 48) - 1) }
    public mutating func next(_ bits: Int) -> Int32 {
        seed = (seed &* 0x5DEECE66D &+ 0xB) & ((1 << 48) - 1)
        return Int32(truncatingIfNeeded: seed >> (48 - bits))
    }
    public mutating func nextInt(_ bound: Int) -> Int {
        precondition(bound > 0)
        let b = Int32(bound)
        if (b & -b) == b { return Int((Int64(b) &* Int64(next(31))) >> 31) }
        var bits: Int32, val: Int32
        repeat {
            bits = next(31)
            val = bits % b
        } while bits &- val &+ (b &- 1) < 0
        return Int(val)
    }
    public mutating func nextDouble() -> Double {
        let hi = Int64(next(26)), lo = Int64(next(27))
        return Double((hi << 27) + lo) * 0x1.0p-53
    }
}

/// Plain rectangle used by the data-layer layout maths (JotStripMath, LangTiles).
public struct DataRect: Equatable {
    public var left: Double, top: Double, right: Double, bottom: Double
    public init(_ left: Double, _ top: Double, _ right: Double, _ bottom: Double) {
        self.left = left; self.top = top; self.right = right; self.bottom = bottom
    }
    public var width: Double { right - left }
    public var height: Double { bottom - top }
    public var centerX: Double { (left + right) / 2 }
    public var centerY: Double { (top + bottom) / 2 }
    public func contains(_ x: Double, _ y: Double) -> Bool { x >= left && x < right && y >= top && y < bottom }
}

/// Small helpers shared by the data layer (Java/Kotlin semantics).
enum DataText {
    /// Kotlin `String.hashCode()` (UTF-16, 31 multiplier, Int32 wrap).
    static func javaHash(_ s: String) -> Int32 {
        var h: Int32 = 0
        for u in s.utf16 { h = h &* 31 &+ Int32(u) }
        return h
    }
    /// Collapse runs of whitespace to a single space and trim.
    static func collapse(_ s: String) -> String {
        s.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
    }
    static func regex(_ p: String, _ opts: NSRegularExpression.Options = []) -> NSRegularExpression {
        // Patterns are compile-time constants; a failure is a programming error.
        return try! NSRegularExpression(pattern: p, options: opts)
    }
    static func ns(_ s: String) -> NSString { s as NSString }
    static func all(_ re: NSRegularExpression, _ s: String) -> [NSTextCheckingResult] {
        re.matches(in: s, range: NSRange(location: 0, length: (s as NSString).length))
    }
    static func first(_ re: NSRegularExpression, _ s: String) -> NSTextCheckingResult? {
        re.firstMatch(in: s, range: NSRange(location: 0, length: (s as NSString).length))
    }
    static func matches(_ re: NSRegularExpression, _ s: String) -> Bool {
        guard let m = first(re, s) else { return false }
        return m.range.location == 0 && m.range.length == (s as NSString).length
    }
    static func contains(_ re: NSRegularExpression, _ s: String) -> Bool { first(re, s) != nil }
    static func group(_ m: NSTextCheckingResult, _ i: Int, _ s: String) -> String? {
        let r = m.range(at: i)
        guard r.location != NSNotFound else { return nil }
        return (s as NSString).substring(with: r)
    }
    static func replace(_ re: NSRegularExpression, _ s: String, _ with: String) -> String {
        re.stringByReplacingMatches(in: s, range: NSRange(location: 0, length: (s as NSString).length),
                                    withTemplate: NSRegularExpression.escapedTemplate(for: with))
    }
    static func replace(_ re: NSRegularExpression, _ s: String, _ fn: (NSTextCheckingResult) -> String) -> String {
        let ns = s as NSString
        var out = ""
        var last = 0
        for m in all(re, s) {
            out += ns.substring(with: NSRange(location: last, length: m.range.location - last))
            out += fn(m)
            last = m.range.location + m.range.length
        }
        out += ns.substring(from: last)
        return out
    }
    /// Kotlin `String.take(n)` counted in UTF-16 units.
    static func take(_ s: String, _ n: Int) -> String {
        let ns = s as NSString
        return ns.length <= n ? s : ns.substring(to: n)
    }
    static func len(_ s: String) -> Int { (s as NSString).length }
    /// Kotlin `CharSequence.split(Regex)`: every piece, empty ones included.
    static func split(_ re: NSRegularExpression, _ s: String) -> [String] {
        let ns = s as NSString
        var out: [String] = []
        var last = 0
        for m in all(re, s) where m.range.length > 0 {
            out.append(ns.substring(with: NSRange(location: last, length: m.range.location - last)))
            last = m.range.location + m.range.length
        }
        out.append(ns.substring(from: last))
        return out
    }
}
