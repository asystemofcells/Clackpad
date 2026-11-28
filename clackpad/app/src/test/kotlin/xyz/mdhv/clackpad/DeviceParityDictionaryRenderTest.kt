package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The definition sheet (Define + Similar) and the Tools Panel Dictionary tab
 * at phone density — see [DeviceParityHarness]. "the" is a function word
 * (supplement entry), "run" has several senses, "happy" carries synonyms
 * and an antonym, "happpy" is the did-you-mean state, "in" merges
 * function-word senses with WordNet's own. The rest are the review's probes:
 * short sheets ("zzqxv", "teh", "I"), a curly apostrophe ("don’t"), core
 * words WordNet ranks badly ("come", "good"), and a reading ("日本語").
 *
 * Round 20: "key" (every common sense, noun/verb/adjective), "run", "happy", "money"
 * (related words only) and "someday" (nothing to compare) in both modes, and "keys"
 * (resolved to "key", "from keys"); the review's "set" (a long entry whose scroll hint must
 * not cross a line of text), "hands", "banks" and "glasses".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityDictionaryRenderTest {

    /** Puts [text] before the caret of a real EditText-backed connection, so
     *  the Dictionary tab seeds its query from it exactly as on a device. */
    private fun attachField(f: DeviceParityHarness.Fixture, text: String) {
        val editText = EditText(f.service)
        editText.setText(text)
        editText.setSelection(text.length)
        val ic = requireNotNull(editText.onCreateInputConnection(EditorInfo().apply { packageName = "com.example.dict" }))
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(f.service, ic)
    }

    private fun render(prefix: String) {
        val f = DeviceParityHarness.build()
        // key / run / happy: the round-20 brief's probes (every sense, examples, synonyms,
        // opposites); island has related words but no synonyms; someday has nothing to compare.
        val both = listOf("key", "run", "happy", "the", "good", "island", "someday", "set")
        // hands / banks / glasses: WordNet also lists these as words of their own (round-20 review):
        // "hands" and "banks" land on hand and bank ("from hands"), "glasses" is its own word.
        for (word in both + listOf("happpy", "in", "zzqxv", "teh", "don’t", "I", "come", "same", "keys", "hands", "banks", "glasses")) {
            for (similar in listOf(false, true)) {
                if (word !in both && similar) continue
                DeviceParityHarness.call(
                    f.service, "doOpenDefineSheet",
                    String::class.java to word, Boolean::class.javaPrimitiveType!! to similar,
                )
                val file = word.replace("’", "_").replace("'", "_")
                DeviceParityHarness.snap(f, "${prefix}_sheet_${file}_${if (similar) "similar" else "define"}.png")
            }
        }
        DeviceParityHarness.call(f.service, "closeDefineSheet")

        val landing = DeviceParityHarness.build()
        DeviceParityHarness.openTab(landing, ToolsTabDefine.ID)
        DeviceParityHarness.snap(landing, "${prefix}_tab_landing.png")

        for (word in listOf("happy", "the", "happpy", "key")) {
            val t = DeviceParityHarness.build()
            attachField(t, "I am $word")
            DeviceParityHarness.openTab(t, ToolsTabDefine.ID)
            DeviceParityHarness.snap(t, "${prefix}_tab_$word.png")
        }

        // German has no thesaurus: Similar must say so legibly.
        val de = DeviceParityHarness.build { it.putString("dict_lang", "de") }
        DeviceParityHarness.call(de.service, "doOpenDefineSheet", String::class.java to "Haus", Boolean::class.javaPrimitiveType!! to true)
        DeviceParityHarness.snap(de, "${prefix}_sheet_de_haus_similar.png")
        DeviceParityHarness.call(de.service, "closeDefineSheet")
        attachField(de, "Wir kaufen Haus")
        DeviceParityHarness.openTab(de, ToolsTabDefine.ID)
        DeviceParityHarness.snap(de, "${prefix}_tab_de_haus.png")

        val ja = DeviceParityHarness.build { it.putString("dict_lang", "ja") }
        attachField(ja, "これは日本語")
        DeviceParityHarness.openTab(ja, ToolsTabDefine.ID)
        DeviceParityHarness.snap(ja, "${prefix}_tab_ja.png")
    }

    @Test
    fun `render the dictionary sheet and tab at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the dictionary sheet and tab at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
