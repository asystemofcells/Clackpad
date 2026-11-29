import UIKit
import UIKit.UIGestureRecognizerSubclass

final class MultiFingerRecognizer: UIGestureRecognizer {
    private var fingers: [UITouch] = []
    private var anchor = CGPoint.zero
    private var span: CGFloat = 0
    private var mostFingers = 0
    private(set) var gesture: KeyboardGesture?

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        super.touchesBegan(touches, with: event)
        fingers.append(contentsOf: touches.sorted { $0.timestamp < $1.timestamp })
        guard fingers.count >= 2, state == .possible else { return }
        mostFingers = max(mostFingers, fingers.count)
        if let sample { (anchor, span) = sample }
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) {
        super.touchesMoved(touches, with: event)
        guard state == .possible, let sample else { return }
        gesture = KeyboardGesture.classify(fingers: mostFingers, x: sample.0.x - anchor.x,
                                           y: sample.0.y - anchor.y, pinch: sample.1 - span)
        if gesture != nil { state = .began }
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) {
        super.touchesEnded(touches, with: event)
        fingers.removeAll { touches.contains($0) }
        guard fingers.isEmpty else { return }
        state = state == .possible ? .failed : .ended
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) {
        super.touchesCancelled(touches, with: event)
        state = .cancelled
    }

    override func reset() {
        super.reset()
        fingers.removeAll(keepingCapacity: true)
        gesture = nil
        mostFingers = 0
    }

    private var sample: (CGPoint, CGFloat)? {
        guard let a = fingers.first?.location(in: view), fingers.count >= 2 else { return nil }
        let b = fingers[1].location(in: view)
        return (CGPoint(x: (a.x + b.x) / 2, y: (a.y + b.y) / 2), hypot(a.x - b.x, a.y - b.y))
    }
}
