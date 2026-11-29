import SwiftUI
import UniformTypeIdentifiers
import UIKit

struct JotpadScreen: View {
    private enum Mode: String, CaseIterable { case list = "List", canvas = "Canvas", graph = "Graph" }
    private struct Draft: Identifiable {
        let id = UUID()
        let note: JotpadNote?
        let text: String
    }

    @StateObject private var store = JotpadStore()
    @AppStorage("jotpadView") private var mode = Mode.list
    @State private var query = ""
    @State private var draft: Draft?
    @State private var deleted: JotpadNote?
    @State private var importing = false
    @State private var importingVault = false
    @State private var exporting = false
    @State private var vault: VaultDocument?
    @State private var transferInProgress = false
    @State private var importedCount: Int?
    @FocusState private var searching: Bool

    private var filtered: [JotpadNote] {
        let terms = query.lowercased().split(whereSeparator: \.isWhitespace)
        guard !terms.isEmpty else { return store.notes }
        return store.notes.filter { note in
            let body = (note.title + " " + note.markdown).lowercased()
            let tags = note.tags
            return terms.allSatisfy { term in
                term.hasPrefix("#") ? tags.contains { $0.contains(term.dropFirst()) } : body.contains(term)
            }
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            Picker("Notes view", selection: $mode) {
                ForEach(Mode.allCases, id: \.self) { Text($0.rawValue) }
            }
            .pickerStyle(.segmented)
            .padding(.horizontal)
            TextField("Search notes", text: $query)
                .textFieldStyle(.roundedBorder)
                .submitLabel(.search)
                .focused($searching)
                .onSubmit { searching = false }
                .padding()
            switch mode {
            case .list: noteList
            case .canvas:
                JotpadCanvas(notes: store.notes, matching: Set(filtered.map(\.id)), placements: store.placements,
                             open: open, update: store.updatePlacement)
            case .graph:
                JotpadGraph(notes: store.notes, matching: Set(filtered.map(\.id))) { title, note in
                    if let note { open(note) } else { draft = Draft(note: nil, text: "# " + title + "\n") }
                }
            }
            if transferInProgress {
                ProgressView("Preparing vault").padding()
            } else if let importedCount {
                Text(importedCount == 0 ? "No new notes" : "Imported \(importedCount) notes")
                    .font(.footnote).padding()
            }
            if let deleted {
                HStack {
                    Text("Note moved to Trash")
                    Spacer()
                    Button("Undo") {
                        store.restore(deleted)
                        self.deleted = nil
                    }
                    Button { self.deleted = nil } label: { Image(systemName: "xmark") }
                        .accessibilityLabel("Dismiss undo")
                }
                .padding()
                .background(.regularMaterial)
            }
        }
        .navigationTitle("Jotpad")
        .toolbar {
            ToolbarItemGroup(placement: .navigationBarTrailing) {
                Button { draft = Draft(note: nil, text: "") } label: {
                    Image(systemName: "square.and.pencil")
                }
                .accessibilityLabel("New note")
                Menu {
                    Button("Open file", systemImage: "doc") {
                        importingVault = false
                        importing = true
                    }
                    Button("Import vault", systemImage: "folder") {
                        importingVault = true
                        importing = true
                    }
                    Menu("Export notes", systemImage: "square.and.arrow.up") {
                        ForEach(JotpadVault.Format.allCases, id: \.self) { format in
                            Button(format.rawValue) { exportVault(as: format) }
                        }
                    }.disabled(store.notes.isEmpty)
                    if mode == .canvas {
                        Button("Show all notes", systemImage: "rectangle.stack") { store.showAllCards() }
                    }
                } label: { Image(systemName: "ellipsis.circle") }
                .accessibilityLabel("Notes options")
                .disabled(transferInProgress)
            }
        }
        .task { store.load() }
        .sheet(item: $draft) { draft in
            JotpadEditor(title: draft.note?.title ?? "New note", markdown: draft.text, shareID: draft.note?.id) {
                store.save($0, editing: draft.note)
            }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: importingVault
                      ? [.zip, .folder] : [.plainText, UTType(filenameExtension: "md") ?? .text]) {
            switch $0 {
            case .success(let url):
                if importingVault {
                    transferInProgress = true
                    Task {
                        importedCount = await store.importVault(url)
                        transferInProgress = false
                    }
                } else {
                    store.importFile(url)
                }
            case .failure(let error): store.error = error.localizedDescription
            }
        }
        .fileExporter(isPresented: $exporting, document: vault, contentType: .zip, defaultFilename: "Clackpad Notes") { result in
            vault = nil
            if case .failure(let error) = result { store.error = error.localizedDescription }
        }
        .alert("Jotpad", isPresented: Binding(get: { store.error != nil }, set: { if !$0 { store.error = nil } })) {
            Button("OK") { store.error = nil }
        } message: {
            Text(store.error ?? "")
        }
    }

    private var noteList: some View {
        List {
            if filtered.isEmpty {
                Text(query.isEmpty ? "No notes yet." : "No matching notes.").foregroundStyle(.secondary)
            }
            ForEach(groupedDays, id: \.self) { day in
                Section(day.formatted(date: .abbreviated, time: .omitted)) {
                    ForEach(filtered.filter { Calendar.current.isDate($0.created, inSameDayAs: day) }) { note in
                        Button { open(note) } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(note.title).font(.headline).foregroundStyle(.primary)
                                if !note.snippet.isEmpty {
                                    Text(note.snippet).foregroundStyle(.secondary).lineLimit(2)
                                }
                                if !note.tags.isEmpty {
                                    Text(note.tags.map { "#" + $0 }.joined(separator: " "))
                                        .font(.caption).foregroundStyle(Color.accentColor)
                                }
                            }
                            .padding(.vertical, 4)
                        }
                        .accessibilityIdentifier("jotpad.note." + note.title)
                        .swipeActions {
                            Button(role: .destructive) {
                                if store.remove(note) { deleted = note }
                            } label: { Label("Delete", systemImage: "trash") }
                            .accessibilityIdentifier("jotpad.delete." + note.title)
                        }
                    }
                }
            }
        }
    }

    private var groupedDays: [Date] {
        Set(filtered.map { Calendar.current.startOfDay(for: $0.created) }).sorted(by: >)
    }

    private func open(_ note: JotpadNote) {
        draft = Draft(note: note, text: note.markdown)
    }

    private func exportVault(as format: JotpadVault.Format) {
        transferInProgress = true
        let notes = store.notes
        let placements = store.placements
        Task {
            defer { transferInProgress = false }
            do {
                let bytes = try await Task.detached(priority: .userInitiated) {
                    try JotpadVault.export(notes, placements: placements, as: format)
                }.value
                vault = VaultDocument(bytes: bytes)
                exporting = true
            } catch {
                store.error = error.localizedDescription
            }
        }
    }
}

private struct VaultDocument: FileDocument {
    static let readableContentTypes: [UTType] = [.zip]
    let bytes: Data

    init(bytes: Data) { self.bytes = bytes }

    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents else { throw CocoaError(.fileReadCorruptFile) }
        bytes = data
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: bytes)
    }
}

private struct JotpadEditor: View {
    let title: String
    let shareID: String?
    let save: (String) -> Bool
    @Environment(\.dismiss) private var dismiss
    @FocusState private var editorFocused: Bool
    @State private var text: String
    @State private var sharing = false
    @State private var shareMarkdown = false
    @State private var oversized = false

    init(title: String, markdown: String, shareID: String?, save: @escaping (String) -> Bool) {
        self.title = title
        self.shareID = shareID
        self.save = save
        _text = State(initialValue: markdown)
    }

    var body: some View {
        NavigationView {
            VStack(alignment: .leading) {
                TextEditor(text: $text)
                    .font(.system(.body, design: .monospaced))
                    .focused($editorFocused)
                    .accessibilityLabel("Note Markdown")
                if oversized {
                    Text("The note couldn’t be saved. Check the note size and try again.")
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal)
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItemGroup(placement: .confirmationAction) {
                    Menu {
                        Button("Share Markdown") {
                            editorFocused = false
                            shareMarkdown = true
                        }
                        Button("Export Markdown") { sharing = true }
                    } label: { Image(systemName: "square.and.arrow.up") }
                    .accessibilityLabel("Note export options")
                    .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    Button("Save") {
                        if save(text) { dismiss() } else { oversized = true }
                    }
                    .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
            .fileExporter(isPresented: $sharing, document: MarkdownNoteDocument(text: text),
                          contentType: MarkdownNoteDocument.markdownType, defaultFilename: shareID ?? "Note") { _ in }
            .sheet(isPresented: $shareMarkdown) { MarkdownShareSheet(text: text) }
        }
        .navigationViewStyle(.stack)
        .task { if text.isEmpty { editorFocused = true } }
    }
}

private struct MarkdownShareSheet: UIViewControllerRepresentable {
    let text: String

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [text], applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

private struct MarkdownNoteDocument: FileDocument {
    static let markdownType = UTType(filenameExtension: "md") ?? .plainText
    static var readableContentTypes: [UTType] { [markdownType] }
    let text: String

    init(text: String) { self.text = text }

    init(configuration: ReadConfiguration) throws {
        guard let data = configuration.file.regularFileContents, let text = String(data: data, encoding: .utf8) else {
            throw CocoaError(.fileReadCorruptFile)
        }
        self.text = text
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}

private struct JotpadGraph: View {
    let notes: [JotpadNote]
    let matching: Set<String>
    let open: (String, JotpadNote?) -> Void
    @State private var focus: String?
    @State private var expandedTag: String?
    @State private var showingOverview = false

    var body: some View {
        let graph = JotpadConnections(notes)
        List {
            Button("All Notes Graph", systemImage: "point.3.connected.trianglepath.dotted") {
                showingOverview = true
            }
            if let note = notes.first(where: { $0.id == focus }) {
                Section {
                    let neighbors = relationships(for: note, using: graph)
                    if !neighbors.isEmpty {
                        RelationshipGraphView(title: note.title, neighbors: neighbors) { selected in
                            switch selected.kind {
                            case .stub: open(selected.title, nil)
                            case .tag: expandedTag = String(selected.title.dropFirst())
                            default: focus = selected.id
                            }
                        }
                    }
                    Button("Open note") { open(note.title, note) }
                } header: { Text(note.title) }
                Section("Links") {
                    ForEach(note.links, id: \.self) { title in
                        let linked = graph.targets[JotpadText.key(title)]
                        Button {
                            if let linked { focus = linked.id } else { open(title, nil) }
                        } label: {
                            Label(linked?.title ?? title, systemImage: linked == nil ? "plus.square.dashed" : "link")
                        }
                    }
                }
                Section("Backlinks") {
                    ForEach(notes.filter { current in
                        current.links.contains { graph.targets[JotpadText.key($0)]?.id == note.id }
                    }) { backlink in
                        Button(backlink.title) { focus = backlink.id }
                    }
                }
                Section("Shared tags") {
                    ForEach(note.tags.filter { graph.tags[$0, default: []].count > 1 }, id: \.self) { tag in
                        DisclosureGroup("#" + tag, isExpanded: Binding(
                            get: { expandedTag == tag }, set: { expandedTag = $0 ? tag : nil }
                        )) {
                            ForEach(graph.tags[tag, default: []].filter { $0.id != note.id }) { related in
                                Button(related.title) { focus = related.id }
                            }
                        }
                    }
                }
            }
            Section("All notes") {
                ForEach(notes.filter { matching.contains($0.id) }) { note in
                    Button { focus = note.id } label: { Label(note.title, systemImage: "circle.fill") }
                }
            }
        }
        .accessibilityIdentifier("Jotpad link graph")
        .sheet(isPresented: $showingOverview) {
            JotpadOverview(notes: notes) { note in focus = note.id }
        }
    }

    private func relationships(for note: JotpadNote, using graph: JotpadConnections) -> [GraphNeighbor] {
        var seen: Set<String> = [note.id]
        var links = note.links.compactMap { title -> GraphNeighbor? in
            if let target = graph.targets[JotpadText.key(title)] {
                guard seen.insert(target.id).inserted else { return nil }
                return GraphNeighbor(id: target.id, title: target.title, kind: .outgoing)
            }
            return GraphNeighbor(id: "stub:" + JotpadText.key(title), title: title, kind: .stub)
        }
        for related in notes where !seen.contains(related.id) {
            if related.links.contains(where: { graph.targets[JotpadText.key($0)]?.id == note.id }) {
                links.append(GraphNeighbor(id: related.id, title: related.title, kind: .incoming))
            }
        }
        links += note.tags.filter { graph.tags[$0, default: []].count > 1 }.map {
            GraphNeighbor(id: "tag:" + $0, title: "#" + $0, kind: .tag)
        }
        return links
    }
}

private struct JotpadConnections {
    let targets: [String: JotpadNote]
    let tags: [String: [JotpadNote]]

    init(_ notes: [JotpadNote]) {
        targets = Dictionary(notes.reversed().map { (JotpadText.key($0.title), $0) }, uniquingKeysWith: { oldest, _ in oldest })
        tags = Dictionary(grouping: notes.flatMap { note in note.tags.map { ($0, note) } }, by: { $0.0 })
            .mapValues { $0.map(\.1) }
    }
}

private struct JotpadCanvas: View {
    let notes: [JotpadNote]
    let matching: Set<String>
    let placements: [String: JotpadPlacement]
    let open: (JotpadNote) -> Void
    let update: (JotpadPlacement, JotpadNote) -> Void
    @State private var zoom: CGFloat = 1
    @GestureState private var pinch: CGFloat = 1

    private static let paper: [Color] = [
        Color(red: 0.99, green: 0.89, blue: 0.54), Color(red: 0.98, green: 0.72, blue: 0.77),
        Color(red: 0.70, green: 0.86, blue: 0.99), Color(red: 0.76, green: 0.90, blue: 0.69),
        Color(red: 1.00, green: 0.80, blue: 0.61), Color(red: 0.87, green: 0.80, blue: 0.99)
    ]

    var body: some View {
        let board = resolved.filter { !$0.placement.hidden }
        let scale = min(3, max(0.25, zoom * pinch))
        let width = max(360, (board.map(\.placement.x).max() ?? 0) + 132)
        let height = max(500, (board.map(\.placement.y).max() ?? 0) + 150)
        ScrollView([.horizontal, .vertical]) {
            ZStack(alignment: .topLeading) {
                wires(board)
                ForEach(board, id: \.note.id) { card in
                    DraggableNoteCard(note: card.note, placement: card.placement,
                                      color: Self.paper[abs(card.placement.color % Self.paper.count)],
                                      open: open, update: update)
                        .opacity(matching.contains(card.note.id) ? 1 : 0.3)
                        .position(x: card.placement.x, y: card.placement.y)
                }
            }
            .frame(width: width, height: height)
            .scaleEffect(scale, anchor: .topLeading)
            .frame(width: width * scale, height: height * scale, alignment: .topLeading)
        }
        .background(Color(white: 0.12))
        .simultaneousGesture(MagnificationGesture().updating($pinch) { value, state, _ in state = value }
            .onEnded { zoom = min(3, max(0.25, zoom * $0)) })
        .accessibilityIdentifier("Jotpad canvas")
    }

    private var resolved: [(note: JotpadNote, placement: JotpadPlacement)] {
        notes.reversed().enumerated().map { index, note in
            (note, placements[note.id] ?? JotpadPlacement(x: 105 + Double(index % 4) * 218,
                                                         y: 132 + Double(index / 4) * 264, color: index % Self.paper.count))
        }
    }

    private func wires(_ cards: [(note: JotpadNote, placement: JotpadPlacement)]) -> some View {
        let graph = JotpadConnections(notes)
        let locations = Dictionary(uniqueKeysWithValues: cards.map { ($0.note.id, $0.placement) })
        return Canvas { context, _ in
            for card in cards {
                for title in card.note.links {
                    guard let target = graph.targets[JotpadText.key(title)], target.id != card.note.id,
                          let end = locations[target.id] else { continue }
                    let start = card.placement
                    let center = (start.x + end.x) / 2
                    var path = Path()
                    path.move(to: CGPoint(x: start.x, y: start.y))
                    path.addCurve(to: CGPoint(x: end.x, y: end.y),
                                  control1: CGPoint(x: center, y: start.y), control2: CGPoint(x: center, y: end.y))
                    context.stroke(path, with: .color(.white.opacity(0.45)), lineWidth: 2)
                }
            }
        }
        .accessibilityHidden(true)
    }

}

private struct DraggableNoteCard: View {
    let note: JotpadNote
    let placement: JotpadPlacement
    let color: Color
    let open: (JotpadNote) -> Void
    let update: (JotpadPlacement, JotpadNote) -> Void
    @GestureState private var drag: CGSize = .zero

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(note.title).font(.headline).lineLimit(2)
            if placement.isPage { Divider() }
            Text(note.snippet).font(.caption).lineLimit(placement.isPage ? 8 : 4)
            Spacer(minLength: 0)
        }
        .padding(12)
        .frame(width: placement.isPage ? 200 : 150, height: placement.isPage ? 250 : 150, alignment: .topLeading)
        .foregroundStyle(.black)
        .background(placement.isPage ? Color(red: 0.98, green: 0.97, blue: 0.91) : color)
        .shadow(radius: 2, y: 2)
        .offset(drag)
        .onTapGesture { open(note) }
        .gesture(DragGesture().updating($drag) { value, state, _ in state = value.translation }
            .onEnded { move(dx: $0.translation.width, dy: $0.translation.height) })
        .contextMenu {
            Button("Open") { open(note) }
            Button(placement.isPage ? "Post-it" : "Page") {
                var changed = placement
                changed.isPage.toggle()
                update(changed, note)
            }
            Button("Change colour") {
                var changed = placement
                changed.color = (changed.color % 6 + 1) % 6
                update(changed, note)
            }
            Button("Remove from canvas") {
                var changed = placement
                changed.hidden = true
                update(changed, note)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(note.title)
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { open(note) }
        .accessibilityAction(named: Text("Move right")) { move(dx: 40, dy: 0) }
        .accessibilityAction(named: Text("Move left")) { move(dx: -40, dy: 0) }
        .accessibilityAction(named: Text("Move up")) { move(dx: 0, dy: -40) }
        .accessibilityAction(named: Text("Move down")) { move(dx: 0, dy: 40) }
    }

    private func move(dx: CGFloat, dy: CGFloat) {
        var changed = placement
        changed.x = min(20_000, max(100, placement.x + dx))
        changed.y = min(20_000, max(125, placement.y + dy))
        update(changed, note)
    }
}
