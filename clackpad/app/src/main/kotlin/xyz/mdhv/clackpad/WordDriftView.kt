package xyz.mdhv.clackpad

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Ambient word backdrop shared by the Dictionary landing and the keyboard's
 * Define tab landing -- a native Canvas port of keyboard.html's Define-tab
 * landing animation. Two distinct compositions live behind one [Mode]:
 *
 *  - [Mode.DRIFT] (the class default, unchanged from the original port): a
 *    horizontal parallax field where every word carries one hidden depth
 *    number `d` (0 = far, 1 = right up against the glass) and size/speed/
 *    opacity are all linear interpolations of that SAME `d` -- deliberately
 *    never rolled independently, so the field reads as things at different
 *    distances rather than merely differently-sized text.
 *  - [Mode.MATRIX]: vertical falling word columns (see [WordRainMath] for
 *    the pure column/fade/wrap arithmetic) -- a bright near-white head word
 *    per column, fading down through [matrixAccent] to transparent.
 *
 * MODE DEFAULTS TO DRIFT. Both production hosts ([DictionaryActivity] and
 * the keyboard's `ToolsTabDefine`) opt into MATRIX explicitly; a silent
 * class-wide MATRIX default would change any future caller and the gated
 * parity render tests without their say-so.
 *
 * SIZING is entirely host-set (item1-d): [unitScale] plus the size/speed/
 * opacity/pool fields below default to the ORIGINAL sp/dp numbers so
 * [DictionaryActivity] is unchanged; [ToolsTabDefine] overrides them to the
 * keyboard.html design-unit set and sets `unitScale = env.scale`.
 *
 * WORD SOURCE is likewise an explicit per-host decision (item1-x3): never a
 * mode-wide default. Only [DictionaryActivity] may point [wordSource] at
 * the user's Wordbook; every other host leaves it at [WORD_POOL].
 *
 * Kept intentionally light for a resident screen: physics/redraw throttled
 * to ~30fps regardless of the underlying ValueAnimator's frame rate, and
 * pause()/resume() wired to window visibility and view attachment so
 * nothing keeps ticking once the screen is off screen.
 */
class WordDriftView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Mode { DRIFT, MATRIX }

    private class Item(
        var word: String,
        val isDot: Boolean,
        var x: Float, var y: Float,
        var vx: Float, var vy: Float,
        var size: Float, var op: Float, var d: Float,
        var w: Float, var h: Float
    )

    /** One matrix column: a fixed centre-x, a falling head Y, its own
     *  speed (already baked into unitScale), and a pre-allocated word
     *  trail (index 0 = head, higher indices = further up / older). Words
     *  are re-rolled only on wrap, never per frame. */
    private class Column(var x: Float, var headY: Float, var speed: Float, val words: Array<String>)

    companion object {
        // R5-6: cut from 9 to 6 -- the reference Japanese-vocab app (see
        // feedback5/v1_sheet.png) shows a handful of individual words adrift
        // across the whole screen at once, never a crowd; with DOT_EVERY
        // below that's 1 speck + 5 words live at a time, matched against the
        // reference stills rather than the previous, denser DRIFT default.
        private const val POOL = 6              // reused nodes; nothing allocated per frame
        private const val SZ_MIN = 13f; private const val SZ_MAX = 30f     // sp, scaled by unitScale below
        // item13 halved this from the original 9f/24f; R5-6 halves it again
        // ("sparse, slow, individual drifting words tuned to the reference"
        // -- the user's own words) -- this is DictionaryActivity's DRIFT
        // default now (see KbConfig.dictLandingFx), so it is the pace people
        // actually see on the Word tab landing screen.
        private const val SPD_MIN = 3f; private const val SPD_MAX = 7f    // dp/sec
        private const val OP_MIN = 0.16f; private const val OP_MAX = 0.55f
        // Every Nth pool slot is a plain speck rather than a word -- pinned to
        // the slot (not rolled per respawn) so the composition stays fixed:
        // always a couple of specks, the rest words, exactly like the JS field.
        private const val DOT_EVERY = 5
        private const val FRAME_NANOS = 33_000_000L   // ~30fps redraw/physics cap

        private const val MATRIX_TRAIL_LEN = 7
        private const val MATRIX_COL_W = 90f            // dp; ToolsTabDefine overrides to design units
        private const val MATRIX_TEXT_SIZE = 13.5f      // sp/du
        // item13: halved from the original 40f/110f. MATRIX is Dictionary's
        // own default fx (KbConfig.dictLandingFx()), so this is the constant
        // that mattered most -- ToolsTabDefine already overrides its own
        // instance to 16f/42f (in its own design units), roughly 2.5x slower
        // than these raw defaults, confirming slower is the established,
        // accepted choice for this same visual effect elsewhere.
        private const val MATRIX_SPD_MIN = 20f          // dp/sec
        private const val MATRIX_SPD_MAX = 55f
        private const val MATRIX_ACCENT_VIOLET = 0xFF8E7BFF.toInt()
        const val MATRIX_ACCENT_GREEN = 0xFF39FF6A.toInt()

        // item13: speedMultiplier's clamp band -- a swipe can slow the field
        // to a quarter speed or speed it up to 3x, but never stop it dead or
        // send it into an unreadable blur.
        /** How far a Latin word's ink reaches above its baseline / below it, as fractions of its size. */
        private const val HEAD_ASCENT = 0.86f
        private const val TRAIL_DESCENT = 0.28f
        /** [onlyGlyphForTest] values. */
        internal const val ALL = 0
        internal const val HEAD_ONLY = 1
        internal const val TRAIL_ONLY = 2

        const val SPEED_MULT_MIN = 0.25f
        const val SPEED_MULT_MAX = 3f

        // A small, hand-picked, dictionary-flavoured pool. This backdrop is
        // decorative, not a corpus sample, so it doesn't need to open the real
        // WordNet shards (Dict.kt) just to grab a handful of drifting words.
        val WORD_POOL = listOf(
            "language", "meaning", "define", "synonym", "origin", "sense", "phrase", "lexicon",
            "wander", "gather", "hollow", "murmur", "kindle", "linger", "drift", "echo",
            "quiet", "gentle", "distant", "glimmer", "wonder", "thicket", "amber", "tide",
            "whisper", "harbor", "lantern", "meadow", "ember", "frost", "canyon", "cobalt",
            "orchard", "velvet", "horizon", "cascade", "willow", "granite", "cipher", "compass",
            "riddle", "satchel", "vapor", "zephyr", "anchor", "bramble", "solace", "wayward"
        )
    }

    // ── host-set sizing (item1-d) ───────────────────────────────────────
    /** The unit each size/speed constant below is expressed in. Defaults to
     *  display density (dp/sp) so [DictionaryActivity] is unchanged; a
     *  design-unit host (e.g. the keyboard's Define tab) sets this to its
     *  own `env.scale` instead. */
    var unitScale: Float = context.resources.displayMetrics.density
    var sizeMin: Float = SZ_MIN
    var sizeMax: Float = SZ_MAX
    var spdMin: Float = SPD_MIN
    var spdMax: Float = SPD_MAX
    var opMin: Float = OP_MIN
    var opMax: Float = OP_MAX
    var pool: Int = POOL
    var fadeXFallback: Float = 40f
    var fadeXFrac: Float = 0.10f
    var fadeYFallback: Float = 24f
    var fadeYFrac: Float = 0.16f

    // ── host-set MATRIX sizing ───────────────────────────────────────────
    var matrixTextSize: Float = MATRIX_TEXT_SIZE
    var matrixColW: Float = MATRIX_COL_W
    var matrixSpeedMin: Float = MATRIX_SPD_MIN
    var matrixSpeedMax: Float = MATRIX_SPD_MAX
    var matrixTrailLen: Int = MATRIX_TRAIL_LEN
    var matrixAccent: Int = MATRIX_ACCENT_VIOLET
    /** The head glyph draws this many times [matrixTextSize] -- depth-by-
     *  brightness AND depth-by-size together are what read as "the head is
     *  closest", same coupling principle as DRIFT's `d`. */
    var matrixHeadSizeMult: Float = 1f
    /** Ink of the head glyph (the nearest, biggest word of a column). White by default;
     *  a host that wants a ghost backdrop dims or tints it instead. */
    var matrixHeadColor: Int = Color.WHITE
    /** Multiplies every MATRIX glyph's alpha. 1 = as designed (head fully opaque); a host that
     *  draws the field BEHIND copy it must not compete with lowers it. */
    var matrixAlphaScale: Float = 1f
        set(value) { field = value.coerceIn(0f, 1f) }
    /** Keeps the trail CLEAR of the head word. A column's words are [matrixTextSize] x 1.3 apart, which
     *  is right for words of one size; but when the head is [matrixHeadSizeMult] times bigger, the first
     *  trail word's line falls inside the head's own height, so its letters are printed straight through
     *  the head's ascenders (the "whisper over murmur" garble). On, the first trail word starts above the
     *  head's ink (plus a little air) and the rest follow at the usual pitch. Off (the default) is the
     *  old, evenly spaced column that [DictionaryActivity]'s same-size head and trail want. */
    var matrixClearHead: Boolean = false

    /** Explicit opt-in only (item1-a step 1) -- both production hosts set
     *  this themselves; the class default stays DRIFT. */
    var mode: Mode = Mode.DRIFT
        set(value) {
            if (field == value) return
            field = value
            seeded = false
            if (width > 0 && height > 0) { seedItems(width.toFloat(), height.toFloat()); seeded = true }
            invalidate()
        }

    /** item1-x3: never a mode-wide default. Only [DictionaryActivity] may
     *  point this at the user's Wordbook; every other host leaves it here. */
    var wordSource: List<String> = WORD_POOL
        set(value) { field = if (value.isEmpty()) WORD_POOL else value }

    /** item1-x1: monospace suits the matrix aesthetic for Latin script, but
     *  has no CJK/Arabic coverage -- a non-Latin host must swap this to
     *  Typeface.DEFAULT or its words render as tofu. */
    var typeface: Typeface = Typeface.MONOSPACE
        set(value) { field = value; textPaint.typeface = value; invalidate() }

    /** item1-e: a caller-set rectangle, in THIS view's own coordinate
     *  space, that words must not be centred under -- e.g. the landing
     *  invitation copy's band. Null = no restriction. */
    var avoidRect: RectF? = null

    /** item13: an instance-scoped, non-persisted speed knob a host can nudge
     *  in response to a fast swipe on the drift surface -- multiplied
     *  straight into dt in [tick] so both DRIFT and MATRIX scale uniformly
     *  without touching any per-item vx/vy math. Clamped to
     *  [SPEED_MULT_MIN]/[SPEED_MULT_MAX] so a runaway gesture can't stop the
     *  field dead or send it into an unreadable blur. Resets to 1f on a
     *  fresh instance -- "for the duration of that screen visit" only. */
    var speedMultiplier: Float = 1f
        set(value) { field = value.coerceIn(SPEED_MULT_MIN, SPEED_MULT_MAX) }

    private val density = context.resources.displayMetrics.density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E8D5B7")   // warm cream, same as keyboard.html's --cpdrift
        textAlign = Paint.Align.LEFT
        typeface = this@WordDriftView.typeface
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = textPaint.color }

    // Single pre-allocated list: physics tick and draw both walk it, and it
    // is re-sorted BY DEPTH in place (at most a couple of times per second,
    // from inside respawn()) rather than re-derived with a fresh sorted
    // copy every single onDraw call (item1-g).
    private var items: MutableList<Item> = mutableListOf()
    private var columns: List<Column> = emptyList()
    private var seeded = false
    private var fadeX = 40f
    private var fadeY = 24f

    private var animator: ValueAnimator? = null
    private var lastFrameNanos = 0L
    private var lastTickNanos = 0L
    private var wantRunning = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        fadeX = maxOf(fadeXFallback * unitScale, w * fadeXFrac)
        fadeY = maxOf(fadeYFallback * unitScale, h * fadeYFrac)
        if (!seeded) {
            seedItems(w.toFloat(), h.toFloat())
            seeded = true
        } else {
            // item1-x2: a re-layout (rotation, IME opening, a host relayout)
            // must not restart the whole composition -- re-fit what's
            // already there into the new box instead.
            refit(w.toFloat(), h.toFloat(), oldw.toFloat(), oldh.toFloat())
        }
        lastTickNanos = 0L
        if (isShown && wantRunning) resume()
        invalidate()
    }

    private fun seedItems(w: Float, h: Float) {
        when (mode) {
            Mode.DRIFT -> {
                val list = (0 until pool).map { i -> Item("", i % DOT_EVERY == DOT_EVERY - 1, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f) }
                    .toMutableList()
                list.forEach { respawnDrift(it, seed = true, w = w, h = h) }
                items = list
            }
            Mode.MATRIX -> seedColumns(w, h)
        }
    }

    private fun seedColumns(w: Float, h: Float) {
        val n = WordRainMath.columnCount(w, matrixColW)
        columns = (0 until n).map { i -> freshColumn(i, w, h, seed = true) }
    }

    private fun freshColumn(index: Int, w: Float, h: Float, seed: Boolean): Column {
        val speed = (matrixSpeedMin + Random.nextFloat() * (matrixSpeedMax - matrixSpeedMin)) * unitScale
        val headY = if (seed) Random.nextFloat() * h else -Random.nextFloat() * h * 0.5f
        return Column(index * matrixColW + matrixColW / 2f, headY, speed, Array(matrixTrailLen) { rollWord() })
    }

    private fun rollWord(): String = wordSource[Random.nextInt(wordSource.size)]

    /** Re-fit an already-seeded scene into a resized box WITHOUT restarting
     *  it (item1-x2): scale positions proportionally, leave depth/word/
     *  velocity/trail alone; for MATRIX, keep each column's headY/speed/
     *  trail and only redistribute x, adding or dropping columns at the
     *  right edge as the column count changes. */
    private fun refit(w: Float, h: Float, oldw: Float, oldh: Float) {
        when (mode) {
            Mode.DRIFT -> {
                if (oldw > 0f && oldh > 0f) {
                    val sx = w / oldw; val sy = h / oldh
                    for (it in items) {
                        it.x = it.x * sx
                        it.y = (it.y * sy).coerceIn(0f, maxOf(0f, h - it.h))
                    }
                }
            }
            Mode.MATRIX -> {
                val n = WordRainMath.columnCount(w, matrixColW)
                val cur = columns.toMutableList()
                while (cur.size < n) cur.add(freshColumn(cur.size, w, h, seed = true))
                while (cur.size > n) cur.removeAt(cur.size - 1)
                for ((i, c) in cur.withIndex()) c.x = i * matrixColW + matrixColW / 2f
                columns = cur
            }
        }
    }

    /** Give one pooled DRIFT item a fresh identity at a fresh depth. `seed`
     *  scatters it anywhere on screen (used only for the initial fill, so
     *  the view opens mid-scene); a respawn during the loop always re-enters
     *  from the right edge, invisible, and fades in as it drifts across. */
    private fun respawnDrift(it: Item, seed: Boolean, w: Float, h: Float) {
        val d = Random.nextFloat()
        it.d = d
        it.size = (sizeMin + (sizeMax - sizeMin) * d) * unitScale
        it.op = opMin + (opMax - opMin) * d
        val spd = (spdMin + (spdMax - spdMin) * d) * unitScale
        // Everything drifts the same way (right -> left) with only a few
        // degrees of per-word wander -- a shared heading is what lets the
        // speed spread read as depth instead of as scattering confetti.
        val ang = Math.PI.toFloat() + (Random.nextFloat() - 0.5f) * 0.30f
        it.vx = cos(ang) * spd
        it.vy = sin(ang) * spd
        if (it.isDot) {
            val r = maxOf(3f * unitScale, it.size * 0.09f)
            it.w = r * 2f; it.h = r * 2f
        } else {
            it.word = rollWord()
            textPaint.textSize = it.size
            it.w = textPaint.measureText(it.word)
            it.h = it.size * 1.2f
        }
        it.x = if (seed) Random.nextFloat() * maxOf(1f, w - it.w) else w + it.w
        it.y = pickY(w, h, it.h)
    }

    /** item1-e: avoid seeding/respawning a word so it overlaps [avoidRect]
     *  (the landing invitation copy's band, in this view's own coordinate
     *  space) -- retried a bounded number of times, then accepted as-is so
     *  this never loops forever on a pathologically small view. */
    private fun pickY(w: Float, h: Float, itemH: Float): Float {
        val avoid = avoidRect
        var y = Random.nextFloat() * maxOf(1f, h - itemH)
        if (avoid == null) return y
        repeat(6) {
            val clearOfBand = y + itemH < avoid.top || y > avoid.bottom
            if (clearOfBand) return y
            y = Random.nextFloat() * maxOf(1f, h - itemH)
        }
        return y
    }

    private fun tick() {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val now = System.nanoTime()
        // Clamped delta: a resumed/backgrounded screen can resume with a
        // multi-second gap, which would otherwise teleport every word across
        // the view in one frame. item13: speedMultiplier is applied AFTER
        // that clamp, uniformly for both modes, so a swipe-adjusted field
        // still can't teleport on a resume -- it just ticks faster/slower.
        val dt = (if (lastTickNanos == 0L) 0f else minOf(0.05f, (now - lastTickNanos) / 1_000_000_000f)) * speedMultiplier
        lastTickNanos = now
        when (mode) {
            Mode.DRIFT -> tickDrift(dt, w, h)
            Mode.MATRIX -> tickMatrix(dt, h)
        }
        invalidate()
    }

    private fun tickDrift(dt: Float, w: Float, h: Float) {
        var needsResort = false
        for (it in items) {
            it.x += it.vx * dt
            it.y += it.vy * dt
            if (it.x < -it.w - 8f * unitScale || it.y < -it.h * 2f || it.y > h + it.h * 2f) {
                respawnDrift(it, seed = false, w = w, h = h)
                needsResort = true
            }
        }
        // Paint order is the fourth thing depth controls: draw far words
        // first so a near word crossing its path is never drawn underneath
        // it. Re-sorted IN PLACE only when something actually respawned
        // (item1-g), not on every single frame.
        if (needsResort) items.sortBy { it.d }
    }

    /** How much further above the head the first trail word sits than the even [lineH] pitch puts it
     *  (0 unless [matrixClearHead] and the head is bigger than the trail). The head's ink reaches
     *  ~0.86 of its size above its baseline; the trail word's own descenders reach ~0.28 of ITS size
     *  below that word's baseline; 0.12 of a line is the air kept between the two. */
    private fun headLead(lineH: Float): Float {
        if (!matrixClearHead || matrixHeadSizeMult <= 1f) return 0f
        val base = matrixTextSize * unitScale
        val head = base * matrixHeadSizeMult
        return (HEAD_ASCENT * head + TRAIL_DESCENT * base + 0.12f * lineH - lineH).coerceAtLeast(0f)
    }

    private fun tickMatrix(dt: Float, h: Float) {
        val lineH = matrixTextSize * unitScale * 1.3f
        val lead = headLead(lineH)
        for (c in columns) {
            c.headY += c.speed * dt
            if (WordRainMath.wrapped(c.headY - lead, matrixTrailLen, lineH, h)) {
                c.headY = -Random.nextFloat() * h * 0.5f
                c.speed = (matrixSpeedMin + Random.nextFloat() * (matrixSpeedMax - matrixSpeedMin)) * unitScale
                for (i in c.words.indices) c.words[i] = rollWord()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!seeded) return
        when (mode) {
            Mode.DRIFT -> drawDrift(canvas)
            Mode.MATRIX -> drawMatrix(canvas)
        }
    }

    private fun drawDrift(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        for (it in items) {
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
                textPaint.textAlign = Paint.Align.LEFT
                canvas.drawText(it.word, it.x, it.y + it.h * 0.8f, textPaint)
            }
        }
    }

    private fun drawMatrix(canvas: Canvas) {
        val h = height.toFloat()
        val lineH = matrixTextSize * unitScale * 1.3f
        val baseSize = matrixTextSize * unitScale
        // item1-e: unlike DRIFT (which merely avoids SEEDING a word into the
        // band), a falling column continuously passes through any fixed Y
        // band, so MATRIX instead skips drawing whichever glyphs would land
        // inside it. The test is on the glyph's OWN box (its real width and
        // its ascent/descent at ITS size), not on its baseline and its
        // column's pitch: the head is 2.6x the trail's size in the Dictionary
        // tab, so a baseline that just cleared a half-line margin could still
        // have its descenders (~0.28 em) in the band, and an 8-letter head is
        // wider than the 300du column it is centred in.
        val avoid = avoidRect
        val lead = headLead(lineH)
        textPaint.textAlign = Paint.Align.CENTER
        for (c in columns) {
            for (i in 0 until matrixTrailLen) {
                if (onlyGlyphForTest == HEAD_ONLY && i != 0) continue
                if (onlyGlyphForTest == TRAIL_ONLY && i == 0) continue
                val y = c.headY - i * lineH - (if (i > 0) lead else 0f)
                if (y < -lineH || y > h + lineH) continue
                val a = WordRainMath.trailAlpha(i, matrixTrailLen) * matrixAlphaScale
                if (a <= 0f) continue
                val size = if (i == 0) baseSize * matrixHeadSizeMult else baseSize
                textPaint.textSize = size
                if (avoid != null && glyphHitsBand(c.words[i], c.x, y, size, lineH, avoid)) continue
                textPaint.color = if (i == 0) matrixHeadColor else matrixAccent
                textPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
                canvas.drawText(c.words[i], c.x, y, textPaint)
            }
        }
        textPaint.textAlign = Paint.Align.LEFT
    }

    /** True when the word [word] centred at [cx] on baseline [y] at [size] (textPaint already
     *  set to it) would put any ink inside [avoid], give or take a quarter line of air. */
    private fun glyphHitsBand(word: String, cx: Float, y: Float, size: Float, lineH: Float, avoid: RectF): Boolean {
        val air = lineH * 0.25f
        if (y + size * TRAIL_DESCENT < avoid.top - air || y - size * HEAD_ASCENT > avoid.bottom + air) return false
        val half = textPaint.measureText(word) / 2f
        return cx + half > avoid.left - air && cx - half < avoid.right + air
    }

    /** Test seam: [HEAD_ONLY] draws only each column's head word, [TRAIL_ONLY] only the words behind it
     *  (so a test can tell whether the two ever share a pixel); [ALL] is the real thing. */
    internal var onlyGlyphForTest: Int = ALL

    /** Test seam: puts every MATRIX column's head at [y] (this view's own pixels). */
    internal fun setHeadYForTest(y: Float) { for (c in columns) c.headY = y }

    /** Test seam: advances a MATRIX field by [dt] seconds without a ValueAnimator. */
    internal fun stepForTest(dt: Float) {
        if (mode == Mode.MATRIX && seeded && height > 0) tickMatrix(dt.coerceAtLeast(0f), height.toFloat())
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
                // Reduced-motion can flip on mid-session; leave the
                // composition standing exactly as seeded (item1-g) rather
                // than tearing the animator down -- a later resume() call
                // (from the next window-visibility event, or the host) can
                // pick it back up.
                if (!ValueAnimator.areAnimatorsEnabled()) { pause(); return@addUpdateListener }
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
        wantRunning = false
        animator?.let { if (it.isRunning) it.pause() }
    }

    /** Resume a previously paused field, or start it for the first time.
     *  Respects the system's "remove animations" setting: when disabled the
     *  field stays exactly as seeded — a still composition, not a blank view,
     *  same contract as keyboard.html's own motionReduced() branch. */
    fun resume() {
        wantRunning = true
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

    // ── test-only seams ──────────────────────────────────────────────────
    internal fun isAnimatingForTest(): Boolean = animator?.isRunning == true && !(animator?.isPaused ?: false)
    internal fun itemCountForTest(): Int = if (mode == Mode.DRIFT) items.size else columns.size
    internal fun itemsSnapshotForTest(): List<Pair<String, Float>> = when (mode) {
        Mode.DRIFT -> items.map { it.word to it.d }
        Mode.MATRIX -> columns.map { it.words.firstOrNull().orEmpty() to it.headY }
    }
}
