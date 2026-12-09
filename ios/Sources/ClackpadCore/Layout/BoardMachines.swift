import Foundation

/// Drag-left-on-backspace delete. Port of ScrubDeleteMath.kt.
public final class ScrubDeleteMath {
    public static let engageKeys = 0.35, stepKeys = 0.30
    public static let maxDeletesDefault = 400
    let engageDist: Double, stepDist: Double, maxDeletes: Int
    var downX = 0.0, downY = 0.0, refX = 0.0
    public private(set) var engaged = false
    public private(set) var deleted = 0
    public init(keyWidth: Double, minStep: Double = 0, maxDeletes: Int = ScrubDeleteMath.maxDeletesDefault) {
        engageDist = max(keyWidth * Self.engageKeys, minStep)
        stepDist = max(max(keyWidth * Self.stepKeys, minStep), 0.0001)
        self.maxDeletes = maxDeletes
    }
    public func begin(_ x: Double, _ y: Double) { downX = x; downY = y; refX = x; engaged = false; deleted = 0 }
    /// Number of deletes this sample fires.
    public func onSample(_ x: Double, _ y: Double) -> Int {
        if deleted >= maxDeletes { return 0 }
        var fired = 0
        if !engaged {
            let left = downX - x
            if left < engageDist || left < abs(y - downY) { return 0 }
            engaged = true; refX = downX - engageDist; deleted = 1; fired = 1
        }
        if x >= refX { refX = x; return fired }
        let n = min(Int((refX - x) / stepDist), maxDeletes - deleted)
        if n <= 0 { return fired }
        refX -= Double(n) * stepDist
        deleted += n
        return fired + n
    }
}

/// Backspace auto-repeat timing (NativeKeyboardView DEL_* constants).
public enum DeleteRepeat {
    public static let holdMs = 360
    public static let startMs = 145
    public static let floorMs = 26
    public static let stepMs = 9
    public static let maxRepeats = 300
    /// Interval before the repeat after `count` repeats.
    public static func interval(afterCount count: Int) -> Int { max(floorMs, startMs - count * stepMs) }
}

/// The shift key's tap / double-tap-lock / hold-chord state machine. Port of NativeKeyboardView's
/// `tapShift`, `shiftDown`, `shiftUp`, `spendOneShotShift` (shift lives in the function row or a grid cell).
public final class ShiftMachine {
    public private(set) var state: ShiftState = .off
    public var dblTapMs: Int64 = 300
    var lastShiftTapMs: Int64 = -1_000_000
    var lastTapReleasedLock = false
    public private(set) var held = false
    var usedDuringHold = false
    var downAtMs: Int64 = 0
    var downWasOn = false, downWasLocked = false, pressSwallowed = false
    public init() {}

    /// Adopt the controller's state (autocap etc.) without touching the tap timing.
    public func adopt(_ s: ShiftState) { state = s }

    public func tap(now: Int64) {
        let quick = now - lastShiftTapMs < dblTapMs
        if state == .locked {
            state = .off; lastShiftTapMs = now; lastTapReleasedLock = true
        } else if quick && lastTapReleasedLock {
            lastShiftTapMs = -1_000_000; lastTapReleasedLock = false
        } else if quick {
            state = .locked; lastShiftTapMs = -1_000_000
        } else {
            state = state == .once ? .off : .once
            lastShiftTapMs = now; lastTapReleasedLock = false
        }
    }
    public func down(now: Int64) {
        let quick = now - lastShiftTapMs < dblTapMs
        held = true; usedDuringHold = false; downAtMs = now
        downWasOn = state != .off; downWasLocked = state == .locked; pressSwallowed = false
        if downWasLocked {
            lastShiftTapMs = now; lastTapReleasedLock = false
        } else if quick && lastTapReleasedLock {
            pressSwallowed = true; lastShiftTapMs = -1_000_000; lastTapReleasedLock = false
        } else if quick {
            lastShiftTapMs = -1_000_000; state = .locked
        } else {
            lastShiftTapMs = now; lastTapReleasedLock = false
            if state == .off { state = .once }
        }
    }
    public func up(now: Int64, cancelled: Bool = false) {
        held = false
        let wasLocked = downWasLocked
        downWasLocked = false
        if pressSwallowed { pressSwallowed = false; return }
        if state == .locked {
            if wasLocked && !cancelled && !usedDuringHold { state = .off; lastTapReleasedLock = true }
            return
        }
        let quick = now - downAtMs < 280
        if downWasOn && quick { state = .off; return }
        if !quick || usedDuringHold { state = .off }
    }
    /// A letter was typed: a one-shot shift is spent (unless the shift key is held).
    public func spendOneShot() {
        if held { usedDuringHold = true }
        if state == .once && !held { state = .off }
    }
}

/// Ctrl / Alt: tap arms one-shot, hold chords. Port of NativeKeyboardView's modifier logic.
public final class ModifierMachine {
    public private(set) var ctrlArmed = false, altArmed = false, ctrlHeld = false, altHeld = false
    var holdUsed = false
    var tapToSwallow: String?
    public init() {}
    public var ctrlOn: Bool { ctrlArmed || ctrlHeld }
    public var altOn: Bool { altArmed || altHeld }
    public func down(_ token: String) {
        tapToSwallow = nil; holdUsed = false
        if token == "ctrl" { ctrlHeld = true; altHeld = false; altArmed = false } else { altHeld = true; ctrlHeld = false; ctrlArmed = false }
    }
    public func up(_ token: String) {
        let wasHeld = token == "ctrl" ? ctrlHeld : altHeld
        if !wasHeld { return }
        ctrlHeld = false; altHeld = false
        if holdUsed { ctrlArmed = false; altArmed = false; tapToSwallow = token }
        holdUsed = false
    }
    /// A tap on the ctrl/alt tile. Returns false if the tap was swallowed (it ended a chord).
    @discardableResult public func tap(_ token: String) -> Bool {
        if tapToSwallow == token { tapToSwallow = nil; return false }
        if token == "ctrl" { ctrlArmed.toggle(); altArmed = false } else { altArmed.toggle(); ctrlArmed = false }
        return true
    }
    public func keyFired() { if ctrlHeld || altHeld { holdUsed = true } }
    public func spendOneShot() { if ctrlHeld || altHeld { return }; ctrlArmed = false; altArmed = false }
    public func reset() { ctrlArmed = false; altArmed = false; ctrlHeld = false; altHeld = false; holdUsed = false; tapToSwallow = nil }
}

/// The alt-glyph gesture options for letters (`alt_gesture`: hold / doubletap / swipe / off).
/// Port of NativeKeyboardView.tryFireAltGesture's decision part.
public enum AltGestureMath {
    public enum Outcome: Equatable { case none, consumeOnly, commitAlt, commitAltReplacingLast }
    /// `dist` design units between down and up; `sameKeyRecentTap` = the previous tap was this key within dblTapMs.
    public static func decide(mode: String, dist: Double, sameKeyRecentTap: Bool) -> Outcome {
        switch mode {
        case "swipe": return dist >= 24 ? .commitAlt : (dist >= 20 ? .consumeOnly : .none)
        case "doubletap": return dist >= 14 ? .none : (sameKeyRecentTap ? .commitAltReplacingLast : .none)
        default: return .none
        }
    }
}

/// The optical pad / orb touch state machine: caret steps, tap = click, double-tap = select word,
/// triple-tap = secondary click, double-tap-drag / hold = select drag, two-finger tap = secondary,
/// long hold = edit sheet. Port of NativeTrackpad.kt's touch handling with an injectable clock.
public final class TrackpadGesture {
    public static let tapMs: Int64 = 320
    public static let tapDist = 30.0
    public static let longPressSelectMs: Int64 = 430
    public static let longPressEditMs: Int64 = 550
    public static let moveThreshold = 10.0

    public enum Output: Equatable {
        case pointer(dx: Int, dy: Int)
        case click(secondary: Bool)
        case selectWordTap
        case selectStart
        case selectDrag(granularity: String, steps: Int)
        case dragEnd
        case editRequested
        case feedback(String)
        case bloom(Bool)
    }

    public var padSens = 1.0
    public var padAccel = 0.5
    public var selectGestures = true
    public var editOnHold = true
    public var bloomSlop = TrackpadMath.bloomSlopDp
    public var bloomEnabled = true
    public var orb = false

    public private(set) var down = false
    public private(set) var selecting = false
    var moved = false, lpFired = false, secondDown = false, suppressNextTap = false
    var downX = 0.0, downY = 0.0, lastX = 0.0, lastY = 0.0
    var downT: Int64 = 0, secondDownT: Int64 = 0
    var accX = 0.0, accY = 0.0
    var tapStreak = 0
    var lastTapT: Int64 = -10_000, lastTapX = -1e9, lastTapY = -1e9
    var granularity = "char"
    var bloomOn = false
    /// Deadlines the host should call `tick(now:)` at (select arm, edit open).
    public private(set) var armSelectAt: Int64?
    public private(set) var openEditAt: Int64?

    public init() {}

    public func touchDown(_ x: Double, _ y: Double, now: Int64) -> [Output] {
        var out: [Output] = []
        down = true; downX = x; downY = y; lastX = x; lastY = y; downT = now
        moved = false; accX = 0; accY = 0; lpFired = false; suppressNextTap = false
        let near = hypot(x - lastTapX, y - lastTapY) < Self.tapDist
        let recent = now - lastTapT < Self.tapMs
        if !(near && recent) { tapStreak = 0 }
        selecting = selectGestures && tapStreak == 1 && near && recent
        if selecting { granularity = "char"; out.append(.selectStart) }
        armSelectAt = (selectGestures && !selecting) ? now + Self.longPressSelectMs : nil
        openEditAt = editOnHold ? now + Self.longPressEditMs : nil
        out.append(.feedback(orb ? "trackball" : "trackpad"))
        return out
    }

    /// Fire due timers.
    public func tick(now: Int64) -> [Output] {
        var out: [Output] = []
        if let t = armSelectAt, now >= t {
            armSelectAt = nil
            if down && !moved && !selecting {
                selecting = true; granularity = "char"; accX = 0
                out += [.selectStart, .feedback("action")]
            }
        }
        if let t = openEditAt, now >= t {
            openEditAt = nil
            if down && !moved {
                armSelectAt = nil
                if selecting { selecting = false; out.append(.dragEnd) }
                lpFired = true
                out += [.feedback("action"), .editRequested]
            }
        }
        return out
    }

    public func secondFingerDown(now: Int64) {
        guard down, !moved else { return }
        secondDown = true; secondDownT = now; armSelectAt = nil; openEditAt = nil
    }
    public func secondFingerUp(now: Int64) -> [Output] {
        defer { secondDown = false }
        if secondDown && !moved && now - secondDownT < Self.tapMs {
            suppressNextTap = true
            return [.feedback("action"), .click(secondary: true)]
        }
        return []
    }

    public func touchMove(_ x: Double, _ y: Double, now: Int64) -> [Output] {
        guard down, !lpFired else { return [] }
        var out: [Output] = []
        let ddx = x - lastX, ddy = y - lastY
        lastX = x; lastY = y
        if !moved && hypot(x - downX, y - downY) > Self.moveThreshold {
            moved = true
            if !selecting { armSelectAt = nil }
            openEditAt = nil
        }
        if !bloomOn && bloomEnabled && TrackpadMath.bloomSlopReached(x - downX, y - downY, bloomSlop) {
            bloomOn = true; out.append(.bloom(true))
        }
        var stepsX = 0
        if selecting {
            let g = TrackpadMath.granularityFor(hypot(x - downX, y - downY))
            if g != granularity { granularity = g; accX = 0; out.append(.feedback("action")) }
            let (a, s) = TrackpadMath.accumulateAndDrain(accX, ddx, padAccel, TrackpadMath.selectStep(padSens, granularity))
            accX = a
            if s != 0 { out.append(.selectDrag(granularity: granularity, steps: s)) }
        } else {
            let (a, s) = TrackpadMath.accumulateAndDrain(accX, ddx, padAccel, TrackpadMath.stepX(padSens))
            accX = a; stepsX = s
        }
        let (ay, sy) = TrackpadMath.accumulateAndDrain(accY, ddy, padAccel, TrackpadMath.stepY(padSens))
        accY = ay
        if stepsX != 0 || sy != 0 { out.append(.pointer(dx: stepsX, dy: sy)) }
        return out
    }

    public func touchUp(_ x: Double, _ y: Double, now: Int64) -> [Output] {
        armSelectAt = nil; openEditAt = nil
        guard down else { return [] }
        down = false
        var out: [Output] = []
        if bloomOn { bloomOn = false; out.append(.bloom(false)) }
        if lpFired { selecting = false; lpFired = false; return out }
        if suppressNextTap { suppressNextTap = false; selecting = false; out.append(.dragEnd); return out }
        let wasTap = !moved && now - downT < Self.tapMs
        if wasTap {
            let near = hypot(x - lastTapX, y - lastTapY) < Self.tapDist
            tapStreak = (near && now - lastTapT < Self.tapMs) ? tapStreak + 1 : 1
            lastTapT = now; lastTapX = x; lastTapY = y
            if selectGestures && tapStreak >= 3 { out.append(.click(secondary: true)); tapStreak = 0 }
            else if selectGestures && tapStreak == 2 { out.append(.selectWordTap) }
            else { out.append(.click(secondary: false)) }
        } else {
            tapStreak = 0
        }
        selecting = false
        out.append(.dragEnd)
        return out
    }

    public func cancel() -> [Output] {
        armSelectAt = nil; openEditAt = nil
        down = false; selecting = false; lpFired = false; secondDown = false; suppressNextTap = false
        if bloomOn { bloomOn = false; return [.bloom(false)] }
        return []
    }
}
