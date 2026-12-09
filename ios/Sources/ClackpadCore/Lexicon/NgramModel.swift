import Foundation

/// The dictionary the n-gram model indexes into (`NgramLexicon`, NgramModel.kt).
/// `byteAt` is ASCII-lower-cased and SIGNED like a JVM `byte` (UTF-8 lead bytes are negative).
protocol NgramLexicon {
    var size: Int { get }
    var crc32: Int64 { get }
    func word(_ i: Int) -> String
    func length(_ i: Int) -> Int
    func byteAt(_ i: Int, _ k: Int) -> Int
}

/// `dict_full_en.txt` as bytes plus line bounds, split exactly like NativeSuggest.ensureLoaded
/// (LF separated, one trailing CR stripped, empty lines skipped). Port of `DictLexicon`.
public final class DictBytes: NgramLexicon {
    let d: [UInt8]
    let st: [Int]
    let en: [Int]
    public let size: Int
    public private(set) lazy var crc32: Int64 = Int64(CRC32.of(d))

    public init(_ data: [UInt8]) {
        d = data
        var s: [Int] = [], e: [Int] = []
        var i = 0
        let n = data.count
        while i < n {
            let a = i
            while i < n && data[i] != 0x0A { i += 1 }
            var b = i
            if b > a && data[b - 1] == 0x0D { b -= 1 }
            if b > a { s.append(a); e.append(b) }
            i += 1
        }
        st = s; en = e; size = s.count
    }

    public func word(_ i: Int) -> String { String(decoding: d[st[i]..<en[i]], as: UTF8.self) }
    public func length(_ i: Int) -> Int { en[i] - st[i] }
    public func byteAt(_ i: Int, _ k: Int) -> Int {
        let c = Int(Int8(bitPattern: d[st[i] + k]))
        return (c >= 65 && c <= 90) ? c + 32 : c
    }
    /// Raw byte, ASCII-lower-cased, unsigned (NativeSuggest.matches).
    @inline(__always) func lowerByte(_ pos: Int) -> UInt8 {
        let c = d[pos]
        return (c >= 65 && c <= 90) ? c + 32 : c
    }
}

/// CRC-32 (IEEE, as java.util.zip.CRC32).
enum CRC32 {
    nonisolated(unsafe) private static var table: [UInt32] = {
        (0..<256).map { n -> UInt32 in
            var c = UInt32(n)
            for _ in 0..<8 { c = (c & 1) != 0 ? 0xEDB88320 ^ (c >> 1) : c >> 1 }
            return c
        }
    }()
    static func of(_ bytes: [UInt8]) -> UInt32 {
        let t = table
        var c: UInt32 = 0xFFFFFFFF
        for b in bytes { c = t[Int((c ^ UInt32(b)) & 0xFF)] ^ (c >> 8) }
        return c ^ 0xFFFFFFFF
    }
}

/// The word n-gram model (`NgramModel.kt`, round 19): a reader of `assets/ngram_en.bin`
/// (format "CKNG" v1, see that file) with Katz-style backoff ranking of next words and
/// prefix completions. Ids are unigram ranks; `bos`, `comma`, `num`, `unk` are pseudo ids.
public final class NgramModel {
    private final class Order {
        let keys: [Int64]; let off: [Int]; let bowOff: Int; let wsOff: Int; let qOff: Int
        init(keys: [Int64], off: [Int], bowOff: Int, wsOff: Int, qOff: Int) {
            self.keys = keys; self.off = off; self.bowOff = bowOff; self.wsOff = wsOff; self.qOff = qOff
        }
    }

    private let buf: [UInt8]
    private let lex: NgramLexicon
    private let m: Int
    private let q1Off: Int
    private let dictIdx: [Int]
    private let extras: [String]
    private let caseKinds: [Int8]
    private let orders: [Order?]

    public var wordCount: Int { m }
    public var bos: Int { m }
    public var comma: Int { m + 1 }
    public var num: Int { m + 2 }
    public var unk: Int { m + 3 }

    private var bucketStart = [Int](repeating: 0, count: 28)
    private var bucketIds: [Int]
    private var tailStart = [Int](repeating: 0, count: 28)
    private var tailIdx: [Int] = []
    private var table = [Int](repeating: 0, count: 1 << 17)
    private var aId = -1
    private var iId = -1
    private var poolStamp: [Int]
    private var slot2: [Int]
    private var slot3: [Int]
    private var slot4: [Int]
    private var gen = 0
    private let lock = NSLock()

    private init(buf: [UInt8], lex: NgramLexicon, m: Int, q1Off: Int, dictIdx: [Int], extras: [String], caseKinds: [Int8], orders: [Order?]) {
        self.buf = buf; self.lex = lex; self.m = m; self.q1Off = q1Off; self.dictIdx = dictIdx
        self.extras = extras; self.caseKinds = caseKinds; self.orders = orders
        bucketIds = [Int](repeating: 0, count: m)
        poolStamp = [Int](repeating: 0, count: m)
        slot2 = [Int](repeating: 0, count: m)
        slot3 = [Int](repeating: 0, count: m)
        slot4 = [Int](repeating: 0, count: m)
        var inModel = [Bool](repeating: false, count: lex.size)
        for id in 0..<m {
            let d = dictIdx[id]
            if d < lex.size {
                inModel[d] = true
                insert(hashDict(d), id)
            } else {
                let w = extras[d - lex.size]
                if w == "a" { aId = id } else if w == "i" { iId = id }
            }
        }
        var cnt = [Int](repeating: 0, count: 28)
        for id in 0..<m {
            let d = dictIdx[id]
            if d < lex.size { cnt[cls(lex.byteAt(d, 0))] += 1 }
        }
        var acc = 0
        for c in 0..<27 { bucketStart[c] = acc; acc += cnt[c] }
        bucketStart[27] = acc
        var fill = bucketStart
        for id in 0..<m {
            let d = dictIdx[id]
            if d < lex.size {
                let c = cls(lex.byteAt(d, 0))
                bucketIds[fill[c]] = id
                fill[c] += 1
            }
        }
        var tcnt = [Int](repeating: 0, count: 28)
        for d in 0..<lex.size where !inModel[d] { tcnt[cls(lex.byteAt(d, 0))] += 1 }
        acc = 0
        for c in 0..<27 { tailStart[c] = acc; acc += tcnt[c] }
        tailStart[27] = acc
        tailIdx = [Int](repeating: 0, count: acc)
        var tfill = tailStart
        for d in 0..<lex.size where !inModel[d] {
            let c = cls(lex.byteAt(d, 0))
            tailIdx[tfill[c]] = d
            tfill[c] += 1
        }
    }

    private func cls(_ b: Int) -> Int { (b >= 97 && b <= 122) ? b - 97 : 26 }

    private static let FNV: Int32 = -0x7ee3623b

    private func hashDict(_ d: Int) -> Int32 {
        var h = NgramModel.FNV
        for k in 0..<lex.length(d) { h = (h ^ Int32(truncatingIfNeeded: lex.byteAt(d, k))) &* 16777619 }
        return h
    }

    private func slotOf(_ h: Int32) -> Int {
        let u = UInt32(bitPattern: h)
        return Int((u ^ (u >> 15)) & UInt32(table.count - 1))
    }

    private func insert(_ h: Int32, _ id: Int) {
        var p = slotOf(h)
        while table[p] != 0 { p = (p + 1) & (table.count - 1) }
        table[p] = id + 1
    }

    private func lookup(_ t: [UInt8], _ n: Int) -> Int {
        if n == 1 {
            if t[0] == 0x61 { return aId >= 0 ? aId : unk }
            if t[0] == 0x69 { return iId >= 0 ? iId : unk }
        }
        var h = NgramModel.FNV
        for k in 0..<n { h = (h ^ Int32(t[k])) &* 16777619 }
        var p = slotOf(h)
        while true {
            let v = table[p]
            if v == 0 { return unk }
            let id = v - 1
            let d = dictIdx[id]
            if d < lex.size && lex.length(d) == n {
                var same = true
                for k in 0..<n where lex.byteAt(d, k) != Int(t[k]) { same = false; break }
                if same { return id }
            }
            p = (p + 1) & (table.count - 1)
        }
    }

    @inline(__always) private func u8(_ o: Int) -> Int { Int(buf[o]) }
    @inline(__always) private func u16(_ o: Int) -> Int { u8(o) | (u8(o + 1) << 8) }
    private func q1(_ id: Int) -> Int { u8(q1Off + id) }

    public func word(_ id: Int) -> String {
        let d = dictIdx[id]
        return d < lex.size ? lex.word(d) : extras[d - lex.size]
    }

    public func caseKind(_ id: Int) -> Int { Int(caseKinds[id]) }

    /// The text of a `rank` result: a model id (>= 0) or a dictionary tail word (-(d+1)).
    public func text(_ code: Int) -> String { code >= 0 ? word(code) : lex.word(-(code + 1)) }

    private func find(_ o: Order, _ key: Int64) -> Int {
        var lo = 0, hi = o.keys.count - 1
        while lo <= hi {
            let mid = (lo + hi) >> 1
            let k = o.keys[mid]
            if k < key { lo = mid + 1 } else if k > key { hi = mid - 1 } else { return mid }
        }
        return -1
    }

    /// The last (up to) three context events of `before` (words, `num`, `comma`, `bos`).
    public func contextOf(_ before: String, atFieldStart: Bool) -> [Int] {
        let s = Array(before.utf16)
        let n = s.count
        var ev = [Int]()
        ev.reserveCapacity(16)
        if atFieldStart { ev.append(bos) }
        var tok = [UInt8](repeating: 0, count: 64)
        var i = 0
        @inline(__always) func fold(_ c: UInt16) -> UInt16 { (c == 0x2019 || c == 0x2018) ? 0x27 : c }
        @inline(__always) func isL(_ c: UInt16) -> Bool { (c >= 97 && c <= 122) || (c >= 65 && c <= 90) }
        @inline(__always) func isD(_ c: UInt16) -> Bool { c >= 48 && c <= 57 }
        while i < n {
            let c = fold(s[i])
            if isL(c) {
                var j = i
                var len = 0
                while j < n {
                    let ch = fold(s[j])
                    if isL(ch) {
                        if len < 63 { tok[len] = UInt8(ch | 0x20) }
                        len += 1; j += 1
                    } else if ch == 0x27 && j + 1 < n && isL(fold(s[j + 1])) {
                        if len < 63 { tok[len] = 0x27 }
                        len += 1; j += 1
                    } else { break }
                }
                ev.append(len > 63 ? unk : lookup(tok, len))
                i = j
            } else if isD(c) {
                var j = i
                while j < n && isD(s[j]) { j += 1 }
                while j + 1 < n && (s[j] == 0x2E || s[j] == 0x2C) && isD(s[j + 1]) {
                    j += 1
                    while j < n && isD(s[j]) { j += 1 }
                }
                ev.append(num)
                i = j
            } else if c == 0x2E || c == 0x21 || c == 0x3F {
                while i + 1 < n && (s[i + 1] == 0x2E || s[i + 1] == 0x21 || s[i + 1] == 0x3F) { i += 1 }
                var k = i + 1
                if k < n { let f = fold(s[k]); if f == 0x22 || f == 0x27 || f == 0x29 || f == 0x5D { k += 1 } }
                if k < n && (ev.isEmpty || ev[ev.count - 1] != bos) { ev.append(bos) }
                i += 1
            } else if c == 0x2C {
                ev.append(comma)
                i += 1
            } else if c == 0x0A || c == 0x0D {
                if ev.isEmpty || ev[ev.count - 1] != bos { ev.append(bos) }
                i += 1
            } else {
                i += 1
            }
        }
        let ne = ev.count
        var take = 0
        var k = ne - 1
        while k >= 0 && take < 3 {
            let t = ev[k]
            if t == unk { break }
            take += 1
            if t == bos { break }
            k -= 1
        }
        return Array(ev[(ne - take)..<ne])
    }

    /// Up to `maxOut` codes for what follows `ctx`, restricted to words strictly longer than and
    /// starting with the lower-case ASCII `prefix` ("" = next word). Codes >= 0 are model ids,
    /// negative codes are dictionary words outside the model (only with a prefix).
    public func rank(_ ctx: [Int], _ prefix: String, _ maxOut: Int) -> [Int] {
        lock.lock(); defer { lock.unlock() }
        if maxOut <= 0 { return [] }
        for ch in prefix.utf16 where ch > 127 { return [] }
        gen += 1
        if gen == 0x7FFFFF {
            for i in 0..<m { poolStamp[i] = 0; slot2[i] = 0; slot3[i] = 0; slot4[i] = 0 }
            gen = 1
        }
        let g = gen
        let len = ctx.count
        let o2 = orders[2], o3 = orders[3], o4 = orders[4]
        let i2 = (len >= 1 && o2 != nil) ? find(o2!, Int64(ctx[len - 1])) : -1
        let i3 = (len >= 2 && o3 != nil) ? find(o3!, (Int64(ctx[len - 2]) << 16) | Int64(ctx[len - 1])) : -1
        let i4 = (len >= 3 && o4 != nil) ? find(o4!, (Int64(ctx[len - 3]) << 32) | (Int64(ctx[len - 2]) << 16) | Int64(ctx[len - 1])) : -1
        let pb = Array(prefix.utf8)
        let pn = pb.count

        var pool = [Int]()
        pool.reserveCapacity(256)
        func add(_ w: Int) {
            if poolStamp[w] == g { return }
            poolStamp[w] = g
            pool.append(w)
        }
        func load(_ o: Order, _ i: Int, _ which: Int, _ cap: Int) {
            let a = o.off[i], b = o.off[i + 1]
            for e in a..<b {
                let w = u16(o.wsOff + 2 * e)
                let v = (g << 8) | u8(o.qOff + e)
                switch which { case 2: slot2[w] = v; case 3: slot3[w] = v; default: slot4[w] = v }
                if e - a < cap && (pn == 0 || matches(w, pb, pn)) { add(w) }
            }
        }
        if i4 >= 0 { load(o4!, i4, 4, Int.max) }
        if i3 >= 0 { load(o3!, i3, 3, Int.max) }
        if i2 >= 0 { load(o2!, i2, 2, pn == 0 ? NgramModel.REST_BIGRAM : Int.max) }
        if pn == 0 {
            for w in 0..<min(NgramModel.REST_POOL, m) { add(w) }
        } else {
            let c = cls(Int(pb[0]))
            var found = 0
            var p = bucketStart[c]
            let end = bucketStart[c + 1]
            while p < end && found < NgramModel.SCAN_MATCHES {
                let w = bucketIds[p]; p += 1
                if matches(w, pb, pn) { found += 1; add(w) }
            }
        }

        var floor2 = Int.max
        if i2 >= 0, let o2, o2.off[i2 + 1] - o2.off[i2] >= NgramModel.RICH_MIN { floor2 = -u8(o2.qOff + o2.off[i2 + 1] - 1) - 1 }

        var keys = [Int64](repeating: 0, count: pool.count)
        for k in 0..<pool.count {
            let w = pool[k]
            var s = -q1(w)
            if i2 >= 0 { let v = slot2[w]; s = (v >> 8) == g ? -(v & 0xFF) : min(bow(o2!, i2) + s, floor2) }
            if i3 >= 0 { let v = slot3[w]; s = (v >> 8) == g ? -(v & 0xFF) : bow(o3!, i3) + s }
            if i4 >= 0 { let v = slot4[w]; s = (v >> 8) == g ? -(v & 0xFF) : bow(o4!, i4) + s }
            keys[k] = (Int64(-s + 4096) << 20) | Int64(w)
        }
        keys.sort()
        let prev = len > 0 ? ctx[len - 1] : -1
        var out = [Int]()
        out.reserveCapacity(maxOut)
        for key in keys {
            if out.count >= maxOut { break }
            let w = Int(key & 0xFFFFF)
            if w == prev && !(i2 >= 0 && (slot2[w] >> 8) == g && (slot2[w] & 0xFF) <= NgramModel.REPEAT_MAX_Q) { continue }
            out.append(w)
        }
        if pn > 0 && out.count < maxOut {
            let c = cls(Int(pb[0]))
            var p = tailStart[c]
            let end = tailStart[c + 1]
            var taken = 0
            while p < end && out.count < maxOut && taken < NgramModel.TAIL_MATCHES {
                let d = tailIdx[p]; p += 1
                if lex.length(d) > pn && dictMatches(d, pb, pn) { out.append(-(d + 1)); taken += 1 }
            }
        }
        return out
    }

    private func bow(_ o: Order, _ i: Int) -> Int { Int(Int8(bitPattern: buf[o.bowOff + i])) }

    private func matches(_ w: Int, _ pb: [UInt8], _ pn: Int) -> Bool {
        let d = dictIdx[w]
        if d >= lex.size { return false }
        return lex.length(d) > pn && dictMatches(d, pb, pn)
    }

    private func dictMatches(_ d: Int, _ pb: [UInt8], _ pn: Int) -> Bool {
        for k in 0..<pn where lex.byteAt(d, k) != Int(pb[k]) { return false }
        return true
    }

    /// Whether any order holds `ctx` as a context.
    public func knows(_ ctx: [Int]) -> Bool {
        let len = ctx.count
        if len >= 1, let o2 = orders[2], find(o2, Int64(ctx[len - 1])) >= 0 { return true }
        if len >= 2, let o3 = orders[3], find(o3, (Int64(ctx[len - 2]) << 16) | Int64(ctx[len - 1])) >= 0 { return true }
        if len >= 3, let o4 = orders[4],
           find(o4, (Int64(ctx[len - 3]) << 32) | (Int64(ctx[len - 2]) << 16) | Int64(ctx[len - 1])) >= 0 { return true }
        return false
    }

    /// Whether the bigram table lists `w` after `prevId`.
    public func hasBigram(_ prevId: Int, _ w: Int) -> Bool {
        guard let o = orders[2] else { return false }
        let i = find(o, Int64(prevId))
        if i < 0 { return false }
        for e in o.off[i]..<o.off[i + 1] where u16(o.wsOff + 2 * e) == w { return true }
        return false
    }

    /// The model id of a lower-case ASCII word, or -1.
    public func idOf(_ word: String) -> Int {
        let u = Array(word.utf16)
        if u.count > 63 || u.contains(where: { $0 > 127 }) { return -1 }
        let b = u.map { UInt8($0) }
        let id = lookup(b, b.count)
        return id == unk ? -1 : id
    }

    static let REST_BIGRAM = 64
    static let REST_POOL = 32
    static let SCAN_MATCHES = 24
    static let TAIL_MATCHES = 12
    static let RICH_MIN = 8
    static let REPEAT_MAX_Q = 60
    static let VERSION = 1
    private static let KEY_BYTES = [0, 0, 2, 4, 6]
    private static let CNT_BYTES = [0, 0, 2, 1, 1]

    struct ParseError: Error { let what: String }

    /// Parse the asset against `lex`; nil when it is malformed or built for another dictionary.
    static func parse(_ bytes: [UInt8], _ lex: NgramLexicon) -> NgramModel? { try? parseOrThrow(bytes, lex) }

    /// Parse against the shipped dictionary bytes.
    public static func parse(_ bytes: [UInt8], dictionary: DictBytes) -> NgramModel? { parse(bytes, dictionary as NgramLexicon) }

    private static func parseOrThrow(_ b: [UInt8], _ lex: NgramLexicon) throws -> NgramModel {
        func req(_ c: Bool, _ w: String) throws { if !c { throw ParseError(what: w) } }
        func u8(_ o: Int) throws -> Int { try req(o >= 0 && o < b.count, "eof"); return Int(b[o]) }
        func u16(_ o: Int) throws -> Int { try u8(o) | (try u8(o + 1) << 8) }
        func u32(_ o: Int) throws -> Int64 { Int64(try u16(o)) | (Int64(try u16(o + 2)) << 16) }
        try req(b.count > 64 && b[0] == 0x43 && b[1] == 0x4B && b[2] == 0x4E && b[3] == 0x47, "magic")
        try req(try u16(4) == VERSION, "version")
        let m = Int(try u32(8))
        try req(m >= 1 && m <= 65000, "word count")
        try req(Int(try u32(12)) == lex.size, "dictionary size")
        try req(try u32(16) == lex.crc32, "dictionary checksum")
        let nExtras = Int(try u32(20))
        let nCase = Int(try u32(24))
        let nCtx = [0, 0, Int(try u32(28)), Int(try u32(36)), Int(try u32(44))]
        let nEnt = [0, 0, Int(try u32(32)), Int(try u32(40)), Int(try u32(48))]
        var pos = 64
        let q1Off = pos
        pos += m
        try req(pos + 3 * m <= b.count, "eof")
        var dictIdx = [Int](repeating: 0, count: m)
        for i in 0..<m { dictIdx[i] = Int(b[pos]) | (Int(b[pos + 1]) << 8) | (Int(b[pos + 2]) << 16); pos += 3 }
        var extras: [String] = []
        for _ in 0..<nExtras {
            let n = try u8(pos)
            try req(pos + 1 + n <= b.count, "eof")
            extras.append(String(decoding: b[(pos + 1)..<(pos + 1 + n)], as: UTF8.self))
            pos += 1 + n
        }
        for i in 0..<m { try req(dictIdx[i] < lex.size + nExtras, "word map") }
        var caseKinds = [Int8](repeating: 0, count: m)
        for _ in 0..<nCase {
            let id = try u16(pos)
            try req(id < m, "case id")
            caseKinds[id] = Int8(bitPattern: UInt8(try u8(pos + 2)))
            pos += 3
        }
        var orders: [Order?] = [nil, nil, nil, nil, nil]
        for n in 2...4 {
            let nc = nCtx[n], ne = nEnt[n], kb = KEY_BYTES[n]
            try req(nc >= 0 && ne >= 0 && pos + nc * kb <= b.count, "eof")
            var keys = [Int64](repeating: 0, count: nc)
            for i in 0..<nc {
                var v: Int64 = 0
                for s in 0..<kb { v |= Int64(b[pos + i * kb + s]) << (8 * Int64(s)) }
                keys[i] = v
            }
            pos += nc * kb
            let cb = CNT_BYTES[n]
            try req(pos + nc * cb <= b.count, "eof")
            var off = [Int](repeating: 0, count: nc + 1)
            for i in 0..<nc { off[i + 1] = off[i] + (cb == 2 ? (Int(b[pos + 2 * i]) | (Int(b[pos + 2 * i + 1]) << 8)) : Int(b[pos + i])) }
            pos += nc * cb
            try req(off[nc] == ne, "entry count")
            let bowOff = pos
            pos += nc
            let wsOff = pos
            pos += 2 * ne
            let qOff = pos
            pos += ne
            try req(pos <= b.count, "eof")
            orders[n] = Order(keys: keys, off: off, bowOff: bowOff, wsOff: wsOff, qOff: qOff)
        }
        try req(pos == b.count, "trailing bytes")
        return NgramModel(buf: b, lex: lex, m: m, q1Off: q1Off, dictIdx: dictIdx, extras: extras, caseKinds: caseKinds, orders: orders)
    }
}
