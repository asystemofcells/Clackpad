package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * ROUND 5 / item 5 — [NativeDefineSheet]: open, switch mode, replace a word
 * from a synonym, close.
 *
 * Runs against the REAL bundled WordNet shards, same as [DefineLookupTest] —
 * "happy" is the fixture because its three senses cover every branch the
 * sheet has to draw at once: a sense with an ANTONYM and no synonyms
 * (`unhappy`), and two senses with synonyms and no antonyms (`felicitous`,
 * `glad`). A parse regression in `defs/h.txt` would fail here exactly as it
 * would break the Dictionary screen.
 *
 * The hit rects the tap tests use are populated BY DRAWING (that is where
 * flex-wrap decides which chip lands where), so every one of them renders a
 * real frame into a Bitmap first — hence `@GraphicsMode(NATIVE)`, which also
 * gives real text measurement and a working [android.text.StaticLayout].
 *
 * NOT COVERABLE HERE: touch/IME latency, and whether the sheet's scroll
 * feels right under a thumb — Robolectric dispatches synthetic events with
 * no timing fidelity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeDefineSheetTest {

    private companion object {
        const val KBW = PortraitLayout.KBW
        const val KBH = 1200
    }

    private fun sheet(): NativeDefineSheet {
        val v = NativeDefineSheet(RuntimeEnvironment.getApplication())
        v.setGeometry(KBW, KBH, 1f)
        v.measure(
            View.MeasureSpec.makeMeasureSpec(KBW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(KBH, View.MeasureSpec.EXACTLY),
        )
        v.layout(0, 0, KBW, KBH)
        return v
    }

    /** [DefineLookup] hands its result back on the main looper, which
     *  Robolectric only advances when asked. */
    private fun settle(v: NativeDefineSheet) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!v.hasSettledResultForTest() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(5)
        }
        assertTrue("the lookup never landed", v.hasSettledResultForTest())
    }

    /** Renders one real frame — this is what populates the chip hit rects. */
    private fun frame(v: NativeDefineSheet) {
        val bmp = Bitmap.createBitmap(KBW, KBH, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
    }

    private fun tap(v: View, x: Float, y: Float, t: Long = 1_000L) {
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_UP, x, y, 0))
    }

    // ── open ────────────────────────────────────────────────────────────

    @Test
    fun `opening resolves a real entry and shows the sheet`() {
        val v = sheet()
        assertFalse("a fresh sheet is hidden", v.isOpen)
        v.open("happy", NativeDefineSheet.Mode.DEFINE)
        assertTrue(v.isOpen)
        assertEquals("happy", v.currentWord())
        assertEquals(NativeDefineSheet.Mode.DEFINE, v.currentMode())
        settle(v)
        val entry = v.entryForTest()
        assertNotNull("expected a real WordNet entry for 'happy'", entry)
        assertTrue(entry!!.senses.isNotEmpty())
    }

    @Test
    fun `opening on a blank word is a no-op, never an empty trap over the keys`() {
        val v = sheet()
        v.open("   ")
        assertFalse(v.isOpen)
        assertEquals("", v.currentWord())
    }

    @Test
    fun `an unknown word opens honestly rather than staying blank`() {
        val v = sheet()
        v.open("zzznotarealword99")
        settle(v)
        assertTrue(v.isOpen)
        assertNull("no entry — and the sheet says so rather than hiding", v.entryForTest())
        frame(v)   // must not throw on the empty branch
        assertTrue("nothing tappable when there is no entry", v.synonymHitsForTest().isEmpty())
    }

    // ── synonyms vs antonyms ────────────────────────────────────────────

    @Test
    fun `synonyms are tappable and antonyms are not`() {
        val v = sheet()
        v.open("happy", NativeDefineSheet.Mode.SIMILAR)
        settle(v)
        frame(v)

        val words = v.synonymHitsForTest().map { it.first }
        assertTrue("expected 'glad' among the tappable synonyms, got $words", "glad" in words)
        assertTrue("expected 'cheerful' among the tappable synonyms, got $words", "cheerful" in words)
        for (ant in listOf("unhappy", "sad")) {
            assertFalse(
                "'$ant' is an ANTONYM — tapping the opposite of what you meant is never the edit you wanted",
                ant in words,
            )
        }
    }

    @Test
    fun `tapping a synonym reports it once, and the sheet never edits the field itself`() {
        val v = sheet()
        val replacements = mutableListOf<String>()
        v.onSynonymTap = { replacements.add(it) }
        v.open("happy", NativeDefineSheet.Mode.SIMILAR)
        settle(v)
        frame(v)

        val glad = v.synonymHitsForTest().first { it.first == "glad" }.second
        tap(v, glad.centerX(), glad.centerY())

        assertEquals(listOf("glad"), replacements)
    }

    @Test
    fun `a press on a synonym that slides off before release reports nothing`() {
        val v = sheet()
        val replacements = mutableListOf<String>()
        v.onSynonymTap = { replacements.add(it) }
        v.open("happy", NativeDefineSheet.Mode.SIMILAR)
        settle(v)
        frame(v)

        val glad = v.synonymHitsForTest().first { it.first == "glad" }.second
        v.dispatchTouchEvent(MotionEvent.obtain(1_000L, 1_000L, MotionEvent.ACTION_DOWN, glad.centerX(), glad.centerY(), 0))
        v.dispatchTouchEvent(MotionEvent.obtain(1_000L, 1_040L, MotionEvent.ACTION_UP, glad.centerX() + 400f, glad.centerY(), 0))

        assertTrue(replacements.isEmpty())
    }

    // ── mode switch ─────────────────────────────────────────────────────

    @Test
    fun `the header switches between Define and Similar without a second lookup`() {
        val v = sheet()
        v.open("happy", NativeDefineSheet.Mode.DEFINE)
        settle(v)
        frame(v)
        val entryBefore = v.entryForTest()

        val similarSeg = v.headerRectsForTest()[1]
        tap(v, similarSeg.centerX(), similarSeg.centerY())
        assertEquals(NativeDefineSheet.Mode.SIMILAR, v.currentMode())
        assertTrue("switching mode must not re-open the lookup", v.hasSettledResultForTest())
        assertEquals("...and must reuse the same resolved entry", entryBefore, v.entryForTest())

        val defineSeg = v.headerRectsForTest()[0]
        tap(v, defineSeg.centerX(), defineSeg.centerY(), t = 2_000L)
        assertEquals(NativeDefineSheet.Mode.DEFINE, v.currentMode())
    }

    /**
     * ROUND 10 / item 4 — closes the gap the brief asked to verify: flipping
     * the header must actually REDISPLAY the body for the mode it just
     * switched to, not merely flip [NativeDefineSheet.currentMode]'s own
     * enum while the drawn content stays whatever it was. The test above
     * already proves there is no second network/lookup round-trip (and
     * there must not be — a single [DefineLookup.Query] already carries both
     * halves); this one proves the DRAWN BODY still tracks the mode, for the
     * SAME word, on every flip.
     *
     * Both modes carry the same tappable synonyms, so the hit LIST alone is
     * not the signal. DEFINE sets them inline on a "Synonyms:" line under
     * the full gloss; SIMILAR sets them as thesaurus chips under a short
     * italic gloss heading. So for any real entry the drawn body height and
     * each synonym's touch box differ between the two — which is exactly
     * what [NativeDefineSheet.bodyHeightForTest] and
     * [NativeDefineSheet.synonymHitsForTest] expose; a flip that only toggled
     * a visual flag without redrawing the body would leave both frozen.
     */
    @Test
    fun `flipping the header mode redisplays the body for the current word, not just a visual flag`() {
        val v = sheet()
        v.open("happy", NativeDefineSheet.Mode.DEFINE)
        settle(v)
        frame(v)
        val defineHeight = v.bodyHeightForTest()
        assertTrue("a real entry must draw SOMETHING", defineHeight > 0f)
        val glossHits = v.synonymHitsForTest().map { it.first }
        assertTrue("DEFINE must still surface its synonyms, got $glossHits", "glad" in glossHits)
        val gladInline = v.synonymHitsForTest().first { it.first == "glad" }.second

        v.setMode(NativeDefineSheet.Mode.SIMILAR)
        frame(v)
        val similarHeight = v.bodyHeightForTest()
        assertTrue(
            "SIMILAR lays the entry out as a thesaurus — the body must actually change " +
                "(define=$defineHeight, similar=$similarHeight), not just flip a flag",
            similarHeight != defineHeight,
        )
        val similarHits = v.synonymHitsForTest().map { it.first }
        assertTrue("SIMILAR keeps the same tappable synonyms, got $similarHits", "glad" in similarHits)
        val gladChip = v.synonymHitsForTest().first { it.first == "glad" }.second
        assertTrue("'glad' must be redrawn as a chip, not left where the inline word was", gladChip != gladInline)

        v.setMode(NativeDefineSheet.Mode.DEFINE)
        frame(v)
        assertEquals(
            "flipping back to DEFINE must redraw the full body again, matching the first pass",
            defineHeight, v.bodyHeightForTest(), 0.01f,
        )
    }

    // ── close ───────────────────────────────────────────────────────────

    @Test
    fun `the X closes the sheet and reports it once`() {
        val v = sheet()
        var closes = 0
        v.onClose = { closes++ }
        v.open("happy")
        settle(v)
        frame(v)

        val x = v.headerRectsForTest()[2]
        tap(v, x.centerX(), x.centerY())

        assertFalse(v.isOpen)
        assertEquals(1, closes)

        // Idempotent: closing an already-closed sheet reports nothing more.
        v.close()
        assertEquals(1, closes)
    }

    @Test
    fun `a closed sheet swallows no touches`() {
        val v = sheet()
        assertFalse(v.onTouchEvent(MotionEvent.obtain(1_000L, 1_000L, MotionEvent.ACTION_DOWN, 10f, 10f, 0)))
    }

    // ── gated visual capture ────────────────────────────────────────────

    /** Not an assertion — a PNG for the round-5 report's own before/after,
     *  gated on `-Dskinparity` exactly like every other native render capture
     *  in this suite ([NativeKeyboardViewRenderTest], [ToolsTabDefineRenderTest]).
     *  OUTPUT PATH: scratchpad, never `build/`. */
    @Test
    fun `render the sheet in both modes`() {
        org.junit.Assume.assumeTrue(System.getProperty("skinparity") != null)
        val dir = java.io.File("/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/view")
        dir.mkdirs()
        for (mode in NativeDefineSheet.Mode.values()) {
            val v = sheet()
            v.setTheme(SkinTheme(glowColor = android.graphics.Color.parseColor("#8E7BFF")))
            v.open("happy", mode)
            settle(v)
            val bmp = Bitmap.createBitmap(KBW, KBH, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            java.io.File(dir, "define_sheet_${mode.name.lowercase()}.png").outputStream().use {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }

    // ── function words, did-you-mean, other languages ──────────────────

    @Test
    fun `a capitalised function word opens a real entry instead of No entry`() {
        val v = sheet()
        v.open("The", NativeDefineSheet.Mode.DEFINE)
        settle(v)
        val entry = v.entryForTest()
        assertNotNull("'The' must resolve through the function-word supplement", entry)
        assertEquals("the", entry!!.word)
        assertEquals("article", entry.senses.first().pos)
        assertEquals("the field word is still what the sheet was opened on", "The", v.currentWord())
        frame(v)
        assertTrue(v.bodyHeightForTest() > 0f)
    }

    @Test
    fun `an unknown word offers tappable near spellings that re-target the lookup`() {
        val v = sheet()
        val replacements = mutableListOf<String>()
        v.onSynonymTap = { replacements.add(it) }
        v.open("happpy", NativeDefineSheet.Mode.DEFINE)
        settle(v)
        assertNull(v.entryForTest())
        frame(v)
        val suggestions = v.suggestionHitsForTest()
        val words = suggestions.map { it.first }
        assertTrue("expected 'happy' among the suggestions, got $words", "happy" in words)
        assertTrue("at most five suggestions, got $words", words.size <= DefineLookup.MAX_SUGGESTIONS)
        assertTrue("a suggestion is not a synonym", v.synonymHitsForTest().isEmpty())

        val happy = suggestions.first { it.first == "happy" }.second
        tap(v, happy.centerX(), happy.centerY())
        assertTrue("a suggestion tap looks the word up, never edits the field", replacements.isEmpty())
        assertEquals("happy", v.lookupWordForTest())
        assertEquals("the word to replace is still the one in the field", "happpy", v.currentWord())
        settle(v)
        assertEquals("happy", v.entryForTest()?.word)
    }

    @Test
    fun `Similar in a language with no thesaurus still shows the meaning, never a blank sheet`() {
        val v = sheet()
        v.open("Haus", NativeDefineSheet.Mode.SIMILAR, "de")
        settle(v)
        assertNotNull(v.entryForTest())
        frame(v)
        assertTrue("nothing to tap — there are no German synonyms", v.synonymHitsForTest().isEmpty())
        assertTrue("the note plus the definition fill the body", v.bodyHeightForTest() > 300f)
    }

    /** At phone density the board's design units are under a pixel each,
     *  so the header's touch boxes are sized from dp at runtime. */
    @Test
    @Config(qualifiers = "w405dp-h900dp-xxhdpi")
    fun `every header control is at least 48dp to touch at phone density`() {
        val app = RuntimeEnvironment.getApplication()
        val px = app.resources.displayMetrics.widthPixels
        val scale = px.toFloat() / KBW
        val v = NativeDefineSheet(app)
        v.setGeometry(KBW, KBH, scale)
        val minPx = 48f * app.resources.displayMetrics.density
        val rects = v.headerRectsForTest()
        for ((i, r) in rects.withIndex()) {
            assertTrue("control $i is ${r.height() * scale}px tall, under 48dp ($minPx px)", r.height() * scale >= minPx - 0.5f)
            assertTrue("control $i is ${r.width() * scale}px wide, under 48dp ($minPx px)", r.width() * scale >= minPx - 0.5f)
        }
        val track = v.segmentTrackForTest()
        assertEquals("Define and Similar share one track, split down the middle", track.centerX(), rects[0].right, 0.01f)
        assertEquals(track.centerX(), rects[1].left, 0.01f)
    }

    // ── sized to its content ────────────────────────────────────────────

    @Test
    fun `a short answer gets a short sheet, with the board under a scrim below it`() {
        val v = sheet()
        v.open("zzqxv")
        settle(v)
        frame(v)
        val bottom = v.sheetBottomForTest()
        assertTrue("one message and a hint need nowhere near the whole board: $bottom of $KBH", bottom < KBH * 0.5f)
        assertTrue("but it still reads as a sheet", bottom >= 380f)

        // "ennui" has one short sense (every common sense of "happy" no longer fits 1200du).
        v.open("ennui", NativeDefineSheet.Mode.DEFINE)
        settle(v)
        frame(v)
        assertTrue("an entry that fits sets the sheet's height", v.sheetBottomForTest() < KBH)
        assertEquals(150f + v.bodyHeightForTest(), v.sheetBottomForTest(), 0.5f)
    }

    @Test
    fun `a tap on the scrim closes the sheet, a tap on the sheet does not`() {
        val v = sheet()
        var closes = 0
        v.onClose = { closes++ }
        v.open("zzqxv")
        settle(v)
        frame(v)
        val bottom = v.sheetBottomForTest()
        tap(v, 800f, bottom - 40f)
        assertTrue("a tap inside the sheet keeps it open", v.isOpen)
        tap(v, 800f, (bottom + KBH) / 2f, t = 2_000L)
        assertFalse(v.isOpen)
        assertEquals(1, closes)
    }

    @Test
    fun `a long entry fills the board and scrolls`() {
        val v = NativeDefineSheet(RuntimeEnvironment.getApplication())
        v.setGeometry(KBW, 600, 1f)
        v.measure(View.MeasureSpec.makeMeasureSpec(KBW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, KBW, 600)
        v.open("run", NativeDefineSheet.Mode.DEFINE)
        settle(v)
        val bmp = Bitmap.createBitmap(KBW, 600, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        assertEquals(600f, v.sheetBottomForTest(), 0.01f)
        assertTrue(v.bodyHeightForTest() > 450f)
    }

    /** A sheet whose entry is taller than the board says so: a chevron in a strip of its own
     *  at the foot (the body ends above it, so the chevron never crosses a glyph), a short fade
     *  over the last visible lines and a thin thumb on the right; the chevron goes once the end
     *  has been scrolled to, and a sheet whose entry fits shows none of it. */
    @Test
    fun `a scrollable sheet shows a scroll hint in a strip of its own until the end, a short one shows none`() {
        val v = NativeDefineSheet(RuntimeEnvironment.getApplication())
        v.setGeometry(KBW, 700, 1f)
        v.measure(View.MeasureSpec.makeMeasureSpec(KBW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, KBW, 700)
        v.open("key", NativeDefineSheet.Mode.DEFINE)
        settle(v)
        fun shot(): Bitmap {
            val bmp = Bitmap.createBitmap(KBW, 700, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            return bmp
        }
        fun max3(c: Int) = maxOf(android.graphics.Color.red(c), android.graphics.Color.green(c), android.graphics.Color.blue(c))
        fun brightest(b: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): Int {
            var best = 0
            for (x in x0 until x1) for (y in y0 until y1) best = maxOf(best, max3(b.getPixel(x, y)))
            return best
        }
        /** The strip under the body: every pixel outside the chevron's box is the sheet's plain
         *  background, and inside the box nothing is brighter than the chevron's own stroke
         *  (white body text would be). Returns the brightest pixel inside the box. */
        fun assertStripHoldsOnlyTheChevron(b: Bitmap, label: String): Int {
            val strip0 = Math.ceil(v.viewportBottomForTest().toDouble()).toInt()
            val strip1 = v.sheetBottomForTest().toInt()
            assertTrue("$label: the strip exists (${v.viewportBottomForTest()} .. ${v.sheetBottomForTest()})", strip1 - strip0 >= 40)
            val box = v.chevronBoxForTest()
            val bg = b.getPixel(4, strip0 + 4)
            var inBox = 0
            for (y in strip0 until strip1) for (x in 0 until KBW) {
                val c = b.getPixel(x, y)
                if (x >= box.left && x < box.right && y >= box.top && y < box.bottom) { inBox = maxOf(inBox, max3(c)); continue }
                assertEquals("$label: body pixel in the chevron strip at ($x,$y)", bg, c)
            }
            assertTrue("$label: chevron box is inside the strip $box", box.top >= strip0 && box.bottom <= strip1)
            return inBox
        }

        val top = shot()
        assertTrue("the entry is taller than the sheet: ${v.maxScrollForTest()}", v.maxScrollForTest() > 100f)
        assertEquals("the body ends one strip above the sheet's foot", 700f - ScrollHint.GUTTER, v.viewportBottomForTest(), 0.01f)
        val chevron = assertStripHoldsOnlyTheChevron(top, "top")
        assertTrue("a chevron in the strip: $chevron", chevron > 120)
        assertTrue("... and never as bright as body text: $chevron", chevron < 200)
        val thumbTop = brightest(top, KBW - 18, 170, KBW - 10, 260)
        assertTrue("a scroll thumb near the top of the right edge: $thumbTop", thumbTop > 70)
        // the row of text just above the strip IS drawn (this is not an empty body)
        assertTrue("body text above the strip", brightest(top, 40, v.viewportBottomForTest().toInt() - 200, 900, v.viewportBottomForTest().toInt() - 50) > 200)

        // the strip stays free of text at every scroll offset, not just the first
        val max = v.maxScrollForTest()
        fun dragBy(dy: Float, t: Long) {
            v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 800f, 600f, 0))
            v.dispatchTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_MOVE, 800f, 600f - dy / 2, 0))
            v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_MOVE, 800f, 600f - dy, 0))
            v.dispatchTouchEvent(MotionEvent.obtain(t, t + 60, MotionEvent.ACTION_UP, 800f, 600f - dy, 0))
        }
        var t = 1_000L
        while (v.scrollForTest() < max - 90f) {
            dragBy(90f, t); t += 100
            if (v.scrollForTest() < max - 1f) assertStripHoldsOnlyTheChevron(shot(), "scroll ${v.scrollForTest()}")
        }

        // scroll to the end with a real drag
        repeat(20) { dragBy(350f, t); t += 100 }
        val end = shot()
        assertEquals("at the end of the scroll", v.maxScrollForTest(), v.scrollForTest(), 1f)
        val strip0 = v.viewportBottomForTest().toInt()
        val bg = end.getPixel(4, strip0 + 4)
        for (y in strip0 until 700) for (x in 0 until KBW) {
            assertEquals("no chevron at the end, the strip is plain at ($x,$y)", bg, end.getPixel(x, y))
        }
        val thumbEnd = brightest(end, KBW - 18, 700 - 140, KBW - 10, 700 - 70)
        assertTrue("the thumb sits at the bottom of the right edge: $thumbEnd", thumbEnd > 70)

        // a short entry has no hint at all and keeps the whole sheet for its body
        v.open("ennui", NativeDefineSheet.Mode.DEFINE)
        settle(v)
        shot()
        assertEquals(0f, v.maxScrollForTest(), 0.01f)
        assertEquals(v.sheetBottomForTest(), v.viewportBottomForTest(), 0.01f)
    }

    /** A word in the hint strip is not tappable and a drag that starts there still scrolls. */
    @Test
    fun `the hint strip is not part of the body`() {
        val v = NativeDefineSheet(RuntimeEnvironment.getApplication())
        v.setGeometry(KBW, 700, 1f)
        v.measure(View.MeasureSpec.makeMeasureSpec(KBW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, KBW, 700)
        v.open("key", NativeDefineSheet.Mode.SIMILAR)
        settle(v)
        v.draw(Canvas(Bitmap.createBitmap(KBW, 700, Bitmap.Config.ARGB_8888)))
        val taps = ArrayList<String>()
        v.onSynonymTap = { taps += it }
        val stripY = v.viewportBottomForTest() + 20f
        // a tap anywhere along the strip reaches no chip, however far scrolled
        for (x in 60..1500 step 60) {
            v.dispatchTouchEvent(MotionEvent.obtain(1L, 1L, MotionEvent.ACTION_DOWN, x.toFloat(), stripY, 0))
            v.dispatchTouchEvent(MotionEvent.obtain(1L, 30L, MotionEvent.ACTION_UP, x.toFloat(), stripY, 0))
        }
        assertTrue("taps in the hint strip: $taps", taps.isEmpty())
        // a drag that starts in the strip scrolls the body
        v.dispatchTouchEvent(MotionEvent.obtain(2L, 2L, MotionEvent.ACTION_DOWN, 700f, stripY, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(2L, 20L, MotionEvent.ACTION_MOVE, 700f, stripY - 120f, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(2L, 40L, MotionEvent.ACTION_UP, 700f, stripY - 120f, 0))
        assertTrue("scrolled: ${v.scrollForTest()}", v.scrollForTest() > 60f)
    }

    /** At phone density the Define/Similar/✕ touch boxes reach a little below
     *  the header line; a drag that starts there must still scroll the body
     *  and never flip the mode. */
    @Test
    @Config(qualifiers = "w405dp-h900dp-xxhdpi")
    fun `a drag that starts under a header control scrolls instead of switching mode`() {
        val app = RuntimeEnvironment.getApplication()
        val px = app.resources.displayMetrics.widthPixels
        val scale = px.toFloat() / KBW
        val kbh = 600
        val v = NativeDefineSheet(app)
        v.setGeometry(KBW, kbh, scale)
        val hPx = (kbh * scale).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, px, hPx)
        v.open("run", NativeDefineSheet.Mode.DEFINE)
        settle(v)
        val bmp = Bitmap.createBitmap(px, hPx, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        val similar = v.headerRectsForTest()[1]
        assertTrue("the Similar box reaches below the header line here", similar.bottom > 150f)
        val x = similar.centerX() * scale
        val y0 = (150f + (similar.bottom - 150f) / 2f) * scale
        v.dispatchTouchEvent(MotionEvent.obtain(1_000L, 1_000L, MotionEvent.ACTION_DOWN, x, y0, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(1_000L, 1_030L, MotionEvent.ACTION_MOVE, x, y0 - 60f, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(1_000L, 1_060L, MotionEvent.ACTION_MOVE, x, y0 - 120f, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(1_000L, 1_090L, MotionEvent.ACTION_UP, x, y0 - 120f, 0))
        assertEquals(NativeDefineSheet.Mode.DEFINE, v.currentMode())
        assertTrue("the body scrolled", v.scrollForTest() > 0f)

        // A plain tap in the same spot still switches.
        tap(v, x, y0, t = 2_000L)
        assertEquals(NativeDefineSheet.Mode.SIMILAR, v.currentMode())
    }

    // ── accessibility ───────────────────────────────────────────────────

    @Test
    fun `Define, Similar and Close are reachable with TalkBack`() {
        val v = sheet()
        v.open("happy", NativeDefineSheet.Mode.DEFINE)
        settle(v)
        val provider = v.accessibilityNodeProvider
        assertNotNull(provider)
        val names = (0..2).map { provider.createAccessibilityNodeInfo(it)!!.contentDescription.toString() }
        assertEquals(listOf("Define", "Similar words", "Close"), names)
        assertTrue(provider.createAccessibilityNodeInfo(0)!!.isSelected)
        assertTrue(provider.performAction(1, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(NativeDefineSheet.Mode.SIMILAR, v.currentMode())
        assertTrue(provider.createAccessibilityNodeInfo(1)!!.isSelected)

        val close = v.headerRectsForTest()[2]
        v.onHoverEvent(MotionEvent.obtain(1_000L, 1_000L, MotionEvent.ACTION_HOVER_ENTER, close.centerX(), close.centerY(), 0))
        assertEquals("explore-by-touch finds the ✕", 2, v.hoveredControlForTest())

        assertTrue(provider.performAction(2, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
        assertFalse(v.isOpen)
    }

    // ── the round-5 brief's own copy: header shows the word + an X ───────

    @Test
    fun `the header lays out Define, Similar and the X left-to-right without overlapping`() {
        val v = sheet()
        v.open("happy")
        val (def, sim, close) = Triple(v.headerRectsForTest()[0], v.headerRectsForTest()[1], v.headerRectsForTest()[2])
        assertTrue("Define sits left of Similar", def.right <= sim.left)
        assertTrue("Similar sits left of the X", sim.right <= close.left)
        assertTrue("the X stays inside the board", close.right <= KBW.toFloat())
        assertTrue("the word gets real room to its left", def.left > 200f)
    }
}
