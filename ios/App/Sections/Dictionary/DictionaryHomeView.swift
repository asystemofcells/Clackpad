import SwiftUI
import UIKit
import AVFoundation
import ClackpadCore

/// Dictionary & Thesaurus: search, Define / Similar, word chips, Wordbook, word of the day, Review, word map.
/// Kotlin source: DictionaryActivity.kt (+ DictEntryRenderer for the entry layout).
struct DictionaryHomeView: View {
    private let initialWord: String?
    private let initialFocus: Bool

    init() { self.init(word: nil, focusSearch: false) }
    /// Deep links: `clackpad://dictionary?word=…` and `?focus=search`.
    init(word: String?, focusSearch: Bool = false) {
        initialWord = word
        initialFocus = focusSearch
    }

    @StateObject private var vm = DictionaryModel()
    @FocusState private var searchFocused: Bool
    @State private var showReview = false
    @State private var mapWord: String? = nil
    @State private var showMap = false
    @State private var confirmClear = false
    @State private var snack: SnackMessage? = nil
    @State private var fx = Prefs.shared.string("dict_landing_fx", "drift")

    var body: some View {
        VStack(spacing: 0) {
            searchBar
            DictLangTiles(selected: vm.lang) { vm.switchLang($0) }
            ZStack {
                if vm.result == nil && vm.query.isEmpty { landing } else { results }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .navigationTitle("Dictionary")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Button { showReview = true } label: {
                    HStack(spacing: 4) {
                        Image(systemName: "rectangle.stack")
                        if vm.stats.due > 0 { Text("\(vm.stats.due)").font(.caption.bold()) }
                    }
                }
                .accessibilityLabel(vm.stats.due > 0 ? "Review, \(vm.stats.due) due" : "Review")
            }
        }
        .navigationDestination(isPresented: $showReview) { ReviewView().onDisappear { vm.refreshStats() } }
        .navigationDestination(isPresented: $showMap) {
            if let w = mapWord { DictionaryMapView(word: w) { vm.open($0); showMap = false } }
        }
        .confirmationDialog("Clear the whole Wordbook?", isPresented: $confirmClear, titleVisibility: .visible) {
            Button("Clear all", role: .destructive) { vm.clearWordbook() }
        } message: { Text("Every saved word and its review progress is removed.") }
        .snackBar($snack)
        .onAppear {
            vm.start()
            if let w = initialWord, !w.isEmpty { vm.open(w) } else if initialFocus { searchFocused = true }
        }
        .sectionScreen()
    }

    // MARK: search

    private var searchBar: some View {
        HStack(spacing: 8) {
            if vm.canGoBack {
                Button { vm.back() } label: { Image(systemName: "chevron.backward") }
                    .accessibilityLabel("Previous word")
            }
            HStack {
                Image(systemName: "magnifyingglass").foregroundColor(SectionsTheme.sub)
                TextField("Look up a word", text: $vm.query)
                    .focused($searchFocused)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.search)
                    .onSubmit { vm.open(vm.query) }
                if !vm.query.isEmpty {
                    Button { vm.query = ""; vm.result = nil } label: { Image(systemName: "xmark.circle.fill").foregroundColor(SectionsTheme.sub) }
                        .accessibilityLabel("Clear search")
                }
            }
            .padding(10)
            .background(RoundedRectangle(cornerRadius: 12).fill(SectionsTheme.card))
        }
        .padding(.horizontal, 14).padding(.vertical, 8)
    }

    // MARK: landing

    private var landing: some View {
        ZStack {
            if fx != "off" {
                WordDriftBackdrop(mode: fx == "matrix" ? .matrix(green: false) : fx == "matrix_green" ? .matrix(green: true) : .drift,
                                  words: vm.wordbook.map(\.word), active: true)
                    .opacity(0.35)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if let w = vm.wordOfDay, let word = w.word {
                        SectionCard(title: "Word of the day") {
                            Button { vm.open(word, lang: MultiLangDict.english) } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(word).font(.system(size: 22, weight: .bold)).foregroundColor(SectionsTheme.fg)
                                    if let s = w.senses.first {
                                        Text("\(s.pos)  \(s.gloss)").font(.subheadline).foregroundColor(SectionsTheme.sub).lineLimit(3)
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    statsStrip
                    if vm.stats.due > 0 { PillButton(title: "Review \(vm.stats.due) due", primary: true) { showReview = true } }
                    wordbookList
                    fxPicker
                }
                .padding(14)
            }
        }
    }

    private var statsStrip: some View {
        HStack(spacing: 0) {
            stat("\(vm.stats.learned)", "learned")
            stat("\(vm.stats.total)", "in Wordbook")
            stat("\(vm.stats.due)", "due")
        }
        .padding(.vertical, 10)
        .background(RoundedRectangle(cornerRadius: 14).fill(SectionsTheme.card))
    }

    private func stat(_ n: String, _ label: String) -> some View {
        VStack(spacing: 2) {
            Text(n).font(.system(size: 20, weight: .bold)).foregroundColor(SectionsTheme.fg)
            Text(label).font(.caption).foregroundColor(SectionsTheme.sub)
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
    }

    @ViewBuilder private var wordbookList: some View {
        SectionCard(title: "Wordbook") {
            if vm.wordbook.isEmpty {
                Text("Words you look up land here so you can review them later.").font(.subheadline).foregroundColor(SectionsTheme.sub)
            } else {
                VStack(spacing: 0) {
                    ForEach(vm.wordbook) { e in
                        HStack {
                            Button { vm.open(e.word, lang: e.lang) } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(e.word).foregroundColor(SectionsTheme.fg)
                                    Text("\(e.stateLabel) · \(WidgetishDue.label(e.dueAt))").font(.caption).foregroundColor(SectionsTheme.sub)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .buttonStyle(.plain)
                            Button { vm.remove(e.word) } label: { Image(systemName: "xmark").foregroundColor(SectionsTheme.sub) }
                                .buttonStyle(.plain)
                                .accessibilityLabel("Remove \(e.word)")
                        }
                        .padding(.vertical, 8)
                        Divider().background(SectionsTheme.border)
                    }
                    AccentTextButton(title: "Clear all") { confirmClear = true }
                        .frame(maxWidth: .infinity, alignment: .trailing)
                        .padding(.top, 6)
                }
            }
        }
    }

    private var fxPicker: some View {
        HStack {
            Text("Backdrop").font(.caption).foregroundColor(SectionsTheme.sub)
            Picker("Backdrop", selection: $fx) {
                Text("Drift").tag("drift")
                Text("Matrix").tag("matrix")
                Text("Green").tag("matrix_green")
                Text("Off").tag("off")
            }
            .pickerStyle(.segmented)
            .onChange(of: fx) { Prefs.shared.set("dict_landing_fx", $0) }
        }
    }

    // MARK: results

    @ViewBuilder private var results: some View {
        if let r = vm.result, r.found {
            DictEntryView(result: r, mode: $vm.mode, inWordbook: vm.inWordbook,
                          onWord: { vm.open($0) },
                          onToggleWordbook: { vm.toggleWordbook() },
                          onMap: { mapWord = r.word; showMap = true },
                          onCopy: { UIPasteboard.general.string = r.word; snack = SnackMessage(text: "Copied.") })
        } else if let r = vm.result {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text("No entry for “\(r.asked)”.").foregroundColor(SectionsTheme.fg)
                    if !SectionsData.hasLanguagePack(r.lang) {
                        Text("The \(MultiLangDict.langFor(r.lang).english) dictionary is not included in this build of Clackpad.")
                            .font(.subheadline).foregroundColor(SectionsTheme.sub)
                    }
                    if !r.suggestions.isEmpty {
                        Text("Did you mean").font(.caption).foregroundColor(SectionsTheme.sub)
                        FlowLayout(spacing: 8) { ForEach(r.suggestions, id: \.self) { s in WordChip(text: s) { vm.open(s) } } }
                    }
                }
                .padding(14)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        } else {
            List(vm.completions, id: \.self) { w in
                Button(w) { vm.open(w) }.foregroundColor(SectionsTheme.fg)
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
        }
    }
}

/// Short due text for Wordbook rows.
enum WidgetishDue {
    static func label(_ dueAt: Int64) -> String {
        let now = DataClock.nowMs()
        if dueAt <= now { return "due now" }
        let mins = (dueAt - now) / 60_000
        if mins < 60 { return "due in \(max(1, mins)) min" }
        let hours = mins / 60
        if hours < 24 { return "due in \(hours) h" }
        return "due in \(hours / 24) d"
    }
}

/// Dictionary screen state: 250 ms debounced completions, a 20-word back trail, Wordbook mirror.
@MainActor
final class DictionaryModel: ObservableObject {
    enum Mode: String { case define, similar }
    @Published var query = "" { didSet { if query != oldValue && !suppress { debounce() } } }
    @Published var result: DictResult? = nil
    @Published var mode: Mode = .define
    /// The language of the word being looked up (pref `dict_lang`, shared with the keyboard's Define tab). Not the typing language.
    @Published private(set) var lang = MultiLangDict.langFor(Prefs.shared.string("dict_lang", MultiLangDict.english)).code
    @Published private(set) var completions: [String] = []
    @Published private(set) var wordbook: [WordbookRow] = []
    @Published private(set) var stats = WordbookStats(learned: 0, total: 0, due: 0)
    @Published private(set) var wordOfDay: DictResult? = nil
    @Published private(set) var inWordbook = false
    private var trail: [String] = []
    private var task: Task<Void, Never>?
    private var suppress = false
    private var started = false

    var canGoBack: Bool { trail.count > 1 }

    func start() {
        refreshStats()
        guard !started else { return }
        started = true
        Task.detached(priority: .utility) {
            let w = SectionsData.wordOfDay()
            await MainActor.run { self.wordOfDay = w }
        }
    }

    func refreshStats() {
        Task.detached(priority: .userInitiated) {
            let rows = SectionsData.wordbook()
            let s = SectionsData.wordbookStats()
            await MainActor.run { self.wordbook = rows; self.stats = s }
        }
    }

    private func debounce() {
        task?.cancel()
        let q = query
        if q.trimmingCharacters(in: .whitespaces).isEmpty { completions = []; result = nil; return }
        result = nil
        // Completions come from the English word list only.
        if lang != MultiLangDict.english { completions = []; return }
        task = Task {
            try? await Task.sleep(nanoseconds: 250_000_000)
            guard !Task.isCancelled else { return }
            let c = await Task.detached { SectionsData.completions(q) }.value
            guard !Task.isCancelled else { return }
            completions = c
        }
    }

    /// Changes the lookup language and re-runs whatever is in the box. Mirrors DictionaryActivity.switchDictLang.
    func switchLang(_ code: String) {
        let c = MultiLangDict.langFor(code).code
        guard c != lang else { return }
        lang = c
        Prefs.shared.set("dict_lang", c)
        mode = .define
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if q.isEmpty { completions = []; result = nil } else { open(q) }
    }

    /// `lang`: set only when the word must resolve in a specific language (a Wordbook history tap); the tiles follow.
    func open(_ raw: String, pushTrail: Bool = true, lang wanted: String? = nil) {
        let w = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !w.isEmpty else { return }
        task?.cancel()
        if let wanted, wanted != lang {
            lang = MultiLangDict.langFor(wanted).code
            Prefs.shared.set("dict_lang", lang)
            mode = .define
        }
        let l = lang
        suppress = true; query = w; suppress = false
        Task {
            let r = await Task.detached(priority: .userInitiated) { SectionsData.lookup(w, lang: l) }.value
            guard l == lang else { return }
            result = r
            if r.found, let word = r.word {
                if pushTrail, trail.last != word { trail.append(word); if trail.count > 20 { trail.removeFirst() } }
                Task.detached(priority: .utility) {
                    SectionsData.recordLookup(word, lang: l)
                    let has = SectionsData.wordbookContains(word, lang: l)
                    await MainActor.run { self.inWordbook = has }
                }
                refreshStats()
            }
        }
    }

    func back() {
        guard trail.count > 1 else { return }
        trail.removeLast()
        if let w = trail.last { open(w, pushTrail: false) }
    }

    func toggleWordbook() {
        guard let w = result?.word else { return }
        if inWordbook { SectionsData.wordbookRemove(w) } else { SectionsData.wordbookAdd(w, lang: result?.lang ?? lang) }
        inWordbook.toggle()
        refreshStats()
    }

    func remove(_ w: String) { SectionsData.wordbookRemove(w); refreshStats() }
    func clearWordbook() { SectionsData.wordbookClear(); refreshStats() }
}

/// One entry: headword, actions, senses grouped by part of speech (3 shown, then "N more senses"), synonym / antonym chips.
/// Similar mode leads with the thesaurus. Kotlin source: DictEntryRenderer.kt / DictionaryActivity.renderEntry.
struct DictEntryView: View {
    let result: DictResult
    @Binding var mode: DictionaryModel.Mode
    let inWordbook: Bool
    let onWord: (String) -> Void
    let onToggleWordbook: () -> Void
    let onMap: () -> Void
    let onCopy: () -> Void
    @State private var expanded = Set<String>()
    @State private var shareItem: SharedFile? = nil
    private static let speech = AVSpeechSynthesizer()

    /// The voice to say a word in: the dictionary language's own locale, never English for a Japanese word.
    static func speechLocale(_ lang: String) -> String {
        ["en": "en-US", "de": "de-DE", "fr": "fr-FR", "it": "it-IT", "es": "es-ES", "ja": "ja-JP", "ko": "ko-KR", "zh": "zh-CN", "ar": "ar-SA"][lang] ?? "en-US"
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                header
                if MultiLangDict.hasThesaurus(result.lang) {
                    Picker("Mode", selection: $mode) {
                        Text("Define").tag(DictionaryModel.Mode.define)
                        Text("Similar").tag(DictionaryModel.Mode.similar)
                    }
                    .pickerStyle(.segmented)
                }
                if !result.reading.isEmpty {
                    Text(result.reading).font(.system(size: 15)).foregroundColor(SectionsTheme.sub)
                }
                if mode == .define || !MultiLangDict.hasThesaurus(result.lang) { senses } else { similar }
                if !result.lang.isEmpty && result.lang != MultiLangDict.english { StrokeSection(word: word) }
                Text(MultiLangDict.sourceLine(result.lang)).font(.caption2).foregroundColor(SectionsTheme.sub)
            }
            .padding(14)
        }
        .sheet(item: $shareItem) { f in ActivityShareSheet(items: [f.url]) }
    }

    private var word: String { result.word ?? result.asked }

    private var header: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(word).font(.system(size: 30, weight: .bold)).foregroundColor(SectionsTheme.fg)
                .accessibilityAddTraits(.isHeader)
            if word.lowercased() != result.asked.lowercased() {
                Text("from “\(result.asked)”").font(.caption).foregroundColor(SectionsTheme.sub)
            }
            HStack(spacing: 18) {
                icon("speaker.wave.2", "Say it") {
                    let u = AVSpeechUtterance(string: word)
                    u.voice = AVSpeechSynthesisVoice(language: Self.speechLocale(result.lang))
                    Self.speech.stopSpeaking(at: .immediate)
                    Self.speech.speak(u)
                }
                icon("doc.on.doc", "Copy", onCopy)
                icon("square.and.arrow.up", "Share") { share() }
                if MultiLangDict.hasThesaurus(result.lang) { icon("point.3.connected.trianglepath.dotted", "Word map", onMap) }
                icon(inWordbook ? "bookmark.fill" : "bookmark", inWordbook ? "Remove from Wordbook" : "Add to Wordbook", onToggleWordbook)
            }
            .foregroundColor(SectionsTheme.accent)
        }
    }

    private func icon(_ name: String, _ label: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) { Image(systemName: name).font(.system(size: 18)) }
            .buttonStyle(.plain)
            .accessibilityLabel(label)
    }

    private var groups: [(pos: String, senses: [DictSenseRow])] {
        var order: [String] = []
        var by: [String: [DictSenseRow]] = [:]
        for s in result.senses {
            if by[s.pos] == nil { order.append(s.pos) }
            by[s.pos, default: []].append(s)
        }
        return order.map { ($0, by[$0] ?? []) }
    }

    private var senses: some View {
        ForEach(groups, id: \.pos) { g in
            SectionCard(title: g.pos) {
                VStack(alignment: .leading, spacing: 12) {
                    let shown = expanded.contains(g.pos) ? g.senses : Array(g.senses.prefix(3))
                    ForEach(Array(shown.enumerated()), id: \.element.id) { i, s in sense(i + 1, s) }
                    if g.senses.count > 3 && !expanded.contains(g.pos) {
                        AccentTextButton(title: "\(g.senses.count - 3) more sense\(g.senses.count - 3 == 1 ? "" : "s")") { expanded.insert(g.pos) }
                    }
                }
            }
        }
    }

    private func sense(_ n: Int, _ s: DictSenseRow) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("\(n). \(s.gloss)").foregroundColor(SectionsTheme.fg)
            ForEach(s.examples.prefix(2), id: \.self) { ex in
                Text("“\(ex)”").font(.subheadline).italic().foregroundColor(SectionsTheme.sub)
            }
            let chips = chipWords(s)
            if !chips.isEmpty {
                FlowLayout(spacing: 6) {
                    ForEach(chips, id: \.text) { c in
                        WordChip(text: c.text, tappable: c.tappable, color: c.color) { if c.tappable { onWord(c.text) } }
                    }
                }
            }
        }
    }

    /// syn + ant (not tappable) + related when fewer than 3 synonyms; at most 6.
    private struct Chip { let text: String; let tappable: Bool; let color: Color? }

    private func chipWords(_ s: DictSenseRow) -> [Chip] {
        var out = s.syn.filter { $0.lowercased() != word.lowercased() }.map { Chip(text: $0, tappable: true, color: nil) }
        out += s.ant.map { Chip(text: "≠ " + $0, tappable: false, color: SectionsTheme.bad) }
        if s.syn.count < 3 { out += s.related.map { Chip(text: $0, tappable: true, color: SectionsTheme.sub) } }
        var seen = Set<String>()
        return Array(out.filter { seen.insert($0.text).inserted }.prefix(6))
    }

    @ViewBuilder private var similar: some View {
        let syn = orderedUnique(result.senses.flatMap(\.syn)).filter { $0.lowercased() != word.lowercased() }
        let rel = orderedUnique(result.senses.flatMap(\.related)).filter { !syn.contains($0) }
        let ant = orderedUnique(result.senses.flatMap(\.ant))
        SectionCard(title: "Similar words") {
            if syn.isEmpty && rel.isEmpty { Text("No close synonyms.").foregroundColor(SectionsTheme.sub) }
            FlowLayout(spacing: 6) {
                ForEach(syn, id: \.self) { w in WordChip(text: w) { onWord(w) } }
                ForEach(rel, id: \.self) { w in WordChip(text: w, color: SectionsTheme.sub) { onWord(w) } }
            }
        }
        if !ant.isEmpty {
            SectionCard(title: "Opposites") {
                FlowLayout(spacing: 6) { ForEach(ant, id: \.self) { w in WordChip(text: w, color: SectionsTheme.bad) { onWord(w) } } }
            }
        }
    }

    private func orderedUnique(_ a: [String]) -> [String] {
        var seen = Set<String>()
        return a.filter { seen.insert($0.lowercased()).inserted }
    }

    private func share() {
        var text = word + "\n"
        for s in result.senses.prefix(5) { text += "\n\(s.pos). \(s.gloss)" }
        if let url = SectionsExports.temporaryFile(named: "\(word).txt", data: Data(text.utf8)) { shareItem = SharedFile(url: url) }
    }
}

/// The word map around one word: synonyms, related words and opposites, two hops out.
/// Android: the shared graph page (g6) fed by the thesaurus; here WordGraphView.
struct DictionaryMapView: View {
    let word: String
    let onDefine: (String) -> Void
    @State private var model: WordGraphModel? = nil

    var body: some View {
        Group {
            if let m = model {
                WordGraphView(model: m, focus: word, searchPrompt: "Word", emptyText: "No related words.") { onDefine($0.label) }
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .navigationTitle(word)
        .navigationBarTitleDisplayMode(.inline)
        .task {
            let w = word
            model = await Task.detached(priority: .userInitiated) { Self.build(w) }.value
        }
        .sectionScreen()
    }

    static func build(_ root: String) -> WordGraphModel {
        var ids: [String: Int] = [:]
        var nodes: [WordGraphModel.Node] = []
        var edges: [WordGraphModel.Edge] = []
        func node(_ w: String, _ shape: WordGraphModel.Shape, _ color: Color, _ tier: Int, _ detail: String) -> Int {
            let k = w.lowercased()
            if let i = ids[k] { return i }
            let i = nodes.count
            ids[k] = i
            nodes.append(.init(id: i, label: w, shape: shape, color: color, tier: tier, ring: tier == 0, detail: detail, openLabel: "Define"))
            return i
        }
        func expand(_ w: String, _ at: Int, hop: Int) {
            let r = SectionsData.lookup(w)
            guard r.found else { return }
            if let g = r.senses.first?.gloss { nodes[at].detail = g }
            let syn = Array(Set(r.senses.flatMap(\.syn))).sorted().prefix(hop == 0 ? 14 : 5)
            let ant = Array(Set(r.senses.flatMap(\.ant))).sorted().prefix(hop == 0 ? 6 : 2)
            let rel = Array(Set(r.senses.flatMap(\.related))).sorted().prefix(hop == 0 ? 8 : 0)
            var next: [(String, Int)] = []
            for s in syn where s.lowercased() != w.lowercased() {
                let i = node(s, .circle, SectionsTheme.accent, hop + 1, ""); edges.append(.init(a: at, b: i, style: .arrow)); next.append((s, i))
            }
            for s in ant {
                let i = node(s, .diamond, SectionsTheme.bad, hop + 2, "Opposite"); edges.append(.init(a: at, b: i, style: .amberArrow))
            }
            for s in rel {
                let i = node(s, .ellipse, SectionsTheme.sub, hop + 2, "Related"); edges.append(.init(a: at, b: i, style: .dashed))
            }
            if hop == 0 { for (s, i) in next.prefix(8) { expand(s, i, hop: 1) } }
        }
        let r0 = node(root, .circle, SectionsTheme.amber, 0, "")
        expand(root, r0, hop: 0)
        return WordGraphModel(nodes: nodes, edges: edges)
    }
}
