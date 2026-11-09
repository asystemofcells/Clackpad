package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * WAVE D — THE STICKER EDITOR TAB. Register once: `ToolsTabStickerEditor.register()`.
 *
 * ── CONTRACT FOR THE STICKERS TAB / INTEGRATION AGENT ────────────────────
 * Before calling `env.switchTab(ToolsTabStickerEditor.ID)`, set
 * [pendingBaseName]:
 *  - `null` to open a blank canvas (mirrors `openStickerEditor(null)`, the
 *    "+" create button).
 *  - the sticker's FILE NAME exactly as it appears in [ToolsHost.stickerList]
 *    (e.g. `"sticker_1738000300000.png"`) to edit an existing sticker
 *    (mirrors the pencil/edit button's `openStickerEditor(baseUrl)`).
 *
 * THIS IS A DELIBERATE NAME CHANGE FROM THE JS's `baseUrl` (a
 * `https://stickers.clackpad.local/<encoded name>` string the WebView's
 * asset-interceptor resolves to a file read) — [ToolsHost] has no fetch-
 * bytes-by-URL method and this wave may not add one, so this view resolves
 * the name straight off the same on-disk convention `HorizKeebService`'s
 * own (private, un-editable-by-this-wave) `stickersDir()` uses:
 * `File(context.filesDir, "stickers")`. If a future [ToolsHost] revision
 * exposes that directory (or a byte-reading method) directly, this is the
 * one place that needs to change.
 */
object ToolsTabStickerEditor {
    const val ID = "stickeredit"

    /** See the class doc above. Read once when the tab's [View] is created
     *  ([StickerEditorTabView.init]) — set it BEFORE calling
     *  `env.switchTab(ID)`, not after. */
    var pendingBaseName: String? = null

    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> StickerEditorTabView(ctx, host, env) }
    }
}

/**
 * Native port of `assets/keyboard.html`'s `renderStickerEditorTab()`
 * (~12832-13005) and its CSS (`.cpstked-*`, ~1815-1861): a checkerboard
 * stage holding an optional base image, freehand ink, and draggable text/
 * emoji layers, flattened to a 512×512 PNG on Save.
 *
 * EVERYTHING IS DRAWN ON CANVAS, IN DESIGN UNITS — same discipline as
 * [ClipTabView]: [onDraw] wraps its whole body in one
 * `canvas.scale(env.scale, env.scale)`.
 *
 * THE CSS-TRANSFORM MATH for dragging/resizing/rotating a layer, and for
 * finding where its delete badge / resize handle land, lives entirely in
 * [StickerEditorMath] (Android-free, unit tested) — see that object's own
 * class doc for the full derivation. This class only turns
 * [StickerEditorMath.Layer]s into Canvas draw calls and touch handling.
 *
 * TEXT ENTRY IS NOT AN ON-CANVAS MINI KEYBOARD ANY MORE (round-7/item4). It
 * used to mirror [ClipTabView]'s own mini keyboard INSTEAD of the JS's real
 * `<input>` (`renderStickerEditorTab()`'s own comment explains why that
 * input exists at all in the WebView — `window.prompt()` silently no-ops
 * with no `WebChromeClient`). The "T" tool now instead calls
 * [ToolsHost.openKeyboardSearch] with [KeyboardSearchKind.TEXT] and hands
 * this view over as the [ToolsHost.KeyboardSearchCallback]: the REAL
 * keyboard captures the text in its strip band and offers a "Done" chip
 * where the trackpad row normally is (see [onQueryChanged]/[onDone]) —
 * tapping Done (or Enter) adds the text layer immediately, the same
 * one-shot commit the old ✓ button did. [StickerEditorState] is what lets
 * the WHOLE in-progress edit (every placed layer, every ink stroke, the
 * base sticker bitmap) survive the tab view's own rebuild on the way back
 * — see that object's own doc; without it, a keyboard round trip would
 * silently throw away everything drawn so far, not just the text buffer.
 * NEW behaviour beyond `keyboard.html`, which never offered anything but a
 * real `<input>` here; generalises the same handoff
 * [KeyboardSearchKind.EMOJI]/[KeyboardSearchKind.DICT] already established
 * (round-5/item1).
 *
 * EMOJI STRIP: `EMOJI_CATS[0].list.concat(EMOJI_CATS[1].list,EMOJI_CATS[7].list)`
 * — Recently-used (index 0) + Smileys (index 1) + Objects (index 7). This
 * wave has no native "recently used emoji" tray to read (that's tracked
 * entirely inside `keyboard.html`'s own JS state, `RECENT_EMOJI`, with no
 * [ToolsHost] surface for it), so [RECENT_EMOJI] here is always empty —
 * documented, not silently dropped; a future wave wiring native emoji
 * recency can populate it without touching anything else in this file.
 */

/**
 * round-7/item4 — the WHOLE in-progress edit, kept across a
 * [StickerEditorTabView] rebuild. [NativeToolsPanel] builds a brand-new
 * [StickerEditorTabView] every time this tab is opened (see
 * [ToolsTabFactory]'s own doc), including the reopen
 * [ToolsHost.openKeyboardSearch] causes on return — without this object, a
 * keyboard round trip to add ONE text layer would come back to a FRESH
 * view whose `init` reloads the base sticker from scratch and starts with
 * an EMPTY layer/stroke list, discarding every layer and every ink stroke
 * placed before the "T" tool was tapped. [initialized] distinguishes that
 * from a genuinely NEW editing session (the "+"/pencil entry points, which
 * both go through [ToolsTabEnv.switchTab] — see [resetForNewSession]).
 */
private object StickerEditorState {
    var initialized = false
    var mode = "select"
    val layers = ArrayList<StickerEditorMath.Layer>()
    var selectedId: String? = null
    val strokes = ArrayList<StickerEditorTabView.Stroke>()
    var baseBitmap: Bitmap? = null
    var emojiStripOpen = false
    var textEntryBuffer = ""

    /** Called on every path that leaves this tab for a NEW session (the X
     *  button, a successful Save) — see [StickerEditorTabView]'s own call
     *  sites. NOT called on a keyboard-search round trip, which is the
     *  entire point of this object. */
    fun resetForNewSession() {
        initialized = false
        mode = "select"
        layers.clear()
        selectedId = null
        strokes.clear()
        baseBitmap = null
        emojiStripOpen = false
        textEntryBuffer = ""
    }
}

/** Test-only: resets [StickerEditorState] to its defaults — see that
 *  object's own doc for why this state deliberately outlives any one
 *  [StickerEditorTabView]. `internal` so a test in this module can call it
 *  without [StickerEditorState] itself being exposed. */
internal fun resetStickerEditorStateForTest() = StickerEditorState.resetForNewSession()

class StickerEditorTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context), ToolsHost.KeyboardSearchCallback {

    private companion object {
        // ── top bar (.cpstked-top / .cpstked-tool, ~1816-1822) ──
        const val TOP_PAD_H = 24f
        const val TOP_PAD_V = 20f
        const val TOOL_SIZE = 76f
        const val TOOL_GAP = 16f

        // ── layer content (.cpstked-layer.text/.emoji, ~1826-1830) ──
        const val TEXT_FONT = 56f
        const val EMOJI_FONT = 110f
        const val LAYER_PAD = StickerEditorMath.LAYER_PAD

        // ── delete badge / resize handle (~1832-1837) ──
        const val DEL_SIZE = 44f
        const val DEL_OFFSET = 22f // top:-22px;right:-22px -> centre sits exactly at the box's top-right corner
        const val HANDLE_SIZE = 40f

        // ── emoji strip (.cpstked-emojistrip, ~1838-1843) ──
        const val STRIP_PAD = 18f
        const val STRIP_CELL = 96f
        const val STRIP_EMOJI_FONT = 62f

        // round-7/item4 — text entry (.cpstked-textentry, ~1852-1860) no
        // longer draws an in-panel preview bar/add button/mini keyboard —
        // the "T" tool hands off to the REAL keyboard instead (see the
        // class doc's own "TEXT ENTRY IS NOT AN ON-CANVAS MINI KEYBOARD ANY
        // MORE"). [ENTRY_NOTE_TOP] is all that is left to lay out here, for
        // the one-line note a refused handoff (no board mounted) shows.
        const val ENTRY_NOTE_TOP = 160f

        // ── save button (.cpstked-save, ~1844-1846) ──
        const val SAVE_MARGIN = 36f
        const val SAVE_PAD_V = 22f
        const val SAVE_PAD_H = 42f
        const val SAVE_RADIUS = 36f
        const val SAVE_FONT = 32f

        // ── hint (.cpstked-hint, ~1847-1848) ──
        const val HINT_TOP = 120f
        const val HINT_FONT = 26f
        const val HINT_PAD_H = 60f

        // ── ink (.cpstked-ink stroke recipe, JS ~12888-12891) ──
        const val INK_WIDTH = 6f
        const val INK_COLOR = 0xFFF4F4F6.toInt()

        // ── checkerboard (.cpstked background, ~1815) ──
        const val CHECKER_CELL = 48f
        const val COL_CHECKER_A = 0xFF141418.toInt()
        const val COL_CHECKER_B = 0xFF0E0E12.toInt()

        const val COL_TOOL_BG = 0xB3141418.toInt() // rgba(20,20,24,.7)
        const val COL_TOP_GRADIENT = 0x8C000000.toInt() // approximates the linear-gradient's top edge
        const val COL_DEL_BG = 0xFFE0454F.toInt()
        const val COL_SEL_OUTLINE = 0x99FFFFFF.toInt() // rgba(255,255,255,.6)
        const val COL_STRIP_BG = 0xD90A0A0E.toInt() // rgba(10,10,14,.85)
        const val COL_HINT = 0x8CFFFFFF.toInt() // rgba(255,255,255,.55)
        const val COL_NOTE = 0xFFB7B3CC.toInt()

        const val OUT_SIZE = 512f

        // EMOJI_CATS[1] (smileys) — keyboard.html ~3627.
        val EMOJI_SMILEYS: List<String> = ("😀 😁 😂 🤣 😊 😇 🙂 🙃 😉 😍 🥰 😘 😗 😜 🤪 🤨 🧐 🤓 😎 🥳 😏 😒 😞 😔 😟 😕 " +
            "🙁 😣 😖 😫 😩 🥺 😢 😭 😤 😠 😡 🤯 😳 🥵 🥶 😱 😨 😰 😥 😓 🤗 🤔 🤭 🤫 😬 🙄 😴 🤤 😪 🥴 😵 🤐").split(' ')

        // EMOJI_CATS[7] (objects) — keyboard.html ~3633.
        val EMOJI_OBJECTS: List<String> = ("⌚ 📱 💻 ⌨️ 🖥️ 🖨️ 🖱️ 💽 💾 📷 📸 🎥 📺 📻 🎙️ ⏰ 💡 🔦 🔋 🔌 💵 💰 🛒 🔧 🔨 " +
            "🧰 🔑 🔒 📌 📎 ✂️ 📝 📚 📖 ✏️ 🖊️ 📅 📦").split(' ')

        // EMOJI_CATS[0] (recently used) — see this file's class doc: no
        // native recency tray exists yet, so this is always empty.
        val RECENT_EMOJI: List<String> = emptyList()

        val EMOJI_STRIP: List<String> = RECENT_EMOJI + EMOJI_SMILEYS + EMOJI_OBJECTS
    }

    // `internal`, not `private` — round-7/item4's own [StickerEditorState]
    // (a top-level object, declared just above this class) holds a
    // [MutableList] of these across a keyboard-search round trip, so it
    // needs to see the type.
    internal data class PointDu(val x: Float, val y: Float)
    internal class Stroke(val points: MutableList<PointDu> = ArrayList())

    private val d = resources.displayMetrics.density
    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale
    private fun dp(v: Float): Float = v * d

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boldTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }

    // ── state ── round-7/item4: backed by [StickerEditorState] so the WHOLE
    // edit survives the rebuild [ToolsHost.openKeyboardSearch] causes on
    // return; delegation keeps every read/write site in this class (and
    // [seedLayersForTest]) compiling unchanged. [layers]/[strokes] are
    // never REASSIGNED (only mutated in place), so a `val` returning the
    // shared list reference is enough — no setter needed.
    private var mode: String // "select" | "draw"
        get() = StickerEditorState.mode
        set(value) { StickerEditorState.mode = value }
    private val layers: MutableList<StickerEditorMath.Layer> get() = StickerEditorState.layers
    private var selectedId: String?
        get() = StickerEditorState.selectedId
        set(value) { StickerEditorState.selectedId = value }
    private val strokes: MutableList<Stroke> get() = StickerEditorState.strokes
    private var baseBitmap: Bitmap?
        get() = StickerEditorState.baseBitmap
        set(value) { StickerEditorState.baseBitmap = value }
    private var emojiStripOpen: Boolean
        get() = StickerEditorState.emojiStripOpen
        set(value) { StickerEditorState.emojiStripOpen = value }
    /** round-7/item4 — seeds the NEXT "T" tap (see [openTextEntrySearch]) so
     *  reopening after an X/Back exit (no Done) resumes rather than starting
     *  blank; no longer paired with an in-panel `textEntryOpen` toggle, since
     *  there is no more in-panel entry UI for such a flag to show or hide. */
    private var textEntryBuffer: String
        get() = StickerEditorState.textEntryBuffer
        set(value) { StickerEditorState.textEntryBuffer = value }
    /** round-7/item4 — true only while [ToolsHost.openKeyboardSearch]
     *  refused the text-entry handoff (no board mounted). Plain instance
     *  field, not [StickerEditorState]: a refusal never closes the panel,
     *  so this view is never rebuilt while it matters. */
    private var textEntryHandoffRefused = false
    private var emojiScrollX = 0f
    private var emojiMaxScrollX = 0f

    /** Release velocity + coast for the emoji strip's horizontal scroll (round 21 / item B), the
     *  same platform-feel coast as every other drag-scrolled surface in the panel. */
    private val fling = FlingScroller(this) { 1f / env.scale }
    /** A touch whose DOWN caught the strip mid-coast: it only stops the strip, never adds an emoji. */
    private var caughtRoll = false
    private var trackingPointerId = 0
    /** Test seams: the coast's clock/frame hooks, and the strip's scroll (design units). */
    internal val flingForTest: FlingScroller get() = fling
    internal fun emojiScrollForTest(): Float = emojiScrollX
    internal fun emojiMaxScrollForTest(): Float = emojiMaxScrollX
    /** Test seams: open the emoji strip without going through the tool button, how many layers
     *  the stage holds, and whether the strip is open. */
    internal fun openEmojiStripForTest() { emojiStripOpen = true; invalidate() }
    internal fun layerCountForTest(): Int = layers.size
    internal fun emojiStripOpenForTest(): Boolean = emojiStripOpen
    /** Test seam: the centre (design units) of the emoji tool button in the top bar. */
    internal fun emojiToolCentreDuForTest(): android.graphics.PointF =
        computeRegions().emojiToolRect.let { android.graphics.PointF(it.centerX(), it.centerY()) }
    /** Test seam: the centre (design units) of the first emoji wholly inside the open strip. */
    internal fun firstVisibleEmojiCentreDuForTest(): android.graphics.PointF? {
        val r = computeRegions()
        val strip = r.stripRect ?: return null
        val cell = r.stripCells.firstOrNull { it.second.left >= strip.left && it.second.right <= strip.right } ?: return null
        return android.graphics.PointF(cell.second.centerX(), cell.second.centerY())
    }

    init {
        isClickable = true
        contentDescription = "Sticker editor"
        // round-7/item4 — only load the base bitmap for a genuinely NEW
        // session; a rebuild caused by a keyboard search round trip must
        // NOT re-decode (and thereby silently keep) the on-disk file while
        // discarding whatever [StickerEditorState] already holds in memory.
        if (!StickerEditorState.initialized) {
            StickerEditorState.initialized = true
            val name = ToolsTabStickerEditor.pendingBaseName
            if (name != null) {
                baseBitmap = runCatching {
                    BitmapFactory.decodeFile(File(File(context.filesDir, "stickers"), name).path)
                }.getOrNull()
            }
        }
    }

    /** Test/harness seam — not part of the public tab contract. Lets a
     *  Robolectric render test or the reference-comparison harness push
     *  known layers in without going through real drag gestures, e.g. to
     *  reproduce `--tab stickeredit-layers`'s "one text layer + one emoji
     *  layer" fixture. */
    internal fun seedLayersForTest(seed: List<StickerEditorMath.Layer>) {
        layers.clear()
        layers.addAll(seed)
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Regions (design units)
    // ─────────────────────────────────────────────────────────────────────

    private class Regions(
        val duW: Float, val duH: Float,
        val xRect: RectF, val emojiToolRect: RectF, val textToolRect: RectF, val pencilToolRect: RectF,
        val stripCells: List<Pair<String, RectF>>, val stripRect: RectF?,
        val saveRect: RectF,
    )

    private fun computeRegions(): Regions {
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        val xRect = RectF(TOP_PAD_H, TOP_PAD_V, TOP_PAD_H + TOOL_SIZE, TOP_PAD_V + TOOL_SIZE)
        val toolsRight = duW - TOP_PAD_H
        val pencilRect = RectF(toolsRight - TOOL_SIZE, TOP_PAD_V, toolsRight, TOP_PAD_V + TOOL_SIZE)
        val textRect = RectF(pencilRect.left - TOOL_GAP - TOOL_SIZE, TOP_PAD_V, pencilRect.left - TOOL_GAP, TOP_PAD_V + TOOL_SIZE)
        val emojiRect = RectF(textRect.left - TOOL_GAP - TOOL_SIZE, TOP_PAD_V, textRect.left - TOOL_GAP, TOP_PAD_V + TOOL_SIZE)

        var stripRect: RectF? = null
        val stripCells = ArrayList<Pair<String, RectF>>()
        if (emojiStripOpen) {
            val h = STRIP_PAD * 2 + STRIP_CELL
            stripRect = RectF(0f, duH - h, duW, duH)
            var x = STRIP_PAD - emojiScrollX
            for (e in EMOJI_STRIP) {
                stripCells += e to RectF(x, stripRect.top + STRIP_PAD, x + STRIP_CELL, stripRect.top + STRIP_PAD + STRIP_CELL)
                x += STRIP_CELL
            }
        }

        // round-7/item4 — the in-panel text-entry box (preview + add button
        // + mini keyboard) is GONE: the "T" tool hands off to the REAL
        // keyboard instead (see [openTextEntrySearch]).

        val saveW = boldTextPaint.let { p -> p.textSize = SAVE_FONT; p.measureText("Save") } + 2 * SAVE_PAD_H + 50f
        val saveRect = RectF(duW - SAVE_MARGIN - saveW, duH - SAVE_MARGIN - (SAVE_PAD_V * 2 + SAVE_FONT), duW - SAVE_MARGIN, duH - SAVE_MARGIN)

        return Regions(duW, duH, xRect, emojiRect, textRect, pencilRect, stripCells, stripRect, saveRect)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Content sizing (base font sizes — layer's own `l.s` is applied via a
    // canvas.scale when drawing, see drawLayer).
    // ─────────────────────────────────────────────────────────────────────

    private fun contentSize(l: StickerEditorMath.Layer): StickerEditorMath.Point {
        return if (l.type == StickerEditorMath.TYPE_EMOJI) {
            textPaint.textSize = EMOJI_FONT
            StickerEditorMath.Point(textPaint.measureText(l.content), EMOJI_FONT)
        } else {
            boldTextPaint.textSize = TEXT_FONT
            StickerEditorMath.Point(boldTextPaint.measureText(l.content), TEXT_FONT * 1.2f)
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)
        val r = computeRegions()
        drawStage(canvas, r)
        drawLayers(canvas)
        drawHint(canvas, r)
        drawTopBar(canvas, r)
        if (r.stripRect != null) drawEmojiStrip(canvas, r)
        if (textEntryHandoffRefused) drawTextEntryRefusedNote(canvas, r)
        drawSave(canvas, r)
        canvas.restore()
    }

    private fun drawStage(canvas: Canvas, r: Regions) {
        fillPaint.color = COL_CHECKER_A
        canvas.drawRect(0f, 0f, r.duW, r.duH, fillPaint)
        fillPaint.color = COL_CHECKER_B
        var row = 0
        var y = 0f
        while (y < r.duH) {
            var col = row % 2
            var x = 0f
            while (x < r.duW) {
                if (col % 2 == 1) canvas.drawRect(x, y, x + CHECKER_CELL, y + CHECKER_CELL, fillPaint)
                col++
                x += CHECKER_CELL
            }
            row++
            y += CHECKER_CELL
        }
        val bmp = baseBitmap
        if (bmp != null) {
            val fit = StickerEditorMath.objectFitContain(r.duW, r.duH, bmp.width.toFloat(), bmp.height.toFloat())
            val dst = RectF(fit.x, fit.y, fit.x + fit.w, fit.y + fit.h)
            canvas.drawBitmap(bmp, null, dst, null)
        }
        strokePaint.color = INK_COLOR
        strokePaint.strokeWidth = INK_WIDTH
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        for (s in strokes) drawStroke(canvas, s)
    }

    private fun drawStroke(canvas: Canvas, s: Stroke) {
        if (s.points.size < 2) {
            s.points.firstOrNull()?.let { canvas.drawCircle(it.x, it.y, INK_WIDTH / 2f, strokePaint.also { p -> p.style = Paint.Style.FILL }) }
            strokePaint.style = Paint.Style.STROKE
            return
        }
        val path = Path()
        path.moveTo(s.points[0].x, s.points[0].y)
        for (i in 1 until s.points.size) path.lineTo(s.points[i].x, s.points[i].y)
        canvas.drawPath(path, strokePaint)
    }

    private fun drawLayers(canvas: Canvas) {
        for (l in layers) {
            val content = contentSize(l)
            val box = StickerEditorMath.boxSize(content.x, content.y)
            canvas.save()
            canvas.translate(l.x, l.y)
            canvas.rotate(l.r)
            canvas.scale(l.s, l.s)
            if (l.type == StickerEditorMath.TYPE_EMOJI) {
                textPaint.textSize = EMOJI_FONT
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.color = Color.WHITE
                drawBaselineCentered(canvas, l.content, 0f, 0f, textPaint)
            } else {
                boldTextPaint.textSize = TEXT_FONT
                boldTextPaint.textAlign = Paint.Align.CENTER
                boldTextPaint.style = Paint.Style.STROKE
                boldTextPaint.strokeWidth = 6f
                boldTextPaint.color = Color.BLACK
                drawBaselineCentered(canvas, l.content, 0f, 0f, boldTextPaint)
                boldTextPaint.style = Paint.Style.FILL
                boldTextPaint.color = Color.WHITE
                drawBaselineCentered(canvas, l.content, 0f, 0f, boldTextPaint)
            }
            if (l.id == selectedId) {
                val half = StickerEditorMath.Point(box.x / 2f, box.y / 2f)
                strokePaint.style = Paint.Style.STROKE
                strokePaint.color = COL_SEL_OUTLINE
                strokePaint.strokeWidth = 2f
                strokePaint.pathEffect = DashPathEffect(floatArrayOf(6f, 6f), 0f)
                canvas.drawRoundRect(RectF(-half.x, -half.y, half.x, half.y), 12f, 12f, strokePaint)
                strokePaint.pathEffect = null

                fillPaint.color = COL_DEL_BG
                canvas.drawCircle(half.x, -half.y, DEL_SIZE / 2f, fillPaint)
                textPaint.textSize = 26f
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.color = Color.WHITE
                drawBaselineCentered(canvas, "×", half.x, -half.y, textPaint)

                fillPaint.color = env.theme.glowColor
                canvas.drawCircle(half.x, half.y, HANDLE_SIZE / 2f, fillPaint)
                strokePaint.pathEffect = null
                strokePaint.strokeWidth = 2f
                strokePaint.color = Color.WHITE
                canvas.drawCircle(half.x, half.y, HANDLE_SIZE / 2f, strokePaint)
            }
            canvas.restore()
        }
    }

    private fun drawHint(canvas: Canvas, r: Regions) {
        if (layers.isNotEmpty() || baseBitmap != null) return
        textPaint.textSize = HINT_FONT
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = COL_HINT
        drawBaselineCentered(canvas, "Add emoji or text, or draw — then save", r.duW / 2f, HINT_TOP, textPaint)
    }

    private fun drawTopBar(canvas: Canvas, r: Regions) {
        fillPaint.color = COL_TOP_GRADIENT
        canvas.drawRect(0f, 0f, r.duW, TOP_PAD_V * 2 + TOOL_SIZE, fillPaint)
        drawToolButton(canvas, r.xRect, "×", active = false)
        drawToolButton(canvas, r.emojiToolRect, "😀", active = false)
        drawToolButton(canvas, r.textToolRect, "Aa", active = false)
        drawToolButton(canvas, r.pencilToolRect, "✎", active = mode == "draw")
    }

    private fun drawToolButton(canvas: Canvas, rect: RectF, glyph: String, active: Boolean) {
        fillPaint.color = if (active) env.theme.glowColor else COL_TOOL_BG
        canvas.drawOval(rect, fillPaint)
        textPaint.textSize = if (glyph == "Aa") 30f else 34f
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.WHITE
        drawBaselineCentered(canvas, glyph, rect.centerX(), rect.centerY(), textPaint)
    }

    private fun drawEmojiStrip(canvas: Canvas, r: Regions) {
        val strip = r.stripRect ?: return
        fillPaint.color = COL_STRIP_BG
        canvas.drawRect(strip, fillPaint)
        canvas.save()
        canvas.clipRect(strip)
        var maxX = 0f
        for ((e, rect) in r.stripCells) {
            textPaint.textSize = STRIP_EMOJI_FONT
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = Color.WHITE
            drawBaselineCentered(canvas, e, rect.centerX(), rect.centerY(), textPaint)
            maxX = max(maxX, rect.right + emojiScrollX)
        }
        canvas.restore()
        emojiMaxScrollX = max(0f, maxX - r.duW + STRIP_PAD)
    }

    /** round-7/item4 — shown only while [ToolsHost.openKeyboardSearch]
     *  refused the text-entry handoff (no board mounted), so a tapped "T" is
     *  never a silent dead end. Mirrors [EmojiTabView]'s own `searchNote`. */
    private fun drawTextEntryRefusedNote(canvas: Canvas, r: Regions) {
        textPaint.textSize = HINT_FONT
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = COL_NOTE
        drawBaselineCentered(
            canvas, "Sticker text entry is unavailable right now.",
            r.duW / 2f, ENTRY_NOTE_TOP, textPaint,
        )
    }

    private fun drawSave(canvas: Canvas, r: Regions) {
        fillPaint.color = env.theme.glowColor
        canvas.drawRoundRect(r.saveRect, SAVE_RADIUS, SAVE_RADIUS, fillPaint)
        boldTextPaint.textSize = SAVE_FONT
        boldTextPaint.textAlign = Paint.Align.CENTER
        boldTextPaint.style = Paint.Style.FILL
        boldTextPaint.color = Color.WHITE
        drawBaselineCentered(canvas, "✓ Save", r.saveRect.centerX(), r.saveRect.centerY(), boldTextPaint)
    }

    private fun drawBaselineCentered(canvas: Canvas, text: String, x: Float, y: Float, p: Paint) {
        val fm = p.fontMetrics
        canvas.drawText(text, x, y - (fm.ascent + fm.descent) / 2f, p)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    private var touchMode = "" // "" | "move" | "xform" | "ink" | "scrollEmoji"
    private var downXpx = 0f
    private var downYpx = 0f
    private var lastXpx = 0f
    private var moved = false
    private var dragLayerId: String? = null
    private var dragOx = 0f
    private var dragOy = 0f
    private var baseDist = 1f
    private var baseAng = 0f
    private var baseS = 1f
    private var baseR = 0f
    private var curStroke: Stroke? = null

    override fun onTouchEvent(event: MotionEvent): Boolean {
        fling.track(event)
        val duX = toDuX(event.x)
        val duY = toDuY(event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downXpx = event.x; downYpx = event.y; lastXpx = event.x
                moved = false
                trackingPointerId = event.getPointerId(0)
                // Catch a coast where it is: this touch stops the strip, it adds no emoji. Only a
                // touch on the strip catches; the tools, the stage and Save answer on their first
                // tap, and a coast down to its last few dp counts as at rest.
                caughtRoll = fling.catchRoll(computeRegions().stripRect?.contains(duX, duY) == true)
                touchMode = resolveDown(duX, duY)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && (abs(event.x - downXpx) > dp(6f) || abs(event.y - downYpx) > dp(6f))) moved = true
                when (touchMode) {
                    "move" -> {
                        val id = dragLayerId ?: return true
                        val idx = layers.indexOfFirst { it.id == id }
                        if (idx >= 0) {
                            val l = layers[idx]
                            layers[idx] = l.copy(x = dragOx + (duX - toDuX(downXpx)), y = dragOy + (duY - toDuY(downYpx)))
                            invalidate()
                        }
                    }
                    "xform" -> {
                        val id = dragLayerId ?: return true
                        val idx = layers.indexOfFirst { it.id == id }
                        if (idx >= 0) {
                            val l = layers[idx]
                            val dist = StickerEditorMath.distance(l.x, l.y, duX, duY)
                            val ang = StickerEditorMath.angleRad(l.x, l.y, duX, duY)
                            val t = StickerEditorMath.gestureTransform(baseS, baseR, baseDist, baseAng, dist, ang)
                            layers[idx] = l.copy(s = t.x, r = t.y)
                            invalidate()
                        }
                    }
                    "ink" -> {
                        curStroke?.points?.add(PointDu(duX, duY))
                        invalidate()
                    }
                    "scrollEmoji" -> {
                        val dxDu = toDuX(lastXpx) - toDuX(event.x)
                        emojiScrollX = (emojiScrollX + dxDu).coerceIn(0f, max(0f, emojiMaxScrollX))
                        invalidate()
                    }
                }
                lastXpx = event.x
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) {
                    if (!caughtRoll) handleTap(duX, duY)
                } else if (touchMode == "scrollEmoji") {
                    // Released with speed: the strip keeps scrolling, stopping at its ends.
                    val v = fling.scrollVelocityDu(horizontal = true, pointerId = trackingPointerId)
                    val max = max(0f, emojiMaxScrollX)
                    fling.rollFree(emojiScrollX.coerceIn(0f, max), v, 0f, max) { emojiScrollX = it; invalidate() }
                }
                touchMode = ""
                dragLayerId = null
                curStroke = null
                caughtRoll = false
                fling.endTracking()
            }
            MotionEvent.ACTION_CANCEL -> {
                touchMode = ""
                dragLayerId = null
                curStroke = null
                caughtRoll = false
                fling.endTracking()
            }
        }
        return true
    }

    /** What a DOWN at ([duX],[duY]) starts tracking — mirrors the JS's
     *  separate `pointerdown` listeners on the handle vs. the layer body
     *  vs. the ink canvas vs. the stage: highest z-order first. */
    private fun resolveDown(duX: Float, duY: Float): String {
        val r = computeRegions()
        if (r.stripRect?.contains(duX, duY) == true) return "scrollEmoji"
        if (r.xRect.contains(duX, duY) || r.emojiToolRect.contains(duX, duY) || r.textToolRect.contains(duX, duY) || r.pencilToolRect.contains(duX, duY)) return ""
        if (r.saveRect.contains(duX, duY)) return ""
        // `.cpstked-top` (~1816) is a full-width flex row, not just its
        // button children — ANY touch within its band (including the gaps
        // between the three tool buttons and the X) hits that div first in
        // the real DOM, never reaching the stage/ink layer underneath.
        // Mirror that: the whole band is a dead zone for layer drag / ink,
        // not just the four button circles above.
        if (duY <= TOP_PAD_V * 2f + TOOL_SIZE) return ""
        val sel = selectedId?.let { id -> layers.firstOrNull { it.id == id } }
        if (sel != null) {
            val content = contentSize(sel)
            val box = StickerEditorMath.boxSize(content.x, content.y)
            val handleC = StickerEditorMath.cornerWorld(sel, box.x / 2f, box.y / 2f)
            if (StickerEditorMath.distance(handleC.x, handleC.y, duX, duY) <= HANDLE_SIZE / 2f + 8f) {
                dragLayerId = sel.id
                baseDist = StickerEditorMath.distance(sel.x, sel.y, duX, duY)
                baseAng = StickerEditorMath.angleRad(sel.x, sel.y, duX, duY)
                baseS = sel.s; baseR = sel.r
                return "xform"
            }
            val delC = StickerEditorMath.cornerWorld(sel, box.x / 2f, -box.y / 2f)
            if (StickerEditorMath.distance(delC.x, delC.y, duX, duY) <= DEL_SIZE / 2f + 8f) return "" // handled on UP
        }
        // Topmost layer under the point wins (last in list = last drawn = on top).
        for (l in layers.asReversed()) {
            val content = contentSize(l)
            val box = StickerEditorMath.boxSize(content.x, content.y)
            if (StickerEditorMath.hitTestBox(l, box.x, box.y, duX, duY)) {
                selectedId = l.id
                dragLayerId = l.id
                dragOx = l.x; dragOy = l.y
                invalidate()
                return "move"
            }
        }
        if (mode == "draw") {
            val s = Stroke()
            s.points.add(PointDu(duX, duY))
            strokes.add(s)
            curStroke = s
            return "ink"
        }
        return ""
    }

    private fun handleTap(duX: Float, duY: Float) {
        val r = computeRegions()
        if (r.xRect.contains(duX, duY)) {
            StickerEditorState.resetForNewSession() // leaving for a NEW session — see that method's own doc
            env.switchTab("sticker")
            return
        }
        if (r.emojiToolRect.contains(duX, duY)) {
            emojiStripOpen = !emojiStripOpen
            fling.stop()
            invalidate()
            return
        }
        if (r.textToolRect.contains(duX, duY)) {
            emojiStripOpen = false
            fling.stop()
            openTextEntrySearch()
            return
        }
        if (r.pencilToolRect.contains(duX, duY)) {
            mode = if (mode == "draw") "select" else "draw"
            invalidate()
            return
        }
        if (r.saveRect.contains(duX, duY)) { save(); return }
        if (duY <= TOP_PAD_V * 2f + TOOL_SIZE) return // the top bar's own dead zone — see resolveDown
        if (r.stripRect?.contains(duX, duY) == true) {
            for ((e, rect) in r.stripCells) {
                if (rect.contains(duX, duY)) {
                    addLayer(StickerEditorMath.TYPE_EMOJI, e)
                    emojiStripOpen = false
                    fling.stop()
                    invalidate()
                    return
                }
            }
            return
        }
        val sel = selectedId?.let { id -> layers.firstOrNull { it.id == id } }
        if (sel != null) {
            val content = contentSize(sel)
            val box = StickerEditorMath.boxSize(content.x, content.y)
            val delC = StickerEditorMath.cornerWorld(sel, box.x / 2f, -box.y / 2f)
            if (StickerEditorMath.distance(delC.x, delC.y, duX, duY) <= DEL_SIZE / 2f + 8f) {
                layers.removeAll { it.id == sel.id }
                selectedId = null
                invalidate()
                return
            }
        }
        // A tap that hit no layer, tool, or overlay deselects — mirrors the
        // stage's own click-to-deselect handler.
        for (l in layers.asReversed()) {
            val content = contentSize(l)
            val box = StickerEditorMath.boxSize(content.x, content.y)
            if (StickerEditorMath.hitTestBox(l, box.x, box.y, duX, duY)) return // already selected on DOWN
        }
        if (selectedId != null) { selectedId = null; invalidate() }
    }

    /** round-7/item4 — hands the text-entry query to the REAL keyboard (see
     *  the class doc's own "TEXT ENTRY IS NOT AN ON-CANVAS MINI KEYBOARD ANY
     *  MORE"). Seeded with whatever [textEntryBuffer] already holds, so
     *  retrying after a refused handoff (or reopening the "T" tool to keep
     *  typing) resumes rather than starting blank. */
    private fun openTextEntrySearch() {
        host.vibrate("key")
        val handed = host.openKeyboardSearch(KeyboardSearchKind.TEXT, ToolsTabStickerEditor.ID, "Sticker text", textEntryBuffer, this)
        textEntryHandoffRefused = !handed
        invalidate()
    }

    /** Adds the layer immediately — the same one-shot commit the old ✓
     *  button did — and clears the buffer so the NEXT "T" tap starts blank. */
    private fun commitTextEntry(text: String) {
        val t = text.trim()
        if (t.isNotEmpty()) addLayer(StickerEditorMath.TYPE_TEXT, t)
        textEntryBuffer = ""
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // round-7/item4 — [ToolsHost.KeyboardSearchCallback]: the "T" tool hands
    // off to the real keyboard (see [openTextEntrySearch]); this tab is
    // invisible but still mounted (and, once the panel closes and reopens,
    // rebuilt — see [StickerEditorState]) while that runs.
    // ─────────────────────────────────────────────────────────────────────

    /** A keystroke on the real board — kept only to seed the NEXT reopen
     *  (see [openTextEntrySearch]); there is no more in-panel preview for it
     *  to update live. */
    override fun onQueryChanged(query: String) {
        textEntryBuffer = query
    }

    /** Enter, or the results row's "Done" chip — adds the text layer
     *  immediately, exactly like tapping the old in-panel ✓ button did. */
    override fun onDone(query: String) = commitTextEntry(query)

    private fun addLayer(type: String, content: String) {
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        val l = StickerEditorMath.Layer(id = "l${System.nanoTime()}", type = type, content = content, x = duW / 2f, y = duH / 2f)
        layers.add(l)
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Save — composite onto a 512x512 PNG. Mirrors the save handler
    // (keyboard.html ~12974-13004) exactly, including its one documented
    // quirk (base image stretched, not "contain", at save time — see
    // [StickerEditorMath.objectFitContain]'s own doc).
    // ─────────────────────────────────────────────────────────────────────

    private fun save() {
        val duW = toDuX(width.toFloat()).coerceAtLeast(1f)
        val duH = toDuY(height.toFloat()).coerceAtLeast(1f)
        val scale = StickerEditorMath.compositeScale(duW, duH, OUT_SIZE)
        val out = Bitmap.createBitmap(OUT_SIZE.roundToInt(), OUT_SIZE.roundToInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        baseBitmap?.let { bmp ->
            canvas.drawBitmap(bmp, null, RectF(0f, 0f, OUT_SIZE, OUT_SIZE), null)
        }

        for (l in layers) {
            val pos = StickerEditorMath.compositePosition(l, scale)
            canvas.save()
            canvas.translate(pos.x, pos.y)
            canvas.rotate(l.r)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
            val fm: Paint.FontMetrics
            if (l.type == StickerEditorMath.TYPE_EMOJI) {
                p.textSize = EMOJI_FONT * scale.sMin * l.s
                fm = p.fontMetrics
                canvas.drawText(l.content, 0f, -(fm.ascent + fm.descent) / 2f, p)
            } else {
                p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                p.textSize = TEXT_FONT * scale.sMin * l.s
                fm = p.fontMetrics
                p.style = Paint.Style.STROKE
                p.strokeWidth = 6f * scale.sMin * l.s
                p.color = Color.BLACK
                canvas.drawText(l.content, 0f, -(fm.ascent + fm.descent) / 2f, p)
                p.style = Paint.Style.FILL
                p.color = Color.WHITE
                canvas.drawText(l.content, 0f, -(fm.ascent + fm.descent) / 2f, p)
            }
            canvas.restore()
        }

        if (strokes.isNotEmpty()) {
            val inkW = max(1, duW.roundToInt())
            val inkH = max(1, duH.roundToInt())
            val inkBmp = Bitmap.createBitmap(inkW, inkH, Bitmap.Config.ARGB_8888)
            val inkCanvas = Canvas(inkBmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = INK_WIDTH; strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND; color = INK_COLOR
            }
            for (s in strokes) {
                if (s.points.size < 2) continue
                val path = Path()
                path.moveTo(s.points[0].x, s.points[0].y)
                for (i in 1 until s.points.size) path.lineTo(s.points[i].x, s.points[i].y)
                inkCanvas.drawPath(path, p)
            }
            canvas.drawBitmap(inkBmp, null, RectF(0f, 0f, OUT_SIZE, OUT_SIZE), null)
            inkBmp.recycle()
        }

        val bytes = java.io.ByteArrayOutputStream().use { bos ->
            out.compress(Bitmap.CompressFormat.PNG, 100, bos)
            bos.toByteArray()
        }
        out.recycle()
        host.saveStickerPng(bytes)
        host.vibrate("action")
        StickerEditorState.resetForNewSession() // leaving for a NEW session — see that method's own doc
        env.switchTab("sticker")
    }
}
