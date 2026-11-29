import SwiftUI
import UniformTypeIdentifiers

struct AnalyticsScreen: View {
    @Environment(\.scenePhase) private var scene
    @State private var settings = AnalyticsStorage.settings() ?? AnalyticsSettings()
    @State private var reports: [TypingAnalytics] = []
    @State private var range = 7
    @State private var hideCommon = true
    @State private var confirming: String?
    @State private var failure = false
    @State private var export: AnalyticsDocument?
    @State private var exporting = false
    @State private var snoozedInsights = AnalyticsStorage.snoozedInsights()

    private var days: [TypingAnalytics.Day] { reports.flatMap { $0.inRange(range) } }
    private var keyboard: TypingAnalytics? { reports.first }
    private var recent: [TypingAnalytics.Day] { keyboard?.inRange(range) ?? [] }
    private var tests: [TypingAnalytics.TestRun] {
        let from = Calendar.current.date(byAdding: .day, value: 1 - range, to: Calendar.current.startOfDay(for: Date())) ?? Date()
        return reports.flatMap(\.tests).filter { $0.date >= from }.sorted { $0.date > $1.date }
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if settings.enabled {
                    dashboard
                } else {
                    GroupBox {
                        VStack(alignment: .leading, spacing: 12) {
                            Text("Analytics is off").font(.title3.bold())
                            Text("Keep typing statistics on this device. You can export or delete them here.")
                            Toggle("Remember which words", isOn: Binding(get: { settings.remembersWords }, set: { setting in
                                update { $0.remembersWords = setting }
                            }))
                            Button("Turn on analytics") { update { $0.enabled = true } }
                                .buttonStyle(.borderedProminent)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                controls
            }
            .padding()
            .frame(maxWidth: 950)
            .frame(maxWidth: .infinity)
        }
        .navigationTitle("Analytics & Trends")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .navigationBarTrailing) {
                Menu {
                    Button("Export JSON") { prepareExport(as: .json) }
                    Button("Export CSV") { prepareExport(as: .commaSeparatedText) }
                } label: { Label("Export", systemImage: "square.and.arrow.up") }
            }
        }
        .task { refresh() }
        .onChange(of: scene) { if $0 == .active { refresh() } }
        .refreshable { refresh() }
        .fileExporter(isPresented: $exporting, document: export,
                      contentType: export?.type ?? .json, defaultFilename: "Clackpad Analytics") { result in
            if case .failure = result { failure = true }
        }
        .confirmationDialog("Delete analytics data?", isPresented: Binding(
            get: { confirming != nil }, set: { if !$0 { confirming = nil } }
        ), titleVisibility: .visible, presenting: confirming) { scope in
            Button(scope, role: .destructive) {
                if scope == "Delete word-level data" { deleteWords() } else { deleteAll() }
            }
        } message: { scope in
            Text(scope == "Delete word-level data" ? "Daily totals and test scores will stay." : "This clears all analytics totals and test scores.")
        }
        .alert("Analytics couldn’t save your change", isPresented: $failure) { Button("OK", role: .cancel) {} }
    }

    private var dashboard: some View {
        VStack(alignment: .leading, spacing: 14) {
            if keyboard?.days.isEmpty != false {
                Text("To see keyboard activity here, enable Allow Full Access for Clackpad in iOS Keyboard Settings, then type in a regular text field.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            KPIGrid(values: [
                ("Words", total(.words).formatted(), "text.word.spacing"),
                ("Typing speed", averageSpeed, "speedometer"),
                ("Sessions", total(.sessions).formatted(), "rectangle.and.hand.point.up.left"),
                ("Mistakes fixed", total(.corrections).formatted(), "checkmark.circle")
            ])
            Picker("Analytics range", selection: $range) {
                Text("7 days").tag(7)
                Text("30 days").tag(30)
                Text("90 days").tag(90)
            }
            .pickerStyle(.segmented)
            NavigationLink {
                AnalyticsWordGraph(words: rank(.word), repairs: rank(.mistake), learned: rank(.learnedWord))
            } label: {
                Label("Word Graph", systemImage: "point.3.connected.trianglepath.dotted")
            }
            .buttonStyle(.bordered)
            if let insight = recurringLookup {
                GroupBox {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("You looked up “\(insight.label)” \(insight.count) times this week.")
                            .font(.subheadline)
                        HStack {
                            Button("Save note") { saveLookup(insight.label) }
                            Button("Snooze") { hideInsight(insight.label, until: Date().addingTimeInterval(7 * 86_400)) }
                            Button("Dismiss") { hideInsight(insight.label, until: .distantFuture) }
                        }.buttonStyle(.bordered)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 160), alignment: .top)], alignment: .leading, spacing: 12) {
                tile("Typing speed", icon: "speedometer") {
                    if recent.contains(where: { $0.speed != nil }) {
                        sparkline(recent.map { $0.speed ?? 0 }, label: "Daily typing speed")
                        Text(speedTrend).font(.caption).foregroundStyle(.secondary)
                    } else { empty("Type 20 characters with 15 seconds of active typing in a day to see WPM.") }
                    if let best = recent.map({ $0[.bestBurst] }).max(), best > 0 {
                        Text("Best burst \(best / 10) WPM").font(.caption)
                    }
                }
                tile("Top words", icon: "textformat") {
                    rankings(rank(.word, except: hideCommon ? TypingAnalytics.commonWords : []))
                }
                tile("Learning profiles", icon: "app.badge") {
                    rankings(rank(.profile))
                    Text("Set in Keyboard tools.").font(.caption2).foregroundStyle(.secondary)
                }
                tile("Languages", icon: "globe") { rankings(rank(.language)) }
                tile("Mistakes", icon: "pencil.and.list.clipboard") {
                    if total(.corrections) > 0 {
                        let kept = 100 * max(0, total(.corrections) - total(.reversals)) / total(.corrections)
                        Text("\(kept)% of fixes kept").font(.caption)
                    }
                    rankings(rank(.mistake))
                }
                tile("Lookups", icon: "book") {
                    if total(.lookups) > 0 { Text("\(total(.lookups)) lookups").font(.caption) }
                    rankings(rank(.lookup))
                }
                tile("Tests & Culture", icon: "timer") {
                    if tests.isEmpty { empty() }
                    ForEach(tests.prefix(5)) { test in
                        HStack {
                            Text(test.kind).lineLimit(1)
                            Spacer()
                            Text("\(Int(test.netWPM)) WPM")
                        }.font(.caption)
                    }
                }
                tile("Own words & tools", icon: "sparkles") {
                    rankings(rank(.learnedWord))
                    if total(.emojiUses) > 0 { Text("\(total(.emojiUses)) emoji").font(.caption) }
                    if total(.shortcuts) > 0 { Text("\(total(.shortcuts)) shortcuts").font(.caption) }
                }
                tile("Activity", icon: "waveform.path") {
                    if total(.sessions) > 0 {
                        sparkline(recent.map { Double($0[.sessions]) }, label: "Daily keyboard sessions")
                        Text("\(wordStreak) day streak").font(.caption)
                    } else { empty() }
                    if total(.suggestions) > 0 {
                        Text("\(total(.savedKeys)) keystrokes saved").font(.caption)
                    }
                }
            }
        }
    }

    private var controls: some View {
        GroupBox("Your data") {
            VStack(alignment: .leading, spacing: 12) {
                if settings.enabled {
                    Toggle("Enable analytics", isOn: Binding(get: { settings.enabled }, set: { enabled in
                        update { $0.enabled = enabled }
                    }))
                    Toggle("Remember which words", isOn: Binding(get: { settings.remembersWords }, set: { enabled in
                        update { $0.remembersWords = enabled }
                    }))
                    Toggle("Use my frequent words in suggestions", isOn: Binding(
                        get: { settings.suggestFrequentWords }, set: { enabled in
                            update { $0.suggestFrequentWords = enabled }
                        }
                    )).disabled(!settings.remembersWords)
                    Toggle("Hide common words", isOn: $hideCommon)
                }
                Button("Delete word-level data", role: .destructive) { confirming = "Delete word-level data" }
                Button("Delete all analytics data", role: .destructive) { confirming = "Delete all analytics data" }
                Text("Full Access lets the keyboard save statistics in Clackpad’s local shared folder. Keyboard typing and learning work with Full Access off.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    private func tile<Content: View>(_ title: String, icon: String, @ViewBuilder content: () -> Content) -> some View {
        GroupBox {
            VStack(alignment: .leading, spacing: 8, content: content)
                .frame(maxWidth: .infinity, alignment: .leading)
        } label: { Label(title, systemImage: icon).font(.subheadline.weight(.semibold)) }
    }

    private func empty(_ message: String = "No data yet") -> some View {
        Text(message).font(.caption).foregroundStyle(.secondary)
    }

    @ViewBuilder private func rankings(_ entries: [TypingAnalytics.Rank]) -> some View {
        if entries.isEmpty { empty() }
        ForEach(entries.prefix(5)) { row in
            VStack(alignment: .leading, spacing: 3) {
                HStack {
                    Text(row.label).lineLimit(2)
                    Spacer()
                    Text(row.count.formatted()).monospacedDigit()
                }.font(.caption)
                ProgressView(value: Double(row.count), total: Double(entries.first?.count ?? 1))
                    .accessibilityHidden(true)
            }.accessibilityElement(children: .combine)
        }
    }

    private func sparkline(_ values: [Double], label: String) -> some View {
        HStack(alignment: .bottom, spacing: 2) {
            ForEach(Array(values.enumerated()), id: \.offset) { _, value in
                RoundedRectangle(cornerRadius: 2).fill(Color.accentColor.opacity(value > 0 ? 0.85 : 0.2))
                    .frame(height: max(2, 38 * value / max(values.max() ?? 1, 1)))
            }
        }
        .frame(height: 38, alignment: .bottom)
        .accessibilityLabel(label)
    }

    private func total(_ metric: TypingAnalytics.Metric) -> Int { days.reduce(0) { $0 + $1[metric] } }

    private func rank(_ metric: TypingAnalytics.Metric, except: Set<String> = []) -> [TypingAnalytics.Rank] {
        TypingAnalytics.rank(metric, in: days, except: except)
    }

    private var averageSpeed: String {
        let speeds = recent.compactMap(\.speed)
        guard !speeds.isEmpty else { return "—" }
        return "\(Int((speeds.reduce(0, +) / Double(speeds.count)).rounded())) WPM"
    }

    private var speedTrend: String {
        let days = keyboard?.inRange(14) ?? []
        let older = days.prefix(7).compactMap(\.speed)
        let newer = days.suffix(7).compactMap(\.speed)
        guard !older.isEmpty, !newer.isEmpty else { return "Weekly trend needs two weeks of samples." }
        let percent = Int(((newer.reduce(0, +) / Double(newer.count)) / (older.reduce(0, +) / Double(older.count)) * 100 - 100).rounded())
        if abs(percent) <= 3 { return "Steady week over week" }
        return "\(abs(percent))% \(percent > 0 ? "faster" : "slower") than last week"
    }

    private var wordStreak: Int {
        let values = (keyboard?.inRange(90) ?? []).reversed()
        return values.dropFirst(values.first?[.words] == 0 ? 1 : 0).prefix { $0[.words] > 0 }.count
    }

    private func refresh() {
        if let current = AnalyticsStorage.settings() { settings = current }
        reports = [AnalyticsStorage.snapshot(.keyboard, settings: settings),
                   AnalyticsStorage.snapshot(.companion, settings: settings)]
    }

    private var recurringLookup: TypingAnalytics.Rank? {
        guard settings.remembersWords else { return nil }
        return TypingAnalytics.rank(.lookup, in: reports.flatMap { $0.inRange(7) }).first {
            $0.count >= 3 && (snoozedInsights[$0.label] ?? .distantPast) < Date()
        }
    }

    private func saveLookup(_ word: String) {
        let meaning = Bundle.main.resourceURL
            .flatMap { DictionaryLanguage.english.lookup(word, at: $0)?.senses.first?.definition }
        let note = "# " + word + (meaning.map { "\n\n" + $0 } ?? "")
        do {
            try JotpadInboxItem.enqueue(note)
            hideInsight(word, until: .distantFuture)
        } catch { failure = true }
    }

    private func hideInsight(_ word: String, until date: Date) {
        var next = snoozedInsights.filter { $0.value >= Date() }
        if next.count >= 500, let earliest = next.min(by: { $0.value < $1.value }) { next.removeValue(forKey: earliest.key) }
        next[word] = date
        do {
            try AnalyticsStorage.write(next, to: .insights)
            snoozedInsights = next
        } catch { failure = true }
    }

    private func update(_ mutate: (inout AnalyticsSettings) -> Void) {
        var next = settings
        mutate(&next)
        do {
            try AnalyticsStorage.write(next, to: .settings)
            settings = next
            refresh()
        } catch { failure = true }
    }

    private func deleteWords() {
        let previous = settings.wordGeneration
        update { $0.wordGeneration = UUID() }
        guard settings.wordGeneration != previous else { return }
        for file in [AnalyticsStorage.File.keyboard, .companion] {
            let filtered = AnalyticsStorage.snapshot(file, settings: settings)
            try? AnalyticsStorage.write(filtered, to: file)
        }
        AnalyticsStorage.erase(.insights)
        snoozedInsights = [:]
        refresh()
    }

    private func deleteAll() {
        let previous = settings.generation
        update { $0.generation = UUID(); $0.wordGeneration = UUID() }
        if settings.generation != previous {
            AnalyticsStorage.erase(.keyboard)
            AnalyticsStorage.erase(.companion)
            AnalyticsStorage.erase(.insights)
            snoozedInsights = [:]
            refresh()
        }
    }

    private func prepareExport(as type: UTType) {
        refresh()
        do {
            let bytes = type == .json ? try AnalyticsDocument.json(reports, range: range) : AnalyticsDocument.csv(reports)
            export = AnalyticsDocument(bytes: bytes, type: type)
            exporting = true
        } catch { failure = true }
    }
}

private struct KPIGrid: View {
    @Environment(\.horizontalSizeClass) private var sizeClass
    let values: [(label: String, value: String, icon: String)]

    var body: some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 10), count: sizeClass == .regular ? 4 : 2),
                  spacing: 10) {
            ForEach(values, id: \.label) { item in
                GroupBox {
                    VStack(alignment: .leading, spacing: 6) {
                        Image(systemName: item.icon).foregroundStyle(Color.accentColor).accessibilityHidden(true)
                        Text(item.value).font(.title3.monospacedDigit().bold()).lineLimit(1)
                        Text(item.label).font(.caption).foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("analytics.kpi." + item.label)
                }
            }
        }
    }
}
