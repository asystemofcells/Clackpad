import Foundation

/// Read-only access to the bundled assets. iOS bundles the Android app's own
/// `clackpad/app/src/main/assets/` files (ios/project.yml references them in place, no
/// copies), keeping their relative paths: `dict_full_en.txt`, `ngram_en.bin`, `defs/a.txt`,
/// `dicts/lang_es.json`, ... so there is one source of truth and no drift.
///
/// On iOS `Resources.shared` points at `Bundle.main.resourceURL`. Tests use
/// `Resources.forTests()`, which resolves the Android assets directory on disk.
public final class Resources {
    public let baseURL: URL
    public init(baseURL: URL) { self.baseURL = baseURL }

    public func url(_ path: String) -> URL { baseURL.appendingPathComponent(path) }
    public func exists(_ path: String) -> Bool { FileManager.default.fileExists(atPath: url(path).path) }
    public func data(_ path: String) -> Data? { try? Data(contentsOf: url(path), options: .mappedIfSafe) }
    public func text(_ path: String) -> String? { data(path).flatMap { String(data: $0, encoding: .utf8) } }

    nonisolated(unsafe) public static var shared = Resources(
        baseURL: Bundle.main.resourceURL ?? URL(fileURLWithPath: FileManager.default.currentDirectoryPath))

    /// For tests: the repo's `clackpad/app/src/main/assets`, found by walking up from `#filePath`.
    public static func forTests(file: String = #filePath) -> Resources {
        var url = URL(fileURLWithPath: file)
        while url.path != "/" {
            url.deleteLastPathComponent()
            let candidate = url.appendingPathComponent("clackpad/app/src/main/assets")
            if FileManager.default.fileExists(atPath: candidate.appendingPathComponent("dict_full_en.txt").path) {
                return Resources(baseURL: candidate)
            }
        }
        return Resources(baseURL: URL(fileURLWithPath: "clackpad/app/src/main/assets"))
    }
}
