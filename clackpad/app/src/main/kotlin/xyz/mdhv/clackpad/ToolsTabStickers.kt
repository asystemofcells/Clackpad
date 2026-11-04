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
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.util.TypedValue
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
 *
 * SEARCH IS NOT AN ON-CANVAS MINI KEYBOARD ANY MORE (round-7/item4). The
 * search rail icon now calls [ToolsHost.openKeyboardSearch] with
 * [KeyboardSearchKind.STICKERS] and hands [StickerTabView] over as the
 * [ToolsHost.KeyboardSearchCallback]: the REAL keyboard captures the query
 * and shows matching stickers as thumbnails (results row — see
 * [StickerTabView.onQueryChanged]/`pushStickerSearchResults`); tapping one
 * sends it through [StickerTabView.onResultTap], the exact
 * [ToolsHost.insertSticker]/[ToolsHost.commitText] paths a grid tile's own
 * tap always used. `StickerMiniKeysView` and the readout/mini-keyboard block
 * this tab used to lay out in-flow are DELETED. Generalises the same handoff
 * [KeyboardSearchKind.EMOJI]/[KeyboardSearchKind.DICT] already established
 * (round-5/item1); NEW behaviour beyond `keyboard.html`, which never offered
 * anything but the in-panel mini keyboard here.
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
internal class StickerThumbnailLoader(private val context: Context) {
    private val cache = LruCache<String, Bitmap>(64)
    private fun newExecutor() = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sticker-thumb").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private var executor = newExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var shutdown = false

    private fun cacheKey(name: String, reqPx: Int) = "$name@$reqPx"

    private fun stickersDir(): File = File(context.filesDir, "stickers")

    /** Serves [name] from cache / disk. Fires [onReady] on the MAIN thread
     *  exactly once; `null` means "draw the placeholder tile" (missing file
     *  or a failed decode) — never throws. */
    fun load(name: String, reqPx: Int, onReady: (Bitmap?) -> Unit) {
        if (Containment.isDisabled(Containment.Feature.THUMBNAILS)) { onReady(null); return }
        val k = cacheKey(name, reqPx)
        cache.get(k)?.let { onReady(it); return }
        val file = File(stickersDir(), name)
        if (!file.exists()) {
            onReady(null)
            return
        }
        // Re-attached after a detach: rebuild rather than throw RejectedExecutionException out of onDraw.
        if (executor.isShutdown) { executor = newExecutor(); shutdown = false }
        try { executor.execute {
            val bmp = runCatching { decodeBounded(file, reqPx) }.getOrNull()
            main.post {
                if (shutdown) return@post
                if (bmp != null) cache.put(k, bmp)
                Containment.guard(Containment.Feature.THUMBNAILS, Unit) { onReady(bmp) }
            }
        } } catch (_: java.util.concurrent.RejectedExecutionException) {
            onReady(null)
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
 * ~1790-1803, 1655-1658) as one self-drawn square, sized by
 * [StickerGridView] so two rows fill the grid's height.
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

    companion object {
        /** Corner radius of the dashed create tile and pressed/placeholder fills. */
        const val RADIUS = 31f
        const val DASH = 12f
        const val DASH_GAP = 8.5f
        const val PLUS_ARM = 35.5f
        const val PLUS_STROKE = 4f
        /** The edit badge: a [BADGE_SIZE] circle centred [BADGE_INSET] in
         *  from the cell's bottom-left corner, pencil [PENCIL_S] per unit. */
        const val BADGE_SIZE = 44f
        const val BADGE_INSET = 31f
        const val PENCIL_S = 16.4f
        const val PENCIL_STROKE = 2f
    }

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
        val fallback = (StickerGridView.CELL_FALLBACK * scale).roundToInt()
        setMeasuredDimension(
            if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(widthMeasureSpec) else fallback,
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else fallback,
        )
    }

    private fun editBadgeRect(): RectF {
        val half = BADGE_SIZE / 2f * scale
        val cx = BADGE_INSET * scale
        val cy = height - BADGE_INSET * scale
        return RectF(cx - half, cy - half, cx + half, cy + half)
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
        val radius = RADIUS * scale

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
        strokePaint.pathEffect = DashPathEffect(floatArrayOf(DASH * scale, DASH_GAP * scale), 0f)
        val inset = strokePaint.strokeWidth / 2f
        canvas.drawRoundRect(RectF(inset, inset, w - inset, h - inset), radius, radius, strokePaint)
        strokePaint.pathEffect = null

        // "+" glyph — mirrors the create tile's plus-icon svg path.
        strokePaint.color = Color.argb(255, 139, 139, 147) // #8b8b93
        strokePaint.strokeWidth = PLUS_STROKE * scale
        strokePaint.pathEffect = null
        val cx = w / 2f
        val cy = h / 2f
        val arm = PLUS_ARM * scale
        canvas.drawLine(cx, cy - arm, cx, cy + arm, strokePaint)
        canvas.drawLine(cx - arm, cy, cx + arm, cy, strokePaint)
    }

    private fun drawSticker(canvas: Canvas, w: Float, h: Float) {
        val bmp = bitmap
        if (bmp == null) {
            // Placeholder — no image decoded (missing file, still loading, or a
            // bad decode). A plain dim tile rather than leaving it blank/crashing.
            fillPaint.color = Color.argb(13, 255, 255, 255) // rgba(255,255,255,.05)
            canvas.drawRoundRect(RectF(0f, 0f, w, h), RADIUS * scale, RADIUS * scale, fillPaint)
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
        emojiPaint.textSize = 0.52f * h
        val fm = emojiPaint.fontMetrics
        val cy = h / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(emoji, w / 2f, cy, emojiPaint)
    }

    private fun drawEditBadge(canvas: Canvas) {
        val r = editBadgeRect()
        badgeBgPaint.color = Color.argb(140, 0, 0, 0) // rgba(0,0,0,.55)
        canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2f, badgeBgPaint)
        // Pencil glyph, approximating .cpstk-editbtn's svg path.
        badgeIconPaint.strokeWidth = PENCIL_STROKE * scale
        val s = PENCIL_S * scale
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
        val cx = w - 11f * scale - size / 2f
        val cy = 9.5f * scale + size / 2f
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
 * Lays out its children (always [StickerCellView]s) as square cells in
 * exactly 2 ROWS, filling COLUMN-major — `.cpstk-grid{grid-template-rows:1fr
 * 1fr;grid-auto-flow:column}` (CSS ~1789), with the gaps and side padding of
 * the user's edited reference. The two rows fill whatever exact height it's
 * given, so the cell size follows the panel's height rather than a fixed
 * size that would clip the second row on a shorter board. Meant to be the
 * single child of a [HorizontalScrollView]: it reports its natural
 * (potentially very wide) content width so the scroll view can scroll it.
 */
private class StickerGridView(context: Context, private val scale: Float) : ViewGroup(context) {

    companion object {
        const val PAD_H = 27.5f
        const val COL_GAP = 19f
        const val ROW_GAP = 7f
        /** The cell size when the height isn't fixed (the reference's 272du). */
        const val CELL_FALLBACK = 272f
    }

    /** The square cell size from the last measure, px. */
    var cellPx = 0
        private set

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val n = childCount
        val exactH = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        cellPx = if (exactH) {
            ((MeasureSpec.getSize(heightMeasureSpec) - ROW_GAP * scale) / 2f).toInt().coerceAtLeast(1)
        } else {
            (CELL_FALLBACK * scale).roundToInt()
        }
        val spec = MeasureSpec.makeMeasureSpec(cellPx, MeasureSpec.EXACTLY)
        for (i in 0 until n) getChildAt(i).measure(spec, spec)
        val cols = (n + 1) / 2
        val totalW = colLeft(cols) - (if (cols > 0) COL_GAP * scale else 0f) + PAD_H * scale
        val finalH = if (exactH) MeasureSpec.getSize(heightMeasureSpec) else 2 * cellPx + (ROW_GAP * scale).roundToInt()
        setMeasuredDimension(totalW.roundToInt(), finalH)
    }

    private fun colLeft(col: Int): Float = PAD_H * scale + col * (cellPx + COL_GAP * scale)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val x = colLeft(i / 2).roundToInt()
            val y = ((i % 2) * (cellPx + ROW_GAP * scale)).roundToInt()
            getChildAt(i).layout(x, y, x + cellPx, y + cellPx)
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
    LinearLayout(context), ToolsHost.KeyboardSearchCallback {

    /**
     * GEOMETRY of the top row follows the user's edited reference screenshot
     * (measured at its 0.743 px/du): one row of the 🔍 and ☆ outline icons
     * then the category labels, large regular-weight grey labels at a fixed
     * gap that scroll sideways, the selected one white with a soft glow
     * under a bar flush with the panel's top edge. The grid starts right
     * under the row. Everything is in design units, so it looks the same at
     * any screen density.
     */
    internal companion object {
        const val TOP_ROW_H = 116f

        /** Both icons are 24-unit stroke icons drawn [ICON_UNIT] du per unit. */
        const val ICON_UNIT = 2.32f
        const val ICON_CY = 53.6f
        const val SEARCH_CX = 75f
        const val FAV_CX = 208f
        /** The 🔍's tap box ends halfway between the two icons. */
        const val SEARCH_BOX_W = (SEARCH_CX + FAV_CX) / 2f
        /** Where the scrolling label strip starts (the ☆'s box ends here). */
        const val CHIPS_START = 290f

        const val CHIP_FONT = 56.5f
        /** Space between two labels; each chip carries half on either side. */
        const val CHIP_GAP = 58f
        const val CHIP_BASELINE = 74f
        /** The selected label's bar: flush with the top, this much wider
         *  than the label on each side. */
        const val CHIP_BAR_H = 5.4f
        const val CHIP_BAR_OVERHANG = 14f
        const val CHIP_GLOW_RADIUS = 7f
        val COL_CHIP_ON = Color.WHITE
        val COL_CHIP_OFF = Color.parseColor("#808080")
        val COL_CHIP_GLOW = Color.argb(145, 255, 255, 255)
        /** Labels running off either end of the strip fade out over this. */
        const val CHIP_FADE = 117f

        /** Legibility floor for the top row on a tiny-[scale] host (a narrow
         *  floating or split-screen board). Low enough that it never applies
         *  on a phone-width board at any density, so the row stays in design
         *  units there. */
        const val MIN_CHIP_FONT_DP = 10f
    }

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor
    private val loader = StickerThumbnailLoader(context)

    /** The top row's px per du: [scale], floored by [MIN_CHIP_FONT_DP]. */
    private val chipScale: Float
        get() {
            val density = context.resources.displayMetrics.density
            val minScale = (MIN_CHIP_FONT_DP * density) / CHIP_FONT
            return maxOf(scale, minScale)
        }

    // sticker-search-edittext-unusable — a real EditText inside the IME's
    // own non-focusable input-view window gets a caret at best and no key
    // events ever. round-7/item4: fixed the same way EMOJI/DICT already
    // were (round-5/item1) — [ToolsHost.openKeyboardSearch] hands the query
    // to the REAL keyboard instead, so the canvas-drawn mini key strip this
    // tab used to carry ([StickerMiniKeysView]) and its readout are GONE;
    // [searchNote] is all that is left here, shown only on a refused
    // handoff (no board mounted), same as [EmojiTabView]'s own `searchNote`.
    private lateinit var searchNote: TextView
    private lateinit var searchIcon: RailIconView
    private lateinit var favIcon: RailIconView
    private val chipsRow: LinearLayout
    private val chipsScroll: HorizontalScrollView
    private val gridView: StickerGridView

    init {
        // round-16 — the vertical rail column is gone (its two icons now
        // live inline in [topRow] below), so this view is a single VERTICAL
        // stack: topRow (icons + chips), searchNote, grid — same shape
        // [EmojiTabView] already uses for its own top bar + grid.
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        val rowH = (TOP_ROW_H * chipScale).roundToInt()
        val topRow = LinearLayout(context).apply { orientation = HORIZONTAL }

        searchIcon = buildInlineRailIcon(RailIconView.Kind.SEARCH, "Search stickers", SEARCH_CX) { isOn ->
            if (isOn) {
                host.vibrate("key")
                val handed = host.openKeyboardSearch(
                    KeyboardSearchKind.STICKERS, ToolsTabStickers.ID,
                    SearchModeMath.placeholder(KeyboardSearchKind.STICKERS), StickerTabState.query, this@StickerTabView,
                )
                searchNote.visibility = if (handed) GONE else VISIBLE
                if (!handed) searchIcon.on = false
            }
        }
        favIcon = buildInlineRailIcon(RailIconView.Kind.FAV, "Show favourite stickers", FAV_CX - SEARCH_BOX_W) { isOn ->
            StickerTabState.favOnly = isOn
            rebuildGrid()
        }
        favIcon.on = StickerTabState.favOnly
        val searchW = (SEARCH_BOX_W * chipScale).roundToInt()
        topRow.addView(searchIcon, LinearLayout.LayoutParams(searchW, rowH))
        topRow.addView(favIcon, LinearLayout.LayoutParams((CHIPS_START * chipScale).roundToInt() - searchW, rowH))

        chipsRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        chipsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength((CHIP_FADE * chipScale).roundToInt())
            addView(chipsRow, ViewGroup.LayoutParams.WRAP_CONTENT, rowH)
        }
        topRow.addView(chipsScroll, LinearLayout.LayoutParams(0, rowH, 1f))

        addView(topRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowH))

        // round-7/item4 — the in-flow mini-keyboard search block this
        // view used to carry (see the class doc's own history of it: a
        // stacked overlay, then an in-flow block sized to leave the grid's
        // first row visible) is GONE — the search box now hands the query to
        // the REAL keyboard, so this is back to just chips + grid, and
        // [searchNote] (below the chips, hidden unless a handoff is refused)
        // is the only thing search adds to this layout any more.
        searchNote = TextView(context).apply {
            text = "Sticker search is unavailable right now."
            setTextColor(Color.parseColor("#B7B3CC"))
            // A status line: [ToolsType.BODY] like every Tools tab's hints.
            setTextSize(TypedValue.COMPLEX_UNIT_PX, ToolsType.BODY * scale)
            visibility = GONE
            val padH = (24f * scale).roundToInt()
            setPadding(padH, 0, padH, (12f * scale).roundToInt())
        }
        addView(searchNote, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        gridView = StickerGridView(context, scale)
        val gridScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(gridView, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        addView(gridScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        rebuild()
    }

    /** round-16 — shared setup for the two icons inline in the top row: the
     *  same tap-to-toggle contract the old rail had, the icon centred
     *  [iconCx] du in from its tap box's left edge. */
    private fun buildInlineRailIcon(kind: RailIconView.Kind, desc: String, iconCx: Float, onToggle: (Boolean) -> Unit) =
        RailIconView(context, chipScale, kind, glow, iconCx, ICON_CY, ICON_UNIT).apply {
            contentDescription = desc
            this.onToggle = onToggle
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

    // ─────────────────────────────────────────────────────────────────────
    // round-7/item4 — [ToolsHost.KeyboardSearchCallback]: the search box's
    // 🔍 hands the query to the REAL keyboard (see the init block's
    // `searchIcon` wiring, via [buildInlineRailIcon]); this tab is invisible
    // but still mounted while that runs, and these three methods are its
    // entire involvement.
    // ─────────────────────────────────────────────────────────────────────

    /** A keystroke on the real board — applied to the SAME [StickerTabState
     *  .query] the in-panel readout always used (so the grid is already
     *  filtered when the search closes and this tab becomes visible again),
     *  then pushed to the keyboard's results row as sticker thumbnails
     *  (falling back to the sticker's own name/glyph while a thumbnail is
     *  still loading — [pushStickerSearchResults]). */
    override fun onQueryChanged(query: String) {
        StickerTabState.query = query
        rebuildGrid()
        pushStickerSearchResults()
    }

    /** A thumbnail in the results row was tapped — send it through the
     *  EXACT same path a grid tile's own tap uses ([ToolsHost.insertSticker]
     *  for an imported sticker, [ToolsHost.commitText] for a built-in emoji
     *  fallback), so a search hit and a browsed one are indistinguishable to
     *  the field. The host exits query mode right after this returns. */
    override fun onResultTap(index: Int) {
        val (names, emoji) = currentSearchMatches()
        when {
            index < names.size -> { host.insertSticker(names[index]); host.vibrate("suggest") }
            index - names.size < emoji.size -> { host.commitText(emoji[index - names.size]); host.vibrate("key") }
        }
    }

    /** STICKERS has no "done" affordance of its own. */
    override fun onDone(query: String) {}

    /** The same (sticker names, fallback emoji) pair [rebuildGrid] shows,
     *  in the SAME order — the results row and the grid must always agree
     *  on what index N means. */
    private fun currentSearchMatches(): Pair<List<String>, List<String>> {
        val list = names()
        val chip = StickerCatalog.resolveChip(list, StickerTabState.chip)
        val query = StickerTabState.query
        val favOnly = StickerTabState.favOnly
        val isFav: (String) -> Boolean = { StickerFavorites.isFav(context, it) }
        val keywordsFor: (String) -> List<String> = { StickerKeywords.keywordsFor(context, it) }
        val stickerNames = StickerCatalog.filterStickers(list, chip, query, favOnly, isFav, keywordsFor)
        val emoji = StickerCatalog.filterFallbackEmoji(LAND_STICKERS, chip, query, favOnly, isFav)
        return stickerNames to emoji
    }

    /** Bumped on every [pushStickerSearchResults] call, so a thumbnail that
     *  finishes loading after a LATER keystroke already pushed a different
     *  match list can tell its own list is stale and skip repainting over
     *  it — the same "answering a question nobody is asking any more" guard
     *  [HorizKeebService.searchGen] gives EMOJI/DICT. */
    private var searchResultGen = 0

    /** Pushes the current match list to the keyboard: sticker thumbnails
     *  (loaded off the UI thread via the SAME [loader]/cache this tab's own
     *  grid uses — a hit already scrolled past in the grid is already
     *  cached) for imported stickers, then the built-in emoji fallbacks as
     *  plain text labels (the board falls back to a text pill for a null
     *  thumb — see [NativeKeyboardView.drawSearchResults]'s own doc — so a
     *  short emoji string is a perfectly legible pill either way). */
    private fun pushStickerSearchResults() {
        val gen = ++searchResultGen
        val (stickerNames, emoji) = currentSearchMatches()
        val labels = stickerNames + emoji
        val thumbs = arrayOfNulls<android.graphics.drawable.Drawable>(labels.size).toMutableList()
        host.setKeyboardSearchResults(labels, thumbs)
        val reqPx = (252f * scale).roundToInt().coerceAtLeast(1)
        for ((i, name) in stickerNames.withIndex()) {
            loader.load(name, reqPx) { bmp ->
                if (gen != searchResultGen) return@load
                thumbs[i] = bmp?.let { android.graphics.drawable.BitmapDrawable(resources, it) }
                host.setKeyboardSearchResults(labels, thumbs)
            }
        }
    }

    // ── chips (.cpstk-chips / .cpstk-chip) ──────────────────────────────

    private fun rebuildChips() {
        chipsRow.removeAllViews()
        val list = names()
        val chips = StickerCatalog.visibleChips(list)
        StickerTabState.chip = StickerCatalog.resolveChip(list, StickerTabState.chip)
        for (chip in chips) {
            val view = StickerChipView(context, chip.label, chipScale)
            view.tag = chip.id
            view.setOnClickListener {
                if (StickerTabState.chip == chip.id) return@setOnClickListener
                StickerTabState.chip = chip.id
                syncChips()
                rebuildGrid()
                chipsScroll.requestChildRectangleOnScreen(chipsRow, android.graphics.Rect(view.left, 0, view.right, view.height), false)
            }
            chipsRow.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        syncChips()
    }

    private fun syncChips() {
        for (i in 0 until chipsRow.childCount) {
            val v = chipsRow.getChildAt(i) as StickerChipView
            v.on = v.tag == StickerTabState.chip
        }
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

    // ── round-7/item4 — test-only seams ──────────────────────────────────
    // Drive the REAL code path (the rail icon's own toggle, which now calls
    // [ToolsHost.openKeyboardSearch]) rather than poking private state
    // directly, so these seams can't drift from what a real tap does — same
    // convention as [EmojiTabView]'s own test seams. The mini-keyboard seams
    // this tab used to expose (`tapSearchKeyForTest`, `searchKeyRectForTest`,
    // `searchKeysSizeForTest`, `searchDisplayTextForTest`) are gone with the
    // mini keyboard itself.
    internal fun queryForTest(): String = StickerTabState.query
    internal fun tapSearchToggleForTest() = searchIcon.toggleForTest()
    internal fun searchNoteVisibleForTest(): Boolean = searchNote.visibility == VISIBLE
    internal fun visibleStickerCountForTest(): Int = gridView.childCount

    /** The first category label's text size in px, for a test to assert
     *  [chipScale]'s floor applies exactly (and only) when [scale] is tiny. */
    internal fun chipTextSizePxForTest(): Float = (chipsRow.getChildAt(0) as? StickerChipView)?.textSizePx ?: 0f

    private fun selectedChip(): StickerChipView? =
        (0 until chipsRow.childCount).map { chipsRow.getChildAt(it) as StickerChipView }.firstOrNull { it.on }

    internal fun selectedChipLabelForTest(): String? = selectedChip()?.label

    /** The selected label's bar / text box, in this view's coordinates (after layout). */
    internal fun selectedBarForTest(): RectF? = selectedChip()?.let { c -> c.barRect().also { it.offset(leftInThis(c), topInThis(c)) } }
    internal fun selectedLabelForTest(): RectF? = selectedChip()?.let { c -> c.labelRect().also { it.offset(leftInThis(c), topInThis(c)) } }

    /** Taps the category chip labelled [label], through its real click listener. */
    internal fun tapChipForTest(label: String) {
        (0 until chipsRow.childCount).map { chipsRow.getChildAt(it) as StickerChipView }.first { it.label == label }.performClick()
    }

    private fun leftInThis(v: View): Float {
        var x = 0f
        var cur = v
        while (cur !== this) {
            val p = cur.parent as View
            x += cur.left - p.scrollX
            cur = p
        }
        return x
    }

    private fun topInThis(v: View): Float {
        var y = 0f
        var cur = v
        while (cur !== this) {
            val p = cur.parent as View
            y += cur.top - p.scrollY
            cur = p
        }
        return y
    }

    /** sticker-search-pushes-results-off-screen regression seam — the first
     *  visible sticker tile's rect in THIS view's own coordinate space,
     *  computed by walking the real layout tree (tile -> [gridView] ->
     *  its [HorizontalScrollView] -> [column] -> this) and summing each
     *  ancestor's `left`/`top` relative to ITS OWN parent — the standard way
     *  to get an ancestor-relative rect without a real window attach, which
     *  a plain Robolectric-built view here has none of. `null` when nothing
     *  matched (nothing to check). */
    internal fun firstStickerTileRectForTest(): RectF? = tileRectForTest(0)

    /** The [index]th grid tile's rect (column-major), as [firstStickerTileRectForTest]. */
    internal fun tileRectForTest(index: Int): RectF? = gridView.getChildAt(index)?.let { rectInThisViewForTest(it) }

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

/**
 * One category label in the top row: the label drawn at a fixed baseline
 * with half of [StickerTabView.CHIP_GAP] either side (so the gaps are tap
 * targets too). While [on], it is white with a soft glow under a bar flush
 * with the view's top edge, which is the panel's.
 */
private class StickerChipView(context: Context, val label: String, private val scale: Float) : View(context) {

    var on = false
        set(value) {
            if (field == value) return
            field = value
            isSelected = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        textSize = StickerTabView.CHIP_FONT * scale
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val labelW = paint.measureText(label)
    private val padX get() = StickerTabView.CHIP_GAP / 2f * scale

    val textSizePx: Float get() = paint.textSize

    init {
        isClickable = true
        isFocusable = true
        contentDescription = label
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            (labelW + 2 * padX).roundToInt(),
            getDefaultSize((StickerTabView.TOP_ROW_H * scale).roundToInt(), heightMeasureSpec),
        )
    }

    fun labelRect(): RectF {
        val fm = paint.fontMetrics
        val base = StickerTabView.CHIP_BASELINE * scale
        return RectF(padX, base + fm.ascent, padX + labelW, base + fm.descent)
    }

    fun barRect(): RectF {
        val o = StickerTabView.CHIP_BAR_OVERHANG * scale
        return RectF(padX - o, 0f, padX + labelW + o, StickerTabView.CHIP_BAR_H * scale)
    }

    override fun onDraw(canvas: Canvas) {
        val base = StickerTabView.CHIP_BASELINE * scale
        if (on) {
            canvas.drawRect(barRect(), barPaint)
            paint.color = StickerTabView.COL_CHIP_ON
            paint.setShadowLayer(StickerTabView.CHIP_GLOW_RADIUS * scale, 0f, 0f, StickerTabView.COL_CHIP_GLOW)
        } else {
            paint.color = StickerTabView.COL_CHIP_OFF
            paint.clearShadowLayer()
        }
        canvas.drawText(label, padX, base, paint)
    }
}

/** One top-row icon button — `.cpmediarail .ric` (CSS ~1638-1645): grey by
 *  default, tinted to the accent while "on". Handles its own tap-to-toggle
 *  (search/favourites are simple on/off rail buttons in `makeRail()`,
 *  keyboard.html ~11426-11439 — no long-press involved).
 *
 *  The icon is a 24-unit outline glyph ([unit] du per unit, 2-unit stroke)
 *  centred on ([iconCx], [iconCy]) du inside whatever box the row gives it. */
private class RailIconView(
    context: Context,
    private val scale: Float,
    private val kind: Kind,
    private val accent: Int = Color.parseColor("#8E7BFF"),
    private val iconCx: Float,
    private val iconCy: Float,
    private val unit: Float,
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

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val iconMatrix = android.graphics.Matrix()
    private val iconPath = Path()

    override fun onDraw(canvas: Canvas) {
        val u = unit * scale
        // The glyph's 24-unit box, centred on (iconCx, iconCy).
        iconMatrix.setScale(u, u)
        iconMatrix.postTranslate(iconCx * scale - 12f * u, iconCy * scale - 12f * u)
        iconPath.reset()
        when (kind) {
            Kind.SEARCH -> {
                iconPath.addCircle(11f, 11f, 8f, Path.Direction.CW)
                iconPath.moveTo(21f, 21f)
                iconPath.lineTo(16.7f, 16.7f)
            }
            Kind.FAV -> iconPath.addPath(STAR)
        }
        iconPath.transform(iconMatrix)
        paint.color = if (on) accent else OFF
        paint.strokeWidth = 2f * u
        paint.style = if (kind == Kind.FAV && on) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        canvas.drawPath(iconPath, paint)
    }

    private companion object {
        val OFF = Color.parseColor("#808080")

        /** A five-point star in a 24-unit box, tips from y 2.3 to 21.7. */
        val STAR: Path = Path().apply {
            val outer = 10.7f
            val inner = 5.65f
            for (i in 0 until 10) {
                val r = if (i % 2 == 0) outer else inner
                val a = Math.PI / 5.0 * i - Math.PI / 2.0
                val x = 12f + (r * Math.cos(a)).toFloat()
                val y = 13f + (r * Math.sin(a)).toFloat()
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
    }
}

