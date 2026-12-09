import SwiftUI
import UIKit
import ClackpadCore

/// The note editor: autosave, `[[link]]` / `#tag` tinting, links strip, monospace toggle, split selection, share, export, delete.
/// Kotlin source: NoteEditorActivity.kt.
struct NoteEditorView: View {
    let target: NoteEditorTarget
    /// Called when the editor closes; carries the id of a note the user deleted (for the list's Undo).
    let onClose: (String?) -> Void

    @Environment(\.dismiss) private var dismiss
    @StateObject private var model = NoteEditorModel()
    @State private var mono = Prefs.shared.bool("notes_mono", false)
    @State private var selection = NSRange(location: 0, length: 0)
    @State private var snack: SnackMessage? = nil
    @State private var shareItem: SharedFile? = nil
    @State private var confirmDelete = false
    @State private var deletedId: String? = nil
    @State private var linked: NoteEditorTarget? = nil
    @State private var showLinked = false

    var body: some View {
        VStack(spacing: 0) {
            NoteTextView(text: $model.body, selection: $selection, mono: mono)
                .padding(.horizontal, 10)
            linksStrip
        }
        .navigationTitle(model.title.isEmpty ? "Note" : model.title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .navigationBarTrailing) {
                Button { share() } label: { Image(systemName: "square.and.arrow.up") }
                    .accessibilityLabel("Share")
                    .disabled(model.isBlank)
                Menu {
                    Button(mono ? "Proportional font" : "Monospace font") {
                        mono.toggle(); Prefs.shared.set("notes_mono", mono)
                    }
                    Button("Split selection into a new note") { split() }
                        .disabled(selection.length == 0)
                    Button("Export as .md…") { share() }
                        .disabled(model.isBlank)
                    if model.id != nil {
                        Button("Delete note", role: .destructive) { confirmDelete = true }
                    }
                } label: { Image(systemName: "ellipsis.circle") }
                .accessibilityLabel("More options")
            }
        }
        .confirmationDialog("Delete this note?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete", role: .destructive) {
                if let id = model.delete() { deletedId = id; dismiss() }
            }
        }
        .navigationDestination(isPresented: $showLinked) {
            if let t = linked { NoteEditorView(target: t) { _ in model.refreshLinks() } }
        }
        .sheet(item: $shareItem) { f in ActivityShareSheet(items: [f.url]) }
        .snackBar($snack)
        .onAppear { model.open(target) }
        .onDisappear {
            model.flush()
            onClose(deletedId)
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.willResignActiveNotification)) { _ in model.flush() }
        .sectionScreen()
    }

    // MARK: links strip (outgoing → and incoming ←)

    @ViewBuilder private var linksStrip: some View {
        if !model.outgoing.isEmpty || !model.incoming.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(model.outgoing, id: \.title) { t in
                        WordChip(text: "→ " + t.title, color: t.noteId == nil ? SectionsTheme.sub : SectionsTheme.link) {
                            follow(t.noteId.map { .existing($0) } ?? .new(seed: "# \(t.title)\n\n"))
                        }
                    }
                    ForEach(model.incoming, id: \.id) { n in
                        WordChip(text: "← " + n.displayTitle, color: SectionsTheme.amber) { follow(.existing(n.id)) }
                    }
                }
                .padding(.horizontal, 12).padding(.vertical, 8)
            }
            .background(SectionsTheme.card)
        }
    }

    private func follow(_ t: NoteEditorTarget) {
        model.flush()
        if case .new(let seed) = t, let seed {
            // An unwritten link target: create it now so the link resolves (NoteEditorActivity.openLink).
            if let n = SectionsData.noteCreate(seed) { linked = .existing(n.id) } else { return }
        } else {
            linked = t
        }
        showLinked = true
    }

    private func share() {
        model.flush()
        guard let id = model.id, let n = SectionsData.noteGet(id), let url = NoteFiles.exportFile(n) else {
            snack = SnackMessage(text: "Nothing to share yet."); return
        }
        shareItem = SharedFile(url: url)
    }

    /// Moves the selection into a new note titled by its first line; leaves `[[Title]]` in its place when the title is link-safe.
    private func split() {
        let ns = model.body as NSString
        guard selection.length > 0, NSMaxRange(selection) <= ns.length else { return }
        let piece = ns.substring(with: selection).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !piece.isEmpty else { return }
        model.flush()
        var meta: [String: String] = [:]
        if let pid = model.id { meta[NoteFormat.keyFrom] = pid }
        guard let made = SectionsData.noteCreate(piece, meta: meta) else { snack = SnackMessage(text: "Could not split."); return }
        let title = made.title
        let linkSafe = !title.isEmpty && title.count <= NoteText.linkMax && !title.contains("[") && !title.contains("]")
            && !title.contains("|") && !title.contains("\n")
        let replacement = linkSafe ? "[[\(title)]]" : ""
        model.body = ns.replacingCharacters(in: selection, with: replacement)
        selection = NSRange(location: selection.location + (replacement as NSString).length, length: 0)
        model.flush()
        snack = SnackMessage(text: "Split into “\(made.displayTitle)”.")
    }
}

/// Editor state with the 800 ms autosave debounce. Never creates a note for an empty body.
@MainActor
final class NoteEditorModel: ObservableObject {
    @Published var body = "" { didSet { if body != oldValue { scheduleSave() } } }
    @Published private(set) var outgoing: [NoteIndex.Target] = []
    @Published private(set) var incoming: [Note] = []
    private(set) var id: String?
    private var meta: [String: String] = [:]
    private var saved = ""
    private var pending: DispatchWorkItem?
    private var opened = false

    var title: String { NoteText.title(body) }
    var isBlank: Bool { body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    func open(_ t: NoteEditorTarget) {
        guard !opened else { return }
        opened = true
        switch t {
        case .existing(let nid):
            if let n = SectionsData.noteGet(nid) { id = n.id; meta = n.meta; saved = n.body; body = n.body }
        case .new(let seed):
            saved = ""; body = seed ?? ""
        }
        pending?.cancel()
        refreshLinks()
    }

    private func scheduleSave() {
        pending?.cancel()
        let w = DispatchWorkItem { [weak self] in self?.flush() }
        pending = w
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.8, execute: w)
    }

    func flush() {
        pending?.cancel(); pending = nil
        guard body != saved else { return }
        if let nid = id {
            if let n = SectionsData.noteUpdate(nid, body: body, meta: meta) { saved = n.body; meta = n.meta }
        } else if !isBlank, let n = SectionsData.noteCreate(body, meta: meta) {
            id = n.id; saved = n.body; meta = n.meta
        }
        refreshLinks()
    }

    func refreshLinks() {
        let index = SectionsData.noteIndex()
        guard let nid = id, let me = index.note(nid) else {
            outgoing = NoteText.links(body).map { NoteIndex.Target(title: $0, note: index.resolve($0)) }
            incoming = []
            return
        }
        outgoing = index.outgoing(me)
        incoming = index.incoming(me)
    }

    /// Deletes the note (to the trash); returns its id for Undo.
    func delete() -> String? {
        pending?.cancel()
        guard let nid = id else { return nil }
        let removed = SectionsData.noteDelete(nid)
        saved = body
        return removed?.id
    }
}

private extension NoteIndex.Target {
    var noteId: String? { note?.id }
}

/// UITextView with link/tag tinting from NoteText.marks (UTF-16 ranges).
struct NoteTextView: UIViewRepresentable {
    @Binding var text: String
    @Binding var selection: NSRange
    let mono: Bool

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> UITextView {
        let v = UITextView()
        v.backgroundColor = .clear
        v.textColor = UIColor(white: 0.95, alpha: 1)
        v.tintColor = UIColor(red: 0x8E / 255, green: 0x7B / 255, blue: 1, alpha: 1)
        v.keyboardDismissMode = .interactive
        v.alwaysBounceVertical = true
        v.autocapitalizationType = .sentences
        v.smartQuotesType = .no
        v.smartDashesType = .no
        v.delegate = context.coordinator
        v.textContainerInset = UIEdgeInsets(top: 12, left: 4, bottom: 24, right: 4)
        v.accessibilityLabel = "Note text"
        return v
    }

    func updateUIView(_ v: UITextView, context: Context) {
        context.coordinator.parent = self
        let font = mono ? UIFont.monospacedSystemFont(ofSize: 15, weight: .regular) : UIFont.preferredFont(forTextStyle: .body)
        if v.text != text || context.coordinator.font != font {
            context.coordinator.font = font
            let sel = v.selectedRange
            v.attributedText = Self.styled(text, font: font)
            v.typingAttributes = [.font: font, .foregroundColor: UIColor(white: 0.95, alpha: 1)]
            if NSMaxRange(sel) <= (text as NSString).length { v.selectedRange = sel }
        }
        if v.selectedRange != selection, NSMaxRange(selection) <= (text as NSString).length, !v.isFirstResponder {
            v.selectedRange = selection
        }
    }

    static func styled(_ s: String, font: UIFont) -> NSAttributedString {
        let out = NSMutableAttributedString(string: s)
        tint(out, font: font)
        return out
    }

    /// Re-applies font and mark colours in place (attribute-only edits keep the undo stack).
    static func tint(_ out: NSMutableAttributedString, font: UIFont) {
        let s = out.string
        let len = (s as NSString).length
        out.setAttributes([.font: font, .foregroundColor: UIColor(white: 0.95, alpha: 1)], range: NSRange(location: 0, length: len))
        for m in NoteText.marks(s) where m.start >= 0 && m.end <= len && m.end > m.start {
            let color = m.isLink ? UIColor(red: 0x7F / 255, green: 0xB4 / 255, blue: 1, alpha: 1)
                                 : UIColor(red: 0x3D / 255, green: 0xD6 / 255, blue: 0x8C / 255, alpha: 1)
            out.addAttribute(.foregroundColor, value: color, range: NSRange(location: m.start, length: m.end - m.start))
        }
    }

    final class Coordinator: NSObject, UITextViewDelegate {
        var parent: NoteTextView
        var font: UIFont?
        init(_ p: NoteTextView) { parent = p }

        func textViewDidChange(_ v: UITextView) {
            guard v.markedTextRange == nil else { return }      // don't restyle mid-composition (IME)
            let f = font ?? UIFont.preferredFont(forTextStyle: .body)
            v.textStorage.beginEditing()
            NoteTextView.tint(v.textStorage, font: f)
            v.textStorage.endEditing()
            parent.text = v.text
        }

        func textViewDidChangeSelection(_ v: UITextView) {
            let r = v.selectedRange
            if parent.selection != r { DispatchQueue.main.async { self.parent.selection = r } }
        }
    }
}
