package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The My corrections screen: list, edit, delete (+ Undo), add, empty, search, analytics on and off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UserCorrectionsActivityTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun open() = Robolectric.buildActivity(UserCorrectionsActivity::class.java).setup().get()
    private fun root(a: UserCorrectionsActivity) = a.findViewById<ViewGroup>(android.R.id.content)
    private fun byTag(a: UserCorrectionsActivity, tag: String) = views(root(a)).firstOrNull { it.tag == tag }
    private fun texts(a: UserCorrectionsActivity) = views(root(a)).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }

    @Before fun clean() {
        prefs.edit().clear().commit()
        app.getSharedPreferences(AnalyticsSettings.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        AnalyticsStore.forContext(app).deleteAll()
    }

    private fun seedAnalytics(vararg pairs: Triple<String, String, Pair<Int, Int>>) {
        val s = app.getSharedPreferences(AnalyticsSettings.PREFS, Context.MODE_PRIVATE)
        s.edit().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, true).commit()
        val store = AnalyticsStore.forContext(app)
        val day = AnalyticsStore.dayOf(System.currentTimeMillis())
        val batch = AnalyticsBatch()
        for ((t, f, ar) in pairs) {
            batch.add(day, AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair(t, f), ar.first.toLong())
            batch.add(day, AnalyticsKeys.FIX_REV, AnalyticsKeys.pair(t, f), ar.second.toLong())
        }
        store.write(batch)
    }

    @Test fun `empty state is one dim line and an Add button, no search box`() {
        val a = open()
        assertNotNull(byTag(a, UserCorrectionsActivity.TAG_EMPTY))
        assertNotNull(byTag(a, UserCorrectionsActivity.TAG_ADD + "-empty"))
        assertEquals(View.GONE, byTag(a, UserCorrectionsActivity.TAG_SEARCH)!!.visibility)
        assertTrue("My corrections" in texts(a))
    }

    @Test fun `analytics off shows only the user's rules and the never-correct words`() {
        prefs.edit().putString("user_corrections", """{"teh":"the"}""").putString("no_correct", "ok").commit()
        val a = open()
        val t = texts(a)
        assertTrue(t.toString(), "teh → the" in t)
        assertTrue("ok" in t)
        assertFalse(t.any { it.contains("Clackpad’s fix") })
        assertNotNull(byTag(a, UserCorrectionsActivity.TAG_EDIT + "teh"))
        assertNotNull("never-correct words can still be taken off", byTag(a, UserCorrectionsActivity.TAG_DELETE + "ok"))
    }

    @Test fun `identified pairs are listed with counts and kept percent and marked as Clackpad's fix`() {
        seedAnalytics(Triple("recieve", "receive", 10 to 2))
        val a = open()
        val t = texts(a)
        assertTrue(t.toString(), "recieve → receive" in t)
        assertTrue(t.toString(), "Clackpad’s fix · Applied 10× · kept 80%" in t)
    }

    @Test fun `editing a fix saves a user rule that replaces the identified one`() {
        seedAnalytics(Triple("recieve", "receive", 3 to 0))
        val a = open()
        byTag(a, UserCorrectionsActivity.TAG_EDIT + "recieve")!!.performClick()
        val fix = byTag(a, UserCorrectionsActivity.TAG_FIX_FIELD) as EditText
        fix.setText("recv")
        byTag(a, UserCorrectionsActivity.TAG_SAVE)!!.performClick()
        assertEquals(mapOf("recieve" to "recv"), UserCorrections.load(prefs))
        assertTrue("recieve → recv" in texts(a))
        assertFalse("recieve → receive" in texts(a))
    }

    @Test fun `an invalid edit shows an error and stores nothing`() {
        prefs.edit().putString("user_corrections", """{"teh":"the"}""").commit()
        val a = open()
        byTag(a, UserCorrectionsActivity.TAG_EDIT + "teh")!!.performClick()
        (byTag(a, UserCorrectionsActivity.TAG_FIX_FIELD) as EditText).setText("two words")
        byTag(a, UserCorrectionsActivity.TAG_SAVE)!!.performClick()
        val err = byTag(a, UserCorrectionsActivity.TAG_ERROR) as TextView
        assertEquals(View.VISIBLE, err.visibility)
        assertEquals(app.getString(R.string.uc_err_fix), err.text.toString())
        assertEquals(mapOf("teh" to "the"), UserCorrections.load(prefs))
        (byTag(a, UserCorrectionsActivity.TAG_FIX_FIELD) as EditText).setText("TEH")
        byTag(a, UserCorrectionsActivity.TAG_SAVE)!!.performClick()
        assertEquals(app.getString(R.string.uc_err_same), (byTag(a, UserCorrectionsActivity.TAG_ERROR) as TextView).text.toString())
        byTag(a, UserCorrectionsActivity.TAG_CANCEL)!!.performClick()
        assertEquals(mapOf("teh" to "the"), UserCorrections.load(prefs))
        assertTrue("teh → the" in texts(a))
    }

    @Test fun `deleting the user's own rule removes it and Undo brings it back`() {
        prefs.edit().putString("user_corrections", """{"frend":"friend"}""").commit()
        val a = open()
        byTag(a, UserCorrectionsActivity.TAG_DELETE + "frend")!!.performClick()
        assertTrue(UserCorrections.load(prefs).isEmpty())
        assertTrue("an own rule is not put on the never-correct list", UserCorrections.neverWords(prefs).isEmpty())
        val strip = byTag(a, UserCorrectionsActivity.TAG_UNDO_STRIP)!!
        assertEquals(View.VISIBLE, strip.visibility)
        byTag(a, UserCorrectionsActivity.TAG_UNDO)!!.performClick()
        assertEquals(mapOf("frend" to "friend"), UserCorrections.load(prefs))
        assertEquals(View.GONE, strip.visibility)
        assertTrue("frend → friend" in texts(a))
    }

    @Test fun `deleting an identified pair puts the typo on the never-correct list and Undo takes it off`() {
        seedAnalytics(Triple("recieve", "receive", 3 to 0))
        val a = open()
        byTag(a, UserCorrectionsActivity.TAG_DELETE + "recieve")!!.performClick()
        assertEquals(listOf("recieve"), UserCorrections.neverWords(prefs))
        assertTrue("recieve" in texts(a))
        byTag(a, UserCorrectionsActivity.TAG_UNDO)!!.performClick()
        assertTrue(UserCorrections.neverWords(prefs).isEmpty())
        assertTrue("recieve → receive" in texts(a))
    }

    @Test fun `deleting an edited pair removes the rule and stops fixing the word, Undo restores both`() {
        seedAnalytics(Triple("recieve", "recv", 3 to 0))
        prefs.edit().putString("user_corrections", """{"recieve":"recv"}""").commit()
        val a = open()
        byTag(a, UserCorrectionsActivity.TAG_DELETE + "recieve")!!.performClick()
        assertTrue(UserCorrections.load(prefs).isEmpty())
        assertEquals(listOf("recieve"), UserCorrections.neverWords(prefs))
        byTag(a, UserCorrectionsActivity.TAG_UNDO)!!.performClick()
        assertEquals(mapOf("recieve" to "recv"), UserCorrections.load(prefs))
        assertTrue(UserCorrections.neverWords(prefs).isEmpty())
    }

    @Test fun `allowing a never-correct word takes it off the list, Undo puts it back`() {
        prefs.edit().putString("no_correct", "ok,gonna").commit()
        val a = open()
        byTag(a, UserCorrectionsActivity.TAG_DELETE + "ok")!!.performClick()
        assertEquals(listOf("gonna"), UserCorrections.neverWords(prefs))
        byTag(a, UserCorrectionsActivity.TAG_UNDO)!!.performClick()
        assertEquals(setOf("ok", "gonna"), UserCorrections.neverWords(prefs).toSet())
    }

    @Test fun `adding a pair stores it, lower-cased, and lifts the typo off the never-correct list`() {
        prefs.edit().putString("no_correct", "frend").commit()
        val a = open()
        byTag(a, UserCorrectionsActivity.TAG_ADD)!!.performClick()
        (byTag(a, UserCorrectionsActivity.TAG_TYPO_FIELD) as EditText).setText("Frend")
        (byTag(a, UserCorrectionsActivity.TAG_FIX_FIELD) as EditText).setText("Friend")
        byTag(a, UserCorrectionsActivity.TAG_SAVE)!!.performClick()
        assertEquals(mapOf("frend" to "friend"), UserCorrections.load(prefs))
        assertTrue(UserCorrections.neverWords(prefs).isEmpty())
        assertTrue("frend → friend" in texts(a))
    }

    @Test fun `adding with a bad typo shows the typo error`() {
        val a = open()
        byTag(a, UserCorrectionsActivity.TAG_ADD)!!.performClick()
        (byTag(a, UserCorrectionsActivity.TAG_TYPO_FIELD) as EditText).setText("a b")
        (byTag(a, UserCorrectionsActivity.TAG_FIX_FIELD) as EditText).setText("ab")
        byTag(a, UserCorrectionsActivity.TAG_SAVE)!!.performClick()
        assertEquals(app.getString(R.string.uc_err_typo), (byTag(a, UserCorrectionsActivity.TAG_ERROR) as TextView).text.toString())
        assertTrue(UserCorrections.load(prefs).isEmpty())
    }

    @Test fun `a long list gets a search box that filters either side`() {
        val rules = (0 until 12).joinToString(",", "{", "}") { "\"typo${'a' + it}\":\"fix${'a' + it}\"" }
        prefs.edit().putString("user_corrections", rules).commit()
        val a = open()
        val search = byTag(a, UserCorrectionsActivity.TAG_SEARCH) as EditText
        assertEquals(View.VISIBLE, search.visibility)
        search.setText("fixc")
        assertTrue("typoc → fixc" in texts(a))
        assertFalse("typod → fixd" in texts(a))
        search.setText("zzzz")
        assertTrue(app.getString(R.string.uc_no_match) in texts(a))
    }

    @Test fun `every control is at least 48dp and carries a TalkBack label`() {
        seedAnalytics(Triple("recieve", "receive", 3 to 0))
        prefs.edit().putString("user_corrections", """{"frend":"friend"}""").putString("no_correct", "ok").commit()
        val a = open()
        val d = a.resources.displayMetrics.density
        val buttons = views(root(a)).filter { it.isClickable && it.tag != null }
        assertTrue(buttons.size >= 7)
        for (b in buttons) {
            assertTrue("${b.tag} has a label", !b.contentDescription.isNullOrBlank())
            assertTrue("${b.tag} min height", (b as TextView).minHeight >= (48 * d).toInt())
        }
    }
}
