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
 * TEXT ENTRY mirrors [ClipTabView]'s own on-canvas mini keyboard (the same
 * reasoning: this panel IS the keyboard) INSTEAD of the JS's real
 * `<input>` — `renderStickerEditorTab()`'s own comment explains why that
 * input exists at all in the WebView (`window.prompt()` silently no-ops
 * with no `WebChromeClient`); no such constraint applies to a native tab
 * with no WebView underneath it, and using [ClipFlowMath.CLIP_SEARCH_KEYS]
 * keeps every text-entry surface in this panel behaving identically.
 *
 * EMOJI STRIP: `EMOJI_CATS[0].list.concat(EMOJI_CATS[1].list,EMOJI_CATS[7].list)`
 * — Recently-used (index 0) + Smileys (index 1) + Objects (index 7). This
 * wave has no native "recently used emoji" tray to read (that's tracked
 * entirely inside `keyboard.html`'s own JS state, `RECENT_EMOJI`, with no
 * [ToolsHost] surface for it), so [RECENT_EMOJI] here is always empty —
 * documented, not silently dropped; a future wave wiring native emoji
 * recency can populate it without touching anything else in this file.
 */
class StickerEditorTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context) {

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

        // ── text entry (.cpstked-textentry, ~1852-1860) — restructured per
        // this file's own class doc: a preview bar + add button (same row
        // shape as the JS) followed by ToolsTabClip's mini keyboard instead
        // of a real <input>. ──
        const val ENTRY_PAD = 24f
        const val ENTRY_GAP = 16f
        const val ENTRY_ROW_H = 76f
        const val ENTRY_RADIUS = 16f
        const val ENTRY_FONT = 30f
        const val SEARCHKB_ROW_H = 72f
        const val SEARCHKB_GAP = 8f
        const val SEARCHKB_COLS = 9
        const val SEARCHKB_KEY_RADIUS = 10f
        const val SEARCHKB_KEY_FONT = 24f
        const val SEARCHKB_WIDE_FONT = 20f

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
        const val COL_ENTRY_BG = 0xEB0A0A0E.toInt() // rgba(10,10,14,.92)
        const val COL_HINT = 0x8CFFFFFF.toInt() // rgba(255,255,255,.55)
        const val COL_SEARCHKEY_BG = 0xFF1C1C24.toInt()
        const val COL_SEARCHKEY_BORDER = 0x12FFFFFF
        const val COL_SEARCHKEY_TEXT = 0xFFE6E6EE.toInt()
        const val COL_SEARCHKEY_WIDE = 0xFFB7B3CC.toInt()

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

    private data class PointDu(val x: Float, val y: Float)
    private class Stroke(val points: MutableList<PointDu> = ArrayList())

    private val d = resources.displayMetrics.density
    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale
    private fun dp(v: Float): Float = v * d

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boldTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }

    // ── state ──
    private var mode = "select" // "select" | "draw"
    private val layers = ArrayList<StickerEditorMath.Layer>()
    private var selectedId: String? = null
    private val strokes = ArrayList<Stroke>()
    private var baseBitmap: Bitmap? = null
    private var emojiStripOpen = false
    private var textEntryOpen = false
    private var textEntryBuffer = ""
    private var emojiScrollX = 0f
    private var emojiMaxScrollX = 0f

    init {
        isClickable = true
        contentDescription = "Sticker editor"
        val name = ToolsTabStickerEditor.pendingBaseName
        if (name != null) {
            baseBitmap = runCatching {
                BitmapFactory.decodeFile(File(File(context.filesDir, "stickers"), name).path)
            }.getOrNull()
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
        val entryPreviewRect: RectF?, val entryAddRect: RectF?, val entryKeys: List<Pair<Char, RectF>>, val entryRect: RectF?,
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

        var entryRect: RectF? = null
        var entryPreviewRect: RectF? = null
        var entryAddRect: RectF? = null
        val entryKeys = ArrayList<Pair<Char, RectF>>()
        if (textEntryOpen) {
            val kbRows = (ClipFlowMath.CLIP_SEARCH_KEYS.size + SEARCHKB_COLS - 1) / SEARCHKB_COLS
            val kbH = kbRows * SEARCHKB_ROW_H + kbRows * SEARCHKB_GAP + SEARCHKB_ROW_H
            val totalH = ENTRY_PAD * 2 + ENTRY_ROW_H + ENTRY_GAP + kbH
            entryRect = RectF(0f, duH - totalH, duW, duH)
            entryPreviewRect = RectF(entryRect.left + ENTRY_PAD, entryRect.top + ENTRY_PAD, entryRect.right - ENTRY_PAD - TOOL_SIZE - ENTRY_GAP, entryRect.top + ENTRY_PAD + ENTRY_ROW_H)
            entryAddRect = RectF(entryRect.right - ENTRY_PAD - TOOL_SIZE, entryPreviewRect.top, entryRect.right - ENTRY_PAD, entryPreviewRect.bottom)
            var ky = entryPreviewRect.bottom + ENTRY_GAP
            val colW = (duW - (SEARCHKB_COLS - 1) * SEARCHKB_GAP) / SEARCHKB_COLS
            var col = 0
            var row = 0
            for (ch in ClipFlowMath.CLIP_SEARCH_KEYS) {
                val x = col * (colW + SEARCHKB_GAP)
                val ry = ky + row * (SEARCHKB_ROW_H + SEARCHKB_GAP)
                entryKeys += ch to RectF(x, ry, x + colW, ry + SEARCHKB_ROW_H)
                col++
                if (col >= SEARCHKB_COLS) { col = 0; row++ }
            }
            val wideW = colW * 4 + SEARCHKB_GAP * 3
            val wy = ky + row * (SEARCHKB_ROW_H + SEARCHKB_GAP)
            entryKeys += ' ' to RectF(0f, wy, wideW, wy + SEARCHKB_ROW_H)
            entryKeys += '\b' to RectF(duW - wideW, wy, duW, wy + SEARCHKB_ROW_H)
        }

        val saveW = boldTextPaint.let { p -> p.textSize = SAVE_FONT; p.measureText("Save") } + 2 * SAVE_PAD_H + 50f
        val saveRect = RectF(duW - SAVE_MARGIN - saveW, duH - SAVE_MARGIN - (SAVE_PAD_V * 2 + SAVE_FONT), duW - SAVE_MARGIN, duH - SAVE_MARGIN)

        return Regions(duW, duH, xRect, emojiRect, textRect, pencilRect, stripCells, stripRect, entryPreviewRect, entryAddRect, entryKeys, entryRect, saveRect)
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
        if (r.entryRect != null) drawTextEntry(canvas, r)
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

    private fun drawTextEntry(canvas: Canvas, r: Regions) {
        val entry = r.entryRect ?: return
        fillPaint.color = COL_ENTRY_BG
        canvas.drawRect(entry, fillPaint)
        r.entryPreviewRect?.let { pv ->
            fillPaint.color = COL_SEARCHKEY_BG
            canvas.drawRoundRect(pv, ENTRY_RADIUS, ENTRY_RADIUS, fillPaint)
            textPaint.textSize = ENTRY_FONT
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = if (textEntryBuffer.isEmpty()) COL_SEARCHKEY_WIDE else Color.WHITE
            val label = textEntryBuffer.ifEmpty { "Sticker text" }
            drawBaselineCentered(canvas, label, pv.left + 20f, pv.centerY(), textPaint)
        }
        r.entryAddRect?.let { add ->
            fillPaint.color = env.theme.glowColor
            canvas.drawOval(add, fillPaint)
            textPaint.textSize = 34f
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = Color.WHITE
            drawBaselineCentered(canvas, "✓", add.centerX(), add.centerY(), textPaint)
        }
        for ((ch, rect) in r.entryKeys) {
            fillPaint.color = COL_SEARCHKEY_BG
            canvas.drawRoundRect(rect, SEARCHKB_KEY_RADIUS, SEARCHKB_KEY_RADIUS, fillPaint)
            strokePaint.style = Paint.Style.STROKE
            strokePaint.strokeWidth = 1f
            strokePaint.color = COL_SEARCHKEY_BORDER
            canvas.drawRoundRect(rect, SEARCHKB_KEY_RADIUS, SEARCHKB_KEY_RADIUS, strokePaint)
            val label = when (ch) { ' ' -> "space"; '\b' -> "⌫"; else -> ch.toString() }
            val wide = ch == ' ' || ch == '\b'
            textPaint.textSize = if (wide) SEARCHKB_WIDE_FONT else SEARCHKB_KEY_FONT
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.color = if (wide) COL_SEARCHKEY_WIDE else COL_SEARCHKEY_TEXT
            drawBaselineCentered(canvas, label, rect.centerX(), rect.centerY(), textPaint)
        }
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
        val duX = toDuX(event.x)
        val duY = toDuY(event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downXpx = event.x; downYpx = event.y; lastXpx = event.x
                moved = false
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
                if (!moved) handleTap(duX, duY)
                touchMode = ""
                dragLayerId = null
                curStroke = null
            }
            MotionEvent.ACTION_CANCEL -> {
                touchMode = ""
                dragLayerId = null
                curStroke = null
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
        if (r.entryRect?.contains(duX, duY) == true) return "" // handled on UP by handleTap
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
        if (r.xRect.contains(duX, duY)) { env.switchTab("sticker"); return }
        if (r.emojiToolRect.contains(duX, duY)) {
            textEntryOpen = false
            emojiStripOpen = !emojiStripOpen
            invalidate()
            return
        }
        if (r.textToolRect.contains(duX, duY)) {
            emojiStripOpen = false
            textEntryOpen = !textEntryOpen
            invalidate()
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
                    invalidate()
                    return
                }
            }
            return
        }
        if (r.entryRect?.contains(duX, duY) == true) {
            r.entryAddRect?.let { add ->
                if (add.contains(duX, duY)) { commitTextEntry(); return }
            }
            for ((ch, rect) in r.entryKeys) {
                if (rect.contains(duX, duY)) {
                    textEntryBuffer = if (ch == '\b') textEntryBuffer.dropLast(1) else textEntryBuffer + ch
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

    private fun commitTextEntry() {
        val t = textEntryBuffer.trim()
        if (t.isNotEmpty()) addLayer(StickerEditorMath.TYPE_TEXT, t)
        textEntryBuffer = ""
        textEntryOpen = false
        invalidate()
    }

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
        env.switchTab("sticker")
    }
}
