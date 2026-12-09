package xyz.mdhv.clackpad

import android.graphics.RectF
import android.inputmethodservice.InputMethodService
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 32: the Jot strip's Save / Discard / Keep typing / Undo / Done are real buttons ([JotStripMath]): at least 72 dp
 * wide, 14 dp type, 14 dp of padding, 10 dp apart, the Save one the accent button, as tall as the band allows (the
 * portrait results row is 34 dp, so the touch box grows to 44 dp into the air under it).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JotStripButtonsTest {

    @Before fun clean() {
        NoteStore.resetShared()
        java.io.File(RuntimeEnvironment.getApplication().filesDir, "notes").deleteRecursively()
    }
    @After fun after() { NoteStore.resetShared() }

    private val labels = listOf("Save ✓", "Discard ✕", "Keep typing", "Undo", "Done")

    // ── the pure rule ─────────────────────────────────────────────────────

    @Test fun `a button is at least 72 dp wide and 14 dp padded either side of its label`() {
        for (duPerDp in listOf(1f, 4.04f, 2.43f)) {
            val lay = JotStripMath.layout(labels, RectF(0f, 0f, 4000f, 400f * duPerDp), duPerDp) { it.length * 8f * duPerDp }
            for ((i, r) in lay.rects.withIndex()) {
                assertTrue("${labels[i]} is ${r.width() / duPerDp} dp wide", r.width() >= 72f * duPerDp - 0.01f)
                assertTrue("${labels[i]} keeps 14 dp of padding", r.width() >= labels[i].length * 8f * duPerDp + 2 * 14f * duPerDp - 0.01f)
            }
        }
    }

    @Test fun `a roomy band gets 48 dp buttons and a short one gets the whole band`() {
        val roomy = JotStripMath.layout(listOf("Save ✓"), RectF(0f, 0f, 1000f, 300f), 1f) { 40f }
        assertEquals(48f, roomy.rects[0].height(), 0.01f)
        assertEquals("centred in the band", 150f, roomy.rects[0].centerY(), 0.01f)
        val short = JotStripMath.layout(listOf("Save ✓"), RectF(0f, 100f, 1000f, 134f), 1f) { 40f }
        assertEquals("the whole 34 dp band", 34f, short.rects[0].height(), 0.01f)
        assertEquals(100f, short.rects[0].top, 0.01f)
    }

    @Test fun `neighbours are at least 8 dp apart and the type is 14 dp`() {
        val d = 4.04f
        val lay = JotStripMath.layout(labels, RectF(0f, 0f, 4000f, 140f), d) { 100f }
        for (i in 1 until lay.rects.size) assertTrue(lay.rects[i].left - lay.rects[i - 1].right >= 8f * d)
        assertEquals(14f * d, lay.fontDu, 0.001f)
        assertTrue("an edge of air before the first", lay.rects[0].left >= 8f * d - 0.01f)
    }

    @Test fun `the touch box reaches 44 dp, growing upward only`() {
        val d = 4f
        val r = RectF(10f, 100f, 400f, 100f + 34f * d)
        val hit = JotStripMath.hitBox(r, d)
        assertEquals(44f * d, hit.height(), 0.01f)
        assertEquals("the foot stays on the keys' edge", r.bottom, hit.bottom, 0.01f)
        val tall = RectF(0f, 0f, 300f, 48f * d)
        assertEquals("an already tall button is not touched", tall, JotStripMath.hitBox(tall, d))
    }

    @Test fun `a narrow band squeezes every button inside it`() {
        for (bandW in listOf(420f, 380f, 320f)) {
            val band = RectF(50f, 0f, 50f + bandW, 140f)
            val lay = JotStripMath.layout(labels, band, 1f) { it.length * 8f }
            for ((i, r) in lay.rects.withIndex()) {
                assertTrue("${labels[i]} left in $bandW", r.left >= band.left - 0.01f)
                assertTrue("${labels[i]} right ${r.right} in $bandW", r.right <= band.right + 0.01f)
                assertTrue("${labels[i]} stays 44 dp wide", r.width() >= 44f - 0.01f)
            }
        }
        val squeezed = JotStripMath.layout(labels, RectF(0f, 0f, 420f, 140f), 1f) { it.length * 8f }
        assertEquals("a mild squeeze keeps the 14 dp type", 14f, squeezed.fontDu, 0.001f)
        val tiny = JotStripMath.layout(labels, RectF(0f, 0f, 320f, 140f), 1f) { it.length * 8f }
        assertTrue("only a very narrow band shrinks the type", tiny.fontDu < 14f && tiny.fontDu >= 14f * 0.7f - 0.001f)
    }

    @Test fun `a wide band is laid out exactly as before`() {
        val d = 2f
        val lay = JotStripMath.layout(labels, RectF(10f, 0f, 4000f, 140f), d) { it.length * 8f * d }
        var x = 10f + 8f * d
        for ((i, r) in lay.rects.withIndex()) {
            val w = maxOf(72f * d, labels[i].length * 8f * d + 28f * d)
            assertEquals(x, r.left, 0.001f)
            assertEquals(x + w, r.right, 0.001f)
            x += w + 10f * d
        }
        assertEquals(14f * d, lay.fontDu, 0.001f)
        assertEquals(10f * d, lay.gapDu, 0.001f)
    }

    @Test fun `only Save is the primary button`() {
        assertTrue(JotStripMath.isPrimary("Save ✓"))
        for (l in listOf("Discard ✕", "Keep typing", "Undo", "Done")) assertTrue(l, !JotStripMath.isPrimary(l))
    }

    // ── the real board ────────────────────────────────────────────────────

    private fun attachField(f: DeviceParityHarness.Fixture, text: String) {
        val editText = EditText(f.service)
        editText.setText(text); editText.setSelection(text.length)
        val ic = requireNotNull(editText.onCreateInputConnection(EditorInfo().apply { packageName = "com.whatsapp" }))
        InputMethodService::class.java.getDeclaredField("mStartedInputConnection").also { it.isAccessible = true }.set(f.service, ic)
    }

    private fun typeIntoBand(f: DeviceParityHarness.Fixture, text: String) {
        val m = NativeKeyboardView::class.java.getDeclaredMethod("searchAppend", String::class.java).also { it.isAccessible = true }
        for (c in text) m.invoke(f.view, c.toString())
    }

    private fun tapAt(f: DeviceParityHarness.Fixture, xDu: Float, yDu: Float) {
        val scale = NativeKeyboardView::class.java.getDeclaredField("scale").also { it.isAccessible = true }.get(f.view) as Float
        val xo = NativeKeyboardView::class.java.getDeclaredField("xOffset").also { it.isAccessible = true }.get(f.view) as Float
        val t = android.os.SystemClock.uptimeMillis()
        f.view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, xDu * scale + xo, yDu * scale, 0))
        f.view.dispatchTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_UP, xDu * scale + xo, yDu * scale, 0))
    }

    private fun duPerDp(f: DeviceParityHarness.Fixture) = f.view.jotDuPerDpForTest()

    @Test fun `the typing band shows Save as a real accent button on the portrait board`() {
        val f = DeviceParityHarness.build()
        attachField(f, "host text stays put")
        DeviceParityHarness.call(f.service, "doStartQuickJot")
        typeIntoBand(f, "Idea: let the keyboard save a thought")
        val d = duPerDp(f)
        val rects = f.view.searchResultRectsForTest()
        assertEquals(listOf("Save ✓"), f.view.searchResults())
        assertTrue("Save is ${rects[0].width() / d} dp wide", rects[0].width() >= 72f * d - 0.5f)
        val band = f.view.searchResultsBandForTest()
        assertEquals("the whole 34 dp results row", band.height(), rects[0].height(), 0.5f)
        // a tap 5 dp above the drawn button (still inside the 44 dp touch box) presses it
        tapAt(f, rects[0].centerX(), rects[0].top - 5f * d)
        assertEquals("the buffer was saved as a note", 1, NoteStore.forContext(f.service).list().size)
    }

    @Test fun `the saved band's Undo and Done are at least 72 dp wide, 8 dp apart and tappable`() {
        val f = DeviceParityHarness.build()
        attachField(f, "host text stays put")
        DeviceParityHarness.call(f.service, "doStartQuickJot")
        typeIntoBand(f, "scooby")
        val d = duPerDp(f)
        tapAt(f, f.view.searchResultRectsForTest()[0].centerX(), f.view.searchResultRectsForTest()[0].centerY())
        assertEquals(listOf("Undo", "Done"), f.view.searchResults())
        val r = f.view.searchResultRectsForTest()
        for (x in r) assertTrue("${x.width() / d} dp wide", x.width() >= 72f * d - 0.5f)
        assertTrue("gap ${(r[1].left - r[0].right) / d} dp", r[1].left - r[0].right >= 8f * d - 0.01f)
        tapAt(f, r[0].centerX(), r[0].centerY())
        assertTrue("Undo deleted the note", NoteStore.forContext(f.service).list().isEmpty())
    }
}
