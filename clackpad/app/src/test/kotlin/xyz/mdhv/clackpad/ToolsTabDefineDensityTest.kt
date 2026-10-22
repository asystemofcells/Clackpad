package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Round 22 / item B, "Dictionary density": while an entry (or a lookup) is showing, the nine 48 dp language tiles
 * fold into a one-tile chip beside the search box and the entry gets the room, so ~3 senses of `key` show on the
 * 1215 x ~530 px body. The landing keeps the big tiles. The "before" numbers (the same measurement on the round-21
 * head, ee9937b: 482 px body 211 px of entry viewport) are in the PR notes and `docs/ARCHITECTURE_NOTES.md` section 17.4.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabDefineDensityTest {

    private class Probe(val tab: DefineTabView, val content: DefineContentView, val scale: Float, val widthPx: Int, val heightPx: Int)

    private fun open(word: String, heightPx: Int): Probe {
        val app = RuntimeEnvironment.getApplication()
        val w = app.resources.displayMetrics.widthPixels
        val s = w.toFloat() / PortraitLayout.KBW
        val host = object : FakeToolsHost() {
            override fun textBeforeCursor(n: Int): String = if (word.isEmpty()) "" else "I am $word"
        }
        val env = object : ToolsTabEnv {
            override val host: ToolsHost = host
            override val theme: SkinTheme = SkinTheme()
            override val scale: Float = s
            override fun closePanel() {}
            override fun switchTab(id: String) {}
        }
        val tab = DefineTabView(app, host, env)
        tab.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY))
        tab.layout(0, 0, w, heightPx)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!tab.hasSettledResultForTest() && System.nanoTime() < deadline) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
        assertTrue("the lookup never landed", tab.hasSettledResultForTest())
        val content = tab.contentViewForTest()
        content.directBody = true // the entry is drawn straight through the census canvas (it is otherwise recorded to a Picture)
        return Probe(tab, content, s, w, heightPx)
    }

    /** The entry's scrolling viewport on screen, px: from the out area's top to its bottom, less the chevron strip. */
    private fun viewportPx(p: Probe): Float {
        // one frame first: the strip a scrolling entry keeps for its chevron depends on the entry's height, known once drawn
        p.tab.draw(Canvas(Bitmap.createBitmap(p.widthPx, p.heightPx, Bitmap.Config.ARGB_8888)))
        val (top, bottom, _) = p.content.entryViewportForTest()
        return (bottom - top) * p.scale
    }

    /**
     * The senses of the entry on screen, as (senses whose number is inside the viewport, of those the ones whose
     * GLOSS is whole). A sense runs from its number to the line before the next sense's number; its gloss is its
     * text and examples, and the "Synonyms:" / "Opposite:" caption lines after them are left out of "whole" (they are
     * the first thing below the fold when a sense ends at the viewport's edge, and are measured separately). It is read
     * from what was drawn: the census holds the whole entry's text, scrolled or not, and the viewport is the one the
     * reader gets (the out area less the strip a scrolling entry keeps for its chevron).
     */
    private fun sensesShowing(p: Probe): Pair<Int, Int> = sensesShowingDetail(p).let { it.first to it.second }

    /** [sensesShowing] plus how many of the senses whose gloss is whole also have their caption lines (synonyms) on screen. */
    private fun sensesShowingDetail(p: Probe): Triple<Int, Int, Int> {
        // clips ignored: the entry's lines below the viewport are in the census too (a layout would cull them)
        val runs = TextCensus.of(p.tab, ignoreClips = true).runs
        val (topDu, bottomDu, _) = p.content.entryViewportForTest()
        val top = topDu * p.scale
        val bottom = bottomDu * p.scale
        val numbers = runs.filter { Regex("\\d{1,2}").matches(it.text) && it.y > top }.sortedBy { it.y }
        val onScreen = numbers.filter { it.y <= bottom }
        val body = runs.filter { it.y > top }
        // the baselines of the caption lines ("Synonyms: a, b" is several runs on one baseline)
        val captionYs = body.filter { it.text == "Synonyms:" || it.text == "Opposite:" }.map { it.y }
        fun isCaption(r: TextCensus.Run) = captionYs.any { Math.abs(it - r.y) < 2f }
        var whole = 0
        var withCaptions = 0
        for ((i, n) in onScreen.withIndex()) {
            val nextY = numbers.getOrNull(i + 1)?.y ?: Float.MAX_VALUE
            val sense = body.filter { it.y >= n.y - 1f && it.y < nextY - 1f }
            val glossEnd = sense.filterNot(::isCaption).maxOf { it.y }
            val allEnd = sense.maxOf { it.y }
            println("DENSITY   sense ${n.text}: number y=%.0f, gloss ends y=%.0f, captions end y=%.0f, viewport bottom %.0f".format(n.y, glossEnd, allEnd, bottom))
            if (glossEnd > bottom + 1f) break
            whole++
            if (allEnd <= bottom + 1f) withCaptions++
        }
        return Triple(onScreen.size, whole, withCaptions)
    }

    @Test
    fun `an entry folds the language tiles into a chip and keeps the search box`() {
        val p = open("key", 530)
        assertEquals("over an entry the nine tiles are folded away", 0, p.content.langOptionsForTest().size)
        assertNotNull("...into a one-tile chip", p.content.chipHitForTest())
        assertNotNull(p.content.chipTileForTest())
        // the search box is still there at the full width less the chip, with a thumb-sized touch box
        val search = p.content.searchHitForTest()
        val dp = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        assertTrue("search box ${search.height() * p.scale / dp} dp tall", search.height() * p.scale >= 44f * dp - 0.5f)
        assertTrue("search box ${search.width() * p.scale / dp} dp wide", search.width() * p.scale >= 120f * dp)
        val chip = p.content.chipHitForTest()!!
        assertTrue("chip ${chip.width() * p.scale / dp} x ${chip.height() * p.scale / dp} dp", chip.width() * p.scale >= 44f * dp - 0.5f && chip.height() * p.scale >= 44f * dp - 0.5f)
    }

    @Test
    fun `the entry viewport grows when the tiles fold, at 482 and 530 px`() {
        for (h in listOf(482, 530)) {
            val folded = viewportPx(open("key", h))
            val unfolded = open("key", h).also { it.content.toggleLangRowForTest() }.let { viewportPx(it) }
            println("DENSITY body=${h}px viewport folded=%.0f px, row unfolded=%.0f px".format(folded, unfolded))
            assertTrue("$h px: folded $folded px vs unfolded $unfolded px", folded >= unfolded + 90f)
            assertTrue("$h px: the folded viewport is ${folded}px", folded >= h - 175f)
        }
    }

    @Test
    fun `three senses of key show at 1215 x 530`() {
        val p = open("key", 530)
        val (first, whole, withCaptions) = sensesShowingDetail(p)
        println("DENSITY key@530: viewport=%.0f px, senses on screen=$first, gloss whole $whole, synonyms line on screen for $withCaptions".format(viewportPx(p)))
        assertTrue("only $first senses of 'key' start on screen at 1215 x 530", first >= 3)
        assertTrue("only $whole senses of 'key' show their whole gloss and examples at 1215 x 530", whole >= 3)
        val (first482, whole482, captions482) = sensesShowingDetail(open("key", 482))
        println("DENSITY key@482: senses on screen=$first482, gloss whole $whole482, synonyms line on screen for $captions482")
        assertTrue("only $first482 senses of 'key' start on screen at 1215 x 482", first482 >= 2)
        assertTrue("only $whole482 senses of 'key' show their whole gloss at 1215 x 482", whole482 >= 2)
    }

    /** Gated by -Dskinparity=1 like the other renders: the Dictionary tab at the 1215 x 482 / x 530 bodies. */
    @Test
    fun `render the entry at 482 and 530 px`() {
        if (System.getProperty("skinparity") == null) return
        for (h in listOf(482, 530)) for (word in listOf("key", "happy", "")) {
            val p = open(word, h)
            p.content.directBody = false
            val bmp = Bitmap.createBitmap(p.widthPx, p.heightPx, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp); c.drawColor(0xFF000000.toInt()); p.tab.draw(c)
            java.io.File(DeviceParityHarness.outDir, "define_density_${word.ifEmpty { "landing" }}_h$h.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun `the landing keeps the nine big tiles`() {
        val p = open("", 530)
        val dp = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        assertEquals(9, p.content.langOptionsForTest().size)
        assertEquals("no chip on the landing", null, p.content.chipHitForTest())
        val tile = p.content.langTilesForTest()[0].second
        assertEquals(48f, tile.height() * p.scale / dp, 0.1f)
    }

    @Test
    fun `the chip unfolds the tiles and a tile choice folds them again`() {
        val p = open("key", 530)
        assertTrue(!p.content.langRowShowingForTest())
        p.content.toggleLangRowForTest()
        assertTrue("the chip unfolds the nine tiles", p.content.langRowShowingForTest())
        assertEquals(9, p.content.langOptionsForTest().size)
        val before = p.content.currentLangForTest()
        val other = p.content.langOptionsForTest().first { it.first != before }
        val box = other.third
        p.content.tapForTest(box.centerX(), box.centerY())
        ShadowLooper.idleMainLooper()
        assertEquals("the tap chose that language", other.first, p.content.currentLangForTest())
    }
}
