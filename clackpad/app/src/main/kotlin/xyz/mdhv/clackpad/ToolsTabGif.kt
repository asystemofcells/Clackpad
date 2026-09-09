package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import org.json.JSONArray

/**
 * WAVE D — THE "MY GIFS" TAB. Register once: `ToolsTabGif.register()`.
 *
 * Native port of `assets/keyboard.html`'s `renderGifTab()` (~12290-12353)
 * and its `.cpgif-*`/`.cpmediarail`/`.cpmedia-search` CSS (~1642-1673): the
 * left rail (search toggle + the "recents" icon that, per the JS's own
 * `makeRail` wiring, actually drives the FAVOURITES filter —
 * `onFav:on=>{gifFavOnly=on;buildGrid();}` — the icon glyph and its filter
 * are simply named differently, and this view keeps that exact mismatch
 * rather than "fixing" a filter the JS doesn't actually offer), the search
 * box + its on-panel mini keyboard (there is no way to summon a REAL
 * Android soft keyboard from inside the IME's own window — see
 * [ClipTabView]'s class doc for the full reasoning this file follows
 * verbatim), and the horizontal masonry of GIF cells
 * ([GifMasonryMath]).
 */
object ToolsTabGif {
    const val ID = "gif"

    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> GifTabView(ctx, host, env) }
    }
}

/**
 * Favourites store for the GIF grid — same shape/reasoning as
 * `ToolsTabStickers.kt`'s own (private, not reusable across files) favourite
 * store: mirrors `keyboard.html`'s `favKey(kind)`/`isFav`/`toggleFav`
 * (~1649-1660) with `kind="gif"`, backed by the app's shared
 * `"clackpad_prefs"` [SharedPreferences] file instead of the WebView's
 * `localStorage` this native surface doesn't have.
 */
private object GifFavorites {
    private const val PREFS_NAME = "clackpad_prefs"
    private const val KIND = "gif"
    private fun key() = "clackpad_favs_$KIND"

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

    /** Returns `true` if [name] just became a favourite. */
    fun toggle(context: Context, name: String): Boolean {
        val favs = read(context)
        val becameFav = !favs.remove(name)
        if (becameFav) favs.add(name)
        write(context, favs)
        return becameFav
    }
}

/** Remembered UI selection, kept across tab switches (a fresh [GifTabView]
 *  is built every time this tab is opened — see [ToolsTabFactory]'s own
 *  doc) — this native port's equivalent of `keyboard.html`'s module-level
 *  `gifSearchQ`/`gifFavOnly` globals (keyboard.html ~12210) plus the
 *  mini-keyboard-open flag [ClipTabView] keeps per-instance for its own
 *  search box. */
private object GifTabState {
    var query: String = ""
    var searchOpen: Boolean = false
    var searchKbOpen: Boolean = false
    var favOnly: Boolean = false
}

/** One online search hit — mirrors [ToolsHostCallbacks.onGifSearchResults]'s
 *  JSON shape: `{"id":String,"thumb":String,"full":String}`. */
private data class GifOnlineHit(val id: String, val thumb: String, val full: String) {
    companion object {
        fun parseList(json: String): List<GifOnlineHit> = runCatching {
            val arr = JSONArray(json)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                GifOnlineHit(o.optString("id"), o.optString("thumb"), o.optString("full"))
            }
        }.getOrDefault(emptyList())
    }
}

/**
 * Decodes a LOCAL GIF file (from the same `filesDir/gifs` folder
 * `HorizKeebService.gifsDir()` writes into — this tab is native code in the
 * same process, so it resolves a name to a file directly, exactly like
 * `StickerThumbnailLoader` does for stickers) into a playable
 * [AnimatedImageDrawable] off the UI thread via [ImageDecoder] (API 28+ —
 * this module's `minSdk` — so no static-image fallback path is needed). A
 * missing/corrupt/non-animated file falls back to whatever
 * [ImageDecoder] itself produces (a still [Drawable] for a non-animated
 * GIF), or `null` (draw the grey placeholder) if decoding fails outright.
 */
private class GifThumbnailLoader(private val context: Context) {
    private val cache = HashMap<String, Drawable>()
    private val inflight = HashSet<String>()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gif-thumb").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var shutdown = false

    private fun gifsDir(): File = File(context.filesDir, "gifs")

    /** Serves [name]'s drawable from cache / disk, firing [onReady] on the
     *  MAIN thread at most once per call; `null` means "draw the
     *  placeholder". Never throws. */
    fun load(name: String, onReady: (Drawable?) -> Unit) {
        cache[name]?.let { onReady(it); return }
        val file = File(gifsDir(), name)
        if (!file.exists()) {
            onReady(null)
            return
        }
        if (!inflight.add(name)) return // a previous request will deliver via the cache once done
        executor.execute {
            val drawable = runCatching {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeDrawable(source)
            }.getOrNull()
            main.post {
                inflight.remove(name)
                if (shutdown) return@post
                if (drawable != null) cache[name] = drawable
                onReady(drawable)
            }
        }
    }

    fun shutdown() {
        shutdown = true
        executor.shutdownNow()
        cache.values.forEach { (it as? AnimatedImageDrawable)?.stop() }
    }
}

/**
 * The GIF tab body. EVERYTHING IS DRAWN ON CANVAS, IN DESIGN UNITS — same
 * discipline as [ClipTabView]/[NativeToolsPanel]: [onDraw] wraps its whole
 * body in one `canvas.scale(env.scale, env.scale)`, so every constant below
 * is the literal CSS pixel number from `keyboard.html`'s `.cpgif-*`/
 * `.cpmediarail`/`.cpmedia-search` rules. Touch coordinates arrive in px and
 * are converted back to design units before any hit-testing.
 */
class GifTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context), ToolsHostCallbacks, Drawable.Callback {

    private companion object {
        // ── rail (.cpmediarail, CSS ~1642-1649 — shared with Stickers) ──
        const val RAIL_W = 152f
        const val RAIL_PAD_TOP = 46f
        const val RAIL_ICON_SIZE = 66f
        const val RAIL_GAP = 44f

        // ── search box (.cpmedia-search, CSS ~1651-1654) ──
        // margin:0 24px 24px -> top 0, right/left 24, bottom 24.
        const val SEARCH_MARGIN_SIDE = 24f
        const val SEARCH_MARGIN_BOTTOM = 24f
        const val SEARCH_PAD_V = 22f
        const val SEARCH_PAD_H = 26f
        const val SEARCH_RADIUS = 20f
        const val SEARCH_FONT = 34f
        const val SEARCH_CLEAR_SIZE = 34f
        // Measured off scripts/tools_panel_ref_media.mjs --tab gif's own
        // tab_gif_search.json (`.cpmedia-search`'s real rendered box: padding
        // 22px top/bottom + a 34px line at normal line-height, browser-
        // rounded) — same "measured, not re-derived from a CSS calc()"
        // discipline as ClipTabView's own SEARCH_BOX_H.
        const val SEARCH_BOX_H = 84f

        // Mini search keyboard — same geometry/behaviour as ClipTabView's
        // own buildClipSearchKeys() port (there is no separate CSS for this;
        // it is this native port's OWN affordance, not a `.cpgif-*` rule).
        const val SEARCHKB_ROW_H = 72f
        const val SEARCHKB_GAP = 8f
        const val SEARCHKB_COLS = 9
        const val SEARCHKB_KEY_RADIUS = 10f
        const val SEARCHKB_KEY_FONT = 24f
        const val SEARCHKB_WIDE_FONT = 20f

        // ── masonry (.cpgif-cell / .cpgif-onlinetag / .cpgif-nomatch) ──
        const val ONLINETAG_PAD_H = 14f
        const val ONLINETAG_RADIUS = 999f
        const val ONLINETAG_FONT = 22f
        const val ONLINETAG_MARGIN = 10f
        const val NOMATCH_FONT = 32f
        const val NOMATCH_PAD_H = 60f

        // ── empty state (.cpempty / .cpempty-msg, CSS ~1761-1763) ──
        const val EMPTY_IMG_W = 220f
        const val EMPTY_MSG_FONT = 30f
        const val EMPTY_MSG_LINE_MULT = 1.4f
        const val EMPTY_GAP = 22f
        const val EMPTY_PAD_V = 20f
        const val EMPTY_PAD_H = 60f

        const val TAP_SLOP_DP = 8f

        val CLIP_SEARCH_KEYS = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray()
    }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d
    private fun toDu(px: Float): Float = px / env.scale

    private var names: List<String> = emptyList()
    private var onlineHits: List<GifOnlineHit>? = null
    private var onlineSearchInFlight = false
    private val loader = GifThumbnailLoader(context)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val boldTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val iconCache = HashMap<Int, Drawable?>()
    private val cellDrawables = HashMap<String, Drawable?>()

    // R5-9/10 ("GIFs section messed up; empty-state illustration not
    // visible") — `.cpempty img` (keyboard.html:1762) is `img/empty_bowl.jpg`,
    // a real bundled asset (assets/img/empty_bowl.jpg, 640x714 — see
    // renderMediaEmpty()'s own "DEBLOAT D3" comment, keyboard.html ~12152-
    // 12155: the SAME illustration DictionaryActivity/ReviewActivity/
    // SettingsActivity already show for their own empty states); this tab
    // previously drew a flat `rgba(255,255,255,.12)` disc in its place
    // (see [drawEmptyState]'s pre-fix doc, still true of the fallback path
    // below) — on the tab's actual black background that disc is next to
    // imperceptible, which is exactly the "illustration not visible"
    // report. Decoded off the UI thread (asset I/O), once per [GifTabView]
    // instance (a fresh view is built each time this tab opens — see
    // [ToolsTabFactory]'s own doc — so this is not a process-lifetime
    // cache), cached, then [invalidate]d; `null` until that decode
    // completes (or if it fails) — [drawEmptyState] falls back to the
    // placeholder disc meanwhile, same "never crash, just degrade"
    // convention as [GifThumbnailLoader]/`StickerThumbnailLoader`.
    private var emptyBowlBitmap: Bitmap? = null
    private var emptyBowlLoadStarted = false

    private fun ensureEmptyBowlLoading() {
        if (emptyBowlLoadStarted) return
        emptyBowlLoadStarted = true
        val assets = context.assets
        Thread({
            val bmp = runCatching {
                assets.open("img/empty_bowl.jpg").use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
            callbackHandler.post {
                emptyBowlBitmap = bmp
                invalidate()
            }
        }, "gif-empty-bowl").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** R5-9/10 test-only seam: performs [ensureEmptyBowlLoading]'s decode
     *  SYNCHRONOUSLY on the calling thread instead of a background [Thread],
     *  so a test doesn't need to sleep/poll for a real thread to finish
     *  before asserting on [emptyBowlBitmapForTest] — the real production
     *  path is exercised by [ToolsTabGifRenderTest]'s async render instead.
     *  Returns the decoded [Bitmap] (or `null` on a failed decode). */
    internal fun loadEmptyBowlSyncForTest(): Bitmap? {
        emptyBowlLoadStarted = true
        val bmp = runCatching {
            context.assets.open("img/empty_bowl.jpg").use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
        emptyBowlBitmap = bmp
        return bmp
    }

    internal fun emptyBowlBitmapForTest(): Bitmap? = emptyBowlBitmap

    /** R5-9/10 test-only seam: freezes [emptyBowlBitmap] at "load already
     *  attempted, nothing decoded yet" — the state a real device is briefly
     *  in between opening the tab and the background decode landing — WITHOUT
     *  spinning [ensureEmptyBowlLoading]'s real background [Thread] (whose
     *  [Handler] post a plain unit test has no reason to also wait out). Lets
     *  a test deterministically render the "still falling back to the
     *  placeholder disc" frame for comparison. */
    internal fun freezeEmptyBowlAsNotYetLoadedForTest() {
        emptyBowlLoadStarted = true
    }

    init {
        isClickable = true
        contentDescription = "GIFs"
        refresh()
    }

    private fun refresh() {
        names = runCatching {
            val arr = JSONArray(host.gifList())
            List(arr.length()) { arr.getString(it) }
        }.getOrDefault(emptyList())
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        loader.shutdown()
    }

    // ── ToolsHostCallbacks ──────────────────────────────────────────────

    override fun onGifSearchResults(json: String) {
        onlineSearchInFlight = false
        onlineHits = GifOnlineHit.parseList(json)
        invalidate()
    }

    override fun onGifSearchError(message: String) {
        onlineSearchInFlight = false
        onlineHits = emptyList()
        invalidate()
    }

    // ── Drawable.Callback (animated GIF frames invalidate via this) ──────

    private val callbackHandler = Handler(Looper.getMainLooper())

    override fun invalidateDrawable(who: Drawable) = invalidate()
    override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
        callbackHandler.postAtTime(what, who, `when`)
    }
    override fun unscheduleDrawable(who: Drawable, what: Runnable) {
        callbackHandler.removeCallbacks(what, who)
    }

    // ── data shaping — mirrors buildGrid()'s own filter ──────────────────

    private fun filteredLocal(): List<String> {
        val q = GifTabState.query
        return names.filter { n ->
            (q.isEmpty() || n.lowercase().contains(q.lowercase())) &&
                (!GifTabState.favOnly || GifFavorites.isFav(context, n))
        }
    }

    private fun onlineAllowedNow(): Boolean = host.capabilities.onlineGifAllowed

    /** Mirrors `CFG.gifOnlineEnabled&&!gifFavOnly&&gifSearchQ&&gifOnlineHits`
     *  — online results only ever show alongside a non-empty query, never
     *  under the favourites filter. */
    private fun visibleOnlineHits(): List<GifOnlineHit> {
        if (!onlineAllowedNow() || GifTabState.favOnly || GifTabState.query.isEmpty()) return emptyList()
        return onlineHits ?: emptyList()
    }

    // ── layout (design units) ────────────────────────────────────────────

    private data class RailIconRect(val kind: RailIconKind, val rect: RectF)
    private enum class RailIconKind { SEARCH, RECENTS }
    private data class KeyRect(val ch: Char, val wide: Boolean, val rect: RectF)

    private class Regions(
        val duW: Float, val duH: Float,
        val railIcons: List<RailIconRect>,
        val bodyLeft: Float,
        val searchBoxRect: RectF?, val searchClearRect: RectF?, val searchKeys: List<KeyRect>,
        val scrollRect: RectF,
    )

    private fun computeRegions(): Regions {
        val duW = toDu(width.toFloat())
        val duH = toDu(height.toFloat())
        val railIcons = listOf(
            RailIconRect(
                RailIconKind.SEARCH,
                RectF(
                    (RAIL_W - RAIL_ICON_SIZE) / 2f, RAIL_PAD_TOP,
                    (RAIL_W - RAIL_ICON_SIZE) / 2f + RAIL_ICON_SIZE, RAIL_PAD_TOP + RAIL_ICON_SIZE,
                ),
            ),
            RailIconRect(
                RailIconKind.RECENTS,
                RectF(
                    (RAIL_W - RAIL_ICON_SIZE) / 2f, RAIL_PAD_TOP + RAIL_ICON_SIZE + RAIL_GAP,
                    (RAIL_W - RAIL_ICON_SIZE) / 2f + RAIL_ICON_SIZE, RAIL_PAD_TOP + RAIL_ICON_SIZE + RAIL_GAP + RAIL_ICON_SIZE,
                ),
            ),
        )
        val bodyLeft = RAIL_W
        val bodyW = (duW - bodyLeft).coerceAtLeast(0f)

        var y = 0f
        var searchBoxRect: RectF? = null
        var searchClearRect: RectF? = null
        val searchKeys = ArrayList<KeyRect>()
        if (GifTabState.searchOpen) {
            val boxLeft = bodyLeft + SEARCH_MARGIN_SIDE
            val boxRight = bodyLeft + bodyW - SEARCH_MARGIN_SIDE
            val boxH = SEARCH_BOX_H
            searchBoxRect = RectF(boxLeft, y, boxRight, y + boxH)
            if (GifTabState.query.isNotEmpty()) {
                searchClearRect = RectF(
                    boxRight - SEARCH_PAD_H - SEARCH_CLEAR_SIZE, searchBoxRect.top,
                    boxRight - SEARCH_PAD_H, searchBoxRect.bottom,
                )
            }
            y += boxH
            if (GifTabState.searchKbOpen) {
                val kbLeft = boxLeft
                val kbRight = boxRight
                val kbW = kbRight - kbLeft
                val colW = (kbW - (SEARCHKB_COLS - 1) * SEARCHKB_GAP) / SEARCHKB_COLS
                var col = 0
                var row = 0
                for (ch in CLIP_SEARCH_KEYS) {
                    val x = kbLeft + col * (colW + SEARCHKB_GAP)
                    val ky = y + row * (SEARCHKB_ROW_H + SEARCHKB_GAP)
                    searchKeys += KeyRect(ch, false, RectF(x, ky, x + colW, ky + SEARCHKB_ROW_H))
                    col++
                    if (col >= SEARCHKB_COLS) { col = 0; row++ }
                }
                val wideW = colW * 4 + SEARCHKB_GAP * 3
                val wy = y + row * (SEARCHKB_ROW_H + SEARCHKB_GAP)
                searchKeys += KeyRect(' ', true, RectF(kbLeft, wy, kbLeft + wideW, wy + SEARCHKB_ROW_H))
                searchKeys += KeyRect('\b', true, RectF(kbRight - wideW, wy, kbRight, wy + SEARCHKB_ROW_H))
                y = wy + SEARCHKB_ROW_H
            }
            y += SEARCH_MARGIN_BOTTOM
        }
        val scrollRect = RectF(bodyLeft, y, bodyLeft + bodyW, max(y, duH))
        return Regions(duW, duH, railIcons, bodyLeft, searchBoxRect, searchClearRect, searchKeys, scrollRect)
    }

    // ── drawing ───────────────────────────────────────────────────────────

    private var scrollXDu = 0f

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)

        if (names.isEmpty() && !onlineAllowedNow()) {
            drawEmptyState(canvas, toDu(width.toFloat()), toDu(height.toFloat()))
            canvas.restore()
            return
        }

        val r = computeRegions()
        drawRail(canvas, r)
        drawSearch(canvas, r)
        drawMasonry(canvas, r)

        canvas.restore()
    }

    /** [drawEmptyState]'s own layout — factored out so a test can sample
     *  [imgRect] directly rather than guessing where the illustration landed
     *  (the text baseline colour is much brighter than either the real photo
     *  or the placeholder disc, so a test scanning the WHOLE canvas for
     *  "lit" pixels would mostly be measuring the — unchanged — message,
     *  not this fix). */
    private class EmptyStateLayout(val imgRect: RectF, val textLeft: Float, val textTop: Float, val textLayout: StaticLayout)

    /**
     * `.cpempty{flex:1;flex-direction:column;align-items:center;
     * justify-content:center;gap:22px;padding:20px 60px}` — a column of
     * [image, message] CENTRED AS A WHOLE within the (vertically-padded)
     * body, using each piece's ACTUAL measured height (the message wraps to
     * 2 lines at typical panel widths — reading `layout.height` here rather
     * than assuming a single `EMPTY_MSG_FONT`-tall line previously threw the
     * whole block noticeably off-centre).
     */
    private fun computeEmptyStateLayout(duW: Float, duH: Float): EmptyStateLayout {
        ensureEmptyBowlLoading()
        val bmp = emptyBowlBitmap
        val cx = duW / 2f

        // .cpempty img{width:220px;height:auto} — the browser sizes the
        // illustration to its OWN aspect ratio at a fixed width, it doesn't
        // stretch/crop it; do the same once the real bitmap is in (640x714
        // — see [ensureEmptyBowlLoading]'s own doc), and fall back to a
        // simple square placeholder disc (the pre-fix behaviour) for the
        // one frame or two before that decode lands, or if it ever fails.
        val imgH = if (bmp != null && bmp.width > 0) EMPTY_IMG_W * bmp.height / bmp.width else EMPTY_IMG_W

        val msg = "No GIFs added yet. Tap to add some from your gallery."
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#A8A8B2")
            textSize = EMPTY_MSG_FONT
            // Deliberately NOT Paint.Align.CENTER — see SignTabView.drawHint's
            // doc for why a CENTER-aligned Paint fed into StaticLayout
            // double-applies the centering (ALIGN_CENTER below already does
            // it) and shifts the whole line left by half its own width.
        }
        val availW = (duW - 2 * EMPTY_PAD_H).coerceAtLeast(1f).roundToInt()
        val layout = StaticLayout.Builder.obtain(msg, 0, msg.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, EMPTY_MSG_LINE_MULT)
            .build()

        val contentH = imgH + EMPTY_GAP + layout.height
        val availH = (duH - 2 * EMPTY_PAD_V).coerceAtLeast(contentH)
        val y = EMPTY_PAD_V + (availH - contentH) / 2f
        val imgRect = RectF(cx - EMPTY_IMG_W / 2f, y, cx + EMPTY_IMG_W / 2f, y + imgH)
        return EmptyStateLayout(imgRect, cx - availW / 2f, y + imgH + EMPTY_GAP, layout)
    }

    private fun drawEmptyState(canvas: Canvas, duW: Float, duH: Float) {
        // Tapping anywhere opens Settings' GIFs import section, same as the
        // JS's `wrap.addEventListener('click', ...)`.
        val l = computeEmptyStateLayout(duW, duH)
        val bmp = emptyBowlBitmap
        if (bmp != null) {
            canvas.drawBitmap(bmp, null, l.imgRect, bitmapPaint)
        } else {
            fillPaint.color = Color.argb(30, 255, 255, 255)
            canvas.drawCircle(l.imgRect.centerX(), l.imgRect.centerY(), l.imgRect.width() / 2f, fillPaint)
        }

        canvas.save()
        canvas.translate(l.textLeft, l.textTop)
        l.textLayout.draw(canvas)
        canvas.restore()
    }

    /** R5-9/10 test-only seam: the illustration's own drawn rect (design
     *  units, this view's own coordinate space) for the CURRENT [width]/
     *  [height] — lets a test sample exactly where [drawEmptyState] paints
     *  the image, without duplicating its centring math or getting thrown
     *  off by the (unchanged, much brighter) message text nearby. */
    internal fun emptyStateImageRectForTest(): RectF =
        computeEmptyStateLayout(toDu(width.toFloat()), toDu(height.toFloat())).imgRect

    private fun drawRail(canvas: Canvas, r: Regions) {
        for (ri in r.railIcons) {
            val on = when (ri.kind) {
                RailIconKind.SEARCH -> GifTabState.searchOpen
                RailIconKind.RECENTS -> GifTabState.favOnly
            }
            val color = if (on) env.theme.glowColor else Color.parseColor("#8B8B93")
            val res = when (ri.kind) {
                RailIconKind.SEARCH -> R.drawable.ic_search
                RailIconKind.RECENTS -> R.drawable.ic_tools_recents
            }
            drawIconRes(canvas, res, ri.rect.centerX(), ri.rect.centerY(), RAIL_ICON_SIZE * 0.85f, color)
        }
    }

    private fun drawSearch(canvas: Canvas, r: Regions) {
        val box = r.searchBoxRect ?: return
        fillPaint.color = Color.argb(18, 255, 255, 255) // rgba(255,255,255,.07)
        canvas.drawRoundRect(box, SEARCH_RADIUS, SEARCH_RADIUS, fillPaint)

        val query = GifTabState.query
        textPaint.color = if (query.isEmpty()) Color.parseColor("#7A7A82") else Color.parseColor("#F2F2F4")
        textPaint.textSize = SEARCH_FONT
        textPaint.textAlign = Paint.Align.LEFT
        val label = query.ifEmpty { if (onlineAllowedNow()) "Search GIFs (local + online)" else "Search GIFs by name" }
        val textRight = r.searchClearRect?.left?.minus(12f) ?: (box.right - SEARCH_PAD_H)
        val ellipsized = android.text.TextUtils.ellipsize(label, textPaint, (textRight - (box.left + SEARCH_PAD_H)).coerceAtLeast(0f), android.text.TextUtils.TruncateAt.END)
        drawBaselineCentered(canvas, ellipsized.toString(), box.left + SEARCH_PAD_H, box.centerY(), textPaint, Paint.Align.LEFT)

        r.searchClearRect?.let { clr ->
            textPaint.color = Color.parseColor("#8A84A8")
            textPaint.textSize = SEARCH_CLEAR_SIZE
            drawBaselineCentered(canvas, "×", clr.centerX(), clr.centerY(), textPaint, Paint.Align.CENTER)
        }

        for (key in r.searchKeys) {
            fillPaint.color = Color.parseColor("#1C1C24")
            canvas.drawRoundRect(key.rect, SEARCHKB_KEY_RADIUS, SEARCHKB_KEY_RADIUS, fillPaint)
            strokePaint.strokeWidth = 1f
            strokePaint.color = Color.argb(18, 255, 255, 255)
            canvas.drawRoundRect(key.rect, SEARCHKB_KEY_RADIUS, SEARCHKB_KEY_RADIUS, strokePaint)
            val label2 = when (key.ch) { ' ' -> "space"; '\b' -> "⌫"; else -> key.ch.toString() }
            textPaint.color = if (key.wide) Color.parseColor("#B7B3CC") else Color.parseColor("#E6E6EE")
            textPaint.textSize = if (key.wide) SEARCHKB_WIDE_FONT else SEARCHKB_KEY_FONT
            drawBaselineCentered(canvas, label2, key.rect.centerX(), key.rect.centerY(), textPaint, Paint.Align.CENTER)
        }
    }

    /**
     * `.cpgif-scroll{-webkit-mask-image / mask-image:linear-gradient(90deg,
     * transparent,#000 3%)}` (CSS ~1663-1664): the strip's own LEFT edge
     * fades in over its first 3% of width (transparent → fully opaque),
     * then stays fully opaque the rest of the way — a CSS `mask-image`
     * gradient with only two stops clamps to its last colour past that
     * stop, it doesn't loop/repeat. Reproduced here by drawing every cell
     * (+ the no-match message) into an offscreen layer, then multiplying
     * that layer's ALPHA by a matching [LinearGradient] via
     * [PorterDuff.Mode.DST_IN] before compositing it back — the Canvas
     * equivalent of a CSS alpha mask (no drawable/View-level mask API this
     * simple exists on a plain [Canvas]).
     */
    private fun drawMasonry(canvas: Canvas, r: Regions) {
        canvas.save()
        canvas.clipRect(r.scrollRect)
        val layer = canvas.saveLayer(r.scrollRect, null)

        val local = filteredLocal()
        val online = visibleOnlineHits()
        val localHeights = local.indices.map { GifMasonryMath.heightFor(it) }
        val onlineHeights = online.indices.map { GifMasonryMath.heightFor(it) }
        val allHeights = localHeights + onlineHeights
        if (allHeights.isEmpty()) {
            drawNoMatch(canvas, r.scrollRect)
        } else {
            val frames = GifMasonryMath.layoutWithHeights(allHeights, r.scrollRect.height())
            val contentW = GifMasonryMath.contentWidthOf(frames)
            val maxScroll = max(0f, contentW - r.scrollRect.width())
            scrollXDu = scrollXDu.coerceIn(0f, maxScroll)

            for (f in frames) {
                val cellRect = RectF(
                    r.scrollRect.left + f.x - scrollXDu, r.scrollRect.top + f.y,
                    r.scrollRect.left + f.right - scrollXDu, r.scrollRect.top + f.bottom,
                )
                if (cellRect.right < r.scrollRect.left || cellRect.left > r.scrollRect.right) continue // off-screen
                if (f.index < local.size) {
                    drawLocalCell(canvas, cellRect, local[f.index])
                } else {
                    drawOnlineCell(canvas, cellRect, online[f.index - local.size])
                }
            }
        }

        drawScrollEdgeFadeMask(canvas, r.scrollRect)
        canvas.restoreToCount(layer)
        canvas.restore()
    }

    private fun drawScrollEdgeFadeMask(canvas: Canvas, scrollRect: RectF) {
        val fadeWidth = scrollRect.width() * 0.03f
        if (fadeWidth <= 0f) return
        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                scrollRect.left, 0f, scrollRect.left + fadeWidth, 0f,
                Color.TRANSPARENT, Color.BLACK, // only the alpha channel is used (DST_IN below)
                Shader.TileMode.CLAMP,
            )
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        canvas.drawRect(scrollRect, maskPaint)
    }

    private fun drawLocalCell(canvas: Canvas, box: RectF, name: String) {
        fillPaint.color = Color.parseColor("#D7D7D7")
        canvas.drawRoundRect(box, 24f, 24f, fillPaint)
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(box, 24f, 24f, Path.Direction.CW) })
        val cached = cellDrawables[name]
        if (cached == null && !cellDrawables.containsKey(name)) {
            cellDrawables[name] = null // mark in-flight so we don't re-request every frame
            loader.load(name) { drawable ->
                cellDrawables[name] = drawable
                if (drawable is AnimatedImageDrawable) {
                    drawable.callback = this
                    drawable.start()
                }
                invalidate()
            }
        }
        cached?.let { dr ->
            // object-fit:cover within the cell box.
            val iw = dr.intrinsicWidth.takeIf { it > 0 } ?: box.width().toInt()
            val ih = dr.intrinsicHeight.takeIf { it > 0 } ?: box.height().toInt()
            val scale = max(box.width() / iw, box.height() / ih)
            val dw = iw * scale
            val dh = ih * scale
            val left = box.left + (box.width() - dw) / 2f
            val top = box.top + (box.height() - dh) / 2f
            dr.setBounds(left.roundToInt(), top.roundToInt(), (left + dw).roundToInt(), (top + dh).roundToInt())
            dr.draw(canvas)
        }
        canvas.restore()
    }

    /** No native fetch of the online thumbnail's actual pixels — [ToolsHost]
     *  has no "download this URL's bytes for me to paint" method (only
     *  [ToolsHost.insertGifOnline], which downloads-and-inserts on tap), so
     *  this draws the same placeholder tile local cells use, plus the
     *  "Online" tag, which is the part users actually rely on to tell the
     *  two kinds of result apart. See this file's own report for this
     *  documented residual. */
    private fun drawOnlineCell(canvas: Canvas, box: RectF, hit: GifOnlineHit) {
        fillPaint.color = Color.parseColor("#D7D7D7")
        canvas.drawRoundRect(box, 24f, 24f, fillPaint)

        val tagText = "Online"
        boldTextPaint.textSize = ONLINETAG_FONT
        boldTextPaint.textAlign = Paint.Align.LEFT
        val tw = boldTextPaint.measureText(tagText)
        val tagRect = RectF(
            box.left + ONLINETAG_MARGIN, box.bottom - ONLINETAG_MARGIN - (ONLINETAG_FONT * 1.7f),
            box.left + ONLINETAG_MARGIN + tw + ONLINETAG_PAD_H * 2f, box.bottom - ONLINETAG_MARGIN,
        )
        fillPaint.color = Color.argb(153, 0, 0, 0) // rgba(0,0,0,.6)
        canvas.drawRoundRect(tagRect, ONLINETAG_RADIUS, ONLINETAG_RADIUS, fillPaint)
        boldTextPaint.color = Color.WHITE
        drawBaselineCentered(canvas, tagText, tagRect.centerX(), tagRect.centerY(), boldTextPaint, Paint.Align.CENTER)
    }

    private fun drawNoMatch(canvas: Canvas, rect: RectF) {
        val msg = if (GifTabState.query.isNotEmpty()) "No GIFs match \"${GifTabState.query}\"" else "No GIFs yet"
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#7A7A82")
            textSize = NOMATCH_FONT
            textAlign = Paint.Align.CENTER
        }
        drawBaselineCentered(canvas, msg, rect.centerX(), rect.centerY(), tp, Paint.Align.CENTER)
    }

    // ── small drawing helpers ──────────────────────────────────────────

    private fun drawBaselineCentered(canvas: Canvas, text: String, x: Float, y: Float, p: Paint, align: Paint.Align) {
        val prevAlign = p.textAlign
        p.textAlign = align
        val fm = p.fontMetrics
        val baseline = y - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, x, baseline, p)
        p.textAlign = prevAlign
    }

    private fun drawIconRes(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizeDu: Float, color: Int) {
        val dw = iconCache.getOrPut(resId) { ContextCompat.getDrawable(context, resId) } ?: return
        val half = sizeDu / 2f
        dw.setTint(color)
        dw.setBounds((cx - half).roundToInt(), (cy - half).roundToInt(), (cx + half).roundToInt(), (cy + half).roundToInt())
        dw.draw(canvas)
    }

    // ── touch ─────────────────────────────────────────────────────────────

    private var trackingPointerId = -1
    private var downXpx = 0f
    private var downYpx = 0f
    private var lastXpx = 0f
    private var moved = false
    private var horizontalDrag = false
    private var dragAccumDu = 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downXpx = event.x; downYpx = event.y; lastXpx = event.x
                moved = false; horizontalDrag = false; dragAccumDu = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx); val y = event.getY(idx)
                if (!moved && (abs(x - downXpx) > dp(TAP_SLOP_DP) || abs(y - downYpx) > dp(TAP_SLOP_DP))) {
                    moved = true
                    horizontalDrag = abs(x - downXpx) >= abs(y - downYpx)
                }
                if (horizontalDrag && names.isNotEmpty()) {
                    val dxDu = toDu(x) - toDu(lastXpx)
                    scrollXDu -= dxDu
                    invalidate()
                }
                lastXpx = x
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) handleTap(toDu(downXpx), toDu(downYpx))
                reset()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun reset() {
        trackingPointerId = -1
        moved = false
        horizontalDrag = false
    }

    private fun handleTap(duX: Float, duY: Float) {
        if (names.isEmpty() && !onlineAllowedNow()) {
            host.openSettingsSection("gifs")
            env.closePanel()
            return
        }
        val r = computeRegions()
        for (ri in r.railIcons) {
            if (ri.rect.contains(duX, duY)) {
                when (ri.kind) {
                    RailIconKind.SEARCH -> {
                        GifTabState.searchOpen = !GifTabState.searchOpen
                        if (!GifTabState.searchOpen) {
                            GifTabState.query = ""
                            GifTabState.searchKbOpen = false
                            onlineHits = null
                        }
                    }
                    RailIconKind.RECENTS -> GifTabState.favOnly = !GifTabState.favOnly
                }
                invalidate()
                return
            }
        }
        r.searchBoxRect?.let { box ->
            if (box.contains(duX, duY) && r.searchClearRect?.contains(duX, duY) != true) {
                GifTabState.searchKbOpen = !GifTabState.searchKbOpen
                invalidate()
                return
            }
        }
        r.searchClearRect?.let { clr ->
            if (clr.contains(duX, duY)) {
                GifTabState.query = ""
                onlineHits = null
                invalidate()
                return
            }
        }
        for (key in r.searchKeys) {
            if (key.rect.contains(duX, duY)) {
                GifTabState.query = if (key.ch == '\b') GifTabState.query.dropLast(1) else GifTabState.query + key.ch
                onQueryChanged()
                return
            }
        }
        if (!r.scrollRect.contains(duX, duY)) return
        val local = filteredLocal()
        val online = visibleOnlineHits()
        val localHeights = local.indices.map { GifMasonryMath.heightFor(it) }
        val onlineHeights = online.indices.map { GifMasonryMath.heightFor(it) }
        val frames = GifMasonryMath.layoutWithHeights(localHeights + onlineHeights, r.scrollRect.height())
        val hit = frames.firstOrNull { f ->
            val left = r.scrollRect.left + f.x - scrollXDu
            val top = r.scrollRect.top + f.y
            duX in left..(left + f.w) && duY in top..(top + f.h)
        } ?: return
        if (hit.index < local.size) {
            val name = local[hit.index]
            host.insertGif(name)
            host.vibrate("suggest")
            env.closePanel()
        } else {
            val onlineHit = online[hit.index - local.size]
            host.insertGifOnline(onlineHit.full)
            host.vibrate("suggest")
            env.closePanel()
        }
    }

    private fun onQueryChanged() {
        onlineHits = null
        if (onlineAllowedNow() && GifTabState.query.isNotEmpty()) {
            onlineSearchInFlight = true
            host.gifSearchOnline(GifTabState.query)
        }
        invalidate()
    }
}
