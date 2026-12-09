import SwiftUI
import ClackpadCore

/// The typing speed test: pick a prompt, type it, get net/gross WPM and accuracy. Port of TypingGameActivity.kt
/// (same prompts, same maths, same end condition: finished once the typed text is as long as the prompt).
/// The result goes to Analytics & Trends as kind "speedtest" (kept only while analytics is on). Fully offline.
struct TypingGameView: View {
    init() {}

    static let prompts = [
        "the quick brown fox jumps over the lazy dog",
        "pack my box with five dozen liquor jugs",
        "how vexingly quick daft zebras jump",
        "the five boxing wizards jump quickly at dawn",
        "sphinx of black quartz judge my vow",
        "a tactile keyboard makes typing feel effortless and precise",
        "nothing you type ever leaves your phone with clackpad",
    ]

    private let bgColor = Color(hex: 0x0C0B14)
    private let fgColor = Color(hex: 0xE9E9EC)
    private let fieldColor = Color(hex: 0x16141F)

    @State private var prompt = ""
    @State private var typed = ""
    @State private var startedAt: Date? = nil
    @State private var finished = false
    @State private var stat = "Ready."
    @State private var result: TypingResult? = nil
    @FocusState private var focused: Bool
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("Typing Speed Test").font(.system(size: 22, weight: .bold)).foregroundColor(fgColor)
                    .accessibilityAddTraits(.isHeader)
                    .padding(.bottom, 2)
                Text(prompt)
                    .font(.system(size: 22))
                    .lineSpacing(4)
                    .foregroundColor(fgColor)
                    .padding(14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(fieldColor)
                    .accessibilityLabel("Prompt: \(prompt)")
                Text(stat).font(.system(size: 15)).foregroundColor(SectionsTheme.accent)
                TextField("Start typing here…", text: $typed, axis: .vertical)
                    .lineLimit(2...6)
                    .font(.system(size: 18))
                    .foregroundColor(fgColor)
                    .textInputAutocapitalization(.never)
                    .disableAutocorrection(true)
                    .focused($focused)
                    .padding(14)
                    .background(fieldColor)
                    .disabled(finished)
                    .onChange(of: typed) { onTyped($0) }
                if let r = result {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("⌨  \(Int(r.netWpm)) WPM  (net)")
                        Text("⚡  \(Int(r.grossWpm)) WPM  (gross)")
                        Text("🎯  \(String(format: "%.0f", r.accuracy))% accuracy")
                        Text(r.verdict)
                    }
                    .font(.system(size: 16))
                    .foregroundColor(SectionsTheme.accent)
                    .accessibilityElement(children: .combine)
                }
                HStack(spacing: 16) {
                    gameButton("New line") { newRound() }
                    gameButton("Done") { dismiss() }
                }
                .padding(.top, 4)
            }
            .padding(20)
        }
        .background(bgColor.ignoresSafeArea())
        .preferredColorScheme(.dark)
        .navigationTitle("Typing test")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { if prompt.isEmpty { newRound() } }
    }

    private func gameButton(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).font(.system(size: 16)).foregroundColor(.white)
                .frame(maxWidth: .infinity, minHeight: 48)
                .background(Color(hex: 0x2A2350))
        }
        .buttonStyle(.plain)
    }

    private func newRound() {
        // A prompt that is not the current one (Android picks by uptime modulo the list).
        let idx = Int(Date().timeIntervalSinceReferenceDate * 1000) % Self.prompts.count
        var p = Self.prompts[abs(idx)]
        if p == prompt, Self.prompts.count > 1, let i = Self.prompts.firstIndex(of: p) {
            p = Self.prompts[(i + 1) % Self.prompts.count]
        }
        prompt = p
        finished = false
        startedAt = nil
        result = nil
        stat = "Ready."
        typed = ""
        focused = true
    }

    private func onTyped(_ text: String) {
        if finished { return }
        if text.isEmpty { startedAt = nil; stat = "Ready."; return }
        let start = startedAt ?? Date()
        if startedAt == nil { startedAt = start }
        let elapsed = Date().timeIntervalSince(start)
        let mins = elapsed / 60
        let wpm = mins > 0 ? Int((Double(text.count) / 5) / mins) : 0
        stat = String(format: "%.1fs   ·   ~%d WPM", elapsed, wpm)
        if text.count >= prompt.count { finishRound(text, elapsed: elapsed) }
    }

    private func finishRound(_ text: String, elapsed: TimeInterval) {
        finished = true
        let r = TypingResult.compute(typed: text, prompt: prompt, elapsed: elapsed)
        SectionsData.reportTestResult(kind: "speedtest", netWpm: r.netWpm, grossWpm: r.grossWpm, accuracy: r.accuracy,
                                      seconds: elapsed, extra: Int64(prompt.count))
        stat = String(format: "Done in %.1fs", elapsed)
        result = r
        focused = false
    }
}

/// The speed test's maths (TypingGameActivity.finishRound): accuracy is characters matching the prompt position by
/// position over the prompt's length; gross WPM is (typed / 5) per minute; net = gross x accuracy.
struct TypingResult: Equatable {
    let netWpm: Double
    let grossWpm: Double
    let accuracy: Double

    static func compute(typed raw: String, prompt: String, elapsed: TimeInterval) -> TypingResult {
        let typed = Array(raw.replacingOccurrences(of: "\\s+$", with: "", options: .regularExpression))
        let p = Array(prompt)
        let n = min(typed.count, p.count)
        var correct = 0
        for i in 0..<n where typed[i] == p[i] { correct += 1 }
        let accuracy = p.isEmpty ? 0 : Double(correct) * 100 / Double(p.count)
        let mins = elapsed / 60
        let gross = mins > 0 ? (Double(typed.count) / 5) / mins : 0
        return TypingResult(netWpm: max(0, gross * accuracy / 100), grossWpm: gross, accuracy: accuracy)
    }

    var verdict: String {
        switch netWpm {
        case 60...: return "Blazing — your thumbs are on fire."
        case 40...: return "Solid pace. Clackpad suits you."
        case 25...: return "Nice. A little practice and you'll fly."
        default: return "Warming up — give it another go."
        }
    }
}
