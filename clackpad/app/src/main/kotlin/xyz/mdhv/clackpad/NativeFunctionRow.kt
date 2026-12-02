package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs

/**
 * A tapped function-row token. The host decides what each one does — some
 * (shift/sym/ctrl/alt/collapse/...) are handled natively already, others open
 * a tools-panel tab that arrives in a later wave — this view never contains
 * that logic itself, matching [NativeKeyboardListener]'s host-owns-the-
 * behaviour contract in NativeKeyboardView.kt. 'pad' and 'blank' never fire
 * this: 'pad' is a slot for a real child view (see [NativeFunctionRow.padView])
 * and 'blank' is deliberately inert.
 */
fun interface NativeFunctionRowListener {
    fun onToken(token: String)
    /** A token was HELD past the long-press threshold instead of tapped —
     *  see [NativeFunctionRow]'s touch-handling doc. Default-bodied so the
     *  interface stays SAM-convertible (lambda) for callers that only care
     *  about taps, and so this addition can't break any host or test that
     *  already implements the interface. */
    fun onTokenLongPress(token: String) {}

    /** R6-3/6 — a real finger just went down on this tile (ACTION_DOWN, or
     *  the pointer's own ACTION_POINTER_DOWN if it's a later finger — see
     *  [NativeFunctionRow.onTouchEvent]). Fired for every tile; shift, ctrl
     *  and alt use it to stay held while another finger types — see
     *  [NativeKeyboardView]'s `functionRowListener`. Default-
     *  bodied for the same SAM/back-compat reason as [onTokenLongPress]. */
    fun onTokenDown(token: String) {}

    /** The matching release for [onTokenDown] — fired on a CLEAN ACTION_UP (the
     *  finger lifted on the tile it went down on, within the tap slop) for
     *  whichever tile [onTokenDown] most recently fired for, whether or not
     *  that release also resolves into a tap ([onToken]) or a long-press:
     *  shift needs to know the finger left the key even when nothing else
     *  about the gesture "counts". A release that slid off the tile, dragged
     *  past the slop, or became a row swipe / quick pull is reported through
     *  [onTokenCancel] instead. */
    fun onTokenUp(token: String) {}

    /** The press ended WITHOUT being a deliberate tap on its tile: ACTION_CANCEL
     *  (a parent took the gesture over), or an ACTION_UP that slid off the tile,
     *  dragged past the slop, or turned into a row swipe or quick pull. It must
     *  not count as the user's tap — a caps lock is not released by it.
     *  Defaults to [onTokenUp], the behaviour every implementor had before this
     *  existed. */
    fun onTokenCancel(token: String) = onTokenUp(token)

    // ── item4 — Quick-pull (keyboard.html's attachQuickPull, ~11189-11297):
    // hold a token in [NativeFunctionRow.QUICK_PULL_TOKENS] and pull DOWN
    // over the keys to reveal/step through its items, sliding back up
    // cancels, lifting commits. All four default-bodied for the same reason
    // as [onTokenLongPress]: existing hosts/tests compiled before these
    // existed keep working, and the interface stays SAM-convertible. ──────

    /** The pull just engaged (past [QuickPullMath.engagePx]). The host
     *  answers with the item labels to reveal — mirrors QP_SPECS.<id>.items()
     *  — queried ONCE, right as the gesture engages; [NativeFunctionRow]
     *  keeps only the count, for its own index math. */
    fun onTokenPullEngaged(token: String): List<String> = emptyList()

    /** The pending selection changed: [index] is 0-based into the SAME list
     *  [onTokenPullEngaged] returned, [QuickPullMath.IDX_CANCEL] ("release to
     *  cancel" — slid back near the icon) or [QuickPullMath.IDX_EMPTY] (the
     *  list was empty). Pushed on every change so the host's own reveal
     *  overlay can repaint, mirroring the JS's `setIdx`+`paint()`. */
    fun onTokenPullStep(token: String, index: Int) {}

    /** Released far enough down (and held long enough — the JS's own
     *  accidental-flick guard, [QuickPullMath.canCommit]) to commit item
     *  [index] of the list [onTokenPullEngaged] returned. */
    fun onTokenPullCommit(token: String, index: Int) {}

    /** The pull ended with nothing committed — slid into the cancel zone,
     *  released before reaching an item, or a pointercancel. */
    fun onTokenPullCancel(token: String) {}

    // ── Quick gestures (the "row_quick_gestures" option; all default-bodied) ──

    /** A quick flick UP from [token]: the host inserts that chip's last-used item. */
    fun onTokenFlickUp(token: String) {}

    /** A long press armed move mode on [token] (the chip now follows the finger along the row). */
    fun onTokenMoveStart(token: String) {}

    /** Move mode ended: [items] is the whole row in its new order (the host saves it as the `row_items` pref). */
    fun onRowOrderChanged(items: List<String>) {}
}

/**
 * Toggle/armed state this row needs to colour its own tiles — owned and
 * mutated by [NativeKeyboardView] (shift/sym/ctrl/alt/one-hand all live
 * there), pushed in via [NativeFunctionRow.setState] whenever any of them
 * change. Mirrors the CSS states `.fi.active`/`.fkey.active` (violet, or
 * icon-glow white+glow), `.fkey.caps`/`.fi.caps` (violet, unconditionally —
 * shift's caps-lock indicator) and `.fkey.lock` (a filled violet chip — alt's
 * double-tap sticky lock), keyboard.html ~336-352.
 */
data class FunctionRowState(
    val shiftOn: Boolean = false,
    val capsLock: Boolean = false,
    val symOn: Boolean = false,
    val ctrlOn: Boolean = false,
    val altOn: Boolean = false,
    val altLocked: Boolean = false,
    val oneHandOn: Boolean = false,
)

/**
 * THE CLACKPAD FUNCTION STRIP — ported from keyboard.html's `.cpfstrip`
 * (CSS 328-360) and its DOM builder (the `BTN`/`placeZone`/`IC` machinery
 * around ~10637-10711 and the `IC` icon set ~9987-10021). Unlike Stage 1's
 * generic tile row, tokens here are NOT drawn on their own keycaps — they are
 * bare 70-unit icons (or, for `?123`/`ctrl`/`alt`, plain text) sitting
 * directly on the strip band [CasePainter.drawFunctionStripBg] paints behind
 * this view, exactly like the CSS's `.fi`/`.fkey` rules. `.fsep` hairline
 * separators mark the gaps between adjacent non-blank tokens.
 *
 * COORDINATE SYSTEM: [setGeometry] hands this view the SAME column grid
 * ([PortraitGeometry.colX]/`keyW`) and `scale` the letter rows below it use,
 * so a token always sits under the exact key column `placeZone` would put it
 * on in the JS — never a second, independently-derived column width. This
 * view's measured HEIGHT is always `funcH · scale` (floored at the
 * accessibility/hit-target minimum on a pathologically narrow host), never a
 * flat dp constant — see [onMeasure].
 *
 * A ViewGroup, not a bare View, because 'pad' is a SLOT for a real child
 * view (the trackpad/orb another wave built) — sized and centred exactly like
 * `.cporbpad` (keyboard.html ~10508-10531: a square `round(FUNC_H*0.94)` on a
 * side, centred on the whole key area) — not something this class draws
 * itself once [padView] is set. Every other token is drawn straight to the
 * Canvas, exactly like NativeKeyboardView draws its keys, and reported
 * through [NativeFunctionRowListener] on tap — or [NativeFunctionRowListener.onTokenLongPress]
 * if the same tile is held past [KbConfig.longPressMs] instead. A swipe across the whole row
 * (not one tile) comes out through [onRowSwipe] so the host can drive the
 * one_hand_gesture toggle keyboard.html implements with attachOneHandGesture.
 * item4 — a HOLD-then-PULL-DOWN past [QuickPullMath.engagePx] on a token in
 * [QUICK_PULL_TOKENS] instead reports through [NativeFunctionRowListener]'s
 * `onTokenPull*` methods (keyboard.html's `attachQuickPull`); every other
 * token's tap/long-press is unaffected, and a pull that never engages still
 * falls through to the ordinary tap check on release.
 *
 * Reads the SAME "row_items" pref (via [KbConfig.rowItems], which already
 * carries the ROW_DEFAULT fallback and the legacy strip_order migration
 * keyboard.html itself does) plus "port_cursor" (drops the pad slot when
 * cursor control is off). Colour/scale/theme come from [setSkin], pushed in
 * by [NativeKeyboardView] from its own [CasePainter] instance rather than
 * this view owning a second one (see [setSkin]'s own doc).
 */
class NativeFunctionRow(
    context: Context
) : ViewGroup(context) {

    /** Wired by the host to route tapped tokens to real behaviour. */
    var listener: NativeFunctionRowListener? = null

    /** A horizontal swipe across the row, not a single tile: "left" | "right". */
    var onRowSwipe: ((String) -> Unit)? = null

    /**
     * The child view the host places into the 'pad' slot (the real trackpad/
     * trackball built in another file) — sized and positioned to the same
     * dead-centre SQUARE `.cporbpad` occupies (see [computeGeometry]). Pass
     * null to fall back to a placeholder tile (e.g. before the pad component
     * is wired in, or while the trackpad is disabled).
     */
    var padView: View? = null
        set(value) {
            if (field === value) return
            field?.let { removeView(it) }
            field = value
            value?.let { addView(it) }
            requestLayout()
            invalidate()
        }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d

    companion object {
        /** keyboard.html's own ultimate fallback when rowItems is empty — the
         *  same string [KbConfig.rowItems] already produces when both
         *  "row_items" and the legacy "strip_order" are unset. */
        const val ROW_DEFAULT = "shift,sym,emoji,tools,pad,clip,fn,ctrl,alt"

        /** The default row before the Fn chip replaced Punctuation. A saved row that is exactly this was never customised, so it moves to the new default. */
        const val ROW_DEFAULT_V1 = "shift,sym,emoji,tools,pad,clip,punct,ctrl,alt"

        /** Chips whose flick up and pull down use "the last few used" when the quick-gestures option is on. */
        val QUICK_RECENT_TOKENS = setOf("clip", "emoji", "sym", "punct", "fn")

        /** Chips a long press never moves: modifiers are HELD while another finger types, and the trackpad/blank are fixed. */
        val MOVE_EXCLUDED = setOf("shift", "ctrl", "alt", "pad", "blank")

        /** item4 — tokens that answer to a hold-and-pull-down gesture instead
         *  of (or in addition to) a plain tap; see [NativeFunctionRowListener]'s
         *  `onTokenPull*` methods and [QuickPullMath]. keyboard.html wires FIVE
         *  icons to `attachQuickPull` (clips/emoji/sym/punct/hand — shift keeps
         *  its own press logic and gets no pull, per that file's own comment at
         *  ~11299) — all five now have a real spec wired natively (see
         *  [NativeKeyboardView]'s `functionRowListener`). Every other token's
         *  plain tap/long-press is completely unaffected. */
        val QUICK_PULL_TOKENS = setOf("clip", "emoji", "sym", "punct", "hand", "fn")

        /** item4 — the subset of [QUICK_PULL_TOKENS] whose spec is `wide:true`
         *  in keyboard.html's own QP_SPECS (~11306-11308: emoji/sym/punct step
         *  ~2.5x finer than clips/hand so a full pull covers many items — see
         *  [QuickPullMath.stepPx]'s own `wide` parameter). */
        val QUICK_PULL_WIDE_TOKENS = setOf("emoji", "sym", "punct")

        /** Android's own accessibility minimum, and this task's own "hit
         *  targets ≥48dp tall" requirement — the floor [onMeasure] falls back
         *  to ONLY when `funcH·scale` itself would dip under it (a screen
         *  narrower than ~570px design-canvas-equivalent width; see the class
         *  doc). Never applied above that floor — funcH=138 design units is
         *  already ≥48dp on every phone width the keyboard actually ships on. */
        private const val MIN_ROW_H_DP = 48f

        /** SettingsActivity's ROW_GLYPH — the printed face for every token
         *  that has no [ICON_RES] entry, plus 'pad'/'blank' which this view
         *  renders specially. */
        val GLYPH: Map<String, String> = mapOf(
            "shift" to "⇧", "sym" to "?123", "emoji" to "☺", "tools" to "⋯",
            "hand" to "✋", "punct" to ".,?", "ctrl" to "ctrl", "alt" to "alt",
            "collapse" to "⌄", "clip" to "CLIP", "gif" to "GIF", "ai" to "✦",
            "xform" to "Tt", "macro" to "●", "sticker" to "STK", "voice" to "MIC",
            "sign" to "SIGN", "pwgen" to "ID", "define" to "DEF", "jot" to "✎", "fn" to "Fn"
        )
        /** The name of every token, as the Settings ▸ Trackpad Row editor shows it and a screen
         *  reader speaks it (the landscape quick-access strip labels its buttons from this;
         *  SettingsActivity's own `ROW_NAME` IS this map, so the two can never drift). */
        val NAME: Map<String, String> = mapOf(
            "shift" to "Shift", "sym" to "Symbols", "emoji" to "Emoji", "tools" to "Tools",
            // 'hand' is the ✋ one-handed-mode toggle (JS: handBtn → cycleOneHand), not
            // the trackball — the old "Trackball" label named the wrong control.
            "hand" to "One-handed", "punct" to "Punctuation", "ctrl" to "Ctrl", "alt" to "Alt",
            "pad" to "Trackpad", "blank" to "Blank", "collapse" to "Collapse keyboard",
            // 'clip' (JS: clipDirectBtn) always jumps straight to the Clipboard tab —
            // unlike 'tools' (⋯), which reopens the tools panel wherever it was last
            // left. Row default's 5th slot as of the "clip instead of one-handed by
            // default" change; 'hand' moved off the default row but stays a token.
            "clip" to "Clipboard",
            "gif" to "GIFs", "ai" to "AI", "xform" to "Transform", "macro" to "Macros",
            "sticker" to "Stickers", "voice" to "Voice", "sign" to "Sign",
            "pwgen" to "Generator", "define" to "Dictionary", "jot" to "Jot (save as note)", "fn" to "Fn keys"
        )

        /**
         * keyboard.html's `IC` icon set (~9987-10021) for every token this
         * row actually renders as a bare icon rather than text — 'clip' uses
         * [R.drawable.ic_fn_clip], never the text "CLIP" [GLYPH] falls back
         * to for API callers that bypass this table. Tokens absent here
         * ('gif','xform','macro','pwgen','punct','sym','blank') keep
         * their [GLYPH] text label, exactly per the task brief. 'define'
         * (item9-e) is NOT absent: it renders the same book outline
         * keyboard.html draws, not the text "DEF" [GLYPH] still falls back
         * to for API callers.
         */
        val ICON_RES: Map<String, Int> = mapOf(
            "shift" to R.drawable.ic_fn_shift,
            "emoji" to R.drawable.ic_fn_emoji,
            "tools" to R.drawable.ic_fn_tools,
            "hand" to R.drawable.ic_fn_hand,
            "collapse" to R.drawable.ic_fn_collapse,
            "clip" to R.drawable.ic_fn_clip,
            "ai" to R.drawable.ic_fn_ai,
            "sticker" to R.drawable.ic_fn_sticker,
            "voice" to R.drawable.ic_fn_mic,
            "sign" to R.drawable.ic_fn_pen,
            "define" to R.drawable.ic_fn_book,
            "jot" to R.drawable.ic_fn_jot,
        )

        /** ctrl-caps-feedback item A — the two key styles whose own CSS
         *  (827-828, 919-920) overrides `.fkey.active` back down to plain
         *  accent, no white/glow, regardless of icon-glow — see [colorFor]. */
        private val CANDY_JELLY = setOf("candy", "jelly")

        /** `.cpfstrip .fkey{width:110px}` (357). */
        private const val FKW = 110f
        /** `.cpfstrip .fi svg{width:70px;height:70px}` (333). */
        private const val ICON_SIZE = 70f
        /** `.fsep{width:2px;height:42px}` (334). */
        private const val SEP_W = 2f
        private const val SEP_H = 42f

        /**
         * Parse a "row_items"-shaped CSV the way keyboard.html's function-strip
         * builder does: trim + drop blanks, then fall back to [ROW_DEFAULT] if
         * nothing is left. Free of Android so [NativeFunctionRowTest] can cover
         * it directly.
         */
        fun parseTokens(csv: String?): List<String> {
            val items = (csv ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
            return if (items.isEmpty()) ROW_DEFAULT.split(",") else items
        }

        /**
         * keyboard.html's placeZone math (buildPortrait, ~line 10698-10710):
         * with a 'pad' token present, only the LAST 4 tokens before it and the
         * FIRST 4 after it survive — placed in two 4-column zones either side
         * of pad's own dead-centre 2-column zone. With no 'pad' at all, up to
         * 10 tokens share one centred 10-column zone. Returns (leftOrSoloZone,
         * rightZone, hasPad).
         */
        fun placeZones(items: List<String>): Triple<List<String>, List<String>, Boolean> {
            val padIdx = items.indexOf("pad")
            if (padIdx < 0) return Triple(items.take(10), emptyList(), false)
            val left = items.subList(0, padIdx).takeLast(4)
            val right = items.subList((padIdx + 1).coerceAtMost(items.size), items.size).take(4)
            return Triple(left, right, true)
        }
    }

    private class Tile(val token: String, val rect: RectF)

    /** TEST-ONLY seam — a token's own tile rect in this view's LOCAL pixel
     *  space (already `*scale`, same convention [computeGeometry] builds it
     *  in), or null if [token] isn't a drawn tile right now ("pad"/"blank"
     *  never are — see [computeGeometry]'s own doc). The [NativeKeyboardView]
     *  twin ([NativeKeyboardView.functionRowTileRectPxForTest]) adds this
     *  row's own layout offset to land in the BOARD's final pixel space. */
    internal fun tileRectForTest(token: String): RectF? = tileRect(token)

    /** TEST-ONLY seam (round 21) — the horizontal centre of the REAL, laid-out orb child (the trackpad or
     *  joystick view the pad slot hosts), in this row's own pixel space: measured from the child's actual
     *  `left`/`right`, not recomputed from [PortraitLayout.padCenterX], so a test comparing it with the strip's
     *  divider proves the two agree on screen rather than merely sharing a formula. Null when no orb is placed. */
    internal fun padViewCenterPxForTest(): Float? = padView?.takeIf { hasPadSlot && it.width > 0 }?.let { (it.left + it.right) / 2f }

    /** [token]'s laid-out tile rect in this row's own pixel space, or null when
     *  the row has no such tile — what [NativeKeyboardView]'s accessibility
     *  provider hangs the shift node's bounds on. */
    internal fun tileRect(token: String): RectF? = tiles.firstOrNull { it.token == token }?.rect

    // ── prefs mirror (tokens/pad only — colour/scale come from setSkin) ────
    private var tokens: List<String> = ROW_DEFAULT.split(",")

    // ── skin, pushed in by NativeKeyboardView from its own CasePainter ─────
    private var iconColor = Color.parseColor("#cfcfd4")
    private var separatorColor = Color.argb(41, 255, 255, 255) // rgba(255,255,255,.16)
    private var accent = Color.parseColor("#8E7BFF")
    private var iconGlow = true
    private var scale = 1f
    /** ctrl-caps-feedback item A — `theme.keyStyle`, needed only to special-case
     *  `.fkey.active`'s candy/jelly override (see [colorFor]'s own doc); every
     *  other visual this class draws is already keyStyle-agnostic (the colours
     *  [setSkin] receives are already resolved per-style by [CasePainter]). */
    private var keyStyle = "holo"

    // ── geometry, pushed in by NativeKeyboardView (same colX/keyW the letter
    //    rows use) — defaulted to PortraitLayout's own defaults so this view
    //    still renders sanely before the host ever calls setGeometry(). ────
    private var geomColX: IntArray = PortraitLayout.compute(PortraitGeometryInput()).colX
    private var geomKeyW: Int = PortraitLayout.compute(PortraitGeometryInput()).keyW
    private var geomFuncH: Int = PortraitLayout.compute(PortraitGeometryInput()).funcH

    // ── row state (shift/sym/ctrl/alt/one-hand), pushed in by NativeKeyboardView ──
    private var state = FunctionRowState()

    // ── geometry, recomputed on width/pref/scale change ─────────────────
    private var rowH = 0f
    private val tiles = ArrayList<Tile>(10)
    private val seps = ArrayList<Float>(10) // x-centres, px
    private var padRect: RectF? = null
    private var hasPadSlot = false

    // ── paints ───────────────────────────────────────────────────────────
    private val f123Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val fkeyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sepPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The icon / printed-face / slate-roundel drawing every surface that shows a Trackpad Row
     *  token shares — see [FunctionTileInk]. */
    private val ink = FunctionTileInk(context)

    // R5-13 — see [haloBitmap]'s own doc: the baked bloom-halo bitmaps behind
    // an armed `.fi` icon, keyed by "$resId:$sizePx:$accentColor". Evicted on
    // [setSkin] (accent can change) and [setGeometry] (scale changes sizePx),
    // same invalidation pattern KeycapPainter.setTheme/setScale use for their
    // own bitmap caches.
    private val haloCache = LruCache<String, Bitmap>(8)
    private val haloBlitPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    // ── touch ────────────────────────────────────────────────────────────
    private var trackingPointerId = -1
    private var downX = 0f
    private var downY = 0f
    private var downTile = -1
    private var pressedTile = -1

    // ── item4 — quick-pull (see [QuickPullMath] and [QUICK_PULL_TOKENS]) ───
    /** The full keyboard's OWN on-screen height (already `design·scale`px,
     *  same convention as [setGeometry]'s other params) — [QuickPullMath]
     *  measures its thresholds against the WHOLE board, not just this row's
     *  own height, exactly like keyboard.html's `attachQuickPull` measures
     *  against `kbEl.getBoundingClientRect().height`. Pushed by the host via
     *  [setKeyboardHeight] on every relayout. */
    private var kbhPx = 0f
    private var pullToken: String? = null
    private var pullEngaged = false
    private var pullItemCount = 0
    private var pullIdx = QuickPullMath.IDX_EMPTY
    private var pullEngagedAtMs = 0L

    // ── quick gestures (option): flick up, pull down for recents, long-press to move ──
    /** The "row_quick_gestures" pref. Off, the row behaves exactly as before. */
    private var quickGestures = false
    private var downEventTime = 0L
    private var moveToken: String? = null
    private var moveOriginal: List<String>? = null

    // ── long press (Wave F — e.g. holding 'tools' opens the Float tab
    //    directly, mirroring keyboard.html's addLongPress(clipBtn,
    //    showFloatTab)) — same timing pref/handler pattern NativeKeyboardView
    //    uses for its own per-key long presses (see [KbConfig.longPressMs]). ──
    private val handler = Handler(Looper.getMainLooper())
    private var longPressMs = 400
    private var longPressFired = false
    private val longPressRunnable = Runnable {
        val idx = downTile
        if (idx in tiles.indices) {
            longPressFired = true
            val tok = tiles[idx].token
            if (quickGestures && tok !in MOVE_EXCLUDED) {
                // Quick gestures: a hold picks the chip up so it can be slid along the row.
                moveToken = tok
                moveOriginal = tokens
                pressedTile = idx
                listener?.onTokenMoveStart(tok)
                invalidate()
            } else listener?.onTokenLongPress(tok)
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Host API
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Re-read the token/pad-visibility prefs this row honours. The host
     * calls this wherever it calls NativeKeyboardView.applyPrefs — on build
     * and on every field focus (there is no SharedPreferences listener
     * anywhere in HorizKeebService; see NativeKeyboardView's own applyPrefs
     * doc). Colour/geometry/state are pushed separately — see [setSkin],
     * [setGeometry] and [setState] — since those change on every relayout,
     * not only on a pref re-read.
     */
    fun applyPrefs(p: SharedPreferences) {
        tokens = parseTokens(KbConfig.rowItems(p))
        val portCursor = p.getString("port_cursor", "pad") ?: "pad"
        if (portCursor == "off") tokens = tokens.filter { it != "pad" }
        longPressMs = KbConfig.longPressMs(p)
        quickGestures = p.getBoolean("row_quick_gestures", false)
        requestLayout()
        invalidate()
    }

    /**
     * Pushes this frame's theme colours — computed by [NativeKeyboardView]
     * from its OWN [CasePainter] instance ([CasePainter.stripIconColor]/
     * [CasePainter.stripSeparatorColor]/[SkinTheme.glowColor]/
     * [SkinTheme.iconGlow]) — rather than this view owning a second
     * `CasePainter` (which would duplicate its cached board bitmap for no
     * reason; this row never draws the strip BACKGROUND itself, only the
     * tokens on top of it — see the class doc).
     */
    fun setSkin(iconColor: Int, separatorColor: Int, accent: Int, iconGlow: Boolean, keyStyle: String = this.keyStyle) {
        this.iconColor = iconColor
        this.separatorColor = separatorColor
        this.accent = accent
        this.iconGlow = iconGlow
        this.keyStyle = keyStyle
        haloCache.evictAll() // R5-13 — cache key includes accent; a skin swap can change it
        invalidate()
    }

    /**
     * Pushes the SAME column grid ([PortraitGeometry.colX]/`keyW`/`funcH`)
     * and `scale` the letter rows below this strip are laid out with, so a
     * token always sits on the exact key column `placeZone` would put it on
     * in keyboard.html — never a second, independently-derived column width.
     * Called by [NativeKeyboardView] on every relayout.
     */
    fun setGeometry(colX: IntArray, keyW: Int, funcH: Int, scale: Float) {
        geomColX = colX
        geomKeyW = keyW
        geomFuncH = funcH
        this.scale = scale
        haloCache.evictAll() // R5-13 — cache key includes sizePx (== ICON_SIZE*scale)
        requestLayout()
        invalidate()
    }

    /** item4 — see [kbhPx]'s own doc. Called by the host alongside
     *  [setGeometry] on every relayout; a fresh view (or one whose host never
     *  calls this) still behaves sanely — [QuickPullMath.engagePx]/[stepPx]
     *  both floor at a fixed px minimum for `kbhPx==0`, so the gesture is
     *  merely un-scaled rather than broken or crashing. */
    fun setKeyboardHeight(px: Float) { kbhPx = px }

    /** Pushes shift/sym/ctrl/alt/one-hand state so this row's tokens can
     *  colour themselves per the CSS active/caps/lock rules — see
     *  [FunctionRowState]'s own doc. */
    fun setState(newState: FunctionRowState) {
        if (newState != state) { state = newState; invalidate() }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Measurement + layout
    // ─────────────────────────────────────────────────────────────────────

    /**
     * `placeZone` laid onto the REAL key-column grid [setGeometry] pushed in
     * (matching NativeKeyboardView's own colX so tiles line up under the
     * same columns), all in already-scaled PX — everything here is a
     * `design-unit * scale` conversion, never a second dp-based approximation
     * of the JS geometry.
     */
    private fun computeGeometry(w: Int) {
        rowH = geomFuncH * scale
        val colX = geomColX
        val keyW = geomKeyW * scale
        // computeLayout(): const PITCH=COL_X_CUR[1]-COL_X_CUR[0] (keyW+COL_GAP).
        val pitch = if (colX.size > 1) (colX[1] - colX[0]) * scale else keyW

        tiles.clear()
        seps.clear()
        padRect = null

        val (left, right, hasPad) = placeZones(tokens)
        hasPadSlot = hasPad

        fun placeZone(list: List<String>, zoneCol0: Int, zoneCols: Int) {
            val n = minOf(list.size, zoneCols)
            val startCol = zoneCol0 + (zoneCols - n) / 2f
            for (i in 0 until n) {
                val t = list[i]
                val colXPx = colX[0] * scale + (startCol + i) * pitch
                if (t != "blank") tiles.add(Tile(t, RectF(colXPx, 0f, colXPx + keyW, rowH)))
                if (i > 0 && list[i - 1] != "blank" && t != "blank") {
                    seps.add(colXPx - (pitch - keyW) / 2f)
                }
            }
        }

        if (hasPad) {
            placeZone(left, 0, 4)
            placeZone(right, 6, 4)
            // .cporbpad (keyboard.html ~10508-10531): a SQUARE round(FUNC_H*0.94)
            // on a side, centred horizontally on the whole key area and
            // vertically in the strip (top:50%, transform:translate(-50%,-50%)).
            val sz = Math.round(geomFuncH * 0.94f) * scale
            // Round 21 — one definition of the orb's centre, shared with the suggestion strip's divider.
            val cx = PortraitLayout.padCenterX(colX, geomKeyW) * scale
            val cy = rowH / 2f
            padRect = RectF(cx - sz / 2f, cy - sz / 2f, cx + sz / 2f, cy + sz / 2f)
        } else {
            placeZone(left, 0, 10)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (w > 0) computeGeometry(w)
        val h = maxOf(rowH, dp(MIN_ROW_H_DP)).toInt()
        setMeasuredDimension(w, h)
        padView?.let { pv ->
            padRect?.let { r ->
                pv.measure(
                    MeasureSpec.makeMeasureSpec(r.width().toInt().coerceAtLeast(0), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(r.height().toInt().coerceAtLeast(0), MeasureSpec.EXACTLY)
                )
            }
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        padView?.let { pv ->
            padRect?.let { rc ->
                pv.layout(rc.left.toInt(), rc.top.toInt(), rc.right.toInt(), rc.bottom.toInt())
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        // .fsep hairline separators (keyboard.html 334), UNDER the tokens.
        sepPaint.color = separatorColor
        for (sx in seps) {
            val cy = rowH / 2f
            canvas.drawRect(sx - (SEP_W * scale) / 2f, cy - (SEP_H * scale) / 2f, sx + (SEP_W * scale) / 2f, cy + (SEP_H * scale) / 2f, sepPaint)
        }
        for ((i, tile) in tiles.withIndex()) drawTile(canvas, tile, i == pressedTile)
        if (hasPadSlot && padView == null) padRect?.let { drawPadPlaceholder(canvas, it) }
    }

    /** 0 = normal, 1 = active (violet, or icon-glow white), 2 = caps/lock
     *  (always solid violet — shift's caps-lock LED state, or a filled chip
     *  for alt's sticky lock) — CSS ~336-352.
     *
     *  ctrl-caps-feedback item A — [pressed] previews ctrl's OWN post-toggle
     *  state instead of its pre-toggle one: keyboard.html's ctrlBtn arms on
     *  `pointerdown` (`setCtrl(true)` fires in the DOWN handler itself,
     *  keyboard.html ~10556-10558), so the highlight appears the instant the
     *  key is touched — never only after release, which is when
     *  [FunctionRowState.ctrlOn] actually flips here (this class only ever
     *  learns of a tap on [NativeFunctionRowListener.onToken], fired on UP —
     *  see the touch-handling doc). Rendering `pressed` as an early state-1
     *  preview gets the same instant confirmation without moving when the
     *  real [ctrlOn] toggle commits (a much bigger, chord-support-shaped
     *  change this fix intentionally leaves alone — see NativeKeyboardView's
     *  own `handleFunctionToken("ctrl")`). Scoped to ctrl only, matching the
     *  reported issue; alt shares the identical pointerdown-arms pattern in
     *  keyboard.html but is left as-is here. */
    private fun visualState(token: String, pressed: Boolean): Int = when (token) {
        "shift" -> if (state.capsLock) 2 else if (state.shiftOn) 1 else 0
        "sym", "punct" -> if (state.symOn) 1 else 0
        "ctrl" -> if (state.ctrlOn || pressed) 1 else 0
        "alt" -> if (state.altLocked) 2 else if (state.altOn) 1 else 0
        "hand" -> if (state.oneHandOn) 1 else 0
        else -> 0
    }

    /** ctrl-caps-feedback item A — `.cpkb.candy .cpfstrip .fkey.active{color:
     *  var(--v);text-shadow:none}` / the identical jelly rule (827-828/919-
     *  920) UNCONDITIONALLY override the base `.fkey.active{color:#fff;...}`
     *  (352) for ctrl/alt specifically, on those two key styles ONLY — i.e.
     *  regardless of icon-glow. There is no matching override for `.fi.active`
     *  (shift/sym/hand's own icon tokens) on candy/jelly, so those keep
     *  following the plain icon-glow-driven white/accent choice on every key
     *  style, ctrl/alt do not. [fkey] is true for "ctrl"/"alt" — the only
     *  tokens this class ever renders as `.fkey` text instead of a `.fi` icon
     *  (see [ICON_RES]'s own doc). */
    private fun colorFor(vs: Int, fkey: Boolean = false): Int = when (vs) {
        // `.fi.active{color:var(--v)}` / icon-glow override to white (the glow
        // halo itself is a live-canvas hardware-acceleration casualty — see
        // the class doc's "still does not match" note); `.fkey.caps` is
        // ALWAYS solid accent, never white, regardless of icon-glow.
        1 -> if (fkey && keyStyle in CANDY_JELLY) accent else if (iconGlow) Color.WHITE else accent
        2 -> accent
        else -> iconColor
    }

    private fun drawTile(canvas: Canvas, tile: Tile, pressed: Boolean) {
        if (tile.token == "blank") return   // deliberately empty — a gap, not a button
        val r = tile.rect
        // R8-10 (NEW — no keyboard.html equivalent): the design brief's own
        // reading of the reference `.black-controls` row — Clackpad keeps its
        // strip's normal token geometry/behaviour ("the strip band above is
        // unchanged") but draws each token as one of the reference's own
        // `.round` buttons instead of the plain flat icon every other style
        // uses here. Drawn first so the icon/text below still lands on top.
        if (keyStyle == "slate") ink.drawSlateRoundBg(canvas, r, scale)
        val isFkey = tile.token == "ctrl" || tile.token == "alt"
        val vs = visualState(tile.token, pressed && isFkey)

        // Alt's sticky lock is a FILLED violet chip with white text/icon
        // (`.fkey.lock{color:#fff;background:var(--v)}`, 352) — draw the chip
        // before the glyph/icon so it sits behind it. Shift's caps LOCK wears
        // the same chip: its arrow is only ever recoloured otherwise, and a
        // recolour alone left LOCKED indistinguishable from a one-shot ON
        // whenever icon_glow is off (both flat accent) — keycaps print uppercase
        // regardless of shift, so this icon is the one cue the user has.
        val lockChip = (tile.token == "alt" && state.altLocked) || (tile.token == "shift" && state.capsLock)
        // The glyph on that chip: white where it reads on the accent, near-black where it does not
        // (the blue / green / pink / amber presets are 2.0-2.7:1 under white) — [AccentInk].
        val chipInk = AccentInk.onAccent(accent)
        // `.cpfstrip .fi:active{filter:brightness(.6)}` (337) has no `.fkey`
        // counterpart at all — ctrl/alt never dim on press in keyboard.html,
        // only the icon (`.fi`) tokens do (shift/sym/emoji/hand/…).
        //
        // A finger down on a LOCKED shift is the user about to UNLOCK it. The press dim would take
        // the arrow to 60% white while the chip behind it stayed full accent — muddy exactly then
        // (dimming the glyph without the chip is the bug) — so a lock chip is exempt: chip and glyph
        // keep their resting colours together, and the chip vanishing on lift-off is the feedback.
        val dropDim = if (pressed && !isFkey && !lockChip) 0.6f else 1f // `.fi:active{filter:brightness(.6)}`
        if (lockChip) {
            chipPaint.color = accent
            if (tile.token == "shift") {
                // Hugs the arrow — the full-tile chip alt uses would touch the
                // screen edge on the leftmost column, where shift lives.
                val side = minOf(ICON_SIZE * scale * 1.45f, r.height() * 0.84f, r.width() - 12f * scale)
                val chip = RectF(r.centerX() - side / 2f, r.centerY() - side / 2f, r.centerX() + side / 2f, r.centerY() + side / 2f)
                canvas.drawRoundRect(chip, side * 0.24f, side * 0.24f, chipPaint)
            } else {
                canvas.drawRoundRect(RectF(r.left + 6f * scale, r.top + r.height() * 0.18f, r.right - 6f * scale, r.bottom - r.height() * 0.18f), 8f * scale, 8f * scale, chipPaint)
            }
        }

        val color = FunctionTileInk.dim(colorFor(vs, isFkey), dropDim)
        val icon = ICON_RES[tile.token]
        if (icon != null) {
            // R5-13 (item 13: "shift key glow still not visible") — keyboard.html's
            // `html.icon-glow .cpfstrip .fi.active{filter:drop-shadow(...)}` (340-341)
            // is a real bloom HALO, not the flat white/accent recolour [colorFor]
            // alone produces (see colorFor's own "still does not match" doc). A
            // blanket rule for ANY `.fi` icon at vs==1 (armed) — covers shift AND
            // hand, not shift-specifically — see [drawIconHalo]'s own doc for why
            // vs==2 (caps-locked) intentionally gets no halo here.
            if (vs == 1 && iconGlow) drawIconHalo(canvas, icon, r.centerX(), r.centerY(), ICON_SIZE * scale, accent)
            ink.drawIcon(canvas, icon, r.centerX(), r.centerY(), ICON_SIZE * scale, if (lockChip) chipInk else color)
            return
        }
        when (tile.token) {
            "sym", "punct" -> {
                // `.f123{font-size:46px;font-weight:700}` (336).
                f123Paint.color = color
                f123Paint.textSize = 46f * scale
                drawCentered(canvas, GLYPH[tile.token] ?: tile.token, r, f123Paint)
            }
            "ctrl", "alt" -> {
                // `.fkey{font-size:38px;font-weight:600}` (349).
                fkeyPaint.color = if (tile.token == "alt" && state.altLocked) chipInk else color
                fkeyPaint.textSize = 38f * scale
                fkeyPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                drawCentered(canvas, GLYPH[tile.token] ?: tile.token, r, fkeyPaint)
            }
            else -> ink.drawGlyph(canvas, tile.token, r, color, geomFuncH * scale, scale)
        }
    }

    /**
     * R5-13 — the armed-icon bloom halo keyboard.html's `html.icon-glow
     * .cpfstrip .fi.active{filter:drop-shadow(0 0 6px #fff) drop-shadow(0 0
     * 14px var(--v)) drop-shadow(0 0 26px var(--v))}` (keyboard.html 340-341)
     * actually paints, versus [colorFor]'s flat white/accent recolour alone
     * (a ~9% RGB channel change on #cfcfcf -> #ffffff — essentially
     * imperceptible, which is exactly why the user still couldn't see it).
     *
     * [Drawable.draw] never looks at [Paint.setShadowLayer] (that only
     * affects `drawText`), and [Paint.setMaskFilter] has NO effect on
     * [Canvas.drawBitmap] at all, on ANY canvas (a separate, better-known
     * Skia limitation than the hardware-acceleration one [KeycapPainter]'s
     * own `capBitmap` doc describes: MaskFilter only rasterises for drawn
     * PRIMITIVES — paths/text/rects/ovals — never a blitted bitmap, software
     * canvas or not). [Bitmap.extractAlpha] is the correct primitive here:
     * it re-derives a bitmap's alpha channel as a fresh mask and DOES apply
     * the given [Paint]'s own maskFilter to that mask (returning a new,
     * blur-padded, alpha-only bitmap) — the standard Android idiom for "a
     * blurred colored shadow behind a bitmap", same category of workaround
     * as [KeycapPainter]'s own bake-to-bitmap cache for its cap-shape blurs.
     * Drawing that alpha-only result via `canvas.drawBitmap(..., paint)`
     * then fills it with `paint.color`, exactly like any other alpha mask
     * (a text glyph, say).
     *
     * Two extractAlpha passes approximate CSS's three stacked drop-shadows —
     * a wide pass tinted [accentColor] (standing in for the 14px+26px violet
     * layers) then a narrower pass in white (the 6px white layer), composited
     * onto one cached bitmap — the same "draw twice, wide-then-narrow" idiom
     * [KeycapPainter]'s own "glow" glyph effect already uses for text
     * shadows. Both passes are drawn BEHIND the real (unblurred) icon
     * [drawIcon] draws right after, exactly like a CSS drop-shadow sits
     * behind its un-blurred source element.
     */
    private fun haloBitmap(resId: Int, sizePx: Float, accentColor: Int): Bitmap? {
        val key = "$resId:${sizePx.toInt()}:$accentColor"
        haloCache.get(key)?.let { return it }
        val dw = ink.drawable(resId) ?: return null
        val iconSize = sizePx.toInt().coerceAtLeast(1)
        val silhouette = Bitmap.createBitmap(iconSize, iconSize, Bitmap.Config.ARGB_8888)
        dw.setTint(Color.WHITE)
        dw.setBounds(0, 0, iconSize, iconSize)
        dw.draw(Canvas(silhouette))

        val widePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        widePaint.maskFilter = BlurMaskFilter((20f * scale).coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL) // ~14+26px CSS layers, combined
        val wideAlpha = silhouette.extractAlpha(widePaint, null)
        val narrowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        narrowPaint.maskFilter = BlurMaskFilter((7f * scale).coerceAtLeast(0.5f), BlurMaskFilter.Blur.NORMAL) // ~6px CSS white layer
        val narrowAlpha = silhouette.extractAlpha(narrowPaint, null)

        // extractAlpha pads its own result by however much the blur needs
        // (undocumented exact formula) -- rather than trust that padding is
        // symmetric via its offsetXY out-param, just size the cache bitmap to
        // the largest of the two results and centre both on it directly: the
        // source silhouette fills its own square edge-to-edge (setBounds(0,0,
        // iconSize,iconSize)), so its blurred alpha stays centred too.
        val size = maxOf(wideAlpha.width, wideAlpha.height, narrowAlpha.width, narrowAlpha.height)
        val halo = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val hc = Canvas(halo)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        fillPaint.color = accentColor
        hc.drawBitmap(wideAlpha, (size - wideAlpha.width) / 2f, (size - wideAlpha.height) / 2f, fillPaint)
        fillPaint.color = Color.WHITE
        hc.drawBitmap(narrowAlpha, (size - narrowAlpha.width) / 2f, (size - narrowAlpha.height) / 2f, fillPaint)
        haloCache.put(key, halo)
        return halo
    }

    private fun drawIconHalo(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizePx: Float, accentColor: Int) {
        val halo = haloBitmap(resId, sizePx, accentColor) ?: return
        canvas.drawBitmap(halo, cx - halo.width / 2f, cy - halo.height / 2f, haloBlitPaint)
    }

    /** Before the host wires a real trackpad view in — or with the trackpad
     *  disabled and no view supplied — a plain crosshair card so the slot
     *  never reads as a rendering bug. */
    private fun drawPadPlaceholder(canvas: Canvas, r: RectF) {
        chipPaint.color = Color.argb(60, 255, 255, 255)
        canvas.drawRoundRect(r, 16f * scale, 16f * scale, chipPaint)
        val cx = r.centerX(); val cy = r.centerY()
        val armLen = minOf(r.width(), r.height()) * 0.16f
        sepPaint.color = Color.argb(140, 255, 255, 255)
        sepPaint.strokeWidth = 1.4f * scale
        canvas.drawLine(cx - armLen, cy, cx + armLen, cy, sepPaint)
        canvas.drawLine(cx, cy - armLen, cx, cy + armLen, sepPaint)
    }

    private fun drawCentered(canvas: Canvas, text: String, r: RectF, p: Paint) {
        val fm = p.fontMetrics
        val y = r.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, r.centerX(), y, p)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    private fun tileAt(x: Float, y: Float): Int {
        for (i in tiles.indices) {
            val tile = tiles[i]
            if (tile.token != "blank" && tile.rect.contains(x, y)) return i
        }
        return -1
    }

    /**
     * One tracked pointer at a time — the row's own tokens (unlike the letter
     * keys) are never chorded — with a tap-vs-swipe split on release: a
     * mostly-horizontal drag past the swipe threshold reports [onRowSwipe]
     * instead of a token tap, so the one_hand_gesture swipe (keyboard.html's
     * attachOneHandGesture, dragged anywhere across the strip) has a home
     * here without a second gesture recognizer.
     */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downX = event.x; downY = event.y
                downEventTime = event.eventTime
                moveToken = null; moveOriginal = null
                downTile = tileAt(downX, downY)
                pressedTile = downTile
                longPressFired = false
                pullToken = null
                pullEngaged = false
                pullIdx = QuickPullMath.IDX_EMPTY
                handler.removeCallbacks(longPressRunnable)
                if (downTile >= 0) {
                    handler.postDelayed(longPressRunnable, longPressMs.toLong())
                    listener?.onTokenDown(tiles[downTile].token)
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx); val y = event.getY(idx)
                val dx = x - downX; val dy = y - downY
                val moved = abs(dx) > dp(16f) || abs(dy) > dp(16f)
                if (moved) handler.removeCallbacks(longPressRunnable)
                if (moveToken != null) { dragMovedChip(x); return true }
                val newPressed = if (moved || pullEngaged) -1 else downTile
                if (newPressed != pressedTile) { pressedTile = newPressed; invalidate() }

                if (pullEngaged) {
                    // item4 — already revealing: step the pending selection by
                    // the CURRENT pull distance, exactly like the JS's own
                    // pointermove handler recomputes `idx` fresh from `dy` on
                    // every move rather than accumulating a delta.
                    val engagePx = QuickPullMath.engagePx(kbhPx)
                    val stepPx = QuickPullMath.stepPx(kbhPx, wide = pullToken in QUICK_PULL_WIDE_TOKENS)
                    val next = QuickPullMath.stepIndex(dy, engagePx, stepPx, pullItemCount)
                    if (next != pullIdx) {
                        pullIdx = next
                        pullToken?.let { listener?.onTokenPullStep(it, pullIdx) }
                    }
                    return true
                }
                // Not engaged yet: only a token in QUICK_PULL_TOKENS can start
                // one, and only if the hold hasn't ALREADY fired as a plain
                // long-press (the JS's own `if(el._lpFired) return` guard — a
                // pull must never retroactively override an already-open
                // long-press action).
                val tile = downTile.takeIf { it in tiles.indices }?.let { tiles[it] }
                if (tile != null && tile.token in QUICK_PULL_TOKENS && (tile.token != "fn" || quickGestures) && !longPressFired &&
                    QuickPullMath.shouldEngage(dy, dx, QuickPullMath.engagePx(kbhPx))
                ) {
                    pullToken = tile.token
                    pullEngaged = true
                    // The MotionEvent's own timestamp (SystemClock.uptimeMillis()
                    // timebase), not wall-clock System.currentTimeMillis() — the
                    // accidental-flick guard only cares about elapsed GESTURE
                    // time, and this is what every other timed gesture check in
                    // this codebase (and Android generally) measures against.
                    pullEngagedAtMs = event.eventTime
                    val items = listener?.onTokenPullEngaged(tile.token) ?: emptyList()
                    pullItemCount = items.size
                    pullIdx = if (items.isEmpty()) QuickPullMath.IDX_EMPTY else 0
                    listener?.onTokenPullStep(tile.token, pullIdx)
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                // R6-3/6 — fired unconditionally for whichever tile [onTokenDown]
                // most recently fired for, BEFORE any of the tap/swipe/pull
                // branches below decide what this release "means": shift needs
                // to know its finger left the key even on a pull-engaged or
                // long-pressed release, which the tap-only [onToken] below
                // would otherwise never report for.
                //
                // But "the finger left" is not "the user tapped": a press that slid off its
                // tile, dragged past the slop, or turned into a row swipe or a pull is NOT a
                // deliberate tap, and must not release a caps lock — so it is reported as a
                // CANCEL (which defaults to [onTokenUp] for every listener that does not care).
                if (moveToken != null) {
                    // Move mode ends: the host saves the new order. Nothing else (no tap, no cancel callback storm).
                    downTile.takeIf { it in tiles.indices }?.let { listener?.onTokenCancel(tiles[it].token) }
                    val changed = tokens != moveOriginal
                    moveToken = null; moveOriginal = null
                    if (changed) listener?.onRowOrderChanged(tokens)
                    reset()
                    return true
                }
                val upIdx = if (trackingPointerId >= 0) event.findPointerIndex(trackingPointerId) else -1
                var cleanRelease = false
                if (!pullEngaged && upIdx >= 0) {
                    val ux = event.getX(upIdx)
                    val uy = event.getY(upIdx)
                    cleanRelease = abs(ux - downX) < dp(16f) && abs(uy - downY) < dp(16f) && tileAt(ux, uy) == downTile
                }
                downTile.takeIf { it in tiles.indices }?.let {
                    if (cleanRelease) listener?.onTokenUp(tiles[it].token) else listener?.onTokenCancel(tiles[it].token)
                }
                if (pullEngaged) {
                    val token = pullToken
                    val committable = pullIdx >= 0 &&
                        QuickPullMath.canCommit(pullEngagedAtMs, event.eventTime)
                    if (token != null) {
                        if (committable) listener?.onTokenPullCommit(token, pullIdx)
                        else listener?.onTokenPullCancel(token)
                    }
                    reset()
                    return true
                }
                if (trackingPointerId < 0) { reset(); return true }
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) { reset(); return true }
                val x = event.getX(idx); val y = event.getY(idx)
                val dx = x - downX; val dy = y - downY
                val slop = dp(16f)
                if (longPressFired) {
                    // The hold already reported onTokenLongPress — the matching
                    // tap must not ALSO fire, exactly like a letter key's own
                    // long-press-vs-tap split (NativeKeyboardView.consumedPointers).
                } else if (quickGestures && downTile in tiles.indices && tiles[downTile].token in QUICK_RECENT_TOKENS &&
                    RowGestureMath.isFlickUp(dx, dy, event.eventTime - downEventTime, RowGestureMath.flickPx(d))
                ) {
                    // A quick flick up from a chip inserts that chip's last-used item.
                    listener?.onTokenFlickUp(tiles[downTile].token)
                } else if (abs(dx) > dp(40f) && abs(dx) > abs(dy) * 1.5f) {
                    onRowSwipe?.invoke(if (dx > 0) "right" else "left")
                } else if (abs(dx) < slop && abs(dy) < slop) {
                    val ti = tileAt(x, y)
                    // "shift" keeps its own press logic (onTokenDown/onTokenUp,
                    // just above) — same exception QUICK_PULL_TOKENS already
                    // gets a few lines up — so a plain tap never ALSO fires the
                    // toggle [NativeKeyboardView.handleFunctionToken] would run.
                    if (ti >= 0 && ti == downTile && tiles[ti].token != "shift") listener?.onToken(tiles[ti].token)
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> {
                // Same "the finger left the key" notification as ACTION_UP
                // above — a parent intercepting this gesture must not leave
                // shift latched on forever.
                downTile.takeIf { it in tiles.indices }?.let { listener?.onTokenCancel(tiles[it].token) }
                if (pullEngaged) pullToken?.let { listener?.onTokenPullCancel(it) }
                moveOriginal?.let { tokens = it; if (width > 0) computeGeometry(width) }   // a cancelled move puts the row back
                moveToken = null; moveOriginal = null
                reset()
            }
        }
        return true
    }

    /** A hold still pending when the row leaves the screen must not fire into a host that has moved on. */
    override fun onDetachedFromWindow() {
        reset()
        super.onDetachedFromWindow()
    }

    /** Move mode: slide the held chip to the slot nearest [x], re-laying the row live under the finger. */
    private fun dragMovedChip(x: Float) {
        val tok = moveToken ?: return
        val centres = tiles.map { it.rect.centerX() }
        val target = RowGestureMath.moveTarget(centres, x)
        if (target < 0) return
        val from = tokens.indexOf(tok)
        val to = tokens.indexOf(tiles[target].token)
        if (from < 0 || to < 0 || from == to) return
        tokens = RowGestureMath.move(tokens, from, to)
        if (width > 0) computeGeometry(width)
        pressedTile = tiles.indexOfFirst { it.token == tok }
        downTile = pressedTile
        invalidate()
    }

    private fun reset() {
        handler.removeCallbacks(longPressRunnable)
        trackingPointerId = -1
        downTile = -1
        pressedTile = -1
        longPressFired = false
        pullToken = null
        pullEngaged = false
        pullIdx = QuickPullMath.IDX_EMPTY
        moveToken = null
        invalidate()
    }

    init {
        isClickable = true
        isFocusable = false
        contentDescription = "Clackpad function row"
        setWillNotDraw(false)
        // pad_bloom=='pad' pops [padView] out via a real View.scaleX/scaleY
        // transform on engage (NativeTrackpad.updateEngageTransform) — a
        // ViewGroup's default clipChildren=true would otherwise clip that
        // enlarged pad straight back down to its own pre-scale layout rect.
        // [padView] is the only child this group ever adds, so disabling
        // clipping here can't affect anything else this view draws (every
        // other token is painted directly onto this view's own Canvas in
        // onDraw, not as a child View). See NativeKeyboardView's own init
        // for the matching change one level up (the pad can still overflow
        // into the letter rows above/below THIS row's own bounds otherwise).
        clipChildren = false
        // Sane defaults even if a caller never pushes prefs; the host
        // re-applies them on every build and every field focus, same as
        // NativeKeyboardView.
        applyPrefs(context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE))
    }
}
