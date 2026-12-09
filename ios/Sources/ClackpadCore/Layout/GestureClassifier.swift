import Foundation

/// Multi-touch gesture recognition (2/3-finger swipes, pinch). Port of GestureClassifier.kt and
/// the platform-free half of GestureAdapter.kt.
public enum PointerAction: Sendable { case down, move, up, cancel }

public struct BoardPointerEvent: Equatable, Sendable {
    public let pointerId: Int
    public let action: PointerAction
    public let x: Double
    public let y: Double
    public let t: Int64
    public init(_ pointerId: Int, _ action: PointerAction, _ x: Double, _ y: Double, _ t: Int64 = 0) {
        self.pointerId = pointerId; self.action = action; self.x = x; self.y = y; self.t = t
    }
}

public enum GestureSlot {
    public static let twoUp = "gest_2up"
    public static let twoDown = "gest_2down"
    public static let twoLeft = "gest_2left"
    public static let twoRight = "gest_2right"
    public static let pinchIn = "gest_pinch_in"
    public static let pinchOut = "gest_pinch_out"
    public static let threeUp = "gest_3up"
    public static let threeDown = "gest_3down"
    /// The `BoardEvent.gesture` name for a slot.
    public static func eventName(_ slot: String) -> String {
        switch slot {
        case twoUp: return "2up"
        case twoDown: return "2down"
        case twoLeft: return "2left"
        case twoRight: return "2right"
        case pinchIn: return "pinchIn"
        case pinchOut: return "pinchOut"
        case threeUp: return "3up"
        case threeDown: return "3down"
        default: return slot
        }
    }
}

public struct GestureConfig: Equatable, Sendable {
    public var multiGestures = true
    public var gest2up = "volume"
    public var gest2down = "volume"
    public var gest2left = "wordjump"
    public var gest2right = "wordjump"
    public var gestPinchIn = "none"
    public var gestPinchOut = "none"
    public var gest3up = "none"
    public var gest3down = "none"
    public init() {}
    public init(prefs p: Prefs) {
        multiGestures = p.bool("multi_gestures", true)
        gest2up = p.string("gest_2up", "volume"); gest2down = p.string("gest_2down", "volume")
        gest2left = p.string("gest_2left", "wordjump"); gest2right = p.string("gest_2right", "wordjump")
        gestPinchIn = p.string("gest_pinch_in", "none"); gestPinchOut = p.string("gest_pinch_out", "none")
        gest3up = p.string("gest_3up", "none"); gest3down = p.string("gest_3down", "none")
    }
    public func actionFor(_ slot: String) -> String {
        switch slot {
        case GestureSlot.twoUp: return gest2up
        case GestureSlot.twoDown: return gest2down
        case GestureSlot.twoLeft: return gest2left
        case GestureSlot.twoRight: return gest2right
        case GestureSlot.pinchIn: return gestPinchIn
        case GestureSlot.pinchOut: return gestPinchOut
        case GestureSlot.threeUp: return gest3up
        case GestureSlot.threeDown: return gest3down
        default: return "none"
        }
    }
}

public enum GestureEvent: Equatable, Sendable {
    case oneShot(slot: String, action: String)
    case continuousStart(slot: String, action: String)
    case continuousStep(slot: String, action: String, dir: Int)
    case continuousEnd(slot: String, action: String)
}

public final class GestureClassifier {
    static let travel = 34.0, pinchDelta = 60.0, volumeStep = 46.0, wordStep = 64.0
    static let continuousKinds: Set<String> = ["vol", "volh", "word", "wordv"]

    public var config: GestureConfig
    private var ids: [Int] = []
    private var pos: [Int: (Double, Double)] = [:]
    private var primaryA: Int?, primaryB: Int?
    private var cx0 = 0.0, cy0 = 0.0, cx = 0.0, cy = 0.0, pinchStart = 0.0
    private var multiN = 0
    private var kind: String?
    private var volAcc = 0.0, wordAcc = 0.0
    private var contSlot: String?, contAction: String?

    public init(config: GestureConfig = GestureConfig()) { self.config = config }

    /// Whether a multi-finger gesture is being tracked (2+ fingers seen since the last full lift).
    public var multiActive: Bool { multiN >= 2 }

    public func onEvent(_ e: BoardPointerEvent) -> [GestureEvent] {
        if !config.multiGestures { return [] }
        switch e.action {
        case .down: return onDown(e)
        case .move: return onMove(e)
        case .up, .cancel: return onLift(e)
        }
    }
    public func reset() { ids.removeAll(); pos.removeAll(); fullReset() }

    private func onDown(_ e: BoardPointerEvent) -> [GestureEvent] {
        if pos[e.pointerId] == nil { ids.append(e.pointerId) }
        pos[e.pointerId] = (e.x, e.y)
        let n = ids.count
        if n < 2 { return [] }
        let ended = endContinuousIfAny()
        reinit(n)
        return ended
    }
    private func reinit(_ n: Int) {
        primaryA = ids.count > 0 ? ids[0] : nil
        primaryB = ids.count > 1 ? ids[1] : nil
        if let a = primaryA.flatMap({ pos[$0] }), let b = primaryB.flatMap({ pos[$0] }) {
            cx0 = (a.0 + b.0) / 2; cy0 = (a.1 + b.1) / 2
            cx = cx0; cy = cy0
            pinchStart = hypot(a.0 - b.0, a.1 - b.1)
        }
        multiN = n
        kind = nil; volAcc = 0; wordAcc = 0; contSlot = nil; contAction = nil
    }
    private func onMove(_ e: BoardPointerEvent) -> [GestureEvent] {
        guard pos[e.pointerId] != nil else { return [] }
        pos[e.pointerId] = (e.x, e.y)
        guard let a = primaryA.flatMap({ pos[$0] }), let b = primaryB.flatMap({ pos[$0] }) else { return [] }
        let ncx = (a.0 + b.0) / 2, ncy = (a.1 + b.1) / 2
        let newDist = hypot(a.0 - b.0, a.1 - b.1)
        let dcx = ncx - cx, dcy = ncy - cy
        cx = ncx; cy = ncy
        var events: [GestureEvent] = []
        if kind == nil {
            let tx = cx - cx0, ty = cy - cy0
            let travel = hypot(tx, ty)
            if multiN >= 3 {
                if travel > Self.travel { fireOnceAndLock(ty < 0 ? GestureSlot.threeUp : GestureSlot.threeDown, &events) }
            } else if abs(newDist - pinchStart) > Self.pinchDelta {
                fireOnceAndLock(newDist > pinchStart ? GestureSlot.pinchOut : GestureSlot.pinchIn, &events)
            } else if travel > Self.travel {
                let vert = abs(ty) > abs(tx)
                let slot = vert ? (ty < 0 ? GestureSlot.twoUp : GestureSlot.twoDown) : (tx > 0 ? GestureSlot.twoRight : GestureSlot.twoLeft)
                let action = config.actionFor(slot)
                switch action {
                case "volume":
                    kind = vert ? "vol" : "volh"; contSlot = slot; contAction = "volume"
                    events.append(.continuousStart(slot: slot, action: "volume"))
                case "wordjump":
                    kind = vert ? "wordv" : "word"; contSlot = slot; contAction = "wordjump"
                    events.append(.continuousStart(slot: slot, action: "wordjump"))
                default:
                    fireOnceAndLock(slot, &events, action)
                }
            }
        }
        switch kind {
        case "vol":
            volAcc += dcy
            while volAcc <= -Self.volumeStep { events.append(step(1)); volAcc += Self.volumeStep }
            while volAcc >= Self.volumeStep { events.append(step(-1)); volAcc -= Self.volumeStep }
        case "volh":
            volAcc += dcx
            while volAcc >= Self.volumeStep { events.append(step(1)); volAcc -= Self.volumeStep }
            while volAcc <= -Self.volumeStep { events.append(step(-1)); volAcc += Self.volumeStep }
        case "word":
            wordAcc += dcx
            while wordAcc >= Self.wordStep { events.append(step(1)); wordAcc -= Self.wordStep }
            while wordAcc <= -Self.wordStep { events.append(step(-1)); wordAcc += Self.wordStep }
        case "wordv":
            wordAcc += dcy
            while wordAcc >= Self.wordStep { events.append(step(1)); wordAcc -= Self.wordStep }
            while wordAcc <= -Self.wordStep { events.append(step(-1)); wordAcc += Self.wordStep }
        default: break
        }
        return events
    }
    private func step(_ dir: Int) -> GestureEvent { .continuousStep(slot: contSlot!, action: contAction!, dir: dir) }
    private func fireOnceAndLock(_ slot: String, _ events: inout [GestureEvent], _ override: String? = nil) {
        let action = override ?? config.actionFor(slot)
        kind = "fired"
        if action != "none" { events.append(.oneShot(slot: slot, action: action)) }
    }
    private func onLift(_ e: BoardPointerEvent) -> [GestureEvent] {
        pos.removeValue(forKey: e.pointerId)
        ids.removeAll { $0 == e.pointerId }
        if e.pointerId == primaryA || e.pointerId == primaryB {
            let replacement = ids.first { $0 != primaryA && $0 != primaryB }
            if e.pointerId == primaryA { primaryA = replacement } else { primaryB = replacement }
        }
        if ids.isEmpty {
            let ended = endContinuousIfAny()
            fullReset()
            return ended
        }
        return []
    }
    private func endContinuousIfAny() -> [GestureEvent] {
        if let k = kind, Self.continuousKinds.contains(k), let s = contSlot, let a = contAction { return [.continuousEnd(slot: s, action: a)] }
        return []
    }
    private func fullReset() {
        primaryA = nil; primaryB = nil; multiN = 0; kind = nil; volAcc = 0; wordAcc = 0
        contSlot = nil; contAction = nil; cx0 = 0; cy0 = 0; cx = 0; cy = 0; pinchStart = 0
    }
}

/// Feeds raw pointer events to the classifier and the spacebar pull detector together.
/// Port of GestureAdapter.kt minus the Android `MotionEvent` unpacking.
public final class GestureAdapter {
    public let classifier: GestureClassifier
    public let spacePull = SpacebarPullDetector()
    private var spacePointerId = -1
    public init(config: GestureConfig = GestureConfig()) { classifier = GestureClassifier(config: config) }
    public var config: GestureConfig {
        get { classifier.config }
        set { classifier.config = newValue }
    }
    public func onPointer(_ e: BoardPointerEvent, isOnSpaceKey: (Double, Double) -> Bool) -> (gestures: [GestureEvent], pull: PullOutcome?) {
        var pull: PullOutcome?
        let g = classifier.onEvent(e)
        switch e.action {
        case .down:
            if spacePointerId == -1 && isOnSpaceKey(e.x, e.y) { spacePointerId = e.pointerId; spacePull.onDown(e.x, e.y) }
        case .move:
            if e.pointerId == spacePointerId { spacePull.onMove(e.x, e.y) }
        case .up:
            if e.pointerId == spacePointerId { pull = spacePull.onUp(e.x, e.y); spacePointerId = -1 }
        case .cancel:
            if spacePointerId != -1 { spacePull.onCancel(); spacePointerId = -1 }
        }
        return (g, pull)
    }
    public func reset() { classifier.reset(); spacePull.onCancel(); spacePointerId = -1 }
}
