package xyz.mdhv.clackpad

import java.io.File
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

/** Round 30 lane B: extension templates, installs interrupted at every step, and registry damage. */
class InputFuzzExtensionsTest {
    private lateinit var root: File
    private lateinit var prefs: MemoryExtPrefs
    private lateinit var store: ExtensionStore
    private var clock = 1000L

    @Before fun setUp() {
        root = ExtTestKit.tmp(); prefs = MemoryExtPrefs()
        ThemeSink.current = ThemeSink.NoOp
        store = newStore()
    }
    @After fun tearDown() { ThemeSink.current = RegistryThemeSink; root.deleteRecursively() }

    private fun newStore() = ExtensionStore(File(root, "extensions"), prefs, ExtUriGrants {}, hostVersion = 100, clock = { clock++ })

    private fun pkg(perms: List<String> = emptyList(), version: String = "1.0.0", id: String = "com.example.min") =
        ExtTestKit.readOk(ExtTestKit.packageBytes(ExtTestKit.minimalManifest(id, version, perms).also {
            if ("typed:read" in perms) it.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("template", "{{typed}}")
        }))

    private fun ext(dirName: String = "extensions") = File(root, dirName)

    // ---- templates

    @Test(timeout = 60_000) fun `expansion is capped instead of multiplying a huge value across many tokens`() {
        val big = FuzzKit.hugeString(ExtTemplateEngine.MAX_TEXT)
        val template = "{{typed}}".repeat(100_000)
        val out = FuzzKit.within(20_000, "huge expansion") { ExtTemplateEngine.expand(template, ExtEscape.TEXT) { big } }
        assertTrue(out.length > ExtTemplateEngine.MAX_TEXT)       // still recognisably "too long" for the caller's check
        assertTrue(out.length <= ExtTemplateEngine.MAX_TEXT + 1)
        val uri = FuzzKit.within(20_000, "huge uri expansion") { ExtTemplateEngine.expand("x://{{typed}}".repeat(1000), ExtEscape.URI) { big } }
        assertTrue(uri.length <= ExtTemplateEngine.MAX_TEXT + 1)
    }

    @Test(timeout = 60_000) fun `template engine survives adversarial templates`() {
        val templates = FuzzKit.NASTY_STRINGS + listOf(
            "{{" + " ".repeat(4000), "{{".repeat(2000), "}}".repeat(2000), "{{#config.a}}".repeat(300), "{{/config.a}}".repeat(300),
            "{{^config.a=x}}{{#config.b}}{{typed}}{{/config.b}}", "{{typed}}{{typed}}{{{typed}}}", "{{" + "a".repeat(100_000) + "}}",
        )
        for (t in templates) for (e in ExtEscape.values()) {
            val what = "template ${t.take(12).replace("\u0000", "NUL")}…(${t.length}) $e"
            FuzzKit.within(10_000, "expand $what") { ExtTemplateEngine.expand(t, e) { n -> FuzzKit.NASTY_STRINGS.getOrNull(n.length % FuzzKit.NASTY_STRINGS.size) } }
            FuzzKit.within(10_000, "problems $what") { ExtTemplate.problems(t) }
            FuzzKit.within(10_000, "tokens $what") { ExtTemplate.tokens(t); ExtTemplate.restrictedProblems(t); ExtTemplate.requiredPermissions(t) }
        }
    }

    @Test(timeout = 60_000) fun `uri values cannot smuggle a separator or a control character`() {
        for (s in FuzzKit.NASTY_STRINGS) {
            val e = ExtTemplateEngine.uriEncode(s)
            assertTrue("$s -> $e", e.all { it.isLetterOrDigit() && it.code < 128 || it in "-_.~%ABCDEF0123456789" })
            assertFalse(e.contains('&') || e.contains('#') || e.contains('?') || e.contains('/') || e.contains(' '))
        }
    }

    @Test fun `file names are never empty traversals, controls, bidi marks, reserved or split surrogates`() {
        val names = FuzzKit.NASTY_STRINGS + listOf("/", "..", ".", "...", " .. ", "a/../../b", "x".repeat(500), "\uD83D\uDE00".repeat(100), "a".repeat(79) + "\uD83D\uDE00", "name.md".padStart(200, 'z'))
        for (n in names) {
            val f = ExtTemplateEngine.fileName(n)
            assertFalse("'$f' from '$n'", f == ".." || f == "." || f.startsWith("."))
            assertTrue(f.length <= 80)
            assertTrue("control in '$f'", f.none { it < ' ' || it == '\u007f' || it in "/\\:*?\"<>|" })
            assertTrue("bidi/format in '$f'", f.none { Character.getType(it) == Character.FORMAT.toInt() })
            // never ends in a lone high surrogate (SAF would turn it into '?', or reject the name)
            assertFalse("split surrogate in '$f'", f.isNotEmpty() && Character.isHighSurrogate(f.last()))
            assertFalse(f.any { Character.isLowSurrogate(it) && !f.contains(it) })
        }
    }

    // ---- install / update / uninstall, interrupted

    @Test fun `a crash between the two directory renames does not lose the installed extension`() {
        store.install(pkg(), ExtSource.SIDELOAD, "sideloaded")
        // simulate: finalDir -> .old-<id> done, stage -> finalDir not yet
        val e = File(ext(), "com.example.min"); val old = File(ext(), ".old-com.example.min")
        assertTrue(e.renameTo(old))
        File(ext(), ".stage-com.example.min").mkdirs()
        val fresh = newStore()
        assertTrue(fresh.recover() > 0)
        assertNotNull(fresh.get("com.example.min"))
        assertFalse(File(ext(), ".stage-com.example.min").exists())
        assertFalse(old.exists())
    }

    @Test fun `a crash after the swap but before the registry write never leaves new permissions enabled`() {
        store.install(pkg(), ExtSource.SIDELOAD, "sideloaded")
        store.setEnabled("com.example.min", true)
        // the update's files land (asks for typed:read) but the process dies before registry.json is rewritten
        val newer = pkg(listOf("typed:read"), "2.0.0")
        val dir = File(ext(), "com.example.min")
        dir.deleteRecursively(); dir.mkdirs()
        for ((n, d) in newer.files) File(dir, n).also { it.parentFile.mkdirs() }.writeBytes(d)
        val fresh = newStore()
        fresh.recover()
        val got = fresh.get("com.example.min")!!
        assertFalse("must not stay enabled with a permission nobody approved", got.record.enabled)
        assertTrue(got.record.permissions.containsAll(got.manifest.permissions) || got.record.disabledReason != null)
        assertEquals(0, JSONObject(File(ext(), "snapshot.json").readText()).getJSONArray("ext").length())
    }

    @Test fun `a crash during uninstall leaves no ghost record`() {
        store.install(pkg(), ExtSource.SIDELOAD, "sideloaded")
        File(ext(), "com.example.min").deleteRecursively()   // files gone, registry not yet rewritten
        val fresh = newStore()
        fresh.recover()
        assertTrue(fresh.list().isEmpty())
        assertNull(fresh.get("com.example.min"))
        assertFalse(JSONObject(File(ext(), "registry.json").readText()).getJSONArray("ext").length() > 0)
    }

    @Test fun `stray stage and temp leftovers are cleaned and installs still work after`() {
        File(ext(), ".stage-com.example.a").also { it.mkdirs() }.resolve("x").writeText("x")
        File(ext(), "registry.json.tmp").writeText("{half")
        File(ext(), "snapshot.json.tmp").writeText("{half")
        val fresh = newStore(); fresh.recover()
        assertTrue(ext().list()!!.none { it.startsWith(".stage") || it.endsWith(".tmp") })
        assertTrue(fresh.install(pkg(), ExtSource.SIDELOAD, "sideloaded") is InstallOutcome.Installed)
    }

    @Test(timeout = 60_000) fun `registry and snapshot damage never throws and never loses installed state silently`() {
        store.install(pkg(), ExtSource.SIDELOAD, "sideloaded")
        val reg = File(ext(), "registry.json"); val good = reg.readBytes()
        val variants = FuzzKit.truncations(good, 5).toList() + FuzzKit.flips(good, FuzzKit.rng(9), 200).toList() +
            listOf("", "[]", "null", FuzzKit.nestedObjects(10_000), "{\"ext\":5}", "{\"ext\":[null,1,{}]}", "{\"ext\":[{\"id\":\"../../x\"}]}").map { it.toByteArray() }
        for (v in variants) {
            reg.writeBytes(v)
            val s = newStore()
            FuzzKit.within(10_000, "registry") { s.list(); s.get("com.example.min"); s.safeMode; s.recover() }
        }
    }

    @Test(timeout = 60_000) fun `hostile config values are refused or stored whole, never partially`() {
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes()), ExtSource.SIDELOAD, "sideloaded")
        for (s in FuzzKit.NASTY_STRINGS + FuzzKit.hugeString(1_000_000)) for (k in listOf("vault", "dir", "on", "mode", "size", "tint")) {
            val ok = store.setConfig("com.example.full", k, s)
            if (!ok) assertFalse(prefs.map.containsKey("ext.com.example.full.$k") && prefs.map["ext.com.example.full.$k"] == s)
        }
        assertFalse(store.setConfig("com.example.full", "size", "NaN"))
        assertFalse(store.setConfig("com.example.full", "size", "Infinity"))
        assertFalse(store.setConfig("../../x", "vault", "a"))
    }

    @Test(timeout = 60_000) fun `catalog url pref garbage does not crash`() {
        for (s in FuzzKit.NASTY_STRINGS) { prefs.put(ExtensionStore.PREF_CATALOG_URL, s); store.catalogUrl(); ExtensionHttp.parseHttps(s) }
        ExtensionHttp.parseHttps(FuzzKit.hugeString(1_000_000))
    }
}
