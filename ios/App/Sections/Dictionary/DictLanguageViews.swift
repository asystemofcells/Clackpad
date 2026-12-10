import SwiftUI
import ClackpadCore

/// The Dictionary screen's language row: one tile per bundled language, the code big on top ("En", "De", "Ja") and the
/// language's name small under it; the selected tile is accent-filled and announced. One scrolling row, each tile at
/// least 72 x 48 pt. Kotlin source: DictLangTiles.kt.
struct DictLangTiles: View {
    let selected: String
    let onPick: (String) -> Void

    static func codeLabel(_ code: String) -> String { code.prefix(1).uppercased() + code.dropFirst() }

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(MultiLangDict.langs, id: \.code) { lang in
                        tile(lang).id(lang.code)
                    }
                }
                .padding(.horizontal, 14)
            }
            .onAppear { proxy.scrollTo(selected, anchor: .center) }
            .onChange(of: selected) { code in withAnimation { proxy.scrollTo(code, anchor: .center) } }
        }
        .padding(.bottom, 6)
    }

    private func tile(_ lang: MultiLangDict.Lang) -> some View {
        let sel = lang.code == selected
        return Button { onPick(lang.code) } label: {
            VStack(spacing: 1) {
                Text(Self.codeLabel(lang.code)).font(.system(size: 18, weight: .bold))
                Text(lang.english).font(.system(size: 11)).lineLimit(1)
            }
            .foregroundColor(sel ? Color.white : SectionsTheme.fg)
            .padding(.horizontal, 10).padding(.vertical, 4)
            .frame(minWidth: 72, minHeight: 48)
            .background(RoundedRectangle(cornerRadius: 12).fill(sel ? SectionsTheme.accent : SectionsTheme.card))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(lang.english)
        .accessibilityAddTraits(sel ? [.isButton, .isSelected] : .isButton)
    }
}

/// Stroke-order diagrams for each ideograph of a headword (at most four), with the KanjiVG attribution. A character the
/// stroke pack has no data for gets an explicit note: Chinese coverage is partial (KanjiVG is a Japanese corpus) and that
/// must read as a known gap, not a broken screen. Kotlin source: DictionaryActivity.appendReadingAndStrokes.
struct StrokeSection: View {
    let word: String

    static func isIdeograph(_ s: Unicode.Scalar) -> Bool {
        let v = s.value
        return (v >= 0x4E00 && v <= 0x9FFF) || (v >= 0x3400 && v <= 0x4DBF) || (v >= 0xF900 && v <= 0xFAFF)
    }

    private var chars: [String] { Array(word.unicodeScalars.filter(Self.isIdeograph).prefix(4)).map { String($0) } }

    @State private var loaded: [String: [String]?] = [:]

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(chars.enumerated()), id: \.offset) { _, ch in glyph(ch) }
            if chars.contains(where: { (loaded[$0] ?? nil) != nil }) {
                Text(MultiLangDict.strokeSource).font(.system(size: 10.5)).foregroundColor(SectionsTheme.sub).padding(.top, 6)
            }
        }
        .task(id: word) {
            let cs = chars
            let found = await Task.detached(priority: .userInitiated) { () -> [String: [String]?] in
                var m: [String: [String]?] = [:]
                for c in cs { m.updateValue(SectionsData.strokes(c), forKey: c) }
                return m
            }.value
            loaded = found
        }
    }

    @ViewBuilder private func glyph(_ ch: String) -> some View {
        if let entry = loaded[ch] {
            if let paths = entry {
                StrokeOrderView(paths: paths, label: "Stroke order for \(ch)")
                    .frame(width: 150, height: 150)
                    .padding(.vertical, 6)
            } else {
                Text("No stroke-order data for \(ch).").font(.system(size: 13)).foregroundColor(SectionsTheme.sub)
            }
        }
    }
}

/// Draws one character's stroke order from KanjiVG path data (CC BY-SA 3.0). The paths are already in writing order, so the
/// animation draws stroke i progressively, then i+1, over a faint ghost of the whole glyph. Under Reduce Motion the same data
/// is a static NUMBERED diagram (every stroke drawn, each labelled with its order) rather than an animation switched off:
/// the order is the only thing the view exists to show. Tap to replay. Kotlin source: StrokeOrderView.kt.
struct StrokeOrderView: View {
    let paths: [String]
    var label = "Stroke order"

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var startedAt = Date()
    @State private var finished = false
    @State private var run = 0

    private let segments: [[StrokeSegment]]
    /// Milliseconds per stroke: slow enough to follow with the eye.
    private static let perStroke = 0.42

    init(paths: [String], label: String = "Stroke order") {
        self.paths = paths
        self.label = label
        self.segments = paths.map { StrokePath.parse($0) }
    }

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30, paused: reduceMotion || finished)) { tl in
            Canvas { ctx, size in
                let progress = reduceMotion ? Double(segments.count) : tl.date.timeIntervalSince(startedAt) / Self.perStroke
                draw(ctx, size: size, progress: progress)
            }
        }
        .contentShape(Rectangle())
        .onTapGesture { replay() }
        .task(id: run) {
            guard !reduceMotion else { return }
            let total = Double(segments.count) * Self.perStroke + 0.25
            try? await Task.sleep(nanoseconds: UInt64(total * 1_000_000_000))
            if !Task.isCancelled { finished = true }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(label), \(segments.count) strokes")
        .accessibilityHint("Double tap to replay")
        .accessibilityAddTraits(.isImage)
    }

    private func replay() {
        startedAt = Date()
        finished = false
        run += 1
    }

    private func path(_ segs: [StrokeSegment]) -> Path {
        var p = Path()
        for s in segs {
            switch s {
            case .move(let x, let y): p.move(to: CGPoint(x: x, y: y))
            case .line(let x, let y): p.addLine(to: CGPoint(x: x, y: y))
            case .cubic(let c1x, let c1y, let c2x, let c2y, let x, let y):
                p.addCurve(to: CGPoint(x: x, y: y), control1: CGPoint(x: c1x, y: c1y), control2: CGPoint(x: c2x, y: c2y))
            case .quad(let cx, let cy, let x, let y):
                p.addQuadCurve(to: CGPoint(x: x, y: y), control: CGPoint(x: cx, y: cy))
            case .close: p.closeSubpath()
            }
        }
        return p
    }

    private func draw(_ context: GraphicsContext, size: CGSize, progress: Double) {
        let side = min(size.width, size.height)
        guard side > 0 else { return }
        var ctx = context
        // KanjiVG's canvas is a fixed 109 x 109 box; scale it into the frame and keep the glyph square.
        let scale = side / CGFloat(MultiLangDict.strokeViewBox)
        ctx.translateBy(x: (size.width - side) / 2, y: (size.height - side) / 2)
        ctx.scaleBy(x: scale, y: scale)
        let ghost = Color.white.opacity(0.10)
        let ink = Color(hex: 0xCFC9E0)
        let style = StrokeStyle(lineWidth: 5.5, lineCap: .round, lineJoin: .round)
        let built = segments.map(path)
        for p in built { ctx.stroke(p, with: .color(ghost), style: style) }
        if reduceMotion {
            for p in built { ctx.stroke(p, with: .color(ink), style: style) }
            // Number each stroke where the brush lands.
            for (i, segs) in segments.enumerated() {
                if let st = StrokePath.start(of: segs) {
                    ctx.draw(Text("\(i + 1)").font(.system(size: 8, weight: .bold)).foregroundColor(SectionsTheme.accent),
                             at: CGPoint(x: st.x + 3, y: st.y - 3))
                }
            }
            return
        }
        for (i, p) in built.enumerated() {
            let local = min(max(progress - Double(i), 0), 1)
            if local <= 0 { continue }
            if local >= 1 { ctx.stroke(p, with: .color(ink), style: style); continue }
            ctx.stroke(p.trimmedPath(from: 0, to: CGFloat(local)), with: .color(ink), style: style)
        }
    }
}
