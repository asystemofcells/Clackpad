import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Bytes for `.fileExporter` (Android: ACTION_CREATE_DOCUMENT + write). Any content type.
struct BinaryFileDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.data] }
    static var writableContentTypes: [UTType] { [.data, .zip, .json, .commaSeparatedText, .plainText, NoteFiles.markdown] }
    var data: Data
    init(data: Data) { self.data = data }
    init(configuration: ReadConfiguration) throws { data = configuration.file.regularFileContents ?? Data() }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: data) }
}

/// A file handed to the share sheet.
struct SharedFile: Identifiable {
    let id = UUID()
    let url: URL
}

/// UIActivityViewController (Android: ACTION_SEND through the chooser).
struct ActivityShareSheet: UIViewControllerRepresentable {
    let items: [Any]
    var subject: String? = nil
    func makeUIViewController(context: Context) -> UIActivityViewController {
        let vc = UIActivityViewController(activityItems: items, applicationActivities: nil)
        if let subject { vc.setValue(subject, forKey: "subject") }
        return vc
    }
    func updateUIViewController(_ vc: UIActivityViewController, context: Context) {}
}

/// Share copies of private data live in `tmp/exports/` and are deleted when an hour old (AnalyticsActivity.purgeOldExports).
enum SectionsExports {
    static var folder: URL { FileManager.default.temporaryDirectory.appendingPathComponent("exports", isDirectory: true) }

    static func temporaryFile(named name: String, data: Data) -> URL? {
        purgeOld()
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let url = folder.appendingPathComponent(name)
        do { try data.write(to: url, options: [.atomic, .completeFileProtection]); return url } catch { return nil }
    }

    static func purgeOld(maxAge: TimeInterval = 3600) {
        let fm = FileManager.default
        guard let items = try? fm.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.contentModificationDateKey]) else { return }
        for u in items {
            let d = (try? u.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? .distantPast
            if Date().timeIntervalSince(d) > maxAge { try? fm.removeItem(at: u) }
        }
    }
}

/// Reads a user-picked file under its security scope, at most `limit` bytes (+1 so an oversize file is detectable).
enum ScopedFile {
    static func read(_ url: URL, limit: Int) -> Data? {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard let h = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? h.close() }
        return try? h.read(upToCount: limit + 1) ?? Data()
    }

    static func write(_ data: Data, to url: URL) -> Bool {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        var err: NSError?
        var ok = false
        NSFileCoordinator().coordinate(writingItemAt: url, options: .forReplacing, error: &err) { u in
            ok = (try? data.write(to: u, options: .atomic)) != nil
        }
        return ok && err == nil
    }
}
