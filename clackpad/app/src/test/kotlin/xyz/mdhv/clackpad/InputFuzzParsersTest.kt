package xyz.mdhv.clackpad

import org.json.JSONObject
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Round 30 lane B: the pure parsers must turn any hostile input into a validation result, never an exception or a hang. */
class InputFuzzParsersTest {
    private val valid = ExtTestKit.packageBytes()
    private val minimal = ExtTestKit.packageBytes(ExtTestKit.minimalManifest())

    @Test(timeout = 60_000) fun `manifest survives 10k deep nesting`() {
        for (depth in listOf(600, 10_000)) {
            for (txt in listOf(FuzzKit.nestedArrays(depth), FuzzKit.nestedObjects(depth))) {
                val r = FuzzKit.within(20_000, "manifest depth $depth") { ExtensionManifestParser.parse(txt) }
                assertNull(r.manifest)
            }
        }
    }

    @Test(timeout = 60_000) fun `manifest nested inside an unknown key survives deep nesting`() {
        val txt = ExtTestKit.fullManifest().toString().replaceFirst("\"config\":[", "\"x\":" + FuzzKit.nestedArrays(10_000) + ",\"config\":[")
        FuzzKit.within(20_000, "nested unknown key") { ExtensionManifestParser.parse(txt) }
    }

    @Test(timeout = 60_000) fun `manifest tolerates every wrong type in every known field`() {
        val base = ExtTestKit.fullManifest()
        for (k in base.keys().asSequence().toList()) for (v in FuzzKit.WRONG_TYPES) {
            val o = JSONObject(base.toString())
            if (v == null) o.remove(k) else o.put(k, v)
            FuzzKit.within(10_000, "manifest $k=$v") { ExtensionManifestParser.parse(o.toString()) }
        }
        for (ck in base.getJSONObject("contributes").keys().asSequence().toList()) for (v in FuzzKit.WRONG_TYPES) {
            val o = JSONObject(base.toString())
            o.getJSONObject("contributes").put(ck, v ?: JSONObject.NULL)
            FuzzKit.within(10_000, "contributes $ck=$v") { ExtensionManifestParser.parse(o.toString()) }
        }
    }

    @Test(timeout = 60_000) fun `manifest tolerates nasty strings in every string field`() {
        val base = ExtTestKit.fullManifest().toString()
        val values = Regex("\"([^\"\\\\]{1,40})\"").findAll(base).map { it.groupValues[1] }.distinct().toList().take(80)
        val r = FuzzKit.rng(1)
        for (v in values) for (n in FuzzKit.NASTY_STRINGS.shuffled(r).take(6)) {
            val esc = JSONObject.quote(n).drop(1).dropLast(1)
            FuzzKit.within(10_000, "nasty $v") { ExtensionManifestParser.parse(base.replaceFirst("\"$v\"", "\"$esc\"")) }
        }
    }

    @Test(timeout = 60_000) fun `manifest with duplicate keys and NaN and Infinity does not throw`() {
        for (txt in listOf(
            """{"schema":"clackpad-extension/1","schema":"x","id":"a.b","id":3}""",
            """{"schema":"clackpad-extension/1","minClackpad":NaN}""", """{"minClackpad":Infinity}""",
            """{"minClackpad":-Infinity,"config":[{"key":"a","type":"number","default":NaN,"min":-Infinity,"max":Infinity}]}""",
            """{"minClackpad":1e999}""", """{"minClackpad":99999999999999999999999}""",
        )) FuzzKit.within(10_000, txt) { ExtensionManifestParser.parse(txt) }
    }

    @Test(timeout = 60_000) fun `package reader survives truncation at every offset`() {
        for (b in FuzzKit.truncations(minimal)) assertTrue(FuzzKit.within(10_000, "truncated package") { ExtensionPackageReader.read(b) } is PackageResult.Rejected)
    }

    @Test(timeout = 60_000) fun `package reader survives single byte flips and random bytes`() {
        val r = FuzzKit.rng(2)
        for (b in FuzzKit.flips(valid, r, 3000)) FuzzKit.within(10_000, "flipped package") { ExtensionPackageReader.read(b) }
        for (n in listOf(0, 1, 21, 22, 23, 100, 70_000)) FuzzKit.within(10_000, "random package") { ExtensionPackageReader.read(FuzzKit.randomBytes(r, n)) }
    }

    @Test(timeout = 60_000) fun `package reader refuses a zip bomb and hostile names`() {
        val mj = ExtTestKit.minimalManifest().toString().toByteArray()
        assertTrue(ExtensionPackageReader.read(FuzzKit.zip("extension.json" to mj, "pad.bin" to ByteArray(40 * 1024 * 1024))) is PackageResult.Rejected)
        assertTrue(ExtensionPackageReader.read(FuzzKit.zip(*(0 until 300).map { "f$it.txt" to ByteArray(1) }.toTypedArray())) is PackageResult.Rejected)
        for (n in listOf("../x", "/abs", "a/../../b", "a\\b", "C:/x", "a\u0000b", "x".repeat(500), "a//b", "./a", "lib.so", "A.DEX", "\u202Efdp.exe")) {
            assertTrue("name $n", ExtensionPackageReader.read(FuzzKit.zip("extension.json" to mj, n to ByteArray(3))) is PackageResult.Rejected)
        }
    }

    @Test(timeout = 60_000) fun `theme parser survives hostile json and bundles`() {
        val r = FuzzKit.rng(3)
        val t = """{"format":"clackpad-theme/1","id":"dusk","name":"Dusk","palette":{"accent":"#FFA43D"}}"""
        for (txt in listOf(FuzzKit.nestedArrays(10_000), FuzzKit.nestedObjects(10_000), "", "{", "null", "[]", "\"x\"", "NaN"))
            FuzzKit.within(20_000, "theme json") { ThemeParser.parseJson(txt) }
        for (b in FuzzKit.truncations(t.toByteArray())) ThemeParser.parseBundle(b)
        for (b in FuzzKit.flips(t.toByteArray(), r, 1500)) ThemeParser.parseBundle(b)
        val zipped = FuzzKit.zip("theme.json" to t.toByteArray())
        for (b in FuzzKit.truncations(zipped)) FuzzKit.within(10_000, "truncated bundle") { ThemeParser.parseBundle(b) }
        for (b in FuzzKit.flips(zipped, r, 1500)) FuzzKit.within(10_000, "flipped bundle") { ThemeParser.parseBundle(b) }
        assertNull(ThemeParser.parseBundle(FuzzKit.zip("theme.json" to ByteArray(30 * 1024 * 1024))).pack)
        for (k in JSONObject(t).keys().asSequence().toList()) for (v in FuzzKit.WRONG_TYPES) {
            val c = JSONObject(t); c.put(k, v ?: JSONObject.NULL); ThemeParser.parseJson(c.toString())
        }
        for (k in listOf("accent", "bg", "x")) for (v in FuzzKit.NASTY_STRINGS) ThemeParser.parseJson(JSONObject(t).also { it.getJSONObject("palette").put(k, v) }.toString())
    }

    @Test(timeout = 60_000) fun `dtcg converter survives hostile tokens`() {
        for (txt in listOf(FuzzKit.nestedObjects(10_000), "", "[]", """{"a":{"${'$'}value":"#zzz"}}""", """{"a":{"${'$'}value":"{a}"}}""", """{"a":{"${'$'}value":"{b}"},"b":{"${'$'}value":"{a}"}}"""))
            for (m in listOf("", "{}", "x", """{"accent":"a"}""", FuzzKit.nestedObjects(10_000)))
                FuzzKit.within(20_000, "dtcg") { ThemeDtcg.convert(txt, m) }
    }

    @Test(timeout = 60_000) fun `catalog parse survives hostile index`() {
        val good = """{"schema":"clackpad-extensions/1","extensions":[]}"""
        for (txt in listOf(FuzzKit.nestedArrays(10_000), FuzzKit.nestedObjects(10_000), "", "null", "{\"extensions\":5}", good))
            FuzzKit.within(20_000, "catalog") { CatalogClient.parse(txt) }
        for (b in FuzzKit.flips(good.toByteArray(), FuzzKit.rng(4), 500)) CatalogClient.parse(String(b))
    }

    @Test fun `isNewer never throws on junk versions`() {
        for (a in FuzzKit.NASTY_STRINGS + "99999999999999999999.1.1" + "1.2.3-") for (b in FuzzKit.NASTY_STRINGS) CatalogClient.isNewer(a, b)
    }
}
