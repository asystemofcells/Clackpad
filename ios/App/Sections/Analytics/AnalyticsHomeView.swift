import SwiftUI
import Charts
import UniformTypeIdentifiers
import ClackpadCore

/// Typing analytics: consent, dashboard (KPIs, range, tiles with Swift Charts), insights, word graph, export, delete, switches.
/// Kotlin source: AnalyticsActivity.kt (+ AnalyticsCharts.kt; the analytics-viz WebView kit is replaced by Swift Charts).
struct AnalyticsHomeView: View {
    @StateObject private var vm = AnalyticsModel()
    @State private var consentWords = false
    @State private var snack: SnackMessage? = nil
    @State private var confirmDeleteWords = false
    @State private var confirmDeleteAll = false
    @State private var exportChoice = false
    @State private var exportDoc: BinaryFileDocument? = nil
    @State private var exportType: UTType = .json
    @State private var exportName = ""
    @State private var showExporter = false
    @State private var shareItem: SharedFile? = nil
    @State private var showGraph = false
    @State private var openNote: String? = nil
    @State private var showNote = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                switch vm.stage {
                case .loading: ProgressView().frame(maxWidth: .infinity).padding(.top, 60)
                case .consent: consent
                case .off: off
                case .dashboard: dashboard
                }
            }
            .padding(14)
        }
        .navigationTitle("Analytics")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if vm.stage == .dashboard {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button { showGraph = true } label: { Image(systemName: "point.3.connected.trianglepath.dotted") }
                        .accessibilityLabel("Word graph")
                }
            }
        }
        .navigationDestination(isPresented: $showGraph) { AnalyticsGraphView(view: vm.view) }
        .navigationDestination(isPresented: $showNote) {
            if let id = openNote { NoteEditorView(target: .existing(id)) { _ in } }
        }
        .confirmationDialog("Delete words?", isPresented: $confirmDeleteWords, titleVisibility: .visible) {
            Button("Delete words", role: .destructive) { vm.run { SectionsData.analyticsDeleteWords() } }
        } message: {
            Text("This removes your most-used words, spelling mistakes, lookup terms, emoji and shortcut names. The counts (speed, sessions, languages, totals) stay.")
        }
        .confirmationDialog("Delete all analytics data?", isPresented: $confirmDeleteAll, titleVisibility: .visible) {
            Button("Delete all", role: .destructive) { vm.run { SectionsData.analyticsDeleteAll() } }
        } message: {
            Text("Everything analytics has counted is removed from this phone, including test results. Collection stays on or off as you set it.")
        }
        .confirmationDialog("Export analytics", isPresented: $exportChoice, titleVisibility: .visible) {
            Button("Save JSON…") { save(json: true) }
            Button("Save CSV…") { save(json: false) }
            Button("Share JSON") { share(json: true) }
            Button("Share CSV") { share(json: false) }
        }
        .fileExporter(isPresented: $showExporter, document: exportDoc, contentType: exportType, defaultFilename: exportName) { r in
            if case .success = r { snack = SnackMessage(text: "Exported.") }
        }
        .sheet(item: $shareItem) { f in ActivityShareSheet(items: [f.url]) }
        .snackBar($snack)
        .onAppear { vm.reload() }
        .sectionScreen()
    }

    // MARK: consent / off

    private var consent: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Before anything is counted").font(.title3.bold()).foregroundColor(SectionsTheme.fg)
            SectionCard {
                VStack(alignment: .leading, spacing: 8) {
                    bullet("Counts words and speed on this phone only")
                    bullet("Never in password or incognito fields")
                    bullet("Delete or export any time")
                }
            }
            SectionCard { Toggle("Also remember which words", isOn: $consentWords).tint(SectionsTheme.accent) }
            PillButton(title: "Turn on analytics", primary: true) {
                SectionsData.setAnalyticsOn(true)
                SectionsData.setAnalyticsWordLevel(consentWords)
                vm.reload()
            }
            .accessibilityHint("Turn on analytics and start counting")
            PillButton(title: "Not now") { SectionsData.setAnalyticsConsentSeen(); vm.reload() }
                .accessibilityHint("Keep analytics off")
        }
    }

    private func bullet(_ s: String) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Text("•").foregroundColor(SectionsTheme.accent)
            Text(s).foregroundColor(SectionsTheme.fg)
        }
    }

    private var off: some View {
        SectionCard(title: "Analytics is off") {
            PillButton(title: "Set up analytics", primary: true) {
                vm.forceConsent = true
                vm.reload()
            }
            .accessibilityHint("Show the explanation and the switch")
        }
    }

    // MARK: dashboard

    @ViewBuilder private var dashboard: some View {
        let v = vm.view
        if !v.collecting {
            HStack {
                Text("Collection is paused").bold().foregroundColor(SectionsTheme.fg)
                Spacer()
                AccentTextButton(title: "Resume") { SectionsData.setAnalyticsOn(true); vm.reload() }
            }
            .padding(12)
            .background(RoundedRectangle(cornerRadius: 12).fill(SectionsTheme.warn.opacity(0.18)))
        }
        ForEach(v.insights) { i in insight(i) }
        kpis(v)
        Picker("Range", selection: Binding(get: { vm.view.rangeDays }, set: { d in SectionsData.setAnalyticsRange(d); vm.reload() })) {
            Text("7 days").tag(7); Text("30 days").tag(30); Text("90 days").tag(90)
        }
        .pickerStyle(.segmented)
        typingTile(v)
        wordsTile(v)
        mistakesTile(v)
        lookupsTile(v)
        appsTile(v)
        languagesTile(v)
        testsTile(v)
        ownTile(v)
        activityTile(v)
        dataTile(v)
    }

    private func kpis(_ v: AnalyticsView) -> some View {
        HStack(spacing: 8) {
            kpi(v.wpmAverage.map { String(format: "%.0f", $0) } ?? "–", "WPM",
                v.wpmAverage.map { "Typing speed: \(Int($0)) words per minute" } ?? "Typing speed: not enough typing yet")
            kpi("\(v.words)", "Words", "Words typed: \(v.words)")
            kpi("\(v.sessions)", "Sessions", "Keyboard sessions: \(v.sessions)")
            kpi("\(v.fixesApplied)", "Fixed", "Mistakes fixed by autocorrect: \(v.fixesApplied)")
        }
    }

    private func kpi(_ value: String, _ label: String, _ a11y: String) -> some View {
        VStack(spacing: 2) {
            Text(value).font(.system(size: 20, weight: .bold)).foregroundColor(SectionsTheme.fg).minimumScaleFactor(0.6).lineLimit(1)
            Text(label).font(.caption).foregroundColor(SectionsTheme.sub)
        }
        .frame(maxWidth: .infinity).padding(.vertical, 10)
        .background(RoundedRectangle(cornerRadius: 14).fill(SectionsTheme.card))
        .accessibilityElement(children: .ignore).accessibilityLabel(a11y)
    }

    private func insight(_ i: AnalyticsView.Insight) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(i.headline).bold().foregroundColor(SectionsTheme.fg)
            if !i.detail.isEmpty { Text(i.detail).font(.subheadline).foregroundColor(SectionsTheme.sub) }
            HStack(spacing: 14) {
                if i.canAdd {
                    AccentTextButton(title: "Add to my words") {
                        snack = SnackMessage(text: SectionsData.insightAdd(i) ? "Added “\(i.term)”." : "Already in your words.")
                    }
                }
                if i.canNote {
                    AccentTextButton(title: "Save as note") {
                        if let n = SectionsData.insightNote(i) { openNote = n.id; showNote = true }
                    }
                }
                AccentTextButton(title: "Snooze") { SectionsData.insightSnooze(i); vm.reload() }
                AccentTextButton(title: "Dismiss") { SectionsData.insightDismiss(i); vm.reload() }
            }
            .font(.subheadline)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 14).fill(SectionsTheme.card2))
    }

    // MARK: tiles

    private func empty(_ s: String = "No data yet.") -> some View {
        Text(s).font(.subheadline).foregroundColor(SectionsTheme.sub)
    }

    @ViewBuilder private func typingTile(_ v: AnalyticsView) -> some View {
        SectionCard(title: "Typing speed") {
            let pts = v.wpmSeries.filter { $0.value != nil }
            if pts.isEmpty { empty() } else {
                Chart(pts) { p in
                    LineMark(x: .value("Day", p.date, unit: .day), y: .value("WPM", p.value ?? 0))
                        .foregroundStyle(SectionsTheme.accent)
                    PointMark(x: .value("Day", p.date, unit: .day), y: .value("WPM", p.value ?? 0))
                        .foregroundStyle(SectionsTheme.accent).symbolSize(16)
                }
                .frame(height: 160)
                .accessibilityLabel("Typing speed per day in words per minute")
                HStack {
                    if let b = v.wpmBest { Text("Best burst \(Int(b)) WPM") }
                    Spacer()
                    Text("\(v.activeMinutes) active min")
                }
                .font(.caption).foregroundColor(SectionsTheme.sub)
            }
        }
    }

    @ViewBuilder private func barList(_ rows: [AnalyticsView.Count], color: Color, label: String) -> some View {
        Chart(rows) { r in
            BarMark(x: .value("Count", Int(r.count)), y: .value(label, r.label))
                .foregroundStyle(r.personal ? SectionsTheme.green : color)
        }
        .chartYAxis { AxisMarks { _ in AxisValueLabel() } }
        .frame(height: CGFloat(max(rows.count, 1)) * 24 + 20)
    }

    @ViewBuilder private func wordsTile(_ v: AnalyticsView) -> some View {
        SectionCard(title: "Top words") {
            if !v.wordLevel { empty("Words are off") }
            else if v.topWords.isEmpty { empty() }
            else { barList(Array(v.topWords.prefix(10)), color: SectionsTheme.blue, label: "Word") }
        }
    }

    @ViewBuilder private func mistakesTile(_ v: AnalyticsView) -> some View {
        SectionCard(title: "Mistakes") {
            if v.mistakes.isEmpty { empty() } else {
                Chart {
                    ForEach(v.mistakes.prefix(8)) { m in
                        BarMark(x: .value("Times", Int(max(0, m.applied - m.reverted))), y: .value("Typo", "\(m.typo) → \(m.fix)"))
                            .foregroundStyle(by: .value("Kind", "Kept"))
                        BarMark(x: .value("Times", Int(m.reverted)), y: .value("Typo", "\(m.typo) → \(m.fix)"))
                            .foregroundStyle(by: .value("Kind", "Reverted"))
                    }
                }
                .chartForegroundStyleScale(["Kept": SectionsTheme.green, "Reverted": SectionsTheme.amber])
                .frame(height: CGFloat(min(v.mistakes.count, 8)) * 26 + 40)
                .accessibilityLabel("Autocorrect fixes you kept and fixes you reverted")
                Text("\(v.fixesApplied) fixed, \(v.fixesReverted) reverted").font(.caption).foregroundColor(SectionsTheme.sub)
            }
        }
    }

    @ViewBuilder private func lookupsTile(_ v: AnalyticsView) -> some View {
        SectionCard(title: "Lookups") {
            if v.lookups.isEmpty { empty() } else {
                FlowLayout(spacing: 6) {
                    ForEach(v.lookups.prefix(12)) { l in
                        NavigationLink { DictionaryHomeView(word: l.label) } label: {
                            Text("\(l.label) ×\(l.count)").font(.system(size: 13.5)).padding(.horizontal, 10).padding(.vertical, 6)
                                .background(Capsule().fill(SectionsTheme.seg)).foregroundColor(SectionsTheme.fg)
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder private func appsTile(_ v: AnalyticsView) -> some View {
        SectionCard(title: "Apps") {
            if v.apps.isEmpty { empty("iOS does not tell keyboards which app they are typing in.") } else {
                Chart(v.apps.prefix(8)) { a in
                    BarMark(x: .value("Sessions", Int(a.sessions)), y: .value("App", a.name)).foregroundStyle(SectionsTheme.teal)
                }
                .frame(height: CGFloat(min(v.apps.count, 8)) * 24 + 20)
            }
        }
    }

    @ViewBuilder private func languagesTile(_ v: AnalyticsView) -> some View {
        SectionCard(title: "Languages") {
            if v.languages.isEmpty { empty() } else {
                Chart(v.languages) { l in
                    BarMark(x: .value("Share", l.share * 100), y: .value("Language", l.label))
                        .foregroundStyle(SectionsTheme.pink)
                        .annotation(position: .trailing) { Text("\(Int((l.share * 100).rounded()))%").font(.caption2).foregroundColor(SectionsTheme.sub) }
                }
                .chartXScale(domain: 0...100)
                .frame(height: CGFloat(v.languages.count) * 24 + 20)
                .accessibilityLabel("Share of your words by language")
            }
        }
    }

    @ViewBuilder private func testsTile(_ v: AnalyticsView) -> some View {
        SectionCard(title: "Tests") {
            let all = (v.tests + v.games).sorted { $0.ts < $1.ts }
            if all.isEmpty { empty("Take a test to see your speed here.") } else {
                Chart(all) { t in
                    PointMark(x: .value("When", Date(timeIntervalSince1970: TimeInterval(t.ts) / 1000)), y: .value("WPM", t.wpm))
                        .foregroundStyle(by: .value("Kind", t.kind == "game" ? "Game" : "Test"))
                }
                .chartForegroundStyleScale(["Test": SectionsTheme.accent, "Game": SectionsTheme.amber])
                .frame(height: 140)
                .accessibilityLabel("Speed test results, oldest to newest")
            }
            HStack(spacing: 10) {
                NavigationLink { TypingGameView() } label: { Text("Test").bold().foregroundColor(SectionsTheme.accent) }
                    .accessibilityHint("Open the typing speed test")
                NavigationLink { CultureGameView() } label: { Text("Game").bold().foregroundColor(SectionsTheme.accent) }
            }
        }
    }

    @ViewBuilder private func ownTile(_ v: AnalyticsView) -> some View {
        SectionCard(title: "Own words") {
            if v.ownWords.isEmpty { empty() } else {
                FlowLayout(spacing: 6) { ForEach(v.ownWords.prefix(20)) { w in WordChip(text: w.label, tappable: false, color: SectionsTheme.green) } }
            }
        }
    }

    @ViewBuilder private func activityTile(_ v: AnalyticsView) -> some View {
        SectionCard(title: "Activity") {
            let last = Array(v.sessionsPerDay.suffix(14))
            if last.allSatisfy({ ($0.value ?? 0) == 0 }) { empty() } else {
                Chart(last) { p in
                    BarMark(x: .value("Day", p.date, unit: .day), y: .value("Sessions", p.value ?? 0)).foregroundStyle(SectionsTheme.blue)
                }
                .frame(height: 120)
                .accessibilityLabel("Keyboard sessions per day, last 14 days")
                Text("Streak \(v.streak) day\(v.streak == 1 ? "" : "s") · \(v.activeDays) active").font(.caption).foregroundColor(SectionsTheme.sub)
            }
        }
    }

    @ViewBuilder private func dataTile(_ v: AnalyticsView) -> some View {
        SectionCard(title: "Your data") {
            VStack(alignment: .leading, spacing: 10) {
                Text("Stored on this phone only." + (v.dataSpan.map { " \($0)." } ?? "")).font(.subheadline).foregroundColor(SectionsTheme.sub)
                Toggle("Count typing", isOn: vm.binding(\.on) { SectionsData.setAnalyticsOn($0) })
                Toggle("Remember which words", isOn: vm.binding(\.wordLevel) { SectionsData.setAnalyticsWordLevel($0) })
                    .disabled(!vm.flags.on)
                Toggle("Use frequent words in suggestions", isOn: vm.binding(\.useWords) { SectionsData.setAnalyticsUseWords($0) })
                    .disabled(!vm.flags.wordLevel)
                Toggle("Hide common words", isOn: vm.binding(\.hideCommon) { SectionsData.setAnalyticsHideCommon($0) })
                HStack(spacing: 10) {
                    PillButton(title: "Export…") { exportChoice = true }
                    PillButton(title: "Delete words", danger: true) { confirmDeleteWords = true }
                    PillButton(title: "Delete all", danger: true) { confirmDeleteAll = true }
                }
            }
            .tint(SectionsTheme.accent)
            .foregroundColor(SectionsTheme.fg)
        }
    }

    // MARK: export

    private func exportData(json: Bool) -> (Data, String) {
        let stamp = ISO8601DateFormatter.string(from: Date(), timeZone: .current, formatOptions: [.withFullDate])
        return json ? (SectionsData.analyticsExportJSON(), "clackpad-analytics-\(stamp).json")
                    : (SectionsData.analyticsExportCSV(), "clackpad-analytics-\(stamp).csv")
    }

    private func save(json: Bool) {
        let (d, name) = exportData(json: json)
        exportDoc = BinaryFileDocument(data: d)
        exportType = json ? .json : .commaSeparatedText
        exportName = name
        showExporter = true
    }

    private func share(json: Bool) {
        let (d, name) = exportData(json: json)
        if let u = SectionsExports.temporaryFile(named: name, data: d) { shareItem = SharedFile(url: u) }
    }
}

/// Analytics screen state.
@MainActor
final class AnalyticsModel: ObservableObject {
    enum Stage { case loading, consent, off, dashboard }
    struct Flags { var on = false; var wordLevel = false; var useWords = false; var hideCommon = true }
    @Published private(set) var stage: Stage = .loading
    @Published private(set) var view = AnalyticsView()
    @Published private(set) var flags = Flags()
    var forceConsent = false

    func reload() {
        Task {
            let (v, f, seen) = await Task.detached(priority: .userInitiated) { () -> (AnalyticsView, Flags, Bool) in
                let f = Flags(on: SectionsData.analyticsOn, wordLevel: SectionsData.analyticsWordLevel,
                              useWords: SectionsData.analyticsUseWords, hideCommon: SectionsData.analyticsHideCommon)
                return (SectionsData.analytics(), f, SectionsData.analyticsConsentSeen)
            }.value
            view = v
            flags = f
            if forceConsent && !f.on { stage = .consent; forceConsent = false }
            else if !f.on && !v.hasData { stage = seen ? .off : .consent }
            else { stage = .dashboard }
        }
    }

    func run(_ work: @escaping () -> Void) {
        Task { await Task.detached { work() }.value; reload() }
    }

    func binding(_ key: WritableKeyPath<Flags, Bool>, _ write: @escaping (Bool) -> Void) -> Binding<Bool> {
        Binding(get: { self.flags[keyPath: key] }, set: { v in self.flags[keyPath: key] = v; write(v); self.reload() })
    }
}

/// The user's word graph: top words (blue), their own words on a hub (green), typos with the fix kept (grey arrow)
/// or reverted (amber arrow). Kotlin source: AnalyticsGraph.kt + AnalyticsGraphActivity.kt; drawn with WordGraphView.
struct AnalyticsGraphView: View {
    let view: AnalyticsView
    @State private var lookUp: String? = nil
    @State private var showLookUp = false

    var body: some View {
        WordGraphView(model: Self.model(view), searchPrompt: "Word", emptyText: "Nothing counted yet.") { n in
            lookUp = n.label; showLookUp = true
        }
            .navigationDestination(isPresented: $showLookUp) { if let w = lookUp { DictionaryHomeView(word: w) } }
            .navigationTitle("Word graph")
            .navigationBarTitleDisplayMode(.inline)
            .sectionScreen()
    }

    static func model(_ v: AnalyticsView) -> WordGraphModel {
        var ids: [String: Int] = [:]
        var nodes: [WordGraphModel.Node] = []
        var edges: [WordGraphModel.Edge] = []
        let busiest = max(1, ([v.topWords.first?.count ?? 1] + v.mistakes.map(\.applied)).max() ?? 1)
        func tier(_ n: Int64) -> Int { max(1, 9 - Int(9 * log(Double(n) + 1) / log(Double(busiest) + 1))) }
        func add(_ key: String, _ node: (Int) -> WordGraphModel.Node) -> Int {
            if let i = ids[key] { return i }
            let i = nodes.count
            ids[key] = i
            nodes.append(node(i))
            return i
        }
        for w in v.topWords {
            _ = add("w:" + w.label.lowercased()) { .init(id: $0, label: w.label, shape: .circle, color: SectionsTheme.blue, tier: tier(w.count), detail: "Typed \(w.count) times", openLabel: "Look up") }
        }
        if !v.ownWords.isEmpty {
            let hub = add("hub") { .init(id: $0, label: "your words", shape: .diamond, color: SectionsTheme.amber, tier: 1, detail: "") }
            for w in v.ownWords {
                let i = add("p:" + w.label.lowercased()) { .init(id: $0, label: w.label, shape: .triangle, color: SectionsTheme.green, tier: tier(w.count), detail: "Your word", openLabel: "Look up") }
                edges.append(.init(a: i, b: hub, style: .dashed))
            }
        }
        for m in v.mistakes {
            let t = add("t:" + m.typo) { .init(id: $0, label: m.typo, shape: .ellipse, color: SectionsTheme.pink, tier: tier(m.applied), detail: "Fixed \(m.applied)×, reverted \(m.reverted)×", openLabel: nil) }
            let f = ids["w:" + m.fix.lowercased()] ?? add("w:" + m.fix.lowercased()) { .init(id: $0, label: m.fix, shape: .circle, color: SectionsTheme.blue, tier: 6, detail: "", openLabel: "Look up") }
            edges.append(.init(a: t, b: f, style: m.reverted > m.applied / 2 ? .amberArrow : .arrow))
        }
        return WordGraphModel(nodes: nodes, edges: edges)
    }
}
