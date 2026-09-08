package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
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
 * per skin from that CSS's own gradient stops, not each skin's exact
 * layered art (metal's rivet dots, reactor's inner "well" ring, halo's four
 * concentric rings, chrome's conic-gradient knurling) — see [JoystickSkins]'s
 * own doc.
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

        val nubR = zoneR * skin.nubRatio
        val ncx = cx + nubDx; val ncy = cy + nubDy
        nubPaint.shader = RadialGradient(
            ncx - nubR * 0.15f, ncy - nubR * 0.35f, nubR * 1.3f,
            intArrayOf(skin.nubHi, skin.nubMid, skin.nubLo),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(ncx, ncy, nubR, nubPaint)
        nubPaint.shader = null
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

    init {
        isHapticFeedbackEnabled = false   // the host owns haptics (Haptics.kt)
        isClickable = true
        isFocusable = false
        // keyboard.html's own aria-label for this mode (buildPortrait ~10531).
        contentDescription = "cursor joystick, drag to move the text cursor"
    }
}
