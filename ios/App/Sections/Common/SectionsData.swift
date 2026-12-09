import SwiftUI
import UniformTypeIdentifiers
import ClackpadCore

// The one seam between the app's sections and the data agent's ClackpadCore stores.
// Every section view goes through `SectionsData` (and `NoteFiles`) so a change in a store's API
// is a change in this folder only. Notes calls the real NoteStore/NoteGraph/NoteExport API;
// the Dictionary/Analytics/Extensions calls live in SectionsBackend.swift.

/// Notes export flavours. Kotlin source: NotesActivity.kt (export dialog: Obsidian / Logseq / Markdown).
enum NotesExportFormat: String, CaseIterable {
    case obsidian, logseq, markdown
    var label: String {
        switch self {
        case .obsidian: return "Obsidian vault (with canvas)"
        case .logseq: return "Logseq graph"
        case .markdown: return "Plain Markdown"
        }
    }
    var zipName: String { NoteExportIo.zipName(core) }
    var core: NoteExport.Format {
        switch self { case .obsidian: return .obsidian; case .logseq: return .logseq; case .markdown: return .markdown }
    }
}

/// What the notes graph screen needs: the drawable model plus what each node opens.
struct NotesGraphBundle {
    enum Kind { case note(String), stub(String), tag(String) }
    let model: WordGraphModel
    let labelForNote: [String: String]
    let kinds: [Int: Kind]
}

/// Section data access. Kotlin sources: the activities' direct calls into NoteStore, Wordbook, AnalyticsStore, ExtensionStore.
enum SectionsData {
    private static var notes: NoteStore { NoteStore.shared }

    // MARK: notes

    static func notesList() -> [Note] { notes.list() }
    static var notesChangeStamp: Int64 { notes.changeStamp }
    static func noteSearch(_ query: String, in all: [Note]) -> [Note] {
        query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? all : notes.search(query, notes: all)
    }
    static func noteGet(_ id: String) -> Note? { notes.get(id) }
    @discardableResult
    static func noteCreate(_ body: String, meta: [String: String] = [:]) -> Note? { (try? notes.create(body, meta: meta)) ?? nil }
    static func noteUpdate(_ id: String, body: String, meta: [String: String]? = nil) -> Note? {
        (try? notes.update(id, body: body, meta: meta)) ?? nil
    }
    @discardableResult static func noteDelete(_ id: String) -> Note? { notes.delete(id) }
    @discardableResult static func noteRestore(_ n: Note) -> Note? { notes.restore(n) }
    static func notePeekTrash(_ id: String) -> Note? { notes.peekTrash(id) }
    static func noteGroups(_ list: [Note]) -> [NoteDays.Group] { NoteDays.group(list) }
    static func noteStamp(_ ms: Int64) -> String { NoteDays.stamp(ms) }
    static func resolveNoteTitle(_ title: String) -> Note? { NoteIndex(notes.list()).resolve(title) }
    static func noteIndex() -> NoteIndex { NoteIndex(notes.list()) }
    static func loadCanvas() -> CanvasState { notes.loadCanvas() }
    static func saveCanvas(_ s: CanvasState) { notes.saveCanvas(s) }

    static func exportNotesFiles(_ f: NotesExportFormat) -> [NoteExport.ExportFile] {
        NoteExportIo.files(f.core)
    }
    static func exportNotesZip(_ f: NotesExportFormat) -> Data? {
        let files = exportNotesFiles(f)
        return files.isEmpty ? nil : NoteExport.zip(files)
    }

    /// NoteGraph → WordGraphModel. Colours follow the notes graph page: notes accent circles,
    /// unwritten link targets dim triangles, tag hubs green diamonds.
    static func notesGraph(_ list: [Note]) -> NotesGraphBundle {
        let g = NoteGraph.build(list)
        var nodes: [WordGraphModel.Node] = []
        var kinds: [Int: NotesGraphBundle.Kind] = [:]
        var labels: [String: String] = [:]
        for n in g.nodes {
            switch n.kind {
            case .note:
                nodes.append(.init(id: n.index, label: n.label, shape: .circle, color: SectionsTheme.accent, tier: 1,
                                   detail: n.excerpt, openLabel: "Open note"))
                if let id = n.noteId { kinds[n.index] = .note(id); labels[id] = n.label }
            case .stub:
                nodes.append(.init(id: n.index, label: n.label, shape: .triangle, color: SectionsTheme.sub, tier: 3,
                                   detail: "Not written yet.", openLabel: "Write it"))
                kinds[n.index] = .stub(n.label)
            case .tag:
                nodes.append(.init(id: n.index, label: n.label, shape: .diamond, color: SectionsTheme.green, tier: 2,
                                   detail: "Tag", openLabel: nil))
                kinds[n.index] = .tag(n.label)
            }
        }
        let edges = g.edges.map { e -> WordGraphModel.Edge in
            switch e.rel {
            case .link: return .init(a: e.a, b: e.b, style: .arrow)
            case .tag: return .init(a: e.a, b: e.b, style: .dashed)
            case .from: return .init(a: e.a, b: e.b, style: .amberArrow)
            }
        }
        return NotesGraphBundle(model: WordGraphModel(nodes: nodes, edges: edges), labelForNote: labels, kinds: kinds)
    }
}

/// Opening, importing and writing note files through the document picker (Android: SAF). Picked URLs are
/// security-scoped; this opens the scope and hands the work to the data agent's NoteImporter / NoteExportIo.
/// Kotlin sources: NoteImporter.kt, NoteVaultImport.kt, NotesActivity export.
enum NoteFiles {
    struct Failure: Error { let message: String }

    static let markdown = UTType(importedAs: "net.daringfireball.markdown", conformingTo: .plainText)
    static var openTypes: [UTType] { [markdown, .plainText, .text] }
    static let maxZipBytes = Int(NoteVaultImport.maxTotalBytes)

    private static func scoped<T>(_ url: URL, _ work: () -> T) -> T {
        let ok = url.startAccessingSecurityScopedResource()
        defer { if ok { url.stopAccessingSecurityScopedResource() } }
        return work()
    }

    static func importFile(_ url: URL) -> Result<Note, Failure> {
        switch scoped(url, { NoteImporter.importURL(url) }) {
        case .imported(let n, _): return .success(n)
        case .refused(let why): return .failure(Failure(message: why))
        }
    }

    private static func summary(_ r: NoteExportIo.ImportResult) -> Result<(imported: Int, skipped: Int), Failure> {
        switch r {
        case .done(let s): return .success((s.imported, s.skipped))
        case .nothing: return .success((0, 0))
        case .failed: return .failure(Failure(message: "Could not read that file."))
        }
    }

    static func importZip(_ url: URL) -> Result<(imported: Int, skipped: Int), Failure> {
        guard let data = ScopedFile.read(url, limit: maxZipBytes), data.count <= maxZipBytes else {
            return .failure(Failure(message: "Could not read that file."))
        }
        return summary(NoteExportIo.importZip(data))
    }

    static func importFolder(_ url: URL) -> Result<(imported: Int, skipped: Int), Failure> {
        summary(scoped(url) { NoteExportIo.importTree(url) })
    }

    /// Writes export files under a user-picked folder; returns how many were written.
    static func write(_ files: [NoteExport.ExportFile], into folder: URL) -> Int {
        scoped(folder) { NoteExportIo.writeTree(folder, files) }
    }

    /// One note as a `.md` file for the share sheet.
    static func exportFile(_ n: Note) -> URL? {
        let text = NoteFormat.serialize(n.body, meta: n.meta, order: n.metaOrder)
        return SectionsExports.temporaryFile(named: NoteImport.exportName(n), data: Data(text.utf8))
    }
}
