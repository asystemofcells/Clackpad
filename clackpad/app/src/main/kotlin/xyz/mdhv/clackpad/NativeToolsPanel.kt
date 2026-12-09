package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Everything a tab's [View] needs from [NativeToolsPanel] besides the
 * [ToolsHost] itself: the active [SkinTheme], the current design-unit →
 * px [scale] (same convention as every other native surface —
 * `scale = viewWidthPx / kbw`), and two ways to talk back to the panel
 * that hosts it — [closePanel] (equivalent to tapping Back) and
 * [switchTab] (jump to another tab programmatically, e.g. the Sticker
 * Editor tab returning to the Stickers grid the way `keyboard.html`'s own
 * editor's X button does: `panelTab='sticker'; buildClipboard();`).
 *
 * RECEIVING PUSHES ([ToolsHostCallbacks]): there is no `setCallbacks`
 * method here — a tab that wants Kotlin→panel pushes (gif results, AI
 * results, voice state, ink recognition, ...) simply implements
 * [ToolsHostCallbacks] on the [View] its [ToolsTabFactory] returns.
 * [NativeToolsPanel] itself implements [ToolsHostCallbacks] and forwards
 * every call to `currentTabView as? ToolsHostCallbacks` — see that class's
 * "ToolsHostCallbacks — forward to the current tab" section. A tab that
 * doesn't implement the interface simply never receives pushes, which is
 * the correct behaviour for, say, a Symbols or Dictionary tab that has no
 * async result to receive.
 */
interface ToolsTabEnv {
    val host: ToolsHost
    val theme: SkinTheme
    val scale: Float
    /** Equivalent to the user tapping the panel's own Back pill. */
    fun closePanel()
    /** Jump straight to another tab id (still going through
     *  [NativeToolsPanel.open], so an id with no registered factory still
     *  degrades to the "coming soon" placeholder). */
    fun switchTab(id: String)
    /** The nav shape framing this tab's body: `"hfixed"`/`"hscroll"` (a
     *  bottom bar with Back at its left), `"vscroll"` (a column on the
     *  body's left with Back at its bottom), or [NativeToolsPanel.NAV_NONE]
     *  while the nav is suppressed. Read it live — it can change while the
     *  tab is open. */
    val navLayout: String get() = "hfixed"
}

/**
 * A tab [View] that paints a little below its own body rect, into the
 * bottom bar's top margin above the Back pill (the Clipboard tab's filter
 * rail ends just above Back). [NativeToolsPanel] widens only that child's
 * clip, by at most [ToolsNavLayout.BACK_MARGIN_TOP] and only for the
 * bottom-bar layouts; touches still stop at the body rect.
 */
interface ToolsTabBottomBleed {
    /** Design units below the body rect this view may paint. */
    val bottomBleedDu: Float
}

/**
 * A tab's installer: given the Android [Context], the [ToolsHost] to call
 * for behaviour, and this tab's own [ToolsTabEnv], return the [View] this
 * tab shows in the panel's body rect. Register one via
 * [NativeToolsPanel.registerTab] — e.g.
 * `NativeToolsPanel.registerTab("clip") { ctx, host, env -> ClipTabView(ctx, host, env) }`.
 * Called exactly once per [NativeToolsPanel.open]/nav-tap that lands on
 * this tab's id — a factory that wants to preserve state across tab
 * switches (e.g. the GIF tab's search query) is responsible for its own
 * persistence (a `ViewModel`-shaped holder, a static/companion cache, ...);
 * this class does not cache tab views across a switch away and back.
 */
fun interface ToolsTabFactory {
    fun create(context: Context, host: ToolsHost, env: ToolsTabEnv): View
}

/**
 * WAVE D — THE TOOLS PANEL FRAME. Native port of `assets/keyboard.html`'s
 * `.cpclip` overlay: `showClipboard`/`hideClipboard`/`buildClipboard`
 * (HorizKeebService.kt-adjacent JS, ~11441-11650) and the CSS at
 * ~1461-1577. Covers the ENTIRE key area at `(0,0,kbw,kbh)` in DESIGN UNITS
 * (never dp — same convention as [PortraitLayout]/[NativeFunctionRow]),
 * paints the black background and the bottom/side nav bar itself (Back pill
 * + tab icons, per [ToolsNavLayout]'s geometry for whichever of the three
 * `CFG.navBarLayout` shapes is active), and hosts exactly ONE child
 * [View] — the current tab's own content — in the body rect.
 *
 * THIS CLASS DOES NOT KNOW WHAT ANY TAB DOES. Tabs are pluggable: a later
 * wave calls [registerTab] once per tab id with a [ToolsTabFactory], and
 * this panel instantiates + swaps the current tab's view on [open] / a nav
 * tap. An id with no registered factory renders the exact `.cpclip-empty`
 * placeholder text `keyboard.html` shows for a not-yet-built tab: "Coming
 * to the native keyboard soon" — i.e. this class is *also* the thing that
 * makes `HorizKeebService.nativeComingSoon()` obsolete, one tab at a time,
 * as later waves call [registerTab].
 *
 * GEOMETRY: [setGeometry] pushes the same `kbw`/`kbh`/`scale` triple every
 * other native surface uses ([PortraitLayout.KBW]=1637 design-unit width,
 * `scale = viewWidthPx / kbw`). [setNav] pushes the user's
 * `navBarLayout`/`navLabelMode`/`navFixedTabs` prefs (see
 * `SettingsActivity`'s "Tools Panel Nav" screen / `KbConfig`). [setTheme]
 * pushes the active [SkinTheme] — only [SkinTheme.glowColor] is used here
 * (the panel's own accent), matching `--v` in the CSS.
 */
class NativeToolsPanel(
    context: Context,
    private val host: ToolsHost,
) : ViewGroup(context), ToolsHostCallbacks {

    /** One entry in the fixed tab catalogue this panel knows how to draw a
     *  nav icon for — id/label/glyph only; BEHAVIOUR lives entirely in the
     *  [ToolsTabFactory] a later wave registers under the same [id]. */
    private data class NavTabSpec(
        val id: String,
        val label: String,
        val iconRes: Int? = null,
        val textIcon: String? = null,
        val symGrid: Boolean = false,
    )

    companion object {
        /** [ToolsTabEnv.navLayout] while the nav is suppressed. */
        const val NAV_NONE = "none"

        // ── tab registry ─────────────────────────────────────────────────
        private val registry = LinkedHashMap<String, ToolsTabFactory>()

        /** Register (or replace) the [ToolsTabFactory] for tab [id]. Call
         *  once per tab, typically from that tab module's own init/install
         *  function. An id with no registered factory falls back to the
         *  "Coming to the native keyboard soon" placeholder — see the class
         *  doc — so tabs may be registered incrementally, wave by wave,
         *  with no coordination required between them. */
        fun registerTab(id: String, factory: ToolsTabFactory) {
            registry[id] = factory
        }

        /** Undo [registerTab] — mainly for tests that want a clean registry
         *  between cases; a real tab is never expected to unregister itself
         *  once installed. */
        fun unregisterTab(id: String) {
            registry.remove(id)
        }

        // ── the fixed NAV_TABS catalogue — mirrors keyboard.html's
        // buildClipboard() NAV_TABS construction EXACTLY, including the
        // splice points for 'ai'/'recover'/'float' (HorizKeebService.kt-
        // adjacent JS ~11560-11575) — see [allTabs]. ──────────────────────
        //
        // item4-c — 'emoji' is the ONE entry below with NO matching NAV_TABS
        // row in keyboard.html at all (see [ToolsTabEmoji]'s own class doc):
        // it is added to BASE_TABS (always eligible, on every nav layout),
        // deliberately NOT to [DEFAULT_FIXED_TABS] — that list is the
        // `hfixed` layout's default 7-tab pick for EXISTING users, and this
        // item's own spec is explicit that adding a new tab there would
        // silently change that default for everyone already on `hfixed`.
        private val BASE_TABS = listOf(
            NavTabSpec("clip", "Clipboard", iconRes = R.drawable.ic_fn_clip),
            NavTabSpec("emoji", "Emoji", iconRes = R.drawable.ic_fn_emoji),
            NavTabSpec("gif", "GIFs", textIcon = "GIF"),
            NavTabSpec("sym", "Symbols", symGrid = true),
        )
        private val AI_TAB = NavTabSpec("ai", "AI", iconRes = R.drawable.ic_fn_ai)
        private val MID_TABS = listOf(
            NavTabSpec("xform", "Transform", textIcon = "Tt"),
            NavTabSpec("macro", "Macros", textIcon = "●"), // ●
            NavTabSpec("sticker", "Stickers", iconRes = R.drawable.ic_fn_sticker),
            NavTabSpec("voice", "Voice", iconRes = R.drawable.ic_fn_mic),
            NavTabSpec("sign", "Sign", iconRes = R.drawable.ic_fn_pen),
            NavTabSpec("pwgen", "Generator", textIcon = "ID"),
            NavTabSpec("define", "Dictionary", iconRes = R.drawable.ic_fn_book),
        )
        /** Jotpad: "save as note" capture. Eligible on every layout (like Emoji it is NOT in [DEFAULT_FIXED_TABS],
         *  so nobody's `hfixed` bar changes), and hidden from the nav when the Trackpad Row has its own "jot" icon. */
        private val JOT_TAB = NavTabSpec("jot", "Jot", iconRes = R.drawable.ic_fn_jot)
        /** Fn keys (F1 to F12, Esc, Tab, Home, End, PgUp, PgDn). Optional in portrait: it is NOT in the portrait nav lists; it
         *  opens from the Trackpad Row's "Fn" chip. The landscape board has no Fn button (its strip keeps its three-button
         *  default, [LandportQuickRow.NOT_ON_THIS_BOARD]), so its column lists the tab instead ([allTabs]). */
        private val FN_TAB = NavTabSpec("fn", "Fn", textIcon = "Fn")
        private val RECOVER_TAB = NavTabSpec("recover", "Recovery", textIcon = "Rec")
        private val FLOAT_TAB = NavTabSpec("float", "Float", textIcon = "Flt")
        /** item5-x4 — the ONE deliberate departure from this catalogue's
         *  "mirrors buildClipboard()'s NAV_TABS exactly" rule: keyboard.html
         *  has no vernacular-viewer tab at all to mirror (see that gap's own
         *  spec — "keyboard.html has the same hole"), so there is nothing to
         *  stay pixel-parity with here. A text glyph (✱, the same mark the
         *  etched spacebar status glyph uses — item5-e) rather than a new
         *  icon asset. */
        private val VERNACULAR_TAB = NavTabSpec("vernacular", "Vernacular", textIcon = "✱")

        /** Every tab this panel has a nav entry for, whatever the layout, the Trackpad Row or the
         *  capabilities currently hide it from the nav — [specFor]'s lookup table. */
        private val ALL_SPECS: List<NavTabSpec> =
            BASE_TABS + AI_TAB + MID_TABS + JOT_TAB + FN_TAB + RECOVER_TAB + FLOAT_TAB + VERNACULAR_TAB

        private fun specFor(id: String): NavTabSpec? = ALL_SPECS.firstOrNull { it.id == id } ?: extSpecs().firstOrNull { it.id == id }

        // Extensions: enabled `toolsTab` contributions, appended AFTER the built-ins. Cached per registry generation, so with no
        // extension installed this is one shared empty list and the nav code allocates nothing for them.
        private var extGen = -1
        private var extCache: List<NavTabSpec> = emptyList()
        private fun extSpecs(): List<NavTabSpec> {
            if (Containment.isDisabled(Containment.Feature.EXTENSION_TAB)) return emptyList()
            return Containment.guard(Containment.Feature.EXTENSION_TAB, emptyList()) {
                val g = ExtensionRegistry.generation
                if (g != extGen) {
                    extCache = ExtensionRegistry.toolsTabs().map { NavTabSpec(it.navId, it.tab.title, textIcon = it.tab.icon) }
                    extGen = g
                }
                extCache
            }
        }

        /**
         * Tab ids that are a sub-view of another tab and never have a nav entry of their own:
         * `child -> the tab whose entry stands for it`. The Sticker editor is opened from, and
         * returns to, the Stickers tab; while it is up the panel is "on" Stickers as far as "which
         * tab does More options come back to" and "is this tab in my nav" are concerned.
         */
        internal val SUB_TABS: Map<String, String> = mapOf(ToolsTabStickerEditor.ID to ToolsTabStickers.ID)

        /** `CFG.navFixedTabs`'s own fallback list (HorizKeebService.kt-
         *  adjacent JS ~11622-11623) — used for the `hfixed` layout when the
         *  host hasn't pushed an explicit user pick via [setNav].
         *
         *  item9-b: unified with SettingsActivity's navTabsPicker default,
         *  KbConfig/HorizKeebService's CFG.navFixedTabs fallback, and the JS
         *  literal at keyboard.html:11623 -- all four had drifted to
         *  different 7-tab sets, and KbConfig/HorizKeebService's version
         *  (the one actually pushed into CFG) never included 'define' at
         *  all, making the Dictionary tab unreachable from a default
         *  install's bottom bar. */
        val DEFAULT_FIXED_TABS: List<String> =
            listOf("clip", "gif", "sym", "ai", "sticker", "voice", "define")

        /** Android's accessibility minimum / this task's own "≥48dp hit
         *  targets" floor — used only to WARN-never-shrink the drawn nav
         *  bar below it in [onMeasure]; the CSS-derived sizes
         *  ([ToolsNavLayout.BAR_H] etc.) are already comfortably above this
         *  on every phone width the keyboard ships on, same footnote as
         *  [NativeFunctionRow.MIN_ROW_H_DP]. */
        private const val MIN_TARGET_DP = 48f

        /** The least a finger's target for Back is on the landscape board, dp (see [setLandscape]). */
        const val MIN_BACK_HIT_DP = 44f

        // ── colours (from keyboard.html's CSS custom properties + literal
        // rgba()s in the .cpclip-nav block, ~1461-1577) ────────────────────
        // internal, not private: NativeToolsPanelOffListActiveTabTest pins
        // drawTab's colour choice against these directly (its own class doc
        // explains why) rather than rasterising a bitmap and hunting pixels.
        internal const val COLOR_TAB_DEFAULT = 0xFFF3F3F5.toInt() // .cpclip-navtab{color:#f3f3f5}
        internal val COLOR_DIM = Color.parseColor("#8E89A8")       // --dim
        private val COLOR_SEAM = Color.argb(41, 255, 255, 255)    // rgba(255,255,255,.16) — .cpclip-navtab::before
        private val COLOR_BORDER = Color.argb(26, 255, 255, 255)  // rgba(255,255,255,.10) — .cpclip-nav border
        private val COLOR_REC_DOT = Color.parseColor("#FF6B6B")   // .rec-live dot
    }

    // ── geometry (design units + scale, pushed by the host) ──────────────
    private var kbw = PortraitLayout.KBW
    private var kbh = 0
    private var scale = 1f

    // ── nav prefs (pushed by the host) ────────────────────────────────────
    /** The user's pick (`CFG.navBarLayout`) — what decides WHICH tabs are listed ([visibleTabs]). */
    private var navLayout = "hfixed"
    /** The nav SHAPE actually drawn and hit-tested. The user's pick, except on the landscape
     *  board, where it is always the side column ("vscroll") — see [setLandscape]. */
    private val navShape: String get() = if (landscape) "vscroll" else navLayout
    /** `true` while this panel covers the landscape board — see [setLandscape]. */
    private var landscape = false
    /** The column has to be scrolled so the open tab shows — set whenever the tab or the board
     *  changes under it, honoured by the next [drawNav] (the geometry is known there), and spent
     *  by it, so a drag of the user's own is never undone. */
    private var revealPending = false
    private var navLabelMode = "both"
    private var fixedTabsPref: List<String> = DEFAULT_FIXED_TABS
    /** Tab ids ALSO reachable via a one-tap Trackpad Row shortcut (Settings
     *  ▸ Trackpad Row — see [setRowShortcutTabs]'s own doc). Excluded from
     *  [allTabs] so they don't clutter this panel's own nav too. */
    private var rowShortcutTabs: Set<String> = emptySet()
    /** A catalogue tab the panel was opened on although its nav does not list it (a deep link —
     *  the Macros badge, the Float long-press — to a tab the user's `hfixed` pick leaves out, or
     *  that a Private Mode / capability gate drops). It is appended to the nav for as long as the
     *  panel stays open, so the panel never sits on a tab its own nav has no entry for; cleared by
     *  [close]. See [open]. */
    private var pinnedTabId: String? = null
    /** How far the `hscroll`/`vscroll` tab strip is currently scrolled, in
     *  DESIGN UNITS along that layout's scroll axis (never negative, never
     *  past [ToolsNavLayout.maxScroll] — see [onTouchEvent]'s drag handling
     *  and [drawNav]'s own clamp). Always 0 for `hfixed`, which never scrolls. */
    private var navScrollOffset = 0f
    /** [navScrollOffset]'s value at the start of the CURRENT drag — lets a
     *  fresh [MotionEvent.ACTION_DOWN] continue scrolling from wherever a
     *  previous gesture left off, rather than snapping back to 0. */
    private var scrollStartOffset = 0f

    /** Release velocity + coast for the `hscroll`/`vscroll` tab strip (round 21 / item B): a flick
     *  along the strip keeps it scrolling, stopping at its ends. */
    private val navFling = FlingScroller(this) { if (scale > 0f) 1f / scale else 1f }
    /** A touch whose DOWN caught the strip mid-roll: it only stops the strip, never picks a tab. */
    private var navCaught = false
    /** The current touch has dragged the strip (past the tap slop). */
    private var navDragged = false
    /** Test seam: the strip's coast (clock/frame hooks). */
    internal val navFlingForTest: FlingScroller get() = navFling

    // ── theme (pushed by the host) ────────────────────────────────────────
    private var theme = SkinTheme()

    /** Ambient "still recording" signal on the Macros nav tab — mirrors
     *  `.cpclip-navtab.rec-live` (CSS ~1494-1501). Purely cosmetic; the
     *  actual recording state lives wherever a later wave's Macros tab
     *  keeps it — this is just told to draw the dot. */
    var macroRecording: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** Fired after [close] runs (nav Back tap or a direct call) — mirrors
     *  `hideClipboard()`'s callers expecting the panel to then actually
     *  disappear from the host's own view tree / restore focus. */
    var onClosed: (() -> Unit)? = null

    /** Fired every time [currentTabId] changes — from [open], a nav-bar tap,
     *  or [ToolsTabEnv.switchTab] — with the new tab's id, so a host that
     *  wants "reopen whichever tab was last open" for its own `"tools"`
     *  token (mirrors `keyboard.html`'s `panelTab` default-to-last-tab
     *  behaviour) can track it without this class exposing [currentTabId]
     *  itself as a public var. [isNavSuppressed] is already up to date when
     *  this fires: a host that remembers "the last More-options tab" should
     *  skip the tabs opened without a nav (a Trackpad Row shortcut's own
     *  tab is not where More options belongs). */
    var onTabChanged: ((String) -> Unit)? = null

    /** The id of the tab currently shown in the body rect (`"clip"` before
     *  the first [open]). Read-only — change it via [open]/[ToolsTabEnv.switchTab]. */
    val currentTab: String get() = currentTabId

    private var currentTabId: String = "clip"
    private var currentTabView: View? = null

    /** `true` while this panel's own nav bar (Back pill + tab icons) is
     *  suppressed — the body gets the panel's FULL `(0,0,kbw,kbh)` instead of
     *  [ToolsNavLayout.bodyBounds], nothing is drawn by [drawNav], and no
     *  Back/tab region is hit-testable or exposed to accessibility. Set via
     *  [open]'s own `suppressNav` param — see that doc for when a host uses
     *  this (opening from the Trackpad Row rather than this panel's own
     *  nav). [kbh] itself is expected to already be the REDUCED height the
     *  host leaves this panel (not the full keyboard height) when suppressed
     *  — this class has no opinion on where the reclaimed space goes. */
    private var navSuppressed = false

    /** `true` exactly while this panel is the visible surface — mirrors
     *  `.cpclip.show` (`clipPanelEl.classList.contains('show')`). */
    val isOpen: Boolean get() = visibility == VISIBLE

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d

    // ── paints ─────────────────────────────────────────────────────────
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val seamPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val textIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val iconCache = HashMap<Int, android.graphics.drawable.Drawable?>()

    // ── touch ──────────────────────────────────────────────────────────
    private var trackingPointerId = -1
    private var downX = 0f
    private var downY = 0f
    private var downHit: Hit? = null

    private sealed class Hit {
        object Back : Hit()
        data class Tab(val id: String) : Hit()
    }

    init {
        isClickable = true
        isFocusable = false
        contentDescription = "Clackpad tools panel"
        setWillNotDraw(false)
        visibility = GONE
        switchTabInternal(currentTabId)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Host API
    // ─────────────────────────────────────────────────────────────────────

    /** Open the panel on tab [tab] (any id — one with no registered
     *  [ToolsTabFactory] shows the "coming soon" placeholder). Mirrors
     *  `panelTab=<tab>; showClipboard();` — every one of `keyboard.html`'s
     *  `showXxx()` entry points (`showSymbols`, `showStickers`, `showSign`,
     *  ...) is exactly that pattern.
     *
     *  [suppressNav] hides this panel's own nav bar entirely (no Back pill,
     *  no tab icons — see [navSuppressed]'s own doc) and gives the body the
     *  panel's full bounds. Reported: opening a tab from its Trackpad Row
     *  shortcut shouldn't also show this panel's OWN nav chrome underneath
     *  it — the row itself (which the host keeps visible, repositioned to
     *  the keyboard's top edge) is the only navigation the user needs in
     *  that case, and re-tapping the same row icon is how the host closes
     *  it again (there is deliberately no Back pill to do it with here).
     *  Default `false` so every existing call site (this panel's own
     *  nav-tap handling in [onTouchEvent], the accessibility provider, and
     *  every host `"tools"`-token open) keeps the full nav, unchanged.
     *
     *  [pinInNav] is for the host's explicit request for THIS tab (a deep link: the Macros badge, the
     *  Float long-press): if the nav has no entry for [tab] — the user's `hfixed` pick leaves it out,
     *  a Private Mode / capability gate drops it — one is added for as long as the panel stays open
     *  ([pinnedTabId]), so the panel never sits on a tab its own nav has no entry for. A nav-bar tap
     *  never needs it (it can only name a listed tab); [HorizKeebService.openToolsTab] sets it. */
    fun open(tab: String, suppressNav: Boolean = false, pinInNav: Boolean = false) {
        navSuppressed = suppressNav
        // Extensions: one stat of the snapshot file when the panel opens, never on the typing path.
        Containment.guard(Containment.Feature.EXTENSION_TAB, Unit) {
            ExtensionRegistry.attach(context.filesDir)
            ExtensionRegistry.refreshIfChanged()
        }
        if (pinInNav && !suppressNav && !listedInNav(tab) && specFor(tab) != null) pinnedTabId = tab
        revealPending = landscape
        switchTabInternal(tab)
        if (visibility != VISIBLE) visibility = VISIBLE
        requestLayout()
        invalidate()
    }

    /** Hide the panel and fire [onClosed]. Mirrors `hideClipboard()` (the
     *  Back-pill tap target) — this class doesn't reset per-tab ephemeral
     *  state itself (that's each tab View's own `onDetachedFromWindow`
     *  concern), matching how `hideClipboard()`'s own state resets
     *  (`revealedClipIds`, `clipSearchQuery`, ...) live beside it rather
     *  than inside a shared "panel closed" primitive. */
    fun close() {
        if (visibility == GONE) return
        pinnedTabId = null
        visibility = GONE
        onClosed?.invoke()
    }

    /**
     * Push this frame's geometry: [kbw] design-unit width (default
     * [PortraitLayout.KBW]=1637, same canvas as everything else — a
     * landscape/landport host would pass its own `LAND_KBW` here exactly
     * like `sizeClipPanel()`'s `landPortActive?LAND_KBW:KBW` branch),
     * [kbh] design-unit height (the live keyboard height — mirrors
     * `sizeClipPanel()` re-validating against the REAL current host height
     * on every open/rebuild, never a stale cached value), and [scale]
     * (`= view width px / kbw`).
     */
    fun setGeometry(kbw: Int = PortraitLayout.KBW, kbh: Int, scale: Float) {
        this.kbw = kbw
        this.kbh = kbh
        this.scale = scale
        requestLayout()
        invalidate()
    }

    /**
     * The landscape board is only ~127 dp tall (a 2688 x 1216 phone), and the bottom bar the
     * portrait layouts use ([ToolsNavLayout.BAR_H], 214 design units — 60 dp at that board's scale)
     * would leave ~67 dp for the tab itself: the Clipboard cards, the AI cards and the emoji grid
     * were cut off, and the Voice caption overprinted its own mic. So on that board the nav is the
     * side column ("vscroll": Back pinned at its foot, the tabs scrolling above it) whatever
     * `nav_bar_layout` says, which hands the tab the board's full height, and tabs see
     * `env.navLayout == "vscroll"`, so they lay themselves out for it exactly as they do for a
     * portrait user who chose that column.
     *
     * The column is the ONLY way between tabs on that board: the quick strip is part of the
     * console the panel covers, so unlike portrait's row (which stays visible above the panel) it
     * cannot serve as the switcher. It therefore lists every eligible tab — neither `hfixed`'s
     * chosen seven nor the tabs the Trackpad Row also reaches are dropped — scrolls the open one
     * into view, shows a scroll bar, and gives Back a touch target of at least
     * [MIN_BACK_HIT_DP]. The host calls this with `isLandscape()` whenever it pushes the
     * geometry.
     */
    fun setLandscape(on: Boolean) {
        if (landscape == on) return
        landscape = on
        navFling.stop()
        navScrollOffset = 0f
        scrollStartOffset = 0f
        revealPending = on
        requestLayout()
        invalidate()
    }

    /** Push the nav bar's shape: [layout] one of `"hfixed"|"hscroll"|
     *  "vscroll"` (`CFG.navBarLayout`), [labelMode] one of `"both"|"icon"|
     *  "text"` (`CFG.navLabelMode`), and [fixedTabs] the user's chosen 7
     *  tabs for `hfixed` (`CFG.navFixedTabs`) — ignored for the other two
     *  layouts, which always show every available tab (mirrors
     *  `buildClipboard()`'s own `navLayout==='hfixed' ? chosen : NAV_TABS`
     *  branch). An empty [fixedTabs] falls back to [DEFAULT_FIXED_TABS],
     *  same as the JS. */
    fun setNav(layout: String, labelMode: String, fixedTabs: List<String>) {
        // A layout switch starts the scroll strip/column fresh — carrying
        // over a leftover offset from a previous hscroll/vscroll session
        // would open mid-scroll with no tab visibly active, which reads as
        // broken rather than merely unscrolled.
        if (layout != navLayout) { navFling.stop(); navScrollOffset = 0f; scrollStartOffset = 0f }
        navLayout = layout
        navLabelMode = labelMode
        fixedTabsPref = fixedTabs
        requestLayout()
        invalidate()
    }

    /** Push the set of tab ids ALSO reachable via a one-tap Trackpad Row
     *  shortcut (Settings ▸ Trackpad Row — [ToolsTabs.tabForToken]; a tab
     *  with its own dedicated row icon has no business cluttering this
     *  panel's OWN nav too, on any layout). Pushed by
     *  [HorizKeebService.pushToolsNav], right beside [setNav] and on the
     *  same per-field-focus cadence — the row is just as live-editable in
     *  Settings as `nav_bar_layout`/`nav_label_mode` are. Portrait only: on
     *  the landscape board the row's buttons are under this panel, so every
     *  tab stays in the column ([setLandscape]). */
    fun setRowShortcutTabs(tabIds: Set<String>) {
        if (rowShortcutTabs == tabIds) return
        rowShortcutTabs = tabIds
        requestLayout()
        invalidate()
    }

    /** Push the active skin — only [SkinTheme.glowColor] (`--v`) is
     *  consulted here, for the Back pill fill and the active tab's tint. */
    fun setTheme(theme: SkinTheme) {
        this.theme = theme
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Tab catalogue (mirrors buildClipboard()'s NAV_TABS gating exactly)
    // ─────────────────────────────────────────────────────────────────────

    /** Every tab currently ELIGIBLE to appear, in `keyboard.html`'s own
     *  construction order — before `hfixed`'s user-picked subsetting.
     *  Mirrors HorizKeebService.kt-adjacent JS ~11560-11575.
     *
     *  Reported: "Clipboard and emojis don't need to be inside as they are
     *  already directly accessible from the trackpad row... applies for any
     *  option accessible from the trackpad row." A tab in [rowShortcutTabs]
     *  is excluded here — not only filtered out of `hfixed`'s chosen 7 after
     *  the fact — so `hscroll`/`vscroll` (which otherwise show every eligible
     *  tab) never offer it either, and no caller of [allTabs] needs its own
     *  copy of this rule — except on the landscape board, whose column lists
     *  them all (see [setLandscape]). */
    private fun allTabs(caps: ToolsCapabilities): List<NavTabSpec> {
        val out = ArrayList<NavTabSpec>(BASE_TABS.size + MID_TABS.size + 5)
        out += BASE_TABS
        if (!caps.privateMode) out += AI_TAB   // P2.1 — AI dropped entirely in Private Mode
        out += MID_TABS
        out += JOT_TAB
        // The landscape strip has no Fn button, so without this the Fn tab could not be reached on that board at all.
        if (landscape) out += FN_TAB
        if (caps.canRecover) out += RECOVER_TAB
        if (caps.canFloat) out += FLOAT_TAB
        // One-handed is deliberately not offered here (reported: "one-handed
        // mode config should not be there at all"); it stays reachable from
        // a Trackpad Row "hand" icon and Settings.
        out += VERNACULAR_TAB
        out += extSpecs()
        // The landscape board's quick strip sits in the console the panel now covers, so a tab
        // with a button there is NOT one tap away from inside the panel: the column lists it.
        return if (landscape) out else out.filter { it.id !in rowShortcutTabs }
    }

    /** The tabs actually drawn in the nav bar right now, in draw order —
     *  `hfixed` subsets to [fixedTabsPref] (falling back to
     *  [DEFAULT_FIXED_TABS] when empty, exactly like the JS), `hscroll`/
     *  `vscroll` show [allTabs] in full, and so does the landscape column. */
    private fun visibleTabs(): List<NavTabSpec> {
        val listed = listedTabs()
        val pinned = pinnedTabId?.let { id -> if (listed.any { it.id == id }) null else specFor(id) }
        return if (pinned == null) listed else listed + pinned
    }

    /** [visibleTabs] before a [pinnedTabId] is appended: what the nav lists by its own rules. */
    private fun listedTabs(): List<NavTabSpec> {
        val caps = host.capabilities
        val eligible = allTabs(caps)
        // hfixed's seven are a bottom bar's capacity; the landscape column scrolls, and is the
        // only way between tabs there, so it lists every eligible one whatever the pick.
        if (navLayout != "hfixed" || landscape) return eligible
        val byId = eligible.associateBy { it.id }
        val chosen = fixedTabsPref.ifEmpty { DEFAULT_FIXED_TABS }
        val picked = chosen.mapNotNull { byId[it] }
        // A user-installed extension tab is always reachable: it follows the user's pick on the bar.
        val ext = extSpecs()
        return if (ext.isEmpty()) picked else picked + ext
    }

    private fun listedInNav(id: String): Boolean = listedTabs().any { it.id == id }

    // ─────────────────────────────────────────────────────────────────────
    // Which tab may the panel open on (the host asks; see HorizKeebService.openToolsTab)
    // ─────────────────────────────────────────────────────────────────────

    /** Ids of the tabs the nav lists right now, in drawn order (left to right, or top to bottom
     *  in the column) — what the user can see and tap, after the layout's own pick, the Trackpad
     *  Row dedup, the capability gates and the landscape column's list-everything rule. */
    fun navTabIds(): List<String> = visibleTabs().map { it.id }

    /** `true` if tab [id] — or the tab it is a sub-view of ([SUB_TABS]) — has an entry in the nav
     *  right now. A tab for which this is `false` has nothing highlighted when it is open. */
    fun isInNav(id: String): Boolean = (SUB_TABS[id] ?: id) in navTabIds()

    /** `true` if opening [id] WITH the nav leaves the panel on a tab the nav lists: it is listed,
     *  or [open] can add it ([pinnedTabId]) because the catalogue has an entry for it. */
    fun canShowWithNav(id: String): Boolean = isInNav(id) || specFor(id) != null

    /** `true` if the user's Trackpad Row gives tab [id] its own one-tap shortcut. */
    fun hasRowShortcut(id: String): Boolean = id in rowShortcutTabs

    /**
     * The tab the panel opens on when nothing better is known: the FIRST tab of the nav as drawn
     * (leftmost on a bottom bar, topmost in the column). On `hfixed` that is the user's own first
     * pick (the tab they put at the head of the bar); on the other layouts it is the catalogue's
     * first tab the Trackpad Row doesn't already reach — Clipboard, then Emoji, then GIFs, ... —
     * so with Clipboard and Emoji on the row (the default row has both), GIFs.
     *
     * Falls back to the first tab the catalogue makes eligible, ignoring the `hfixed` pick, when
     * the nav lists nothing at all (a pick made entirely of tabs the capabilities drop).
     */
    fun firstNavTab(): String =
        listedTabs().firstOrNull()?.id
            ?: allTabs(host.capabilities).firstOrNull()?.id
            ?: BASE_TABS.first().id

    /**
     * "More options": the tab [wanted] (the one used last — a sub-view counts as the tab it
     * belongs to), but ONLY if the nav lists it right now; otherwise [firstNavTab]. [wanted] =
     * `null` means "nothing remembered", for which the default is Clipboard — `keyboard.html`'s own
     * `panelTab` default — again only if the nav lists it. This is what keeps More options from
     * opening on Clipboard when the Trackpad Row already has a Clipboard button and so the nav has
     * no Clipboard entry.
     */
    fun resolveNavTab(wanted: String?): String {
        val tab = SUB_TABS[wanted ?: ""] ?: wanted ?: ToolsTabClip.ID
        return if (tab in navTabIds()) tab else firstNavTab()
    }

    /** `true` while the nav bar is suppressed (the panel was opened from a Trackpad Row shortcut). */
    val isNavSuppressed: Boolean get() = navSuppressed

    // ─────────────────────────────────────────────────────────────────────
    // Current tab lifecycle
    // ─────────────────────────────────────────────────────────────────────

    private fun switchTabInternal(id: String) {
        currentTabId = id
        currentTabView?.let { removeView(it) }
        val factory = registry[id]
        // An extension's tab is optional: a throw while finding or building it leaves the "coming soon" placeholder, not a dead keyboard.
        val extView: View? = if (factory == null && id.startsWith(ExtensionRegistry.NAV_PREFIX))
            Containment.guard(Containment.Feature.EXTENSION_TAB, null as View?) {
                ExtensionRegistry.tab(id)?.let { ExtensionToolsTabView(context, host, TabEnv(), it) }
            } else null
        val view = (extView ?: factory?.create(context, host, TabEnv()))
            ?: emptyMessageView("Coming to the native keyboard soon")
        currentTabView = view
        // drawChild clips each child itself; only a bleeding tab needs the
        // framework's own clip-to-bounds off.
        clipChildren = view !is ToolsTabBottomBleed
        addView(view)
        onTabChanged?.invoke(id)
    }

    private fun emptyMessageView(message: String): View = object : View(context) {
        init { contentDescription = message }
        override fun onDraw(canvas: Canvas) {
            // .cpclip-empty (CSS ~1576-1577): centred, dim, 36-unit text,
            // 40/70-unit vertical/horizontal padding, wraps.
            val padH = 70f * scale
            val padV = 40f * scale
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_DIM
                textSize = 36f * scale
            }
            val availW = (width - 2 * padH).coerceAtLeast(1f).roundToInt()
            val layout = StaticLayout.Builder
                .obtain(message, 0, message.length, tp, availW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.42f) // line-height:1.42 (CSS ~1577)
                .build()
            val top = ((height - 2 * padV - layout.height) / 2f).coerceAtLeast(padV)
            canvas.save()
            canvas.translate(padH, top)
            layout.draw(canvas)
            canvas.restore()
        }
    }

    private inner class TabEnv : ToolsTabEnv {
        override val host: ToolsHost get() = this@NativeToolsPanel.host
        override val theme: SkinTheme get() = this@NativeToolsPanel.theme
        override val scale: Float get() = this@NativeToolsPanel.scale
        override fun closePanel() = close()
        /** Stays in the mode the panel is in (a tab reached from a Trackpad Row shortcut keeps its
         *  nav-less body and the row on top — it never grows a nav of its own mid-flight), and never
         *  strands the panel on a tab its nav doesn't list: with the nav up, a target it has no
         *  entry for (Clipboard from the generator's close button, when the row already has
         *  Clipboard) becomes [resolveNavTab]'s pick. The current tab is always allowed — a tab
         *  rebuilding itself, as One-handed does. */
        override fun switchTab(id: String) {
            val ok = navSuppressed || id == currentTabId || isInNav(id)
            open(if (ok) id else resolveNavTab(id), navSuppressed)
        }
        override val navLayout: String get() = if (navSuppressed) NAV_NONE else this@NativeToolsPanel.navShape
    }

    // ─────────────────────────────────────────────────────────────────────
    // ToolsHostCallbacks — forward to the current tab if it implements it
    // (class doc's "the panel implements ToolsHostCallbacks and forwards to
    // the current tab" contract). A push for a tab that isn't current is
    // dropped, never queued — see [ToolsHostCallbacks]'s own WIRING note.
    // ─────────────────────────────────────────────────────────────────────

    private inline fun forward(body: ToolsHostCallbacks.() -> Unit) {
        (currentTabView as? ToolsHostCallbacks)?.body()
    }

    override fun onGifSearchResults(json: String) = forward { onGifSearchResults(json) }
    override fun onGifSearchError(message: String) = forward { onGifSearchError(message) }
    override fun onAiSupport(available: Boolean) = forward { onAiSupport(available) }
    override fun onAiRewrite(text: String) = forward { onAiRewrite(text) }
    override fun onAiError(message: String) = forward { onAiError(message) }
    override fun onAiComplete(json: String) = forward { onAiComplete(json) }
    override fun onInkResult(text: String) = forward { onInkResult(text) }
    override fun onInkError(reason: String) = forward { onInkError(reason) }
    override fun onVoiceState(state: String) = forward { onVoiceState(state) }
    override fun onVoicePartial(text: String) = forward { onVoicePartial(text) }
    override fun onVoiceRms(value: Float) = forward { onVoiceRms(value) }

    // ─────────────────────────────────────────────────────────────────────
    // Measurement + layout
    // ─────────────────────────────────────────────────────────────────────

    /** The body rect the current tab's own content gets, design units —
     *  [ToolsNavLayout.bodyBounds] normally, or the panel's FULL bounds
     *  while [navSuppressed] (nothing reserved for a nav bar that isn't
     *  being drawn). */
    private fun bodyBounds(): ToolsNavLayout.NavRect =
        if (navSuppressed) ToolsNavLayout.NavRect(0f, 0f, kbw.toFloat(), kbh.toFloat())
        else ToolsNavLayout.bodyBounds(kbw, kbh, navShape)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = maxOf((kbh * scale).roundToInt(), dp(MIN_TARGET_DP).roundToInt())
        setMeasuredDimension(w, h)
        currentTabView?.let { child ->
            val body = bodyBounds()
            child.measure(
                MeasureSpec.makeMeasureSpec((body.w * scale).roundToInt().coerceAtLeast(0), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((body.h * scale).roundToInt().coerceAtLeast(0), MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        currentTabView?.let { child ->
            val body = bodyBounds()
            val x = (body.x * scale).roundToInt()
            val y = (body.y * scale).roundToInt()
            child.layout(x, y, x + (body.w * scale).roundToInt(), y + (body.h * scale).roundToInt())
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    /** Design-unit [ToolsNavLayout.NavRect] → already-scaled px [RectF]. */
    private fun ToolsNavLayout.NavRect.px(): RectF =
        RectF(x * scale, y * scale, right * scale, bottom * scale)

    override fun onDraw(canvas: Canvas) {
        // Whole panel: pure black (.cpclip{background:#000}).
        canvas.drawColor(Color.BLACK)
        if (!navSuppressed) drawNav(canvas)
    }

    /** Clips every child to its own bounds — plus, for a
     *  [ToolsTabBottomBleed] tab, [bottomBleedPx] below them. */
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        canvas.save()
        canvas.clipRect(child.left.toFloat(), child.top.toFloat(), child.right.toFloat(), child.bottom + bottomBleedPx(child))
        val more = super.drawChild(canvas, child, drawingTime)
        canvas.restore()
        return more
    }

    private fun bottomBleedPx(child: View): Float {
        if (navSuppressed || navShape == "vscroll") return 0f
        val du = (child as? ToolsTabBottomBleed)?.bottomBleedDu ?: return 0f
        return du.coerceIn(0f, ToolsNavLayout.BACK_MARGIN_TOP) * scale
    }

    /** Back's touch target in design units — [MIN_BACK_HIT_DP] on the landscape board, none elsewhere. */
    private fun minBackHitDu(): Float = if (landscape && scale > 0f) dp(MIN_BACK_HIT_DP) / scale else 0f

    private fun navMaxScroll(tabCount: Int): Float =
        ToolsNavLayout.maxScroll(kbw, kbh, navShape, tabCount, minBackHitDu())

    private fun backHitPx(): RectF = ToolsNavLayout.backHitRect(kbw, kbh, navShape, minBackHitDu()).px()

    /** The `vscroll` list's bottom edge, px — where tabs are clipped, and Back's target begins. */
    private fun listBottomPx(): Float = ToolsNavLayout.listBottom(kbw, kbh, navShape, minBackHitDu()) * scale

    /** Honours [revealPending]: scrolls the landscape column so the open tab shows, once. Called
     *  wherever the offset is read (draw, touch, accessibility), so the column is where a screen
     *  reader or a finger will find it whether or not a frame has been drawn since the tab opened. */
    private fun settleReveal() {
        if (!revealPending || scale <= 0f || kbh <= 0) return
        revealPending = false
        if (navShape != "vscroll" || navSuppressed) return
        val ids = visibleTabs().map { it.id }
        val at = ids.indexOf(currentTabId)
        if (at >= 0) navScrollOffset = scrollToReveal(at, ids.size)
    }

    /** The [navScrollOffset] that brings tab [index] fully into the column, moving it the least. */
    private fun scrollToReveal(index: Int, tabCount: Int): Float {
        val max = navMaxScroll(tabCount)
        val top = index * ToolsNavLayout.VSCROLL_TAB_H
        val bottom = top + ToolsNavLayout.VSCROLL_TAB_H
        val availH = listBottomPx() / scale
        var o = navScrollOffset.coerceIn(0f, max)
        if (top - o < 0f) o = top else if (bottom - o > availH) o = bottom - availH
        return o.coerceIn(0f, max)
    }

    private fun drawNav(canvas: Canvas) {
        val tabs = visibleTabs()
        val tabIds = tabs.map { it.id }
        val navPx = ToolsNavLayout.navBounds(kbw, kbh, navShape).px()
        val backPx = ToolsNavLayout.backRect(kbw, kbh, navShape).px()
        settleReveal()
        // Re-clamp every draw, not only in setNav/setRowShortcutTabs: the
        // visible tab COUNT can also shrink from a capabilities change
        // (Private Mode dropping AI, Pro lapsing on Recovery/Float, …) or
        // the Trackpad Row dedup above, any of which can leave a stale
        // offset pointing past the now-shorter strip's own end.
        navScrollOffset = navScrollOffset.coerceIn(0f, navMaxScroll(tabIds.size))
        val tabRectsPx = ToolsNavLayout.tabRects(kbw, kbh, navShape, tabIds, navScrollOffset).map { it.px() }

        // Nav border: top hairline (bottom-bar layouts) or right hairline (vscroll).
        borderPaint.color = COLOR_BORDER
        if (navShape == "vscroll") {
            canvas.drawRect(navPx.right - 1f * scale, navPx.top, navPx.right, navPx.bottom, borderPaint)
        } else {
            canvas.drawRect(navPx.left, navPx.top, navPx.right, navPx.top + 1f * scale, borderPaint)
        }

        // round-12/item3 — on-device/Figma feedback was that the divider
        // immediately after Back (the bottom-bar layouts used to draw one
        // there too: Back is a separate sibling, so even tab index 0 isn't
        // :first-child — see the CSS comment cited in ToolsNavLayout's own
        // doc) reads as visual clutter right beside a pill that's already
        // its own clearly-bounded shape. Deliberate departure from
        // `keyboard.html`'s own `.cpclip-navtab::before` — now suppressed
        // on EVERY layout, same as vscroll already did (there, Back lives
        // outside the scrollable list, so tab 0 was always genuinely
        // :first-child for an unrelated, structural reason — this just
        // makes every layout agree with that look).
        val suppressFirstSeam = true

        // vscroll's tab list is `.cpclip-navlist{flex:1;overflow-y:auto}` —
        // a SCROLLABLE column that stops above the pinned Back pill, so a
        // tab list too long to fit is clipped there in the real CSS rather
        // than drawn straight through/behind Back. Mirror that clip here
        // (rather than just drawing Back on top last, which would leave a
        // tab's tail visible in the gap above it) — bottom-bar layouts have
        // no such list/pill overlap to begin with, so they draw unclipped.
        if (navShape == "vscroll") {
            // `.cpclip-navlist{flex:1}` stops above Back's OWN top margin,
            // not at Back's box edge — i.e. the clip boundary is
            // `backPx.top - VSCROLL_BACK_MARGIN_V`, leaving a plain black
            // gap between a clipped tab and the pinned pill, exactly like
            // the CSS (verified against the Playwright reference render:
            // the real `.cpclip-navlist` shows no sliver of a clipped
            // label's text in that gap).
            canvas.save()
            canvas.clipRect(navPx.left, navPx.top, navPx.right, listBottomPx())
        }
        for ((i, r) in tabRectsPx.withIndex()) {
            if (i == 0 && suppressFirstSeam) continue
            drawSeam(canvas, r)
        }
        // item11 — currentTabId can name a tab with NO slot in this nav
        // layout's visible set at all: on the default `hfixed` 7-tab
        // layout, "emoji" is reachable only via the function-row shortcut
        // (BASE_TABS' own doc explains why it's deliberately excluded from
        // DEFAULT_FIXED_TABS), so opening it leaves every visible tab's
        // `active` check false. Without this guard that's indistinguishable
        // from the ordinary "ALL tabs resting" look every ACTUAL active tab
        // already produces for its non-active siblings — in particular the
        // first tab (Clipboard) then reads, at a glance, exactly like it's
        // still the selected one. Dim the whole row instead so "nothing
        // here is selected" is visibly its own state.
        val dimAll = currentTabId !in tabIds
        for ((i, spec) in tabs.withIndex()) {
            drawTab(canvas, spec, tabRectsPx.getOrNull(i) ?: continue, dimAll)
        }
        if (navShape == "vscroll") canvas.restore()
        if (landscape) drawScrollBar(canvas, navPx, tabIds.size)

        drawBack(canvas, backPx)
    }

    /** A thumb on the column's right edge while it has more tabs than fit: the column shows two
     *  tabs at a time on the landscape board, so without it nothing says there are more. */
    private fun drawScrollBar(canvas: Canvas, navPx: RectF, tabCount: Int) {
        val max = navMaxScroll(tabCount)
        if (max <= 0f) return
        val trackTop = navPx.top
        val trackH = listBottomPx() - trackTop
        if (trackH <= 0f) return
        val contentH = trackH + max * scale
        val thumbH = (trackH * trackH / contentH).coerceAtLeast(dp(12f)).coerceAtMost(trackH)
        val travel = trackH - thumbH
        val y = trackTop + (navScrollOffset.coerceIn(0f, max) / max) * travel
        val w = maxOf(dp(3f), 8f * scale)
        val right = navPx.right - 6f * scale
        fillPaint.color = Color.argb(150, Color.red(theme.glowColor), Color.green(theme.glowColor), Color.blue(theme.glowColor))
        canvas.drawRoundRect(RectF(right - w, y, right, y + thumbH), w / 2f, w / 2f, fillPaint)
    }

    private fun drawSeam(canvas: Canvas, r: RectF) {
        seamPaint.color = COLOR_SEAM
        if (navShape == "vscroll") {
            // Horizontal hairline at the tab's TOP edge, inset 24 units each side
            // (.cpclip-nav.vscroll .cpclip-navtab::before, CSS ~1567-1568).
            val inset = 24f * scale
            canvas.drawRect(r.left + inset, r.top - 1f * scale / 2f, r.right - inset, r.top + 1f * scale / 2f, seamPaint)
        } else {
            // Vertical hairline at the tab's LEFT edge, 63 units tall, centred (CSS ~1489-1490).
            val w = 3f * scale
            val h = 63f * scale
            val cy = r.centerY()
            canvas.drawRect(r.left - w / 2f, cy - h / 2f, r.left + w / 2f, cy + h / 2f, seamPaint)
        }
    }

    /**
     * The label-line Y that [drawTab] and [drawBack] BOTH draw their text
     * label centred at, for the row-based bottom-bar layouts (`hfixed`/
     * `hscroll`) — where a tab's rect and Back's rect share the exact same
     * [barCenterY] ([ToolsNavLayout.backRect]/[ToolsNavLayout.tabRects] both
     * derive their `y`/`h` from the one [ToolsNavLayout.navBounds] bar for
     * those two layouts).
     *
     * Before this existed, [drawTab] and [drawBack] each centred their OWN
     * icon+gap+label content block on [barCenterY] independently — fine on
     * its own, except the two blocks are different total heights (a tab's
     * icon(92)+gap(20)+label(40)=152 units vs. Back's icon(62)+gap(10)+
     * label(41)=113 units), so centring two different-height blocks on the
     * same point put the two labels on visibly different baselines (Back's
     * ~20 units higher) — e.g. "Back" sitting noticeably higher than
     * "Clipboard" right beside it in the same row.
     *
     * The fix: compute this once from the TAB's OWN content-box constants
     * (`iconBoxH`/`gap` below — [drawTab]'s own, CSS ~1481-1511) and have
     * BOTH functions draw their label there, each still centring its own
     * icon independently (unchanged) above whichever line ends up being
     * used. A content block of icon+gap+label centred on [barCenterY]
     * always puts that block's label centre at
     * `barCenterY + iconBoxH/2 + gap/2` regardless of the block's OWN label
     * height (the `±labelH/2` terms cancel out of that derivation) — which
     * is exactly why [drawTab] can switch to calling this with no visible
     * change to its own rendering, while [drawBack] (whose icon/gap are a
     * different size) visibly gains the ~20-unit correction.
     *
     * Returns [barCenterY] itself when `navLabelMode=="text"` (no icon
     * above the label at all — already bug-free, see the class doc).
     *
     * NOT valid for `vscroll`: its Back pill shares no centre-Y with a tab
     * rect in the first place ([ToolsNavLayout.backRect]'s vscroll branch
     * pins Back to the COLUMN's bottom, not to any tab's rect) — a Back
     * pill with no neighbouring tab in the same row has nothing to align
     * with, so callers gate this on `navShape != "vscroll"` and keep the
     * old self-centred math there, unchanged.
     */
    private fun rowLabelCenterY(barCenterY: Float): Float {
        if (navLabelMode == "text") return barCenterY
        val iconBoxH = 92f * scale // drawTab's own .cpnav-ic box height
        val gap = 20f * scale      // drawTab's own icon↔label gap
        return barCenterY + iconBoxH / 2f + gap / 2f
    }

    /** The colour [drawTab] paints tab [id]'s icon/label with — active
     *  (theme accent), resting ([COLOR_TAB_DEFAULT]), or, when [dimAll] (see
     *  [drawNav]'s own doc), the dimmed [COLOR_DIM] every resting tab uses
     *  instead while [currentTabId] points at an off-list tab. Pulled out of
     *  [drawTab] so [tabColorForTest] can reuse the exact same decision. */
    private fun tabColor(id: String, dimAll: Boolean): Int =
        if (id == currentTabId) theme.glowColor else if (dimAll) COLOR_DIM else COLOR_TAB_DEFAULT

    private fun drawTab(canvas: Canvas, spec: NavTabSpec, r: RectF, dimAll: Boolean) {
        val color = tabColor(spec.id, dimAll)

        // .cpnav-ic is a fixed 92-unit-tall box, vertically centred with the
        // label below it (gap 20 units) — CSS ~1481-1511.
        val iconBoxH = 92f * scale
        val gap = 20f * scale
        val labelH = if (navLabelMode == "icon") 0f else 40f * scale // ~34px text + a little leading
        val showIcon = navLabelMode != "text"
        val showLabel = navLabelMode != "icon"
        val contentH = (if (showIcon) iconBoxH else 0f) + (if (showIcon && showLabel) gap else 0f) + (if (showLabel) labelH else 0f)
        var cy = r.centerY() - contentH / 2f

        if (showIcon) {
            val iconCenterY = cy + iconBoxH / 2f
            when {
                spec.iconRes != null -> drawIconRes(canvas, spec.iconRes, r.centerX(), iconCenterY, 90f * scale, color)
                spec.symGrid -> drawSymGrid(canvas, r.centerX(), iconCenterY, color)
                spec.textIcon != null -> {
                    textIconPaint.color = color
                    textIconPaint.textSize = 38f * scale
                    drawCenteredBaseline(canvas, spec.textIcon, r.centerX(), iconCenterY, textIconPaint)
                }
            }
            if (spec.id == "macro" && macroRecording) drawRecDot(canvas, r.centerX() + 45f * scale, iconCenterY - 46f * scale)
            cy = iconCenterY + iconBoxH / 2f + gap
        }
        if (showLabel) {
            labelPaint.color = color
            labelPaint.textSize = 34f * scale
            // Row layouts: the shared label line (see [rowLabelCenterY] —
            // this is a no-op for drawTab's OWN rendering, by construction).
            // vscroll: unchanged self-centred math.
            val labelCenterY = if (navShape != "vscroll") rowLabelCenterY(r.centerY()) else cy + labelH / 2f
            drawCenteredBaseline(canvas, spec.label, r.centerX(), labelCenterY, labelPaint)
        }
    }

    /** `.cpnav-sym` (CSS ~1512-1513): a 2×2 grid of small glyphs standing
     *  in for the Symbols tab's HTML grid (`⊤ ♪ & %`, keyboard.html
     *  ~10016). */
    private fun drawSymGrid(canvas: Canvas, cx: Float, cy: Float, color: Int) {
        textIconPaint.color = color
        textIconPaint.textSize = 40f * scale
        val gx = 22f * scale
        val gy = 20f * scale
        val glyphs = arrayOf("⊤" to (-gx to -gy), "♪" to (gx to -gy), "&" to (-gx to gy), "%" to (gx to gy))
        for ((g, off) in glyphs) drawCenteredBaseline(canvas, g, cx + off.first, cy + off.second, textIconPaint)
    }

    private fun drawRecDot(canvas: Canvas, cx: Float, cy: Float) {
        fillPaint.color = COLOR_REC_DOT
        canvas.drawCircle(cx, cy, 8f * scale, fillPaint)
    }

    private fun drawBack(canvas: Canvas, r: RectF) {
        // .cpclip-done (CSS ~1526-1531): filled accent rounded rect, white
        // icon + label, 10-unit gap between them.
        fillPaint.color = theme.glowColor
        val radius = 24f * scale
        canvas.drawRoundRect(r, radius, radius, fillPaint)

        val showIcon = navLabelMode != "text"
        val showLabel = navLabelMode != "icon"
        val iconSize = 62f * scale
        val gap = 10f * scale
        val labelH = if (showLabel) 41f * scale else 0f
        val contentH = (if (showIcon) iconSize else 0f) + (if (showIcon && showLabel) gap else 0f) + labelH
        var y = r.centerY() - contentH / 2f
        if (showIcon) {
            drawIconRes(canvas, R.drawable.ic_tools_back, r.centerX(), y + iconSize / 2f, iconSize, Color.WHITE)
            y += iconSize + gap
        }
        if (showLabel) {
            labelPaint.color = Color.WHITE
            labelPaint.textSize = 34f * scale
            labelPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
            // Row layouts: the TAB's shared label line (see
            // [rowLabelCenterY]'s class doc for why this is the fix for
            // "Back" sitting higher than its neighbouring tab's label) —
            // Back's own icon above stays exactly where it was, untouched.
            // vscroll: unchanged self-centred math (out of this fix's
            // scope — Back has no neighbouring tab there to align with).
            val labelCenterY = if (navShape != "vscroll") rowLabelCenterY(r.centerY()) else y + labelH / 2f
            drawCenteredBaseline(canvas, "Back", r.centerX(), labelCenterY, labelPaint)
            labelPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
    }

    /** Test seam only — the exact Y [drawBack] centres the "Back" label on
     *  right now, for the CURRENT `navLayout`/`navLabelMode`/geometry. A
     *  geometry test asserts this equals [tabLabelCenterYForTest] for any
     *  visible tab in the row layouts — the whole point of [rowLabelCenterY]
     *  — without rasterising a bitmap and hunting for text pixels. Null for
     *  `vscroll` (out of this fix's scope, see [rowLabelCenterY]'s class
     *  doc) and when `navLabelMode=="icon"` (no label drawn at all). */
    internal fun backLabelCenterYForTest(): Float? {
        if (navShape == "vscroll" || navLabelMode == "icon") return null
        return rowLabelCenterY(ToolsNavLayout.backRect(kbw, kbh, navShape).px().centerY())
    }

    /** Test seam only — same as [backLabelCenterYForTest] for tab [id]'s own
     *  label. Null if [id] isn't currently visible, on top of the same
     *  `vscroll`/`navLabelMode=="icon"` exclusions. */
    internal fun tabLabelCenterYForTest(id: String): Float? {
        if (navShape == "vscroll" || navLabelMode == "icon") return null
        val ids = visibleTabs().map { it.id }
        val idx = ids.indexOf(id)
        if (idx < 0) return null
        // `vscroll` (the one layout a scroll offset would shift this rect's
        // Y on) is already excluded above, so this is a no-op today — kept
        // for consistency with every other tabRects call site, not because
        // the result would currently differ.
        val offset = navScrollOffset.coerceIn(0f, navMaxScroll(ids.size))
        val r = ToolsNavLayout.tabRects(kbw, kbh, navShape, ids, offset).getOrNull(idx)?.px() ?: return null
        return rowLabelCenterY(r.centerY())
    }

    /** Test seam only — the exact colour [drawTab] paints tab [id] with
     *  right now ([tabColor]'s own doc). Null if [id] isn't currently
     *  visible. Same "expose the computed value directly" technique as
     *  [backLabelCenterYForTest]/[tabLabelCenterYForTest] — pins
     *  [NativeToolsPanelOffListActiveTabTest]'s regression without
     *  rasterising a bitmap and sampling pixels. */
    internal fun tabColorForTest(id: String): Int? {
        val tabIds = visibleTabs().map { it.id }
        if (id !in tabIds) return null
        return tabColor(id, dimAll = currentTabId !in tabIds)
    }

    /** Test seam: the centre (px) of the Back button's touch box. */
    internal fun backCentrePxForTest(): android.graphics.PointF = backHitPx().let { android.graphics.PointF(it.centerX(), it.centerY()) }

    /** Test seam: the centre (px) of tab [id]'s slot at the current scroll, or null when it is not a visible tab. */
    internal fun tabCentrePxForTest(id: String): android.graphics.PointF? {
        val ids = visibleTabs().map { it.id }
        val i = ids.indexOf(id)
        if (i < 0) return null
        val offset = navScrollOffset.coerceIn(0f, navMaxScroll(ids.size))
        val r = ToolsNavLayout.tabRects(kbw, kbh, navShape, ids, offset).map { it.px() }[i]
        return android.graphics.PointF(r.centerX(), r.centerY())
    }

    /** Test seam: ids of the tabs in the strip, in order. */
    internal fun visibleTabIdsForTest(): List<String> = visibleTabs().map { it.id }

    /** Test seam only — the live [navScrollOffset], clamped exactly the way
     *  [drawNav]/[hitTest] already clamp it, so a test can assert a drag
     *  actually moved the strip without rasterising a bitmap and measuring
     *  where a tab's glyph landed. */
    internal fun navScrollOffsetForTest(): Float {
        settleReveal()
        return navScrollOffset.coerceIn(0f, navMaxScroll(visibleTabs().size))
    }

    /** Test seam only — whether the nav bar is currently suppressed (see
     *  [open]'s `suppressNav` param). */
    internal fun navSuppressedForTest(): Boolean = navSuppressed

    /** The nav shape actually in force — the user's pick, or the side column on the landscape board. */
    internal fun navShapeForTest(): String = navShape

    /** Test seam only — the current tab's own content rect, design units,
     *  exactly as [onMeasure]/[onLayout] compute it right now. */
    internal fun bodyBoundsForTest(): ToolsNavLayout.NavRect = bodyBounds()

    /** Test seam: px per design unit the panel (and every tab in it) is laid out at right now. */
    internal fun scaleForTest(): Float = scale

    private fun drawIconRes(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizePx: Float, color: Int) {
        val dw = iconCache.getOrPut(resId) { ContextCompat.getDrawable(context, resId) } ?: return
        val half = sizePx / 2f
        dw.setTint(color)
        dw.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
        dw.draw(canvas)
    }

    private fun drawCenteredBaseline(canvas: Canvas, text: String, cx: Float, cy: Float, p: Paint) {
        val fm = p.fontMetrics
        val y = cy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, cx, y, p)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch — tap Back to close, tap a tab to switch; on `hscroll`/`vscroll`,
    // drag along the strip's own axis to scroll it (reported: "the scroll
    // isn't working — neither horizontal nor vertical" — [ToolsNavLayout.
    // tabRects] always laid every tab out at its UNSCROLLED position, by
    // design, as an acceptable static render for the parity-render harness
    // (see that function's own prior doc), but nothing ever turned a real
    // drag into a live [navScrollOffset] change on-device). One tracked
    // pointer, same discipline as NativeFunctionRow: a move past the slop
    // cancels the TAP without firing it — a scroll drag and a tap are
    // mutually exclusive on release, same as any ordinary scrollable view.
    // ─────────────────────────────────────────────────────────────────────

    private fun hitTest(x: Float, y: Float): Hit? {
        if (navSuppressed) return null // nothing drawn here to hit
        settleReveal()
        val tabs = visibleTabs()
        val tabIds = tabs.map { it.id }
        if (backHitPx().contains(x, y)) return Hit.Back
        val offset = navScrollOffset.coerceIn(0f, navMaxScroll(tabIds.size))
        val tabRectsPx = ToolsNavLayout.tabRects(kbw, kbh, navShape, tabIds, offset).map { it.px() }
        for ((i, r) in tabRectsPx.withIndex()) {
            if (r.contains(x, y)) return Hit.Tab(tabIds[i])
        }
        return null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        navFling.track(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                // Catch a coast where it is: this touch stops the strip, it picks no tab (Back,
                // which is not part of the scrolling strip, leaves the coast alone and answers on
                // its first tap). A coast down to its last few dp counts as at rest: it finishes
                // on the spot and the touch is an ordinary tap on the tab it settled on. This
                // comes BEFORE the hit test, which reads the (possibly just-finished) offset.
                val onBack = !navSuppressed && backHitPx().contains(downX, downY)
                navCaught = navFling.catchRoll(!onBack)
                navDragged = false
                downHit = hitTest(downX, downY)
                if (navCaught && downHit is Hit.Tab) downHit = null
                // Continue a later drag from wherever this one (if any)
                // leaves off, rather than snapping back to the start every
                // time the finger lifts and comes down again.
                scrollStartOffset = navScrollOffset
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                if (navShape == "hscroll" || navShape == "vscroll") {
                    val maxScroll = navMaxScroll(visibleTabs().size)
                    if (maxScroll > 0f) {
                        // Finger drags toward the strip's start (left for
                        // hscroll, up for vscroll) reveals more of what's
                        // further along it — the same convention as any
                        // ordinary ScrollView.
                        val deltaPx = if (navShape == "hscroll") (downX - x) else (downY - y)
                        navScrollOffset = (scrollStartOffset + deltaPx / scale).coerceIn(0f, maxScroll)
                        invalidate()
                    }
                }
                if (abs(x - downX) > dp(16f) || abs(y - downY) > dp(16f)) { downHit = null; navDragged = true }
            }
            MotionEvent.ACTION_UP -> {
                if (trackingPointerId < 0) { reset(); return true }
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) { reset(); return true }
                val x = event.getX(idx)
                val y = event.getY(idx)
                val hit = downHit
                if (hit != null && hit == hitTest(x, y)) {
                    when (hit) {
                        Hit.Back -> close()
                        is Hit.Tab -> if (hit.id != currentTabId) open(hit.id) else Unit
                    }
                } else if (navDragged && (navShape == "hscroll" || navShape == "vscroll")) {
                    // Released with speed: the strip keeps scrolling, stopping at its ends.
                    val v = navFling.scrollVelocityDu(horizontal = navShape == "hscroll", pointerId = trackingPointerId)
                    val max = navMaxScroll(visibleTabs().size)
                    navFling.rollFree(navScrollOffset, v, 0f, max) { navScrollOffset = it; invalidate() }
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun reset() {
        trackingPointerId = -1
        downHit = null
        navCaught = false
        navDragged = false
        navFling.endTracking()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Accessibility — one virtual node per nav tab + Back, each carrying
    // the tab's own label as its contentDescription (task requirement:
    // "a11y contentDescription per tab"). The panel draws its nav bar
    // straight onto a Canvas with no per-tab child Views to hang a real
    // contentDescription off, so — same technique any custom-drawn tab bar
    // uses — this exposes virtual nodes through an AccessibilityNodeProvider
    // instead of adding invisible child Views. A provider replaces this
    // ViewGroup's children in the accessibility tree, so the open tab's own
    // view is listed as a real child ahead of them, nav suppressed or not.
    // ─────────────────────────────────────────────────────────────────────

    /** Virtual ids: 0 = Back, 1..N = the currently visible tabs, in order —
     *  empty while [navSuppressed] (nothing drawn there for TalkBack). */
    private val a11y: DrawnControlsA11y by lazy(LazyThreadSafetyMode.NONE) {
        DrawnControlsA11y(
            this,
            controls = { navControls() },
            onClick = { id ->
                if (id == 0) close()
                else visibleTabs().getOrNull(id - 1)?.let { if (it.id != currentTabId) open(it.id) }
            },
            views = { listOfNotNull(currentTabView?.takeIf { it.visibility == VISIBLE }) },
        )
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = a11y

    /** Only there to swallow stray touches; nothing happens on a click. */
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isClickable = false
        info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
    }

    /** Explore-by-touch over the nav. Over the body the tab view hears the
     *  hover first (ViewGroup dispatch), and nothing here maps to it. */
    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (a11y.onHover(event)) return true
        return super.onHoverEvent(event)
    }

    /** Where the tab strip shows, px: past Back on a bottom bar, above
     *  Back's gap in the `vscroll` column (where [drawNav] clips it). */
    private fun navTrackPx(): RectF {
        val nav = ToolsNavLayout.navBounds(kbw, kbh, navShape).px()
        if (navShape == "vscroll") return RectF(nav.left, nav.top, nav.right, listBottomPx())
        val start = (ToolsNavLayout.BACK_MARGIN_LEFT + ToolsNavLayout.BACK_W + ToolsNavLayout.BACK_MARGIN_RIGHT) * scale
        return RectF(start, nav.top, nav.right, nav.bottom)
    }

    private fun RectF.toRect() = Rect(left.roundToInt(), top.roundToInt(), right.roundToInt(), bottom.roundToInt())

    private fun navControls(): List<DrawnControlsA11y.Control> {
        if (navSuppressed) return emptyList()
        settleReveal()
        val tabs = visibleTabs()
        val ids = tabs.map { it.id }
        // Same live, clamped offset drawNav/hitTest use, so a scrolled
        // strip reports each tab where it is actually drawn.
        val offset = navScrollOffset.coerceIn(0f, navMaxScroll(ids.size))
        val rects = ToolsNavLayout.tabRects(kbw, kbh, navShape, ids, offset)
        val track = navTrackPx()
        val out = ArrayList<DrawnControlsA11y.Control>(tabs.size + 1)
        out += DrawnControlsA11y.Control("Back", backHitPx().toRect())
        tabs.forEachIndexed { i, spec ->
            val r = rects[i].px()
            val shown = RectF(r)
            val visible = shown.intersect(track)
            out += DrawnControlsA11y.Control(
                spec.label, (if (visible) shown else r).toRect(),
                selected = spec.id == currentTabId, visibleToUser = visible,
            )
        }
        return out
    }
}
