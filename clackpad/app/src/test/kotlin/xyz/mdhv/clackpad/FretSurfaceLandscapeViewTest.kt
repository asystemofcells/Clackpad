package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.MotionEvent
import android.view.View
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The `frets` surface on the LANDSCAPE board (two halves, a bar per half and row), at 896 dp xxhdpi. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FretSurfaceLandscapeViewTest {
    private lateinit var root: File
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val prefs: SharedPreferences get() = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
    private var t = 2_000_000L

    @Before fun setUp() { root = ExtTestKit.tmp(); prefs.edit().clear().commit(); ExtensionRegistry.resetForTest(); FretSuggestionModel.resetCountersForTest() }
    @After fun tearDown() { ExtensionRegistry.resetForTest(); root.deleteRecursively() }

    private fun board(seed: (SharedPreferences.Editor) -> Unit = {}): Pair<NativeLandscapeKeyboardView, FretSurfaceViewTest.Rec> {
        prefs.edit().clear().also(seed).commit()
        val v = NativeLandscapeKeyboardView(ctx)
        v.applyPrefs(prefs)
        val rec = FretSurfaceViewTest.Rec(); v.listener = rec
        val w = ctx.resources.displayMetrics.widthPixels
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v to rec
    }

    private fun offer(v: NativeLandscapeKeyboardView, vararg words: String, prefix: String = "th") {
        v.setWordState(prefix, prefix)
        v.setSuggestions(words.toList())
    }

    private fun tap(v: View, x: Float, y: Float) {
        t += 1000
        val d = t; t += 5
        v.dispatchTouchEvent(MotionEvent.obtain(d, d, MotionEvent.ACTION_DOWN, x, y, 0))
        t += 40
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

    @Test fun `no surface - nothing runs on the typing path`() {
        val (v, _) = board()
        offer(v, "that", "the", "this")
        repeat(300) { v.setSuggestions(listOf("that", "the", "this")) }
        assertFalse(v.fretSurfaceForTest().active); assertFalse(v.fretShownForTest())
        assertEquals(0, FretSuggestionModel.assignCalls)
    }

    @Test fun `words sit over the half and the row of the letter they lead to`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("maxCandidates", 5) }
        val (v, _) = board()
        offer(v, "that", "the", "this", "thy", "thus")
        assertTrue(v.fretShownForTest())
        val segs = v.fretSurfaceForTest().segs
        assertTrue(segs.isNotEmpty())
        for (i in segs.indices) {
            val s = segs[i]
            assertTrue("${s.word}: width >= 44dp", v.fretPlatePxForTest(i)!!.width() >= dp(44f) - 1)
            // the best word keeps the spot its letter names; later ones may slide to a free bar when that one is taken
            if (i > 0) continue
            val letter = FretSuggestionModel.nextLetter(s.word, 2)
            val key = v.letterKeyRectPxForTest(letter.uppercaseChar())!!
            val plate = v.fretPlatePxForTest(i)!!
            // the plate belongs to the same half as the key (left half < centre < right half)
            val mid = v.width / 2f
            assertEquals("${s.word}: same half as '$letter'", key.centerX() < mid, plate.centerX() < mid)
            assertTrue("${s.word}: plate $plate above key row $key band=${s.band}", plate.centerY() < key.centerY())
            assertTrue("${s.word}: width >= 44dp", plate.width() >= dp(44f) - 1)
        }
    }

    @Test fun `tap on a word inserts it like a strip tap and a key tap still types`() {
        FretFixture.enable(root)
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val rect = v.suggestionRectsPxForTest()[v.suggestionsForTest.indexOf("the")]
        tap(v, rect.centerX(), rect.centerY())
        val viaStrip = rec.picked.toList()
        rec.picked.clear()
        offer(v, "that", "the", "this")
        val i = v.fretSurfaceForTest().segs.indexOfFirst { it.word == "the" }
        val p = v.fretPlatePxForTest(i)!!
        tap(v, p.centerX(), p.centerY())
        assertEquals(viaStrip, rec.picked)
        assertEquals(listOf("the" to "th"), rec.picked)
        rec.chars.clear()
        for (c in listOf('A', 'S', 'Q', 'L')) {
            val k = v.letterKeyCenterPxForTest(c)!!
            tap(v, k.x, k.y)
        }
        assertEquals(listOf("a", "s", "q", "l"), rec.chars.map { it.lowercase() })
    }

    @Test fun `flick up from the key under a word inserts it`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("gesture", "flick-up") }
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val seg = v.fretSurfaceForTest().segs[0]
        val p = v.fretPlatePxForTest(0)!!
        flick(v, p.centerX(), p.bottom + dp(10f), -dp(34f))
        assertEquals(listOf(seg.word to "th"), rec.picked)
        assertTrue(rec.chars.isEmpty())
    }

    @Test fun `showOnLandscape false keeps the landscape board plain`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("showOnLandscape", false) }
        val (v, _) = board()
        offer(v, "that", "the")
        assertFalse(v.fretSurfaceForTest().active)
        assertFalse(v.fretShownForTest())
    }

    @Test fun `replaceStrip drops the strip words and keeps the frets`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("replaceStrip", true) }
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val rect = v.suggestionRectsPxForTest()[v.suggestionsForTest.indexOf("the")]
        tap(v, rect.centerX(), rect.centerY())
        assertTrue(rec.picked.isEmpty())
        val i = v.fretSurfaceForTest().segs.indexOfFirst { it.word == "the" }
        val p = v.fretPlatePxForTest(i)!!
        tap(v, p.centerX(), p.centerY())
        assertEquals(listOf("the" to "th"), rec.picked)
    }

    @Test fun `with the suggestion row off the strip words are gone and the frets still work`() {
        FretFixture.enable(root)
        val (v, rec) = board { it.putBoolean("sugg_row", false) }
        offer(v, "that", "the", "this")
        assertFalse("the strip is not shown", v.stripShownForTest())
        val rect = v.suggestionRectsPxForTest()[v.suggestionsForTest.indexOf("the")]
        tap(v, rect.centerX(), rect.centerY())
        assertTrue("a tap where the strip word was picks nothing", rec.picked.isEmpty())
        val i = v.fretSurfaceForTest().segs.indexOfFirst { it.word == "the" }
        val p = v.fretPlatePxForTest(i)!!
        tap(v, p.centerX(), p.centerY())
        assertEquals(listOf("the" to "th"), rec.picked)
    }

    @Test fun `with the suggestion row on the strip is shown and its words are tappable`() {
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        assertTrue(v.stripShownForTest())
        val rect = v.suggestionRectsPxForTest()[v.suggestionsForTest.indexOf("the")]
        tap(v, rect.centerX(), rect.centerY())
        assertEquals(listOf("the" to "th"), rec.picked)
    }

    @Test fun `privacy - an empty no-echo push removes every word`() {
        FretFixture.enable(root)
        val (v, rec) = board()
        offer(v, "that", "the")
        val p = v.fretPlatePxForTest(0)!!
        v.setSuggestions(emptyList(), echoTyped = false)
        assertFalse(v.fretShownForTest())
        tap(v, p.centerX(), p.centerY())
        assertTrue(rec.picked.isEmpty())
    }

    @Test fun `talkback gets a labelled node per word that clicks through`() {
        FretFixture.enable(root)
        val (v, rec) = board()
        offer(v, "that", "the", "this")
        val provider = v.accessibilityNodeProvider!!
        val ids = (0 until 400).filter { provider.createAccessibilityNodeInfo(it) != null }
        val fret = ids.map { it to provider.createAccessibilityNodeInfo(it)!! }.filter { it.second.contentDescription?.startsWith("Suggestion: ") == true }
        assertEquals(3, fret.size)
        assertTrue(provider.performAction(fret[0].first, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(1, rec.picked.size)
    }

    @Test fun `drawing across the landscape skins does not throw`() {
        FretFixture.enable(root) { FretFixture.surface(it).put("maxCandidates", 5) }
        for (style in listOf("soft", "candy", "jelly", "holo", "stone", "chalk", "slate", "katli")) {
            val (v, _) = board { it.putString("key_style", style) }
            offer(v, "that", "the", "this", "through", "thing")
            val bmp = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888)
            v.draw(android.graphics.Canvas(bmp))
        }
    }
}
