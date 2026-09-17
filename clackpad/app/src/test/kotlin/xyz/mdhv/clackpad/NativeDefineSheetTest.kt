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
        assertTrue("expected 'felicitous' among the tappable synonyms, got $words", "felicitous" in words)
        assertFalse(
            "'unhappy' is an ANTONYM — tapping the opposite of what you meant is never the edit you wanted",
            "unhappy" in words,
        )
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
     * [NativeDefineSheet.synonymHitsForTest] is NOT the right signal here —
     * `drawBody` attaches a sense's `also`/`opposite` rows whenever that
     * sense HAS them, in BOTH modes (matching [ToolsTabDefine]'s own
     * `.cpdef-*` port, which the class doc promises to stay identical to);
     * DEFINE is the FULL entry (gloss + those rows), SIMILAR is the same
     * rows with the gloss PROSE dropped and gloss-free senses skipped. So
     * the one thing guaranteed to differ for any real entry is total drawn
     * height — DEFINE's extra gloss text always makes it the taller of the
     * two — which is exactly what [NativeDefineSheet.bodyHeightForTest]
     * exposes; a flip that only toggled a visual flag without redrawing the
     * body would leave that number frozen.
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
        assertTrue("DEFINE must still surface its 'also' synonyms, got $glossHits", "glad" in glossHits)

        v.setMode(NativeDefineSheet.Mode.SIMILAR)
        frame(v)
        val similarHeight = v.bodyHeightForTest()
        assertTrue(
            "SIMILAR drops the gloss prose DEFINE just drew — the body must actually shrink " +
                "(define=$defineHeight, similar=$similarHeight), not just flip a flag",
            similarHeight < defineHeight,
        )
        val similarHits = v.synonymHitsForTest().map { it.first }
        assertTrue("SIMILAR keeps the same tappable synonyms, got $similarHits", "glad" in similarHits)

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
