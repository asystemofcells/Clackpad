package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.SparseIntArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup

/**
 * THE CLACKPAD LANDSCAPE ("landport") KEYBOARD — a pure Kotlin/Canvas port of
 * `assets/keyboard.html`'s split-canvas landscape widget tree, the landscape
 * twin of [NativeKeyboardView] (see that class's own doc for the shared
 * design philosophy: this view reports intent through the SAME
 * [NativeKeyboardListener] the host already wires up, and never touches an
 * InputConnection/Vibrator/SharedPreferences write itself).
 *
 * GEOMETRY comes entirely from [LandportLayout.compute] (`buildLandPort()`/
 * `buildLandPortLinear()`'s own numbers, see [LandportGeometry]'s class doc)
 * on the fixed 3200x390 design canvas — `scale = viewWidthPx / 3200`, WITH NO
 * HEIGHT CLAMP (unlike portrait's 58%-of-screen guard: keyboard.html's own
 * `scaleLandPort()` never clamps either, it only shrinks/grows to match the
 * available width). DRAWING reuses [KeycapPainter]/[SkinTheme] for every key
 * (letters/bksp/enter/space) exactly like [NativeKeyboardView] does, and
 * [NativeTrackpad] mounted as a REAL CHILD VIEW for the pad/orb column (its
 * own `applyPrefs`/listener already implement the "big pad, drag to move the
 * caret" behaviour keyboard.html's `attachLandPad` gives the JS pad) — see
 * the class-level "KNOWN GAPS" list below for the one piece of that JS
 * behaviour ([NativeTrackpad] does not currently implement) this view
 * deliberately does not attempt to fake.
 *
 * NO SHIFT KEY: unlike portrait, neither `buildLandPort()` nor
 * `buildLandPortLinear()` places a shift tile anywhere in the landscape DOM —
 * `setShift(shiftOn)` in both functions only ever REPAINTS whatever case the
 * (portrait-driven) `shiftOn` global already holds. This view has no way to
 * receive that portrait state (there is no shared "shiftOn" the host pushes
 * across the rotation boundary — see the class doc's "KNOWN GAPS"), so its
 * own case tracking is driven ENTIRELY by [WordPrefixRules]' sentence
 * auto-capitalisation, exactly like [NativeKeyboardView] would behave with
 * its own shift key permanently absent. `caps_on_keys` still governs the
 * PRINTED case independent of that, same rule as portrait's `displayChar`.
 *
 * NO SYMBOL LAYER, NO PUNCTUATION MINI-STRIP, NO POPUP PREVIEW, NO CHIN, NO
 * ONE-HANDED MODE, NO FUNCTION ROW: `mkLPKey()` never builds any of these —
 * row1/row2/row3's per-key `a:` alt hint (digit/symbol/punctuation,
 * [LandportKey.alt]) is the ONLY way to reach those characters, via the same
 * long-press-for-alt gesture portrait uses PLUS the "alt" console button
 * (`lpAltBtn` — a one-shot arm-then-type-the-next-key's-alt, mirrored here as
 * [altArmed], the same shape as [NativeKeyboardView]'s own inlined
 * `altArmed`/`ctrlArmed`). "ctrl" is the same one-shot arm-then-
 * [NativeKeyboardListener.onCtrlCombo] this view shares with portrait.
 *
 * KNOWN GAPS versus keyboard.html (see the task's own PR-facing report for
 * the full list): the trackpad/trackball's pop-OUT-on-engage animation
 * (`attachLandPad`'s `base`→`eng` geometry swap) is not implemented —
 * [NativeTrackpad] has no engagement-state callback to hook a re-layout to,
 * so this view lays it out at its RESTING [LandportGeometry.trackpad] rect
 * only; the space-bar pull-to-punctuation gesture (`fire2`'s comma/period
 * drag) is not implemented (a plain tap always types a space); the "‹ mode ›"
 * switcher only ever shows the text/suggestion panel (emoji/stickers/GIF are
 * out of this task's scope, same as [NativeKeyboardView] never having them
 * either) — its arrows report [NativeKeyboardListener.onToken] with new
 * `"landport_mode_prev"`/`"landport_mode_next"` tokens for the host to wire
 * up later, exactly like every other not-yet-real token that listener
 * already funnels through; the click-box's "Right Click" always reports
 * [NativeKeyboardListener.onCursorClick] with `secondary=true` — the JS's own
 * "open the quick-settings menu when there's no real pointer" fallback
 * (`openLandOptions`) has no matching listener method, so that branch simply
 * isn't reachable from here.
 */
class NativeLandscapeKeyboardView @JvmOverloads constructor(
    context: Context,
    initialEnterLabel: String = "return"
) : ViewGroup(context) {

    var listener: NativeKeyboardListener? = null

    var enterLabel: String = initialEnterLabel
        set(value) { field = value; invalidate() }

    private val handler = Handler(Looper.getMainLooper())

    private companion object {
        /** Minimal local copy of [NativeKeyboardView]'s own `ENTER_ICONS` —
         *  house rules forbid editing that file to make the map shared, and
         *  it is six map entries, so a duplicate is the pragmatic call. */
        val ENTER_ICONS: Map<String, Int> = mapOf(
            "search" to R.drawable.ic_search,
            "send" to R.drawable.ic_send,
            "go" to R.drawable.ic_key_enter_go,
            "done" to R.drawable.ic_key_enter_done,
            "next" to R.drawable.ic_key_enter_next,
            "prev" to R.drawable.ic_key_enter_prev,
        )

        // keyboard.html startDelRepeat/delTick — same constants NativeKeyboardView
        // uses, copied locally per the house rules (that class is not editable).
        const val DEL_HOLD_MS = 360L
        const val DEL_START_MS = 145L
        const val DEL_FLOOR_MS = 26L
        const val DEL_STEP_MS = 9L
        const val DEL_MAX = 300

        /** `.lport-center{background:#0d0d14}`. */
        const val CENTER_BG = 0xFF0D0D14.toInt()
        /** `.lport-cv{...,#070707}` — the canvas's own base fill under the tint. */
        const val CANVAS_BG = 0xFF070707.toInt()
        /** `.lport-strip{background:#0d0d15;border:1px solid rgba(255,255,255,.08)}`. */
        const val STRIP_BG = 0xFF0D0D15.toInt()
        val STRIP_BORDER = Color.argb(20, 255, 255, 255)
        /** `.lport-modetog`/`.lport-alt{background:...,#13131c}`. */
        const val CHIP_BG = 0xFF13131C.toInt()
        val MODETOG_BORDER = Color.argb(26, 255, 255, 255)
        val ALT_BORDER = Color.argb(31, 255, 255, 255)
        /** `.lport-clickbox{background:...,#0d0d15;border:1px solid rgba(255,255,255,.08)}`. */
        val CLICKBOX_BORDER = Color.argb(20, 255, 255, 255)
        val CLICKBTN_TEXT = Color.argb(128, 255, 255, 255)
        val DIVIDER_COLOR = Color.argb(15, 255, 255, 255)

        /** `.lport-cv.candy/.jelly/.holo .lport-lip,.lport-fret,.lport-bezel
         *  {background:none;box-shadow:none}` — same "one flat backplate,
         *  no dividing bars" set as [PortraitLayout]'s own (private)
         *  `fretsOn()`/`NO_FRET_STYLES`; duplicated here rather than exposed
         *  there, per the house rule against editing that file. jellybean/
         *  blocky/stone carry the identical override in the CSS even though
         *  this task never renders them. */
        val NO_FRET_STYLES = setOf("candy", "jelly", "jellybean", "blocky", "holo", "stone")
    }

    // ── live state ──────────────────────────────────────────────────────
    private var keys: List<LandportKey> = emptyList()
    private var shiftOn = true
    private var suggestions: List<String> = emptyList()
    private var prefix = ""
    private var tail = ""

    private val pointerKeys = SparseIntArray()
    private var longPressPointer = -1
    private val consumedPointers = android.util.SparseBooleanArray()
    private var delCount = 0
    private var delActive = false
    private var delRepeated = false

    private var ctrlArmed = false
    private var altArmed = false

    // item9-x2: holding the ‹ ▣ › mode-toggle icon opens the tools panel --
    // the only entry point to it in landscape (keyboard.html:13721's own
    // addLongPress(togIco, ...) on the strip's mode-toggle icon).
    private var modeTogPointerId = -1
    private var modeTogPendingDir: String? = null
    private var modeTogHoldConsumed = false
    private val modeTogHoldRunnable = Runnable {
        modeTogHoldConsumed = true
        listener?.onFeedback("action")
        listener?.onToken("tools")
    }

    // ── prefs mirror ────────────────────────────────────────────────────
    private var layoutName = "qwerty"
    private var capsOnKeys = true
    private var autocap = true
    private var longPressMs = 400
    private var suggSizeVal = 1f

    // ── skin + geometry ─────────────────────────────────────────────────
    private var theme = SkinTheme()
    private var input = LandportInput()
    private var geometry: LandportGeometry = LandportLayout.compute(input)
    private val keycapPainter = KeycapPainter(context, theme)
    // item10-x2 — board lighting was one of landport's genuine parity losses
    // (key_light_effect/key_light_color had no seam here at all): same
    // instance shape and configure() call as NativeKeyboardView.kt's own
    // keyLightFx, drawn as a whole-deck overlay only (no per-key splash
    // bloom here — landport has no key-press bloom trigger site to hang one
    // off of, and the ambient breathing/gradient/swirl looks are the part
    // Settings' "Board Lighting" section actually promises everywhere).
    private val keyLightFx = KeyLightFx()
    private val boardClock = BoardClock()
    /** `reduced_motion` pref OR'd with the live OS signal — copied VERBATIM
     *  from NativeKeyboardView.applyPrefs's own comment: same two inputs,
     *  same order, so a user's accessibility setting is honoured identically
     *  in both orientations rather than re-derived and risking drift. */
    private var reducedMotion = false

    /** view px per design unit — `scale = width / 3200`, NO height clamp
     *  (see the class doc). */
    private var scale = 1f

    // ── test-only seams (NativeLandscapeKeyboardViewTest) ───────────────
    internal fun scaleForTest(): Float = scale
    internal fun modeTogRectPxForTest(): RectF {
        val g = geometry.modeTogRect
        return RectF(g.x * scale, g.y * scale, g.right * scale, g.bottom * scale)
    }
    /** item8-e: drives the private word-tracking [commit] path directly —
     *  the same seam-by-convention as [scaleForTest]/[modeTogRectPxForTest]
     *  above, rather than simulating real key taps this test doesn't need. */
    internal fun commitForTest(ch: String, breaksWord: Boolean) { commit(ch, breaksWord) }

    // ── suggestion strip (design units) ────────────────────────────────
    private val suggRects = ArrayList<RectF>(3)
    private var pressedSugg = -1

    private val stripBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val chipTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    /** `.lport-key span` — font-weight 500, NOT bold; see [drawLetterGlyph]. */
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    /** `.lport-sitem` (font-weight 500) vs `.lport-sitem.pri` (700, bold) —
     *  see [drawSuggestionStrip]/[updateSuggestionLayout]. */
    private val suggPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val suggPriPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    // ── mounted child: the pad/orb (see the class doc's KNOWN GAPS) ───────
    private val trackpad = NativeTrackpad(context)
    /** Test seam only — item10-b's App Profiles override must be visible on
     *  the mounted trackpad without duplicating its own resolution logic. */
    internal val trackpadGlowColorForTest: Int get() = trackpad.glowColorForTest
    /** Test seam only — item10-x2: whether [keyLightFx] currently wants the
     *  animation loop running (breathing/swirl, not reduced-motion). */
    internal val boardLightingAnimatingForTest: Boolean get() = keyLightFx.animating
    /** Test seam only — item10-x2's reduced-motion read. */
    internal val reducedMotionForTest: Boolean get() = reducedMotion

    private fun contentWidth(w: Int): Int = (w - paddingLeft - paddingRight).coerceAtLeast(0)

    // ─────────────────────────────────────────────────────────────────────
    // Host API — same shape as NativeKeyboardView's
    // ─────────────────────────────────────────────────────────────────────

    /** [glowOverride] — item10-b: same seam as [NativeKeyboardView.applyPrefs]'s
     *  own parameter of the same name — the resolved App Profiles accent
     *  colour for the focused app, parsed ONCE by the caller. `null` means no
     *  override (the Settings live preview always passes null). */
    fun applyPrefs(p: SharedPreferences, glowOverride: Int? = null) {
        val colorway = p.getString("colorway", "black") ?: "black"
        val fretColorway = p.getString("fret_colorway", "silver") ?: "silver"
        val keyStyle = KbConfig.keyStyle(p)
        val legendStyle = KbConfig.legendStyle(p)
        val capSize = p.getFloat("cap_size", 1.0f).coerceIn(0.75f, 1.15f)
        val glyphColor = parseColorOr(p.getString("primary_color", "#f2f2f2"), Color.parseColor("#f2f2f2"))
        val glyphAlpha = p.getFloat("glyph_bright", 1.0f).coerceIn(0.3f, 1.0f)
        val altColorStr = p.getString("alt_color", "") ?: ""
        val altColor = if (altColorStr.isBlank()) null else parseColorOrNull(altColorStr)
        val glowColor = glowOverride
            ?: parseColorOr(p.getString("glow_color", "#8E7BFF"), Color.parseColor("#8E7BFF"))
        val modTint = p.getBoolean("mod_tint", false)
        val iconGlow = p.getBoolean("icon_glow", true)
        val capsColor = parseColorOr(p.getString("caps_color", "#3DA5FF"), Color.parseColor("#3DA5FF"))
        // item10-x2 — verbatim copy of NativeKeyboardView.applyPrefs's own
        // reduced-motion check: the manual pref OR'd with the live OS one.
        reducedMotion = p.getBoolean("reduced_motion", false) || runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
        val keyLightEffect = KbConfig.keyLightEffect(p)
        val keyLightColorStr = (p.getString("key_light_color", "") ?: "")
        val keyLightColor = if (keyLightColorStr.isBlank()) glowColor else parseColorOr(keyLightColorStr, glowColor)
        keyLightFx.configure(keyLightEffect, keyLightColor, modTint, reducedMotion)
        syncAnimationLoop()

        theme = SkinTheme(
            colorway = colorway, fretColorway = fretColorway, keyStyle = keyStyle, legendStyle = legendStyle,
            capSize = capSize, glyphColor = glyphColor, glyphAlpha = glyphAlpha, altColor = altColor,
            glowColor = glowColor, modTint = modTint, iconGlow = iconGlow, capsColor = capsColor,
        )
        keycapPainter.setTheme(theme)

        layoutName = (p.getString(KeyLayouts.PREF_KEY, KeyLayouts.DEFAULT_LAYOUT) ?: KeyLayouts.DEFAULT_LAYOUT)
            .let { if (KeyLayouts.LAYOUTS.containsKey(it)) it else KeyLayouts.DEFAULT_LAYOUT }
        capsOnKeys = p.getBoolean("caps_on_keys", true)
        autocap = p.getBoolean("autocap_on", true)
        longPressMs = p.getInt("longpress_ms", 400).coerceIn(150, 1200)
        suggSizeVal = p.getFloat("sugg_size", 1.0f).coerceIn(1.0f, 1.7f)

        val landLayout = (p.getString("land_layout", "console") ?: "console").let { if (it == "linear") "linear" else "console" }
        val landSplit = p.getFloat("land_split", 1.0f).coerceIn(0.7f, 1.3f)
        val portCursor = (p.getString("port_cursor", "pad") ?: "pad")

        input = LandportInput(
            landLayout = landLayout, landSplit = landSplit, portCursor = portCursor,
            rows = KeyLayouts.forName(layoutName).rows().toList(),
        )

        // `mkLPKey`'s landport pad never carries the portrait pad's edit-mode
        // badge, and paints `.lport-tpad`'s own near-black card/border
        // instead of the portrait one — [PadChrome.LANDPORT] tells the
        // shared [NativeTrackpad] to draw itself that way (its own doc has
        // the full CSS mapping); [updateGeometry] pushes the matching
        // `24*scale` caption size once [scale] is known.
        trackpad.padChrome = PadChrome.LANDPORT
        trackpad.applyPrefs(p, glowOverride)
        relayout()
    }

    /** item7-c(3): mirrors [NativeKeyboardView.setScreenReader] — a no-op in
     *  practice today since [trackpad]'s own padChrome==LANDPORT guard
     *  already keeps its edit-mode long-press from arming here, but kept in
     *  step so a future landport edit overlay doesn't have to rediscover
     *  this wiring. */
    fun setScreenReader(on: Boolean) {
        trackpad.screenReaderOn = on
    }

    private fun relayout() {
        if (width > 0) {
            updateGeometry(width)
            rebuildKeys()
        }
        requestLayout()
        invalidate()
    }

    private fun updateGeometry(w: Int) {
        val cw = contentWidth(w)
        geometry = LandportLayout.compute(input)
        // No 58%-of-screen height guard here — keyboard.html's own
        // scaleLandPort() never clamps either, it only fits the width.
        scale = if (cw > 0) cw / LandportLayout.LW.toFloat() else 1f
        keycapPainter.setScale(scale)
        // `.lport-tplabel{font-size:24px}` is a design-canvas px value — see
        // NativeTrackpad.landportCaptionSizePx's own doc for why this view
        // (the one that actually knows [scale]) computes it, not the pad.
        trackpad.landportCaptionSizePx = 24f * scale
    }

    fun onFieldStart() {
        prefix = ""
        tail = ""
        suggestions = emptyList()
        shiftOn = autocap
        stopDelRepeat()
        pointerKeys.clear()
        ctrlArmed = false
        altArmed = false
        listener?.onPrefixChanged("")
        relayout()
    }

    /**
     * Push completions into the strip. Unlike [NativeKeyboardView]'s portrait
     * ribbon (capped at 3 — it only has room for one row), `updateLandStrip`'s
     * text-mode branch (keyboard.html ~14134: `cands=w?suggestWords(w).slice(0,24):[]`)
     * shows every candidate it gets, up to 24, WRAPPED across as many rows as
     * `.lport-strip`'s `flex-wrap:wrap` needs — see [updateSuggestionLayout].
     */
    fun setSuggestions(words: List<String>) {
        suggestions = words.take(24)
        updateSuggestionLayout()
        invalidate()
    }

    fun currentPrefix(): String = prefix

    // ─────────────────────────────────────────────────────────────────────

    private fun parseColorOr(s: String?, def: Int): Int =
        if (s.isNullOrBlank()) def else runCatching { Color.parseColor(s) }.getOrDefault(def)

    private fun parseColorOrNull(s: String?): Int? =
        if (s.isNullOrBlank()) null else runCatching { Color.parseColor(s) }.getOrNull()

    // ─────────────────────────────────────────────────────────────────────
    // Measurement + layout
    // ─────────────────────────────────────────────────────────────────────

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (w <= 0) { setMeasuredDimension(w, 0); return }
        updateGeometry(w)
        val h = Math.round(LandportLayout.LKH * scale)
        setMeasuredDimension(w, h)
        geometry.trackpad?.let { tp ->
            val side = Math.round(tp.rest.w * scale).coerceAtLeast(1)
            trackpad.measure(
                MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) { updateGeometry(w); rebuildKeys() }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val tp = geometry.trackpad
        if (tp == null) {
            trackpad.visibility = View.GONE
            return
        }
        trackpad.visibility = View.VISIBLE
        val left = Math.round(tp.rest.x * scale)
        val top = Math.round(tp.rest.y * scale)
        trackpad.layout(left, top, left + trackpad.measuredWidth, top + trackpad.measuredHeight)
    }

    private fun rebuildKeys() {
        cancelAllHolds()
        pointerKeys.clear()
        pressedSugg = -1
        keys = geometry.keys
        updateSuggestionLayout()
        if (trackpad.parent == null) addView(trackpad)
    }

    /** Lays [suggestions] out centred, left-to-right, inside [LandportGeometry.stripRect]
     *  — `.lport-strip{gap:6px 30px}`'s column gap, no scrolling attempted
     *  (the strip only ever needs to hold up to three words here). */
    /**
     * `.lport-strip{display:flex;flex-wrap:wrap;justify-content:center;
     * align-content:safe center;gap:6px 30px;padding:10px 26px}` +
     * `.lport-sitem{font-size:calc(48px*var(--sugg,1));padding:6px 4px}` /
     * `.pri{font-size:calc(56px*var(--sugg,1))}` — a plain CSS flex-wrap
     * greedy line-break (items never split), each line then centred
     * (`justify-content:center`) and the whole wrapped block centred
     * vertically in the strip (`align-content:safe center`, i.e. top-aligned
     * instead only if the block is taller than the box). [suggRects] ends up
     * one box per [suggestions] entry, in order, spanning as many rows as
     * needed — [suggAt]/tap-to-pick need no changes since they only ever
     * scan this list for a containing rect, never assume one row.
     */
    private fun updateSuggestionLayout() {
        suggRects.clear()
        val strip = geometry.stripRect
        if (suggestions.isEmpty()) return
        val padX = 26f
        val padY = 10f
        val rowGap = 6f
        val colGap = 30f
        val maxW = (strip.w - 2 * padX).coerceAtLeast(1f)
        val n = suggestions.size

        // `.lport-sitem{padding:6px 4px}` — 4px each side horizontally, 6px
        // each side vertically, added around the bare text metrics.
        val widths = FloatArray(n)
        val heights = FloatArray(n)
        for (i in 0 until n) {
            val primary = i == 0
            val p = if (primary) suggPriPaint else suggPaint
            p.textSize = (if (primary) 56f else 48f) * suggSizeVal
            widths[i] = p.measureText(suggestions[i]) + 8f
            heights[i] = p.textSize + 12f
        }

        // Greedy flex-wrap: keep adding to the current line while it fits.
        val lineStarts = ArrayList<Int>()   // index of each line's first item
        lineStarts.add(0)
        var lineW = widths[0]
        for (i in 1 until n) {
            val addW = colGap + widths[i]
            if (lineW + addW > maxW) { lineStarts.add(i); lineW = widths[i] }
            else lineW += addW
        }
        lineStarts.add(n) // sentinel end

        val lineCount = lineStarts.size - 1
        val lineHeights = FloatArray(lineCount) { li ->
            var h = 0f
            for (i in lineStarts[li] until lineStarts[li + 1]) h = maxOf(h, heights[i])
            h
        }
        val totalH = lineHeights.sum() + rowGap * (lineCount - 1).coerceAtLeast(0)
        // align-content:safe center — centre when it fits, else start from the top.
        var y = strip.y + maxOf(padY, (strip.h - totalH) / 2f)

        for (li in 0 until lineCount) {
            val from = lineStarts[li]; val to = lineStarts[li + 1]
            var lineWidth = 0f
            for (i in from until to) lineWidth += widths[i] + (if (i > from) colGap else 0f)
            var x = strip.x + padX + (maxW - lineWidth) / 2f
            val h = lineHeights[li]
            for (i in from until to) {
                suggRects.add(RectF(x, y, x + widths[i], y + h))
                x += widths[i] + colGap
            }
            y += h + rowGap
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Character casing — the minimal pieces of NativeKeyboardView's own
    // outputChar/displayChar, copied rather than shared (house rules forbid
    // editing that file); no symLayer branch here — landport has none.
    // ─────────────────────────────────────────────────────────────────────

    private fun outputChar(k: LandportKey): String {
        val base = k.label.lowercase()
        return if (shiftOn) base.uppercase() else base
    }

    private fun displayChar(k: LandportKey): String {
        val base = k.label.lowercase()
        return if (!capsOnKeys && !shiftOn) base else base.uppercase()
    }

    private fun capKindOf(kind: LandportKey.Kind): CapKind = when (kind) {
        LandportKey.Kind.LETTER -> CapKind.LETTER
        LandportKey.Kind.BKSP -> CapKind.BKSP
        LandportKey.Kind.ENTER -> CapKind.ENTER
        LandportKey.Kind.SPACE -> CapKind.SPACE
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        val g = geometry

        // `.lport-cv{background:linear-gradient(var(--key-tint),var(--key-tint)),#070707}`
        // — a flat tint layered over the base fill; base first, tint on top
        // (Canvas composites src-over automatically across two drawRect calls).
        canvas.drawColor(CANVAS_BG)
        val caseTokens = SkinTokens.case(theme.colorway)
        if ((caseTokens.keyTint ushr 24) != 0) {
            fillPaint.shader = null
            fillPaint.color = caseTokens.keyTint
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fillPaint)
        }

        canvas.save()
        canvas.scale(scale, scale)
        drawChrome(canvas, g, caseTokens)
        canvas.restore()

        for (k in keys) drawKey(canvas, k, isKeyPressed(k))

        // item10-x2 — whole-deck board lighting (breathing/gradient/swirl),
        // same z-order as NativeKeyboardView's own: over the keys, under the
        // suggestion strip/mode toggle chrome drawn next.
        keyLightFx.drawDeckOverlay(canvas, RectF(0f, 0f, g.kbw.toFloat(), g.kbh.toFloat()), scale, boardClock.nowMs)

        canvas.save()
        canvas.scale(scale, scale)
        drawModetogAndClusters(canvas, g)
        drawSuggestionStrip(canvas, g)
        canvas.restore()
    }

    private fun drawChrome(canvas: Canvas, g: LandportGeometry, caseTokens: CaseTokens) {
        // `.lport-cv.candy/.jelly/.jellybean/.blocky/.holo/.stone
        // .lport-lip,.lport-fret,.lport-bezel{background:none;box-shadow:none}`
        // — these key styles read as one flat backplate with NO dividing
        // bars at all (see [NO_FRET_STYLES]); every other style (soft/sharp/
        // angled) keeps the real lip/fret/bezel bars, unconditionally
        // (unlike portrait, landport always BUILDS these elements — see
        // LandportGeometry's own doc — only their CSS visibility differs).
        if (theme.keyStyle !in NO_FRET_STYLES) {
            val fretTokens = SkinTokens.fret(theme.fretColorway)
            for (r in g.lipRects) {
                val rect = RectF(r.x, r.y, r.right, r.bottom)
                canvas.drawRect(rect, SkinShaders.paintFor(rect, caseTokens.lip, fillPaint))
            }
            for (r in g.bezelRects) {
                val rect = RectF(r.x, r.y, r.right, r.bottom)
                canvas.drawRect(rect, SkinShaders.paintFor(rect, caseTokens.bezel, fillPaint))
            }
            for (r in g.fretRects) {
                val rect = RectF(r.x, r.y, r.right, r.bottom)
                canvas.drawRect(rect, SkinShaders.paintFor(rect, fretTokens.fretBg, fillPaint))
            }
        }
        g.centerPanelRect?.let {
            fillPaint.shader = null
            fillPaint.color = CENTER_BG
            canvas.drawRect(it.x, it.y, it.right, it.bottom, fillPaint)
        }
        fillPaint.shader = null
        fillPaint.color = DIVIDER_COLOR
        for (r in g.dividerRects) canvas.drawRect(r.x, r.y, r.right, r.bottom, fillPaint)
    }

    private fun drawKey(canvas: Canvas, k: LandportKey, pressed: Boolean) {
        val r = RectF(k.x, k.y, k.x + k.w, k.y + k.h)
        val kind = capKindOf(k.kind)
        // SHAPE ONLY here — legend=null skips KeycapPainter's own text draw
        // (KeycapPainter.drawGlyphOrIcon: `if (legend.isNullOrEmpty()...)
        // return`) entirely. KeycapPainter's legend metrics are tuned for
        // portrait's ~112-134-tall keys (`.cpk span{font-size:63px}`); at
        // landport's own shorter 104-108-tall keys that same fixed 63px read
        // visibly larger/bolder than the reference. [drawLetterGlyph] below
        // draws the legend itself at `.lport-key span`'s OWN metrics
        // (46px/500) instead. `mkLPKey` also never renders a corner alt-hint
        // span at all (only ONE `span` is ever appended — see keyboard.html
        // ~14188-14213): the `a:` value is kept purely for `fire2`'s own
        // long-press-to-alt gesture, never painted — so no alt glyph is drawn
        // here either, even though [k.alt] itself stays available to
        // [armHolds]/[fireKey].
        val iconRes = if (k.kind == LandportKey.Kind.ENTER) ENTER_ICONS[enterLabel] else null
        keycapPainter.draw(canvas, r, kind, k.col ?: 9, k.right, pressed, null, null, iconRes, shiftOn)
        if (k.kind == LandportKey.Kind.LETTER) drawLetterGlyph(canvas, k)
    }

    /**
     * `.lport-key span{color:var(--glyph);opacity:var(--glyph-a,1);
     * font-size:46px;font-weight:500;line-height:1;
     * text-shadow:0 2px 3px rgba(0,0,0,.92)}` — drawn at DESIGN-UNIT
     * coordinates under the SAME `canvas.scale(scale,scale)` convention
     * [KeycapPainter] uses internally (this call is deliberately its own
     * save/scale/restore block since it runs OUTSIDE any painter call).
     */
    private fun drawLetterGlyph(canvas: Canvas, k: LandportKey) {
        val legend = displayChar(k)
        if (legend.isEmpty()) return
        canvas.save()
        canvas.scale(scale, scale)
        glyphPaint.typeface = keycapPainter.glyphTypeface()
        glyphPaint.textSize = 46f
        glyphPaint.color = theme.glyphColor
        glyphPaint.alpha = Math.round(theme.glyphAlpha.coerceIn(0f, 1f) * 255f)
        glyphPaint.setShadowLayer(3f, 0f, 2f, Color.argb(235, 0, 0, 0))
        drawCentered(canvas, legend, RectF(k.x, k.y, k.x + k.w, k.y + k.h), glyphPaint)
        glyphPaint.clearShadowLayer()
        canvas.restore()
    }

    private fun isKeyPressed(k: LandportKey): Boolean {
        for (i in 0 until pointerKeys.size()) if (keys.getOrNull(pointerKeys.valueAt(i)) === k) return true
        return false
    }

    private fun chipRect(canvas: Canvas, r: LRect, active: Boolean, label: String) {
        val rect = RectF(r.x, r.y, r.right, r.bottom)
        fillPaint.shader = null
        if (active) {
            fillPaint.color = theme.glowColor or (0xFF shl 24)
        } else {
            fillPaint.color = CHIP_BG
            canvas.drawRoundRect(rect, 16f, 16f, fillPaint)
            val tint = SkinTokens.case(theme.colorway).keyTint
            if ((tint ushr 24) != 0) {
                fillPaint.color = tint
            }
        }
        canvas.drawRoundRect(rect, 16f, 16f, fillPaint)
        strokePaint.color = if (active) (theme.glowColor or (0xFF shl 24)) else ALT_BORDER
        canvas.drawRoundRect(rect, 16f, 16f, strokePaint)
        chipTextPaint.color = if (active) Color.WHITE else SkinTokens.case(theme.colorway).toolIc
        chipTextPaint.textSize = 32f
        drawCentered(canvas, label, rect, chipTextPaint)
    }

    private fun drawModetogAndClusters(canvas: Canvas, g: LandportGeometry) {
        // ‹ mode › — see the class doc's KNOWN GAPS: only ever shows the text
        // (suggestion) panel icon; the arrows report onToken for the host.
        val tog = g.modeTogRect
        val togRect = RectF(tog.x, tog.y, tog.right, tog.bottom)
        fillPaint.shader = null
        fillPaint.color = CHIP_BG
        canvas.drawRoundRect(togRect, 16f, 16f, fillPaint)
        val tint = SkinTokens.case(theme.colorway).keyTint
        if ((tint ushr 24) != 0) { fillPaint.color = tint; canvas.drawRoundRect(togRect, 16f, 16f, fillPaint) }
        strokePaint.color = MODETOG_BORDER
        canvas.drawRoundRect(togRect, 16f, 16f, strokePaint)
        // `.lport-modetog{padding:0 14px}` with `.mt-ar{font-size:34px}` —
        // the arrows are INLINE-sized glyphs at the box's own edges (CSS
        // flex `justify-content:space-between` gives them only their own
        // content width), never a box as wide as the whole toggle's height
        // — using `tog.h` as each arrow's box width (as this used to) made
        // a 152-tall/190-wide toggle's two "boxes" overlap the centred T
        // almost entirely, squeezing "‹T›" together.
        val arrowBoxW = 46f
        val padIn = 14f
        chipTextPaint.color = theme.glowColor or (0xFF shl 24)
        chipTextPaint.textSize = 34f
        drawCentered(canvas, "‹", RectF(tog.x + padIn, tog.y, tog.x + padIn + arrowBoxW, tog.bottom), chipTextPaint)
        drawCentered(canvas, "›", RectF(tog.right - padIn - arrowBoxW, tog.y, tog.right - padIn, tog.bottom), chipTextPaint)
        chipTextPaint.color = 0xFFF2F2F5.toInt()
        chipTextPaint.textSize = 40f
        drawCentered(canvas, "T", togRect, chipTextPaint)

        chipRect(canvas, g.ctrlRect, ctrlArmed, "ctrl")
        chipRect(canvas, g.altRect, altArmed, "alt")

        val cb = g.clickboxRect
        val cbRect = RectF(cb.x, cb.y, cb.right, cb.bottom)
        fillPaint.shader = null
        fillPaint.color = STRIP_BG
        canvas.drawRoundRect(cbRect, 16f, 16f, fillPaint)
        strokePaint.color = CLICKBOX_BORDER
        canvas.drawRoundRect(cbRect, 16f, 16f, strokePaint)
        fillPaint.color = DIVIDER_COLOR
        canvas.drawRect(g.clickLeftRect.right - 1f, cb.y, g.clickLeftRect.right + 1f, cb.bottom, fillPaint)
        textPaint.color = CLICKBTN_TEXT
        textPaint.textSize = 22f
        val padBottom = 14f
        drawBottomAligned(canvas, "Left Click", RectF(g.clickLeftRect.x, g.clickLeftRect.y, g.clickLeftRect.right, g.clickLeftRect.bottom), padBottom, textPaint)
        drawBottomAligned(canvas, "Right Click", RectF(g.clickRightRect.x, g.clickRightRect.y, g.clickRightRect.right, g.clickRightRect.bottom), padBottom, textPaint)
    }

    private fun drawSuggestionStrip(canvas: Canvas, g: LandportGeometry) {
        val strip = g.stripRect
        val rect = RectF(strip.x, strip.y, strip.right, strip.bottom)
        stripBgPaint.shader = null
        stripBgPaint.color = STRIP_BG
        canvas.drawRoundRect(rect, 16f, 16f, stripBgPaint)
        strokePaint.color = STRIP_BORDER
        canvas.drawRoundRect(rect, 16f, 16f, strokePaint)
        if (suggestions.isEmpty() || suggRects.isEmpty()) return
        for (i in suggRects.indices) {
            val word = suggestions.getOrNull(i) ?: continue
            val box = suggRects[i]
            val primary = i == 0
            // `.lport-sitem{color:var(--dim);opacity:.6}` /
            // `.pri{color:var(--v);opacity:1}` — font-weight 500 vs 700 is
            // [suggPaint] vs [suggPriPaint] themselves (see their own field docs).
            val p = if (primary) suggPriPaint else suggPaint
            p.textSize = (if (primary) 56f else 48f) * suggSizeVal
            p.color = if (primary) (theme.glowColor or (0xFF shl 24)) else SkinTokens.DIM
            p.alpha = if (primary) 255 else 153
            drawCentered(canvas, word, box, p)
        }
    }

    private fun drawCentered(canvas: Canvas, text: String, r: RectF, p: Paint) {
        val fm = p.fontMetrics
        val y = r.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, r.centerX(), y, p)
    }

    private fun drawBottomAligned(canvas: Canvas, text: String, r: RectF, padBottom: Float, p: Paint) {
        val fm = p.fontMetrics
        val y = r.bottom - padBottom - fm.descent
        canvas.drawText(text, r.centerX(), y, p)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    private fun toDesignX(px: Float): Float = px / scale
    private fun toDesignY(px: Float): Float = px / scale

    private fun keyAt(xd: Float, yd: Float): Int {
        for (i in keys.indices) {
            val k = keys[i]
            if (xd >= k.x && xd <= k.x + k.w && yd >= k.y && yd <= k.y + k.h) return i
        }
        return -1
    }

    private fun suggAt(xd: Float, yd: Float): Int {
        for (i in suggRects.indices) if (suggRects[i].contains(xd, yd)) return i
        return -1
    }

    private fun inRect(r: LRect, xd: Float, yd: Float) = xd >= r.x && xd <= r.right && yd >= r.y && yd <= r.bottom

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val pi = event.actionIndex
                val id = event.getPointerId(pi)
                val xd = toDesignX(event.getX(pi)); val yd = toDesignY(event.getY(pi))
                val g = geometry
                if (inRect(g.ctrlRect, xd, yd)) { onCtrlTap(); return true }
                if (inRect(g.altRect, xd, yd)) { onAltTap(); return true }
                if (inRect(g.clickLeftRect, xd, yd)) { listener?.onFeedback("key"); listener?.onCursorClick(false); return true }
                if (inRect(g.clickRightRect, xd, yd)) { listener?.onFeedback("key"); listener?.onCursorClick(true); return true }
                if (inRect(g.modeTogRect, xd, yd)) {
                    // item9-x2: don't fire prev/next on DOWN any more -- a
                    // HOLD opens the tools panel instead; a plain tap (UP
                    // before longPressMs, with no drag-off in between)
                    // still does the old prev/next.
                    modeTogPointerId = id
                    modeTogPendingDir = if (xd - g.modeTogRect.x < g.modeTogRect.h) "landport_mode_prev" else "landport_mode_next"
                    modeTogHoldConsumed = false
                    handler.postDelayed(modeTogHoldRunnable, longPressMs.toLong())
                    return true
                }
                if (inRect(g.stripRect, xd, yd)) { onStripDown(xd, yd); return true }
                val ki = keyAt(xd, yd)
                if (ki < 0) return true
                pointerKeys.put(id, ki)
                onKeyDown(keys[ki], id)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                var changed = false
                if (modeTogPointerId >= 0) {
                    val mpi = event.findPointerIndex(modeTogPointerId)
                    if (mpi >= 0) {
                        val mxd = toDesignX(event.getX(mpi)); val myd = toDesignY(event.getY(mpi))
                        if (!inRect(geometry.modeTogRect, mxd, myd)) {
                            handler.removeCallbacks(modeTogHoldRunnable)
                            modeTogPointerId = -1
                            modeTogPendingDir = null
                        }
                    }
                }
                for (pi in 0 until event.pointerCount) {
                    val id = event.getPointerId(pi)
                    val cur = pointerKeys.get(id, -1)
                    if (cur < 0) continue
                    val xd = toDesignX(event.getX(pi)); val yd = toDesignY(event.getY(pi))
                    val ki = keyAt(xd, yd)
                    if (ki != cur) {
                        cancelHolds(id)
                        if (ki >= 0) { pointerKeys.put(id, ki); armHolds(keys[ki], id) }
                        else pointerKeys.delete(id)
                        changed = true
                    }
                }
                if (pressedSugg >= 0 && event.pointerCount > 0) {
                    val xd = toDesignX(event.getX(0)); val yd = toDesignY(event.getY(0))
                    if (suggAt(xd, yd) != pressedSugg) { pressedSugg = -1; changed = true }
                }
                if (changed) invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pi = event.actionIndex
                val id = event.getPointerId(pi)
                val uxd = toDesignX(event.getX(pi)); val uyd = toDesignY(event.getY(pi))
                if (id == modeTogPointerId) {
                    // item9-x2: UP before longPressMs (and never dragged
                    // off) still does the old prev/next; the hold already
                    // fired "tools" if it got there first.
                    handler.removeCallbacks(modeTogHoldRunnable)
                    if (!modeTogHoldConsumed) {
                        modeTogPendingDir?.let { dir -> listener?.onFeedback("key"); listener?.onToken(dir) }
                    }
                    modeTogPointerId = -1
                    modeTogPendingDir = null
                    return true
                }
                if (pressedSugg >= 0 && event.actionMasked == MotionEvent.ACTION_UP) onStripUp(uxd, uyd)
                val ki = pointerKeys.get(id, -1)
                if (ki >= 0 && ki < keys.size) {
                    val k = keys[ki]
                    val consumed = consumedPointers.get(id, false) ||
                        (k.kind == LandportKey.Kind.BKSP && delRepeated)
                    cancelHolds(id)
                    pointerKeys.delete(id)
                    if (!consumed) fireKey(k)
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelAllHolds()
                handler.removeCallbacks(modeTogHoldRunnable)
                modeTogPointerId = -1
                modeTogPendingDir = null
                pointerKeys.clear()
                pressedSugg = -1
                invalidate()
            }
        }
        return true
    }

    private fun onStripDown(xd: Float, yd: Float) {
        val si = suggAt(xd, yd)
        if (si >= 0 && suggestions.getOrNull(si) != null) { pressedSugg = si; invalidate() }
    }

    private fun onStripUp(xd: Float, yd: Float) {
        val si = suggAt(xd, yd)
        val word = if (si >= 0 && si == pressedSugg) suggestions.getOrNull(si) else null
        pressedSugg = -1
        if (word != null) {
            listener?.onFeedback("suggest")
            listener?.onSuggestionPicked(word, prefix)
            prefix = ""
            tail = " "
            shiftOn = false
            listener?.onPrefixChanged("")
        }
        invalidate()
    }

    private fun onCtrlTap() {
        ctrlArmed = !ctrlArmed; altArmed = false
        listener?.onFeedback("key")
        invalidate()
    }

    private fun onAltTap() {
        altArmed = !altArmed; ctrlArmed = false
        listener?.onFeedback("key")
        invalidate()
    }

    private fun onKeyDown(k: LandportKey, pointerId: Int) {
        when (k.kind) {
            LandportKey.Kind.BKSP -> listener?.onFeedback("del")
            LandportKey.Kind.SPACE -> listener?.onFeedback("space")
            LandportKey.Kind.ENTER -> listener?.onFeedback("enter")
            else -> listener?.onFeedback("key")
        }
        armHolds(k, pointerId)
    }

    /** The alt-character long press (row1 digit / row2 symbol / row3
     *  punctuation) and backspace auto-repeat — the minimal pieces of
     *  [NativeKeyboardView.armHolds], copied (no popup preview: `mkLPKey`
     *  never shows one either — see the class doc). */
    private fun armHolds(k: LandportKey, pointerId: Int) {
        handler.removeCallbacks(longPressRunnable)
        longPressPointer = -1
        consumedPointers.delete(pointerId)
        if (k.kind == LandportKey.Kind.BKSP && !delActive) startDelRepeat()
        if (k.kind == LandportKey.Kind.LETTER && k.alt != null) {
            longPressPointer = pointerId
            handler.postDelayed(longPressRunnable, longPressMs.toLong())
        }
    }

    private fun cancelHolds(pointerId: Int) {
        if (pointerId == longPressPointer) {
            handler.removeCallbacks(longPressRunnable)
            longPressPointer = -1
        }
        consumedPointers.delete(pointerId)
        stopDelRepeat()
    }

    private fun cancelAllHolds() {
        handler.removeCallbacks(longPressRunnable)
        longPressPointer = -1
        consumedPointers.clear()
        stopDelRepeat()
        handler.removeCallbacks(modeTogHoldRunnable)
        modeTogPointerId = -1
        modeTogPendingDir = null
    }

    private val longPressRunnable = Runnable {
        val id = longPressPointer
        if (id < 0) return@Runnable
        val ki = pointerKeys.get(id, -1)
        if (ki < 0 || ki >= keys.size) return@Runnable
        val k = keys[ki]
        val alt = k.alt ?: return@Runnable
        consumedPointers.put(id, true)
        listener?.onFeedback("key")
        commit(alt, breaksWord = !alt[0].isLetterOrDigit(), digit = alt[0].isDigit())
        invalidate()
    }

    private val delRunnable = object : Runnable {
        override fun run() {
            if (!delActive) return
            listener?.onBackspace()
            noteBackspace()
            delRepeated = true
            delCount++
            if (delCount >= DEL_MAX) { stopDelRepeat(); return }
            val interval = maxOf(DEL_FLOOR_MS, DEL_START_MS - delCount * DEL_STEP_MS)
            handler.postDelayed(this, interval)
        }
    }

    private val delStartRunnable = Runnable {
        if (!delActive) return@Runnable
        listener?.onFeedback("del")
        delCount = 0
        delRunnable.run()
    }

    private fun startDelRepeat() {
        stopDelRepeat()
        delActive = true
        delRepeated = false
        handler.postDelayed(delStartRunnable, DEL_HOLD_MS)
    }

    private fun stopDelRepeat() {
        delActive = false
        delCount = 0
        handler.removeCallbacks(delStartRunnable)
        handler.removeCallbacks(delRunnable)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Key actions — the minimal pieces of NativeKeyboardView.fireKey/commit,
    // adapted for landport's no-shift-key / no-sym-layer / one-shot-ctrl-alt
    // shape (see the class doc).
    // ─────────────────────────────────────────────────────────────────────

    private fun fireKey(k: LandportKey) {
        when (k.kind) {
            LandportKey.Kind.BKSP -> {
                listener?.onBackspace()
                noteBackspace()
                stopDelRepeat()
            }
            LandportKey.Kind.ENTER -> {
                fixLoneI()
                listener?.onEnter()
                prefix = ""; tail = "\n"
                autoCapFromTail()
                listener?.onPrefixChanged("")
            }
            LandportKey.Kind.SPACE -> commit(" ", breaksWord = true)
            LandportKey.Kind.LETTER -> {
                val base = k.label.lowercase()
                val ch0 = base.firstOrNull()
                when {
                    ctrlArmed && ch0 != null && ch0.isLetter() -> {
                        ctrlArmed = false; altArmed = false
                        listener?.onFeedback("key")
                        listener?.onCtrlCombo(ch0.lowercaseChar().toString())
                    }
                    altArmed && k.alt != null -> {
                        ctrlArmed = false; altArmed = false
                        commit(k.alt, breaksWord = !k.alt[0].isLetterOrDigit(), digit = k.alt[0].isDigit())
                    }
                    else -> commit(outputChar(k), breaksWord = false, digit = false)
                }
                invalidate()
            }
        }
    }

    private fun commit(ch: String, breaksWord: Boolean, digit: Boolean = false) {
        listener?.onChar(ch)
        tail = (tail + ch).takeLast(3)
        if (breaksWord || digit) {
            // item8-e: raised here too — this view duplicates the commit path
            // rather than sharing NativeKeyboardView's (see that hook's own
            // kdoc), so a hook fired only from the portrait board would make
            // any future autocorrect-on-word-boundary feature silently
            // portrait-only with no error anywhere.
            if (prefix.isNotEmpty()) { listener?.onWordFinalised(prefix, ch); prefix = ""; listener?.onPrefixChanged("") }
            autoCapFromTail()
        } else {
            prefix = WordPrefixRules.append(prefix, ch)
            listener?.onPrefixChanged(prefix)
        }
        invalidate()
    }

    private fun noteBackspace() {
        if (prefix.isNotEmpty()) {
            prefix = prefix.dropLast(1)
            listener?.onPrefixChanged(prefix)
        }
        if (tail.isNotEmpty()) tail = tail.dropLast(1)
    }

    /** keyboard.html's lone-"i" fix (NativeKeyboardView.fixLoneI, copied). */
    private fun fixLoneI() {
        if (!autocap || prefix != "i") return
        listener?.onBackspace()
        listener?.onChar("I")
        if (tail.isNotEmpty()) tail = tail.dropLast(1) + "I"
    }

    /** [WordPrefixRules.sentenceStartArmed]'s tail rule — same as
     *  [NativeKeyboardView.autoCapFromTail], minus the caps-lock branch (no
     *  shift key here, so there is no lock state to protect). */
    private fun autoCapFromTail() {
        if (!autocap) return
        val armed = tail.isEmpty() || tail.endsWith("\n") ||
            tail.endsWith(". ") || tail.endsWith("! ") || tail.endsWith("? ")
        if (armed != shiftOn) { shiftOn = armed; invalidate() }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Mounted child: the trackpad/trackball
    // ─────────────────────────────────────────────────────────────────────

    private val trackpadListener = object : NativeTrackpadListener {
        override fun onPointerDelta(dx: Int, dy: Int) {
            if (dx != 0 || dy != 0) listener?.onCursorMove(dx, dy)
        }
        override fun onClick(secondary: Boolean) { listener?.onCursorClick(secondary) }
        override fun onSelectWordTap() { listener?.onSelectWordTap() }
        override fun onSelectStart() { listener?.onSelectStart() }
        override fun onSelectDrag(granularity: String, steps: Int) {
            val dir = if (steps >= 0) 1 else -1
            repeat(kotlin.math.abs(steps)) { listener?.onSelectDrag(granularity, dir) }
        }
        override fun onDragEnd() { listener?.onSelectionDragEnd() }
        override fun onFeedback(type: String) { listener?.onFeedback(type) }
        // item7-c(4): landport has no edit-overlay mount point, so
        // [NativeTrackpad] itself is guarded (padChrome == PORTRAIT) to never
        // arm the long-press timer that would call this in the first place —
        // this override only exists to satisfy the interface and should never
        // actually fire. Kept as an explicit no-op (not a TODO/crash) so a
        // future landport overlay has an obvious call site to fill in.
        override fun onEditRequested() {}
    }

    override fun onDetachedFromWindow() {
        cancelAllHolds()
        pointerKeys.clear()
        boardClock.stop()
        super.onDetachedFromWindow()
    }

    /** item10-x2 — starts/stops the shared [BoardClock] frame loop exactly
     *  like NativeKeyboardView's own board-lighting sync: only while
     *  [keyLightFx] actually has motion to show (breathing/swirl, not
     *  reduced), so a static effect (gradient/none) or reduced-motion never
     *  keeps a Choreographer callback running for nothing. */
    private fun syncAnimationLoop() {
        if (keyLightFx.animating) boardClock.start(this) else boardClock.stop()
    }

    init {
        isHapticFeedbackEnabled = false
        isClickable = true
        isFocusable = false
        contentDescription = "Clackpad landscape keyboard"
        setWillNotDraw(false)

        trackpad.listener = trackpadListener
        addView(trackpad)

        applyPrefs(context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE))
    }
}
