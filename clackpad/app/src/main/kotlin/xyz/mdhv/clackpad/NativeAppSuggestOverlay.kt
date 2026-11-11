package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * R10-11 ("if a person has typed in a number... and selects it, show
 * floating app suggestions above the respective keys for defaults like p
 * for phone, w for whatsapp, m for sms/messages, t for telegram, s for
 * signal... on the frets, show the app icons"): five small floating chips,
 * each hovering just above the on-screen P/W/M/T/S key, offering a one-tap
 * launch into the matching app for the phone number the user just
 * selected. See [SmartActionDetector.appLaunchChips] for the trigger/URI
 * side of this feature (a pure, Android-free port of the "reuse the phone
 * regex" + "reuse the tel: builder" requirements) and
 * [HorizKeebService.onUpdateSelection] for where a live text SELECTION
 * (not the existing realBefore-based smart chip's cursor-adjacent window)
 * turns into a call to [NativeKeyboardView.showAppSuggestOverlay].
 *
 * Modeled on [NativeQuickPullOverlay]'s SHAPE — a plain [View] the host
 * mounts as one more full-bounds child, driven purely through setter calls,
 * never touching an InputConnection or SharedPreferences itself — but this
 * overlay is deliberately INTERACTIVE where that one is a passive veil: it
 * hit-tests its own five chip circles in [onTouchEvent] and reports a tap
 * back out through [listener], the same "host decides, view only displays
 * and reports" split every other mounted child in this file (trackpad,
 * function row, edit overlay) already uses.
 *
 * POSITIONING: [NativeKeyboardView] mounts this to cover its OWN full
 * measured bounds (0,0 to that view's width/height), not just the board's
 * centred sub-rect [NativeEditOverlay]/[NativeQuickPullOverlay] use for
 * their board-relative veils — specifically so this class's own canvas
 * coordinate space is IDENTICAL to what
 * [NativeKeyboardView.letterKeyScreenCenter] returns, with no further
 * xOffset conversion required on either side of [centerProvider]. A chip
 * simply asks that accessor for its key's live centre on every draw/touch,
 * so a skin change, cap-size change or rotation that moves the board's own
 * scale/xOffset moves the chip with it automatically — this class never
 * re-derives key geometry itself.
 */
class NativeAppSuggestOverlay @JvmOverloads constructor(
    context: Context
) : View(context) {

    /** Which glyph [onDraw] paints inside a chip — a fixed, cheap
     *  canvas-drawn shape per app kind (no new drawable resources, per the
     *  R10-11 spec: "simple canvas-drawn shapes... are fine"). */
    enum class Icon { PHONE, CHAT, ENVELOPE, PLANE, SHIELD }

    /** One floating chip: [key] is the LOWER-CASE letter key this floats
     *  above (resolved through [centerProvider] fresh on every draw/touch,
     *  never cached — see the class doc), [icon] is what [onDraw] paints,
     *  and [uri] is exactly what [listener] receives on a tap — already the
     *  final `tel:`/`https://wa.me/`/`sms:`/`https://t.me/`/
     *  `https://signal.me/` URI from [SmartActionDetector.appLaunchChips],
     *  this view never builds or edits a URI itself. */
    data class Chip(val key: Char, val icon: Icon, val uri: String)

    fun interface Listener {
        fun onAppSuggestTap(uri: String)
    }

    var listener: Listener? = null

    /** [NativeKeyboardView.letterKeyScreenCenter] — supplied by the host
     *  rather than this class reaching into [NativeKeyboardView] directly,
     *  the same decoupling [NativeFunctionRow.onRowSwipe] and friends use
     *  for their own host callbacks. `null` for a key the CURRENT layer
     *  doesn't have live right now (e.g. a symbol layer) — such a chip is
     *  simply skipped by both [onDraw] and [onTouchEvent], never a crash. */
    var centerProvider: ((Char) -> PointF?)? = null

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    /** How far above the key's own centre a chip floats ("above the
     *  keys... on the frets" per the request) — clears a full-size keycap's
     *  own half-height at every `cap_size` pref this codebase allows
     *  (0.75x-1.15x, see [NativeKeyboardView.applyPrefs]), so the chip never
     *  overlaps the keycap it's labelling. */
    private val chipLiftDp = 34f
    private val chipRadiusDp = 15f

    private var chips: List<Chip> = emptyList()

    /** [NativeKeyboardView.showAppSuggestOverlay]/`hideAppSuggestOverlay`'s
     *  own display half — the detection/dismissal RULES live entirely on
     *  the host side (matches [NativeQuickPullOverlay.show]/[hide]'s own
     *  "purely a display surface" contract). */
    fun show(chips: List<Chip>) {
        this.chips = chips
        downChip = null
        visibility = VISIBLE
        invalidate()
    }

    fun hide() {
        chips = emptyList()
        downChip = null
        visibility = GONE
    }

    // ── paints ───────────────────────────────────────────────────────────
    private val chipFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 30, 30, 36) }
    private val chipStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.argb(130, 255, 255, 255)
    }
    private val glyphStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }
    private val glyphFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val glyphCutoutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.argb(235, 30, 30, 36)   // same as chipFillPaint — an inline "cutout" line
    }

    /** [Chip.key]'s live centre (via [centerProvider]), lifted by
     *  [chipLiftDp] — the ONE place both [onDraw] and [onTouchEvent]
     *  resolve a chip's position, so painting and hit-testing can never
     *  disagree even if the board re-scales mid-gesture. */
    private fun chipCenter(chip: Chip): PointF? {
        val p = centerProvider?.invoke(chip.key) ?: return null
        return PointF(p.x, p.y - dp(chipLiftDp))
    }

    override fun onDraw(canvas: Canvas) {
        val r = dp(chipRadiusDp)
        for (chip in chips) {
            val c = chipCenter(chip) ?: continue
            canvas.drawCircle(c.x, c.y, r, chipFillPaint)
            canvas.drawCircle(c.x, c.y, r, chipStrokePaint)
            drawIcon(canvas, chip.icon, c.x, c.y, r * 0.52f)
        }
    }

    /** Every glyph is drawn inside a `[-s,s]` box centred on `(cx,cy)` —
     *  simple canvas primitives only (per the R10-11 spec's "no new
     *  drawable resources"), just legible enough at chip size to tell the
     *  five apps apart at a glance. */
    private fun drawIcon(canvas: Canvas, icon: Icon, cx: Float, cy: Float, s: Float) {
        when (icon) {
            Icon.PHONE -> {
                // A classic diagonal handset: two rounded "ear/mouth" pads
                // joined by a short bar, rotated -45°.
                canvas.save()
                canvas.rotate(-45f, cx, cy)
                canvas.drawRoundRect(RectF(cx - s, cy - s * 1.5f, cx + s, cy - s * 0.35f), s * 0.45f, s * 0.45f, glyphFillPaint)
                canvas.drawRoundRect(RectF(cx - s, cy + s * 0.35f, cx + s, cy + s * 1.5f), s * 0.45f, s * 0.45f, glyphFillPaint)
                canvas.drawLine(cx, cy - s * 0.35f, cx, cy + s * 0.35f, glyphStrokePaint)
                canvas.restore()
            }
            Icon.CHAT -> {
                // A speech-bubble body with a small tail — WhatsApp-style.
                canvas.drawRoundRect(RectF(cx - s, cy - s * 0.85f, cx + s, cy + s * 0.55f), s * 0.55f, s * 0.55f, glyphFillPaint)
                val tail = Path().apply {
                    moveTo(cx - s * 0.35f, cy + s * 0.55f)
                    lineTo(cx - s * 0.65f, cy + s * 1.15f)
                    lineTo(cx + s * 0.05f, cy + s * 0.55f)
                    close()
                }
                canvas.drawPath(tail, glyphFillPaint)
            }
            Icon.ENVELOPE -> {
                // A rounded envelope with an inline "flap" cutout drawn in
                // the chip's own fill colour so it reads as a notch, not a
                // second overlapping shape.
                val rect = RectF(cx - s, cy - s * 0.72f, cx + s, cy + s * 0.72f)
                canvas.drawRoundRect(rect, s * 0.22f, s * 0.22f, glyphFillPaint)
                val flap = Path().apply {
                    moveTo(rect.left + s * 0.12f, rect.top + s * 0.12f)
                    lineTo(cx, cy + s * 0.12f)
                    lineTo(rect.right - s * 0.12f, rect.top + s * 0.12f)
                }
                canvas.drawPath(flap, glyphCutoutPaint)
            }
            Icon.PLANE -> {
                // A paper-plane silhouette — Telegram's own mark, simplified.
                val plane = Path().apply {
                    moveTo(cx - s, cy + s * 0.55f)
                    lineTo(cx + s, cy - s * 0.75f)
                    lineTo(cx + s * 0.08f, cy + s * 0.12f)
                    lineTo(cx + s * 0.32f, cy + s * 0.75f)
                    lineTo(cx - s * 0.18f, cy + s * 0.30f)
                    close()
                }
                canvas.drawPath(plane, glyphFillPaint)
            }
            Icon.SHIELD -> {
                // A rounded shield outline — Signal's own mark, simplified.
                val shield = Path().apply {
                    moveTo(cx, cy - s * 1.0f)
                    lineTo(cx + s * 0.82f, cy - s * 0.52f)
                    lineTo(cx + s * 0.82f, cy + s * 0.22f)
                    quadTo(cx + s * 0.82f, cy + s * 0.90f, cx, cy + s * 1.10f)
                    quadTo(cx - s * 0.82f, cy + s * 0.90f, cx - s * 0.82f, cy + s * 0.22f)
                    lineTo(cx - s * 0.82f, cy - s * 0.52f)
                    close()
                }
                canvas.drawPath(shield, glyphFillPaint)
            }
        }
    }

    /** The chip [ACTION_DOWN] landed on, so [ACTION_UP] fires the SAME chip
     *  it went down on even if a live layer change moved the others — a
     *  plain click contract, same reasoning as
     *  [NativeFunctionRow]'s own per-pointer tile tracking. */
    private var downChip: Chip? = null

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val hitR = dp(chipRadiusDp) * 1.3f   // a bit larger than the drawn circle — easier to land a tap
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = chips.firstOrNull { chip ->
                    val c = chipCenter(chip)
                    c != null && hypot((event.x - c.x).toDouble(), (event.y - c.y).toDouble()) <= hitR
                }
                downChip = hit
                hit != null
            }
            MotionEvent.ACTION_UP -> {
                val chip = downChip
                downChip = null
                if (chip != null) {
                    val c = chipCenter(chip)
                    val within = c != null && hypot((event.x - c.x).toDouble(), (event.y - c.y).toDouble()) <= hitR
                    // R10-11 spec item 5 — dismiss right after a tap. Left to
                    // the HOST's own [listener] callback (which calls back
                    // into [NativeKeyboardView.hideAppSuggestOverlay]) rather
                    // than this view hiding itself here — that method is the
                    // ONE place the host's `appSuggestVisible`/
                    // `appSuggestShownFor` bookkeeping is kept in sync with
                    // what's actually on screen; hiding directly from here
                    // too would leave that bookkeeping stale (a repeat
                    // selection of the SAME number would then no-op past
                    // [NativeKeyboardView.showAppSuggestOverlay]'s own
                    // same-text guard and never reappear).
                    if (within) listener?.onAppSuggestTap(chip.uri)
                    true
                } else {
                    false
                }
            }
            MotionEvent.ACTION_CANCEL -> { downChip = null; true }
            else -> downChip != null
        }
    }
}
