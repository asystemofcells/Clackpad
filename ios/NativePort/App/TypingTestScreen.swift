import SwiftUI

struct TypingTestScreen: View {
    private static let prompts = [
        "the quick brown fox jumps over the lazy dog",
        "pack my box with five dozen liquor jugs",
        "how vexingly quick daft zebras jump",
        "the five boxing wizards jump quickly at dawn",
        "sphinx of black quartz judge my vow",
        "a tactile keyboard makes typing feel effortless and precise",
        "nothing you type ever leaves your phone with clackpad"
    ]

    @State private var promptIndex = 0
    @State private var text = ""
    @State private var startedAt: TimeInterval?
    @State private var result: TypingResult?
    @AppStorage("rememberTypingTests") private var remember = false
    @State private var history: [TypingResult] = []
    @State private var confirmingClear = false
    @FocusState private var typing: Bool

    private var prompt: String { Self.prompts[promptIndex] }

    var body: some View {
        List {
            Section {
                Text(prompt)
                    .font(.system(.title2, design: .monospaced))
                    .accessibilityIdentifier("Typing test prompt")
                TextEditor(text: $text)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .font(.system(.body, design: .monospaced))
                    .frame(minHeight: 92)
                    .focused($typing)
                    .disabled(result != nil)
                    .accessibilityLabel("Typing test text")
                Button("New line") { nextPrompt() }
            }
            Section {
                if let result {
                    LabeledContentRow("Net WPM", value: String(Int(result.net)))
                    LabeledContentRow("Gross WPM", value: String(Int(result.gross)))
                    LabeledContentRow("Accuracy", value: String(Int(result.accuracy.rounded())) + "%")
                    LabeledContentRow("Elapsed", value: result.seconds.formatted(.number.precision(.fractionLength(1))) + " s")
                } else {
                    Text(text.isEmpty ? "Ready" : "\(text.count) of \(prompt.count) characters")
                        .foregroundStyle(.secondary)
                }
            }
            Section {
                Toggle("Remember test results", isOn: $remember)
                if !history.isEmpty {
                    DisclosureGroup("Typing test history") {
                        ForEach(history) { item in
                            LabeledContentRow(item.date.formatted(date: .abbreviated, time: .shortened),
                                            value: "\(Int(item.net)) WPM · \(Int(item.accuracy.rounded()))%")
                        }
                    }
                    Button("Clear history", role: .destructive) { confirmingClear = true }
                }
            } footer: {
                Text("Only completed test scores are saved. The text you type in the test stays in the test.")
            }
        }
        .navigationTitle("Typing Speed Test")
        .onChange(of: text, perform: changed)
        .task { history = TypingResult.history() }
        .confirmationDialog("Clear typing test history?", isPresented: $confirmingClear, titleVisibility: .visible) {
            Button("Clear history", role: .destructive) {
                history = []
                TypingResult.save(history)
            }
        }
    }

    private func nextPrompt() {
        promptIndex = (promptIndex + 1) % Self.prompts.count
        text = ""
        startedAt = nil
        result = nil
    }

    private func changed(_ current: String) {
        guard result == nil else { return }
        guard !current.isEmpty else { startedAt = nil; return }
        let now = ProcessInfo.processInfo.systemUptime
        let start = startedAt ?? now
        startedAt = start
        guard current.count >= prompt.count else { return }
        let completed = TypingResult(prompt: prompt, typed: current, elapsed: now - start)
        result = completed
        typing = false
        AnalyticsStorage.recordTest(.init(kind: "Speed test", netWPM: completed.net,
                                          accuracy: completed.accuracy, seconds: completed.seconds, score: nil))
        if remember {
            history.insert(completed, at: 0)
            if history.count > 100 { history.removeLast() }
            TypingResult.save(history)
        }
    }
}

private struct LabeledContentRow: View {
    let label: String
    let value: String

    init(_ label: String, value: String) {
        self.label = label
        self.value = value
    }

    var body: some View {
        HStack {
            Text(label)
            Spacer()
            Text(value).monospacedDigit().foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
    }
}

private struct TypingResult: Codable, Identifiable {
    let id: UUID
    let date: Date
    let seconds: TimeInterval
    let gross: Double
    let accuracy: Double
    var net: Double { gross * accuracy / 100 }

    init(prompt: String, typed: String, elapsed: TimeInterval) {
        id = UUID()
        date = Date()
        seconds = elapsed
        let typed = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        let correct = zip(typed, prompt).filter { $0 == $1 }.count
        accuracy = prompt.isEmpty ? 0 : Double(correct) * 100 / Double(prompt.count)
        gross = elapsed > 0 ? Double(typed.count) * 12 / elapsed : 0
    }

    private static let file = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("TypingTestScores.json")

    static func history() -> [Self] {
        guard let data = try? Data(contentsOf: file),
              let values = try? JSONDecoder().decode([Self].self, from: data) else { return [] }
        return Array(values.prefix(100))
    }

    static func save(_ history: [Self]) {
        try? FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? JSONEncoder().encode(history).write(to: file, options: .atomic)
    }
}
