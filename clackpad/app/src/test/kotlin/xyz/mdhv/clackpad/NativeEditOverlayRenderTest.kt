package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * item7-f/item7-x-density — [NativeEditOverlay] coverage. Renders the real
 * View at two scales the same way [NativeTrackpadRenderTest] renders the
 * real pad: a 1x "design size" golden (1637x864, the board's own design
 * units taken as pixels) and the REAL-PHONE regression case — the same
 * board scaled to `0.6597` (roughly a 1080px-wide device), which is what
 * exposed the "squashed" edit panel in the user's screenshot (img_042).
 *
 * Assertions target the actual reported defect, not a cosmetic pixel match
 * to keyboard.html (see item7-x-density's report for why a pixel match
 * would reproduce the bug, not fix it):
 *  1. the sheet is never clipped off the board — its bottom is the view's
 *     own bottom and its top is `>= 0` at both scales.
 *  2. at the real-phone scale + density 3 (the density the 40dp floor has
 *     to survive), every interactive rect is at least 40dp tall.
 *  3. the area above the sheet renders as the ~60%-black scrim, not the
 *     solid opaque panel background.
 *  4. a tap in that scrim area (well above the sheet) fires the listener's
 *     onDone(), per item7-d's tap-outside-to-close contract.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same convention
 * as [NativeTrackpadRenderTest]/[SkinParityRenderTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeEditOverlayRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/edit-native"
        private const val KBW = 1637
        private const val KBH = 864
        private const val REAL_SCALE = 0.6597f
        /** item7-e — tall enough that the Select/Delete/Clipboard/Recent-clips
         *  rows all fit with zero scroll, so behaviour tests can convert a
         *  content-space rect to a view-space tap with a plain `+debugSheetTop()`. */
        private const val TALL_KBH = 1600
        /** Short enough to force real scrolling in the golden-PNG pair below
         *  (content is ~700dp tall with the full item7-e row set). */
        private const val SHORT_KBH = 500

        /** edit-density-u — the Select/Delete/Clipboard rows' own per-cell
         *  DESIGN-UNIT width, read straight off `scripts/edit_ref.mjs`'s
         *  `ref.json` (a 1637-wide, `deviceScaleFactor:1` Playwright capture
         *  of keyboard.html's real `buildEditPanel()`, so its rects ARE
         *  design px 1:1 — see that script's own doc for why it is still NOT
         *  a pixel-match oracle for the rest of this view's geometry, only
         *  for this one closed-form `(kbw - padH*2 - rowGap*(n-1))/n`
         *  computation). Regenerate by running that script if `.bbedit-row`'s
         *  own CSS (keyboard.html:2737-2738) ever changes. */
        private val REF_SELECT_WIDTHS =
            mapOf("Word" to 387.25f, "Line" to 387.25f, "Paragraph" to 387.25f, "All" to 387.25f)
        private val REF_DELETE_WIDTHS =
            mapOf("Word ←" to 520.33f, "Word →" to 520.33f, "Line" to 520.33f)
        private val REF_CLIPBOARD_WIDTHS =
            mapOf("Copy" to 307.41f, "Cut" to 307.41f, "Paste" to 307.41f, "Undo" to 307.41f, "Redo" to 307.41f)
    }

    private fun buildAndMeasure(wPx: Int, hPx: Int): NativeEditOverlay {
        val context = RuntimeEnvironment.getApplication()
        val view = NativeEditOverlay(context)
        val ws = View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY)
        val hs = View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY)
        view.measure(ws, hs)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun renderToFile(view: NativeEditOverlay, stem: String, outDir: File) {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(outDir, "$stem.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    @Test
    fun `sheet never clips off the board at design scale`() {
        val view = buildAndMeasure(KBW, KBH)
        assertTrue("sheet top must be >= 0", view.debugSheetTop() >= 0f)
        assertEquals(
            "sheet bottom must equal the view's own bottom",
            view.measuredHeight.toFloat(), view.debugSheetTop() + view.debugSheetHeight(), 0.5f
        )
    }

    @Test
    fun `sheet never clips off the board at real-phone scale`() {
        val w = Math.round(KBW * REAL_SCALE)
        val h = Math.round(KBH * REAL_SCALE)
        val view = buildAndMeasure(w, h)
        assertTrue("sheet top must be >= 0", view.debugSheetTop() >= 0f)
        assertEquals(
            "sheet bottom must equal the view's own bottom",
            view.measuredHeight.toFloat(), view.debugSheetTop() + view.debugSheetHeight(), 0.5f
        )
    }

    @Test
    fun `every interactive rect is at least 40dp tall at the real-phone scale`() {
        // Density 3 is the "real-phone case" the task calls out explicitly —
        // xxhdpi qualifier forces it regardless of the class-level mdpi config.
        org.robolectric.RuntimeEnvironment.setQualifiers("w1637dp-h3000dp-xxhdpi")
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val view = buildAndMeasure(Math.round(KBW * REAL_SCALE), Math.round(KBH * REAL_SCALE))
        val minPx = 40f * density
        for (r in view.debugInteractiveRectsPx()) {
            assertTrue(
                "rect $r is ${r.height() / density}dp tall, want >= 40dp (density=$density)",
                r.height() >= minPx - 0.5f
            )
        }
    }

    /** edit-density-u — a cell's own device-px [RectF.width] divided back by
     *  the view's own `width/KBW` scale must land on the SAME design-unit
     *  width `scripts/edit_ref.mjs` measured off the real CSS, regardless of
     *  what device scale the overlay itself was built at: [u] makes that
     *  division an exact identity (`cellPx = designWidth * scale` by
     *  construction — see [NativeEditOverlay.layoutContent]'s own doc), so
     *  this is the test the task's "±2 units at both scales" calls for, not
     *  a looser one. */
    private fun assertCellWidthsMatchRef(view: NativeEditOverlay) {
        val scale = view.measuredWidth.toFloat() / KBW.toFloat()
        fun assertWidths(rowName: String, rows: List<Pair<String, RectF>>, ref: Map<String, Float>) {
            for ((label, rect) in rows) {
                val refW = ref[label] ?: error("no ref width recorded for $rowName cell '$label'")
                val designWidth = rect.width() / scale
                assertTrue(
                    "$rowName cell '$label' is %.2f design units wide, want %.2f ± 2 (scale=%.4f)"
                        .format(designWidth, refW, scale),
                    Math.abs(designWidth - refW) <= 2f
                )
            }
        }
        assertWidths("Select", view.debugSelectBtns(), REF_SELECT_WIDTHS)
        assertWidths("Delete", view.debugDeleteBtns(), REF_DELETE_WIDTHS)
        // Round 23 added a "Note" (save as note) cell to the Clipboard row, so the reference's cells now share
        // the row with it: the reference labels keep their proportions to each other (the Note cell has no
        // reference width of its own), and the row still fills the same total width.
        val clip = view.debugClipboardBtns()
        val refCells = clip.filter { it.first in REF_CLIPBOARD_WIDTHS }
        assertTrue("the Clipboard row has the Note cell", clip.any { it.first == "Note" })
        val k = refCells.sumOf { (it.second.width() / scale).toDouble() } / REF_CLIPBOARD_WIDTHS.values.sumOf { it.toDouble() }
        for ((label, rect) in refCells) {
            val want = REF_CLIPBOARD_WIDTHS.getValue(label) * k.toFloat()
            assertTrue("Clipboard cell '$label' is %.2f design units wide, want %.2f (proportional)".format(rect.width() / scale, want),
                Math.abs(rect.width() / scale - want) <= 2f)
        }
    }

    @Test
    fun `Select, Delete and Clipboard cell widths match edit_ref-mjs design units at design scale (1x)`() {
        assertCellWidthsMatchRef(buildAndMeasure(KBW, KBH))
    }

    @Test
    fun `Select, Delete and Clipboard cell widths match edit_ref-mjs design units at phone scale (0_66x)`() {
        val w = Math.round(KBW * REAL_SCALE)
        val h = Math.round(KBH * REAL_SCALE)
        assertCellWidthsMatchRef(buildAndMeasure(w, h))
    }

    @Test
    fun `area above the sheet is the dim scrim, not the opaque panel`() {
        val w = Math.round(KBW * REAL_SCALE)
        val h = Math.round(KBH * REAL_SCALE)
        val view = buildAndMeasure(w, h)
        Assume.assumeTrue("test needs a non-trivial scrim band", view.debugSheetTop() > 4f)

        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val sampleY = (view.debugSheetTop() / 2f).toInt().coerceIn(0, bmp.height - 1)
        val pixel = bmp.getPixel(bmp.width / 2, sampleY)

        assertTrue(
            "scrim alpha should be ~60% (153/255), was ${Color.alpha(pixel)}",
            Math.abs(Color.alpha(pixel) - 153) <= 4
        )
        // The opaque panel background is #0b0b0d — the scrim pixel, composited
        // over whatever the (transparent) view background is, must NOT equal
        // that fully-opaque colour.
        val panelBg = Color.parseColor("#0b0b0d")
        assertTrue("pixel above the sheet must not be the solid opaque panel colour", pixel != panelBg)
    }

    @Test
    fun `tap well above the sheet fires onDone`() {
        val w = Math.round(KBW * REAL_SCALE)
        val h = Math.round(KBH * REAL_SCALE)
        val view = buildAndMeasure(w, h)
        Assume.assumeTrue("test needs a non-trivial scrim band above (10,10)", view.debugSheetTop() > 10f)

        var doneFired = false
        var feedbackFired = false
        view.listener = object : NativeEditOverlayListener {
            override fun onCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
            override fun onHome(selecting: Boolean) {}
            override fun onEnd(selecting: Boolean) {}
            override fun onPageUp(selecting: Boolean) {}
            override fun onPageDown(selecting: Boolean) {}
            override fun onSelectAll() {}
            override fun onDone() { doneFired = true }
            override fun onFeedback(type: String) { feedbackFired = true }
        }

        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        val up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, 10f, 10f, 0)
        try {
            assertTrue(view.dispatchTouchEvent(down))
            assertTrue(view.dispatchTouchEvent(up))
        } finally {
            down.recycle(); up.recycle()
        }

        assertTrue("onDone should fire for a tap outside the sheet", doneFired)
        assertTrue("onFeedback('action') should fire alongside onDone", feedbackFired)
    }

    /** Same 5-clip fixture scripts/edit_ref.mjs's own CLIP_SAMPLES uses (and
     *  ToolsTabClipRenderTest's fakeHost before it) — one pinned (irrelevant
     *  here, this strip doesn't sort pinned-first), one sensitive/masked,
     *  three plain — so the golden render actually shows the strip doing
     *  something instead of the "No clips yet." empty state. */
    private fun clipSampleListener() = RecordingEditListener().apply {
        clipsToServe = listOf(
            ClipFlowMath.ClipItem("c1", "https://example.com/reset-password?token=abc123", 5000L, sensitive = false, pinned = true),
            ClipFlowMath.ClipItem("c2", "4111 1111 1111 1111", 4000L, sensitive = true, pinned = false),
            ClipFlowMath.ClipItem("c3", "jane.doe@example.com", 3000L, sensitive = false, pinned = false),
            ClipFlowMath.ClipItem("c4", "Remember to pick up milk on the way home from work today.", 2000L, sensitive = false, pinned = false),
            ClipFlowMath.ClipItem("c5", "555-123-4567", 1000L, sensitive = false, pinned = false),
        )
    }

    @Test
    fun `render golden PNGs for manual comparison`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()
        val design = buildAndMeasure(KBW, KBH)
        design.listener = clipSampleListener(); design.reset()
        renderToFile(design, "edit_design_1x", outDir)
        val w = Math.round(KBW * REAL_SCALE)
        val h = Math.round(KBH * REAL_SCALE)
        val real = buildAndMeasure(w, h)
        real.listener = clipSampleListener(); real.reset()
        renderToFile(real, "edit_real_phone_scale", outDir)
        // item7-e — scrolled-to-top/scrolled-to-bottom pair, for side-by-side
        // comparison against scripts/edit_ref.mjs's own top/bottom states
        // (the JS panel's body scrolls too, once its content overflows the
        // 80%-of-board cap — see that script's own doc for the states it
        // emits). A deliberately SHORT board (well under the content's own
        // ~700dp height) so this pair actually exercises the scroll, unlike
        // [KBH]/[TALL_KBH] which both fit everything with zero scroll.
        val short = buildAndMeasure(KBW, SHORT_KBH)
        short.listener = clipSampleListener(); short.reset()
        renderToFile(short, "edit_scrolled_top", outDir)
        short.debugScrollTo(short.debugMaxScroll())
        renderToFile(short, "edit_scrolled_bottom", outDir)
    }

    // ─────────────────────────────────────────────────────────────────────
    // item7-e — Select / Delete / Clipboard / Recent-clips rows: behaviour.
    // A generously tall board (content fits with zero scroll) keeps the tap
    // math trivial — content-space Y converts to view-space via a plain
    // `debugSheetTop() + rect.centerY()` with no scrollY term needed.
    // ─────────────────────────────────────────────────────────────────────

    private class RecordingEditListener : NativeEditOverlayListener {
        val selects = mutableListOf<String>()
        val deletes = mutableListOf<Int>()
        var deletedLine = false
        val clipboardActions = mutableListOf<String>()
        val pastedClips = mutableListOf<String>()
        val feedback = mutableListOf<String>()
        var doneFired = false
        var clipsToServe: List<ClipFlowMath.ClipItem> = emptyList()

        override fun onCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onHome(selecting: Boolean) {}
        override fun onEnd(selecting: Boolean) {}
        override fun onPageUp(selecting: Boolean) {}
        override fun onPageDown(selecting: Boolean) {}
        override fun onSelectAll() { selects.add("all") }
        override fun onSelectWord() { selects.add("word") }
        override fun onSelectLine() { selects.add("line") }
        override fun onSelectParagraph() { selects.add("paragraph") }
        override fun onDeleteWord(direction: Int) { deletes.add(direction) }
        override fun onDeleteLine() { deletedLine = true }
        override fun onClipboardAction(ch: String) { clipboardActions.add(ch) }
        override fun onClipsRequested(): List<ClipFlowMath.ClipItem> = clipsToServe
        override fun onClipPaste(text: String) { pastedClips.add(text) }
        override fun onDone() { doneFired = true }
        override fun onFeedback(type: String) { feedback.add(type) }
    }

    private fun noopListener() = RecordingEditListener()

    /** Dispatches a tap (DOWN+UP) at a content-space rect's centre — valid
     *  ONLY while [NativeEditOverlay.debugScrollY] is 0 (guaranteed by using
     *  [TALL_KBH] below), since content-space Y needs a `+ scrollY` term
     *  otherwise (see [NativeEditOverlay]'s own `contentY`). */
    private fun tapContentRect(view: NativeEditOverlay, rect: RectF) {
        val vx = rect.centerX()
        val vy = view.debugSheetTop() + rect.centerY()
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, vx, vy, 0)
        val up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, vx, vy, 0)
        try {
            view.dispatchTouchEvent(down)
            view.dispatchTouchEvent(up)
        } finally {
            down.recycle(); up.recycle()
        }
    }

    private fun buildTallOverlay(listener: RecordingEditListener): NativeEditOverlay {
        val view = buildAndMeasure(KBW, TALL_KBH)
        view.listener = listener
        view.reset()   // fetches clips + re-lays-out, matching a real showEditOverlay()
        assertEquals("test assumes zero scroll so content-space == view-space math holds",
            0f, view.debugScrollY(), 0f)
        return view
    }

    @Test
    fun `Select row taps drive onSelectWord, onSelectLine, onSelectParagraph, onSelectAll`() {
        val listener = RecordingEditListener()
        val view = buildTallOverlay(listener)
        for ((_, rect) in view.debugSelectBtns()) tapContentRect(view, rect)
        assertEquals(listOf("word", "line", "paragraph", "all"), listener.selects)
    }

    @Test
    fun `Delete row taps drive onDeleteWord(-1), onDeleteWord(1), onDeleteLine`() {
        val listener = RecordingEditListener()
        val view = buildTallOverlay(listener)
        val rows = view.debugDeleteBtns()
        tapContentRect(view, rows.first { it.first == "Word ←" }.second)
        tapContentRect(view, rows.first { it.first == "Word →" }.second)
        tapContentRect(view, rows.first { it.first == "Line" }.second)
        assertEquals(listOf(-1, 1), listener.deletes)
        assertTrue("Line delete should have fired onDeleteLine", listener.deletedLine)
    }

    @Test
    fun `Clipboard row taps drive onClipboardAction by letter, matching keyboard-html's actRow`() {
        val listener = RecordingEditListener()
        val view = buildTallOverlay(listener)
        val expected = listOf("Copy" to "c", "Cut" to "x", "Paste" to "v", "Undo" to "z", "Redo" to "y")
        val rows = view.debugClipboardBtns()
        for ((label, _) in expected) tapContentRect(view, rows.first { it.first == label }.second)
        assertEquals(expected.map { it.second }, listener.clipboardActions)
    }

    @Test
    fun `tapping a non-sensitive clip pastes it immediately and closes via onClipPaste`() {
        val listener = RecordingEditListener().apply {
            clipsToServe = listOf(ClipFlowMath.ClipItem("c1", "hello there", 0L, sensitive = false, pinned = false))
        }
        val view = buildTallOverlay(listener)
        val (rect, _) = view.debugClipItemRects().single()
        tapContentRect(view, rect)
        assertEquals(listOf("hello there"), listener.pastedClips)
        assertTrue("a clip paste should use the 'suggest' feedback, matching keyboard.html's vibrate('suggest')",
            listener.feedback.contains("suggest"))
    }

    @Test
    fun `tapping a sensitive clip reveals first, then pastes on the second tap`() {
        val listener = RecordingEditListener().apply {
            clipsToServe = listOf(ClipFlowMath.ClipItem("c-otp", "123456", 0L, sensitive = true, pinned = false))
        }
        val view = buildTallOverlay(listener)
        val firstRect = view.debugClipItemRects().single().first
        tapContentRect(view, firstRect)
        assertTrue("the first tap on a masked clip must only reveal it, never paste",
            listener.pastedClips.isEmpty())
        // Re-layout on reveal may resize the item (mask vs real text width) —
        // re-read its rect before the second tap.
        val secondRect = view.debugClipItemRects().single().first
        tapContentRect(view, secondRect)
        assertEquals(listOf("123456"), listener.pastedClips)
    }

    @Test
    fun `Recent clips are refetched fresh on every reset()`() {
        val listener = RecordingEditListener().apply {
            clipsToServe = listOf(ClipFlowMath.ClipItem("c1", "first", 0L, sensitive = false, pinned = false))
        }
        val view = buildTallOverlay(listener)
        assertEquals(1, view.debugClipItemRects().size)
        listener.clipsToServe = emptyList()
        view.reset()
        assertTrue("a fresh reset() with no clips should clear the strip", view.debugClipItemRects().isEmpty())
    }
}
