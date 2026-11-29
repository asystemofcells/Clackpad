import Foundation

enum SpacePull: Equatable {
    case tap, comma, period, language, learning, cancelled

    static func release(x: CGFloat, y: CGFloat) -> Self {
        let horizontal = abs(x)
        let vertical = abs(y)
        if horizontal >= 28, horizontal > vertical { return x > 0 ? .comma : .period }
        if vertical >= 34, vertical > horizontal { return y > 0 ? .language : .learning }
        return hypot(x, y) < 20 ? .tap : .cancelled
    }
}

enum KeyboardGesture: Equatable {
    case twoUp, twoDown, twoLeft, twoRight, pinchIn, pinchOut, threeUp, threeDown

    static func classify(fingers: Int, x: CGFloat, y: CGFloat, pinch: CGFloat) -> Self? {
        if fingers >= 3 {
            guard abs(y) > 34 else { return nil }
            return y < 0 ? .threeUp : .threeDown
        }
        guard fingers == 2 else { return nil }
        if abs(pinch) > 60 { return pinch > 0 ? .pinchOut : .pinchIn }
        guard hypot(x, y) > 34 else { return nil }
        if abs(y) > abs(x) { return y < 0 ? .twoUp : .twoDown }
        return x < 0 ? .twoLeft : .twoRight
    }

    var direction: Int {
        switch self {
        case .twoUp, .twoLeft, .pinchIn, .threeUp: return -1
        case .twoDown, .twoRight, .pinchOut, .threeDown: return 1
        }
    }
}
