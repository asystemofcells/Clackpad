package xyz.mdhv.clackpad

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Ambient parallax word-drift backdrop for the Wordbook's empty state — a
 * native Canvas port of keyboard.html's Define-tab landing animation (see
 * that file's "Dictionary landing: ambient parallax word field" comment
 * near its drift CSS, and "Dictionary landing: parallax word drift" above
 * startDefineDrift()/renderDefineLanding()).
 *
 * THE DEPTH MODEL, carried over unchanged: every word carries one hidden
 * number `d` (0 = far, 1 = right up against the glass), and size, drift
 * speed and opacity are all linear interpolations of that SAME `d`. They are
 * deliberately never rolled independently — a word that's merely bigger
 * reads as "large text", not "closer". Coupling all three is what makes a
 * flat field of animated words resolve into things sitting at different
 * distances, with nearer (bigger, more opaque) words visibly drifting past
 * farther ones.
 *
 * Kept intentionally light for a resident-app screen: a small fixed word
 * pool, physics/redraw throttled to ~30fps regardless of the underlying
 * ValueAnimator's frame rate, and pause()/resume() wired to both window
 * visibility and view attachment so nothing keeps ticking once this screen
 * (or the whole Activity) is off screen.
 */
class WordDriftView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    private class Item(
        var word: String,
        val isDot: Boolean,
        var x: Float, var y: Float,
        var vx: Float, var vy: Float,
        var size: Float, var op: Float, var d: Float,
        var w: Float, var h: Float
    )

    companion object {
        private const val POOL = 9              // reused nodes; nothing allocated per frame
        private const val SZ_MIN = 13f; private const val SZ_MAX = 30f     // sp, scaled by density below
        private const val SPD_MIN = 9f; private const val SPD_MAX = 24f    // dp/sec
        private const val OP_MIN = 0.16f; private const val OP_MAX = 0.55f
        // Every Nth pool slot is a plain speck rather than a word -- pinned to
        // the slot (not rolled per respawn) so the composition stays fixed:
        // always a couple of specks, the rest words, exactly like the JS field.
        private const val DOT_EVERY = 5
        private const val FRAME_NANOS = 33_000_000L   // ~30fps redraw/physics cap

        // A small, hand-picked, dictionary-flavoured pool. This backdrop is
        // decorative, not a corpus sample, so it doesn't need to open the real
        // WordNet shards (Dict.kt) just to grab a handful of drifting words.
        private val WORD_POOL = listOf(
            "language", "meaning", "define", "synonym", "origin", "sense", "phrase", "lexicon",
            "wander", "gather", "hollow", "murmur", "kindle", "linger", "drift", "echo",
            "quiet", "gentle", "distant", "glimmer", "wonder", "thicket", "amber", "tide",
            "whisper", "harbor", "lantern", "meadow", "ember", "frost", "canyon", "cobalt",
            "orchard", "velvet", "horizon", "cascade", "willow", "granite", "cipher", "compass",
            "riddle", "satchel", "vapor", "zephyr", "anchor", "bramble", "solace", "wayward"
        )
    }

    private val density = context.resources.displayMetrics.density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E8D5B7")   // warm cream, same as keyboard.html's --cpdrift
        textAlign = Paint.Align.LEFT
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = textPaint.color }

    private var items: List<Item> = emptyList()
    private var seeded = false
    private var fadeX = 40f
    private var fadeY = 24f

    private var animator: ValueAnimator? = null
    private var lastFrameNanos = 0L
    private var lastTickNanos = 0L

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        fadeX = maxOf(40f * density, w * 0.10f)
        fadeY = maxOf(24f * density, h * 0.16f)
        seedItems(w.toFloat(), h.toFloat())
        seeded = true
        lastTickNanos = 0L
        invalidate()
    }

    private fun seedItems(w: Float, h: Float) {
        val list = (0 until POOL).map { i -> Item("", i % DOT_EVERY == DOT_EVERY - 1, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f) }
        list.forEach { respawn(it, seed = true, w = w, h = h) }
        items = list
    }

    /** Give one pooled item a fresh identity at a fresh depth. `seed` scatters
     *  it anywhere on screen (used only for the initial fill, so the view
     *  opens mid-scene); a respawn during the loop always re-enters from the
     *  right edge, invisible, and fades in as it drifts across. */
    private fun respawn(it: Item, seed: Boolean, w: Float, h: Float) {
        val d = Random.nextFloat()
        it.d = d
        it.size = (SZ_MIN + (SZ_MAX - SZ_MIN) * d) * density
        it.op = OP_MIN + (OP_MAX - OP_MIN) * d
        val spd = (SPD_MIN + (SPD_MAX - SPD_MIN) * d) * density
        // Everything drifts the same way (right -> left) with only a few
        // degrees of per-word wander -- a shared heading is what lets the
        // speed spread read as depth instead of as scattering confetti.
        val ang = Math.PI.toFloat() + (Random.nextFloat() - 0.5f) * 0.30f
        it.vx = cos(ang) * spd
        it.vy = sin(ang) * spd
        if (it.isDot) {
            val r = maxOf(3f * density, it.size * 0.09f)
            it.w = r * 2f; it.h = r * 2f
        } else {
            it.word = WORD_POOL[Random.nextInt(WORD_POOL.size)]
            textPaint.textSize = it.size
            it.w = textPaint.measureText(it.word)
            it.h = it.size * 1.2f
        }
        it.x = if (seed) Random.nextFloat() * maxOf(1f, w - it.w) else w + it.w
        it.y = Random.nextFloat() * maxOf(1f, h - it.h)
    }

    private fun tick() {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val now = System.nanoTime()
        // Clamped delta: a resumed/backgrounded screen can resume with a
        // multi-second gap, which would otherwise teleport every word across
        // the view in one frame.
        val dt = if (lastTickNanos == 0L) 0f else minOf(0.05f, (now - lastTickNanos) / 1_000_000_000f)
        lastTickNanos = now
        for (it in items) {
            it.x += it.vx * dt
            it.y += it.vy * dt
            if (it.x < -it.w - 8f * density || it.y < -it.h * 2f || it.y > h + it.h * 2f) respawn(it, seed = false, w = w, h = h)
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!seeded) return
        val w = width.toFloat(); val h = height.toFloat()
        // Paint order is the fourth thing depth controls: draw far words
        // first so a near word crossing its path is never drawn underneath
        // it -- the pool is tiny, so sorting per frame costs nothing.
        for (it in items.sortedBy { i -> i.d }) {
            val ax = minOf(it.x / fadeX, (w - it.x - it.w) / fadeX, 1f)
            val ay = minOf(it.y / fadeY, (h - it.y - it.h) / fadeY, 1f)
            val a = maxOf(0f, minOf(ax, ay))
            val alpha = (it.op * a * 255f).toInt().coerceIn(0, 255)
            if (alpha <= 0) continue
            if (it.isDot) {
                dotPaint.alpha = alpha
                canvas.drawCircle(it.x + it.w / 2f, it.y + it.h / 2f, it.w / 2f, dotPaint)
            } else {
                textPaint.alpha = alpha
                textPaint.textSize = it.size
                canvas.drawText(it.word, it.x, it.y + it.h * 0.8f, textPaint)
            }
        }
    }

    private fun startAnimator() {
        if (animator != null) return
        lastFrameNanos = 0L
        lastTickNanos = 0L
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3_600_000L   // arbitrary long span; only used as an infinite frame clock
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = System.nanoTime()
                // Throttle to ~30fps independent of the animator's own (often
                // 60fps+) tick rate -- a modest, battery-friendly cadence for
                // a decorative backdrop on a screen the user may leave open.
                if (lastFrameNanos != 0L && now - lastFrameNanos < FRAME_NANOS) return@addUpdateListener
                lastFrameNanos = now
                tick()
            }
            start()
        }
    }

    /** Stop advancing the field. Safe to call repeatedly / when nothing is
     *  running. Called from every path that can take this view off screen —
     *  a leaked animator behind a closed screen would burn battery all day. */
    fun pause() {
        animator?.let { if (it.isRunning) it.pause() }
    }

    /** Resume a previously paused field, or start it for the first time.
     *  Respects the system's "remove animations" setting: when disabled the
     *  field stays exactly as seeded — a still composition, not a blank view,
     *  same contract as keyboard.html's own motionReduced() branch. */
    fun resume() {
        if (!seeded) return
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val a = animator
        when {
            a == null -> startAnimator()
            a.isPaused -> a.resume()
            !a.isRunning -> a.start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (windowVisibility == VISIBLE) resume()
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) resume() else pause()
    }
}
