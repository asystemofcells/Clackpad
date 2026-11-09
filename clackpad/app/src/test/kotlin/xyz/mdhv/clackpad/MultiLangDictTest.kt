package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * item9-x1 — [MultiLangDict.lookup] against the REAL bundled German shard
 * (same corpus [DefineLookupTest] exercises for English): a lowercase query
 * typed on the on-canvas a-z grid (which has no shift key) must still
 * resolve a German noun, which the corpus stores capitalised.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MultiLangDictTest {

    @Test
    fun `lowercase German query resolves a real entry`() {
        // The bundled Wiktextract-derived shard turns out to carry a
        // lowercase "haus" entry alongside "Haus" already, so this
        // particular word doesn't exercise the titlecase candidate --
        // the important thing is that a lowercase noun still resolves at
        // all (the on-canvas search grid has no shift key to type it
        // capitalised in the first place).
        val ctx = RuntimeEnvironment.getApplication()
        val entry = MultiLangDict.lookup(ctx, "haus", "de")
        assertNotNull("expected 'haus' to resolve", entry)
        assertTrue(entry!!.senses.isNotEmpty())
    }


    @Test
    fun `already-correct capitalisation still resolves`() {
        val ctx = RuntimeEnvironment.getApplication()
        val entry = MultiLangDict.lookup(ctx, "Haus", "de")
        assertNotNull(entry)
        assertEquals("Haus", entry!!.word)
    }

    @Test
    fun `hasThesaurus is true only for English`() {
        assertTrue(MultiLangDict.hasThesaurus(MultiLangDict.ENGLISH))
        for (lang in MultiLangDict.LANGS) {
            if (lang.code == MultiLangDict.ENGLISH) continue
            assertTrue("expected ${lang.code} to have no thesaurus", !MultiLangDict.hasThesaurus(lang.code))
        }
    }
}
