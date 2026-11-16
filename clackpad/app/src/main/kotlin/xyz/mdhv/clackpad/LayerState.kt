package xyz.mdhv.clackpad

/**
 * LAYER STATE for the layers keymap (docs/KEYMAP.md): which layer is on, and why. Android-free on purpose, so every
 * transition runs in a plain JUnit test; [NativeKeyboardView] owns one and only asks it questions.
 *
 * Four things can put a layer on, in this priority order (the first that is set wins, see [active]):
 *  1. [held]: `mo:`, while a finger is down on the key.
 *  2. [oneShot]: `osl:`, armed for the next typing key only.
 *  3. [toggled]: `to:` / `tg:`, until left.
 *  4. home (index 0).
 *
 * Every mutator returns **true when the keys on screen must be rebuilt** (the caller then redraws); false means nothing
 * visible changed. Indices are positions in `Keymap.layers`; [active] clamps an index that a later keymap change left
 * past the end back to home, so a stale index can never address a layer that is gone.
 */
class LayerState {
    /** The layer left on by `to:`/`tg:` (0 = home). */
    var toggled = 0; private set
    /** The layer a finger is holding with `mo:`, or -1. */
    var held = -1; private set
    /** The layer `osl:` armed for the next key only, or -1. */
    var oneShot = -1; private set
    /** The pointer holding a `mo:` key, or -1. Its release ends [held] whatever happened to the key list meanwhile. */
    var holdPointer = -1; private set

    /** The layer to draw, given how many layers the keymap has. */
    fun active(layerCount: Int): Int {
        val i = if (held >= 0) held else if (oneShot >= 0) oneShot else toggled
        return if (i in 0 until layerCount) i else 0
    }

    /** Back to home. True if anything was on another layer (or a hold was pending). */
    fun reset(): Boolean {
        val was = toggled != 0 || held >= 0 || oneShot >= 0 || holdPointer >= 0
        toggled = 0; held = -1; oneShot = -1; holdPointer = -1
        return was
    }

    /**
     * A finger landed on a `mo:` key. Records the pointer at once so a quick release is not lost; the layer itself comes
     * on in [commitHold] (the view posts it, so the key list is not swapped under the touch event). False = ignored
     * because another finger already holds a layer.
     */
    fun beginHold(pointerId: Int): Boolean {
        if (holdPointer >= 0) return false
        holdPointer = pointerId
        return true
    }

    /** The posted half of a hold: turn the layer on if this pointer still holds it. True = rebuild. */
    fun commitHold(pointerId: Int, layerIndex: Int): Boolean {
        if (holdPointer != pointerId || held == layerIndex) return false
        held = layerIndex
        return true
    }

    /** The holding finger lifted (or the gesture was cancelled). True = rebuild. */
    fun endHold(): Boolean {
        if (holdPointer < 0) return false
        holdPointer = -1
        if (held >= 0) { held = -1; return true }
        return false
    }

    /** A tapped layer key: `to` switches and stays, `tg` toggles, `osl` arms one key. Always rebuilds, as the view always has. */
    fun fire(op: String, layerIndex: Int): Boolean = when (op) {
        "to" -> { toggled = layerIndex; oneShot = -1; true }
        "tg" -> { toggled = if (toggled == layerIndex) 0 else layerIndex; oneShot = -1; true }
        "osl" -> { oneShot = layerIndex; true }
        else -> false
    }

    /**
     * Whether a layer key `op:layer` should be drawn lit: a `tg:`/`to:` key while its layer is the one left on, an `osl:` key
     * while it is armed, a `mo:` key while it is held. (A latched key sits down: the board draws it in the pressed look.)
     */
    fun isLit(op: String, layerIndex: Int): Boolean = when (op) {
        "tg", "to" -> toggled == layerIndex
        "osl" -> oneShot == layerIndex
        "mo" -> held == layerIndex
        else -> false
    }

    /** After a typing key ran: a one-shot layer was for that key only. [wasLayerKey] keys (layer switches) do not spend it. */
    fun afterKey(wasLayerKey: Boolean): Boolean {
        if (oneShot >= 0 && !wasLayerKey) { oneShot = -1; return true }
        return false
    }
}
