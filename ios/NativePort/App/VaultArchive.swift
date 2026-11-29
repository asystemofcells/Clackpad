import Foundation
import zlib

// Jotpad exchanges ZIP files without extracting entries to the filesystem.
enum VaultArchive {
    struct Entry {
        let path: String
        let contents: Data
    }

    static let fileLimit = 2 * 1_024 * 1_024
    static let totalLimit = 64 * 1_024 * 1_024
    static let entryLimit = 5_000

    enum Failure: LocalizedError {
        case invalid, limits, unsupported
        var errorDescription: String? {
            switch self {
            case .invalid: return "This ZIP archive is damaged or contains an invalid entry."
            case .limits: return "The vault exceeds 5,000 files, 2 MB per note, or 64 MB total."
            case .unsupported: return "Use a ZIP archive with stored or deflated entries and no password."
            }
        }
    }

    static func decode(_ archive: Data, including: (String) -> Bool = isNotePath,
                       maximumEntries: Int = entryLimit, maximumEntryBytes: Int = fileLimit) throws -> [Entry] {
        guard archive.count <= totalLimit + 4 * 1_024 * 1_024 else { throw Failure.limits }
        guard archive.count >= 22 else { throw Failure.invalid }
        let end = stride(from: archive.count - 22, through: max(0, archive.count - 65_557), by: -1)
            .first { archive.word(at: $0) == 0x06054b50 && $0 + 22 + archive.half(at: $0 + 20) == archive.count }
        guard let end else { throw Failure.invalid }
        let count = archive.half(at: end + 10)
        let directory = archive.word(at: end + 16)
        let directorySize = archive.word(at: end + 12)
        guard count <= maximumEntries else { throw Failure.limits }
        guard archive.half(at: end + 4) == 0, archive.half(at: end + 6) == 0,
              archive.half(at: end + 8) == count, directory + directorySize == end else { throw Failure.unsupported }

        var cursor = directory
        var result: [Entry] = []
        var seen = Set<String>()
        var total = 0
        for _ in 0..<count {
            guard cursor + 46 <= end, archive.word(at: cursor) == 0x02014b50 else { throw Failure.invalid }
            let flags = archive.half(at: cursor + 8)
            let method = archive.half(at: cursor + 10)
            let crc = archive.word(at: cursor + 16)
            let packed = archive.word(at: cursor + 20)
            let unpacked = archive.word(at: cursor + 24)
            let nameLength = archive.half(at: cursor + 28)
            let extraLength = archive.half(at: cursor + 30)
            let commentLength = archive.half(at: cursor + 32)
            let mode = archive.word(at: cursor + 38) >> 16 & 0xf000
            let header = archive.word(at: cursor + 42)
            cursor += 46
            guard cursor + nameLength + extraLength + commentLength <= end,
                  let name = String(data: archive.subdata(in: cursor..<(cursor + nameLength)), encoding: .utf8) else {
                throw Failure.invalid
            }
            cursor += nameLength + extraLength + commentLength
            guard including(name), mode != 0xa000 else { continue }
            guard seen.insert(name.lowercased()).inserted else { throw Failure.invalid }
            guard unpacked <= maximumEntryBytes, unpacked <= totalLimit - total else { throw Failure.limits }
            guard flags & 1 == 0, method == 0 || method == 8 else { throw Failure.unsupported }
            guard header + 30 <= directory, archive.word(at: header) == 0x04034b50,
                  archive.half(at: header + 6) == flags, archive.half(at: header + 8) == method else { throw Failure.invalid }
            let localNameLength = archive.half(at: header + 26)
            let start = header + 30 + localNameLength + archive.half(at: header + 28)
            guard start + packed <= directory,
                  String(data: archive.subdata(in: (header + 30)..<(header + 30 + localNameLength)), encoding: .utf8) == name else {
                throw Failure.invalid
            }
            let bytes = archive.subdata(in: start..<(start + packed))
            let decoded = method == 0 ? bytes : try inflate(bytes, count: unpacked)
            guard decoded.count == unpacked, checksum(decoded) == crc else { throw Failure.invalid }
            result.append(Entry(path: name, contents: decoded))
            total += unpacked
        }
        guard cursor == end else { throw Failure.invalid }
        return result
    }

    static func encode(_ entries: [Entry]) throws -> Data {
        guard entries.count <= entryLimit else { throw Failure.limits }
        var archive = Data()
        var directory = Data()
        var total = 0
        var seen = Set<String>()
        for entry in entries {
            let name = Data(entry.path.utf8)
            let size = entry.contents.count
            guard name.count <= 1_024, size <= fileLimit, size <= totalLimit - total else { throw Failure.limits }
            guard seen.insert(entry.path.lowercased()).inserted else { throw Failure.invalid }
            total += size
            let crc = checksum(entry.contents)
            let offset = archive.count
            archive.addWord(0x04034b50)
            archive.addHalf(20)
            archive.addHalf(0x0800)
            archive.addHalf(0)
            archive.addHalf(0)
            archive.addHalf(33)
            archive.addWord(crc)
            archive.addWord(size)
            archive.addWord(size)
            archive.addHalf(name.count)
            archive.addHalf(0)
            archive.append(name)
            archive.append(entry.contents)
            directory.addWord(0x02014b50)
            directory.addHalf(20)
            directory.addHalf(20)
            directory.addHalf(0x0800)
            directory.addHalf(0)
            directory.addHalf(0)
            directory.addHalf(33)
            directory.addWord(crc)
            directory.addWord(size)
            directory.addWord(size)
            directory.addHalf(name.count)
            directory.addHalf(0)
            directory.addHalf(0)
            directory.addHalf(0)
            directory.addHalf(0)
            directory.addWord(0)
            directory.addWord(offset)
            directory.append(name)
        }
        let start = archive.count
        archive.append(directory)
        archive.addWord(0x06054b50)
        archive.addHalf(0)
        archive.addHalf(0)
        archive.addHalf(entries.count)
        archive.addHalf(entries.count)
        archive.addWord(directory.count)
        archive.addWord(start)
        archive.addHalf(0)
        return archive
    }

    static func isNotePath(_ path: String) -> Bool {
        guard path.utf8.count <= 1_024, !path.contains("\\"), !path.contains(":"),
              !path.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains),
              path.split(separator: "/", omittingEmptySubsequences: false).allSatisfy({
                  !$0.isEmpty && !$0.hasPrefix(".")
              }) else { return false }
        return ["md", "markdown", "txt"].contains((path as NSString).pathExtension.lowercased())
    }

    private static func checksum(_ data: Data) -> Int {
        data.withUnsafeBytes { Int(crc32(0, $0.bindMemory(to: UInt8.self).baseAddress, uInt(data.count))) }
    }

    private static func inflate(_ data: Data, count: Int) throws -> Data {
        var stream = z_stream()
        guard inflateInit2_(&stream, -MAX_WBITS, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size)) == Z_OK else {
            throw Failure.invalid
        }
        defer { inflateEnd(&stream) }

        var output = Data(count: max(1, count))
        let capacity = output.count
        let status = output.withUnsafeMutableBytes { destination in
            data.withUnsafeBytes { input in
                stream.next_in = UnsafeMutablePointer(mutating: input.bindMemory(to: UInt8.self).baseAddress)
                stream.avail_in = uInt(data.count)
                stream.next_out = destination.bindMemory(to: UInt8.self).baseAddress
                stream.avail_out = uInt(capacity)
                return zlib.inflate(&stream, Z_FINISH)
            }
        }
        guard status == Z_STREAM_END, stream.total_out == count, stream.total_in == data.count else {
            throw Failure.invalid
        }
        return count == 0 ? Data() : output
    }
}

private extension Data {
    func half(at offset: Int) -> Int { Int(self[offset]) | Int(self[offset + 1]) << 8 }
    func word(at offset: Int) -> Int { half(at: offset) | half(at: offset + 2) << 16 }
    mutating func addHalf(_ value: Int) {
        append(UInt8(truncatingIfNeeded: value))
        append(UInt8(truncatingIfNeeded: value >> 8))
    }
    mutating func addWord(_ value: Int) {
        addHalf(value)
        addHalf(value >> 16)
    }
}
