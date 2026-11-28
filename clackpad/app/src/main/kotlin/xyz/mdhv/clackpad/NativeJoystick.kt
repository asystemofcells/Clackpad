package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * item9 — the analog joystick cursor mode (`port_cursor=="joystick"`),
 * ported from keyboard.html's `attachJoystick`/`buildJoystickDOM`
 * (~8365-8453) and its `.cpjoy.jstyle` CSS (~2563-2674): deflect the nub to
 * steer the caret continuously, faster the further past a small dead-zone,
 * snapping back on release. A stationary long-press (tracked against the
 * INITIAL touch point, not the stick's own deflection — a deliberate steer
 * must never get mistaken for a long-press hold) opens the same edit-mode
 * overlay [NativeTrackpad]'s own long-press does. Speed scales with the
 * Sensitivity slider ([TrackpadMath.sensitivity] — the same `pad_sens` pref
 * the pad/orb use, per SettingsActivity's "Cursor Feel" section).
 *
 * Deliberately reuses [NativeTrackpadListener] rather than a bespoke
 * interface: the joystick only ever needs [NativeTrackpadListener.onPointerDelta]
 * (already-resolved whole steps, exactly what `bridge.moveCursor`/
 * `moveCursorVert` are in the JS), [onFeedback] and [onEditRequested] — no
 * click/select-drag ("Colour/ring picker and select-gestures are hidden for
 * the joystick" — commit f3bcb94 introducing this mode). That means
 * [NativeKeyboardView] hands this the SAME listener object [NativeTrackpad]
 * already uses, with zero new host-side wiring.
 *
 * VISUAL SCOPE (reported, not silently cut): keyboard.html's own
 * `.cpjoy-housing`/`.cpjoy-bowl`/`.cpjoy-knob` CSS (~2545-2561, "silver
 * bezel, glossy bowl, dark thumb-nub") turns out to be DEAD CODE —
 * `orbEl.className` is unconditionally overwritten to
 * `buildJoystickDOM(...).cls` (keyboard.html:10516-10517), so that base
 * markup is never actually instantiated in a real browser DOM; the six
 * `jstyle` skins in [JoystickSkins] ARE the real, always-live visual
 * reference. This draws ONE generic zone/nub/four-chevron layout recoloured
 * per skin from that CSS's own gradient stops, PLUS a generic top/bottom
 * bevel on the zone and nub ([drawBevel] — round6 item2, approximating the
 * inset-highlight/inset-shadow box-shadow pair every real `.js-*` rule
 * carries, which the flat 3-stop gradients alone don't sell) and, for
 * reactor only, its own bottom-lit "well" glow ([JoystickSkin.wellGlow]).
 * Still NOT each skin's exact layered art (metal's rivet dots, halo's outer
 * white/inner black rings, chrome's conic-gradient knurling) — see
 * [JoystickSkins]'s own doc. [drawStalk] is NEW, not ported: none of the
 * `.js-*` CSS defines a shaft between the zone and the nub (verified against
 * every skin's own rule block) — added because a deflected nub with nothing
 * joining it to the socket read, per the R6 report, as a stick missing its
 * stick.
 */
class NativeJoystick @JvmOverloads constructor(
    context: Context
) : View(context) {

    /** Reused from [NativeTrackpad] — see class doc for why. */
    var listener: NativeTrackpadListener? = null

    /** Mirrors [NativeTrackpad.screenReaderOn]'s own TalkBack-conflict guard:
     *  a screen-reader user gets no long-press-to-edit-mode ambush. */
    var screenReaderOn: Boolean = false

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    private var skin: JoystickSkin = JoystickSkins.ANALOG
    private var padSens = 1f

    fun setStyle(joyStyle: String?) { skin = JoystickSkins.byId(joyStyle); invalidate() }
    fun setSensitivity(padSensPref: Float?) { padSens = TrackpadMath.sensitivity(padSensPref) }

    // ── gesture state — mirrors attachJoystick's own closure vars exactly ──
    private var pointerId = -1
    private var active = false
    private var ccx = 0f
    private var ccy = 0f
    private var r = 1f
    private var nx = 0f
    private var ny = 0f
    private var accX = 0f
    private var accY = 0f

    /** Current nub offset from centre, DEVICE px (unlike the JS this never
     *  needs a separate kit-space unit conversion — everything here is
     *  already drawn in real px). */
    private var nubDx = 0f
    private var nubDy = 0f

    private var chevUp = false
    private var chevDown = false
    private var chevLeft = false
    private var chevRight = false

    // long-press-to-edit-mode, tracked against the INITIAL touch point.
    private var lpFired = false
    private var lpMoved = false
    private var lpStartX = 0f
    private var lpStartY = 0f
    private val handler = Handler(Looper.getMainLooper())
    private val longPressMs = 550L // attachJoystick's own LP_MS

    private val longPressRunnable = Runnable {
        if (!active || lpMoved) return@Runnable
        lpFired = true
        nx = 0f; ny = 0f; accX = 0f; accY = 0f
        place(0f, 0f)
        listener?.onFeedback("action")
        listener?.onEditRequested()
    }

    /** `loop()` — a per-frame (~60fps) accumulator drain, exactly like the
     *  JS's own requestAnimationFrame loop: past the 0.18 dead-zone, speed
     *  ramps with `pow((mag-0.18)/0.82,1.4)`, scaled by [padSens]. */
    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!active) return
            val mag = hypot(nx, ny)
            if (mag > 0.18f) {
                val sp = (((mag - 0.18f) / 0.82f).toDouble().pow(1.4)).toFloat()
                val rate = 0.5f * padSens
                accX += (nx / mag) * sp * rate
                accY += (ny / mag) * sp * rate
                var dxSteps = 0
                while (abs(accX) >= 1f) { val s = if (accX > 0f) 1 else -1; dxSteps += s; accX -= s }
                var dySteps = 0
                while (abs(accY) >= 1f) { val s = if (accY > 0f) 1 else -1; dySteps += s; accY -= s }
                if (dxSteps != 0 || dySteps != 0) listener?.onPointerDelta(dxSteps, dySteps)
            }
            handler.postDelayed(this, 16L)
        }
    }

    /** `place(dx,dy)` — updates the drawn nub offset and the four chevrons'
     *  active state (deflection-past-0.16, a DIFFERENT threshold from the
     *  0.18 speed dead-zone — keyboard.html keeps these two separate, and so
     *  does this). */
    private fun place(dx: Float, dy: Float) {
        nubDx = dx; nubDy = dy
        val tx = if (r > 0f) dx / r else 0f
        val ty = if (r > 0f) dy / r else 0f
        chevRight = tx > 0.16f; chevLeft = tx < -0.16f
        chevDown = ty > 0.16f; chevUp = ty < -0.16f
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointerId = event.getPointerId(0)
                active = true
                ccx = width / 2f; ccy = height / 2f
                r = max(1f, width * 0.30f)
                listener?.onFeedback("trackball")
                lpFired = false; lpMoved = false
                lpStartX = event.x; lpStartY = event.y
                handler.removeCallbacks(longPressRunnable)
                if (!screenReaderOn) handler.postDelayed(longPressRunnable, longPressMs)
                handler.removeCallbacks(tickRunnable)
                handler.post(tickRunnable)
                moveTo(event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> {
                if (pointerId < 0) return true
                val idx = event.findPointerIndex(pointerId)
                if (idx < 0) return true
                moveTo(event.getX(idx), event.getY(idx))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> end()
        }
        return true
    }

    private fun moveTo(x: Float, y: Float) {
        if (!active || lpFired) return
        var dx = x - ccx; var dy = y - ccy
        val m = hypot(dx, dy)
        if (m > r) { dx *= r / m; dy *= r / m }
        place(dx, dy)
        nx = if (r > 0f) dx / r else 0f
        ny = if (r > 0f) dy / r else 0f
        if (hypot(x - lpStartX, y - lpStartY) > dp(10f)) { lpMoved = true; handler.removeCallbacks(longPressRunnable) }
    }

    /** The view left the screen mid-gesture (keyboard hidden, panel swapped): the 16 ms steering loop and the long
     *  press must not outlive it and keep moving the user's caret. */
    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        active = false; pointerId = -1; lpFired = false
        nx = 0f; ny = 0f; accX = 0f; accY = 0f
        nubDx = 0f; nubDy = 0f
        super.onDetachedFromWindow()
    }

    private fun end() {
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(tickRunnable)
        if (!active) { lpFired = false; return }
        active = false
        pointerId = -1
        nx = 0f; ny = 0f; accX = 0f; accY = 0f
        lpFired = false
        springBack()
    }

    /** CSS's own release transition is `transform .13s cubic-bezier(.34,1.56,
     *  .64,1)` — a springy ease-out. A handful of decayed Handler frames
     *  reproduces the FEEL (a quick snap that decelerates, not an instant
     *  jump-to-centre) without pulling in a full animator/interpolator
     *  dependency for one release effect. */
    private fun springBack() {
        val fromX = nubDx; val fromY = nubDy
        if (fromX == 0f && fromY == 0f) return
        val steps = 6
        var i = 0
        val runnable = object : Runnable {
            override fun run() {
                i++
                if (i >= steps) { place(0f, 0f); return }
                val t = i / steps.toFloat()
                val remaining = (1f - t) * (1f - t) // ease-out
                place(fromX * remaining, fromY * remaining)
                handler.postDelayed(this, 12L)
            }
        }
        handler.post(runnable)
    }

    // ── drawing ──────────────────────────────────────────────────────────
    private val zonePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val nubPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chevPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chevPath = Path()
    private val bevelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val stalkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stalkPath = Path()

    private fun withAlpha(color: Int, alpha: Float) =
        Color.argb((alpha * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f; val cy = h / 2f
        // .js-zone is ~68% of the 236px kit stage on every skin (158-174px) —
        // reproduced here as a fixed fraction of this view's own size.
        val zoneR = min(w, h) * 0.5f * 0.72f

        zonePaint.shader = RadialGradient(
            cx, cy - zoneR * 0.30f, zoneR * 1.4f,
            intArrayOf(skin.zoneHi, skin.zoneMid, skin.zoneLo),
            floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, zoneR, zonePaint)
        drawBevel(canvas, cx, cy, zoneR, 1f)

        drawChevrons(canvas, cx, cy, zoneR)

        // `.funnel`/`.well`/`.ring-k`+`.ring-m` — 0+ concentric layers,
        // OUTER to INNER, fixed at dead-centre (unlike the nub, these never
        // carry `transform:translate(var(--dx),var(--dy))` in the CSS).
        for (ring in skin.rings) {
            val ringR = zoneR * ring.radiusRatio
            zonePaint.shader = RadialGradient(
                cx, cy - ringR * 0.25f, ringR * 1.3f,
                intArrayOf(ring.hi, ring.mid, ring.lo),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, ringR, zonePaint)
        }
        zonePaint.shader = null

        // item9 audit follow-up — `.js-reactor .well`'s own
        // `repeating-linear-gradient(90deg,…0px,…2px,…4px,…6px)` grille,
        // painted UNDER the well's bottom-lit glow (CSS background layers
        // paint first-listed-on-top; the glow radial-gradient is listed
        // before the repeating one) so the glow still washes over it.
        if (skin.grille) {
            val ringR = zoneR * (skin.rings.firstOrNull()?.radiusRatio ?: 0.6f)
            drawGrille(canvas, cx, cy, ringR)
        }

        // round6 item2 — `.js-reactor .well`'s own bottom-lit highlight
        // (`radial-gradient(62% 64% at 50% 96%, rgba(255,248,236,.95)…)`),
        // the warm "glow" that's the single most recognisable thing about
        // this skin's thumbnail and was missing entirely (the innermost
        // [ring]'s 3-stop model above has no room for a SECOND, off-centre
        // gradient). Only [JoystickSkin.wellGlow]-bearing skins (reactor)
        // pay for this extra layer.
        skin.wellGlow?.let { glow ->
            val ringR = zoneR * (skin.rings.firstOrNull()?.radiusRatio ?: 0.6f)
            val gcy = cy + ringR * 0.55f
            zonePaint.shader = RadialGradient(
                cx, gcy, ringR * 0.85f,
                intArrayOf(withAlpha(glow, 0.95f), withAlpha(glow, 0.35f), Color.TRANSPARENT),
                floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, ringR, zonePaint)
            zonePaint.shader = null
        }

        val nubR = zoneR * skin.nubRatio
        val ncx = cx + nubDx; val ncy = cy + nubDy
        drawStalk(canvas, cx, cy, nubR)
        nubPaint.shader = RadialGradient(
            ncx - nubR * 0.15f, ncy - nubR * 0.35f, nubR * 1.3f,
            intArrayOf(skin.nubHi, skin.nubMid, skin.nubLo),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(ncx, ncy, nubR, nubPaint)
        nubPaint.shader = null
        drawBevel(canvas, ncx, ncy, nubR, 0.8f)
        // item9 audit follow-up — `.js-metal .dot.d-t/.d-b/.d-l/.d-r`, four
        // small rivets on the metal skins' nub, drawn last (CSS: children of
        // `.js-nub`, so painted on top of it) and translating WITH the nub
        // (ncx/ncy already carry the deflection, same as the CSS's dots
        // which are literal DOM children of `.js-nub`).
        if (skin.rivets) drawRivets(canvas, ncx, ncy, nubR)
    }

    private val grillePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val grilleClip = Path()

    /** `.js-reactor .well`'s `repeating-linear-gradient(90deg,
     *  rgba(150,96,50,0) 0px, rgba(158,102,54,.6) 2px,
     *  rgba(70,44,24,.28) 4px, rgba(158,102,54,0) 6px)` — a 6kit-px-period
     *  vertical hairline pattern (a 90deg CSS gradient runs left-to-right, so
     *  its bands read as vertical stripes) clipped to the well's own circle.
     *  Approximated as two thin vertical strokes per period (one at each of
     *  the gradient's two non-transparent stops) rather than resampling the
     *  4-stop ramp pixel-by-pixel — cheap, and the two colours are what the
     *  eye actually picks out as the "grille" look. */
    private fun drawGrille(canvas: Canvas, cx: Float, cy: Float, ringR: Float) {
        if (ringR <= 0f) return
        val pitch = ringR * 2f * (6f / 126f)
        if (pitch <= 0f) return
        grillePaint.strokeWidth = pitch * 0.32f
        canvas.save()
        grilleClip.reset()
        grilleClip.addCircle(cx, cy, ringR, Path.Direction.CW)
        canvas.clipPath(grilleClip)
        val orange = withAlpha(Color.rgb(0x9e, 0x66, 0x36), 0.6f)
        val dark = withAlpha(Color.rgb(0x46, 0x2c, 0x18), 0.28f)
        var x = cx - ringR - pitch
        val xEnd = cx + ringR + pitch
        while (x < xEnd) {
            grillePaint.color = orange
            canvas.drawLine(x + pitch * 2f / 6f, cy - ringR, x + pitch * 2f / 6f, cy + ringR, grillePaint)
            grillePaint.color = dark
            canvas.drawLine(x + pitch * 4f / 6f, cy - ringR, x + pitch * 4f / 6f, cy + ringR, grillePaint)
            x += pitch
        }
        canvas.restore()
    }

    private val rivetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0xcd, 0xd0, 0xd4) }

    /** `.js-metal .dot.d-t/.d-b/.d-l/.d-r` — four 7px rivets at
     *  top/bottom/left/right of the 62px nub box (27%/73% of it, i.e. 23% of
     *  the nub's diameter off-centre each way). */
    private fun drawRivets(canvas: Canvas, ncx: Float, ncy: Float, nubR: Float) {
        val offset = nubR * (0.46f) // (73-50)% of the nub DIAMETER = 0.23*2*nubR
        val dotR = nubR * (3.5f / 31f) // 7px dot on a 62px(=2*31) nub, in kit px
        canvas.drawCircle(ncx, ncy - offset, dotR, rivetPaint)
        canvas.drawCircle(ncx, ncy + offset, dotR, rivetPaint)
        canvas.drawCircle(ncx - offset, ncy, dotR, rivetPaint)
        canvas.drawCircle(ncx + offset, ncy, dotR, rivetPaint)
    }

    private fun drawChevrons(canvas: Canvas, cx: Float, cy: Float, zoneR: Float) {
        val len = zoneR * 0.30f
        val half = zoneR * 0.17f
        val gap = zoneR * 0.12f

        fun tri(on: Boolean, apexX: Float, apexY: Float, baseAx: Float, baseAy: Float, baseBx: Float, baseBy: Float) {
            chevPaint.color = if (on) skin.accent else skin.chevRest
            chevPath.reset()
            chevPath.moveTo(apexX, apexY)
            chevPath.lineTo(baseAx, baseAy)
            chevPath.lineTo(baseBx, baseBy)
            chevPath.close()
            canvas.drawPath(chevPath, chevPaint)
        }

        tri(chevUp, cx, cy - zoneR - gap, cx - half, cy - zoneR - gap + len, cx + half, cy - zoneR - gap + len)
        tri(chevDown, cx, cy + zoneR + gap, cx - half, cy + zoneR + gap - len, cx + half, cy + zoneR + gap - len)
        tri(chevLeft, cx - zoneR - gap, cy, cx - zoneR - gap + len, cy - half, cx - zoneR - gap + len, cy + half)
        tri(chevRight, cx + zoneR + gap, cy, cx + zoneR + gap - len, cy - half, cx + zoneR + gap - len, cy + half)
    }

    /** round6 item2 — every `.js-zone`/`.js-nub` in keyboard.html carries an
     *  inset highlight-then-shadow box-shadow pair (e.g. metal's `inset 0 2px
     *  3px rgba(255,255,255,.9), inset 0 -6px 12px rgba(0,0,0,.13)`), the
     *  "glossy dome" cue a flat 3-stop radial fill alone doesn't sell — it's
     *  the biggest reason the plain generic layout reads as flatter/cheaper
     *  than its thumbnail. Approximated the same way [NativeTrackpad]'s own
     *  glow does — a couple of soft, partially-transparent strokes rather
     *  than a real blur — as a bright arc hugging the top-inside edge and a
     *  dark one hugging the bottom-inside edge. [strength] lets the nub's
     *  own (smaller, less prominent) bevel differ from the zone's. */
    private fun drawBevel(canvas: Canvas, cx: Float, cy: Float, r: Float, strength: Float) {
        val sw = r * 0.14f
        val inset = r - sw / 2f
        bevelPaint.strokeWidth = sw
        bevelPaint.color = withAlpha(Color.WHITE, 0.28f * strength)
        canvas.drawArc(cx - inset, cy - inset, cx + inset, cy + inset, 200f, 140f, false, bevelPaint)
        bevelPaint.color = withAlpha(Color.BLACK, 0.30f * strength)
        canvas.drawArc(cx - inset, cy - inset, cx + inset, cy + inset, 20f, 140f, false, bevelPaint)
    }

    /** NEW BEHAVIOUR — not ported from keyboard.html: none of its `.js-metal`/
     *  `.js-reactor`/`.js-analog`/`.js-halo`/`.js-chrome` rules define a
     *  shaft/stalk element between the zone and the nub (checked against
     *  every one of those blocks, ~2586-2674 — each defines only a zone, 0+
     *  rings, and a nub). Added because a nub that floats away from centre
     *  with nothing joining it back read, per the R6 report, as "the stick
     *  is missing its stick". A short tapered trapezoid from a fixed socket
     *  circle at the zone's own centre out to the nub's own footprint,
     *  leaning the same way the nub's [nubDx]/[nubDy] does, tinted off the
     *  nub's own mid/lo stops so it reads as part of the stick rather than a
     *  new layer. At rest (centred) its tip and base coincide and it sits
     *  entirely under the nub's own larger radius — it only becomes visible
     *  once the nub deflects, which is also what a bitmap test can assert. */
    private fun drawStalk(canvas: Canvas, cx: Float, cy: Float, nubR: Float) {
        val baseR = nubR * 0.55f
        val tipR = nubR * 0.32f
        val ncx = cx + nubDx; val ncy = cy + nubDy
        val dist = hypot(nubDx, nubDy)
        val ux: Float; val uy: Float
        if (dist > 0.5f) { ux = nubDx / dist; uy = nubDy / dist } else { ux = 0f; uy = -1f }
        val px = -uy; val py = ux
        stalkPath.reset()
        stalkPath.moveTo(cx + px * baseR, cy + py * baseR)
        stalkPath.lineTo(ncx + px * tipR, ncy + py * tipR)
        stalkPath.lineTo(ncx - px * tipR, ncy - py * tipR)
        stalkPath.lineTo(cx - px * baseR, cy - py * baseR)
        stalkPath.close()
        stalkPaint.shader = LinearGradient(
            cx, cy, ncx, ncy,
            intArrayOf(skin.nubLo, skin.nubMid), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawPath(stalkPath, stalkPaint)
        stalkPaint.shader = null
    }

    init {
        isHapticFeedbackEnabled = false   // the host owns haptics (Haptics.kt)
        isClickable = true
        isFocusable = false
        // keyboard.html's own aria-label for this mode (buildPortrait ~10531).
        contentDescription = "cursor joystick, drag to move the text cursor"
    }
}
