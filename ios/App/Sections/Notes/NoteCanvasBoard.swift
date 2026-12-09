import SwiftUI
import ClackpadCore

/// The notes board: one card per note, pan / pinch-zoom, drag cards, tap to open, long-press the board to add a note there.
/// Kotlin source: NoteCanvasView.kt (+ NoteCanvasSheet.kt for the board settings sheet). State is NoteStore's CanvasState.
struct NoteCanvasBoard: View {
    let notes: [Note]
    let highlight: Set<String>?
    @Binding var pendingAt: CGPoint?
    @Binding var showSettings: Bool
    let onOpen: (String) -> Void
    let onAddAt: (CGPoint) -> Void

    @State private var state = CanvasState()
    @State private var loaded = false
    @State private var size: CGSize = .zero
    @State private var drag: DragMode? = nil
    @State private var pinchBase: CanvasCamera? = nil
    @State private var cardMenu: String? = nil

    private enum DragMode { case pan(CanvasCamera), card(CanvasCard), idle }
    private let d: Float = 1      // world units are points

    var body: some View {
        GeometryReader { geo in
            Canvas { ctx, sz in draw(&ctx, sz) }
                .contentShape(Rectangle())
                .gesture(dragGesture.simultaneously(with: pinchGesture))
                .onAppear { size = geo.size; load() }
                .onChange(of: geo.size) { size = $0 }
                .onChange(of: notes) { _ in reconcile() }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Notes board, \(state.cards.values.filter { !$0.hidden }.count) cards")
        }
        .overlay(alignment: .bottomTrailing) {
            Button { addAtCenter() } label: {
                Image(systemName: "plus").font(.system(size: 20, weight: .bold))
                    .frame(width: 52, height: 52).background(Circle().fill(SectionsTheme.accent)).foregroundColor(.black)
            }
            .accessibilityLabel("New note on the board")
            .padding(18)
        }
        .confirmationDialog("Card", isPresented: Binding(get: { cardMenu != nil }, set: { if !$0 { cardMenu = nil } }),
                            titleVisibility: .hidden) {
            if let id = cardMenu, let c = state.cards[id] {
                Button("Open") { onOpen(id) }
                Button(c.style == .postit ? "Make it a page" : "Make it a post-it") { restyle(id) }
                ForEach(Array(CanvasPalette.all.enumerated()), id: \.offset) { _, col in
                    Button("Colour \(CanvasPalette.hex(col))") { recolor(id, col) }
                }
                Button("Default colour") { recolor(id, 0) }
                Button("Hide from board", role: .destructive) { hide(id) }
            }
        }
        .sheet(isPresented: $showSettings) {
            NoteBoardSettings(config: Binding(get: { state.config }, set: { state.config = $0; save() }),
                              hiddenCount: state.cards.values.filter(\.hidden).count,
                              onFit: { fitAll() }, onShowAll: { showAll() })
        }
    }

    // MARK: state

    private func load() {
        guard !loaded else { return }
        loaded = true
        state = SectionsData.loadCanvas()
        reconcile()
        if state.camera == CanvasCamera() { fitAll() }
    }

    private func reconcile() {
        let p = pendingAt.map { (Float($0.x), Float($0.y)) }
        let (s, changed) = CanvasReconcile.apply(state, notes, pendingAt: p)
        if p != nil, changed { pendingAt = nil }
        state = s
        if changed { save() }
    }

    private func save() { SectionsData.saveCanvas(state) }

    private var visible: [CanvasCard] {
        let ids = Set(notes.map(\.id))
        return state.cards.values.filter { !$0.hidden && ids.contains($0.id) }.sorted { $0.z != $1.z ? $0.z < $1.z : $0.id < $1.id }
    }

    private func world(_ p: CGPoint) -> (Float, Float) {
        (CanvasMath.toWorldX(state.camera, d, Float(p.x)), CanvasMath.toWorldY(state.camera, d, Float(p.y)))
    }

    private func fitAll() {
        state.camera = CanvasMath.fitAll(visible, d, Float(size.width), Float(size.height))
        save()
    }

    private func showAll() {
        for (k, var c) in state.cards where c.hidden { c.hidden = false; state.cards[k] = c }
        save()
    }

    private func hide(_ id: String) { state.cards[id]?.hidden = true; save() }
    private func recolor(_ id: String, _ c: UInt32) { state.cards[id]?.color = c; save() }
    private func restyle(_ id: String) {
        guard var c = state.cards[id] else { return }
        c.style = c.style == .postit ? .page : .postit
        c.w = c.style.w; c.h = c.style.h
        state.cards[id] = c; save()
    }

    private func addAtCenter() {
        let (wx, wy) = world(CGPoint(x: size.width / 2, y: size.height / 2))
        onAddAt(CGPoint(x: CGFloat(wx), y: CGFloat(wy)))
    }

    // MARK: gestures

    private var dragGesture: some Gesture {
        DragGesture(minimumDistance: 0)
            .onChanged { v in
                if drag == nil {
                    pressStart = v.time
                    let (wx, wy) = world(v.startLocation)
                    if var c = CanvasMath.hitTest(visible, wx, wy) {
                        c.z = CanvasMath.frontZ(Array(state.cards.values))      // a touched card comes to the front
                        drag = .card(c)
                    } else { drag = .pan(state.camera) }
                }
                guard hypot(v.translation.width, v.translation.height) > 6 else { return }
                switch drag {
                case .pan(let cam):
                    state.camera = CanvasCamera(tx: cam.tx + Float(v.translation.width), ty: cam.ty + Float(v.translation.height), zoom: cam.zoom)
                case .card(let c):
                    let k = CanvasMath.k(state.camera, d)
                    state.cards[c.id] = CanvasMath.moved(c, Float(v.translation.width) / k, Float(v.translation.height) / k)
                default: break
                }
            }
            .onEnded { v in
                let moved = hypot(v.translation.width, v.translation.height) > 6
                let held = v.time.timeIntervalSince(startTime(v)) > 0.5
                defer { drag = nil; pressStart = nil }
                if moved { save(); return }
                switch drag {
                case .card(let c): if held { cardMenu = c.id } else { onOpen(c.id) }
                case .pan:
                    if held {
                        SectionsHaptics.play("long_press")
                        let (wx, wy) = world(v.location)
                        onAddAt(CGPoint(x: CGFloat(wx), y: CGFloat(wy)))
                    }
                default: break
                }
            }
    }

    @State private var pressStart: Date? = nil
    private func startTime(_ v: DragGesture.Value) -> Date { pressStart ?? v.time }

    private var pinchGesture: some Gesture {
        MagnificationGesture()
            .onChanged { scale in
                let base = pinchBase ?? state.camera
                if pinchBase == nil { pinchBase = base; drag = .idle }
                state.camera = CanvasMath.zoomAbout(base, d, Float(size.width / 2), Float(size.height / 2), base.zoom * Float(scale))
            }
            .onEnded { _ in pinchBase = nil; save() }
    }

    // MARK: drawing

    /// Launch-stable palette pick (Swift's hashValue is seeded per process).
    private func stableIndex(_ id: String, _ n: Int) -> Int {
        Int(id.unicodeScalars.reduce(UInt32(7)) { $0 &* 31 &+ $1.value } % UInt32(n))
    }

    private func draw(_ ctx: inout GraphicsContext, _ sz: CGSize) {
        let cfg = state.config
        let bg: Color = cfg.bg == .dark ? .black : Color(argb: CanvasPalette.cream)
        ctx.fill(Path(CGRect(origin: .zero, size: sz)), with: .color(bg))
        let k = CGFloat(CanvasMath.k(state.camera, d))
        let tx = CGFloat(state.camera.tx), ty = CGFloat(state.camera.ty)
        if cfg.bg == .grid || cfg.bg == .dots {
            let step = 40 * k
            if step > 8 {
                let lineColor = Color.black.opacity(0.08)
                var x = tx.truncatingRemainder(dividingBy: step); if x < 0 { x += step }
                while x < sz.width {
                    var y = ty.truncatingRemainder(dividingBy: step); if y < 0 { y += step }
                    if cfg.bg == .grid {
                        ctx.stroke(Path { $0.move(to: CGPoint(x: x, y: 0)); $0.addLine(to: CGPoint(x: x, y: sz.height)) }, with: .color(lineColor))
                    } else {
                        while y < sz.height { ctx.fill(Path(ellipseIn: CGRect(x: x - 1.2, y: y - 1.2, width: 2.4, height: 2.4)), with: .color(Color.black.opacity(0.18))); y += step }
                    }
                    x += step
                }
                if cfg.bg == .grid {
                    var y = ty.truncatingRemainder(dividingBy: step); if y < 0 { y += step }
                    while y < sz.height {
                        ctx.stroke(Path { $0.move(to: CGPoint(x: 0, y: y)); $0.addLine(to: CGPoint(x: sz.width, y: y)) }, with: .color(lineColor))
                        y += step
                    }
                }
            }
        }
        let byId = Dictionary(notes.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let vis = CanvasMath.visibleWorld(state.camera, d, Float(sz.width), Float(sz.height))
        // Link / tag lines under the cards.
        let cards = visible
        let centers = Dictionary(cards.map { ($0.id, CGPoint(x: CGFloat($0.centerX) * k + tx, y: CGFloat($0.centerY) * k + ty)) }, uniquingKeysWith: { a, _ in a })
        for l in CanvasLinks.compute(notes) {
            guard let a = centers[l.a], let b = centers[l.b] else { continue }
            let style = l.kind == .tag ? StrokeStyle(lineWidth: 1, dash: [4, 4]) : StrokeStyle(lineWidth: 1.4)
            ctx.stroke(Path { $0.move(to: a); $0.addLine(to: b) }, with: .color(SectionsTheme.accent.opacity(0.45)), style: style)
        }
        for c in cards where CanvasMath.isVisible(c, vis) {
            guard let n = byId[c.id] else { continue }
            let rect = CGRect(x: CGFloat(c.x) * k + tx, y: CGFloat(c.y) * k + ty, width: CGFloat(c.w) * k, height: CGFloat(c.h) * k)
            let fillArgb: UInt32 = c.color != 0 ? c.color : (c.style == .page ? cfg.pageColor : CanvasPalette.postit[stableIndex(c.id, CanvasPalette.postit.count)])
            let inkArgb = cfg.ink != 0 ? cfg.ink : CanvasPalette.autoInk(fillArgb)
            let dim = highlight.map { !$0.contains(c.id) } ?? false
            var card = ctx
            card.opacity = dim ? 0.25 : 1
            card.translateBy(x: rect.midX, y: rect.midY)
            card.rotate(by: .degrees(Double(CanvasMath.tilt(c.id))))
            let local = CGRect(x: -rect.width / 2, y: -rect.height / 2, width: rect.width, height: rect.height)
            card.fill(Path(roundedRect: local.offsetBy(dx: 2, dy: 3), cornerRadius: 4 * k), with: .color(.black.opacity(0.25)))
            card.fill(Path(roundedRect: local, cornerRadius: 4 * k), with: .color(Color(argb: fillArgb)))
            guard k > 0.35 else { continue }
            let ink = Color(argb: inkArgb)
            let pad = 10 * k
            let inner = local.insetBy(dx: pad, dy: pad)
            card.draw(Text(n.displayTitle).font(.system(size: 14 * k, weight: .bold)).foregroundColor(ink),
                      in: CGRect(x: inner.minX, y: inner.minY, width: inner.width, height: 40 * k))
            card.draw(Text(n.snippet).font(.system(size: 11.5 * k)).foregroundColor(ink.opacity(0.85)),
                      in: CGRect(x: inner.minX, y: inner.minY + 40 * k, width: inner.width, height: max(0, inner.height - 40 * k)))
        }
        if cards.isEmpty {
            let fg: Color = cfg.bg == .dark ? SectionsTheme.sub : .black.opacity(0.5)
            ctx.draw(Text("Long-press the board to add a note.").font(.system(size: 14)).foregroundColor(fg),
                     at: CGPoint(x: sz.width / 2, y: sz.height / 2))
        }
    }
}

/// Board background, page colour, ink, Fit all, Show hidden cards. Kotlin source: NoteCanvasSheet.kt.
struct NoteBoardSettings: View {
    @Binding var config: CanvasConfig
    let hiddenCount: Int
    let onFit: () -> Void
    let onShowAll: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var hex = ""

    var body: some View {
        NavigationStack {
            Form {
                Section("Background") {
                    Picker("Background", selection: $config.bg) {
                        Text("Dark").tag(BoardBg.dark)
                        Text("Paper").tag(BoardBg.paper)
                        Text("Grid").tag(BoardBg.grid)
                        Text("Dots").tag(BoardBg.dots)
                    }
                    .pickerStyle(.segmented)
                }
                Section("Page colour") {
                    swatches(CanvasPalette.all, current: config.pageColor) { config.pageColor = $0 }
                    HStack {
                        TextField("#RRGGBB", text: $hex).textInputAutocapitalization(.characters).autocorrectionDisabled()
                        Button("Apply") { if let c = CanvasPalette.parseHex(hex) { config.pageColor = c } }
                    }
                }
                Section("Ink") {
                    swatches(CanvasPalette.inks, current: config.ink) { config.ink = $0 }
                    Text("The first swatch picks black or white ink for each card.").font(.footnote).foregroundColor(SectionsTheme.sub)
                }
                Section {
                    Button("Fit all cards") { onFit(); dismiss() }
                    if hiddenCount > 0 { Button("Show \(hiddenCount) hidden card\(hiddenCount == 1 ? "" : "s")") { onShowAll() } }
                }
            }
            .navigationTitle("Board")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .preferredColorScheme(.dark)
        .presentationDetents([.medium, .large])
    }

    private func swatches(_ colors: [UInt32], current: UInt32, pick: @escaping (UInt32) -> Void) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 10) {
                ForEach(Array(colors.enumerated()), id: \.offset) { _, c in
                    Button { pick(c) } label: {
                        Circle()
                            .fill(c == 0 ? AnyShapeStyle(LinearGradient(colors: [.black, .white], startPoint: .leading, endPoint: .trailing)) : AnyShapeStyle(Color(argb: c)))
                            .frame(width: 30, height: 30)
                            .overlay(Circle().stroke(c == current ? SectionsTheme.accent : SectionsTheme.border, lineWidth: c == current ? 3 : 1))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(c == 0 ? "Automatic" : CanvasPalette.hex(c))
                }
            }
            .padding(.vertical, 4)
        }
    }
}

extension Color {
    /// ARGB as stored by CanvasState.
    init(argb: UInt32) {
        self.init(.sRGB, red: Double((argb >> 16) & 0xFF) / 255, green: Double((argb >> 8) & 0xFF) / 255,
                  blue: Double(argb & 0xFF) / 255, opacity: Double((argb >> 24) & 0xFF) / 255)
    }
}
