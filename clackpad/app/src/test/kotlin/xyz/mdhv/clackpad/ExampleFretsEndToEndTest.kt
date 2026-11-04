package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.MotionEvent
import android.view.View
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * END TO END with the REAL `extensions/blackberry-style-frets` package: the built `.cpx` is installed through the store,
 * enabled, its options changed through [ExtensionStore.setConfig] (what its Settings page does), and the keyboard view
 * then reloads the surface via `applyPrefs`. The placed fret model must follow the options: count 1..5, placement
 * (above-next-letter vs even), gesture (tap vs flick-up) and keep-strip. This is the path
 * `FretSurface.reload -> SuggestionSurfaceSpec.resolved(config)`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExampleFretsEndToEndTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs: SharedPreferences get() = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
    private val repo = listOf(File("../../extensions"), File("../extensions"), File("extensions")).first { File(it, "index.json").isFile }
    private val id = "dev.asystemofcells.frets.bbstyle"
    private lateinit var store: ExtensionStore
    private var t = 5_000_000L

    private val six = listOf("that", "the", "this", "there", "then", "than")

    @Before fun setUp() {
        ExtensionRegistry.resetForTest()
        File(app.filesDir, "extensions").deleteRecursively()
        prefs.edit().clear().commit()
        store = ExtensionStore.forContext(app)
        val bytes = File(repo, "dist").listFiles()!!.first { it.name.startsWith("$id-") && it.name.endsWith(".cpx") }.readBytes()
        val pkg = (ExtensionPackageReader.read(bytes, BuildConfig.VERSION_CODE) as PackageResult.Ok).pkg
        check(store.install(pkg, ExtSource.CATALOG, "fan-made") is InstallOutcome.Installed)
        store.setEnabled(id, true)
    }
    @After fun tearDown() { ExtensionRegistry.resetForTest() }

    private fun opt(k: String, v: String) = check(store.setConfig(id, k, v)) { "$k=$v refused" }

    /** A fresh portrait board reading the registry as the keyboard process would after the Settings change. */
    private fun board(): Pair<NativeKeyboardView, FretSurfaceViewTest.Rec> {
        ExtensionRegistry.resetForTest()
        val v = NativeKeyboardView(app)
        v.applyPrefs(prefs)
        val rec = FretSurfaceViewTest.Rec(); v.listener = rec
        layout(v)
        v.setWordState("th", "th"); v.setSuggestions(six)
        return v to rec
    }

    private fun land(): NativeLandscapeKeyboardView {
        ExtensionRegistry.resetForTest()
        val v = NativeLandscapeKeyboardView(app)
        v.applyPrefs(prefs)
        v.listener = FretSurfaceViewTest.Rec()
        layout(v)
        v.setWordState("th", "th"); v.setSuggestions(six)
        return v
    }

    private fun layout(v: View) {
        val w = app.resources.displayMetrics.widthPixels
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    private fun tap(v: View, x: Float, y: Float) {
        t += 1000; val d = t
        v.dispatchTouchEvent(MotionEvent.obtain(d, d, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(d, d + 40, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun flick(v: View, x: Float, y: Float, dy: Float) {
        t += 1000; val d = t
        v.dispatchTouchEvent(MotionEvent.obtain(d, d, MotionEvent.ACTION_DOWN, x, y, 0))
        for (i in 1..4) v.dispatchTouchEvent(MotionEvent.obtain(d, d + 16L * i, MotionEvent.ACTION_MOVE, x, y + dy * i / 4f, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(d, d + 80, MotionEvent.ACTION_UP, x, y + dy, 0))
    }

    @Test fun `defaults - three words over the next letters, tap and flick, strip kept`() {
        val (v, rec) = board()
        val s = v.fretSurfaceForTest()
        assertTrue(s.active)
        assertEquals(listOf("that", "the", "this"), s.segs.map { it.word })
        assertEquals(1, s.segs[0].band); assertEquals(0, s.segs[1].band)            // a is on row 2 (fret 1), e on row 1 (fret 0)
        assertTrue(s.config!!.tapEnabled && s.config!!.flickEnabled)
        assertFalse(s.config!!.replaceStrip)
        val si = v.suggestionsForTest.indexOf("the")
        tap(v, v.designToViewXForTest(v.suggestionCenterXForTest(si)!!), v.designToViewYForTest(v.stripBandHForTest() / 2f))
        assertEquals("the strip still takes taps", listOf("the" to "th"), rec.picked)
    }

    @Test fun `count 1 to 5 sets how many words are placed`() {
        for (n in 1..5) {
            opt("count", n.toString())
            val segs = board().first.fretSurfaceForTest().segs
            assertEquals("count=$n", n, segs.size)
            assertEquals(six.take(n), segs.map { it.word })
        }
    }

    @Test fun `placement even moves the words off the next letters`() {
        val above = board().first.fretSurfaceForTest().segs.map { Triple(it.word, it.band, it.x) }
        opt("placement", "even")
        val s = board().first.fretSurfaceForTest()
        assertEquals("even", s.config!!.layout)
        val even = s.segs.map { Triple(it.word, it.band, it.x) }
        assertEquals(above.map { it.first }, even.map { it.first })
        assertNotEquals("placement changed where the words sit", above, even)
        // even spread: "that" would sit over A on fret 1; the widest free stretch puts it on fret 0 instead
        assertEquals(0, s.segs[0].band)
        opt("placement", "above-next-letter")
        assertEquals(above, board().first.fretSurfaceForTest().segs.map { Triple(it.word, it.band, it.x) })
    }

    @Test fun `gesture tap vs flick-up decides what starts an insert`() {
        opt("gesture", "tap")
        var (v, rec) = board()
        assertTrue(v.fretSurfaceForTest().config!!.tapEnabled); assertFalse(v.fretSurfaceForTest().config!!.flickEnabled)
        var p = v.fretPlatePxForTest(1)!!
        tap(v, p.centerX(), p.centerY())
        assertEquals(listOf("the" to "th"), rec.picked)

        opt("gesture", "flick-up")
        board().also { v = it.first; rec = it.second }
        assertFalse(v.fretSurfaceForTest().config!!.tapEnabled); assertTrue(v.fretSurfaceForTest().config!!.flickEnabled)
        p = v.fretPlatePxForTest(1)!!
        tap(v, p.centerX(), p.centerY())
        assertTrue("a plain tap on the plate does nothing", rec.picked.isEmpty())
        val bar = v.fretSurfaceForTest().layout.bands[v.fretSurfaceForTest().segs[1].band]
        val scale = v.scaleForTest()
        val x = p.centerX(); val y = v.designToViewYForTest(bar.y + bar.h + bar.belowH / 2f)
        flick(v, x, y, -(bar.belowH * scale * 0.9f).coerceAtLeast(app.resources.displayMetrics.density * 40f))
        assertEquals("flick up from the key under the word inserts it", listOf("the" to "th"), rec.picked)
    }

    @Test fun `keep the strip off hands the words to the frets alone`() {
        opt("keepStrip", "false")
        val (v, rec) = board()
        assertTrue(v.fretSurfaceForTest().config!!.replaceStrip)
        val si = v.suggestionsForTest.indexOf("the")
        tap(v, v.designToViewXForTest(v.suggestionCenterXForTest(si)!!), v.designToViewYForTest(v.stripBandHForTest() / 2f))
        assertTrue("the strip chips are gone", rec.picked.isEmpty())
        val p = v.fretPlatePxForTest(1)!!
        tap(v, p.centerX(), p.centerY())
        assertEquals(listOf("the" to "th"), rec.picked)
    }

    @Test fun `the Look option switches the surface between the raised plate and the classic text`() {
        assertEquals("plate", board().first.fretSurfaceForTest().config!!.look)             // the default keeps today's look
        opt("look", "text")
        val (v, rec) = board()
        val s = v.fretSurfaceForTest()
        assertTrue(s.config!!.textLook)
        assertEquals(listOf("that", "the", "this"), s.segs.map { it.word })
        assertTrue("landscape follows", land().fretSurfaceForTest().config!!.textLook)
        val p = v.fretPlatePxForTest(1)!!
        tap(v, p.centerX(), p.centerY())
        assertEquals("tapping a classic-text word inserts it", listOf("the" to "th"), rec.picked)
        opt("look", "plate")
        assertEquals("plate", board().first.fretSurfaceForTest().config!!.look)
        assertFalse("an unknown value is refused", store.setConfig(id, "look", "neon"))
    }

    @Test fun `font size and colour role reach the config and landscape follows its toggle`() {
        opt("fontSize", "16"); opt("colorRole", "accent")
        val c = board().first.fretSurfaceForTest().config!!
        assertEquals(16, c.fontSizeSp); assertEquals("accent", c.colorRole)
        opt("count", "4")
        assertEquals(4, land().fretSurfaceForTest().segs.size)
        opt("landscape", "false")
        assertFalse(land().fretSurfaceForTest().active)
        assertTrue("portrait is unaffected", board().first.fretSurfaceForTest().active)
    }
}
