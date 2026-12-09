import SwiftUI

/// The Dictionary landing's ambient word field. Port of WordDriftView.kt (DriftModel numbers) as a SwiftUI
/// `TimelineView` + `Canvas`:
///  - `drift`: a sparse horizontal parallax field; every word has one depth `d` and its size, speed and opacity are
///    all linear in that same `d` (pool 11, size 25-66 units, 16-42 units/s, opacity .20-.72, every 5th slot a speck,
///    0.5 pt per unit, a small heading wander about due-left, edge fades).
///  - `matrix` / `matrix_green`: falling columns of words, a bright head fading down the trail in the accent.
///  - `off`: nothing.
/// Chosen by the `dict_landing_fx` pref (default "drift"). Under Reduce Motion the field is still (Android: the field
/// never engages); it never animates behind a result, only on the landing state, at ~30 fps.
struct WordDriftBackdrop: View {
    enum Mode: Equatable { case drift, matrix(green: Bool) }

    let mode: Mode
    let words: [String]
    var active: Bool

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var model = DriftField()

    static let wordPool = [
        "language", "meaning", "define", "synonym", "origin", "sense", "phrase", "lexicon",
        "wander", "gather", "hollow", "murmur", "kindle", "linger", "drift", "echo",
        "quiet", "gentle", "distant", "glimmer", "wonder", "thicket", "amber", "tide",
        "whisper", "harbor", "lantern", "meadow", "ember", "frost", "canyon", "cobalt",
        "orchard", "velvet", "horizon", "cascade", "willow", "granite", "cipher", "compass",
        "riddle", "satchel", "vapor", "zephyr", "anchor", "bramble", "solace", "wayward",
    ]

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !active || reduceMotion)) { tl in
            Canvas { ctx, size in
                model.advance(to: tl.date, size: size, mode: mode, words: words.isEmpty ? Self.wordPool : words)
                model.draw(in: &ctx, size: size, mode: mode)
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// The field's state. A reference type so `Canvas` can advance it while drawing without re-rendering SwiftUI state.
final class DriftField {
    struct Item { var word: String; var dot: Bool; var x, y, vx, vy, size, op, w, h: CGFloat }
    struct Column { var x: CGFloat; var headY: CGFloat; var speed: CGFloat; var words: [String] }

    // DriftModel.kt
    static let pool = 11, dotEvery = 5
    static let szMin: CGFloat = 25, szMax: CGFloat = 66, spdMin: CGFloat = 16, spdMax: CGFloat = 42
    static let opMin: CGFloat = 0.20, opMax: CGFloat = 0.72, unit: CGFloat = 0.5
    static let matrixTrail = 7, matrixColW: CGFloat = 90, matrixText: CGFloat = 13.5

    private var items: [Item] = []
    private var columns: [Column] = []
    private var last: Date? = nil
    private var size: CGSize = .zero
    private var modeKey = ""

    func advance(to date: Date, size: CGSize, mode: WordDriftBackdrop.Mode, words: [String]) {
        let key = "\(mode)"
        if size != self.size || key != modeKey || (items.isEmpty && columns.isEmpty) {
            self.size = size; modeKey = key; last = date
            seed(size: size, mode: mode, words: words)
            return
        }
        let dt = CGFloat(min(0.05, max(0, date.timeIntervalSince(last ?? date))))
        last = date
        switch mode {
        case .drift:
            for i in items.indices {
                items[i].x += items[i].vx * dt
                items[i].y += items[i].vy * dt
                if items[i].x + items[i].w < 0 || items[i].y < -items[i].h || items[i].y > size.height + items[i].h {
                    respawn(&items[i], seed: false, words: words)
                }
            }
        case .matrix:
            let lineH = Self.matrixText * 1.3
            for i in columns.indices {
                columns[i].headY += columns[i].speed * dt
                if columns[i].headY - CGFloat(Self.matrixTrail) * lineH > size.height {
                    columns[i] = freshColumn(x: columns[i].x, words: words, seed: false)
                }
            }
        }
    }

    private func seed(size: CGSize, mode: WordDriftBackdrop.Mode, words: [String]) {
        items = []; columns = []
        switch mode {
        case .drift:
            for i in 0..<Self.pool {
                var it = Item(word: "", dot: i % Self.dotEvery == Self.dotEvery - 1, x: 0, y: 0, vx: 0, vy: 0, size: 0, op: 0, w: 0, h: 0)
                respawn(&it, seed: true, words: words)
                items.append(it)
            }
        case .matrix:
            let n = max(1, Int(size.width / Self.matrixColW))
            let colW = size.width / CGFloat(n)
            for i in 0..<n { columns.append(freshColumn(x: colW * (CGFloat(i) + 0.5), words: words, seed: true)) }
        }
    }

    private func respawn(_ it: inout Item, seed: Bool, words: [String]) {
        let d = CGFloat.random(in: 0...1)
        it.size = (Self.szMin + (Self.szMax - Self.szMin) * d) * Self.unit * 2
        it.op = Self.opMin + (Self.opMax - Self.opMin) * d
        let spd = (Self.spdMin + (Self.spdMax - Self.spdMin) * d) * Self.unit * 2
        let ang = CGFloat.pi + (CGFloat.random(in: 0...1) - 0.5) * 0.30
        it.vx = cos(ang) * spd; it.vy = sin(ang) * spd
        if it.dot {
            let r = max(3, it.size * 0.085)
            it.w = r * 2; it.h = r * 2
        } else {
            it.word = words.randomElement() ?? "word"
            it.w = CGFloat(it.word.count) * it.size * 0.55
            it.h = it.size * 1.25
        }
        let fadeX = max(70, size.width * 0.10)
        it.x = seed ? fadeX + CGFloat.random(in: 0...1) * max(1, size.width - it.w - fadeX * 2) : size.width + 8
        it.y = CGFloat.random(in: 0...1) * max(1, size.height - it.h)
    }

    private func freshColumn(x: CGFloat, words: [String], seed: Bool) -> Column {
        let lineH = Self.matrixText * 1.3
        let trail = (0..<Self.matrixTrail).map { _ in words.randomElement() ?? "word" }
        let y = seed ? CGFloat.random(in: 0...max(1, size.height)) : -lineH
        return Column(x: x, headY: y, speed: CGFloat.random(in: 20...55), words: trail)
    }

    func draw(in ctx: inout GraphicsContext, size: CGSize, mode: WordDriftBackdrop.Mode) {
        switch mode {
        case .drift:
            let fadeX = max(70, size.width * 0.10), fadeY = max(40, size.height * 0.12)
            for it in items {
                let ax = min(it.x / fadeX, (size.width - it.x - it.w) / fadeX, 1)
                let ay = min(it.y / fadeY, (size.height - it.y - it.h) / fadeY, 1)
                let a = max(0, min(ax, ay)) * it.op
                if a <= 0 { continue }
                if it.dot {
                    ctx.fill(Path(ellipseIn: CGRect(x: it.x, y: it.y, width: it.w, height: it.h)), with: .color(.white.opacity(a)))
                } else {
                    ctx.draw(Text(it.word).font(.system(size: it.size, design: .monospaced)).foregroundColor(.white.opacity(a)),
                             at: CGPoint(x: it.x, y: it.y), anchor: .topLeading)
                }
            }
        case .matrix(let green):
            let accent = green ? Color(hex: 0x39FF6A) : SectionsTheme.accent
            let lineH = Self.matrixText * 1.3
            for c in columns {
                for i in 0..<c.words.count {
                    let y = c.headY - CGFloat(i) * lineH
                    if y < -lineH || y > size.height + lineH { continue }
                    let t = 1 - CGFloat(i) / CGFloat(Self.matrixTrail)
                    let color = i == 0 ? Color.white.opacity(0.9) : accent.opacity(Double(t) * 0.7)
                    ctx.draw(Text(c.words[i]).font(.system(size: i == 0 ? Self.matrixText * 1.2 : Self.matrixText, design: .monospaced))
                                .foregroundColor(color),
                             at: CGPoint(x: c.x, y: y), anchor: .center)
                }
            }
        }
    }
}
