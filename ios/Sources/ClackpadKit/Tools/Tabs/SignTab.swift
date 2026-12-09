#if canImport(UIKit)
import UIKit
import ClackpadCore
#if canImport(Vision)
import Vision
#endif

/// Ink pad with two modes. Port of `ToolsTabSign.kt`, `InkRecognizer.kt` and `StrokeOrderView.kt`.
/// - Signature: the strokes, cropped (`InkStrokes.exportRect`), go to the pasteboard as a
///   transparent PNG with dark ink (Full Access).
/// - Handwriting: Vision `VNRecognizeTextRequest` (.accurate, on device) replaces ML Kit
///   Digital Ink; the best candidate is typed, the others are offered as chips.
final class SignTab: ToolsTabBase, ToolsTab {
    static let id = "sign"
    static let title = "Sign"
    static let symbol = "signature"

    private let mode = ChipBar(["Handwriting", "Signature"])
    private let canvas = InkCanvasView()
    private let candidates = ChipBar()
    private var candidateTexts: [String] = []
    private var primary: ToolsButton!
    private var handwriting: Bool { mode.selectedIndex == 0 }

    override func build() {
        mode.selectedIndex = prefs.string("sign_mode", "hand") == "sig" ? 1 : 0
        mode.onSelect = { [weak self] i in
            guard let self else { return }
            self.prefs.set("sign_mode", i == 1 ? "sig" : "hand")
            self.updateMode()
        }
        candidates.onSelect = { [weak self] i in
            guard let self, self.candidateTexts.indices.contains(i) else { return }
            self.host.commitText(self.candidateTexts[i])
            self.canvas.clear()
            self.candidates.setTitles([])
        }
        candidates.isHidden = true
        primary = ToolsButton("Write", symbol: "text.cursor", primary: true) { [weak self] in self?.commit() }
        let undo = ToolsButton(nil, symbol: "arrow.uturn.backward") { [weak self] in self?.canvas.undo() }
        undo.accessibilityLabel = "Undo stroke"
        let clear = ToolsButton("Clear") { [weak self] in self?.canvas.clear(); self?.candidates.isHidden = true }
        let s = UIStackView(arrangedSubviews: [mode, canvas, candidates, hstack([undo, clear, primary])])
        s.axis = .vertical
        s.spacing = 6
        addSubview(s)
        s.pinEdges(to: self, UIEdgeInsets(top: 8, left: 10, bottom: 8, right: 10))
        updateMode()
    }

    func tabDidAppear() {}
    func tabWillDisappear() {}

    private func updateMode() {
        primary.setTitle(handwriting ? "Write" : "Copy signature")
        canvas.accessibilityLabel = handwriting ? "Handwriting pad" : "Signature pad"
        candidates.isHidden = true
        #if !canImport(Vision)
        if handwriting { flash.show("Handwriting recognition isn't available") }
        #endif
    }

    private func commit() {
        guard !canvas.strokes.isEmpty else { return flash.show(handwriting ? "Write something first" : "Sign first") }
        if handwriting { recognize() } else {
            guard let png = canvas.exportPNG(ink: UIColor(white: 0.07, alpha: 1), background: nil, maxSide: 900) else { return }
            if copyImage(png, uti: "public.png", what: "a signature") { canvas.clear() }
        }
    }

    private func recognize() {
        #if canImport(Vision)
        guard let png = canvas.exportPNG(ink: .black, background: .white, maxSide: 1200),
              let cg = UIImage(data: png)?.cgImage else { return }
        flash.show("Reading…")
        let req = VNRecognizeTextRequest { [weak self] r, err in
            let obs = (r.results as? [VNRecognizedTextObservation]) ?? []
            // Lines top to bottom, each line's best candidate; alternates come from the first line.
            let lines = obs.sorted { $0.boundingBox.minY > $1.boundingBox.minY }
            let best = lines.compactMap { $0.topCandidates(1).first?.string }.joined(separator: " ")
            let alts = lines.count == 1 ? (lines[0].topCandidates(4).dropFirst().map(\.string)) : []
            DispatchQueue.main.async {
                guard let self else { return }
                if err != nil || best.isEmpty { return self.flash.show("Couldn't read that. Try again.", color: ToolsStyle.warn) }
                self.host.commitText(best)
                self.host.vibrate("key")
                self.canvas.clear()
                self.candidateTexts = alts
                self.candidates.setTitles(alts)
                self.candidates.isHidden = alts.isEmpty
                if !alts.isEmpty { self.flash.show("Typed \"\(best)\". Tap an alternative to add it instead.") }
            }
        }
        req.recognitionLevel = .accurate
        req.usesLanguageCorrection = true
        DispatchQueue.global(qos: .userInitiated).async {
            try? VNImageRequestHandler(cgImage: cg, options: [:]).perform([req])
        }
        #else
        flash.show("Handwriting recognition isn't available")
        #endif
    }
}

/// Finger ink surface backed by `InkStrokes` (Core). Draws incrementally with a CAShapeLayer.
final class InkCanvasView: UIView {
    private(set) var strokes = InkStrokes()
    private let shape = CAShapeLayer()

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = ToolsStyle.card
        layer.cornerRadius = 12
        clipsToBounds = true
        shape.strokeColor = UIColor.white.cgColor
        shape.fillColor = nil
        shape.lineWidth = 3.5
        shape.lineCap = .round
        shape.lineJoin = .round
        layer.addSublayer(shape)
        isMultipleTouchEnabled = false
        isAccessibilityElement = true
        accessibilityTraits = .allowsDirectInteraction
    }
    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() { super.layoutSubviews(); shape.frame = bounds }

    private func pt(_ t: UITouch) -> InkStrokes.Point { let p = t.location(in: self); return .init(Double(p.x), Double(p.y)) }
    override func touchesBegan(_ t: Set<UITouch>, with e: UIEvent?) { if let x = t.first { strokes.begin(pt(x)); redraw() } }
    override func touchesMoved(_ t: Set<UITouch>, with e: UIEvent?) {
        guard let x = t.first else { return }
        for c in e?.coalescedTouches(for: x) ?? [x] { strokes.add(pt(c)) }
        redraw()
    }
    override func touchesEnded(_ t: Set<UITouch>, with e: UIEvent?) { strokes.end(); redraw() }
    override func touchesCancelled(_ t: Set<UITouch>, with e: UIEvent?) { strokes.end(); redraw() }

    func undo() { strokes.undo(); redraw() }
    func clear() { strokes.clear(); redraw() }

    private func path(offset: CGPoint = .zero, scale: CGFloat = 1) -> UIBezierPath {
        let p = UIBezierPath()
        for s in strokes.strokes {
            guard let f = s.first else { continue }
            p.move(to: CGPoint(x: (CGFloat(f.x) - offset.x) * scale, y: (CGFloat(f.y) - offset.y) * scale))
            if s.count == 1 { p.addLine(to: CGPoint(x: (CGFloat(f.x) - offset.x) * scale + 0.1, y: (CGFloat(f.y) - offset.y) * scale)) }
            for q in s.dropFirst() { p.addLine(to: CGPoint(x: (CGFloat(q.x) - offset.x) * scale, y: (CGFloat(q.y) - offset.y) * scale)) }
        }
        return p
    }

    private func redraw() { shape.path = path().cgPath }

    /// PNG of the cropped strokes, longest side at most `maxSide` pixels.
    func exportPNG(ink: UIColor, background: UIColor?, maxSide: CGFloat) -> Data? {
        guard let r = strokes.exportRect(pad: 16) else { return nil }
        let k = min(3, maxSide / CGFloat(max(r.w, r.h)))
        let size = CGSize(width: CGFloat(r.w) * k, height: CGFloat(r.h) * k)
        let fmt = UIGraphicsImageRendererFormat()
        fmt.scale = 1
        fmt.opaque = background != nil
        let p = path(offset: CGPoint(x: r.x, y: r.y), scale: k)
        p.lineWidth = shape.lineWidth * k
        p.lineCapStyle = .round
        p.lineJoinStyle = .round
        return UIGraphicsImageRenderer(size: size, format: fmt).pngData { ctx in
            if let bg = background { bg.setFill(); ctx.fill(CGRect(origin: .zero, size: size)) }
            ink.setStroke()
            p.stroke()
        }
    }
}
#endif
