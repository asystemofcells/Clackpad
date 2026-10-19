package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 21 / C -- the Settings language pickers (Second Language, Inline Translation target) draw
 * the same [LangTiles] tiles as the Dictionary tab, fill their width in a wrapping grid, and keep
 * their prefs and behaviours exactly as they were: only what is drawn changed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsLangTilesTest {

    private fun activityWith(prefs: SharedPreferences): SettingsActivity {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val prefsField = SettingsActivity::class.java.getDeclaredField("prefs")
        prefsField.isAccessible = true
        prefsField.set(activity, prefs)
        val contentField = SettingsActivity::class.java.getDeclaredField("contentHolder")
        contentField.isAccessible = true
        contentField.set(activity, LinearLayout(activity))
        // translateLangChips asks ML Kit which packs are on disk (its context is set up by a provider a unit test never starts)
        com.google.mlkit.common.sdkinternal.MlKitContext.initializeIfNeeded(RuntimeEnvironment.getApplication())
        return activity
    }

    private fun prefs(vararg kv: Pair<String, String>): SharedPreferences {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_settings_langtiles_test", Context.MODE_PRIVATE)
        p.edit().clear().also { e -> kv.forEach { (k, v) -> e.putString(k, v) } }.commit()
        return p
    }

    private fun build(activity: SettingsActivity, name: String): View {
        val m = SettingsActivity::class.java.getDeclaredMethod(name, Float::class.javaPrimitiveType)
        m.isAccessible = true
        return m.invoke(activity, activity.resources.displayMetrics.density) as View
    }

    private fun findGrid(v: View): LangTileGrid? = when (v) {
        is LangTileGrid -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { findGrid(v.getChildAt(it)) }
        else -> null
    }

    private fun gridOf(v: View): LangTileGrid = requireNotNull(findGrid(v)) { "no grid in $v" }

    private fun tilesOf(v: View): List<LangTileView> = gridOf(v).let { g -> (0 until g.childCount).map { g.getChildAt(it) as LangTileView } }

    private fun hasScroller(v: View): Boolean =
        v is HorizontalScrollView || (v is ViewGroup && (0 until v.childCount).any { hasScroller(v.getChildAt(it)) })

    private fun layoutAt(v: View, widthDp: Float) {
        val d = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        v.measure(View.MeasureSpec.makeMeasureSpec((widthDp * d).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
    }

    @Test
    fun `the Second Language row is eighteen tiles in the old order, with the same pref values`() {
        val p = prefs()
        val a = activityWith(p)
        val tiles = tilesOf(build(a, "langChips"))
        val oldPrefValues = listOf("off", "hi", "es", "fr", "de", "it", "pt", "nl", "pl", "tr", "id", "ro", "tl", "ta", "ml", "ja", "ko", "zh")
        assertEquals(18, tiles.size)
        // each tile draws the language its pref value names ("off" is the English tile)
        assertEquals(oldPrefValues.map { if (it == "off") "en" else it }, tiles.map { it.tile.code })
        assertEquals(
            listOf("En", "Hi", "Es", "Fr", "De", "It", "Pt", "Nl", "Pl", "Tr", "Id", "Ro", "Tl", "Ta", "Ml", "Jp", "Kr", "Cn"),
            tiles.map { it.tile.label },
        )
        // spoken: the full language name, never the drawn abbreviation
        assertEquals("English, no second language", tiles[0].contentDescription)
        assertEquals("Japanese", tiles[15].contentDescription)
        assertEquals("Korean", tiles[16].contentDescription)
        assertEquals("Chinese", tiles[17].contentDescription)
        // default selection: "off"
        assertEquals(listOf(true) + List(17) { false }, tiles.map { it.isSelected })
        // every tile writes exactly the pref value the old chip wrote
        for ((i, value) in oldPrefValues.withIndex()) {
            val row = tilesOf(build(a, "langChips"))
            row[i].performClick()
            assertEquals("tile $i", value, p.getString("lang2", null))
        }
    }

    @Test
    fun `tapping a Second Language tile moves the selection, tapping English turns it off`() {
        val p = prefs("lang2" to "ja")
        val a = activityWith(p)
        val root = build(a, "langChips")
        assertEquals(listOf("ja"), tilesOf(root).filter { it.isSelected }.map { it.tile.code })
        val grid = gridOf(root)
        (grid.getChildAt(2) as LangTileView).performClick() // Spanish
        assertEquals("es", p.getString("lang2", null))
        assertEquals("the row repaints its selection", listOf("es"), tilesOf(root).filter { it.isSelected }.map { it.tile.code })
        (grid.getChildAt(0) as LangTileView).performClick() // English = off
        assertEquals("off", p.getString("lang2", null))
        assertEquals(listOf("en"), tilesOf(root).filter { it.isSelected }.map { it.tile.code })
    }

    @Test
    fun `the Inline Translation row is twelve tiles with the same prefs, and en is a real choice`() {
        val p = prefs()
        val a = activityWith(p)
        val root = build(a, "translateLangChips")
        val tiles = tilesOf(root)
        val values = listOf("en", "hi", "es", "fr", "de", "it", "pt", "nl", "pl", "tr", "id", "ro")
        assertEquals(values, tiles.map { it.tile.code })
        assertEquals(listOf("es"), tiles.filter { it.isSelected }.map { it.tile.code }) // the old default
        for ((i, v) in values.withIndex()) {
            tilesOf(root)[i].performClick()
            assertEquals(v, p.getString("translate_lang", null))
        }
        // the spoken line keeps the pack info and the gestures it always had
        val d = tilesOf(root)[3].contentDescription.toString()
        assertTrue(d, d.startsWith("French. Pack downloads on first use, about 30 megabytes. Tap to select, long-press to download the pack."))
        assertTrue("long-press still downloads/deletes the pack", tilesOf(root).all { it.isLongClickable })
    }

    @Test
    fun `the rows fill their width as a grid, never a scroller, tiles at least 48dp both ways`() {
        val a = activityWith(prefs())
        for (name in listOf("langChips", "translateLangChips")) {
            val root = build(a, name)
            assertFalse("$name still scrolls sideways", hasScroller(root))
            for (widthDp in listOf(280f, 328f, 360f, 440f)) {
                layoutAt(root, widthDp)
                val d = a.resources.displayMetrics.density
                for (t in tilesOf(root)) {
                    assertTrue("$name ${t.tile.code} ${t.width / d}dp wide at ${widthDp}dp", t.width >= 47.5f * d)
                    assertTrue("$name ${t.tile.code} ${t.height / d}dp tall", t.height >= 47.5f * d)
                    assertTrue("a tile runs off the row", t.right <= widthDp * d + 1f)
                }
            }
        }
        val grid = gridOf(build(a, "langChips")).also { layoutAt(it, 328f) }
        assertEquals("18 tiles at 328dp are 6 across, 3 down", 3, grid.layoutForTest()!!.rows)
        println("Settings tile at 328dp: %.1f x %.1f dp".format(grid.getChildAt(0).width / a.resources.displayMetrics.density, grid.getChildAt(0).height / a.resources.displayMetrics.density))
    }

    @Test
    fun `each Settings tile is a selectable button for TalkBack with its full name`() {
        val a = activityWith(prefs("lang2" to "ko"))
        val tiles = tilesOf(build(a, "langChips"))
        val ko = tiles[16]
        val info = AccessibilityNodeInfo.obtain()
        ko.onInitializeAccessibilityNodeInfo(info)
        assertEquals(android.widget.Button::class.java.name, info.className.toString())
        assertTrue("the chosen language is announced as selected", info.isSelected)
        assertEquals("Korean", ko.contentDescription)
        assertTrue(ko.isClickable)
        val en = AccessibilityNodeInfo.obtain()
        tiles[1].onInitializeAccessibilityNodeInfo(en)
        assertFalse(en.isSelected)
        assertNotNull(tiles[1].contentDescription)
    }
}
