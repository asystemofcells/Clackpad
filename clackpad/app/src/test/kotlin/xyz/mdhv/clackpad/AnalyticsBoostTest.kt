package xyz.mdhv.clackpad

import android.content.Context
import android.text.InputType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The "let the on-device AI feature more of the user's words" hook: a data API ([AnalyticsStore.topWords]), one seam into the
 * suggestions (the existing `promoted` input) and one into the two ON-DEVICE prompt builders; off unless master + word-level + its
 * own switch are on; and, with it off, byte-for-byte what these paths were before. The remote (bring-your-own-key) AI never sees it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnalyticsBoostTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val now = 1_790_000_000_000L
    private val today = AnalyticsStore.dayOf(now)
    private var rig: TypingRig? = null

    @Before fun clean() {
        AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); AnalyticsBoost.clear()
        app.deleteDatabase(AnalyticsStore.DB_NAME)
        AnalyticsSettings.prefs(app).edit().clear().commit()
    }
    @After fun after() { rig?.close(); rig = null; AnalyticsBoost.clear(); AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); app.deleteDatabase(AnalyticsStore.DB_NAME) }

    private fun src(name: String) = File("src/main/kotlin/xyz/mdhv/clackpad/$name").readText()
    private fun switches(on: Boolean, words: Boolean, use: Boolean) =
        AnalyticsSettings.prefs(app).edit().putBoolean(AnalyticsSettings.KEY_ON, on).putBoolean(AnalyticsSettings.KEY_WORDS, words).putBoolean(AnalyticsSettings.KEY_USE_WORDS, use).commit()
    private fun seed(vararg w: Pair<String, Long>) = AnalyticsStore.forContext(app).write(AnalyticsBatch().apply { for ((a, n) in w) add(today, AnalyticsKeys.WORD, a, n) })

    // ── the switches ──

    @Test fun `it is off unless the master, word-level and its own switch are all on`() {
        seed("zorkmid" to 9)
        for ((on, words, use) in listOf(Triple(false, false, false), Triple(true, false, false), Triple(true, true, false), Triple(false, true, true), Triple(true, false, true))) {
            switches(on, words, use); AnalyticsBoost.refreshConfig(app); AnalyticsBoost.reload(app)
            assertFalse("$on/$words/$use", AnalyticsBoost.isEnabled()); assertTrue(AnalyticsBoost.matches("zork", 3).isEmpty()); assertEquals("", AnalyticsBoost.vocabularyHint())
            assertTrue(AnalyticsBoost.topWords(5).isEmpty())
        }
        switches(true, true, true); AnalyticsBoost.refreshConfig(app); AnalyticsBoost.reload(app)
        assertTrue(AnalyticsBoost.isEnabled()); assertEquals(listOf("zorkmid"), AnalyticsBoost.matches("zork", 3))
    }

    @Test fun `switching it off forgets the list at once`() {
        seed("zorkmid" to 9)
        switches(true, true, true); AnalyticsBoost.refreshConfig(app); AnalyticsBoost.reload(app)
        assertEquals(listOf("zorkmid"), AnalyticsBoost.topWords(5))
        AnalyticsSettings.setUseWords(app, false)
        assertTrue(AnalyticsBoost.topWords(5).isEmpty()); assertFalse(AnalyticsBoost.isEnabled())
        AnalyticsSettings.setUseWords(app, true); AnalyticsBoost.reload(app)
        AnalyticsSettings.setOn(app, false)
        assertTrue("the master going off forgets it too", AnalyticsBoost.topWords(5).isEmpty())
    }

    @Test fun `deleting the analytics data forgets the list`() {
        seed("zorkmid" to 9)
        switches(true, true, true); AnalyticsBoost.refreshConfig(app); AnalyticsBoost.reload(app)
        AnalyticsSettings.deleteAll(app)
        assertTrue(AnalyticsBoost.topWords(5).isEmpty())
    }

    // ── what is picked ──

    @Test fun `the picked words are frequent, longer than two letters, not very common and plausible`() {
        val raw: List<Pair<String, Long>> = listOf("the" to 900L, "kubernetes" to 77L, "ok" to 60L, "tea" to 5L, "rare" to 4L, "http://x" to 50L, "yaar" to 61L, "to" to 500L, "zorkmid" to 9L)
        assertEquals(listOf("kubernetes", "tea", "yaar", "zorkmid"), AnalyticsBoost.pick(raw))
        assertTrue("never more than the cap", AnalyticsBoost.pick((0 until 500).map { "word$it" to 100L }.toList()).size <= AnalyticsBoost.TOP_N)
    }

    @Test fun `matches are prefix completions, strictly longer, in frequency order, capped`() {
        AnalyticsBoost.setForTest(true, listOf("kubernetes", "kubectl", "kube", "kafka"))
        assertEquals(listOf("kubernetes", "kubectl", "kube"), AnalyticsBoost.matches("kub", 3))
        assertEquals(listOf("kubernetes"), AnalyticsBoost.matches("kub", 1))
        assertEquals("a word is not offered as a completion of itself", listOf("kubernetes", "kubectl"), AnalyticsBoost.matches("kube", 5))
        assertTrue(AnalyticsBoost.matches("", 3).isEmpty()); assertTrue(AnalyticsBoost.matches("zzz", 3).isEmpty()); assertTrue(AnalyticsBoost.matches("kub", 0).isEmpty())
    }

    // ── the data API ──

    @Test fun `topWords is the plain data API and takes only what word-level collection stored`() {
        seed("alpha" to 5, "beta" to 9)
        AnalyticsStore.forContext(app).write(AnalyticsBatch().apply { add(today, AnalyticsKeys.APP_WORDS, "com.x", 99); add(today, AnalyticsKeys.WORDS, "", 99) })
        assertEquals(listOf("beta" to 9L, "alpha" to 5L), AnalyticsStore.forContext(app).topWords(10))
    }

    // ── the AI seam ──

    @Test fun `the hint is one sentence naming the words, empty when off, and capped`() {
        AnalyticsBoost.setForTest(false, listOf("kubernetes"))
        assertEquals("", AnalyticsBoost.vocabularyHint())
        AnalyticsBoost.setForTest(true, listOf("kubernetes", "yaar"))
        assertEquals(" The writer often uses these words; keep them spelled exactly as written: kubernetes, yaar.", AnalyticsBoost.vocabularyHint())
        AnalyticsBoost.setForTest(true, (0 until 60).map { "w$it" })
        assertEquals(AnalyticsBoost.HINT_WORDS, AnalyticsBoost.vocabularyHint().substringAfter("written: ").trimEnd('.').split(", ").size)
        AnalyticsBoost.setForTest(true, emptyList())
        assertEquals("", AnalyticsBoost.vocabularyHint())
    }

    @Test fun `with the switch off the on-device prompts are exactly the text they always were`() {
        AnalyticsBoost.setForTest(false, listOf("kubernetes"))
        assertEquals("Fix spelling and grammar without changing meaning or tone. Reply with ONLY the rewritten text.", LocalGgufAi.rewritePrompt("grammar"))
        assertEquals("Rephrase the message to read better while keeping meaning and tone. Reply with ONLY the rewritten text.", LocalGgufAi.rewritePrompt("other"))
        assertEquals("Continue the following text naturally with a SHORT continuation (a few words to one sentence). Reply with ONLY the continuation.", LocalGgufAi.completePrompt())
        assertEquals("Rewrite the message in a professional, formal tone. Reply with ONLY the rewritten text.\n\nMessage:\nhi there", LocalModelAi.rewritePrompt("hi there", "formal"))
        assertEquals("Continue the following text naturally with a SHORT continuation (a few words to one sentence). Reply with ONLY the continuation.\n\nonce upon", LocalModelAi.completePrompt("once upon"))
    }

    @Test fun `with it on both on-device engines tell the model the user's words`() {
        AnalyticsBoost.setForTest(true, listOf("kubernetes", "yaar"))
        for (p in listOf(LocalGgufAi.rewritePrompt("casual"), LocalGgufAi.completePrompt(), LocalModelAi.rewritePrompt("x", "casual"), LocalModelAi.completePrompt("x")))
            assertTrue(p, p.contains("keep them spelled exactly as written: kubernetes, yaar."))
        assertTrue("the user's text still follows, untouched", LocalModelAi.rewritePrompt("my text", "casual").endsWith("\n\nMessage:\nmy text"))
    }

    @Test fun `the remote bring-your-own-key AI and the other online paths never see the user's words`() {
        for (f in listOf("RemoteAi.kt", "RemoteGif.kt", "AiEngine.kt")) {
            val s = src(f)
            assertFalse("$f must not use the analytics words", s.contains("AnalyticsBoost") || s.contains("AnalyticsStore") || s.contains("vocabularyHint") || s.contains("topWords"))
        }
        assertTrue(src("LocalGgufAi.kt").contains("AnalyticsBoost.vocabularyHint()")); assertTrue(src("LocalModelAi.kt").contains("AnalyticsBoost.vocabularyHint()"))
        // the only callers of the analytics words outside the analytics files: the engine's suggestion seam and the two on-device prompt builders
        val callers = File("src/main/kotlin/xyz/mdhv/clackpad").listFiles { f -> f.name.endsWith(".kt") && !f.name.startsWith("Analytics") }!!
            .filter { f -> f.readText().let { it.contains("AnalyticsBoost.matches") || it.contains("AnalyticsBoost.vocabularyHint") || it.contains("AnalyticsBoost.topWords") || it.contains(".topWords(") && it.contains("AnalyticsStore") } }
            .map { it.name }.sorted()
        assertEquals(listOf("LocalGgufAi.kt", "LocalModelAi.kt", "NativeTypingEngine.kt"), callers)
    }

    // ── the suggestion seam, through the real board ──

    private fun strip(typed: String, use: Boolean, list: List<String>): List<String> {
        AnalyticsBoost.setForTest(use, list)
        val r = TypingRig.portrait(field = TypingRig.Field(InputType.TYPE_CLASS_TEXT, packageName = "com.whatsapp")).also { rig = it }
        // field start refreshes the config from the real switches, so pin them the same way
        if (use) { AnalyticsBoost.setForTest(true, list) }
        r.typeKeys(typed); r.settle()
        val s = r.strip
        r.close(); rig = null
        return s
    }

    @Test fun `with the switch off the suggestion strip is what it was`() {
        val base = strip("zorkm", false, emptyList())
        assertEquals(base, strip("zorkm", false, listOf("zorkmid")))
        assertFalse(base.contains("zorkmid"))
    }

    @Test fun `with it on the user's frequent word leads the strip through the promoted input`() {
        val withWord = strip("zorkm", true, listOf("zorkmid"))
        assertTrue(withWord.toString(), withWord.contains("zorkmid"))
        val ordinary = strip("hel", true, listOf("zorkmid"))
        val base = strip("hel", false, emptyList())
        assertEquals("a prefix that matches none of the user's words is unchanged", base, ordinary)
    }

    @Test fun `with it on and an empty list nothing changes`() {
        assertEquals(strip("hel", false, emptyList()), strip("hel", true, emptyList()))
    }

    @Test fun `the engine seam is the existing promoted input and the ngram model is not read`() {
        val e = src("NativeTypingEngine.kt")
        assertTrue(e.contains("AnalyticsBoost.matches(w, 3)")); assertTrue(e.contains("promotedOwn + AnalyticsBoost.matches"))
        assertTrue("with the switch off the expression is exactly the old one", e.contains("else promotedOwn"))
        assertFalse(src("NativeSuggest.kt").contains("Analytics")); assertFalse(src("NgramModel.kt").contains("Analytics"))
    }
}
