import SwiftUI
import ClackpadCore

/// Wordbook review: one card at a time, tap to reveal, then Again / Hard / Good / Easy with the projected intervals.
/// A card graded into a learning step that falls due within 20 minutes comes back this sitting.
/// Kotlin source: ReviewActivity.kt.
struct ReviewView: View {
    @StateObject private var vm = ReviewModel()

    var body: some View {
        VStack(spacing: 16) {
            if let card = vm.current {
                Text("\(vm.queue.count) left").font(.caption).foregroundColor(SectionsTheme.sub)
                cardView(card)
                if vm.revealed { grades(card) } else {
                    PillButton(title: "Tap to reveal", primary: true) { vm.reveal() }
                }
            } else if vm.loaded {
                message
            } else {
                ProgressView()
            }
            Spacer(minLength: 0)
        }
        .padding(16)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .navigationTitle("Review")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { vm.load() }
        .sectionScreen()
    }

    private func cardView(_ c: WordbookRow) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(c.stateLabel).font(.caption.bold()).foregroundColor(SectionsTheme.sub)
            Text(c.word).font(.system(size: 32, weight: .bold)).foregroundColor(SectionsTheme.fg)
                .accessibilityAddTraits(.isHeader)
            if vm.revealed {
                if let r = vm.entry {
                    if r.found {
                        ForEach(r.senses.prefix(3)) { s in
                            VStack(alignment: .leading, spacing: 2) {
                                Text(Self.posLabel(s.pos)).font(.caption).foregroundColor(SectionsTheme.accent)
                                Text(s.gloss).foregroundColor(SectionsTheme.fg)
                            }
                        }
                    } else {
                        Text("No definition on file for this entry.").font(.subheadline).foregroundColor(SectionsTheme.sub)
                    }
                    NavigationLink { DictionaryHomeView(word: c.word) } label: {
                        Text("Full entry ›").font(.subheadline).foregroundColor(SectionsTheme.accent)
                    }
                } else {
                    Text("Looking up…").font(.subheadline).foregroundColor(SectionsTheme.sub)
                }
            }
        }
        .padding(18)
        .frame(maxWidth: .infinity, minHeight: 220, alignment: .topLeading)
        .background(RoundedRectangle(cornerRadius: 18).fill(SectionsTheme.reviewCard))
        .overlay(RoundedRectangle(cornerRadius: 18).stroke(SectionsTheme.border))
        .contentShape(Rectangle())
        .onTapGesture { if !vm.revealed { vm.reveal() } }
    }

    private func grades(_ c: WordbookRow) -> some View {
        HStack(spacing: 8) {
            ForEach(ReviewGrade.allCases) { g in
                Button { SectionsHaptics.play("key"); vm.grade(g) } label: {
                    VStack(spacing: 2) {
                        Text(g.label).font(.system(size: 15, weight: .bold))
                        Text(vm.projections[g].map(Wordbook.formatInterval) ?? " ").font(.caption2)
                    }
                    .frame(maxWidth: .infinity).padding(.vertical, 10)
                    .background(RoundedRectangle(cornerRadius: 14).fill(SectionsTheme.seg))
                    .foregroundColor(Self.color(g))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(g.label), next in \(vm.projections[g].map(Wordbook.formatInterval) ?? "unknown")")
            }
        }
    }

    private var message: some View {
        VStack(spacing: 12) {
            Image(systemName: "checkmark.circle").font(.system(size: 44)).foregroundColor(SectionsTheme.accent)
            Text(vm.graded > 0 ? "Session complete" : "All caught up").font(.title3.bold()).foregroundColor(SectionsTheme.fg)
            Text(vm.messageBody).multilineTextAlignment(.center).foregroundColor(SectionsTheme.sub)
            NavigationLink { DictionaryHomeView() } label: {
                Text("Open Dictionary").bold().padding(.horizontal, 18).padding(.vertical, 12)
                    .background(Capsule().fill(SectionsTheme.seg)).foregroundColor(SectionsTheme.accent)
            }
        }
        .padding(.top, 36)
    }

    static func color(_ g: ReviewGrade) -> Color {
        switch g { case .again: return SectionsTheme.red; case .hard: return SectionsTheme.amber; case .good: return SectionsTheme.green; case .easy: return SectionsTheme.accent }
    }

    static func posLabel(_ p: String) -> String {
        switch p { case "n": return "noun"; case "v": return "verb"; case "adj": return "adjective"; case "adv": return "adverb"; default: return p }
    }
}

@MainActor
final class ReviewModel: ObservableObject {
    static let learnAheadMs: Int64 = 20 * 60_000
    @Published private(set) var queue: [WordbookRow] = []
    @Published private(set) var revealed = false
    @Published private(set) var entry: DictResult? = nil
    @Published private(set) var projections: [ReviewGrade: Int64] = [:]
    @Published private(set) var loaded = false
    @Published private(set) var graded = 0
    @Published private(set) var messageBody = ""

    var current: WordbookRow? { queue.first }

    func load() {
        guard !loaded else { return }
        Task {
            let q = await Task.detached { SectionsData.reviewQueue() }.value
            queue = q
            loaded = true
            if q.isEmpty { await finish() }
        }
    }

    func reveal() {
        guard let c = current else { return }
        revealed = true
        entry = nil
        let w = c.word, lang = c.lang
        Task {
            let (r, p) = await Task.detached { (SectionsData.lookup(w, lang: lang), SectionsData.projections(w)) }.value
            guard current?.word == w else { return }
            entry = r
            projections = p
        }
    }

    func grade(_ g: ReviewGrade) {
        guard revealed, let c = queue.first else { return }
        let now = DataClock.nowMs()
        let next = SectionsData.grade(c.word, g)
        graded += 1
        queue.removeFirst()
        if let due = next, due - now <= Self.learnAheadMs {
            queue.append(WordbookRow(word: c.word, addedAt: c.addedAt, dueAt: due, box: c.box, isNew: false,
                                     reps: c.reps + 1, lapses: c.lapses, stateLabel: "LEARNING", lang: c.lang))
        }
        revealed = false
        entry = nil
        projections = [:]
        if queue.isEmpty { Task { await finish() } }
    }

    private func finish() async {
        let (waiting, stats) = await Task.detached { (SectionsData.reviewWaiting(), SectionsData.wordbookStats()) }.value
        if graded > 0 {
            messageBody = "You reviewed \(graded) card\(graded == 1 ? "" : "s"). " + (waiting > 0
                ? "\(waiting) more still waiting — today's limit is reached."
                : "Nothing else is due; the schedule will bring these back when it's time.")
        } else if waiting > 0 {
            messageBody = "You've hit today's review limit. \(waiting) more \(waiting == 1 ? "card is" : "cards are") waiting — raise the limit in Settings, or come back tomorrow."
        } else if stats.total == 0 {
            messageBody = "Nothing in your Wordbook yet. Look up any word in the Dictionary and it joins the deck automatically."
        } else {
            messageBody = "Nothing due right now. Look up more words in the Dictionary, or come back when the next card falls due."
        }
    }
}
