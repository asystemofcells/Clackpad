package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [KeymapModel] against the SHARED fixtures (`clackpad/keymap-spec/fixtures/cases.json`) that `tests/keymap.test.js` runs
 * against `web-config/shared/keymap.js`. A fixture spells out the exact canonical text, so a rule changed on one side fails
 * the other side's suite. Plain JUnit: the model is Android-free and brings its own JSON reader.
 */
class KeymapModelTest {

    private fun fixtureFile(): File {
        // Gradle runs unit tests from the module directory (clackpad/app); an IDE may run from the repo root.
        val rel = "keymap-spec/fixtures/cases.json"
        return listOf("../$rel", "clackpad/$rel", rel).map(::File).firstOrNull { it.isFile }
            ?: error("cannot find $rel from ${File(".").absolutePath}")
    }

    @Suppress("UNCHECKED_CAST")
    private val cases: List<Map<String, Any?>> =
        (KeymapModel.MiniJson.parse(fixtureFile().readText()) as Map<String, Any?>)["cases"] as List<Map<String, Any?>>

    @Suppress("UNCHECKED_CAST")
    private fun rawOf(c: Map<String, Any?>): String {
        c["raw"]?.let { return it as String }
        (c["raw_repeat"] as Map<String, Any?>?)?.let { r ->
            val n = (r["count"] as Double).toInt()
            return (r["prefix"] as String) + (r["open"] as String).repeat(n) + (r["close"] as String).repeat(n) + (r["suffix"] as String)
        }
        return KeymapModel.MiniJson.write(c["input"])
    }

    @Test
    fun `every shared fixture gives exactly the expected result`() {
        assertTrue("fixture file looks truncated", cases.size >= 50)
        for (c in cases) {
            @Suppress("UNCHECKED_CAST") val e = c["expect"] as Map<String, Any?>
            val r = KeymapModel.parse(rawOf(c))
            val n = c["name"]
            assertEquals("$n: ok", e["ok"], r.ok)
            assertEquals("$n: error", e["error"], r.error)
            assertEquals("$n: repairs", (e["repairs"] as Double).toInt(), r.repairs)
            assertEquals("$n: canonical", e["canonical"], r.canonical)
            (e["unknown"] as? Double)?.let { assertEquals("$n: unknown", it.toInt(), r.unknown) }
            (e["dropped"] as? Double)?.let { assertEquals("$n: dropped", it.toInt(), r.dropped) }
        }
    }

    @Test
    fun `canonical output is a fixed point`() {
        for (c in cases) {
            @Suppress("UNCHECKED_CAST") val e = c["expect"] as Map<String, Any?>
            if (e["ok"] != true) continue
            val again = KeymapModel.parse(e["canonical"] as String)
            assertTrue("${c["name"]}", again.ok)
            assertEquals("${c["name"]}", e["canonical"], again.canonical)
            assertEquals("${c["name"]}", 0, again.repairs)
            assertEquals("${c["name"]}: nothing is dropped the second time", 0, again.dropped)
            assertEquals("${c["name"]}: unknown cells survive a round trip", ((e["unknown"] as? Double)?.toInt() ?: 0), again.unknown)
        }
    }

    @Test
    fun `a future cell kind and future keys survive import then export`() {
        val future = """{"schema":"clackpad-keymap/1","future_top":{"a":[1,2]},"layers":[{"id":"base","rows":null},{"id":"fn","future_layer":"x","rows":[["lt:base:A","to:base"]]}]}"""
        val once = KeymapModel.parse(future)
        assertTrue(once.ok)
        assertEquals(1, once.unknown)
        assertEquals(KeymapModel.Action.Unknown("lt:base:A"), once.keymap!!.layers[1].rows!![0][0])
        val twice = KeymapModel.parse(once.canonical!!)
        assertEquals(once.canonical, twice.canonical)
        assertTrue(once.canonical!!.contains("lt:base:A") && once.canonical!!.contains("future_top") && once.canonical!!.contains("future_layer"))
        assertEquals(KeymapModel.Action.Unknown("lt:base:A"), KeymapModel.resolve(once.keymap!!, 1, 0, 0))
    }

    @Test
    fun `punctuation words match the custom grid's`() {
        assertEquals(KbConfig.CUSTOM_GRID_PUNC_TOKENS, KeymapModel.PUNC_TOKENS)
    }

    @Test
    fun `resolve sends trans to the home layer at the same position`() {
        val raw = """{"schema":"clackpad-keymap/1","layers":[
            {"id":"base","rows":[["Q","W","E","R","T","Y","U","I","O","P"],["A","S","D","F","G","H","J","K","L","bksp"],["Z","X","C","V","B","N","M","shift","space","enter"]]},
            {"id":"fn","rows":[["1","trans","trans"],["trans","to:base"]]}]}"""
        val km = KeymapModel.parse(raw).keymap
        assertNotNull(km)
        assertEquals(KeymapModel.Action.Literal("1"), KeymapModel.resolve(km!!, 1, 0, 0))
        assertEquals(KeymapModel.Action.Letter('W'), KeymapModel.resolve(km, 1, 0, 1))
        assertEquals(KeymapModel.Action.Letter('A'), KeymapModel.resolve(km, 1, 1, 0))
        assertEquals(KeymapModel.Action.Blank, KeymapModel.resolve(km, 1, 5, 0))
        assertEquals(KeymapModel.Action.Letter('Q'), KeymapModel.resolve(km, 0, 0, 0))
    }

    @Test
    fun `hostile input never throws`() {
        for (s in listOf("", "{", "{\"schema\":", "\u0000", "[]", "null", "{\"layers\":" + "[".repeat(5000))) {
            assertTrue(!KeymapModel.parse(s).ok)
        }
    }
}
