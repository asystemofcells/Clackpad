#if canImport(UIKit)
import UIKit
import ClackpadCore

/// Touch handling. Port of NativeKeyboardView.onTouchEvent (key press, long-press alt popup,
/// alt gestures, glide, backspace repeat and scrub, spacebar pull, multi-finger gestures),
/// NativeFunctionRow (tap, hold, quick pull, reorder), NativeTrackpad and the strip chips.
extension ClackpadBoardView {
    var nowMsInt: Int64 { Int64(CACurrentMediaTime() * 1000) }
    var keyWDU: Double { landscape ? 150 : Double(geo.keyW) }

    // MARK: hit testing (design units)

    func target(at x: Double, _ y: Double) -> Pointer.Target {
        let p = CGPoint(x: x, y: y)
        if quickPull != nil { return .none }
        if searching {
            for r in [searchStripRect, searchResultsRect] where x >= r.left && x < r.right && y >= r.top && y < r.bottom { return .search }
        }
        if let r = quickRowRectDU, x >= r.left && x < r.right && y >= r.top && y < r.bottom { return .quick }
        if let r = padRectDU, r.insetBy(dx: -8, dy: -8).contains(p) { return .pad }
        if let r = oneHandRailRect, r.contains(p) { return .rail }
        for (i, k) in numpadCells.enumerated() where k.rect.contains(p) { return .numpad(i) }
        for (i, it) in stripItems.enumerated() where it.rect.contains(p) {
            if case .flash = it.kind { return .none }
            return .strip(i)
        }
        if !landscape && !searching {
            let f = fretTapHit(x, y)
            if f >= 0 { return .fret(f) }
        }
        if !landscape && y < Double(geo.suggH) { return .none }
        for (i, t) in tiles.enumerated() where cgRect(t.rect).contains(p) { return .tile(i) }
        if !landscape && y >= Double(geo.funcY) && y < Double(geo.funcY + geo.funcH) { return .none }
        // Exact hit first, then the nearest key on that row band (fret gaps count).
        if let i = keys.firstIndex(where: { $0.rect.contains(p) }) { return .key(i) }
        var best: (Int, CGFloat)?
        for (i, k) in keys.enumerated() {
            let band = k.rect.insetBy(dx: -18, dy: -CGFloat(cfg.fretH) / 2 - 2)
            guard band.contains(p) else { continue }
            let d = hypot(k.rect.midX - p.x, k.rect.midY - p.y)
            if best == nil || d < best!.1 { best = (i, d) }
        }
        return best.map { .key($0.0) } ?? .none
    }

    func letterAt(_ x: Double, _ y: Double) -> String? {
        let p = CGPoint(x: x, y: y)
        guard let k = keys.first(where: { $0.rect.contains(p) }), k.role == .letter, k.capKind == .letter else { return nil }
        return k.output.lowercased()
    }

    func pixel(_ t: UITouch) -> (Double, Double) {
        let p = t.location(in: self)
        let s = Double(window?.screen.scale ?? traitCollection.displayScale)
        return (Double(p.x) * s, Double(p.y) * s)
    }

    func feedGestures(_ ptr: Pointer, _ action: PointerAction, _ t: UITouch) {
        if case .key = ptr.target {} else if case .none = ptr.target {} else { return }
        let px = pixel(t)
        let (g, _) = gestures.onPointer(BoardPointerEvent(ptr.id, action, px.0, px.1, nowMsInt), isOnSpaceKey: { _, _ in false })
        if gestures.classifier.multiActive && !multiActive {
            multiActive = true
            for p in pointers.values { if case .key = p.target { cancelPointer(p) } }
            popup = nil
            trailLayer.path = nil
        }
        for e in g {
            switch e {
            case .oneShot(let slot, let act):
                if act == "onehand" { cycleOneHand() } else { emit(.gesture(GestureSlot.eventName(slot))) }
            case .continuousStep(let slot, _, let dir):
                let name = GestureSlot.eventName(slot)
                let vertical = name.hasSuffix("up") || name.hasSuffix("down")
                let prefix = name.hasPrefix("3") ? "3" : "2"
                emit(.gesture(prefix + (dir > 0 ? (vertical ? "up" : "right") : (vertical ? "down" : "left"))))
            default: break
            }
        }
    }

    func cancelPointer(_ p: Pointer) {
        p.cancelled = true
        p.stopTimers()
        if case .pad = p.target { handlePad(pad.cancel(), p) }
    }

    // MARK: begin

    func begin(_ t: UITouch) {
        let (x, y) = du(t.location(in: self))
        let ptr = Pointer(id: nextPointerId, target: target(at: x, y), at: (x, y), t: CACurrentMediaTime())
        nextPointerId += 1
        pointers[ObjectIdentifier(t)] = ptr
        feedGestures(ptr, .down, t)
        if multiActive { ptr.cancelled = true; return }
        switch ptr.target {
        case .key(let i):
            if !landscape { ptr.flickSeg = fretFlickStart(x, y) }
            keyDown(ptr, i, t)
        case .quick: quickDown(ptr, x)
        case .search: searchDown(ptr, x, y)
        case .fret(let i): fretPressed = i; emit(.feedback("key")); setNeedsDisplay()
        case .numpad: emit(.feedback("key"))
        case .tile(let i): tileDown(ptr, i)
        case .pad:
            let pv = t.location(in: self)
            if pointers.values.filter({ if case .pad = $0.target { return !$0.cancelled }; return false }).count > 1 {
                pad.secondFingerDown(now: nowMsInt); ptr.cancelled = true
            } else {
                handlePad(pad.touchDown(Double(pv.x), Double(pv.y), now: nowMsInt), ptr)
                startPadTicker(ptr)
            }
        case .strip(let i):
            pressedStrip = i
            if case .suggestion(let w) = stripItems[i].kind {
                schedule(ptr, ms: cfg.longPressMs) { [weak self] in ptr.longFired = true; self?.pressedStrip = nil; self?.emit(.suggestionHeld(word: w)); self?.setNeedsDisplay() }
            }
        case .rail:
            schedule(ptr, ms: cfg.longPressMs) { [weak self] in
                guard let self else { return }
                ptr.longFired = true
                self.emit(.feedback("action"))
                self.emit(.oneHanded(self.cfg.oneHandSide == "left" ? "right" : "left"))
            }
        case .none: break
        }
    }

    func schedule(_ ptr: Pointer, ms: Int, _ f: @escaping () -> Void) {
        let w = DispatchWorkItem { [weak ptr] in
            guard let ptr, !ptr.cancelled else { return }
            f()
        }
        ptr.longWork = w
        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(ms), execute: w)
    }

    func keyDown(_ ptr: Pointer, _ i: Int, _ t: UITouch) {
        let k = keys[i]
        if cfg.keyLightEffect == "splash" { splashes.append((CGPoint(x: k.rect.midX, y: k.rect.midY), CACurrentMediaTime())); updateFxClock() }
        switch k.role {
        case .letter, .sym, .punc, .adaptive:
            emit(.feedback("key"))
            ptr.path = [t.location(in: self)]
            if let l = letterAt(ptr.downDU.0, ptr.downDU.1) { ptr.visited = [l] }
            if cfg.popupOn && k.role == .letter && keys.count > 0 { popup = (i, k.alt ?? "", false) }
            if let alt = k.alt, !alt.isEmpty, cfg.altGesture == "hold" {
                schedule(ptr, ms: cfg.longPressMs) { [weak self] in
                    guard let self, !ptr.gliding else { return }
                    ptr.longFired = true
                    self.popup = (i, alt, true)
                    self.emit(.feedback("action"))
                    self.setNeedsDisplay()
                }
            }
        case .bksp:
            emit(.feedback("del"))
            if cfg.scrubDelete { let s = ScrubDeleteMath(keyWidth: keyWDU, minStep: 10); s.begin(ptr.downDU.0, ptr.downDU.1); ptr.scrub = s }
            schedule(ptr, ms: DeleteRepeat.holdMs) { [weak self] in self?.startDeleteRepeat(ptr) }
        case .space:
            emit(.feedback("space"))
            let d = SpacebarPullDetector(); d.onDown(ptr.downDU.0, ptr.downDU.1); ptr.spacePull = d
            if cfg.spaceAnim == "burst" { spaceBurstAt = CACurrentMediaTime(); updateFxClock() }
        case .enter: emit(.feedback("enter"))
        case .shift:
            emit(.feedback("action"))
            let before = shift.state
            shift.down(now: nowMsInt)
            if shift.state != before { emit(.shiftChanged(shift.state)) }
        case .modifier:
            emit(.feedback("action"))
            mods.down(k.action)
            emit(.modifier(k.action, true))
        case .action, .tools, .globe, .cursorLeft, .wordLeft, .numStrip, .numpad:
            emit(.feedback("action"))
            if k.action.hasPrefix("mo:"), let km = cfg.keymap, let li = km.layers.firstIndex(where: { "mo:" + $0.id == k.action }) {
                if layerState.beginHold(ptr.id) { _ = layerState.commitHold(ptr.id, li); rebuildKeys() }
            }
        }
    }

    func startDeleteRepeat(_ ptr: Pointer) {
        guard !ptr.cancelled, !ptr.scrubbing else { return }
        ptr.repeats += 1
        emit(.backspace)
        guard ptr.repeats < DeleteRepeat.maxRepeats else { return }
        let ms = DeleteRepeat.interval(afterCount: ptr.repeats)
        ptr.repeatTimer = Timer.scheduledTimer(withTimeInterval: Double(ms) / 1000, repeats: false) { [weak self, weak ptr] _ in
            guard let self, let ptr else { return }
            self.startDeleteRepeat(ptr)
        }
    }

    func tileDown(_ ptr: Pointer, _ i: Int) {
        let tok = tiles[i].token
        pressedTile = i
        emit(.feedback("action"))
        switch tok {
        case "shift":
            let before = shift.state
            shift.down(now: nowMsInt)
            if shift.state != before { emit(.shiftChanged(shift.state)) }
        case "ctrl", "alt":
            mods.down(tok); emit(.modifier(tok, true))
        default:
            ptr.quickPullCandidate = FunctionRowModel.quickPullTokens.contains(tok)
            schedule(ptr, ms: cfg.longPressMs) { [weak self] in
                guard let self, self.quickPull == nil else { return }
                ptr.longFired = true
                if !FunctionRowModel.moveExcluded.contains(tok) {
                    self.reorder = (i, i, Double(self.cgRect(self.tiles[i].rect).midX))
                    self.emit(.feedback("action"))
                } else {
                    self.emit(.tokenHeld(tok))
                }
                self.setNeedsDisplay()
            }
        }
    }

    // MARK: move

    func move(_ t: UITouch) {
        guard let ptr = pointers[ObjectIdentifier(t)] else { return }
        feedGestures(ptr, .move, t)
        guard !ptr.cancelled else { return }
        let (x, y) = du(t.location(in: self))
        let (lx, ly) = ptr.lastDU
        ptr.lastDU = (x, y)
        switch ptr.target {
        case .key(let i):
            let k = keys[i]
            switch k.role {
            case .letter where k.capKind == .letter:
                trackGlide(ptr, t, x, y, lx, ly)
            case .bksp:
                if let s = ptr.scrub {
                    let n = s.onSample(x, y)
                    if s.engaged && !ptr.scrubbing { ptr.scrubbing = true; ptr.stopTimers() }
                    for _ in 0..<n { emit(.backspace) }
                    if n > 0 { emit(.feedback("del")) }
                }
            case .space:
                let dx = x - ptr.downDU.0, dy = y - ptr.downDU.1
                if hypot(dx, dy) > SpaceBarFxMath.deadZone { spaceDrag = (dx, dy); setNeedsDisplay() }
            default: break
            }
        case .tile(let i): tileMove(ptr, i, x, y)
        case .pad:
            let pv = t.location(in: self)
            handlePad(pad.touchMove(Double(pv.x), Double(pv.y), now: nowMsInt), ptr)
        case .quick: quickMove(ptr, x, y)
        case .search: searchMove(ptr, x, y)
        case .fret:
            if fretPressed >= 0 && fretTapHit(x, y) != fretPressed { fretPressed = -1; setNeedsDisplay() }
        case .strip(let i):
            if !stripItems[i].rect.insetBy(dx: -20, dy: -30).contains(CGPoint(x: x, y: y)) { pressedStrip = nil; ptr.longWork?.cancel(); setNeedsDisplay() }
        default: break
        }
    }

    func trackGlide(_ ptr: Pointer, _ t: UITouch, _ x: Double, _ y: Double, _ lx: Double, _ ly: Double) {
        ptr.path.append(t.location(in: self))
        ptr.pathLen += hypot(x - lx, y - ly)
        if let l = letterAt(x, y), l != ptr.visited.last { ptr.visited.append(l) }
        if !ptr.gliding && cfg.glideEnabled && !ptr.longFired && pointers.count == 1 &&
            (ptr.pathLen >= keyWDU * 0.9 || Set(ptr.visited).count >= 3) {
            ptr.gliding = true
            ptr.longWork?.cancel()
            popup = nil
            setNeedsDisplay()
        }
        if ptr.gliding { updateTrail(ptr.path) }
        if let pp = popup, pp.armed, cfg.altGesture == "hold" {
            // Sliding off the popup cancels the alt.
            if hypot(x - ptr.downDU.0, y - ptr.downDU.1) > keyWDU * 1.4 { popup = nil; ptr.cancelled = true; setNeedsDisplay() }
        }
    }

    func updateTrail(_ pts: [CGPoint]) {
        guard pts.count > 1 else { trailLayer.path = nil; return }
        let maxPts = Int(40 * cfg.glideLen)
        let tail = pts.suffix(max(8, maxPts))
        let path = UIBezierPath()
        path.move(to: tail.first!)
        for p in tail.dropFirst() { path.addLine(to: p) }
        CATransaction.begin(); CATransaction.setDisableActions(true)
        trailLayer.opacity = 1
        trailLayer.strokeColor = BoardSkinRenderer.cg(cfg.glideColor ?? accent)
        trailLayer.lineWidth = max(4, 14 * scale)
        trailLayer.shadowColor = BoardSkinRenderer.cg(cfg.glideColor ?? accent)
        trailLayer.shadowRadius = 6
        trailLayer.shadowOpacity = reduceMotion ? 0 : 0.8
        trailLayer.shadowOffset = .zero
        trailLayer.path = path.cgPath
        CATransaction.commit()
    }

    func fadeTrail() {
        guard trailLayer.path != nil else { return }
        if reduceMotion { trailLayer.path = nil; return }
        CATransaction.begin()
        CATransaction.setAnimationDuration(0.25)
        CATransaction.setCompletionBlock { [weak self] in self?.trailLayer.path = nil; self?.trailLayer.opacity = 1 }
        trailLayer.opacity = 0
        CATransaction.commit()
    }

    func tileMove(_ ptr: Pointer, _ i: Int, _ x: Double, _ y: Double) {
        let tok = tiles[i].token
        let dy = y - ptr.downDU.1, dx = x - ptr.downDU.0
        if var rr = reorder { rr.x = x; reorder = rr; setNeedsDisplay(); return }
        guard ptr.quickPullCandidate else { return }
        let kbh = designH
        let engage = QuickPullMath.engagePx(kbh)
        let wide = FunctionRowModel.quickPullWideTokens.contains(tok)
        if quickPull == nil {
            if QuickPullMath.shouldEngage(dy, dx, engage) {
                ptr.longWork?.cancel()
                quickPull = QuickPullState(token: tok, tile: i, items: quickPullItems(tok), index: QuickPullMath.idxCancel, engagedAt: nowMsInt, wide: wide)
                emit(.feedback("action"))
                setNeedsDisplay()
            }
            return
        }
        guard var q = quickPull else { return }
        let idx = QuickPullMath.stepIndex(dy, engage, QuickPullMath.stepPx(kbh, wide: wide), q.items.count)
        if idx != q.index { q.index = idx; quickPull = q; if idx >= 0 { emit(.feedback("key")) }; setNeedsDisplay() }
    }

    static let qpPunct = [",", ".", "?", "!", "'", "\"", ":", ";", "-", "—", "/", "@", "#", "&", "*", "(", ")", "+", "=", "%"]
    func quickPullItems(_ tok: String) -> [String] {
        if let p = quickPullItemsProvider { return p(tok) }
        if tok == "hand" { return ["0", "2", "3", "4"] }
        var out = prefs.map { QuickRecents.list($0, tok) } ?? []
        let builtin: [String]
        switch tok {
        case "punct": builtin = Self.qpPunct
        case "sym": builtin = KeyLayouts.symRows.flatMap { $0 }
        case "emoji": builtin = ["😀", "😂", "❤️", "👍", "🙏", "😭", "🔥", "✨", "🎉", "😊"]
        case "fn": builtin = ["Esc", "Tab", "Home", "End", "PgUp", "PgDn", "Up", "Down", "Left", "Right"]
        default: builtin = []
        }
        for b in builtin where !out.contains(b) { out.append(b) }
        return out
    }

    // MARK: end

    func end(_ t: UITouch, cancelled: Bool) {
        let oid = ObjectIdentifier(t)
        guard let ptr = pointers[oid] else { return }
        feedGestures(ptr, cancelled ? .cancel : .up, t)
        pointers.removeValue(forKey: oid)
        ptr.stopTimers()
        defer {
            if pointers.isEmpty { multiActive = false; gestures.reset() }
            a11yCache = nil
        }
        let (x, y) = du(t.location(in: self))
        if cancelled || ptr.cancelled {
            if case .pad = ptr.target { handlePad(pad.cancel(), ptr) }
            if case .tile = ptr.target { pressedTile = nil; quickPull = nil; reorder = nil }
            if case .key(let i) = ptr.target, keys.indices.contains(i), keys[i].role == .shift { shift.up(now: nowMsInt, cancelled: true) }
            if case .key = ptr.target { popup = nil; spaceDrag = nil; if ptr.gliding { fadeTrail() } }
            pressedStrip = nil
            if case .quick = ptr.target { quickCancel() }
            if case .search = ptr.target { searchCancel() }
            if case .fret = ptr.target { fretPressed = -1; setNeedsDisplay() }
            return
        }
        switch ptr.target {
        case .quick: quickUp(ptr, x, y)
        case .search: searchUp(ptr, x, y)
        case .fret(let i):
            let was = fretPressed
            fretPressed = -1
            setNeedsDisplay()
            if was == i, fretTapHit(x, y) == i { fretAccept(i) }
        case .key(let i):
            if fretFlickFired(ptr, x, y) { popup = nil; spaceDrag = nil; return }
            keyUp(ptr, i, x, y)
        case .numpad(let i):
            let k = numpadCells[i]
            if k.role == .bksp { emit(.backspace) } else { emit(.char(k.output)) }
        case .tile(let i): tileUp(ptr, i)
        case .pad:
            let pv = t.location(in: self)
            if pointers.values.contains(where: { if case .pad = $0.target { return true }; return false }) {
                handlePad(pad.secondFingerUp(now: nowMsInt), ptr)
            } else {
                handlePad(pad.touchUp(Double(pv.x), Double(pv.y), now: nowMsInt), ptr)
            }
        case .strip(let i):
            defer { pressedStrip = nil }
            guard !ptr.longFired, pressedStrip == i else { return }
            stripTap(stripItems[i])
        case .rail:
            if !ptr.longFired {
                let order = [0, 2, 3, 4]
                let next = order[((order.firstIndex(of: cfg.oneHandMult) ?? 0) + 1) % order.count]
                emit(.feedback("action"))
                emit(.quickPullPicked(token: "hand", value: String(next)))
            }
        case .none: break
        }
    }

    func keyUp(_ ptr: Pointer, _ i: Int, _ x: Double, _ y: Double) {
        guard keys.indices.contains(i) else { return }
        let k = keys[i]
        defer { popup = nil; spaceDrag = nil }
        switch k.role {
        case .letter, .sym, .punc, .adaptive:
            if ptr.gliding {
                fadeTrail()
                var centers: [String: BoardPoint] = [:]
                for kk in keys where kk.role == .letter && kk.capKind == .letter {
                    let c = viewPoint(Double(kk.rect.midX), Double(kk.rect.midY))
                    centers[kk.output.lowercased()] = BoardPoint(Double(c.x), Double(c.y))
                }
                emit(.feedback("swipe"))
                emit(.glide(points: ptr.path.map { BoardPoint(Double($0.x), Double($0.y)) }, keyCenters: centers))
                spendModifiers()
                return
            }
            if let pp = popup, pp.armed, ptr.longFired {
                commitChar(pp.alt); return
            }
            if let alt = k.alt, !alt.isEmpty {
                let dist = ptr.downDU.1 - y   // upward travel
                let recent = lastTap.map { $0.key == i && nowMsInt - $0.t < Int64(cfg.dblTapMs) } ?? false
                switch AltGestureMath.decide(mode: cfg.altGesture, dist: cfg.altGesture == "swipe" ? dist : hypot(x - ptr.downDU.0, y - ptr.downDU.1), sameKeyRecentTap: recent) {
                case .commitAlt: commitChar(alt); lastTap = nil; return
                case .commitAltReplacingLast: emit(.backspace); commitChar(alt); lastTap = nil; return
                case .consumeOnly: return
                case .none: break
                }
            }
            lastTap = (i, nowMsInt)
            commitChar(k.output)
        case .bksp:
            if !ptr.scrubbing && ptr.repeats == 0 { emit(.backspace) }
        case .enter: emit(.enter)
        case .space:
            let outcome = ptr.spacePull?.onUp(x, y) ?? .tap
            switch outcome {
            case .pull(let a): emit(.feedback("action")); emit(.spacePull(SpacebarPullDetector.direction(a)))
            case .tap: emit(.space)
            case .cancelled: break
            }
        case .shift:
            let before = shift.state
            shift.up(now: nowMsInt)
            if shift.state != before { emit(.shiftChanged(shift.state)) }
            if onSymbols { emit(.layerChanged(state.layer == .symbols ? .symbols2 : .symbols)) }
        case .modifier:
            mods.up(k.action)
            if mods.tap(k.action) {
                let on = k.action == "ctrl" ? mods.ctrlArmed : mods.altArmed
                emit(.modifier(k.action, on))
            } else { emit(.modifier(k.action, false)) }
        case .globe: emit(.nextKeyboard)
        case .tools: emit(.token("tools"))
        case .cursorLeft: emit(.cursorMove(dx: -1, dy: 0))
        case .wordLeft: emit(.fnKey("home"))
        case .action: runAction(k.action, ptr)
        case .numStrip, .numpad: emit(.char(k.output))
        }
    }

    func commitChar(_ s: String) {
        var out = s
        if shiftOn, out.count == 1, out.first?.isLetter == true { out = out.uppercased() }
        if cfg.keymap != nil, layerState.afterKey(wasLayerKey: false) { rebuildKeys() }
        emit(.char(out))
        if let p = prefs, out.count == 1, !out.first!.isLetter, !state.field.isPrivate, KeyLayouts.symRows.joined().contains(out) {
            QuickRecents.record(p, "sym", out, isPrivate: state.field.isPrivate)
        }
        spendModifiers()
    }

    func spendModifiers() {
        let before = shift.state
        shift.spendOneShot()
        if shift.state != before { emit(.shiftChanged(shift.state)) }
        if mods.ctrlArmed || mods.altArmed {
            mods.keyFired(); mods.spendOneShot()
            if !mods.ctrlOn { emit(.modifier("ctrl", false)) }
        } else { mods.keyFired() }
    }

    func runAction(_ a: String, _ ptr: Pointer) {
        if a == "sym" { emit(.token("sym")); return }
        if a == "tools" { emit(.token("tools")); return }
        if a == "ctrl" || a == "alt" {
            if mods.tap(a) { emit(.modifier(a, a == "ctrl" ? mods.ctrlArmed : mods.altArmed)) }
            return
        }
        let parts = a.split(separator: ":", maxSplits: 1).map(String.init)
        if parts.count == 2, let km = cfg.keymap, let li = km.layers.firstIndex(where: { $0.id == parts[1] }) {
            if parts[0] == "mo" { if layerState.endHold() { rebuildKeys() } } else if layerState.fire(parts[0], li) { rebuildKeys() }
            setNeedsDisplay()
        }
    }

    func tileUp(_ ptr: Pointer, _ i: Int) {
        let tok = tiles[i].token
        defer { pressedTile = nil }
        if let q = quickPull {
            quickPull = nil
            if q.index >= 0, q.index < q.items.count, QuickPullMath.canCommit(engagedAtMs: q.engagedAt, nowMs: nowMsInt) {
                let v = q.items[q.index]
                if let p = prefs, FunctionRowModel.quickRecentTokens.contains(tok), !state.field.isPrivate { QuickRecents.record(p, tok, v, isPrivate: state.field.isPrivate) }
                emit(.quickPullPicked(token: tok, value: v))
            }
            return
        }
        if let rr = reorder {
            reorder = nil
            let centres = tiles.map { Double(cgRect($0.rect).midX) }
            let fixed = Set(tiles.indices.filter { FunctionRowModel.moveExcluded.contains(tiles[$0].token) })
            let to = RowGestureMath.moveTarget(centres, rr.x, fixed: fixed)
            if to >= 0, to != rr.from {
                var items = cfg.rowItems
                if let a = items.firstIndex(of: tok), let b = items.firstIndex(of: tiles[to].token) {
                    items.remove(at: a); items.insert(tok, at: b)
                    emit(.rowOrderChanged(items))
                }
            }
            return
        }
        if ptr.longFired { return }
        switch tok {
        case "shift":
            let before = shift.state
            shift.up(now: nowMsInt)
            if shift.state != before { emit(.shiftChanged(shift.state)) }
            if onSymbols { emit(.layerChanged(state.layer == .symbols ? .symbols2 : .symbols)) }
        case "ctrl", "alt":
            mods.up(tok)
            if mods.tap(tok) { emit(.modifier(tok, tok == "ctrl" ? mods.ctrlArmed : mods.altArmed)) } else { emit(.modifier(tok, false)) }
        case "hand":
            let order = [0, 2, 3, 4]
            emit(.quickPullPicked(token: "hand", value: String(order[((order.firstIndex(of: cfg.oneHandMult) ?? 0) + 1) % order.count])))
        case "blank": break
        default: emit(.token(tok))
        }
    }

    func stripTap(_ it: StripItem) {
        emit(.feedback("suggest"))
        switch it.kind {
        case .suggestion(let w): emit(.suggestionPicked(word: w, replacing: state.wordPrefix))
        case .pendingKeep: emit(.pendingChoiceTap(keepTyped: true))
        case .pendingTake: emit(.pendingChoiceTap(keepTyped: false))
        case .glideAlt(let w): emit(.glideAlternativePicked(w))
        case .action(let l): emit(.token("action:" + l))
        case .number(let d): emit(.char(d))
        case .token(let t): emit(.token(t))
        case .flash: break
        }
    }

    // MARK: trackpad

    func startPadTicker(_ ptr: Pointer) {
        ptr.repeatTimer = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { [weak self, weak ptr] tm in
            guard let self, let ptr, !ptr.cancelled else { tm.invalidate(); return }
            self.handlePad(self.pad.tick(now: self.nowMsInt), ptr)
        }
    }

    func handlePad(_ outs: [TrackpadGesture.Output], _ ptr: Pointer) {
        for o in outs {
            switch o {
            case .pointer(let dx, let dy): emit(.cursorMove(dx: dx, dy: dy))
            case .click(let sec): emit(.cursorClick(secondary: sec))
            case .selectWordTap: emit(.selectWordTap)
            case .selectStart: padSelecting = true; emit(.selectStart)
            case .selectDrag(let g, let steps): emit(.selectDrag(granularity: g, direction: steps))
            case .dragEnd: if padSelecting { padSelecting = false; emit(.selectionDragEnd) }
            case .editRequested: showEditOverlay()
            case .feedback(let f): emit(.feedback(f))
            case .bloom(let on):
                padEngaged = on && cfg.padBloom != "off" && !reduceMotion
                setNeedsDisplay()
            }
        }
        if !pad.down && padEngaged { padEngaged = false; setNeedsDisplay() }
    }

    func cycleOneHand() {
        let order = [0, 2, 3, 4]
        emit(.quickPullPicked(token: "hand", value: String(order[((order.firstIndex(of: cfg.oneHandMult) ?? 0) + 1) % order.count])))
    }
}

#endif
