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
 * box, and the horizontal masonry of GIF cells ([GifMasonryMath]).
 *
 * SEARCH IS NOT AN ON-CANVAS MINI KEYBOARD ANY MORE (round-7/item4). It used
 * to be: a canvas-drawn a-z0-9 mini keyboard under the search box, because
 * the IME's own input-view window is not focusable and a real `EditText`
 * here can never be typed into (see [ClipTabView]'s class doc for the full
 * reasoning this file used to follow verbatim). The 🔍 rail icon now HANDS
 * THE SEARCH OVER: [ToolsHost.openKeyboardSearch] closes this panel and
 * puts the real board into query mode, matching-GIF thumbnails land where
 * the trackpad row normally is, and this tab hands over
 * [KeyboardSearchCallback] to keep running its OWN local-file filtering and
 * [ToolsHost.gifSearchOnline] online search exactly as before (see
 * [GifTabView.onQueryChanged]/`pushGifSearchResults`) — no new network code.
 * Generalises the same handoff [KeyboardSearchKind.EMOJI]/
 * [KeyboardSearchKind.DICT] already established (round-5/item1); NEW
 * behaviour beyond `keyboard.html`, which never offered anything but the
 * in-panel mini keyboard here.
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
internal object GifFavorites { // internal, not private: DefaultGifsFirstRunTest drives the real store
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
 *  doc, including the rebuild [ToolsHost.openKeyboardSearch] causes on
 *  return) — this native port's equivalent of `keyboard.html`'s
 *  module-level `gifSearchQ`/`gifFavOnly` globals (keyboard.html ~12210).
 *  round-7/item4 dropped `searchOpen`/`searchKbOpen`: the search box + mini
 *  keyboard they gated are gone (search hands off to the REAL keyboard
 *  now), so there is no more in-panel "is search open" state to remember. */
internal object GifTabState { // internal, not private: DefaultGifsFirstRunTest resets the process-wide filter
    var query: String = ""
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
 * What the keyboard-search results row paints in a bundled default GIF's cell while its
 * thumbnail is still decoding (or never decodes): the readable manifest title, wrapped over a
 * few lines, instead of the board's own fallback, which is the raw file name tail-ellipsised
 * into a square cell ("…s-fine-dog.gif").
 *
 * It rides the board's existing `thumbs` channel ([ToolsHost.setKeyboardSearchResults]), so
 * neither board view changes and, crucially, neither does the tap routing: the board resolves a
 * tap by the LABEL string it was given (still the file name, see [GifTabView.pushGifSearchResults]);
 * this only changes what is painted. Sized from its own bounds, so it is unit-agnostic (the
 * portrait and landscape boards both draw their cells in design units). The board has already
 * clipped to the rounded cell, so the tint is a plain rect. The user's own files never get one:
 * they keep the board's file-name fallback.
 */
internal class GifTitleDrawable(private val title: String) : Drawable() {
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(15, 255, 255, 255) }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E4E4EC")
        typeface = Typeface.SANS_SERIF
    }
    private var layout: StaticLayout? = null
    private var layoutW = -1
    private var layoutH = -1

    /** The text this cell shows, for tests and accessibility. */
    val text: String get() = title

    private fun layoutFor(w: Int, h: Int): StaticLayout? {
        if (w <= 0 || h <= 0) return null
        if (layout != null && layoutW == w && layoutH == h) return layout
        val pad = h * PAD_FRAC
        val avail = (w - 2 * pad).toInt().coerceAtLeast(1)
        var size = (h * FONT_FRAC).coerceAtLeast(1f)
        textPaint.textSize = size
        // A word wider than the cell would be broken mid-word ("Technica/lly"): shrink the type, down to a
        // floor, until the longest word fits on a line of its own.
        val longest = title.split(Regex("\\s+")).maxOfOrNull { textPaint.measureText(it) } ?: 0f
        if (longest > avail) {
            size = (size * avail / longest).coerceAtLeast(h * MIN_FONT_FRAC).coerceAtLeast(1f)
            textPaint.textSize = size
        }
        val fm = textPaint.fontMetrics
        val lineH = (fm.descent - fm.ascent).coerceAtLeast(1f)
        val lines = ((h - 2 * pad) / lineH).toInt().coerceIn(1, MAX_LINES)
        layout = StaticLayout.Builder.obtain(title, 0, title.length, textPaint, avail)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(lines)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        layoutW = w
        layoutH = h
        return layout
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        canvas.drawRect(b, bg)
        val l = layoutFor(b.width(), b.height()) ?: return
        val pad = b.height() * PAD_FRAC
        canvas.save()
        canvas.translate(b.left + pad, b.top + (b.height() - l.height) / 2f)
        l.draw(canvas)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

    private companion object {
        const val PAD_FRAC = 0.09f
        const val FONT_FRAC = 0.2f
        const val MIN_FONT_FRAC = 0.13f
        const val MAX_LINES = 4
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
internal class GifThumbnailLoader(private val context: Context) {
    private val cache = HashMap<String, Drawable>()
    private val inflight = HashSet<String>()
    private fun newExecutor() = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gif-thumb").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private var executor = newExecutor()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var shutdown = false

    private fun gifsDir(): File = File(context.filesDir, "gifs")

    /** Serves [name]'s drawable from cache / disk, firing [onReady] on the
     *  MAIN thread at most once per call; `null` means "draw the
     *  placeholder". Never throws. */
    fun load(name: String, onReady: (Drawable?) -> Unit) {
        // Thumbnails are optional: once they have failed repeatedly the grid keeps its readable placeholders.
        if (Containment.isDisabled(Containment.Feature.THUMBNAILS)) { onReady(null); return }
        cache[name]?.let { onReady(it); return }
        val file = File(gifsDir(), name)
        if (!file.exists()) {
            onReady(null)
            return
        }
        if (!inflight.add(name)) return // a previous request will deliver via the cache once done
        // A view that detached (shutdown) and drew again is back on screen: a shut-down executor would throw
        // RejectedExecutionException out of onDraw, so it is rebuilt instead.
        if (executor.isShutdown) { executor = newExecutor(); shutdown = false }
        try { executor.execute {
            val drawable = runCatching {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeDrawable(source)
            }.getOrNull()
            main.post {
                inflight.remove(name)
                if (shutdown) return@post
                if (drawable != null) cache[name] = drawable
                Containment.guard(Containment.Feature.THUMBNAILS, Unit) { onReady(drawable) }
            }
        } } catch (_: java.util.concurrent.RejectedExecutionException) {
            inflight.remove(name); onReady(null)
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
) : View(context), ToolsHostCallbacks, Drawable.Callback, ToolsHost.KeyboardSearchCallback {

    private companion object {
        // ── rail (.cpmediarail, CSS ~1642-1649 — shared with Stickers) ──
        const val RAIL_W = 152f
        const val RAIL_ICON_SIZE = 66f
        /** A finger's least touch box, dp, each way: the rail grows to it where the reference's 152 du is less (the
         *  405 dp phone: 37.6 dp), and each icon owns a box that tall (so the two icons sit one box apart). */
        const val MIN_HIT_DP = 44f

        // ── search — round-7/item4: the box + mini keyboard this used to
        // lay out are GONE (search hands off to the REAL keyboard now — see
        // the class doc's own "SEARCH IS NOT AN ON-CANVAS MINI KEYBOARD ANY
        // MORE"); only the refused-handoff note's own geometry survives. ──
        /** The Add tile's width and the gap around it, design units. */
        const val ADD_W = 190f
        const val ADD_GAP = 14f
        const val SEARCH_MARGIN_SIDE = 24f
        const val SEARCH_MARGIN_BOTTOM = 24f
        /** The refused-search note: a status line, [ToolsType.BODY]. */
        const val SEARCH_FONT = ToolsType.BODY
        const val SEARCH_BOX_H = 84f

        // ── masonry (.cpgif-cell / .cpgif-onlinetag / .cpgif-nomatch) ──
        const val ONLINETAG_PAD_H = 14f
        const val ONLINETAG_RADIUS = 999f
        /** The "Online" tag on a result: a [ToolsType.CAPTION]. */
        const val ONLINETAG_FONT = ToolsType.CAPTION
        const val ONLINETAG_MARGIN = 10f
        const val NOMATCH_FONT = ToolsType.BODY
        const val NOMATCH_PAD_H = 60f

        // ── empty state (.cpempty / .cpempty-msg, CSS ~1761-1763) ──
        const val EMPTY_IMG_W = 220f
        const val EMPTY_MSG_FONT = ToolsType.BODY
        const val EMPTY_MSG_LINE_MULT = 1.4f
        const val EMPTY_GAP = 22f
        const val EMPTY_PAD_V = 20f
        const val EMPTY_PAD_H = 60f

        const val TAP_SLOP_DP = 8f
    }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d
    private fun toDu(px: Float): Float = px / env.scale

    private var names: List<String> = emptyList()
    private var onlineHits: List<GifOnlineHit>? = null
    /** round-7/item4 — true only while [ToolsHost.openKeyboardSearch]
     *  refused the handoff (no board mounted), so a tapped 🔍 is never a
     *  silent no-op. Mirrors [EmojiTabView]'s own `searchNote`. */
    private var searchHandoffRefused = false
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
        pushGifSearchResults()
        invalidate()
    }

    override fun onGifSearchError(message: String) {
        onlineSearchInFlight = false
        onlineHits = emptyList()
        pushGifSearchResults()
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // round-7/item4 — [ToolsHost.KeyboardSearchCallback]: the search rail
    // icon hands the query to the REAL keyboard (see [handleTap]'s rail
    // branch); this tab is invisible but still mounted while that runs.
    // ─────────────────────────────────────────────────────────────────────

    /** A keystroke on the real board — applied to the SAME [GifTabState
     *  .query] the in-panel search box always used, kicks off the SAME
     *  online search [handleTap]'s old mini keyboard did (reusing this
     *  tab's own [ToolsHost.gifSearchOnline] plumbing — no new network
     *  code), and pushes local + (once they land) online results to the
     *  keyboard's results row. */
    override fun onQueryChanged(query: String) {
        GifTabState.query = query
        onlineHits = null
        if (onlineAllowedNow() && query.isNotEmpty()) {
            onlineSearchInFlight = true
            host.gifSearchOnline(query)
        }
        pushGifSearchResults()
        invalidate()
    }

    /** A thumbnail in the results row was tapped — send it through the
     *  EXACT same path a masonry cell's own tap uses: [ToolsHost.insertGif]
     *  for a local file, [ToolsHost.insertGifOnline] for an online hit.
     *  Index space matches [pushGifSearchResults]: local first, then
     *  online. The host exits query mode right after this returns. */
    override fun onResultTap(index: Int) {
        val local = filteredLocal()
        if (index < local.size) {
            host.insertGif(local[index])
            host.vibrate("suggest")
        } else {
            visibleOnlineHits().getOrNull(index - local.size)?.let { hit ->
                host.insertGifOnline(hit.full)
                host.vibrate("suggest")
            }
        }
    }

    /** GIF has no "done" affordance of its own. */
    override fun onDone(query: String) {}

    /** Bumped on every push, so a thumbnail that finishes loading after a
     *  LATER keystroke already pushed a different match list skips
     *  repainting over it — same guard [ToolsTabStickers]' own
     *  `searchResultGen` gives its own results row. KNOWN GAP: if a name's
     *  thumbnail is already loading because the GRID (not this row) asked
     *  for it first, [GifThumbnailLoader.load] only ever calls the FIRST
     *  registered callback (see that class's own `inflight` guard) — this
     *  row then shows the label/placeholder until the NEXT keystroke
     *  re-requests it, rather than picking up that in-flight load. */
    private var gifSearchResultGen = 0

    /** Pushes the current match list to the keyboard: local GIFs as
     *  thumbnails (the SAME [cellDrawables] cache/[loader] the masonry grid
     *  itself uses — a hit already scrolled past is already cached), then
     *  online hits as text pills (there is no "give me the bytes" method for
     *  an online thumbnail — see [drawOnlineCell]'s own doc for this exact,
     *  already-documented residual; a label distinct per hit, not a shared
     *  "GIF" placeholder, so a tap resolves to the RIGHT one even when two
     *  hits would otherwise look identical). */
    private fun pushGifSearchResults() {
        val gen = ++gifSearchResultGen
        val local = filteredLocal()
        val online = visibleOnlineHits()
        val labels = local + online.map { "GIF ${it.id}" } // IDENTITY: what a tap resolves. Never a title.
        // Until a thumbnail lands, a bundled default shows its readable title instead of the board's
        // raw-file-name fallback; a null entry (the user's own file, an online hit) keeps that fallback.
        val thumbs = (local.map { cellDrawables[it] ?: titlePlaceholder(it) } + List(online.size) { null }).toMutableList()
        host.setKeyboardSearchResults(labels, thumbs)
        for ((i, name) in local.withIndex()) {
            if (cellDrawables.containsKey(name)) continue // already cached, or already in flight for the grid
            cellDrawables[name] = null
            loader.load(name) { drawable ->
                cellDrawables[name] = drawable
                if (gen != gifSearchResultGen) return@load
                thumbs[i] = drawable ?: titlePlaceholder(name) // a default that never decodes still reads as its title
                host.setKeyboardSearchResults(labels, thumbs)
            }
        }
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

    /** Title + keyword text of the bundled default GIFs ([DefaultGifs.searchIndex]), built on the
     *  first non-empty query only. A file that is not in it is matched on its name alone, as ever. */
    private val defaultSearchIndex: Map<String, String> by lazy {
        runCatching { DefaultGifs.searchIndex(context) }.getOrDefault(emptyMap())
    }

    /** Manifest titles of the bundled defaults ([DefaultGifs.titleIndex]), built on first use; what the
     *  results row PAINTS for one of them until its thumbnail lands (see [titlePlaceholder]). */
    private val defaultTitles: Map<String, String> by lazy {
        runCatching { DefaultGifs.titleIndex(context) }.getOrDefault(emptyMap())
    }

    /** The display-label mapping for the results row: a [GifTitleDrawable] for a bundled default, null for
     *  any other file (the board then paints the file name, exactly as before). Display only — the identity
     *  string pushed in [pushGifSearchResults]'s `labels` stays the file name, which is what a tap resolves. */
    internal fun titlePlaceholder(name: String): Drawable? =
        DefaultGifs.displayTitle(defaultTitles, name)?.let { GifTitleDrawable(it) }

    private fun filteredLocal(): List<String> {
        val q = GifTabState.query
        val ql = q.lowercase()
        return names.filter { n ->
            (q.isEmpty() || n.lowercase().contains(ql) || DefaultGifs.matches(defaultSearchIndex[n], ql)) &&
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

    /** [rect] is the glyph's drawn square, [hit] the (at least 44 dp) box that takes the tap. */
    private data class RailIconRect(val kind: RailIconKind, val rect: RectF, val hit: RectF)
    private enum class RailIconKind { SEARCH, RECENTS }

    private class Regions(
        val duW: Float, val duH: Float,
        val railIcons: List<RailIconRect>,
        val bodyLeft: Float,
        val noteRect: RectF?,
        val scrollRect: RectF,
        /** The always-visible "Add GIF" tile, left of the scrolling grid. */
        val addRect: RectF,
    )

    /** [MIN_HIT_DP] in design units. */
    private fun minHitDu(): Float = MIN_HIT_DP * resources.displayMetrics.density / env.scale

    private fun computeRegions(): Regions {
        val duW = toDu(width.toFloat())
        val duH = toDu(height.toFloat())
        // The rail is as wide as a finger, and each icon owns a box one finger tall (two of them still fit the 91 dp
        // landscape body); the glyphs sit in the middle of their boxes.
        val railW = max(RAIL_W, minHitDu())
        val hitH = minOf(minHitDu(), duH / 2f).coerceAtLeast(RAIL_ICON_SIZE)
        fun icon(kind: RailIconKind, i: Int): RailIconRect {
            val cy = hitH * i + hitH / 2f
            return RailIconRect(
                kind,
                RectF(railW / 2f - RAIL_ICON_SIZE / 2f, cy - RAIL_ICON_SIZE / 2f, railW / 2f + RAIL_ICON_SIZE / 2f, cy + RAIL_ICON_SIZE / 2f),
                RectF(0f, hitH * i, railW, hitH * (i + 1)),
            )
        }
        val railIcons = listOf(icon(RailIconKind.SEARCH, 0), icon(RailIconKind.RECENTS, 1))
        val bodyLeft = railW
        val bodyW = (duW - bodyLeft).coerceAtLeast(0f)

        // round-7/item4 — the in-panel search box + mini keyboard that used
        // to grow out of the rail's 🔍 are GONE: tapping it now hands the
        // query straight to the REAL keyboard (see [handleTap]'s rail
        // branch). The only thing left to lay out here is
        // [searchHandoffRefused]'s one-line note, when a handoff was
        // refused (no board mounted).
        var y = 0f
        var noteRect: RectF? = null
        if (searchHandoffRefused) {
            noteRect = RectF(bodyLeft + SEARCH_MARGIN_SIDE, y, bodyLeft + bodyW - SEARCH_MARGIN_SIDE, y + SEARCH_BOX_H)
            y += SEARCH_BOX_H + SEARCH_MARGIN_BOTTOM
        }
        // The Add tile owns a column of its own so adding a GIF is never a scroll away (or a menu deep): a fixed, full-height,
        // finger-wide tile between the rail and the grid. It gives way only where the body is too narrow to leave the grid a cell.
        val addW = minOf(maxOf(ADD_W, minHitDu() * 1.6f), bodyW * 0.3f)
        val addRect = RectF(bodyLeft + ADD_GAP, y + ADD_GAP, bodyLeft + ADD_GAP + addW, max(y + ADD_GAP * 2, duH - ADD_GAP))
        val scrollRect = RectF(addRect.right + ADD_GAP, y, bodyLeft + bodyW, max(y, duH))
        return Regions(duW, duH, railIcons, bodyLeft, noteRect, scrollRect, addRect)
    }

    // ── drawing ───────────────────────────────────────────────────────────

    private var scrollXDu = 0f

    /** The masonry's furthest scroll as of the last frame drawn (design units) — the far end a
     *  coast stops at. */
    private var lastMaxScrollDu = 0f

    /** Release velocity + coast for the masonry's horizontal scroll (round 21 / item B). */
    private val fling = FlingScroller(this) { 1f / env.scale }
    /** A touch whose DOWN caught the grid mid-roll: it only stops the scroll, never inserts a GIF. */
    private var caughtRoll = false
    /** Test seams: the coast's clock/frame hooks, and the scroll it drives (design units). */
    internal val flingForTest: FlingScroller get() = fling
    internal fun scrollForTest(): Float = scrollXDu
    internal fun maxScrollForTest(): Float = lastMaxScrollDu

    /** Test seam: the rail icons' touch boxes (design units), top to bottom: search, recents. */
    internal fun railHitRectsForTest(): List<RectF> = computeRegions().railIcons.map { RectF(it.hit) }
    internal fun scaleForTest(): Float = env.scale

    /** Test seam: the centre (design units, view coordinates) of the rail's search icon. */
    internal fun searchIconCentreDuForTest(): android.graphics.PointF =
        computeRegions().railIcons.first { it.kind == RailIconKind.SEARCH }.rect.let { android.graphics.PointF(it.centerX(), it.centerY()) }

    /** Test seam: the centre (design units, view coordinates) of the first cell wholly on
     *  screen at the current scroll — somewhere a tap really lands on a GIF. */
    internal fun visibleCellCentreDuForTest(): android.graphics.PointF? {
        val r = computeRegions()
        val local = filteredLocal()
        val online = visibleOnlineHits()
        val heights = local.indices.map { GifMasonryMath.heightFor(it) } + online.indices.map { GifMasonryMath.heightFor(it) }
        val f = GifMasonryMath.layoutWithHeights(heights, r.scrollRect.height()).firstOrNull {
            val left = r.scrollRect.left + it.x - scrollXDu
            left >= r.scrollRect.left + 20f && left + it.w <= r.scrollRect.right - 20f
        } ?: return null
        return android.graphics.PointF(r.scrollRect.left + f.x - scrollXDu + f.w / 2f, r.scrollRect.top + f.y + f.h / 2f)
    }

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
        drawAddTile(canvas, r)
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
        val imgH0 = if (bmp != null && bmp.width > 0) EMPTY_IMG_W * bmp.height / bmp.width else EMPTY_IMG_W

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

        // The message is body text and keeps its size; on a short body (landscape) the illustration gives way —
        // down to 40% — so the two still fit.
        val room = duH - 2 * EMPTY_PAD_V - EMPTY_GAP - layout.height
        val k = (room / imgH0).coerceIn(0.4f, 1f)
        val imgH = imgH0 * k
        val imgW = EMPTY_IMG_W * k
        val contentH = imgH + EMPTY_GAP + layout.height
        val availH = (duH - 2 * EMPTY_PAD_V).coerceAtLeast(contentH)
        val y = EMPTY_PAD_V + (availH - contentH) / 2f
        val imgRect = RectF(cx - imgW / 2f, y, cx + imgW / 2f, y + imgH)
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

    /** A tall dashed-edge tile in the board's accent: a big plus and "Add GIF". One tap opens the system picker (via Settings). */
    private fun drawAddTile(canvas: Canvas, r: Regions) {
        val a = r.addRect
        if (a.width() < 20f || a.height() < 20f) return
        val accent = env.theme.glowColor
        fillPaint.style = Paint.Style.FILL
        fillPaint.color = Color.argb(34, Color.red(accent), Color.green(accent), Color.blue(accent))
        canvas.drawRoundRect(a, 26f, 26f, fillPaint)
        strokePaint.color = accent
        strokePaint.strokeWidth = 4f
        val dash = android.graphics.DashPathEffect(floatArrayOf(18f, 12f), 0f)
        strokePaint.pathEffect = dash
        canvas.drawRoundRect(a, 26f, 26f, strokePaint)
        strokePaint.pathEffect = null
        val cx = a.centerX()
        // The label is this tab's one body-size text role (>= 14 sp, the type scale's floor), so it is never shrunk to fit:
        // it goes on two lines ("Add" / "GIF") where "Add GIF" is wider than the tile, and is left off where the tile is too
        // short for the plus and the label together (the plus alone still reads as "add").
        textPaint.color = accent
        textPaint.textSize = ToolsType.BODY
        val pad = 22f
        val lines = if (textPaint.measureText("Add GIF") <= a.width() - pad * 2f) listOf("Add GIF") else listOf("Add", "GIF")
        val arm = minOf(a.width() * 0.2f, 40f)
        val lineH = ToolsType.BODY * 1.15f
        val labelBlock = lines.size * lineH
        val plusToLabel = 34f
        val fits = a.height() >= arm * 2f + plusToLabel + labelBlock + pad * 2f && lines.maxOf { textPaint.measureText(it) } <= a.width() - pad
        val blockH = arm * 2f + if (fits) plusToLabel + labelBlock else 0f
        val top = a.centerY() - blockH / 2f
        val cy = top + arm
        strokePaint.strokeWidth = 9f
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(cx - arm, cy, cx + arm, cy, strokePaint)
        canvas.drawLine(cx, cy - arm, cx, cy + arm, strokePaint)
        strokePaint.strokeCap = Paint.Cap.BUTT
        if (fits) {
            var ly = cy + arm + plusToLabel + lineH / 2f
            for (line in lines) {
                drawBaselineCentered(canvas, line, cx, ly, textPaint, Paint.Align.CENTER)
                ly += lineH
            }
        }
    }

    /** Test seam: the Add tile's touch box (design units, view coordinates). */
    internal fun addTileRectForTest(): RectF = RectF(computeRegions().addRect)

    /** Test seam: the masonry's clip/scroll rect (design units, view coordinates). */
    internal fun scrollRectForTest(): RectF = RectF(computeRegions().scrollRect)

    private fun drawRail(canvas: Canvas, r: Regions) {
        for (ri in r.railIcons) {
            // round-7/item4 — SEARCH has no lasting "on" state any more (a
            // successful handoff hides this whole tab); only RECENTS is a
            // real persistent toggle.
            val on = when (ri.kind) {
                RailIconKind.SEARCH -> false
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

    /** round-7/item4 — all that is left to draw here: a refused-handoff
     *  note (the box + mini keyboard this used to draw are gone — see the
     *  class doc's own "SEARCH IS NOT AN ON-CANVAS MINI KEYBOARD ANY MORE"). */
    private fun drawSearch(canvas: Canvas, r: Regions) {
        val box = r.noteRect ?: return
        textPaint.color = Color.parseColor("#B7B3CC")
        textPaint.textSize = SEARCH_FONT
        textPaint.textAlign = Paint.Align.LEFT
        drawBaselineCentered(
            canvas, "GIF search is unavailable right now.",
            box.left, box.centerY(), textPaint, Paint.Align.LEFT,
        )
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
            lastMaxScrollDu = maxScroll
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
        fling.track(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downXpx = event.x; downYpx = event.y; lastXpx = event.x
                moved = false; horizontalDrag = false; dragAccumDu = 0f
                // Catch a coast where it is: this touch stops the grid, it picks no GIF.
                // Only a touch on the masonry catches: the search / recents icons beside
                // it answer on their first tap, and a coast down to its last few dp counts
                // as at rest (a tap on the GIF it settled on still inserts it).
                caughtRoll = fling.catchRoll(computeRegions().scrollRect.contains(toDu(downXpx), toDu(downYpx)))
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
                if (!moved) {
                    if (!caughtRoll) handleTap(toDu(downXpx), toDu(downYpx))
                } else if (horizontalDrag && names.isNotEmpty()) {
                    // Released with speed: the masonry keeps scrolling, stopping at its ends.
                    val v = fling.scrollVelocityDu(horizontal = true, pointerId = trackingPointerId)
                    fling.rollFree(scrollXDu.coerceIn(0f, lastMaxScrollDu), v, 0f, lastMaxScrollDu) { scrollXDu = it; invalidate() }
                }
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
        caughtRoll = false
        fling.endTracking()
    }

    private fun handleTap(duX: Float, duY: Float) {
        if (names.isEmpty() && !onlineAllowedNow()) {
            host.openGifPicker()
            env.closePanel()
            return
        }
        val r = computeRegions()
        if (r.addRect.contains(duX, duY)) {
            host.vibrate("key")
            host.openGifPicker()
            env.closePanel()
            return
        }
        for (ri in r.railIcons) {
            if (ri.hit.contains(duX, duY)) {
                when (ri.kind) {
                    // round-7/item4 — hand the search over to the REAL
                    // keyboard instead of opening an in-panel box + mini
                    // keyboard (see the class doc's own "SEARCH IS NOT AN
                    // ON-CANVAS MINI KEYBOARD ANY MORE"). A refused handoff
                    // (no board mounted) shows [searchHandoffRefused]'s
                    // one-line note where the box used to be.
                    RailIconKind.SEARCH -> {
                        host.vibrate("key")
                        val handed = host.openKeyboardSearch(
                            KeyboardSearchKind.GIF, ToolsTabGif.ID,
                            SearchModeMath.placeholder(KeyboardSearchKind.GIF), GifTabState.query, this,
                        )
                        searchHandoffRefused = !handed
                    }
                    RailIconKind.RECENTS -> GifTabState.favOnly = !GifTabState.favOnly
                }
                invalidate()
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

}
