import SwiftUI
import UIKit
import CoreImage
import CoreImage.CIFilterBuiltins
import ClackpadCore
import ClackpadKit

/// The live keyboard preview at the top of Appearance, Keys and Trackpad. Kotlin source:
/// SettingsActivity's docked preview (the WebView/native board with `preview=1`). Uses the
/// real `ClackpadBoardView` with `isPreview = true`, so it draws exactly like the keyboard,
/// and reloads its config on every pref change. Colour-blind simulation (`color_blind_sim`) is
/// applied to the preview only, never to the keyboard.
struct PreviewPanel: View {
    @EnvironmentObject var model: AppModel
    @State private var height: CGFloat = 260

    var body: some View {
        let collapsed = model.bool("preview_collapsed", false)
        VStack(spacing: 6) {
            HStack {
                Text("Live preview").font(.caption.bold()).foregroundStyle(Theme.sub)
                Spacer()
                Menu {
                    Picker("Colour-blind view", selection: model.string("color_blind_sim", "none")) {
                        Text("Off").tag("none")
                        Text("Deuteranopia").tag("deuteranopia")
                        Text("Protanopia").tag("protanopia")
                        Text("Tritanopia").tag("tritanopia")
                    }
                } label: { Image(systemName: "eye") }
                .accessibilityLabel("Colour-blind preview")
                Button { collapsed.wrappedValue.toggle() } label: {
                    Image(systemName: collapsed.wrappedValue ? "chevron.down" : "chevron.up")
                }
                .accessibilityLabel(collapsed.wrappedValue ? "Show preview" : "Hide preview")
            }
            .padding(.horizontal, 12)
            if !collapsed.wrappedValue {
                PreviewBoard(revision: model.revision, prefs: model.prefs,
                             cbMode: model.prefs.string("color_blind_sim", "none"),
                             onHeight: { h in if abs(h - height) > 0.5 { height = h } })
                    .frame(height: height)
                .accessibilityLabel("Keyboard preview")
            }
        }
        .padding(.vertical, 8)
    }
}

struct PreviewBoard: UIViewRepresentable {
    let revision: Int
    let prefs: Prefs
    let cbMode: String
    /// The board's preferred height for the current width (reported after each layout).
    let onHeight: (CGFloat) -> Void

    func makeUIView(context: Context) -> PreviewHost {
        let host = PreviewHost()
        host.board.isPreview = true
        host.board.onEvent = { _ in }    // preview never types
        host.board.reloadConfig(prefs)
        host.board.render(BoardState())
        return host
    }

    func updateUIView(_ host: PreviewHost, context: Context) {
        if context.coordinator.lastRevision != revision {
            context.coordinator.lastRevision = revision
            host.board.reloadConfig(prefs)
            host.board.render(BoardState())
        }
        host.cbMode = cbMode
        host.onHeight = onHeight
        host.setNeedsLayout()
    }

    func makeCoordinator() -> Coordinator { Coordinator() }
    final class Coordinator { var lastRevision = -1 }
}

/// Holds the board and, when a colour-blind mode is on, an image overlay of the board run
/// through the CVD matrix (CIColorMatrix with ColorBlindMatrix's rows). The overlay is
/// re-snapshotted after each layout, so it follows the live board.
final class PreviewHost: UIView {
    let board = ClackpadBoardView()
    private let overlay = UIImageView()
    private let ci = CIContext()
    var cbMode = "none" { didSet { if cbMode != oldValue { setNeedsLayout() } } }
    var onHeight: ((CGFloat) -> Void)?
    private var reportedHeight: CGFloat = 0

    override init(frame: CGRect) {
        super.init(frame: frame)
        clipsToBounds = true
        addSubview(board)
        overlay.isUserInteractionEnabled = false
        overlay.contentMode = .scaleToFill
        addSubview(overlay)
        // The preview is decoration; VoiceOver users get one element (see PreviewPanel).
        board.accessibilityElementsHidden = true
    }
    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        board.frame = bounds
        overlay.frame = bounds
        if bounds.width > 0 {
            let h = max(160, board.preferredHeight(forWidth: bounds.width, landscape: false))
            if abs(h - reportedHeight) > 0.5 {
                reportedHeight = h
                let cb = onHeight
                DispatchQueue.main.async { cb?(h) }
            }
        }
        guard let m = ColorBlindMatrix.matrix(cbMode), bounds.width > 0 else { overlay.isHidden = true; return }
        DispatchQueue.main.async { [weak self] in self?.refreshOverlay(m) }
    }

    private func refreshOverlay(_ m: [Double]) {
        overlay.isHidden = true
        let img = UIGraphicsImageRenderer(bounds: board.bounds).image { _ in
            board.drawHierarchy(in: board.bounds, afterScreenUpdates: true)
        }
        guard let input = CIImage(image: img) else { return }
        let f = CIFilter.colorMatrix()
        f.inputImage = input
        f.rVector = CIVector(x: m[0], y: m[1], z: m[2], w: 0)
        f.gVector = CIVector(x: m[3], y: m[4], z: m[5], w: 0)
        f.bVector = CIVector(x: m[6], y: m[7], z: m[8], w: 0)
        f.aVector = CIVector(x: 0, y: 0, z: 0, w: 1)
        guard let out = f.outputImage, let cg = ci.createCGImage(out, from: input.extent) else { return }
        overlay.image = UIImage(cgImage: cg, scale: img.scale, orientation: .up)
        overlay.isHidden = false
    }
}
