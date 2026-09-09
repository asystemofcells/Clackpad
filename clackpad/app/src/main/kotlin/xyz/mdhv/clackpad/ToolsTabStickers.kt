package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONArray

/**
 * WAVE D — STICKERS TAB. Native port of `assets/keyboard.html`'s
 * `renderStickersTab()` (~12722-12816) and its `.cpstk-*` CSS (~1786-1810):
 * the left rail (search + favourites toggle), the search box, the category
 * chip row, and the 2-row horizontally-scrolling sticker grid (the user's
 * own imported/created stickers, then the `LAND_STICKERS` built-in emoji
 * fallback under "All"). GRID ONLY — the sticker EDITOR tab (`stickeredit`)
 * is a later wave; the "create a sticker" tile and each imported sticker's
 * pencil badge both call [ToolsTabEnv.switchTab]`("stickeredit")`, which
 * shows [NativeToolsPanel]'s "coming soon" placeholder until that tab is
 * registered.
 *
 * FAVOURITES: `keyboard.html` keeps these as a per-kind JSON name list in
 * the WebView's own `localStorage` (`favKey(kind)` = `"clackpad_favs_"+kind`
 * — see keyboard.html ~1649-1660). This native port has no WebView/
 * localStorage at all, so [StickerFavorites] keeps the SAME key and the SAME
 * JSON-array-of-names shape, backed by the app's shared `"clackpad_prefs"`
 * [SharedPreferences] file instead (the same file every other native
 * surface — [NativeKeyboardView], [NativeTrackpad], [NativeFunctionRow] —
 * already reads/writes) — so a fresh port, but not a fresh convention.
 *
 * THUMBNAILS: [ToolsHost.stickerList] only returns file NAMES — there is no
 * "give me the bytes" method on that interface (see its own doc: `saveStickerPng`/
 * `insertSticker` are the only sticker I/O it exposes). This tab is native
 * code running in the SAME PROCESS as `HorizKeebService`, so it resolves a
 * name to a file exactly the way `HorizKeebService.stickersDir()` does —
 * `File(context.filesDir, "stickers")` — and decodes it itself
 * ([StickerThumbnailLoader]), off the UI thread, downsampled to the cell
 * size via `inSampleSize` (same recipe as `SettingsActivity.decodeBounded`),
 * cached in a small [LruCache]. A missing/corrupt file draws the plain
 * placeholder tile instead of failing.
 */
object ToolsTabStickers {
    const val ID = "sticker"

    /** Installs this tab into [NativeToolsPanel]'s registry. Idempotent —
     *  call once from wherever the app wires up its native tabs. */
    fun register() {
        NativeToolsPanel.registerTab(ID) { context, host, env -> StickerTabView(context, host, env) }
    }
}

/**
 * Favourites store — see [ToolsTabStickers]'s class doc for why this exists
 * instead of reading `keyboard.html`'s own `localStorage`. `kind` is always
 * `"sticker"` here (the one caller this file has), but the key format keeps
 * the JS's per-kind shape so a future GIFs tab can reuse the same pattern
 * with `kind="gif"` without colliding.
 */
private object StickerFavorites {
    private const val PREFS_NAME = "clackpad_prefs"
    private const val KIND = "sticker"
    private fun key() = "clackpad_favs_$KIND" // mirrors keyboard.html's favKey('sticker')

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun read(context: Context): MutableList<String> {
        val raw = prefs(context).getString(key(), null) ?: return mutableListOf()
        return runCatching {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { arr.getString(it) }
        }.getOrDefault(mutableListOf())
    }

    private fun write(context: Context, favs: List<String>) {
        val arr = JSONArray()
        favs.forEach { arr.put(it) }
        prefs(context).edit().putString(key(), arr.toString()).apply()
    }

    fun isFav(context: Context, name: String): Boolean = read(context).contains(name)

    /** Toggles [name]; returns `true` if it just became a favourite —
     *  mirrors keyboard.html's `toggleFav()` return value exactly. */
    fun toggle(context: Context, name: String): Boolean {
        val favs = read(context)
        val becameFav = !favs.remove(name)
        if (becameFav) favs.add(name)
        write(context, favs)
        return becameFav
    }
}

/**
 * item4-e: the manifest's own `name`/`keywords` fields, read for search —
 * a deliberate divergence from keyboard.html:12793, which only ever matches
 * the raw file name (see [StickerCatalog.filterStickers]'s own KDoc). Parsed
 * once per process and cached, keyed by the seeded [DefaultStickers.destName]
 * a sticker would carry on disk (`"bao/01-core-emotions/01-x.png"` ->
 * `"default_bao_01-core-emotions_01-x.png"`) so a lookup by the actual on-disk
 * file name is a single map hit. A malformed or absent manifest degrades to
 * an empty map — [keywordsFor] then always returns `emptyList()`, which is
 * exactly today's (pre-item4-e) behaviour, never a crash.
 */
private object StickerKeywords {
    private const val MANIFEST_ASSET = "default_stickers/manifest.json"
    @Volatile private var cache: Map<String, List<String>>? = null

    private fun parse(context: Context): Map<String, List<String>> = runCatching {
        val text = context.assets.open(MANIFEST_ASSET).bufferedReader().use { it.readText() }
        val root = org.json.JSONObject(text)
        val packs = root.getJSONArray("packs")
        val out = HashMap<String, List<String>>()
        for (pi in 0 until packs.length()) {
            val cats = packs.getJSONObject(pi).getJSONArray("categories")
            for (ci in 0 until cats.length()) {
                val stickers = cats.getJSONObject(ci).getJSONArray("stickers")
                for (si in 0 until stickers.length()) {
                    val s = stickers.getJSONObject(si)
                    val file = s.getString("file")
                    val name = s.optString("name", "")
                    val kwArr = s.optJSONArray("keywords")
                    val words = buildList {
                        if (name.isNotEmpty()) add(name)
                        if (kwArr != null) for (wi in 0 until kwArr.length()) add(kwArr.getString(wi))
                    }
                    out[DefaultStickers.destName(file)] = words
                }
            }
        }
        out
    }.getOrDefault(emptyMap())

    /** Extra search words for the seeded sticker file [name] (its actual
     *  on-disk name, e.g. "default_bao_01-core-emotions_01-x.png") — empty
     *  for anything the manifest doesn't know about (a user's own sticker,
     *  or a manifest that failed to parse). */
    fun keywordsFor(context: Context, name: String): List<String> {
        val map = cache ?: parse(context).also { cache = it }
        return map[name] ?: emptyList()
    }
}

/**
 * Remembered UI selection, kept across tab switches — [NativeToolsPanel]
 * builds a brand-new [StickerTabView] every time this tab is opened (see
 * [ToolsTabFactory]'s own doc: "this class does not cache tab views across a
 * switch away and back"), so this process-lifetime object is this tab's
 * equivalent of keyboard.html's module-level `stkSearchQ`/`stkFavOnly`/
 * `stkCat` globals (keyboard.html ~12719).
 */
private object StickerTabState {
    var chip: String = StickerCatalog.ALL_ID
    var query: String = ""
    var searchOpen: Boolean = false
    var favOnly: Boolean = false
}

/** Test-only: resets the module-level [StickerTabState] a fresh
 *  [StickerTabView] otherwise inherits from whatever a PRIOR instance (this
 *  test, an earlier one, or a real tab visit) last left it at — see that
 *  object's own class doc for why this state deliberately outlives any one
 *  [StickerTabView]. `internal` (not the state object's own `private`) so a
 *  test file in this module can call it without needing `StickerTabState`
 *  itself exposed. */
internal fun resetStickerTabStateForTest() {
    StickerTabState.chip = StickerCatalog.ALL_ID
    StickerTabState.query = ""
    StickerTabState.searchOpen = false
    StickerTabState.favOnly = false
}

/** Built-in emoji fallback shown under "All" — verbatim port of
 *  `LAND_STICKERS` (keyboard.html ~14039). */
private val LAND_STICKERS: List<String> =
    "🦄 🐶 🐱 🐼 🦊 🐸 🐵 🐙 🦋 🌈 ⭐ 🔥 💧 🍀 🌸 🎉 🎈 🎁 💎 👑 🚀 ⚡ ❤️ 💜 💙 💚 ✨ 🌟".split(' ')

/**
 * Decodes sticker thumbnails off the main thread and caches the result.
 * `reqPx` is the cell's on-screen size — the decode never produces a bitmap
 * smaller than that on either axis, but also never bigger than it needs to
 * be (same `inSampleSize` power-of-two loop as `SettingsActivity.decodeBounded`).
 * A file that doesn't exist resolves synchronously with `null` (a stat, not
 * a decode, so this stays cheap enough to call from the UI thread) — only an
 * EXISTING file's actual pixel decode is pushed to the background thread.
 */
private class StickerThumbnailLoader(private val context: Context) {
    private val cache = LruCache<String, Bitmap>(64)
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sticker-thumb").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var shutdown = false

    private fun cacheKey(name: String, reqPx: Int) = "$name@$reqPx"

    private fun stickersDir(): File = File(context.filesDir, "stickers")

    /** Serves [name] from cache / disk. Fires [onReady] on the MAIN thread
     *  exactly once; `null` means "draw the placeholder tile" (missing file
     *  or a failed decode) — never throws. */
    fun load(name: String, reqPx: Int, onReady: (Bitmap?) -> Unit) {
        val k = cacheKey(name, reqPx)
        cache.get(k)?.let { onReady(it); return }
        val file = File(stickersDir(), name)
        if (!file.exists()) {
            onReady(null)
            return
        }
        executor.execute {
            val bmp = runCatching { decodeBounded(file, reqPx) }.getOrNull()
            main.post {
                if (shutdown) return@post
                if (bmp != null) cache.put(k, bmp)
                onReady(bmp)
            }
        }
    }

    fun shutdown() {
        shutdown = true
        executor.shutdownNow()
    }

    private fun decodeBounded(file: File, reqPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (w / (sample * 2) >= reqPx && h / (sample * 2) >= reqPx) sample *= 2
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

/**
 * Small hold-vs-tap gesture, shared by every grid cell: mirrors
 * `attachFavHold()` (keyboard.html ~11406-11423) — a ~480ms press-and-hold
 * fires [onLongPress] (and swallows the eventual tap), any release before
 * that (or a move past the slop) is a plain [onTap]. Kept as its own class
 * so [StickerCellView] doesn't duplicate the timer/slop bookkeeping for its
 * two independently-tappable regions (the cell itself and, for an imported
 * sticker, the edit badge — see [StickerCellView.onTouchEvent]).
 */
private class HoldTapGesture(
    private val slopPx: Float,
    private val holdMs: Long = 480L,
    private val onTap: () -> Unit,
    private val onLongPress: (() -> Unit)? = null,
    /** Checked at press-down time — lets a caller whose "does this cell
     *  support long-press at all" answer can change after construction
     *  (e.g. [StickerCellView], whose `mode` is set by a `bind*()` call
     *  AFTER it constructs its gestures) opt out per-press instead of only
     *  at construction time. */
    private val holdEnabled: () -> Boolean = { true },
) {
    private val handler = Handler(Looper.getMainLooper())
    private var downX = 0f
    private var downY = 0f
    private var fired = false
    private var down = false
    private val holdRunnable = Runnable {
        if (down) {
            fired = true
            onLongPress?.invoke()
        }
    }

    /** Returns `true` if this event was consumed as part of the gesture. */
    fun onTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down = true
                fired = false
                downX = event.x
                downY = event.y
                if (onLongPress != null && holdEnabled()) handler.postDelayed(holdRunnable, holdMs)
            }
            MotionEvent.ACTION_MOVE -> {
                if (abs(event.x - downX) > slopPx || abs(event.y - downY) > slopPx) cancel()
            }
            MotionEvent.ACTION_UP -> {
                val wasFired = fired
                val wasDown = down
                cancel()
                if (wasDown && !wasFired) onTap()
            }
            MotionEvent.ACTION_CANCEL -> cancel()
        }
        return true
    }

    private fun cancel() {
        down = false
        handler.removeCallbacks(holdRunnable)
    }
}

/**
 * One grid cell — the "create a sticker" tile, an imported/created sticker
 * (image or placeholder), or a `LAND_STICKERS` emoji glyph. Mirrors
 * `.cpstk-cell`/`.cpstk-create`/`.cpstk-editbtn`/`.cpmedia-favbadge` (CSS
 * ~1790-1803, 1655-1658) as one self-drawn 252-design-unit square.
 */
private class StickerCellView(context: Context, private val scale: Float, private val glow: Int) : View(context) {

    enum class Mode { CREATE, STICKER, EMOJI }

    var mode: Mode = Mode.CREATE
        private set
    private var bitmap: Bitmap? = null
    private var emoji: String = ""
    private var editable = false
    var favourited: Boolean = false
        set(v) {
            field = v
            invalidate()
        }

    var onTap: (() -> Unit)? = null
    var onLongPress: (() -> Unit)? = null
    var onEditTap: (() -> Unit)? = null

    private val cellPx get() = (252f * scale).roundToInt()

    fun bindCreate() {
        mode = Mode.CREATE
        bitmap = null
        invalidate()
    }

    fun bindSticker(editable: Boolean) {
        mode = Mode.STICKER
        this.editable = editable
        bitmap = null
        invalidate()
    }

    fun bindEmoji(glyph: String) {
        mode = Mode.EMOJI
        emoji = glyph
        editable = false
        invalidate()
    }

    fun setBitmap(bmp: Bitmap?) {
        bitmap = bmp
        invalidate()
    }

    private val slopPx = 16f * (context.resources.displayMetrics.density)
    private var pressed = false

    // NOTE: mode is set by bindCreate()/bindSticker()/bindEmoji() AFTER this
    // view is constructed, so `holdEnabled` re-checks it live at each
    // press-down rather than baking in the default Mode.CREATE this view
    // starts in. The create tile has no long-press behaviour at all
    // (mirrors keyboard.html: attachFavHold() is only ever wired onto real
    // stickers/emoji, never the create tile), so a held-then-released tap
    // there must still count as a plain tap, not get swallowed.
    private val cellGesture = HoldTapGesture(
        slopPx = slopPx,
        onTap = { onTap?.invoke() },
        onLongPress = { onLongPress?.invoke() },
        holdEnabled = { mode != Mode.CREATE },
    )
    private val editGesture = HoldTapGesture(slopPx = slopPx, onTap = { onEditTap?.invoke() })

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(cellPx, cellPx)
    }

    private fun editBadgeRect(): RectF {
        val size = 44f * scale
        val left = 8f * scale
        val top = height - 8f * scale - size
        return RectF(left, top, left + size, top + size)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (mode == Mode.STICKER && editable) {
            val badge = editBadgeRect()
            val insideBadge = event.actionMasked == MotionEvent.ACTION_DOWN &&
                badge.contains(event.x, event.y)
            if (insideBadge || (routingToEdit)) {
                routingToEdit = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
                return editGesture.onTouch(event).also {
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) { pressed = false; invalidate() }
                }
            }
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressed = true; invalidate() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { pressed = false; invalidate() }
        }
        return cellGesture.onTouch(event)
    }

    private var routingToEdit = false

    // ── drawing ──────────────────────────────────────────────────────────

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val emojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = 30f * scale

        if (pressed) {
            fillPaint.color = Color.argb(15, 255, 255, 255) // rgba(255,255,255,.06) :active
            canvas.drawRoundRect(RectF(0f, 0f, w, h), radius, radius, fillPaint)
        }

        when (mode) {
            Mode.CREATE -> drawCreateTile(canvas, w, h, radius)
            Mode.STICKER -> {
                drawSticker(canvas, w, h)
                if (editable) drawEditBadge(canvas)
            }
            Mode.EMOJI -> drawEmoji(canvas, w, h)
        }

        if (mode != Mode.CREATE && favourited) drawFavBadge(canvas, w)
    }

    private fun drawCreateTile(canvas: Canvas, w: Float, h: Float, radius: Float) {
        strokePaint.color = Color.argb(56, 255, 255, 255) // rgba(255,255,255,.22)
        strokePaint.strokeWidth = 3f * scale
        strokePaint.pathEffect = DashPathEffect(floatArrayOf(10f * scale, 8f * scale), 0f)
        val inset = strokePaint.strokeWidth / 2f
        canvas.drawRoundRect(RectF(inset, inset, w - inset, h - inset), radius, radius, strokePaint)
        strokePaint.pathEffect = null

        // "+" glyph — mirrors the create tile's plus-icon svg path.
        strokePaint.color = Color.argb(255, 139, 139, 147) // #8b8b93
        strokePaint.strokeWidth = 5f * scale
        strokePaint.pathEffect = null
        val cx = w / 2f
        val cy = h / 2f
        val arm = 32f * scale
        canvas.drawLine(cx, cy - arm, cx, cy + arm, strokePaint)
        canvas.drawLine(cx - arm, cy, cx + arm, cy, strokePaint)
    }

    private fun drawSticker(canvas: Canvas, w: Float, h: Float) {
        val bmp = bitmap
        if (bmp == null) {
            // Placeholder — no image decoded (missing file, still loading, or a
            // bad decode). A plain dim tile rather than leaving it blank/crashing.
            fillPaint.color = Color.argb(13, 255, 255, 255) // rgba(255,255,255,.05)
            canvas.drawRoundRect(RectF(0f, 0f, w, h), 30f * scale, 30f * scale, fillPaint)
            return
        }
        // object-fit:contain within the cell box.
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val s = minOf(w / bw, h / bh)
        val dw = bw * s
        val dh = bh * s
        val left = (w - dw) / 2f
        val top = (h - dh) / 2f
        canvas.drawBitmap(bmp, null, RectF(left, top, left + dw, top + dh), bitmapPaint)
    }

    private fun drawEmoji(canvas: Canvas, w: Float, h: Float) {
        emojiPaint.textSize = 150f * scale
        val fm = emojiPaint.fontMetrics
        val cy = h / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(emoji, w / 2f, cy, emojiPaint)
    }

    private fun drawEditBadge(canvas: Canvas) {
        val r = editBadgeRect()
        badgeBgPaint.color = Color.argb(140, 0, 0, 0) // rgba(0,0,0,.55)
        canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2f, badgeBgPaint)
        // Pencil glyph, approximating .cpstk-editbtn's svg path.
        badgeIconPaint.strokeWidth = 2.2f * scale
        val s = r.width() * 0.32f
        val cx = r.centerX()
        val cy = r.centerY()
        val p = Path()
        p.moveTo(cx - s, cy + s * 0.8f)
        p.lineTo(cx - s * 0.35f, cy + s * 0.15f)
        p.lineTo(cx + s * 0.55f, cy - s * 0.65f)
        p.lineTo(cx + s * 0.95f, cy - s * 0.25f)
        p.lineTo(cx + s * -0.05f, cy + s * 0.55f)
        p.close()
        canvas.drawPath(p, badgeIconPaint)
    }

    private fun drawFavBadge(canvas: Canvas, w: Float) {
        val size = 34f * scale
        val cx = w - 8f * scale - size / 2f
        val cy = 8f * scale + size / 2f
        drawStar(canvas, cx, cy, size / 2f, Color.parseColor("#FFD24A"), Color.parseColor("#8A6A10"))
    }

    private fun drawStar(canvas: Canvas, cx: Float, cy: Float, outerR: Float, fill: Int, stroke: Int) {
        val innerR = outerR * 0.42f
        val path = Path()
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) outerR else innerR
            val angle = Math.PI / 5.0 * i - Math.PI / 2.0
            val x = cx + (r * Math.cos(angle)).toFloat()
            val y = cy + (r * Math.sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        fillPaint.style = Paint.Style.FILL
        fillPaint.color = fill
        canvas.drawPath(path, fillPaint)
        strokePaint.pathEffect = null
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = 1f
        strokePaint.color = stroke
        canvas.drawPath(path, strokePaint)
    }
}

/**
 * Lays out its children (always [StickerCellView]s, all the same size) into
 * exactly 2 ROWS, filling COLUMN-major — mirrors `.cpstk-grid{grid-template-
 * rows:1fr 1fr;grid-auto-flow:column;gap:18px;padding:22px 22px 22px 0}`
 * (CSS ~1789). Meant to be the single child of a [HorizontalScrollView] —
 * it always reports its natural (potentially very wide) content width so
 * the scroll view has something to scroll to, and fills whatever exact
 * height it's given (the CSS's own `height:100%`).
 */
private class StickerGridView(context: Context, private val scale: Float) : ViewGroup(context) {

    private val gap get() = 18f * scale
    private val padTop get() = 22f * scale
    private val padRight get() = 22f * scale
    private val padBottom get() = 22f * scale

    private var cellW = 0
    private var cellH = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val n = childCount
        var maxW = 0
        var maxH = 0
        for (i in 0 until n) {
            val child = getChildAt(i)
            child.measure(
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            maxW = maxOf(maxW, child.measuredWidth)
            maxH = maxOf(maxH, child.measuredHeight)
        }
        cellW = maxW
        cellH = maxH
        val cols = if (n == 0) 0 else (n + 1) / 2
        val contentW = if (cols > 0) cols * cellW + (cols - 1) * gap.roundToInt() else 0
        val totalW = contentW + padRight.roundToInt() // padding-left is 0
        val contentH = 2 * cellH + gap.roundToInt()
        val naturalH = contentH + padTop.roundToInt() + padBottom.roundToInt()
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)
        val finalH = if (heightMode == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else naturalH
        setMeasuredDimension(totalW, finalH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val n = childCount
        if (n == 0) return
        val rowsAreaH = (height - padTop - padBottom).coerceAtLeast(0f)
        val rowH = ((rowsAreaH - gap) / 2f).coerceAtLeast(0f)
        val gapI = gap.roundToInt()
        for (i in 0 until n) {
            val col = i / 2
            val row = i % 2
            val x = col * (cellW + gapI)
            val rowTop = padTop + row * (rowH + gap)
            val yOffset = ((rowH - cellH) / 2f).coerceAtLeast(0f)
            val y = (rowTop + yOffset).roundToInt()
            getChildAt(i).layout(x, y, x + cellW, y + cellH)
        }
    }
}

/**
 * The Stickers tab body: `.cpstk-wrap` — the left rail then the search/
 * chips/grid column. Rebuilt (chips + grid, never the rail) whenever the
 * chip, search text, or favourites filter changes, exactly like
 * `renderStickersTab()`'s own `buildGrid()` re-invocation (keyboard.html
 * ~12789).
 */
class StickerTabView(context: Context, private val host: ToolsHost, private val env: ToolsTabEnv) :
    LinearLayout(context) {

    private companion object {
        /** `.cpstk-chip{font-size:calc(26px*var(--sugg,1))}` (keyboard.html:1808)
         *  — the literal design value [chipScale] is derived from. */
        const val CHIP_FONT_DESIGN = 26f

        /**
         * R5-9/10 ("Stickers section tabs too tiny") — floor for [chipScale].
         * `.cpstk-chip`'s own 26px font, ported bit-for-bit via the same
         * `scale = viewWidthPx / KBW` every other design-unit dimension in
         * this panel uses, measures out to ~19px (~7dp cap height) at a
         * typical phone's real `scale` (~0.74) — confirmed against the
         * user's own screenshot (feedback5/shots/r5_9.jpg: the "All" chip's
         * pill is ~43px tall there, matching `(12+12)px padding + a ~19px
         * line` at that scale to within measurement error). This is NOT a
         * porting-fidelity bug: keyboard.html's `.cpkb` is itself
         * `transform:scale(viewportWidth/KBW)`-ed as a whole (scalePortrait(),
         * keyboard.html ~11082-11107), so its `.cpstk-chip` renders at the
         * IDENTICAL physical size on the same device — this genuinely is
         * the source CSS's own raw numbers, faithfully reproduced. The user
         * report is an explicit ask to depart from bit-for-bit parity for
         * legibility (house-rule "unless the task explicitly asks for
         * something new"), so [chipScale] floors the EFFECTIVE font size at
         * this many dp and re-derives every other `.cpstk-chip` dimension
         * (padding, radius, stroke, inter-chip gap, the row's own bottom
         * padding) from that SAME effective scale — never touching [scale]
         * itself (grid cells, the rail, everything else stay bit-for-bit
         * `keyboard.html`-scaled) — so the chip keeps `.cpstk-chip`'s exact
         * proportions at whatever size it ends up, and is a total no-op
         * (chipScale == scale, i.e. still exactly 26px*scale) on any device
         * where the literal port is already legible.
         *
         * 14dp — Material Design's own default `Chip` label text size —
         * rather than an arbitrary bump: floored this way, the resulting
         * pill height lands close to Material's own 32dp default chip
         * height, and stays clearly SMALLER than a key legend's own real
         * on-screen size (`.cpk span{font-size:63px}`, [KeycapPainter]) at
         * the same device scale — a comfortably legible secondary control,
         * not a competitor to the primary key glyphs.
         */
        const val MIN_CHIP_FONT_DP = 14f
    }

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor
    private val loader = StickerThumbnailLoader(context)

    /** See [MIN_CHIP_FONT_DP]'s own doc. Only ever `>= scale`. */
    private val chipScale: Float
        get() {
            val density = context.resources.displayMetrics.density
            val minScale = (MIN_CHIP_FONT_DP * density) / CHIP_FONT_DESIGN
            return maxOf(scale, minScale)
        }

    // sticker-search-edittext-unusable — a real EditText inside the IME's
    // own non-focusable input-view window gets a caret at best and no key
    // events ever (the input-view window is not focusable, and Clackpad IS
    // the keyboard, so there is no OTHER keyboard to summon over this
    // panel) — the SAME defect [ToolsTabEmoji]'s own `EmojiMiniKeysView`
    // doc already documents, fixed here the identical way: [searchDisplay]
    // (a plain, non-editable readout of [StickerTabState.query]) plus
    // [StickerMiniKeysView], a canvas-drawn mini key strip.
    private val searchContainer: LinearLayout
    private lateinit var searchDisplay: TextView
    private lateinit var searchKeysView: StickerMiniKeysView
    private lateinit var searchIcon: RailIconView
    private val chipsRow: LinearLayout
    private val gridView: StickerGridView

    init {
        orientation = HORIZONTAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        addView(buildRail(), LinearLayout.LayoutParams((152f * scale).roundToInt(), ViewGroup.LayoutParams.MATCH_PARENT))

        // sticker-search-pushes-results-off-screen — SECOND iteration.
        // [searchContainer]'s mini keyboard used to be STACKED above
        // [chipsScroll]/[gridScroll] in one vertical LinearLayout with no
        // vertical scroll anywhere, so opening search shrank the weight-1
        // [gridScroll] down to almost nothing (only a ~40px sliver of one
        // tile survived). The first fix traded that bug for an equally bad
        // one: laying [searchContainer] over [column] as a top-aligned
        // FrameLayout overlay kept the grid's own height/tile size intact,
        // but the overlay (readout + full 5-row keys, ~524px tall) then
        // simply COVERED the top of that full-height grid instead — with
        // [StickerGridView] stretching its 2 rows across the WHOLE body
        // height (see that class's own onMeasure/onLayout), an overlay that
        // tall hid all of row 1 and most of row 2, so still no full row was
        // ever visible while searching (confirmed in a real render at the
        // default portrait geometry: row 1 spans y=97-349, row 2 spans
        // y=373-625, and a 524px overlay from y=0 covers all of the first
        // and most of the second).
        //
        // The actual fix does what [ToolsTabEmoji]'s own search does: lay
        // [searchContainer] IN-FLOW, between [chipsScroll] and [gridScroll],
        // so opening it pushes the grid down rather than covering it — but
        // unlike emoji's own vertically-SCROLLABLE grid (which just shows
        // less at once when squeezed, nothing lost), [StickerGridView] has
        // no vertical scroll and STRETCHES to whatever height [gridScroll]
        // ends up with, so simply pushing it down would reintroduce the
        // ORIGINAL squash-to-a-sliver bug the overlay was built to avoid —
        // UNLESS the search block is kept small enough that [gridScroll]
        // still gets at least one full cell's worth of room. [gridScroll]
        // stretches its rows to fill whatever height it is given, but each
        // CELL is always laid out at its natural size (see
        // [StickerGridView.onLayout] — `cellH` never shrinks, only the row
        // spacing does), so row 0 is fully visible whenever [gridScroll]'s
        // own height is at least its top padding plus one natural cell
        // height; anything beyond that is simply clipped by the view's own
        // bounds, same as any other Android ViewGroup. [StickerMiniKeysView]
        // is shrunk from 5 rows to 3 (see that class's own doc) specifically
        // so the in-flow search block leaves that much room, at the default
        // portrait geometry [ToolsTabStickersRenderTest] renders at.
        val column = LinearLayout(context).apply { orientation = VERTICAL }

        chipsRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val chipsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsRow, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        column.addView(
            chipsScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = (18f * chipScale).roundToInt() // .cpstk-chips{padding-bottom:18px}
            },
        )

        searchContainer = buildSearchArea()
        column.addView(searchContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        gridView = StickerGridView(context, scale)
        val gridScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(gridView, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        column.addView(gridScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        rebuild()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        loader.shutdown()
    }

    // ── data ─────────────────────────────────────────────────────────────

    private fun names(): List<String> = runCatching {
        val arr = JSONArray(host.stickerList())
        List(arr.length()) { arr.getString(it) }
    }.getOrDefault(emptyList())

    // ── rail: search + favourites toggle (.cpmediarail, keyboard.html's makeRail) ──

    private fun buildRail(): View {
        val rail = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (46f * scale).roundToInt(), 0, 0)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.argb(255, 12, 12, 16), Color.argb(128, 12, 12, 16), Color.argb(0, 12, 12, 16)),
            )
            contentDescription = "Stickers rail"
        }

        searchIcon = RailIconView(context, scale, RailIconView.Kind.SEARCH, glow).apply {
            on = StickerTabState.searchOpen
            contentDescription = "Search stickers"
            onToggle = { isOn ->
                StickerTabState.searchOpen = isOn
                searchContainer.visibility = if (isOn) VISIBLE else GONE
                if (!isOn) {
                    StickerTabState.query = ""
                    updateSearchDisplay()
                    rebuildGrid()
                }
            }
        }
        val favIcon = RailIconView(context, scale, RailIconView.Kind.FAV, glow).apply {
            on = StickerTabState.favOnly
            contentDescription = "Show favourite stickers"
            onToggle = { isOn ->
                StickerTabState.favOnly = isOn
                rebuildGrid()
            }
        }
        rail.addView(searchIcon, LinearLayout.LayoutParams((66f * scale).roundToInt(), (66f * scale).roundToInt()))
        rail.addView(
            favIcon,
            LinearLayout.LayoutParams((66f * scale).roundToInt(), (66f * scale).roundToInt()).apply {
                topMargin = (44f * scale).roundToInt()
            },
        )
        return rail
    }

    // ── search (.cpmedia-search) ────────────────────────────────────────
    // sticker-search-edittext-unusable — see the field-level doc above:
    // [searchDisplay] is a read-only readout (never focusable, never an
    // input target) and [searchKeysView] is the only way [StickerTabState
    // .query] ever changes, exactly the shape [ToolsTabEmoji]'s own
    // `buildSearchArea()` already established.

    private fun buildSearchArea(): LinearLayout {
        val m = (24f * scale).roundToInt()
        // sticker-search-pushes-results-off-screen — trimmed from [m] (24) to
        // leave more of the body height for [StickerGridView] below, now
        // that this whole block sits IN-FLOW rather than as an overlay (see
        // this view's own init doc). Horizontal margins stay [m] — only the
        // vertical footprint needs to shrink.
        val keysVMargin = (10f * scale).roundToInt()
        searchDisplay = TextView(context).apply {
            setHintTextColor(Color.parseColor("#7A7A82"))
            setTextColor(Color.parseColor("#F2F2F4"))
            setSingleLine(true)
            includeFontPadding = false
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 34f * scale)
            val padH = (26f * scale).roundToInt()
            // sticker-search-pushes-results-off-screen — trimmed from 22 to
            // 12, same reason as [keysVMargin] above.
            val padV = (12f * scale).roundToInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                cornerRadius = 20f * scale
                setColor(Color.argb(18, 255, 255, 255)) // rgba(255,255,255,.07)
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(m, 0, m, 0)
            }
        }
        updateSearchDisplay()
        searchKeysView = StickerMiniKeysView(context, scale) { ch ->
            StickerTabState.query = if (ch == '\b') StickerTabState.query.dropLast(1) else StickerTabState.query + ch
            updateSearchDisplay()
            rebuildGrid()
        }
        return LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = if (StickerTabState.searchOpen) VISIBLE else GONE
            addView(searchDisplay)
            addView(
                searchKeysView,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(m, keysVMargin, m, keysVMargin)
                },
            )
        }
    }

    private fun updateSearchDisplay() {
        searchDisplay.text = StickerTabState.query.ifEmpty { "Search stickers" }
        searchDisplay.setTextColor(Color.parseColor(if (StickerTabState.query.isEmpty()) "#7A7A82" else "#F2F2F4"))
    }

    // ── chips (.cpstk-chips / .cpstk-chip) ──────────────────────────────

    private fun rebuildChips() {
        chipsRow.removeAllViews()
        val list = names()
        val chips = StickerCatalog.visibleChips(list)
        StickerTabState.chip = StickerCatalog.resolveChip(list, StickerTabState.chip)
        for ((i, chip) in chips.withIndex()) {
            val on = chip.id == StickerTabState.chip
            val view = buildChipView(chip.label, on)
            view.setOnClickListener {
                if (StickerTabState.chip == chip.id) return@setOnClickListener
                StickerTabState.chip = chip.id
                rebuildChips()
                rebuildGrid()
            }
            chipsRow.addView(
                view,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (i > 0) leftMargin = (10f * chipScale).roundToInt() // .cpstk-chips{gap:10px}
                },
            )
        }
    }

    private fun buildChipView(label: String, on: Boolean) = android.widget.TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) // font-weight:600
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CHIP_FONT_DESIGN * chipScale)
        setTextColor(if (on) Color.parseColor("#E6E6EE") else Color.parseColor("#8A84A8"))
        val padH = (26f * chipScale).roundToInt()
        val padV = (12f * chipScale).roundToInt()
        setPadding(padH, padV, padH, padV)
        background = GradientDrawable().apply {
            cornerRadius = 16f * chipScale
            if (on) {
                setColor(Color.argb(51, 142, 123, 255)) // rgba(142,123,255,.20)
                setStroke((1.5f * chipScale).roundToInt().coerceAtLeast(1), glow)
            } else {
                setColor(Color.parseColor("#15151C"))
                setStroke((1f * chipScale).roundToInt().coerceAtLeast(1), Color.argb(18, 255, 255, 255))
            }
        }
        isClickable = true
        isFocusable = true
        contentDescription = label
    }

    // ── grid (.cpstk-grid / .cpstk-cell) ────────────────────────────────

    private fun rebuild() {
        rebuildChips()
        rebuildGrid()
    }

    private fun rebuildGrid() {
        gridView.removeAllViews()
        val list = names()
        val chip = StickerCatalog.resolveChip(list, StickerTabState.chip)
        val query = StickerTabState.query
        val favOnly = StickerTabState.favOnly
        val isFav: (String) -> Boolean = { StickerFavorites.isFav(context, it) }

        if (StickerCatalog.showCreateTile(chip, query, favOnly)) {
            val cell = StickerCellView(context, scale, glow).apply {
                bindCreate()
                onTap = {
                    host.vibrate("key")
                    env.switchTab("stickeredit")
                }
            }
            gridView.addView(cell)
        }

        val reqPx = (252f * scale).roundToInt().coerceAtLeast(1)
        val keywordsFor: (String) -> List<String> = { StickerKeywords.keywordsFor(context, it) }
        for (name in StickerCatalog.filterStickers(list, chip, query, favOnly, isFav, keywordsFor)) {
            val cell = StickerCellView(context, scale, glow).apply {
                bindSticker(editable = true)
                favourited = isFav(name)
                onTap = {
                    host.insertSticker(name)
                    host.vibrate("suggest")
                }
                onLongPress = {
                    val becameFav = StickerFavorites.toggle(context, name)
                    favourited = becameFav
                    host.vibrate("action")
                    if (StickerTabState.favOnly) rebuildGrid()
                }
                onEditTap = { env.switchTab("stickeredit") }
            }
            loader.load(name, reqPx) { bmp -> cell.setBitmap(bmp) }
            gridView.addView(cell)
        }

        for (glyph in StickerCatalog.filterFallbackEmoji(LAND_STICKERS, chip, query, favOnly, isFav)) {
            val cell = StickerCellView(context, scale, glow).apply {
                bindEmoji(glyph)
                favourited = isFav(glyph)
                onTap = {
                    host.commitText(glyph)
                    host.vibrate("key")
                }
                onLongPress = {
                    val becameFav = StickerFavorites.toggle(context, glyph)
                    favourited = becameFav
                    host.vibrate("action")
                    if (StickerTabState.favOnly) rebuildGrid()
                }
            }
            gridView.addView(cell)
        }

        gridView.requestLayout()
    }

    // ── sticker-search-edittext-unusable — test-only seams ──────────────
    // Drive the REAL code paths (the rail icon's own toggle, the mini
    // keyboard's own onKey callback) rather than poking private state
    // directly, so these seams can't drift from what a real tap does —
    // same convention as [EmojiTabView]'s own test seams.
    internal fun searchOpenForTest(): Boolean = StickerTabState.searchOpen
    internal fun queryForTest(): String = StickerTabState.query
    internal fun searchDisplayTextForTest(): CharSequence = searchDisplay.text
    internal fun tapSearchToggleForTest() = searchIcon.toggleForTest()
    internal fun tapSearchKeyForTest(ch: Char) = searchKeysView.tapKeyForTest(ch)
    /** sticker-mini-key-test-seams-bypass-hit-testing — the mini keyboard's
     *  own measured pixel rect for [ch] (see [StickerMiniKeysView
     *  .keyRectPxForTest]'s own doc), so a test can assert layout sanity
     *  (space/backspace fully inside the search keyboard's own bounds)
     *  without reaching for the private view directly. */
    internal fun searchKeyRectForTest(ch: Char): RectF? = searchKeysView.keyRectPxForTest(ch)
    /** The mini keyboard's own measured (width, height) in px, for bounds
     *  checks against [searchKeyRectForTest]'s rects. Forces the same
     *  measure/layout [searchKeyRectForTest] would via a throwaway lookup —
     *  [StickerMiniKeysView.keyRectPxForTest] never calls [StickerMiniKeysView
     *  .onKey], so this has no side effect on [StickerTabState]. */
    internal fun searchKeysSizeForTest(): Pair<Int, Int> {
        searchKeysView.keyRectPxForTest('a')
        return searchKeysView.width to searchKeysView.height
    }
    internal fun visibleStickerCountForTest(): Int = gridView.childCount

    /** R5-9/10 — the FIRST category chip's actual rendered text size in px,
     *  for a test to assert [chipScale]'s floor kicks in exactly (and only)
     *  when the literal `.cpstk-chip` port would be illegibly small. */
    internal fun chipTextSizePxForTest(): Float = (chipsRow.getChildAt(0) as? android.widget.TextView)?.textSize ?: 0f

    /** sticker-search-pushes-results-off-screen regression seam — the first
     *  visible sticker tile's rect in THIS view's own coordinate space,
     *  computed by walking the real layout tree (tile -> [gridView] ->
     *  its [HorizontalScrollView] -> [column] -> this) and summing each
     *  ancestor's `left`/`top` relative to ITS OWN parent — the standard way
     *  to get an ancestor-relative rect without a real window attach, which
     *  a plain Robolectric-built view here has none of. `null` when nothing
     *  matched (nothing to check). */
    internal fun firstStickerTileRectForTest(): RectF? {
        val v0 = gridView.getChildAt(0) ?: return null
        return rectInThisViewForTest(v0)
    }

    /** sticker-search-pushes-results-off-screen regression seam — the whole
     *  search block's ([searchContainer]'s) rect in THIS view's own
     *  coordinate space, same ancestor-walk as [firstStickerTileRectForTest].
     *  A test compares this against that tile rect to assert the tile sits
     *  BELOW the search block, not merely somewhere inside the panel — the
     *  check the earlier overlay-based fix was missing (a tile can be fully
     *  "inside the panel bounds" while still sitting directly underneath,
     *  and therefore hidden by, the search block drawn on top of it in
     *  z-order — see this view's own init doc for that history). `null`
     *  while search is closed ([searchContainer] has zero size then). */
    internal fun searchBlockRectForTest(): RectF? {
        if (searchContainer.visibility != VISIBLE) return null
        return rectInThisViewForTest(searchContainer)
    }

    private fun rectInThisViewForTest(view: View): RectF {
        var v: View = view
        var left = v.left.toFloat()
        var top = v.top.toFloat()
        val w = v.width.toFloat()
        val h = v.height.toFloat()
        while (true) {
            val parent = v.parent as? View ?: break
            if (parent === this) break
            v = parent
            left += v.left
            top += v.top
        }
        return RectF(left, top, left + w, top + h)
    }
}

/** One rail icon button — `.cpmediarail .ric` (CSS ~1638-1645): a 66-unit
 *  tap target, dim by default, tinted to the accent while "on". Handles its
 *  own tap-to-toggle (search/favourites are simple on/off rail buttons in
 *  `makeRail()`, keyboard.html ~11426-11439 — no long-press involved). */
private class RailIconView(
    context: Context,
    private val scale: Float,
    private val kind: Kind,
    private val accent: Int = Color.parseColor("#8E7BFF"),
) : View(context) {

    enum class Kind { SEARCH, FAV }

    var on: Boolean = false
        set(v) {
            field = v
            invalidate()
        }
    var onToggle: ((Boolean) -> Unit)? = null

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = (66f * scale).roundToInt()
        setMeasuredDimension(s, s)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) toggle()
        return true
    }

    private fun toggle() {
        on = !on
        onToggle?.invoke(on)
        performClick()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** sticker-search-edittext-unusable — test-only seam: drives the SAME
     *  [toggle] a real tap's `ACTION_UP` fires, so [StickerTabView]'s own
     *  `tapSearchToggleForTest` can flip [StickerTabView]'s search rail icon
     *  without needing to synthesize a [MotionEvent]. */
    internal fun toggleForTest() = toggle()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val color = if (on) accent else Color.parseColor("#8B8B93")
        val cx = width / 2f
        val cy = height / 2f
        when (kind) {
            Kind.SEARCH -> {
                paint.color = color
                paint.strokeWidth = 1.6f * scale
                val r = width * 0.22f
                val hx = cx + r * 0.62f
                val hy = cy + r * 0.62f
                canvas.drawCircle(cx - r * 0.2f, cy - r * 0.2f, r, paint)
                canvas.drawLine(cx - r * 0.2f + r * 0.7f, cy - r * 0.2f + r * 0.7f, hx + r * 0.25f, hy + r * 0.25f, paint)
            }
            Kind.FAV -> {
                val outerR = width * 0.30f
                val innerR = outerR * 0.42f
                val path = Path()
                for (i in 0 until 10) {
                    val r = if (i % 2 == 0) outerR else innerR
                    val angle = Math.PI / 5.0 * i - Math.PI / 2.0
                    val x = cx + (r * Math.cos(angle)).toFloat()
                    val y = cy + (r * Math.sin(angle)).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                if (on) {
                    fillPaint.style = Paint.Style.FILL
                    fillPaint.color = color
                    canvas.drawPath(path, fillPaint)
                } else {
                    paint.color = color
                    paint.strokeWidth = 1.6f * scale
                    canvas.drawPath(path, paint)
                }
            }
        }
    }
}

/**
 * sticker-search-edittext-unusable — a canvas-drawn mini QWERTY-ish search
 * keyboard (a-z0-9 + space + backspace), the SAME shape as
 * [ToolsTabEmoji]'s own `EmojiMiniKeysView` (see that class's doc), duplicated
 * here rather than shared — the established convention every tab with its
 * own in-panel search (`ToolsTabGif.kt`'s `searchKeys`/`SEARCHKB_ROW_H`,
 * `ToolsTabClip`'s twin) already follows, each a small self-contained
 * `private` copy rather than a shared cross-tab dependency. [onKey] receives
 * the literal character, `' '` for space, or `'\b'` for backspace.
 *
 * sticker-search-pushes-results-off-screen — [COLS] is 18 here, not the 9
 * every other mini-keys copy (emoji, clip, gif) uses, specifically so [KEYS]
 * packs into 2 letter/digit rows instead of 4 — 3 total rows with the wide
 * space/backspace row, not 5 — since [StickerTabView] now lays this view
 * IN-FLOW above a grid that cannot itself scroll vertically (see that view's
 * own init doc): the shorter this is, the more of the body height is left
 * for [StickerGridView] to show a full row in. [ROW_H] is trimmed from 72 to
 * 64 for the same reason. `keyboard.html`'s own compact in-panel search
 * (`buildClipSearchKeys()`, :12205) stays at the 9-col/5-row shape because
 * its own grid sits in a plain scrolling flex column (`.cpclip-list{overflow
 * -y:auto}`) with the exact same "nothing lost, just scroll" slack
 * [ToolsTabEmoji]'s grid has — the row math referenced here is this file's
 * own COLS/ROW_H shape, not a value copied from that function.
 */
private class StickerMiniKeysView(
    context: Context,
    private val scale: Float,
    private val onKey: (Char) -> Unit,
) : View(context) {

    private companion object {
        const val ROW_H = 64f
        const val GAP = 8f
        const val COLS = 18
        const val KEY_RADIUS = 10f
        const val KEY_FONT = 24f
        const val WIDE_FONT = 20f
        val KEYS = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray()
        /** [ensureLaidOutForTest]'s stand-in width when this view has never
         *  been given a real one (see that function's own doc — the exact
         *  value doesn't matter, only that hit-testing runs against a real
         *  measure/layout pass). */
        const val TEST_WIDTH_PX = 900
    }

    private data class KeyRect(val ch: Char, val wide: Boolean, val rect: RectF)

    private var keys: List<KeyRect> = emptyList()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    init {
        isClickable = true
        contentDescription = "sticker search keyboard"
    }

    private fun toDu(px: Float): Float = px / scale

    private fun layoutKeysDu(duW: Float) {
        val colW = (duW - (COLS - 1) * GAP) / COLS
        val list = ArrayList<KeyRect>(KEYS.size + 2)
        var col = 0
        var row = 0
        for (ch in KEYS) {
            val x = col * (colW + GAP)
            val y = row * (ROW_H + GAP)
            list += KeyRect(ch, false, RectF(x, y, x + colW, y + ROW_H))
            col++
            if (col >= COLS) { col = 0; row++ }
        }
        val wideW = colW * 4 + GAP * 3
        val wy = row * (ROW_H + GAP)
        list += KeyRect(' ', true, RectF(0f, wy, wideW, wy + ROW_H))
        list += KeyRect('\b', true, RectF(duW - wideW, wy, duW, wy + ROW_H))
        keys = list
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wPx = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        layoutKeysDu(toDu(wPx.toFloat()))
        // letterRows rows of letters/digits (KEYS.size / COLS, rounded up) +
        // 1 wide row (space/backspace) — computed from [COLS] rather than a
        // hardcoded row count so [COLS] stays the one place row count is
        // decided (see this class's own "sticker-search-pushes-results-off-
        // screen" doc for why it's 18, not the usual 9).
        val letterRows = (KEYS.size + COLS - 1) / COLS
        val totalRows = letterRows + 1
        val heightDu = totalRows * ROW_H + (totalRows - 1) * GAP
        setMeasuredDimension(wPx, (heightDu * scale).roundToInt())
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.scale(scale, scale)
        for (k in keys) {
            fillPaint.color = Color.parseColor("#1C1C24")
            canvas.drawRoundRect(k.rect, KEY_RADIUS, KEY_RADIUS, fillPaint)
            strokePaint.strokeWidth = 1f
            strokePaint.color = Color.argb(18, 255, 255, 255)
            canvas.drawRoundRect(k.rect, KEY_RADIUS, KEY_RADIUS, strokePaint)
            val label = when (k.ch) { ' ' -> "space"; '\b' -> "⌫"; else -> k.ch.toString() }
            textPaint.color = if (k.wide) Color.parseColor("#B7B3CC") else Color.parseColor("#E6E6EE")
            textPaint.textSize = if (k.wide) WIDE_FONT else KEY_FONT
            val fm = textPaint.fontMetrics
            canvas.drawText(label, k.rect.centerX(), k.rect.centerY() - (fm.ascent + fm.descent) / 2f, textPaint)
        }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            val duX = toDu(event.x)
            val duY = toDu(event.y)
            for (k in keys) {
                if (k.rect.contains(duX, duY)) {
                    onKey(k.ch)
                    performClick()
                    return true
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** sticker-mini-key-test-seams-bypass-hit-testing — a real, standalone
     *  measure/layout pass (this view needs no parent for that — Robolectric
     *  measures/lays out a detached [View] just fine given explicit specs),
     *  so [keys] reflects the REAL [onMeasure]/[layoutKeysDu] math, then a
     *  genuine [MotionEvent] dispatched through [onTouchEvent] itself — the
     *  SAME hit-test (`k.rect.contains(duX, duY)`) and [toDu] px->design-unit
     *  conversion a real tap drives. Previously this just called [onKey]
     *  directly, so a broken [layoutKeysDu] (zero rects, an out-of-bounds
     *  space/backspace pill, a wrong [toDu] scale) could ship with every
     *  test here still green. [TEST_WIDTH_PX] stands in for whatever real
     *  width the embedding [StickerTabView] would give this at panel width —
     *  the exact value doesn't matter to the fix (9 columns fit at any
     *  reasonable panel width), only that hit-testing runs for real. */
    internal fun tapKeyForTest(ch: Char) {
        ensureLaidOutForTest()
        val key = keys.firstOrNull { it.ch == ch } ?: return
        val px = key.rect.centerX() * scale
        val py = key.rect.centerY() * scale
        val t = SystemClock.uptimeMillis()
        dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, px, py, 0))
    }

    /** The measured pixel-space rect for [ch]'s key, for a test to assert
     *  against this view's own measured bounds (e.g. "space/backspace are
     *  fully inside the panel"). `null` if [ch] has no key (measures first,
     *  same as [tapKeyForTest]). */
    internal fun keyRectPxForTest(ch: Char): RectF? {
        ensureLaidOutForTest()
        val key = keys.firstOrNull { it.ch == ch } ?: return null
        val r = key.rect
        return RectF(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale)
    }

    private fun ensureLaidOutForTest() {
        if (keys.isNotEmpty() && width > 0) return
        val w = if (width > 0) width else TEST_WIDTH_PX
        measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        layout(0, 0, measuredWidth, measuredHeight)
    }
}
