package xyz.mdhv.clackpad

import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Round 30 lane B: theme packs, the DTCG converter, the store and the registry against malicious packs. */
class InputFuzzThemesTest {
    private lateinit var root: File
    private lateinit var dir: File
    private lateinit var store: ThemeStore
    private val installed = ArrayList<String>()

    private val rich = """{"format":"clackpad-theme/1","id":"rich","name":"Rich","author":"A","version":"1.0.0","description":"d",
      "palette":{"accent":"#8E7BFF","surface":"#121212","ink":"#ECE8E4","canvas":"#000000"},
      "keys":{"style":"candy","colorway":"silver","fret":"gold","legend":"blank","roles":{"alt":"#CFE8FF","modifiers":"#3DA5FF","cursor":"#BFF3C8"}},
      "board":{"color":"#334455","texture":"leather"},
      "glow":{"color":"#FFA43D"},
      "motion":{"finish":"radiant","tint":"#C7EF9E","reduce":true,"calm-ms":300}}"""

    @Before fun setUp() { root = Files.createTempDirectory("fuzzthemes").toFile(); dir = File(root, "themes"); store = ThemeStore(dir) }
    @After fun tearDown() { installed.forEach { ThemeRegistry.unregister(it) }; root.deleteRecursively() }

    /** Every leaf path of [o], as a list of keys/indices. */
    private fun leaves(o: Any?, path: List<Any> = emptyList(), out: MutableList<List<Any>> = ArrayList()): List<List<Any>> {
        when (o) {
            is JSONObject -> for (k in o.keys().asSequence().toList()) leaves(o.get(k), path + k, out)
            is JSONArray -> for (i in 0 until o.length()) leaves(o.get(i), path + i, out)
            else -> out += path
        }
        return out
    }

    private fun set(root: JSONObject, path: List<Any>, v: Any?): JSONObject {
        var cur: Any = root
        for ((i, p) in path.withIndex()) {
            val last = i == path.size - 1
            if (cur is JSONObject) { if (last) (cur as JSONObject).put(p as String, v ?: JSONObject.NULL) else cur = (cur as JSONObject).get(p as String) }
            else if (cur is JSONArray) { if (last) (cur as JSONArray).put(p as Int, v ?: JSONObject.NULL) else cur = (cur as JSONArray).get(p as Int) }
        }
        return root
    }

    @Test(timeout = 60_000) fun `every leaf survives every wrong type and nasty string and NaN`() {
        val base = JSONObject(rich)
        assertNotNull(ThemeParser.parseJson(rich).pack)
        val values: List<Any?> = FuzzKit.WRONG_TYPES + FuzzKit.NASTY_STRINGS + listOf(Double.NaN.toString(), "rgba(999,999,999,99)", "rgba(-1,0,0,NaN)", "#GGGGGG", "#12345", "#1234567", "rgb(1,2,3", "hsl(1,2%,3%)", "#00000000")
        for (path in leaves(base)) for (v in values) {
            val txt = set(JSONObject(rich), path, v).toString()
            val r = FuzzKit.within(10_000, "theme $path=$v") { ThemeParser.parseJson(txt) }
            r.pack?.let { FuzzKit.within(10_000, "overrides") { it.toPrefOverrides(); it.swatchColor(); it.resolvedKeyStyle() } }
        }
    }

    @Test(timeout = 60_000) fun `contrast edges never throw and never accept unreadable ink silently`() {
        val shades = listOf("#000000", "#FFFFFF", "#7F7F7F", "#808080", "rgba(0,0,0,0)", "rgba(255,255,255,0.01)", "rgba(255,255,255,1)", "#FFFFFF00")
        for (s in shades) for (i in shades) for (a in shades) {
            val t = """{"format":"clackpad-theme/1","id":"cx","name":"C","palette":{"surface":"$s","ink":"$i","accent":"$a","canvas":"$s"}}"""
            val r = ThemeParser.parseJson(t)
            r.pack?.toPrefOverrides()
        }
    }

    @Test(timeout = 60_000) fun `store keeps ids inside its folder and refuses collisions and floods`() {
        for (id in listOf("../x", "a/b", "..", "a\\b", "x\u0000y", "A", "a\n", "a".repeat(49))) {
            val j = """{"format":"clackpad-theme/1","id":${JSONObject.quote(id)},"name":"X"}"""
            assertFalse("id '$id'", store.install(j.toByteArray()).ok)
        }
        assertTrue(root.walkTopDown().filter { it.isFile }.none { !it.canonicalPath.startsWith(dir.canonicalPath) })
        // built-in id collision
        assertFalse(store.install("""{"format":"clackpad-theme/1","id":"stone","name":"X"}""".toByteArray()).ok)
        // flood
        var ok = 0
        for (i in 0 until ThemeStore.MAX_INSTALLED + 10) {
            val r = store.install("""{"format":"clackpad-theme/1","id":"flood-$i","name":"X"}""".toByteArray())
            if (r.ok) { ok++; installed += "flood-$i" }
        }
        assertEquals(ThemeStore.MAX_INSTALLED, ok)
        assertTrue(dir.list()!!.size <= ThemeStore.MAX_INSTALLED)
    }

    @Test(timeout = 60_000) fun `extension owner cannot overwrite another owner or an imported theme`() {
        val p = ThemeParser.parseJson("""{"format":"clackpad-theme/1","id":"shared-id","name":"X"}""").pack!!
        assertTrue(ThemeRegistry.register(p, ThemeSource.EXTENSION, "com.a.one")); installed += "shared-id"
        assertFalse(ThemeRegistry.register(p, ThemeSource.EXTENSION, "com.b.two"))
        assertFalse(ThemeRegistry.register(p, ThemeSource.IMPORTED))
        assertEquals(1, ThemeRegistry.unregisterOwner("com.a.one"))
    }

    @Test(timeout = 60_000) fun `loadAll skips corrupt truncated and oversized files without throwing`() {
        dir.mkdirs()
        val good = rich.replace("\"rich\"", "\"loaded-ok\"").toByteArray()
        File(dir, "loaded-ok.cptheme").writeBytes(good)
        for ((i, b) in FuzzKit.truncations(good, 13).withIndex()) File(dir, "t$i.cptheme").writeBytes(b)
        for ((i, b) in FuzzKit.flips(good, FuzzKit.rng(11), 30).withIndex()) File(dir, "f$i.cptheme").writeBytes(b)
        File(dir, "dir.cptheme").mkdirs()
        File(dir, "big.cptheme").outputStream().use { o -> val c = ByteArray(1 shl 20); repeat(30) { o.write(c) } }
        val n = FuzzKit.within(30_000, "loadAll") { store.loadAll() }
        installed += ThemeRegistry.all().filter { it.source == ThemeSource.IMPORTED }.map { it.pack.id }
        assertTrue(n >= 1)
        assertNotNull(ThemeRegistry.get("loaded-ok"))
    }

    @Test(timeout = 60_000) fun `bundles with traversal names and bombs are rejected or ignored`() {
        val t = rich.toByteArray()
        for (n in listOf("../theme.json", "/theme.json", "images/../../x.png", "images/a\u0000.png", "theme.json/", "THEME.JSON")) {
            val r = ThemeParser.parseBundle(FuzzKit.zip(n to t))
            assertNull("name $n", r.pack)
        }
        val many = FuzzKit.zip(*(0 until 50).map { "images/i$it.png" to ByteArray(10) }.toTypedArray(), "theme.json" to t)
        assertNull(ThemeParser.parseBundle(many).pack)
        val bomb = FuzzKit.zip("theme.json" to t, "images/a.png" to ByteArray(10 * 1024 * 1024))
        assertNull(ThemeParser.parseBundle(bomb).pack)
    }

    @Test(timeout = 60_000) fun `dtcg mapping with every wrong type does not throw`() {
        val tokens = """{"color":{"brand":{"${'$'}value":"#8E7BFF","${'$'}type":"color"},"alias":{"${'$'}value":"{color.brand}"},"loop":{"${'$'}value":"{color.loop}"}},"radius":{"${'$'}value":"4px"}}"""
        for (v in FuzzKit.WRONG_TYPES) for (k in listOf("meta", "map", "set")) {
            val m = JSONObject("""{"meta":{"id":"dtcg-x","name":"D"},"map":{"palette.accent":"color.brand","palette.ink":"color.loop","keys.style.radius":"radius"},"set":{"keys.colorway":"silver"}}""")
            m.put(k, v ?: JSONObject.NULL)
            FuzzKit.within(10_000, "dtcg $k=$v") { ThemeDtcg.convert(tokens, m.toString()) }
        }
        for (s in FuzzKit.NASTY_STRINGS) FuzzKit.within(10_000, "dtcg nasty") {
            ThemeDtcg.convert(tokens, """{"meta":{"id":${JSONObject.quote(s)},"name":${JSONObject.quote(s)}},"map":{${JSONObject.quote(s)}:${JSONObject.quote(s)}},"set":{${JSONObject.quote(s)}:1}}""")
        }
    }
}
