#if canImport(UIKit)
import UIKit
import ClackpadCore

/// The keyboard extension's input view. Adopting `UIInputViewAudioFeedback` is what lets
/// `UIDevice.current.playInputClick()` sound (the "system" key sound).
public final class ClackpadInputView: UIInputView, UIInputViewAudioFeedback {
    public var enableInputClicksWhenVisible: Bool { true }
}

/// Board plus the tools panel laid over it, with the height the board asks for.
/// Android counterpart: HorizKeebService's rootContainer + applyWindowGeometry /
/// relayoutDockedHeight, and the tools panel mounted over the board (NativeToolsPanel).
public final class KeyboardRootView: UIView {
    public let board: BoardSurface
    public private(set) var toolsPanel: UIView?
    private var heightConstraint: NSLayoutConstraint?
    /// Extra height the tools panel may take above the board's own (0 = same as the board).
    public var toolsExtraHeight: CGFloat = 0

    public init(board: BoardSurface) {
        self.board = board
        super.init(frame: .zero)
        translatesAutoresizingMaskIntoConstraints = false
        board.translatesAutoresizingMaskIntoConstraints = false
        addSubview(board)
        NSLayoutConstraint.activate([
            board.leadingAnchor.constraint(equalTo: leadingAnchor),
            board.trailingAnchor.constraint(equalTo: trailingAnchor),
            board.topAnchor.constraint(equalTo: topAnchor),
            board.bottomAnchor.constraint(equalTo: bottomAnchor),
        ])
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    /// Pin into the input view controller's view and own its height.
    public func install(in container: UIView) {
        container.addSubview(self)
        NSLayoutConstraint.activate([
            leadingAnchor.constraint(equalTo: container.leadingAnchor),
            trailingAnchor.constraint(equalTo: container.trailingAnchor),
            topAnchor.constraint(equalTo: container.topAnchor),
            bottomAnchor.constraint(equalTo: container.bottomAnchor),
        ])
        // Priority below required: UIKit adds its own (temporary) height constraint while the
        // keyboard animates in, and two required ones would conflict.
        let h = container.heightAnchor.constraint(equalToConstant: 260)
        h.priority = UILayoutPriority(999)
        h.isActive = true
        heightConstraint = h
    }

    /// Recompute the height for a width / orientation (viewWillAppear, rotation, prefs change).
    /// `screen` is the whole screen's size (a keyboard spans it, in split view and Stage Manager too).
    public func updateHeight(width: CGFloat, screen: CGSize) {
        guard width > 0 else { return }
        let landscape = screen.width > screen.height
        var h = board.preferredHeight(forWidth: width, landscape: landscape)
        // Never cover more of the screen than the system keyboard roughly would.
        let cap = screen.height * (landscape ? 0.62 : 0.55)
        if cap > 0 { h = min(h, cap) }
        h = max(h, 120)
        if let c = heightConstraint, abs(c.constant - h) > 0.5 { c.constant = h }
    }

    public func showTools(_ panel: UIView) {
        if toolsPanel !== panel {
            toolsPanel?.removeFromSuperview()
            panel.translatesAutoresizingMaskIntoConstraints = false
            addSubview(panel)
            NSLayoutConstraint.activate([
                panel.leadingAnchor.constraint(equalTo: leadingAnchor),
                panel.trailingAnchor.constraint(equalTo: trailingAnchor),
                panel.topAnchor.constraint(equalTo: topAnchor),
                panel.bottomAnchor.constraint(equalTo: bottomAnchor),
            ])
            toolsPanel = panel
        }
        panel.isHidden = false
        bringSubviewToFront(panel)
    }

    public func hideTools() { toolsPanel?.isHidden = true }

    public var toolsVisible: Bool { toolsPanel.map { !$0.isHidden } ?? false }

    /// Memory warning: drop the panel (it is rebuilt on the next open).
    public func dropTools() {
        toolsPanel?.removeFromSuperview()
        toolsPanel = nil
    }
}
#endif
