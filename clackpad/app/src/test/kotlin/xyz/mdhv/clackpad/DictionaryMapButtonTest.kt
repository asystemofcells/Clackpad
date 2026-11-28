package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * BUG A — headwordHeader()'s "Map" button opens GraphActivity, centred on
 * `entry.word`, so the user can explore that word's relationship graph.
 * GraphActivity only understands the English WordNet corpus
 * (assets/defs/<a-z>.txt, confirmed by grep: zero MultiLangDict/dictLang
 * references anywhere in GraphActivity.kt) and takes no language parameter
 * at all, so handing it a non-English word just fails to resolve.
 *
 * The fix gates the button behind `dictLang() == MultiLangDict.ENGLISH`,
 * mirroring how the thesaurus chips are already gated behind
 * `MultiLangDict.hasThesaurus` elsewhere in this app (NativeDefineSheet.kt,
 * ToolsTabDefine.kt) — this locks that gating in for the Dictionary screen
 * itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictionaryMapButtonTest {

    private fun findAll(root: View): List<View> {
        val out = mutableListOf(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) out += findAll(root.getChildAt(i))
        return out
    }

    /**
     * Launches DictionaryActivity straight into a resolved lookup for [word]
     * in [lang], using the Intent `"word"` extra onCreate already supports
     * (the prefill branch runs `navigateTo`/`performLookup` synchronously
     * from `onCreate`, so this needs no debounce handling at all) against
     * the REAL bundled corpora (same assets DefineLookupTest/MultiLangDictTest
     * exercise) rather than a fake. The pref write before `setup()` matters:
     * `languagePicker()`/`headwordHeader()` both read `dictLang()` fresh off
     * SharedPreferences, so the language must already be in place before the
     * Activity is built, exactly as it would be from a real language-picker
     * tap persisting before the next lookup runs.
     */
    private fun lookUp(word: String, lang: String): DictionaryActivity {
        RuntimeEnvironment.getApplication()
            .getSharedPreferences("clackpad", Context.MODE_PRIVATE)
            .edit().putString("dict_lang", lang).apply()
        val intent = Intent(RuntimeEnvironment.getApplication(), DictionaryActivity::class.java)
            .putExtra("word", word)
        val activity = Robolectric.buildActivity(DictionaryActivity::class.java, intent).setup().get()

        // performLookup hops to a plain background Thread and posts its
        // result back onto Looper.getMainLooper() — Robolectric's main
        // looper only advances when explicitly idled, so pump it while that
        // background thread finishes its (real) asset read. Same pattern as
        // DefineLookupTest's own `await`.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper()
            val stillLoading = findAll(activity.window.decorView).filterIsInstance<TextView>()
                .any { it.text.toString() == "Looking up…" }
            if (!stillLoading) return activity
            Thread.sleep(10)
        }
        error("lookup for '$word' ($lang) never completed")
    }

    private fun mapButton(activity: DictionaryActivity): TextView? =
        findAll(activity.window.decorView).filterIsInstance<TextView>().firstOrNull { it.text.toString() == "Map" }

    @Test
    fun `Map button is shown and clickable for an English result`() {
        val activity = lookUp("light", MultiLangDict.ENGLISH)
        val map = mapButton(activity)
        assertNotNull("expected a Map button for an English lookup", map)
        assertTrue("the Map button must be clickable", map!!.isClickable)
    }

    @Test
    fun `Map button is absent for a German result`() {
        val activity = lookUp("Haus", "de")
        assertNull(
            "the Map button must not appear for a non-English result -- GraphActivity has no idea " +
                "how to resolve a German word (it only reads assets/defs/<a-z>.txt)",
            mapButton(activity),
        )
    }

    @Test
    fun `Map button is absent for a French result too -- not an English-or-German special case`() {
        val activity = lookUp("chat", "fr")
        assertNull(
            "the gate is dictLang() == ENGLISH, not a hand-picked language list",
            mapButton(activity),
        )
    }

    @Test
    fun `tapping Map opens GraphActivity with the resolved word (English only)`() {
        val activity = lookUp("light", MultiLangDict.ENGLISH)
        val map = mapButton(activity)!!
        map.performClick()
        val started = shadowOf(activity).nextStartedActivity
        assertNotNull("expected startActivity to have been called", started)
        assertEquals(GraphActivity::class.java.name, started!!.component!!.className)
        assertEquals("light", started.getStringExtra("word"))
    }
}
