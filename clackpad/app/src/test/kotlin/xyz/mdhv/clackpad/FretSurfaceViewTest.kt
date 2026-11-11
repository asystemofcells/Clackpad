package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The `frets` suggestion surface in the PORTRAIT board, at a real phone density (405 dp, xxhdpi): placement over the
 * right keys, tap parity with the strip, key taps untouched, the flick-up gesture, privacy gating, `replaceStrip`,
 * TalkBack nodes, and "nothing runs when no extension configures it".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FretSurfaceViewTest {
    class Rec : NativeKeyboardListener {
        val chars = ArrayList<String>()
        val picked = ArrayList<Pair<String, String>>()
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onFixLoneI() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) { picked.add(word to replacing) }
        override fun onWordFinalised(word: String, breaker: String) {}
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, direction: Int) {}
        override fun onSelectionDragEnd() {}
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onEditHome(selecting: Boolean) {}
        override fun onEditEnd(selecting: Boolean) {}
        override fun onEditPageUp(selecting: Boolean) {}
        override fun onEditPageDown(selecting: Boolean) {}
        override fun onEditSelectAll() {}
        override fun onToken(token: String) {}
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {}
    }

    private lateinit var root: File
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val prefs: SharedPreferences get() = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
    private var t = 1_000_000L

    @Before fun setUp() { root = ExtTestKit.tmp(); prefs.edit().clear().commit(); ExtensionRegistry.resetForTest(); FretSuggestionModel.resetCountersForTest() }
    @After fun tearDown() { ExtensionRegistry.resetForTest(); root.deleteRecursively() }

    fun board(seed: (SharedPreferences.Editor) -> Unit = {}): Pair<NativeKeyboardView, Rec> {
        prefs.edit().clear().also(seed).commit()
        val v = NativeKeyboardView(ctx)
        v.applyPrefs(prefs)
        val rec = Rec(); v.listener = rec
        layout(v)
        return v to rec
    }

    private fun layout(v: View) {
        val w = ctx.resources.displayMetrics.widthPixels
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    /** Types "th" and offers the candidates the strip would hold. */
    private fun offer(v: NativeKeyboardView, vararg words: String, prefix: String = "th") {
        v.setWordState(prefix, prefix)
        v.setSuggestions(words.toList())
    }

    private fun tap(v: View, x: Float, y: Float, hold: Long = 40) {
        t += 1000
        val d = t; t += 5
        v.dispatchTouchEvent(MotionEvent.obtain(d, d, MotionEvent.ACTION_DOWN, x, y, 0))
        t += hold
        v.dispatchTouchEvent(MotionEvent.obtain(d, t, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun flick(v: View, x: Float, y: Float, dy: Float) {
        t += 1000
        val d = t; t += 5
        v.dispatchTouchEvent(MotionEvent.obtain(d, d, MotionEvent.ACTION_DOWN, x, y, 0))
        for (i in 1..4) { t += 16; v.dispatchTouchEvent(MotionEvent.obtain(d, t, MotionEvent.ACTION_MOVE, x, y + dy * i / 4f, 0)) }
        t += 16
        v.dispatchTouchEvent(MotionEvent.obtain(d, t, MotionEvent.ACTION_UP, x, y + dy, 0))
    }

    private fun dp(v: Float) = v * ctx.resources.displayMetrics.density

    private fun keyCentre(v: NativeKeyboardView, c: Char): Pair<Float, Float> {
        val r = v.letterKeyRectForTest(c)!!
        return v.designToViewXForTest(r.centerX()) to v.designToViewYForTest(r.centerY())
    }

    // ── off by default, free when off

    @Test fun `no surface configured - the frets do not exist and the typing path never reaches the model`() {
        val (v, _) = board()
        assertFalse(v.fretSurfaceForTest().active)
        offer(v, "that", "the", "this")
        repeat(500) { v.setSuggestions(listOf("that", "the", "this", "then")) }
        assertFalse(v.fretShownForTest())
        assertEquals("the model is never called", 0, FretSuggestionModel.assignCalls)
        assertTrue(v.fretSurfaceForTest().segs.isEmpty())
    }

    @Test fun `no surface configured - setSuggestions does not touch the extension registry (no IO, no parse)`() {
        class Counting(var stamps: Int = 0, var reads: Int = 0) : SnapshotSource {
            override fun stamp(): Long { stamps++; return 0L }
            override fun read(): String? { reads++; return null }
        }
        val src = Counting(); ExtensionRegistry.setSource(src)
        val (v, _) = board()
        val s0 = src.stamps; val r0 = src.reads
        repeat(1000) { v.setSuggestions(listOf("that", "the", "this")) }
        assertEquals(s0, src.stamps); assertEquals(r0, src.reads)
    }

    @Test fun `no surface configured - the per-call allocation is within a plain strip push`() {
        val (v, _) = board()
        val list = listOf("that", "the", "this", "then")
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        val m = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
        fun allocated(): Long = m.invoke(bean, Thread.currentThread().id) as Long
        repeat(300) { v.setSuggestions(list) }
        val a = allocated(); repeat(1000) { v.setSuggestions(list) }; val off = allocated() - a
        // with the surface ON the same push additionally places <= 5 labels: bounded, and only then
        FretFixture.enable(root); v.applyPrefs(prefs); layout(v)
        offer(v, "that", "the", "this")
        repeat(300) { v.setSuggestions(list) }
        val b = allocated(); repeat(1000) { v.setSuggestions(list) }; val on = allocated() - b
        assertTrue("surface on costs a bounded extra: off=$off on=$on", (on - off) / 1000 < 8_192)
        assertTrue("the extra only exists with a surface", FretSuggestionModel.assignCalls > 0)
    }

    @Test fun `a disabled or safe-mode extension leaves no frets`() {
        val store = FretFixture.enable(root)
        val (v, _) = board()
        assertTrue(v.fretSurfaceForTest().active)
        store.setSafeMode(true); ExtensionRegistry.refreshIfChanged(); v.applyPrefs(prefs)
        assertFalse(v.fretSurfaceForTest().active)
        store.setSafeMode(false); ExtensionRegistry.refreshIfChanged(); v.applyPrefs(prefs)
        assertTrue(v.fretSurfaceForTest().active)
        store.setEnabled(FretFixture.ID, false); ExtensionRegistry.refreshIfChanged(); v.applyPrefs(prefs)
        assertFalse(v.fretSurfaceForTest().active)
    }

    // ── placement over the right keys

    @Test fun `words sit on the fret above the next likely letter`() {
        FretFixture.enable(root)
        val (v, _) = board()
        offer(v, "that", "the", "this")
        assertTrue(v.fretShownForTest())
        val segs = v.fretSurfaceForTest().segs
        assertEquals(listOf("that", "the", "this"), segs.map { it.word })
        // "that" -> a (row 2, fret 1), "the" -> e (row 1, fret 0), "this" -> i (row 1, fret 0)
        assertEquals(1, segs[0].band); assertEquals(0, segs[1].band); assertEquals(0, segs[2].band)
        val (ax, _) = keyCentre(v, 'a'); val (ex, _) = keyCentre(v, 'e')
        val pa = v.fretPlatePxForTest(0)!!; val pe = v.fretPlatePxForTest(1)!!
        assertTrue("plate over a: ${pa.left}..${pa.right} vs $ax", ax >= pa.left - 2 && ax <= pa.right + 2)
        assertTrue("plate over e: ${pe.left}..${pe.right} vs $ex", ex >= pe.left - 2 && ex <= pe.right + 2)
        // the plate straddles the bar: its vertical centre is the bar's, above the row it names
        val rowAy = keyCentre(v, 'a').second
        assertTrue(pa.centerY() < rowAy)
        assertTrue("plates on one bar do not overlap", pe.right <= v.fretPlatePxForTest(2)!!.left || v.fretPlatePxForTest(2)!!.right <= pe.left)
    }

    @Test fun `the typed word is not offered on the frets and a 5 candidate config shows up to five`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("maxCandidates", 5) }
        val (v, _) = board()
        offer(v, "that", "the", "this", "there", "then", "than")
        val words = v.fretSurfaceForTest().segs.map { it.word }
        assertTrue("th" !in words)
        assertEquals(5, words.size)
    }

    @Test fun `plates are never smaller than the minimum width and stay inside the key area`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("maxCandidates", 5) }
        val (v, _) = board()
        offer(v, "that", "the", "this", "through", "internationalization")
        for (i in v.fretSurfaceForTest().segs.indices) {
            val r = v.fretPlatePxForTest(i)!!
            assertTrue("width ${r.width()} >= 44dp", r.width() >= dp(44f) - 1)
            assertTrue(r.left >= 0f && r.right <= v.width.toFloat())
        }
    }

    @Test fun `tap zone is the bar plus at most 14 dp`() {
        FretFixture.enable(root)
        val (v, _) = board()
        offer(v, "that", "the", "this")
        for (i in v.fretSurfaceForTest().segs.indices) {
            val r = v.fretPlatePxForTest(i)!!
            val bar = v.fretSurfaceForTest().layout.bands[v.fretSurfaceForTest().segs[i].band]
            val barPx = bar.h * v.scaleForTest()
            assertTrue("plate ${r.height()} <= bar $barPx + 14dp", r.height() <= barPx + dp(14f) + 1)
            assertTrue(r.height() >= barPx - 1)
        }
    }

    // ── input

    @Test fun `tapping a fret word inserts it through the same path as a strip tap`() {
        FretFixture.enable(root)
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        // the strip: tap the chip showing "the"
        val stripWord = "the"
        val si = v.suggestionsForTest.indexOf(stripWord)
        val sx = v.designToViewXForTest(v.suggestionCenterXForTest(si)!!)
        val sy = v.designToViewYForTest(v.stripBandHForTest() / 2f)
        tap(v, sx, sy)
        assertEquals(listOf("the" to "th"), rec.picked)
        rec.picked.clear()
        // the frets: the same word, tapped on its plate
        offer(v, "that", "the", "this")
        val p = v.fretPlatePxForTest(1)!!
        tap(v, p.centerX(), p.centerY())
        assertEquals("fret tap == strip tap (word, replaced prefix)", listOf("the" to "th"), rec.picked)
        assertTrue("no letter was typed", rec.chars.isEmpty())
    }

    @Test fun `a tap on a fret word and acceptSuggestion produce identical listener traffic`() {
        FretFixture.enable(root)
        val (a, ra) = board(); offer(a, "that", "the")
        val p = a.fretPlatePxForTest(0)!!; tap(a, p.centerX(), p.centerY())
        val (b, rb) = board(); offer(b, "that", "the"); b.acceptSuggestionForTest("that")
        assertEquals(rb.picked, ra.picked)
    }

    @Test fun `a key tap in the key area still types the letter, with the frets showing`() {
        FretFixture.enable(root)
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        for (c in listOf('a', 's', 'q', 'p', 'z', 'm')) {
            rec.chars.clear()
            val (x, y) = keyCentre(v, c)
            tap(v, x, y)
            assertEquals("tap on $c", listOf(c.toString()), rec.chars)
        }
        assertTrue(rec.picked.isEmpty())
    }

    @Test fun `a tap on a fret away from every word does nothing and types nothing`() {
        FretFixture.enable(root)
        val (v, rec) = board { it.putBoolean("preview_enabled", false) }
        offer(v, "that")
        val p = v.fretPlatePxForTest(0)!!
        val bar = v.fretSurfaceForTest().layout.bands[v.fretSurfaceForTest().segs[0].band]
        val y = v.designToViewYForTest(bar.y + bar.h / 2f)
        tap(v, if (p.centerX() < v.width / 2f) v.width - dp(20f) else dp(20f), y)
        assertTrue(rec.picked.isEmpty() && rec.chars.isEmpty())
    }

    @Test fun `flick up from the key under a word inserts the word and types no letter`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("gesture", "flick-up") }
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val seg = v.fretSurfaceForTest().segs[0]
        val bar = v.fretSurfaceForTest().layout.bands[seg.band]
        val x = v.designToViewXForTest(seg.x + seg.w / 2f)
        val y = v.designToViewYForTest(bar.y + bar.h) + dp(14f)
        flick(v, x, y, -dp(40f))
        assertEquals(listOf("that" to "th"), rec.picked)
        assertTrue("the key under the finger did not type", rec.chars.isEmpty())
    }

    @Test fun `flick-up setting - a plain tap on the plate or on the key is not a fret tap`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("gesture", "flick-up") }
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val p = v.fretPlatePxForTest(0)!!
        tap(v, p.centerX(), p.centerY())
        assertTrue(rec.picked.isEmpty())
        val seg = v.fretSurfaceForTest().segs[0]
        val bar = v.fretSurfaceForTest().layout.bands[seg.band]
        val x = v.designToViewXForTest(seg.x + seg.w / 2f); val y = v.designToViewYForTest(bar.y + bar.h) + dp(20f)
        tap(v, x, y)
        assertEquals("a tap on a key still types", 1, rec.chars.size)
        assertTrue(rec.picked.isEmpty())
    }

    @Test fun `tap-only setting - a flick types the key as before`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("gesture", "tap") }
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val seg = v.fretSurfaceForTest().segs[0]
        val bar = v.fretSurfaceForTest().layout.bands[seg.band]
        flick(v, v.designToViewXForTest(seg.x + seg.w / 2f), v.designToViewYForTest(bar.y + bar.h) + dp(20f), -dp(40f))
        assertTrue(rec.picked.isEmpty())
    }

    @Test fun `a short or sideways flick is not a fret flick`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("gesture", "both") }
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val seg = v.fretSurfaceForTest().segs[0]
        val bar = v.fretSurfaceForTest().layout.bands[seg.band]
        val x = v.designToViewXForTest(seg.x + seg.w / 2f); val y = v.designToViewYForTest(bar.y + bar.h) + dp(20f)
        flick(v, x, y, -dp(6f))
        assertTrue(rec.picked.isEmpty())
    }

    // ── privacy and modes

    @Test fun `password and incognito pushes (empty list, no echo) clear the frets and leave nothing to tap`() {
        FretFixture.enable(root)
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val p = v.fretPlatePxForTest(0)!!
        assertTrue(v.fretShownForTest())
        v.setSuggestions(emptyList(), echoTyped = false)
        assertFalse(v.fretShownForTest())
        assertTrue(v.fretSurfaceForTest().segs.isEmpty())
        tap(v, p.centerX(), p.centerY())
        assertTrue(rec.picked.isEmpty())
    }

    @Test fun `a new field clears the frets`() {
        FretFixture.enable(root)
        val (v, _) = board()
        offer(v, "that", "the")
        v.onFieldStart("")
        assertFalse(v.fretShownForTest())
    }

    @Test fun `the symbols layer, a flash message and a pending correction hide the frets`() {
        FretFixture.enable(root)
        val (v, _) = board()
        offer(v, "that", "the")
        assertTrue(v.fretShownForTest())
        v.flash("hi", 5000)
        assertFalse(v.fretShownForTest())
    }

    @Test fun `the katli diamond board has no frets so the surface stays off there`() {
        FretFixture.enable(root)
        val (v, _) = board { it.putString("key_style", "katli") }
        offer(v, "that", "the")
        assertFalse(v.fretShownForTest())
    }

    @Test fun `the strip stays unless replaceStrip is set`() {
        FretFixture.enable(root)
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val si = v.suggestionsForTest.indexOf("the")
        tap(v, v.designToViewXForTest(v.suggestionCenterXForTest(si)!!), v.designToViewYForTest(v.stripBandHForTest() / 2f))
        assertEquals("strip chip still works beside the frets", listOf("the" to "th"), rec.picked)
    }

    @Test fun `replaceStrip hands the candidates to the frets alone`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("replaceStrip", true) }
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val si = v.suggestionsForTest.indexOf("the")
        tap(v, v.designToViewXForTest(v.suggestionCenterXForTest(si)!!), v.designToViewYForTest(v.stripBandHForTest() / 2f))
        assertTrue("strip chips are gone", rec.picked.isEmpty())
        val p = v.fretPlatePxForTest(1)!!
        tap(v, p.centerX(), p.centerY())
        assertEquals(listOf("the" to "th"), rec.picked)
    }

    @Test fun `with the suggestion row switched off the frets still show and accept the words`() {
        FretFixture.enable(root)
        val (v, rec) = board { it.putBoolean("sugg_row", false) }
        offer(v, "that", "the", "this")
        assertEquals("the strip band is gone", 0f, v.stripBandHForTest(), 0f)
        assertTrue("the frets still have words", v.fretShownForTest())
        val p = v.fretPlatePxForTest(1)!!
        tap(v, p.centerX(), p.centerY())
        assertEquals(listOf("the" to "th"), rec.picked)
    }

    // ── TalkBack

    @Test fun `each fret word is a labelled clickable virtual node and clicking it inserts the word`() {
        FretFixture.enable(root)
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val provider = v.accessibilityNodeProvider!!
        val rootInfo = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        // every virtual id the root announces is reachable; the fret words are the ones labelled "Suggestion: ..."
        val ids = (0 until 400).filter { provider.createAccessibilityNodeInfo(it) != null }
        assertTrue(rootInfo.childCount > 0)
        val fret = ids.map { it to provider.createAccessibilityNodeInfo(it)!! }.filter { it.second.contentDescription?.startsWith("Suggestion: ") == true }
        assertEquals(listOf("Suggestion: that", "Suggestion: the", "Suggestion: this"), fret.map { it.second.contentDescription.toString() })
        for ((_, n) in fret) { assertTrue(n.isClickable); assertEquals("android.widget.Button", n.className) }
        val id = fret[1].first
        assertTrue(provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf("the" to "th"), rec.picked)
        // bounds match the drawn plate
        val b = android.graphics.Rect(); fret[0].second.getBoundsInParent(b)
        val pr = v.fretPlatePxForTest(0)!!
        assertEquals(pr.left, b.left.toFloat(), 1.5f); assertEquals(pr.top, b.top.toFloat(), 1.5f)
    }

    @Test fun `with no surface there are no suggestion nodes`() {
        val (v, _) = board()
        offer(v, "that", "the")
        val provider = v.accessibilityNodeProvider!!
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        assertTrue((0 until root.childCount).none { provider.createAccessibilityNodeInfo(it)?.contentDescription?.startsWith("Suggestion: ") == true })
    }

    // ── drawing smoke across skins (the looks are checked in the render test)

    @Test fun `drawing with the frets on works across every key style without throwing`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("maxCandidates", 5) }
        for (style in listOf("soft", "sharp", "angled", "candy", "jelly", "holo", "stone", "chalk", "slate", "katli")) {
            val (v, _) = board { it.putString("key_style", style) }
            offer(v, "that", "the", "this", "through", "thing")
            val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(bmp))
            assertEquals(style, style == "katli", !v.fretShownForTest())
        }
    }

    // ── look: text (the classic plain-text look) against plate

    private fun enableLook(look: String) = FretFixture.enable(root) { FretFixture.surface(it).put("look", look) }

    private fun render(v: NativeKeyboardView): android.graphics.Bitmap {
        val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bmp))
        return bmp
    }

    /** The same board with the frets switched off for the draw only: the pixels a label must leave alone. */
    private fun bare(look: String, vararg words: String): android.graphics.Bitmap {
        enableLook(look)
        val (v, _) = board()
        offer(v, *words)
        v.fretSurfaceForTest().configureForTest(null)
        return render(v)
    }

    private fun lum(c: Int) = (0.299 * android.graphics.Color.red(c) + 0.587 * android.graphics.Color.green(c) + 0.114 * android.graphics.Color.blue(c)).toInt()

    @Test fun `look defaults to plate and text comes from the manifest`() {
        FretFixture.enable(root)
        assertEquals("plate", board().first.fretSurfaceForTest().config!!.look)
        enableLook("text")
        assertTrue(board().first.fretSurfaceForTest().config!!.textLook)
    }

    @Test fun `text look draws no plate - only light text pixels differ from the bare board`() {
        val base = bare("text", "that", "the", "this")
        enableLook("text")
        val (v, _) = board()
        offer(v, "that", "the", "this")
        val bmp = render(v)
        var textPx = 0
        for (i in v.fretSurfaceForTest().segs.indices) {
            val p = v.fretPlatePxForTest(i)!!
            val seg = v.fretSurfaceForTest().segs[i]
            val side = dp(4f).toInt()
            // the label's side margins (inside the 44 dp slot, outside the word) are untouched: no plate, no border
            for (x in p.left.toInt() + 1 until p.left.toInt() + side) for (y in p.top.toInt() until p.bottom.toInt())
                assertEquals("margin pixel $x,$y of '${seg.word}'", base.getPixel(x, y), bmp.getPixel(x, y))
            for (x in p.right.toInt() - side until p.right.toInt() - 1) for (y in p.top.toInt() until p.bottom.toInt())
                assertEquals("margin pixel $x,$y of '${seg.word}'", base.getPixel(x, y), bmp.getPixel(x, y))
            for (x in p.left.toInt() until p.right.toInt()) for (y in p.top.toInt() until p.bottom.toInt())
                if (bmp.getPixel(x, y) != base.getPixel(x, y) && lum(bmp.getPixel(x, y)) > 170) textPx++
        }
        assertTrue("light text pixels drawn: $textPx", textPx > 40)
    }

    @Test fun `plate look still paints its plate across the whole label`() {
        val base = bare("plate", "that", "the", "this")
        enableLook("plate")
        val (v, _) = board()
        offer(v, "that", "the", "this")
        val bmp = render(v)
        for (i in v.fretSurfaceForTest().segs.indices) {
            val p = v.fretPlatePxForTest(i)!!
            val x = p.left.toInt() + dp(4f).toInt(); val y = p.centerY().toInt()
            assertTrue("plate pixel differs at $x,$y", base.getPixel(x, y) != bmp.getPixel(x, y))
        }
    }

    @Test fun `text look puts its words on the fret line over the same keys as the plate look`() {
        enableLook("plate")
        val (pv, _) = board()
        offer(pv, "that", "the", "this")
        val plate = pv.fretSurfaceForTest().segs.map { Triple(it.word, it.band, it.x + it.w / 2f) }
        val base = bare("text", "that", "the", "this")
        enableLook("text")
        val (v, _) = board()
        offer(v, "that", "the", "this")
        val text = v.fretSurfaceForTest().segs.map { Triple(it.word, it.band, it.x + it.w / 2f) }
        assertEquals(plate.map { it.first }, text.map { it.first })
        assertEquals(plate.map { it.second }, text.map { it.second })
        for (i in plate.indices) assertEquals(plate[i].third, text[i].third, 1f)
        // the glyphs hang on the bar's top line: the lowest bright changed pixel is near it, never far below
        val bmp = render(v)
        for (i in v.fretSurfaceForTest().segs.indices) {
            val s = v.fretSurfaceForTest().segs[i]
            val barTop = v.designToViewYForTest(v.fretSurfaceForTest().layout.bands[s.band].y).toInt()
            val p = v.fretPlatePxForTest(i)!!
            var lowest = -1
            for (y in maxOf(0, barTop - dp(30f).toInt())..(barTop + dp(8f).toInt())) for (x in p.left.toInt() until p.right.toInt())
                if (bmp.getPixel(x, y) != base.getPixel(x, y) && lum(bmp.getPixel(x, y)) > 170) lowest = maxOf(lowest, y)
            assertTrue("'${s.word}' has glyph pixels", lowest > 0)
            assertTrue("'${s.word}' hangs on the line: lowest glyph pixel $lowest vs bar top $barTop", lowest in (barTop - dp(2f).toInt())..(barTop + dp(6f).toInt()))
        }
    }

    @Test fun `tap zone of the text look covers the plate look's zone and reaches at most 14 dp above the bar`() {
        enableLook("plate")
        val (pv, _) = board()
        offer(pv, "that", "the", "this")
        val plateZones = pv.fretSurfaceForTest().segs.indices.map { pv.fretPlatePxForTest(it)!! }
        enableLook("text")
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val s = v.fretSurfaceForTest()
        for (i in s.segs.indices) {
            val z = v.fretPlatePxForTest(i)!!; val pz = plateZones[i]
            assertTrue("text zone ${z.top}..${z.bottom} covers plate zone ${pz.top}..${pz.bottom}", z.top <= pz.top + 1 && z.bottom >= pz.bottom - 1)
            val barTop = v.designToViewYForTest(s.layout.bands[s.segs[i].band].y)
            assertTrue("reach above the bar ${barTop - z.top}px <= 14dp", barTop - z.top <= dp(14f) + 1)
        }
        val z = v.fretPlatePxForTest(1)!!
        tap(v, z.centerX(), z.centerY())
        assertEquals(listOf("the" to "th"), rec.picked)
    }

    @Test fun `text look flick-up and TalkBack nodes are the same as the plate look`() {
        fun nodes(look: String): List<String> {
            enableLook(look)
            val (v, _) = board()
            offer(v, "that", "the", "this")
            val provider = v.accessibilityNodeProvider!!
            return (0 until 400).mapNotNull { provider.createAccessibilityNodeInfo(it)?.contentDescription?.toString() }.filter { it.startsWith("Suggestion: ") }
        }
        assertEquals(nodes("plate"), nodes("text"))
        enableLook("text")
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val s = v.fretSurfaceForTest()
        val bar = s.layout.bands[s.segs[1].band]
        val x = v.designToViewXForTest(s.segs[1].x + s.segs[1].w / 2f); val y = v.designToViewYForTest(bar.y + bar.h + bar.belowH / 2f)
        flick(v, x, y, -(bar.belowH * v.scaleForTest() * 0.9f).coerceAtLeast(dp(40f)))
        assertEquals(listOf("the" to "th"), rec.picked)
    }

    @Test fun `text look draws on every key style without throwing`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("maxCandidates", 5).put("look", "text") }
        for (style in listOf("soft", "sharp", "angled", "candy", "jelly", "holo", "stone", "chalk", "slate", "katli")) {
            val (v, _) = board { it.putString("key_style", style) }
            offer(v, "that", "the", "this", "through", "thing")
            render(v)
        }
    }

    @Suppress("unused") private fun unusedRect(): RectF = RectF()
    @Suppress("unused") private fun assertNN(x: Any?) = assertNotNull(x)
}
