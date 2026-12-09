import SwiftUI
import UniformTypeIdentifiers
import ClackpadCore

/// Personal dictionary (`user_words`) and Never Correct (`no_correct`), comma-separated
/// prefs. Kotlin source: SettingsActivity.wordListEditor.
struct WordListEditor: View {
    let key: String
    let title: String
    let blurb: String
    @EnvironmentObject var model: AppModel
    @State private var draft = ""
    @State private var problem: String?

    private var words: [String] {
        _ = model.revision
        return key == "no_correct" ? Adapters.neverWords(model.prefs) : WordListCodec.decode(model.prefs.string(key, ""))
    }

    var body: some View {
        List {
            Section {
                Text(blurb).font(.footnote).foregroundStyle(Theme.sub)
                HStack {
                    TextField("Add a word", text: $draft)
                        .textInputAutocapitalization(.never).autocorrectionDisabled()
                        .onSubmit(add)
                    Button("Add", action: add).disabled(draft.trimmingCharacters(in: .whitespaces).isEmpty)
                }
                if let problem { Text(problem).font(.caption).foregroundStyle(Theme.amber) }
            }
            Section(words.isEmpty ? "No words yet" : "\(words.count) words") {
                ForEach(words, id: \.self) { Text($0) }
                    .onDelete { idx in idx.map { words[$0] }.forEach(remove) }
            }
        }
        .navigationTitle(title)
        .toolbar { EditButton() }
    }

    private func add() {
        let w = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !w.isEmpty else { return }
        if key == "no_correct" {
            if !Adapters.addNever(model.prefs, w) { problem = "Use one word of letters and apostrophes, up to 32 characters."; return }
        } else {
            guard let next = WordListCodec.adding(w, to: model.prefs.string(key, "")) else { problem = "That word is already here, or isn't a single word."; return }
            model.write(key, next)
        }
        draft = ""; problem = nil
    }

    private func remove(_ w: String) {
        if key == "no_correct" { Adapters.removeNever(model.prefs, w) }
        else { model.write(key, WordListCodec.removing(w, from: model.prefs.string(key, ""))) }
    }
}

/// "My corrections" (typo → fix). Kotlin source: SettingsActivity.userCorrectionsEditor.
struct CorrectionsEditor: View {
    @State private var rules: [(typo: String, fix: String)] = []
    @State private var typo = ""
    @State private var fix = ""
    @State private var problem: String?

    var body: some View {
        List {
            Section {
                Text("Your own autocorrect rules: when you type the typo, Clackpad writes the fix.")
                    .font(.footnote).foregroundStyle(Theme.sub)
                TextField("Typo (e.g. teh)", text: $typo).textInputAutocapitalization(.never).autocorrectionDisabled()
                TextField("Fix (e.g. the)", text: $fix).textInputAutocapitalization(.never).autocorrectionDisabled()
                Button("Add rule") {
                    problem = Adapters.addCorrection(typo: typo, fix: fix)
                    if problem == nil { typo = ""; fix = ""; reload() }
                }
                .disabled(typo.isEmpty || fix.isEmpty)
                if let problem { Text(problem).font(.caption).foregroundStyle(Theme.amber) }
            }
            Section(rules.isEmpty ? "No corrections yet" : "\(rules.count) corrections") {
                ForEach(rules, id: \.typo) { r in
                    HStack { Text(r.typo); Image(systemName: "arrow.right").foregroundStyle(Theme.sub); Text(r.fix) }
                        .accessibilityElement(children: .combine)
                }
                .onDelete { idx in idx.map { rules[$0].typo }.forEach(Adapters.removeCorrection); reload() }
            }
        }
        .navigationTitle("My corrections")
        .toolbar { EditButton() }
        .onAppear(perform: reload)
    }

    private func reload() { rules = Adapters.loadCorrections() }
}

/// "What Clackpad learned" (VernacularStore): forget one, forget all, export, import.
struct LearnedWordsEditor: View {
    @State private var words: [(word: String, count: Int)] = []
    @State private var confirmForgetAll = false
    @State private var exporting = false
    @State private var importing = false
    @State private var message: String?

    var body: some View {
        List {
            Section {
                Text("Words you type often stop being autocorrected. Nothing is learned in password or other private fields, and nothing leaves this device.")
                    .font(.footnote).foregroundStyle(Theme.sub)
                Button("Export learned words") { exporting = true }
                Button("Import learned words") { importing = true }
                Button("Forget everything", role: .destructive) { confirmForgetAll = true }.disabled(words.isEmpty)
                if let message { Text(message).font(.caption).foregroundStyle(Theme.sub) }
            }
            Section(words.isEmpty ? "Nothing learned yet" : "\(words.count) words") {
                ForEach(words, id: \.word) { w in
                    HStack { Text(w.word); Spacer(); Text("×\(w.count)").font(.caption).foregroundStyle(Theme.sub) }
                }
                .onDelete { idx in idx.map { words[$0].word }.forEach(Adapters.forgetWord); reload() }
            }
        }
        .navigationTitle("What Clackpad learned")
        .toolbar { EditButton() }
        .onAppear(perform: reload)
        .confirmationDialog("Forget every learned word?", isPresented: $confirmForgetAll, titleVisibility: .visible) {
            Button("Forget all", role: .destructive) { Adapters.forgetAllLearned(); reload() }
        }
        .fileExporter(isPresented: $exporting, document: JSONFile(text: Adapters.exportLearned()),
                      contentType: .json, defaultFilename: "clackpad-learned-words.json") { _ in }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.json, .plainText]) { r in
            guard case let .success(url) = r else { return }
            let s = url.startAccessingSecurityScopedResource()
            defer { if s { url.stopAccessingSecurityScopedResource() } }
            guard let text = try? String(contentsOf: url) else { message = "Couldn't read that file."; return }
            message = Adapters.importLearned(text) ? "Imported." : "That file has no learned words."
            reload()
        }
    }

    private func reload() { words = Adapters.learnedWords() }
}

/// Ctrl and Ctrl+Shift letter mapping (`ctrl_combos` / `ctrl_shift_combos`: JSON letter → action).
struct CtrlCombosEditor: View {
    let shiftTier: Bool
    @EnvironmentObject var model: AppModel

    private var key: String { shiftTier ? "ctrl_shift_combos" : "ctrl_combos" }
    private var commands: [(action: String, label: String)] {
        shiftTier ? CtrlComboCodec.ctrlShiftCommands : CtrlComboCodec.ctrlCommands.map { ($0.action, $0.label) }
    }

    var body: some View {
        let map = CtrlComboCodec.letters(model.prefs.string(key, ""), shiftTier: shiftTier)
        List {
            Section {
                Text(shiftTier ? "Hold Ctrl and Shift, then a letter, to run a command." : "Hold Ctrl, then a letter. Each letter runs one command.")
                    .font(.footnote).foregroundStyle(Theme.sub)
            }
            ForEach(commands, id: \.action) { c in
                Picker(c.label, selection: Binding(get: { map[c.action] ?? "" }, set: { l in
                    model.write(key, CtrlComboCodec.assign(l, to: c.action, in: map, order: commands.map(\.action)).json)
                })) {
                    Text("None").tag("")
                    ForEach("abcdefghijklmnopqrstuvwxyz".map(String.init), id: \.self) { Text($0.uppercased()).tag($0) }
                }
            }
            Section { Button("Reset to defaults", role: .destructive) { model.write(key, nil) } }
        }
        .navigationTitle(shiftTier ? "Ctrl+Shift Shortcuts" : "Ctrl Key Combos")
    }
}

/// Text snippets (`snippets`: "shortcut=expansion" lines).
struct SnippetsEditor: View {
    @EnvironmentObject var model: AppModel
    @State private var shortcut = ""
    @State private var expansion = ""

    var body: some View {
        let items = SnippetsCodec.decode(model.prefs.string("snippets", ""))
        List {
            Section {
                Text("Type a shortcut and Clackpad offers its expansion in the suggestion strip.")
                    .font(.footnote).foregroundStyle(Theme.sub)
                TextField("Shortcut (e.g. addr)", text: $shortcut).textInputAutocapitalization(.never).autocorrectionDisabled()
                TextField("Expands to", text: $expansion, axis: .vertical)
                Button("Add snippet") {
                    let k = shortcut.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: "=", with: "")
                    let v = expansion.replacingOccurrences(of: "\n", with: " ").trimmingCharacters(in: .whitespaces)
                    guard !k.isEmpty, !v.isEmpty else { return }
                    model.write("snippets", SnippetsCodec.encode(items.filter { $0.shortcut != k } + [(k, v)]))
                    shortcut = ""; expansion = ""
                }
            }
            Section(items.isEmpty ? "No snippets yet" : "\(items.count) snippets") {
                ForEach(Array(items.enumerated()), id: \.offset) { _, s in
                    VStack(alignment: .leading) { Text(s.shortcut).bold(); Text(s.expansion).font(.caption).foregroundStyle(Theme.sub) }
                }
                .onDelete { idx in
                    model.write("snippets", SnippetsCodec.encode(items.enumerated().filter { !idx.contains($0.offset) }.map(\.element)))
                }
            }
        }
        .navigationTitle("Snippets")
        .toolbar { EditButton() }
    }
}

/// Trackpad Row editor (`row_items`). Kotlin source: SettingsActivity.rowEditor (drag to
/// reorder, swipe to remove, + to add; at most 4 tiles each side of the pad).
struct RowItemsEditor: View {
    @EnvironmentObject var model: AppModel
    @State private var problem: String?

    private var items: [String] {
        _ = model.revision
        return RowItemsCodec.current(rowItems: model.prefs.string("row_items", ""), stripOrder: model.prefs.optionalString("strip_order"))
    }

    var body: some View {
        List {
            Section {
                Text("Drag to reorder, swipe to remove, tap + to add. Up to 4 tiles fit on each side of the trackpad.")
                    .font(.footnote).foregroundStyle(Theme.sub)
                if let problem { Text(problem).font(.caption).foregroundStyle(Theme.amber) }
            }
            Section("In the row") {
                ForEach(Array(items.enumerated()), id: \.offset) { _, t in
                    Label(RowItemsCodec.label(t), systemImage: RowItemsCodec.symbol(t))
                        .foregroundStyle(t == "pad" ? Theme.accent : Theme.fg)
                        .deleteDisabled(t == "pad")
                }
                .onMove { from, to in
                    guard let f = from.first else { return }
                    let dest = to > f ? to - 1 : to
                    if let next = RowItemsCodec.moving(from: f, to: dest, in: items) { save(next) }
                    else { problem = "Up to 4 tiles fit on each side of the trackpad." }
                }
                .onDelete { idx in if let i = idx.first { save(RowItemsCodec.removing(at: i, from: items)) } }
            }
            Section("Add") {
                ForEach(RowItemsCodec.allTokens.filter { !items.contains($0) && $0 != "pad" }, id: \.self) { t in
                    Button {
                        if let next = RowItemsCodec.adding(t, to: items) { save(next) }
                        else { problem = "The row is full. Remove a tile first." }
                    } label: { Label(RowItemsCodec.label(t), systemImage: "plus.circle") }
                }
            }
            Section { Button("Reset to default", role: .destructive) { model.write("row_items", nil); model.write("strip_order", nil) } }
        }
        .environment(\.editMode, .constant(.active))
        .navigationTitle("Trackpad Row")
    }

    private func save(_ list: [String]) {
        problem = nil
        model.write("row_items", RowItemsCodec.encode(list))
        model.write("strip_order", nil)
    }
}

/// Custom grid (`custom_grid`: JSON rows of letters or `|`-separated cells). Kotlin source:
/// SettingsActivity.customGridEditor; validation wording from KbConfig.validateCustomGrid.
struct CustomGridEditor: View {
    @EnvironmentObject var model: AppModel
    @State private var rows: [String] = []

    var body: some View {
        let (ok, msg) = CustomGridCodec.validate(rows.filter { !$0.isEmpty })
        List {
            Section {
                Text("One row per line. Letters A–Z, each exactly once; use | between cells to place space, bksp, enter or shift. If a letter is missing the board falls back to Staggered.")
                    .font(.footnote).foregroundStyle(Theme.sub)
                Label(msg, systemImage: ok ? "checkmark.circle" : "exclamationmark.triangle")
                    .foregroundStyle(ok ? Color(hex: "#3DDC84") : Theme.amber)
            }
            Section("Rows") {
                ForEach(rows.indices, id: \.self) { i in
                    TextField("Row \(i + 1)", text: Binding(get: { rows[i] }, set: { rows[i] = $0.uppercased().replacingOccurrences(of: "SPACE", with: "space")
                        .replacingOccurrences(of: "BKSP", with: "bksp").replacingOccurrences(of: "ENTER", with: "enter").replacingOccurrences(of: "SHIFT", with: "shift") }))
                        .font(.body.monospaced()).textInputAutocapitalization(.characters).autocorrectionDisabled()
                }
                .onDelete { rows.remove(atOffsets: $0) }
                Button("Add row") { rows.append("") }.disabled(rows.count >= 6)
            }
            Section {
                Button("Save and use Custom Grid") {
                    model.write("layout_geometry", "custom")
                    model.write("custom_grid", CustomGridCodec.encode(rows.filter { !$0.isEmpty }))
                }
                .disabled(!ok)
                Button("Start from my layout") {
                    rows = CustomGridCodec.defaultGrid(layout: model.prefs.string("layout", "qwerty"),
                                                       ortho: model.prefs.string("layout_geometry", "staggered") == "ortho")
                }
            }
        }
        .navigationTitle("Custom Grid")
        .onAppear {
            rows = CustomGridCodec.decode(model.prefs.string("custom_grid", ""))
                ?? CustomGridCodec.defaultGrid(layout: model.prefs.string("layout", "qwerty"), ortho: false)
        }
    }
}

/// A text document for fileExporter.
struct JSONFile: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    var text: String
    init(text: String) { self.text = text }
    init(configuration: ReadConfiguration) throws {
        text = configuration.file.regularFileContents.flatMap { String(data: $0, encoding: .utf8) } ?? ""
    }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: Data(text.utf8))
    }
}
