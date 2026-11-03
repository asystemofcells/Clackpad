package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Settings > About > Interface Language really changes the app's own screens (below Android 13 through AppLocale.wrap;
 *  the SDK 28 path is exercised on the SDK 34 runtime by switching [AppLocale.platformHandlesLocale] off, as only 34/35 jars are available offline). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InterfaceLanguageTest {

    @Before fun belowThirteen() { AppLocale.platformHandlesLocale = false }
    @After fun restore() { AppLocale.platformHandlesLocale = true }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }
    private fun texts(a: android.app.Activity) =
        views(a.findViewById<ViewGroup>(android.R.id.content)).filterIsInstance<TextView>().map { it.text.toString() }
    private fun setLang(tag: String) {
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .edit().putString(AppLocale.KEY, tag).commit()
    }
    private fun home() = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
    private fun showSection(a: SettingsActivity, id: String) =
        a.javaClass.getDeclaredMethod("showSection", String::class.java).apply { isAccessible = true }.invoke(a, id)
    private fun tap(a: android.app.Activity, label: String) {
        val tv = views(a.findViewById<ViewGroup>(android.R.id.content)).filterIsInstance<TextView>().first { it.text.toString() == label }
        var p: View = tv
        while (!p.isClickable) p = p.parent as View
        p.performClick()
    }

    @Test fun `home sections and tiles are read in the chosen language`() {
        val expect = mapOf(
            "es" to listOf("Apariencia", "Gestos", "Privacidad", "Diccionario y tesauro", "Analíticas y tendencias"),
            "de" to listOf("Erscheinungsbild", "Gesten", "Datenschutz", "Wörterbuch & Thesaurus", "Analyse & Trends"),
            "hi" to listOf("रूप-रंग", "इशारे", "गोपनीयता", "शब्दकोश और थिसॉरस", "विश्लेषण और रुझान"),
        )
        for ((tag, words) in expect) {
            setLang(tag)
            val t = texts(home())
            for (w in words) assertTrue("$tag home shows '$w' in $t", t.contains(w))
            assertTrue("$tag no longer shows English 'Appearance'", !t.contains("Appearance"))
        }
        setLang("")
        val en = texts(home())
        assertTrue(en.contains("Appearance") && en.contains("Dictionary & Thesaurus") && en.contains("Analytics & Trends"))
        assertTrue(en.contains("Clackpad Config"))
    }

    @Test fun `the picker stores the choice and a recreated Settings renders Spanish then English again`() {
        setLang("")
        val ctl = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val a = ctl.get()
        showSection(a, "about")
        tap(a, "ES")
        assertEquals("es", AppLocale.chosen(a))
        val es = ctl.recreate().get()
        showSection(es, "about")
        val t = texts(es)
        assertTrue(t.toString(), t.contains("IDIOMA DE LA INTERFAZ"))
        assertTrue(t.contains("Acerca de") || t.contains("Acerca de".uppercase()) || t.contains("Español"))
        // the picker keeps every language in its own name
        assertTrue(t.contains("Deutsch") && t.contains("हिन्दी") && t.contains("Español"))

        // back to the system language
        tap(es, "AUTO")
        assertEquals("", AppLocale.chosen(es))
        val en = home()
        showSection(en, "about")
        assertTrue(texts(en).contains("INTERFACE LANGUAGE"))
    }

    @Test fun `dictionary and notes chrome follow the language too`() {
        setLang("de")
        val nt = texts(Robolectric.buildActivity(NotesActivity::class.java).setup().get())
        assertTrue(nt.toString(), nt.contains("Notizen"))
        val dt = texts(Robolectric.buildActivity(DictionaryActivity::class.java).setup().get())
        assertTrue(dt.toString(), dt.contains("Wörterbuch"))
        setLang("")
    }

    @Test fun `unknown stored values read as the system language`() {
        setLang("xx")
        assertEquals("", AppLocale.chosen(RuntimeEnvironment.getApplication()))
        setLang("")
    }
}
