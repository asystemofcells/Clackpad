package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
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
}

/**
 * The function/trackpad row above the letters: the ordered, user-configured
 * strip of icon tiles from Settings ▸ Trackpad Row, with the trackpad/
 * trackball slot dead-centre. Ported from keyboard.html's function-strip
 * builder (mkFicon / the BTN map / the placeZone layout math around line
 * 10637-10711 of keyboard.html) into one self-contained Canvas component.
 *
 * A ViewGroup, not a bare View, because 'pad' is a SLOT for a real child
 * view — the trackpad/orb another wave builds — not something this class
 * draws itself once [padView] is set. Every other token is drawn straight to
 * the Canvas, exactly like NativeKeyboardView draws its keys, and reported
 * through [NativeFunctionRowListener] on tap. A swipe across the whole row
 * (not one tile) comes out through [onRowSwipe] so the host can drive the
 * one_hand_gesture toggle keyboard.html implements with attachOneHandGesture.
 *
 * Reads the SAME "row_items" pref (via [KbConfig.rowItems], which already
 * carries the ROW_DEFAULT fallback and the legacy strip_order migration
 * keyboard.html itself does) plus "port_cursor" (drops the pad slot when
 * cursor control is off), "pad_gap_top"/"pad_gap_bottom" for vertical
 * padding, and the same colorway/key_style/primary_color/glow_color/
 * glyph_bright theming keys NativeKeyboardView reads, so the row looks like
 * part of the same keyboard rather than a bolted-on strip.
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
     * dead-centre, up-to-2-column cell keyboard.html's placeZone reserves for
     * it. Pass null to fall back to a placeholder tile (e.g. before the pad
     * component is wired in, or while the trackpad is disabled).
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
        const val ROW_DEFAULT = "shift,sym,emoji,tools,pad,clip,punct,ctrl,alt"

        /** Row content height floor: Android's own accessibility minimum, and
         *  this task's own "hit targets ≥48dp tall" requirement — never
         *  shrunk for gaps, landscape, or anything else. */
        private const val ROW_H_DP = 50f

        /** SettingsActivity's ROW_GLYPH — the printed face for every token
         *  except 'pad' and 'blank', which this view renders specially. Kept
         *  here (not imported from SettingsActivity, which is private) since
         *  a Canvas component has no drawable-icon set to draw from; short
         *  text stands in for the tools-panel icons SettingsActivity draws as
         *  real vector art in its row editor preview. */
        val GLYPH: Map<String, String> = mapOf(
            "shift" to "⇧", "sym" to "?123", "emoji" to "☺", "tools" to "⋯",
            "hand" to "✋", "punct" to ".,?", "ctrl" to "ctrl", "alt" to "alt",
            "collapse" to "⌄", "clip" to "CLIP", "gif" to "GIF", "ai" to "✦",
            "xform" to "Tt", "macro" to "●", "sticker" to "STK", "voice" to "MIC",
            "sign" to "SIGN", "pwgen" to "ID", "define" to "DEF"
        )
        /** Word-ish glyphs (SettingsActivity's ROW_WORDLIKE_GLYPHS) print
         *  smaller so multi-character labels fit the tile. */
        private val WORDLIKE = setOf(
            "sym", "punct", "ctrl", "alt", "clip", "gif", "xform",
            "sticker", "voice", "sign", "pwgen", "define"
        )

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

    // ── prefs mirror ─────────────────────────────────────────────────────
    private var tokens: List<String> = ROW_DEFAULT.split(",")
    private var colorway = "black"
    private var keyStyle = "soft"
    private var padGapTopUnits = 0
    private var padGapBottomUnits = 0
    private var glyphColor = Color.parseColor("#f2f2f2")
    private var glyphAlpha = 1.0f
    private var accent = Color.parseColor("#8E7BFF")
    private var modTop = Color.parseColor("#1B1B1B")
    private var modBot = Color.parseColor("#0A0A0A")

    // ── geometry, recomputed on width/pref change ───────────────────────
    private var rowH = 0f
    private var topPad = 0f
    private var botPad = 0f
    private var capRadius = 0f
    private val tiles = ArrayList<Tile>(10)
    private var padRect: RectF? = null
    private var hasPadSlot = false

    // ── paints ───────────────────────────────────────────────────────────
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // ── touch ────────────────────────────────────────────────────────────
    private var trackingPointerId = -1
    private var downX = 0f
    private var downY = 0f
    private var downTile = -1
    private var pressedTile = -1

    // ─────────────────────────────────────────────────────────────────────
    // Host API
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Re-read every pref this row honours. The host calls this wherever it
     * calls NativeKeyboardView.applyPrefs — on build and on every field
     * focus (there is no SharedPreferences listener anywhere in
     * HorizKeebService; see NativeKeyboardView's own applyPrefs doc).
     */
    fun applyPrefs(p: SharedPreferences) {
        tokens = parseTokens(KbConfig.rowItems(p))
        val portCursor = p.getString("port_cursor", "pad") ?: "pad"
        if (portCursor == "off") tokens = tokens.filter { it != "pad" }

        colorway = p.getString("colorway", "black") ?: "black"
        keyStyle = KbConfig.keyStyle(p)
        padGapTopUnits = p.getInt("pad_gap_top", 0).coerceIn(0, 120)
        padGapBottomUnits = p.getInt("pad_gap_bottom", 0).coerceIn(0, 120)
        glyphColor = parseColorOr(p.getString("primary_color", "#f2f2f2"), Color.parseColor("#f2f2f2"))
        glyphAlpha = p.getFloat("glyph_bright", 1.0f).coerceIn(0.3f, 1.0f)
        accent = parseColorOr(p.getString("glow_color", "#8E7BFF"), Color.parseColor("#8E7BFF"))
        buildPalette()
        requestLayout()
        invalidate()
    }

    private fun parseColorOr(s: String?, def: Int): Int =
        if (s.isNullOrBlank()) def else runCatching { Color.parseColor(s) }.getOrDefault(def)

    /** The same six-colorway approximation NativeKeyboardView.buildPalette
     *  uses for its modifier-key pair, so the row's tiles read as the same
     *  keyboard rather than a different theme bolted above it. */
    private fun buildPalette() {
        when (colorway) {
            "silver" -> { modTop = 0xFF373737.toInt(); modBot = 0xFF141414.toInt() }
            "violet" -> { modTop = 0xFF32286B.toInt(); modBot = 0xFF170F3C.toInt() }
            "forest" -> { modTop = 0xFF244028.toInt(); modBot = 0xFF0F1F11.toInt() }
            "red"    -> { modTop = 0xFF6E1F14.toInt(); modBot = 0xFF2E0A06.toInt() }
            "grey"   -> { modTop = 0xFF3E3E3E.toInt(); modBot = 0xFF1B1B1B.toInt() }
            else     -> { modTop = 0xFF1B1B1B.toInt(); modBot = 0xFF0A0A0A.toInt() }   // "black"
        }
        if (keyStyle == "stone") { modTop = blend(modTop, modBot, 0.55f); modBot = modTop }
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val u = 1f - t
        return Color.argb(255,
            (Color.red(a) * u + Color.red(b) * t).toInt().coerceIn(0, 255),
            (Color.green(a) * u + Color.green(b) * t).toInt().coerceIn(0, 255),
            (Color.blue(a) * u + Color.blue(b) * t).toInt().coerceIn(0, 255))
    }

    private fun withAlpha(c: Int, a: Float): Int =
        Color.argb((255 * a.coerceIn(0f, 1f)).toInt(), Color.red(c), Color.green(c), Color.blue(c))

    private fun radiusFor(h: Float, w: Float): Float = when (keyStyle) {
        "sharp"  -> dp(4f)
        "angled" -> dp(6f)
        "candy"  -> minOf(h, w) * 0.48f
        "jelly"  -> minOf(h, w) * 0.40f
        "holo"   -> dp(10f)
        "stone"  -> dp(7f)
        else     -> minOf(dp(11f), h * 0.24f)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Measurement + layout
    // ─────────────────────────────────────────────────────────────────────

    /**
     * keyboard.html's placeZone laid onto a 10-column grid the same width the
     * letter rows use (matching NativeKeyboardView's sidePad convention so
     * tiles line up under the same columns). pad_gap_top/bottom are design
     * units on keyboard.html's 1637-wide canvas, converted to real px the
     * same way NativeKeyboardView converts fret_h/row_gap/pad_gap_bottom —
     * this view's own width stands in for that design canvas.
     */
    private fun computeGeometry(w: Int) {
        rowH = dp(ROW_H_DP)
        topPad = (padGapTopUnits * w / 1637f).coerceIn(0f, dp(28f))
        botPad = (padGapBottomUnits * w / 1637f).coerceIn(0f, dp(28f))

        tiles.clear()
        padRect = null
        val sidePad = dp(3f)
        val usable = w - sidePad * 2f
        val colW = usable / 10f
        capRadius = radiusFor(rowH, colW)
        val top = topPad
        val bottom = topPad + rowH

        val (left, right, hasPad) = placeZones(tokens)
        hasPadSlot = hasPad

        fun placeZone(list: List<String>, zoneCol0: Int, zoneCols: Int) {
            val n = minOf(list.size, zoneCols)
            val startCol = zoneCol0 + (zoneCols - n) / 2f
            for (i in 0 until n) {
                val colX = sidePad + (startCol + i) * colW
                tiles.add(Tile(list[i], RectF(colX, top, colX + colW, bottom)))
            }
        }

        if (hasPad) {
            placeZone(left, 0, 4)
            placeZone(right, 6, 4)
            val padColX = sidePad + 4 * colW
            padRect = RectF(padColX, top, padColX + colW * 2f, bottom)
        } else {
            placeZone(left, 0, 10)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (w > 0) computeGeometry(w)
        val h = (topPad + rowH + botPad).toInt()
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
        for ((i, tile) in tiles.withIndex()) drawTile(canvas, tile, i == pressedTile)
        if (hasPadSlot && padView == null) padRect?.let { drawPadPlaceholder(canvas, it) }
    }

    private fun drawTile(canvas: Canvas, tile: Tile, pressed: Boolean) {
        if (tile.token == "blank") return   // deliberately empty — a gap, not a button
        val r = tile.rect
        val ins = dp(2.2f)
        val cap = RectF(r.left + ins, r.top + ins, r.right - ins, r.bottom - ins)
        val drop = if (pressed) dp(1.2f) else 0f
        val rr = RectF(cap.left, cap.top + drop, cap.right, cap.bottom + drop)

        capPaint.shader = null
        capPaint.color = if (pressed) blend(modBot, Color.BLACK, 0.30f)
            else run {
                val sh = LinearGradient(0f, rr.top, 0f, rr.bottom, modTop, modBot, Shader.TileMode.CLAMP)
                capPaint.shader = sh
                Color.WHITE
            }
        canvas.drawRoundRect(rr, capRadius, capRadius, capPaint)
        capPaint.shader = null

        // Active-state underline, same idiom as NativeKeyboardView's modifier
        // keys — a faint accent bar so the row reads consistently themed
        // rather than a set of plain buttons.
        linePaint.color = withAlpha(accent, 0.28f)
        canvas.drawRect(rr.left + capRadius, rr.bottom - dp(2f), rr.right - capRadius, rr.bottom - dp(0.8f), linePaint)

        val label = GLYPH[tile.token] ?: tile.token
        if (label.isNotEmpty()) {
            glyphPaint.color = withAlpha(glyphColor, glyphAlpha)
            glyphPaint.textSize = glyphSizeFor(tile.token, label, rr.width())
            drawCentered(canvas, label, rr, glyphPaint)
        }
    }

    /** Before the host wires a real trackpad view in — or with the trackpad
     *  disabled and no view supplied — a plain crosshair card so the slot
     *  never reads as a rendering bug. */
    private fun drawPadPlaceholder(canvas: Canvas, r: RectF) {
        val ins = dp(2.2f)
        val rr = RectF(r.left + ins, r.top + ins, r.right - ins, r.bottom - ins)
        capPaint.shader = null
        capPaint.color = blend(modTop, Color.BLACK, 0.25f)
        canvas.drawRoundRect(rr, capRadius, capRadius, capPaint)
        edgePaint.shader = null
        edgePaint.color = withAlpha(accent, 0.35f)
        edgePaint.strokeWidth = dp(1.2f)
        canvas.drawRoundRect(rr, capRadius, capRadius, edgePaint)
        val cx = rr.centerX(); val cy = rr.centerY()
        val armLen = minOf(rr.width(), rr.height()) * 0.16f
        linePaint.color = withAlpha(accent, 0.55f)
        canvas.drawLine(cx - armLen, cy, cx + armLen, cy, linePaint.apply { strokeWidth = dp(1.4f) })
        canvas.drawLine(cx, cy - armLen, cx, cy + armLen, linePaint)
        val dotR = dp(1.6f)
        canvas.drawCircle(cx, cy, dotR, capPaint.apply { color = withAlpha(accent, 0.85f) })
    }

    private fun glyphSizeFor(token: String, label: String, width: Float): Float {
        val base = if (token in WORDLIKE) rowH * 0.24f else rowH * 0.42f
        glyphPaint.textSize = base
        val avail = width - dp(6f)
        val wNeeded = glyphPaint.measureText(label)
        return if (wNeeded > avail && wNeeded > 0f) base * (avail / wNeeded) else base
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
                downTile = tileAt(downX, downY)
                pressedTile = downTile
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx); val y = event.getY(idx)
                val moved = abs(x - downX) > dp(16f) || abs(y - downY) > dp(16f)
                val newPressed = if (moved) -1 else downTile
                if (newPressed != pressedTile) { pressedTile = newPressed; invalidate() }
            }
            MotionEvent.ACTION_UP -> {
                if (trackingPointerId < 0) { reset(); return true }
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) { reset(); return true }
                val x = event.getX(idx); val y = event.getY(idx)
                val dx = x - downX; val dy = y - downY
                val slop = dp(16f)
                if (abs(dx) > dp(40f) && abs(dx) > abs(dy) * 1.5f) {
                    onRowSwipe?.invoke(if (dx > 0) "right" else "left")
                } else if (abs(dx) < slop && abs(dy) < slop) {
                    val ti = tileAt(x, y)
                    if (ti >= 0 && ti == downTile) listener?.onToken(tiles[ti].token)
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun reset() {
        trackingPointerId = -1
        downTile = -1
        pressedTile = -1
        invalidate()
    }

    init {
        isClickable = true
        isFocusable = false
        contentDescription = "Clackpad function row"
        setWillNotDraw(false)
        // Sane defaults even if a caller never pushes prefs; the host
        // re-applies them on every build and every field focus, same as
        // NativeKeyboardView.
        applyPrefs(context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE))
    }
}
