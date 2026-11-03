package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Round 26 -- the app's Dictionary > Word screen is a quiet list: no drifting words under an entry, a one-line header
 * (the corpus attribution lives in the footer), search + one row of language tiles, a headword row of 44dp actions, and the senses
 * grouped by part of speech (first three shown, the rest behind "N more senses", at most one chip row per sense).
 * Renders "harbor" at phone density to build/device-parity/ (gated by -Dskinparity, like the other parity renders).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DictionaryWordScreenTest {

    private fun findAll(root: View): List<View> {
        val out = mutableListOf(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) out += findAll(root.getChildAt(i))
        return out
    }

    private fun texts(a: DictionaryActivity) = findAll(a.window.decorView).filterIsInstance<TextView>()

    private fun layOut(a: DictionaryActivity) {
        val m = RuntimeEnvironment.getApplication().resources.displayMetrics
        val decor = a.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, m.widthPixels, m.heightPixels)
    }

    private fun open(word: String?): DictionaryActivity {
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad", Context.MODE_PRIVATE)
            .edit().putString("dict_lang", MultiLangDict.ENGLISH).apply()
        val intent = Intent(RuntimeEnvironment.getApplication(), DictionaryActivity::class.java).apply { if (word != null) putExtra("word", word) }
        val a = Robolectric.buildActivity(DictionaryActivity::class.java, intent).setup().get()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            if (texts(a).none { it.text.toString() == "Looking up…" }) break
            Thread.sleep(10)
        }
        ShadowLooper.idleMainLooper()
        layOut(a)
        return a
    }

    @Test
    fun `no drift text is drawn while an entry is displayed, and the landing keeps its field`() {
        val entry = open("harbor")
        val drift = entry.wordDriftViewForTest()!!
        assertEquals("an entry sits on a plain background: the field is not drawn", 0f, drift.alpha, 0f)
        val landing = open(null)
        val field = landing.wordDriftViewForTest()!!
        assertTrue("the empty landing still shows the field", field.visibility == View.VISIBLE)
    }

    @Test
    fun `the header is one line and the attribution is in the footer`() {
        val a = open("harbor")
        val all = texts(a)
        val title = all.first { it.text.toString() == "Dictionary" }
        val header = title.parent as ViewGroup
        assertTrue("the header has back, title and Review only", header.childCount <= 3)
        assertEquals("the attribution appears once, as the footer", 1, all.count { it.text.toString().startsWith("WordNet 3.0") })
        // no attribution under the title
        val col = (0 until header.childCount).map { header.getChildAt(it) }
        assertFalse(col.any { it is ViewGroup && findAll(it).filterIsInstance<TextView>().any { t -> t.text.toString().contains("WordNet") } })
        val back = all.first { it.contentDescription == "Back" }
        assertTrue(back.layoutParams.width >= 44 * a.resources.displayMetrics.density - 1)
    }

    @Test
    fun `the languages are one scrolling row of tiles with the code large and the name below`() {
        val a = open("harbor")
        val d = a.resources.displayMetrics.density
        val tiles = findAll(a.window.decorView).filter { it.tag == DictLangTiles.TAG }
        assertEquals(MultiLangDict.LANGS.size, tiles.size)
        assertTrue("one row", tiles.map { it.parent }.distinct().size == 1)
        for (t in tiles) {
            assertTrue("tile at least 44dp tall", t.height >= 44 * d - 1)
            assertTrue("tile at least 72dp wide", t.width >= 72 * d - 1)
        }
        val en = tiles[0] as ViewGroup
        val code = en.getChildAt(0) as TextView
        val name = en.getChildAt(1) as TextView
        assertEquals("En", code.text.toString()); assertEquals("English", name.text.toString())
        assertTrue("code is the larger line", code.textSize > name.textSize)
        assertEquals("English, selected", en.contentDescription.toString())
        assertTrue(en.isSelected)
        assertEquals("German", tiles[1].contentDescription.toString())
        for (stale in listOf("English ▾")) assertFalse(texts(a).any { it.text.toString() == stale })
        // the row sits under the search field and costs little height
        val search = a.findViewById<View>(R.id.dict_search)
        val loc = IntArray(2); val sloc = IntArray(2)
        tiles[0].getLocationInWindow(loc); search.getLocationInWindow(sloc)
        assertTrue("under the search field", loc[1] >= sloc[1] + search.height - 1)
    }

    @Test
    fun `tapping a language tile switches the dictionary language and selection`() {
        val a = open(null)
        val tiles = findAll(a.window.decorView).filter { it.tag == DictLangTiles.TAG }
        tiles[1].performClick()
        ShadowLooper.idleMainLooper()
        val pref = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad", Context.MODE_PRIVATE).getString("dict_lang", null)
        assertEquals("de", pref)
        assertTrue(tiles[1].isSelected); assertFalse(tiles[0].isSelected)
        assertEquals("German, selected", tiles[1].contentDescription.toString())
    }

    @Test
    fun `headword actions are 44dp targets with a description each`() {
        val a = open("harbor")
        val d = a.resources.displayMetrics.density
        for (desc in listOf("Open word map", "Copy word", "Share")) {
            val v = texts(a).firstOrNull { it.contentDescription == desc }
            assertNotNull("action '$desc'", v)
            assertTrue("$desc is at least 44dp wide", v!!.width >= 44 * d - 1)
            assertTrue("$desc is at least 44dp high", v.height >= 44 * d - 1)
        }
        assertTrue(texts(a).any { it.text.toString() == "Map" })
    }

    @Test
    fun `senses are grouped by part of speech with at most three open and one chip row each`() {
        val a = open("harbor")
        val holder = a.resultsHolderForTest()
        val rows = (0 until holder.childCount).map { holder.getChildAt(it) }
        val posHeaders = rows.filterIsInstance<TextView>().filter { it.text.toString() in setOf("NOUN", "VERB", "ADJECTIVE", "ADVERB") }
        assertEquals("one header per part of speech, not one tag per sense", posHeaders.map { it.text.toString() }.distinct(), posHeaders.map { it.text.toString() })
        val senseRows = rows.filter { it is android.widget.LinearLayout && it.childCount >= 1 && it.getChildAt(0) is TextView }
        val visibleSenses = senseRows.filter { it.visibility == View.VISIBLE }
        assertEquals(3, visibleSenses.size)
        val more = rows.filterIsInstance<TextView>().firstOrNull { Regex("""\d+ more senses?""").matches(it.text.toString()) }
        assertNotNull("the rest sit behind an 'N more senses' row", more)
        for (r in senseRows) {
            val scrollers = findAll(r).filterIsInstance<HorizontalScrollView>()
            assertTrue("at most one chip row per sense", scrollers.size <= 1)
            scrollers.firstOrNull()?.let { s -> assertTrue("at most 6 chips", ((s.getChildAt(0)) as ViewGroup).childCount <= 6) }
            assertFalse("no 'also' / 'related' captions", findAll(r).filterIsInstance<TextView>().any { it.text.toString() in setOf("also", "related", "opposite") })
        }
        more!!.performClick()
        assertTrue("tapping reveals every sense", senseRows.all { it.visibility == View.VISIBLE })
        assertEquals(View.GONE, more.visibility)
    }

    @Test
    fun `render harbor at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        shoot("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render harbor at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        shoot("lowdpi")
    }

    @Test
    @Config(qualifiers = "es-w405dp-h900dp-xxhdpi")
    fun `render harbor in Spanish`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        shoot("es")
    }

    private fun shoot(prefix: String) {
        for ((name, word) in listOf("harbor" to "harbor", "landing" to null)) {
            val a = open(word)
            val m = a.resources.displayMetrics
            val bmp = Bitmap.createBitmap(m.widthPixels, m.heightPixels, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.BLACK)
            a.window.decorView.draw(Canvas(bmp))
            File(DeviceParityHarness.outDir, "${prefix}_dictionary_word_$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
