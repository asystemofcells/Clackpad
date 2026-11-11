package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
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
import xyz.mdhv.clackpad.PortraitKeyPlan.Kind

/**
 * Round 22 / item C, the saved side: punctuation keys as Custom Grid cells (the pref round trip, the WebView
 * and landscape hand-offs, the board typing them), and the geometry the user tapped Custom from
 * (`layout_geometry_before_custom`: the editor's starter and the board both follow it).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KbConfigCustomGridPunctuationTest {

    private fun newPrefs(): SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("kbconfig_gridpunc_test_prefs", Context.MODE_PRIVATE)
            .also { it.edit().clear().commit() }

    /** The 26 letters, bksp/enter/space, a shift, and all ten punctuation keys in three extra columns. */
    private val everything = listOf(
        "Q|W|E|R|T|Y|U|I|O|P|comma|period|question",
        "A|S|D|F|G|H|J|K|L|bksp|exclaim|apostrophe|colon",
        "Z|X|C|V|space|space|B|N|M|enter|semicolon|hyphen|at",
    ).let { it + "shift|hash" }

    private fun json(rows: List<String>) = org.json.JSONArray(rows as List<Any>).toString()

    // ── the saved grid ─────────────────────────────────────────────────────────────────────

    @Test
    fun `every punctuation token survives the custom_grid pref round trip`() {
        val p = newPrefs()
        p.edit().putString("custom_grid", json(everything)).commit()
        assertEquals(everything, KbConfig.customGridRows(p))
        val cells = KbConfig.customGridRows(p).flatMap { KbConfig.customGridCells(it) }
        for (t in KbConfig.CUSTOM_GRID_PUNC_TOKENS.keys) assertTrue("$t survived", t in cells)
        for (t in KbConfig.CUSTOM_GRID_TOKENS) assertTrue("$t survived", t in cells)
    }

    @Test
    fun `the WebView engine gets the letters only - punctuation cells become blanks and the grid stays valid`() {
        val p = newPrefs()
        p.edit().putString("custom_grid", json(everything)).commit()
        val web = org.json.JSONArray(KbConfig.customGridJson(p)).let { a -> (0 until a.length()).map { a.getString(it) } }
        assertTrue(web.none { '|' in it })
        assertEquals(26, web.joinToString("").count { it in 'A'..'Z' })
        assertTrue(KbConfig.validateCustomGrid(web).first)
        // and landscape flattens to the same 10/9/7 letters
        assertEquals(listOf(10, 9, 7), KbConfig.flattenCustomGridForLandscape(KbConfig.customGridRows(p))!!.map { it.size })
    }

    @Test
    fun `a grid with a misspelt punctuation word is rejected whole, like any invalid cell`() {
        val p = newPrefs()
        p.edit().putString("custom_grid", json(everything.toMutableList().also { it[0] = it[0].replace("comma", "commma") })).commit()
        assertEquals(emptyList<String>(), KbConfig.customGridRows(p))
    }

    // ── the geometry the user came from ────────────────────────────────────────────────────

    @Test
    fun `geometryBeforeCustom only ever reports a real geometry`() {
        val p = newPrefs()
        assertNull(KbConfig.geometryBeforeCustom(p))
        p.edit().putString("layout_geometry_before_custom", "ortho").commit()
        assertEquals("ortho", KbConfig.geometryBeforeCustom(p))
        p.edit().putString("layout_geometry_before_custom", "custom").commit()
        assertNull("custom is not somewhere you came FROM", KbConfig.geometryBeforeCustom(p))
        p.edit().putString("layout_geometry_before_custom", "zigzag").commit()
        assertNull(KbConfig.geometryBeforeCustom(p))
    }

    @Test
    fun `an ex-Ortho user's starter is the ortho arrangement even though layout_geometry already says custom`() {
        val p = newPrefs()
        p.edit().putString("layout_geometry", "custom").commit()
        assertEquals("Z|X|C|V|space|space|B|N|M|enter", KbConfig.defaultCustomGrid(p)[2])         // unknown: staggered, as before
        p.edit().putString("layout_geometry_before_custom", "staggered").commit()
        assertEquals("Z|X|C|V|space|space|B|N|M|enter", KbConfig.defaultCustomGrid(p)[2])
        p.edit().putString("layout_geometry_before_custom", "ortho").commit()
        assertEquals("Z|X|C|V|B|N|M|space|space|enter", KbConfig.defaultCustomGrid(p)[2])
        // an ortho pref that is still ortho (the editor shown before Custom was tapped) is ortho with or without it
        p.edit().putString("layout_geometry", "ortho").remove("layout_geometry_before_custom").commit()
        assertEquals("Z|X|C|V|B|N|M|space|space|enter", KbConfig.defaultCustomGrid(p)[2])
    }

    @Test
    fun `boardGeometry - custom only with a valid grid, otherwise the geometry the user came from`() {
        val p = newPrefs()
        p.edit().putString("layout_geometry", "custom").putString("layout_geometry_before_custom", "ortho").commit()
        assertEquals("custom with nothing saved stays on Ortho", "ortho", KbConfig.boardGeometry(p))
        p.edit().putString("custom_grid", "[\"QWERTY\"]").commit()
        assertEquals("an invalid grid does not count", "ortho", KbConfig.boardGeometry(p))
        p.edit().putString("custom_grid", json(everything)).commit()
        assertEquals("custom", KbConfig.boardGeometry(p))
        // unknown origin, no grid: today's behaviour, byte for byte
        p.edit().remove("layout_geometry_before_custom").remove("custom_grid").commit()
        assertEquals("custom", KbConfig.boardGeometry(p))
        // not custom at all: just the pref
        p.edit().putString("layout_geometry", "ortho").putString("layout_geometry_before_custom", "staggered").commit()
        assertEquals("ortho", KbConfig.boardGeometry(p))
    }

    // ── the board ──────────────────────────────────────────────────────────────────────────

    private class Chars : java.lang.reflect.InvocationHandler {
        val typed = mutableListOf<String>()
        override fun invoke(proxy: Any, method: java.lang.reflect.Method, args: Array<out Any?>?): Any? {
            if (method.name == "onChar") typed += args!![0] as String
            return when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                java.lang.Double.TYPE -> 0.0
                else -> null
            }
        }
    }

    private class Board(prefs: SharedPreferences) {
        val chars = Chars()
        val view = NativeKeyboardView(RuntimeEnvironment.getApplication())
        var now = 1_000_000L

        init {
            view.listener = java.lang.reflect.Proxy.newProxyInstance(
                NativeKeyboardListener::class.java.classLoader, arrayOf(NativeKeyboardListener::class.java), chars,
            ) as NativeKeyboardListener
            view.applyPrefs(prefs)
            view.measure(View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            view.shiftClockForTest = { now }
        }

        fun tap(r: RectF) {
            val t = now
            view.dispatchTouchEvent(MotionEvent.obtain(t, now, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0))
            now += 40
            view.dispatchTouchEvent(MotionEvent.obtain(t, now, MotionEvent.ACTION_UP, r.centerX(), r.centerY(), 0))
            now += 400
        }

        fun tapPunc(label: String) = tap(view.keyRectOfKindLabelForTest(Kind.PUNC, label)!!)
    }

    private fun boardPrefs(rows: List<String>?, extra: (SharedPreferences.Editor) -> Unit = {}): SharedPreferences =
        newPrefs().also { p ->
            p.edit().putString("layout_geometry", "custom").also { if (rows != null) it.putString("custom_grid", json(rows)) }.also(extra).commit()
        }

    @Test
    fun `tapping a punctuation cell types its character - all ten, shifted or not`() {
        val b = Board(boardPrefs(everything))
        val all = KbConfig.CUSTOM_GRID_PUNC_TOKENS.values.toList()
        for (ch in all) b.tapPunc(ch)
        // (the board follows a comma with a space of its own, exactly as it does for the punctuation row's key)
        assertEquals(all, b.chars.typed.filter { it != " " })
        // a one-shot shift is spent by punctuation and never changes what it types
        b.chars.typed.clear()
        b.tap(b.view.keyRectOfKindForTest(Kind.SHIFT)!!)
        assertTrue(b.view.shiftArmedForTest)
        b.tapPunc("-")
        assertEquals(listOf("-"), b.chars.typed.filter { it != " " })
        assertFalse("the one-shot shift was spent", b.view.shiftArmedForTest)
    }

    @Test
    fun `a grid punctuation key is a cell of the grid, wears the letter cap, and the ten of the optional row are separate`() {
        val b = Board(boardPrefs(everything) { it.putBoolean("punc_row", true) })
        val slots = b.view.keySlotsForTest()
        val cells = slots.filter { it.kind == Kind.PUNC && it.gridCell }
        assertEquals(10, cells.size)
        assertEquals(10, slots.count { it.kind == Kind.PUNC && !it.gridCell })     // the fixed row still draws its own ten
        val comma = cells.first { it.label == "," }
        val q = slots.first { it.kind == Kind.LETTER && it.label == "Q" }
        assertEquals("same row as Q, the grid's first row", q.y, comma.y, 0.01f)
        assertEquals("same height as the letters beside it", q.h, comma.h, 0.01f)
        assertEquals("same width as the letters beside it", q.w, comma.w, 0.01f)
    }

    @Test
    fun `an ex-Ortho user who taps Custom keeps the ortho board until a grid is saved - the spacebar does not jump`() {
        fun spaceX(rows: List<String>?, geometry: String, before: String?): Float {
            val p = newPrefs()
            p.edit().putString("layout_geometry", geometry).also { if (before != null) it.putString("layout_geometry_before_custom", before) }
                .also { if (rows != null) it.putString("custom_grid", json(rows)) }.commit()
            return Board(p).view.keyRectOfKindForTest(Kind.SPACE)!!.left
        }
        val ortho = spaceX(null, "ortho", null)
        val staggered = spaceX(null, "staggered", null)
        assertTrue("the two boards really differ", ortho > staggered + 50f)
        assertEquals(ortho, spaceX(null, "custom", "ortho"), 0.01f)
        assertEquals(staggered, spaceX(null, "custom", "staggered"), 0.01f)
        assertEquals("no pref (every existing install): staggered as ever", staggered, spaceX(null, "custom", null), 0.01f)
        // a saved grid wins over the origin, of course
        val rows = KbConfig.defaultCustomGrid("qwerty", ortho = false)
        assertEquals(spaceX(rows, "custom", "staggered"), spaceX(rows, "custom", "ortho"), 0.01f)
        assertNotNull(rows)
    }
}
