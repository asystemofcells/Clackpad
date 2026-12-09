import SwiftUI
import UIKit
import UniformTypeIdentifiers
import ClackpadCore

/// The three ways to look at the same notes; `key` is what `notes_view` / `notes_view_base` remember.
enum NotesViewMode: String, CaseIterable {
    case list, canvas, graph
    static func of(_ key: String?) -> NotesViewMode { NotesViewMode(rawValue: key ?? "") ?? .list }
    var label: String { switch self { case .list: return "List"; case .canvas: return "Canvas"; case .graph: return "Graph" } }
    var spoken: String { switch self { case .list: return "Chronological list"; case .canvas: return "Canvas board"; case .graph: return "Notes graph" } }
}

/// The Notes screen (Jotpad). Port of NotesActivity.kt.
///  - List: newest first, grouped by day, title + snippet + tags; search by words and `#tags`; tap opens the editor;
///    long-press deletes (into the trash) with an Undo bar.
///  - Canvas: the pan/zoom board of note cards (NoteCanvasBoard).
///  - Graph: the notes graph (links, shared tags, split-from), drawn natively (WordGraphView). Android opens it in a
///    separate activity; here it is the third view of the same screen.
/// Header: board settings (canvas) and a menu with Export notes… / Import zip… / Import folder…
/// Tools row: search, Open (a .txt/.md file), New.
struct NotesHomeView: View {
    init() {}

    @StateObject private var vm = NotesViewModel()
    @State private var mode: NotesViewMode = .list
    @State private var query = ""
    @State private var snack: SnackMessage? = nil
    @State private var undoNote: Note? = nil
    @State private var editorTarget: NoteEditorTarget? = nil
    @State private var showEditor = false
    @State private var showOpen = false
    @State private var showBoardSettings = false
    @State private var exportFormat: NotesExportFormat = .obsidian
    @State private var showExportFormat = false
    @State private var showExportDestination = false
    @State private var exportDoc: BinaryFileDocument? = nil
    @State private var exportName = ""
    @State private var showExporter = false
    @State private var exportFolderPick = false
    @State private var importZipPick = false
    @State private var importFolderPick = false
    @State private var shareItem: SharedFile? = nil
    @State private var pendingCanvasPoint: CGPoint? = nil

    var body: some View {
        VStack(spacing: 0) {
            switcher.padding(.horizontal, 14).padding(.bottom, 4)
            if mode != .graph { tools }
            ZStack {
                switch mode {
                case .list: list
                case .canvas:
                    NoteCanvasBoard(notes: vm.all, highlight: query.isEmpty ? nil : Set(vm.shown(query).map(\.id)),
                                    pendingAt: $pendingCanvasPoint, showSettings: $showBoardSettings,
                                    onOpen: { open(.existing($0)) },
                                    onAddAt: { pt in pendingCanvasPoint = pt; open(.new(seed: nil)) })
                case .graph:
                    NotesGraphScreen(notes: vm.all, onOpen: { open(.existing($0)) },
                                     onWrite: { title in if let n = vm.createStub(title) { open(.existing(n.id)) } })
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .navigationTitle("Notes")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .navigationBarTrailing) {
                if mode == .canvas {
                    Button { showBoardSettings = true } label: { Image(systemName: "slider.horizontal.3") }
                        .accessibilityLabel("Board settings")
                }
                Menu {
                    Button("Export notes…") { showExportFormat = true }
                    Button("Import zip…") { importZipPick = true }
                    Button("Import folder…") { importFolderPick = true }
                } label: { Image(systemName: "ellipsis.circle") }
                .accessibilityLabel("More options")
            }
        }
        .navigationDestination(isPresented: $showEditor) {
            if let t = editorTarget {
                NoteEditorView(target: t) { deletedId in
                    vm.reload()
                    if let id = deletedId, let n = SectionsData.notePeekTrash(id) { offerUndo(n) }
                }
            }
        }
        .onAppear {
            mode = NotesViewMode.of(Prefs.shared.optionalString("notes_view"))
            vm.reload()
        }
        .onChange(of: mode) { m in
            Prefs.shared.set("notes_view", m.rawValue)
            if m != .graph { Prefs.shared.set("notes_view_base", m.rawValue) }
        }
        .fileImporter(isPresented: $showOpen, allowedContentTypes: NoteFiles.openTypes, allowsMultipleSelection: false) { r in
            if case .success(let urls) = r, let u = urls.first { importFile(u) }
        }
        .confirmationDialog("Export notes", isPresented: $showExportFormat, titleVisibility: .visible) {
            ForEach(NotesExportFormat.allCases, id: \.self) { f in
                Button(f.label) { exportFormat = f; showExportDestination = true }
            }
        }
        .confirmationDialog("Export notes", isPresented: $showExportDestination, titleVisibility: .visible) {
            Button("Save as zip") { saveZip() }
            Button("Write to a folder") { exportFolderPick = true }
            Button("Share") { shareZip() }
        }
        .fileExporter(isPresented: $showExporter, document: exportDoc, contentType: .zip, defaultFilename: exportName) { r in
            if case .success = r { snack = SnackMessage(text: "Exported.") }
            else if case .failure = r { snack = SnackMessage(text: "Export failed.") }
        }
        .background(EmptyView().fileImporter(isPresented: $exportFolderPick, allowedContentTypes: [.folder], allowsMultipleSelection: false) { r in
            if case .success(let urls) = r, let u = urls.first { writeFolder(u) }
        })
        .background(EmptyView().fileImporter(isPresented: $importZipPick, allowedContentTypes: [.zip], allowsMultipleSelection: false) { r in
            if case .success(let urls) = r, let u = urls.first { importDone(NoteFiles.importZip(u)) }
        })
        .background(EmptyView().fileImporter(isPresented: $importFolderPick, allowedContentTypes: [.folder], allowsMultipleSelection: false) { r in
            if case .success(let urls) = r, let u = urls.first { importDone(NoteFiles.importFolder(u)) }
        })
        .sheet(item: $shareItem) { f in ActivityShareSheet(items: [f.url]) }
        .snackBar($snack) { if let n = undoNote { SectionsData.noteRestore(n); undoNote = nil; vm.reload() } }
        .sectionScreen()
    }

    // MARK: switcher + tools

    private var switcher: some View {
        HStack(spacing: 0) {
            ForEach(NotesViewMode.allCases, id: \.self) { m in
                Button { mode = m } label: {
                    Text(m.label)
                        .font(.system(size: 13.5, weight: m == mode ? .bold : .regular))
                        .foregroundColor(m == mode ? SectionsTheme.fg : Color(hex: 0x8E8E9A))
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(RoundedRectangle(cornerRadius: 20).fill(m == mode ? SectionsTheme.segSelected : .clear))
                }
                .buttonStyle(.plain)
                .accessibilityLabel(m.spoken)
                .accessibilityAddTraits(m == mode ? .isSelected : [])
            }
        }
        .padding(2)
        .background(RoundedRectangle(cornerRadius: 22).fill(SectionsTheme.seg))
        .overlay(RoundedRectangle(cornerRadius: 22).stroke(SectionsTheme.border, lineWidth: 1))
    }

    private var tools: some View {
        HStack(spacing: 4) {
            TextField("Search notes or #tags", text: $query)
                .textInputAutocapitalization(.never)
                .disableAutocorrection(true)
                .submitLabel(.search)
                .padding(.horizontal, 16).frame(minHeight: 44)
                .background(RoundedRectangle(cornerRadius: 22).fill(SectionsTheme.seg))
                .accessibilityLabel("Search notes")
            AccentTextButton(title: "Open", accessibility: "Open a text or Markdown file as a note") { showOpen = true }
            AccentTextButton(title: "New", accessibility: "Write a new note") { open(.new(seed: nil)) }
        }
        .padding(.leading, 14).padding(.trailing, 6).padding(.bottom, 6)
    }

    // MARK: list

    private var list: some View {
        let shown = vm.shown(query)
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: 8) {
                if shown.isEmpty {
                    Text(vm.all.isEmpty ? "No notes yet." : "No notes match “\(query.trimmingCharacters(in: .whitespaces))”.")
                        .font(.system(size: 14.5)).foregroundColor(SectionsTheme.sub)
                        .frame(maxWidth: .infinity).padding(.top, 48)
                } else {
                    ForEach(SectionsData.noteGroups(shown), id: \.label) { g in
                        Text(g.label.uppercased())
                            .font(.system(size: 11.5, weight: .bold)).tracking(0.7)
                            .foregroundColor(SectionsTheme.sub)
                            .padding(.leading, 6).padding(.top, 16).padding(.bottom, 2)
                            .accessibilityAddTraits(.isHeader)
                        ForEach(g.notes, id: \.id) { n in row(n) }
                    }
                }
            }
            .padding(.horizontal, 14).padding(.bottom, 24)
        }
    }

    private func row(_ n: Note) -> some View {
        let tags = n.tags
        return VStack(alignment: .leading, spacing: 3) {
            HStack {
                Text(n.displayTitle).font(.system(size: 16, weight: .bold)).foregroundColor(SectionsTheme.fg).lineLimit(1)
                Spacer(minLength: 8)
                Text(SectionsData.noteStamp(n.created)).font(.system(size: 11.5)).foregroundColor(SectionsTheme.sub)
            }
            if !n.snippet.isEmpty {
                Text(n.snippet).font(.system(size: 13.5)).foregroundColor(SectionsTheme.sub).lineLimit(2)
            }
            if !tags.isEmpty {
                Text(tags.prefix(4).map { "#" + $0 }.joined(separator: "  "))
                    .font(.system(size: 12)).foregroundColor(SectionsTheme.accent).lineLimit(1)
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 12)
        .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 14).fill(SectionsTheme.card))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(SectionsTheme.border, lineWidth: 1))
        .contentShape(Rectangle())
        .onTapGesture { open(.existing(n.id)) }
        .onLongPressGesture {
            UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            delete(n.id)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel([n.displayTitle, n.snippet, tags.isEmpty ? "" : "Tags " + tags.prefix(3).map { "#" + $0 }.joined(separator: " ")]
            .filter { !$0.isEmpty }.joined(separator: ". "))
        .accessibilityAddTraits(.isButton)
        .accessibilityHint("Long press to delete.")
        .accessibilityAction(named: "Delete") { delete(n.id) }
    }

    // MARK: actions

    private func open(_ t: NoteEditorTarget) {
        editorTarget = t
        showEditor = true
    }

    private func delete(_ id: String) {
        guard let removed = SectionsData.noteDelete(id) else { return }
        vm.reload()
        offerUndo(removed)
    }

    private func offerUndo(_ n: Note) {
        undoNote = n
        snack = SnackMessage(text: "Deleted “\(n.displayTitle)”", actionTitle: "Undo", seconds: 7)
    }

    private func importFile(_ url: URL) {
        switch NoteFiles.importFile(url) {
        case .success(let note): vm.reload(); open(.existing(note.id))
        case .failure(let e): snack = SnackMessage(text: e.message)
        }
    }

    private func importDone(_ r: Result<(imported: Int, skipped: Int), NoteFiles.Failure>) {
        switch r {
        case .success(let s) where s.imported == 0 && s.skipped == 0: snack = SnackMessage(text: "Nothing to import.")
        case .success(let s): snack = SnackMessage(text: "Imported \(s.imported) notes, skipped \(s.skipped).")
        case .failure: snack = SnackMessage(text: "Could not read that file.")
        }
        vm.reload()
    }

    private func saveZip() {
        guard let data = SectionsData.exportNotesZip(exportFormat) else { snack = SnackMessage(text: "Export failed."); return }
        exportDoc = BinaryFileDocument(data: data)
        exportName = exportFormat.zipName
        showExporter = true
    }

    private func shareZip() {
        guard let data = SectionsData.exportNotesZip(exportFormat),
              let url = SectionsExports.temporaryFile(named: exportFormat.zipName, data: data) else {
            snack = SnackMessage(text: "Export failed."); return
        }
        shareItem = SharedFile(url: url)
    }

    private func writeFolder(_ folder: URL) {
        let files = SectionsData.exportNotesFiles(exportFormat)
        let n = NoteFiles.write(files, into: folder)
        snack = SnackMessage(text: n == files.count && n > 0 ? "Exported." : "Export failed.")
    }
}

/// Which note the editor opens.
enum NoteEditorTarget: Equatable {
    case existing(String)
    case new(seed: String?)
}

/// Notes list state.
@MainActor
final class NotesViewModel: ObservableObject {
    @Published private(set) var all: [Note] = []
    private var stamp: Int64 = -1

    func reload() {
        all = SectionsData.notesList()
        stamp = SectionsData.notesChangeStamp
    }

    func shown(_ query: String) -> [Note] { SectionsData.noteSearch(query, in: all) }

    /// A not-yet-written title from the graph or a link chip: open it if it has been written since, else create it.
    func createStub(_ title: String) -> Note? {
        if let existing = SectionsData.resolveNoteTitle(title) { return existing }
        let made = SectionsData.noteCreate("# \(title)\n\n")
        reload()
        return made
    }
}

/// The notes graph view: links (`[[Title]]`), shared `#tags` (used by two or more notes) and split-from edges.
/// Android: NotesGraphActivity + the shared word-graph page; here WordGraphView with NoteGraph's nodes and edges.
struct NotesGraphScreen: View {
    let notes: [Note]
    let onOpen: (String) -> Void
    let onWrite: (String) -> Void
    var focusNoteId: String? = nil

    var body: some View {
        let g = SectionsData.notesGraph(notes)
        WordGraphView(model: g.model, focus: focusNoteId.flatMap { g.labelForNote[$0] },
                      searchPrompt: "Note title", emptyText: "No notes yet.") { node in
            switch g.kinds[node.id] {
            case .note(let id): onOpen(id)
            case .stub(let title): onWrite(title)
            default: break
            }
        }
    }
}
