package xyz.mdhv.clackpad

/**
 * THE LAYERS KEYMAP, LANDSCAPE SIDE (docs/KEYMAP.md): everything [NativeLandscapeKeyboardView] needs to ask about layers that
 * does not touch Android, so it runs in plain JUnit tests ([LandportLayersTest]) and the view stays small. One instance per view;
 * the view creates it only when the keymap is on and valid, and holds null otherwise, so with layers off none of this exists.
 *
 * It owns the [LayerState] (hold / one-shot / toggle), which layer was last announced, and the ROLLOVER bookkeeping: a finger that
 * is down when the layer changes keeps the key it PRESSED (QMK's rule), because the layer change replaces the key list under it.
 * [carry] remembers that finger's key and the touch-up asks [take] for it. Only a layer change fills the table; any other rebuild
 * [clearCarried]s it and abandons the gesture, as it always did.
 */
class LandportLayers(val keymap: KeymapModel.Keymap) {
    val state = LayerState()
    private val carried = HashMap<Int, LandportKey>()
    private var announced = -1

    /** The layer index to draw. */
    fun activeLayer(): Int = state.active(keymap.layers.size)

    /**
     * The keys for the active layer, or null when the live landscape board stays (see [LandportKeymapPlan.plan]). A layer that cannot
     * be laid out in landscape (too big) is never stayed on: the state returns to home so the person is not stranded on a board
     * with no key to leave it by, and the home layer is laid out instead (null again if home is the live board).
     */
    fun plan(g: LandportGeometry): List<LandportKey>? {
        val i = activeLayer()
        val p = LandportKeymapPlan.plan(g, keymap, i)
        if (p != null || i == 0) return p
        state.reset()
        return LandportKeymapPlan.plan(g, keymap, 0)
    }

    /** Back to the home layer (and the next change is announced again). True if anything was on another layer. */
    fun reset(): Boolean { announced = -1; carried.clear(); return state.reset() }

    private fun indexOfAction(action: String): Pair<String, Int>? {
        val colon = action.indexOf(':')
        if (colon <= 0) return null
        val idx = KeymapModel.indexOf(keymap, action.substring(colon + 1))
        return if (idx < 0) null else action.substring(0, colon) to idx
    }

    /** `mo:` landed: remember the pointer and return the layer index to commit after the touch event, or -1 (not a `mo:` key / a hold is already running). */
    fun beginHold(action: String, pointerId: Int): Int {
        if (!action.startsWith("mo:")) return -1
        val (_, idx) = indexOfAction(action) ?: return -1
        return if (state.beginHold(pointerId)) idx else -1
    }

    /** A tapped layer key (`to:`, `tg:`, `osl:`; `mo:` acted on touch-down). True = the keys must be rebuilt. */
    fun fire(action: String): Boolean {
        val (op, idx) = indexOfAction(action) ?: return false
        return state.fire(op, idx)
    }

    /** Whether a layer key is drawn lit (the pressed look): its layer is the one left on, its one-shot is armed, or it is held. */
    fun isLit(k: LandportKey): Boolean {
        if (k.kind != LandportKey.Kind.ACTION) return false
        val (op, idx) = indexOfAction(k.action) ?: return false
        return state.isLit(op, idx)
    }

    /** After a typing key ran: a one-shot layer was for that key only; layer keys themselves do not spend it. True = rebuild. */
    fun afterKey(k: LandportKey): Boolean = state.afterKey(k.kind == LandportKey.Kind.ACTION)

    /** The display name to announce when the active layer differs from the one last announced, else null. */
    fun announcementIfChanged(): String? {
        val i = activeLayer()
        if (i == announced) return null
        announced = i
        val l = keymap.layers[i]
        return l.name.ifEmpty { l.id }
    }

    // ── rollover ─────────────────────────────────────────────────────────────

    /**
     * Whether the press on [k] survives a layer change. Not shift (its own press state ends with the rebuild), not a long press that
     * already typed its alternate ([consumed]) and not a backspace that already repeated ([repeated]): those are spent.
     */
    fun carryable(k: LandportKey, consumed: Boolean, repeated: Boolean): Boolean =
        !(k.kind == LandportKey.Kind.ACTION && k.action == "shift") && !consumed && !(k.kind == LandportKey.Kind.BKSP && repeated)

    fun carry(pointerId: Int, k: LandportKey) { carried[pointerId] = k }
    fun clearCarried() { if (carried.isNotEmpty()) carried.clear() }
    fun hasCarried(): Boolean = carried.isNotEmpty()

    /** The key [pointerId] pressed before a layer change, removed from the table; null if it carries none. */
    fun take(pointerId: Int): LandportKey? = if (carried.isEmpty()) null else carried.remove(pointerId)
}
