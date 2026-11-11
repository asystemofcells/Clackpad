package xyz.mdhv.clackpad

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sandbox's whole "network" and the bridge's whole API surface, as pure logic. */
class ExtensionPageBridgeTest {
    private fun dir(): File {
        val d = ExtTestKit.tmp()
        File(d, "pages").mkdirs()
        File(d, "pages/a.html").writeText("<!doctype html><html><head><title>x</title></head><body>a</body></html>")
        File(d, "pages/a.js").writeText("1"); File(d, "pages/a.dat").writeText("secret"); File(d, "extension.json").writeText("{}")
        File(d, "pages/x.PNG").writeBytes(ExtTestKit.PNG)
        File(d.parentFile, "outside.txt").writeText("outside")
        return d
    }
    private val id = "com.example.full"
    private val base = "https://ext-com.example.full.clackpad.local"

    @Test fun `serves the package's own files with a strict csp`() {
        val s = ExtensionPageSandbox(id, dir())
        val r = s.respond("$base/pages/a.html")
        assertEquals(200, r.status); assertEquals("text/html", r.mime)
        assertTrue(r.headers["Content-Security-Policy"]!!.contains("connect-src 'none'"))
        assertTrue(r.headers["Content-Security-Policy"]!!.contains("script-src 'self'"))
        assertFalse(r.headers["Content-Security-Policy"]!!.contains("unsafe-eval"))
        assertEquals("nosniff", r.headers["X-Content-Type-Options"])
        val html = String(r.body)
        assertTrue(html.contains("<head><script src=\"/__clackpad__/bridge.js\"></script>"))
        assertEquals(200, s.respond("$base/pages/a.js").status)
        assertEquals("image/png", s.respond("$base/pages/x.PNG").mime)
    }

    @Test fun `everything else is 403`() {
        val s = ExtensionPageSandbox(id, dir())
        for (u in listOf(
            "https://example.com/", "http://ext-com.example.full.clackpad.local/pages/a.html", "https://ext-com.example.other.clackpad.local/pages/a.html",
            "https://ext-com.example.full.clackpad.local:8443/pages/a.html", "https://user@ext-com.example.full.clackpad.local/pages/a.html",
            "file:///etc/passwd", "content://x/y", "https://evil.test/https://ext-com.example.full.clackpad.local/", "javascript:alert(1)", "data:text/html,x", "not a url", ""))
            assertEquals(u, 403, s.respond(u).status)
    }

    @Test fun `file types, the manifest and traversal`() {
        val d = dir(); val s = ExtensionPageSandbox(id, d)
        assertEquals(403, s.respond("$base/pages/a.dat").status)          // not a served type
        assertEquals(404, s.respond("$base/extension.json").status)       // json is a type, but the manifest is never served
        assertEquals(404, s.respond("$base/pages/missing.js").status)
        assertEquals(404, s.respond("$base/../outside.txt").status.let { if (it == 403) 404 else it })
        assertTrue(s.respond("$base/pages/../../outside.txt").status in listOf(403, 404))
        assertTrue(s.respond("$base/%2e%2e/outside.txt").status in listOf(403, 404))
        assertTrue(s.respond("$base/pages/").status in listOf(403, 404))
    }

    @Test fun `the bridge shim is served and exposes only the documented api`() {
        val r = ExtensionPageSandbox(id, dir()).respond("$base/__clackpad__/bridge.js")
        assertEquals(200, r.status)
        val js = String(r.body)
        for (m in listOf("getConfig", "setConfig", "runAction", "toast", "notes", "clipboard", "net")) assertTrue(m, js.contains(m))
        for (bad in listOf("eval(", "XMLHttpRequest", "localStorage", "document.cookie")) assertFalse(bad, js.contains(bad))
        assertTrue(js.contains("Object.freeze"))
    }

    @Test fun `navigation stays on the page origin`() {
        val s = ExtensionPageSandbox(id, dir())
        assertTrue(s.isOwnOrigin("$base/pages/a.html")); assertFalse(s.isOwnOrigin("https://example.com")); assertFalse(s.isOwnOrigin("intent://x"))
    }

    @Test fun `injection without a head tag`() {
        assertEquals("<script src=\"/__clackpad__/bridge.js\"></script><p>x</p>", ExtensionPageSandbox(id, ExtTestKit.tmp()).inject("<p>x</p>"))
    }

    // ── bridge
    private class Rig(perms: List<String>, touched: Boolean = true, fetchResult: TransportResult = TransportResult.Ok("hello".toByteArray())) {
        val env = ExtTestKit.FakeEnv()
        var now = 0L
        val gate = GestureGate(1500) { now }
        val notes = ArrayList<Pair<String, String>>(); val configs = HashMap<String, String>(); val toasts = ArrayList<String>()
        val fetched = ArrayList<Pair<String, Set<String>>>(); var clipWrites = ArrayList<String>(); var outcomes = ArrayList<Boolean>()
        init { if (touched) gate.markTouch() }
        val manifest: JSONObject = ExtTestKit.fullManifest().also { m -> m.put("permissions", org.json.JSONArray(perms)); m.getJSONObject("contributes").remove("suggestionSurface") }
        val ext = ExtTestKit.live(JSONObject(manifest.toString().let { it }).also { fixPerms(it, perms) })
        val bridge = ExtensionPageBridge(ext, gate, ActionRunner(env),
            setConfig = { k, v -> configs[k] = v; true }, currentConfig = { mapOf("vault" to "V") },
            createNote = { t, b -> notes += t to b; true }, clipboardRead = { "clip" }, clipboardWrite = { clipWrites += it; true },
            toast = { toasts += it }, fetch = { u, h -> fetched += u to h; fetchResult }, onOutcome = { ok, _ -> outcomes += ok })
        private fun fixPerms(m: JSONObject, p: List<String>) {
            // keep the manifest valid whatever the permissions: drop the contributions that need the ones we withhold
            val c = m.getJSONObject("contributes"); val a = c.getJSONArray("action"); val keep = org.json.JSONArray()
            for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.getString("id") in setOf("pg")) keep.put(o) }
            c.put("action", keep); c.remove("toolsTab"); m.remove("config"); c.remove("settingsPage")
            m.put("config", org.json.JSONArray("""[{"key":"vault","type":"text","label":"V"},{"key":"dir","type":"folder","label":"D"}]"""))
            m.put("permissions", org.json.JSONArray(p))
        }
    }

    private fun reply(r: BridgeReply): JSONObject = JSONObject(r.json)

    @Test fun `config round trip and folders are off limits to the page`() {
        val rig = Rig(emptyList())
        assertEquals("V", reply(rig.bridge.dispatch("getConfig", "{}")).getJSONObject("v").getString("vault"))
        assertTrue(rig.bridge.dispatch("setConfig", """{"key":"vault","value":"X"}""").ok); assertEquals("X", rig.configs["vault"])
        val f = rig.bridge.dispatch("setConfig", """{"key":"dir","value":"content://evil"}""")
        assertFalse(f.ok); assertFalse(rig.configs.containsKey("dir"))
    }

    @Test fun `acting calls need a fresh tap`() {
        val rig = Rig(listOf("clipboard", "notes:write"), touched = false)
        for ((m, a) in listOf("clipboard.read" to "{}", "clipboard.write" to """{"text":"x"}""", "notes.create" to """{"body":"x"}""", "runAction" to """{"name":"pg"}""", "net.fetch" to """{"url":"https://api.example.com/x"}""")) {
            val r = rig.bridge.dispatch(m, a); assertFalse(m, r.ok); assertTrue(m, r.json.contains("needs a tap"))
        }
        rig.gate.markTouch()
        assertTrue(rig.bridge.dispatch("clipboard.read", "{}").ok)
        rig.now = 2000                                       // the tap is stale after 1.5 s
        assertFalse(rig.bridge.dispatch("clipboard.read", "{}").ok)
        // non-acting calls never need one
        assertTrue(rig.bridge.dispatch("getConfig", "{}").ok); assertTrue(rig.bridge.dispatch("toast", """{"text":"hi"}""").ok)
        assertEquals(listOf("hi"), rig.toasts)
    }

    @Test fun `clipboard and notes need their permissions`() {
        val none = Rig(emptyList())
        assertFalse(none.bridge.dispatch("clipboard.read", "{}").ok); assertFalse(none.bridge.dispatch("clipboard.write", """{"text":"x"}""").ok)
        assertFalse(none.bridge.dispatch("notes.create", """{"title":"t","body":"b"}""").ok); assertTrue(none.notes.isEmpty())
        val all = Rig(listOf("clipboard", "notes:write"))
        assertEquals("clip", reply(all.bridge.dispatch("clipboard.read", "{}")).getString("v"))
        assertTrue(all.bridge.dispatch("clipboard.write", """{"text":"x"}""").ok); assertEquals(listOf("x"), all.clipWrites)
        assertTrue(all.bridge.dispatch("notes.create", """{"title":"T","body":"B"}""").ok); assertEquals(listOf("T" to "B"), all.notes)
        assertFalse(all.bridge.dispatch("notes.create", """{"title":"T","body":"  "}""").ok)
    }

    @Test fun `fetch only reaches declared hosts`() {
        val rig = Rig(listOf("net:api.example.com"))
        val ok = rig.bridge.dispatch("net.fetch", """{"url":"https://api.example.com/v1?q=1"}""")
        assertTrue(ok.ok); assertEquals("hello", reply(ok).getJSONObject("v").getString("text"))
        assertEquals(setOf("api.example.com"), rig.fetched.single().second)
        for (u in listOf("https://evil.example.com/", "http://api.example.com/", "https://api.example.com.evil.test/", "https://sub.api.example.com/", "https://user@api.example.com/", "ftp://api.example.com/"))
            assertFalse(u, rig.bridge.dispatch("net.fetch", """{"url":"$u"}""").ok)
        assertEquals(1, rig.fetched.size)
        assertFalse(Rig(emptyList()).bridge.dispatch("net.fetch", """{"url":"https://api.example.com/"}""").ok)
    }

    @Test fun `runAction runs declared actions with no typed text`() {
        val rig = Rig(emptyList())
        assertTrue(rig.bridge.dispatch("runAction", """{"name":"pg","params":{"a":"b"}}""").ok)
        assertEquals("com.example.full" to "pages/a.html", rig.env.pages.single()); assertEquals(listOf(true), rig.outcomes)
        assertFalse(rig.bridge.dispatch("runAction", """{"name":"nope"}""").ok)
    }

    @Test fun `unknown methods and bad arguments are refused`() {
        val rig = Rig(emptyList())
        assertFalse(rig.bridge.dispatch("eval", "{}").ok); assertFalse(rig.bridge.dispatch("getTypedText", "{}").ok); assertFalse(rig.bridge.dispatch("getConfig", "not json").ok)
        assertFalse(rig.bridge.dispatch("__proto__", "{}").ok)
    }

    @Test fun `gesture gate window`() {
        var t = 0L; val g = GestureGate(100) { t }
        assertFalse(g.fresh()); g.markTouch(); assertTrue(g.fresh()); t = 101; assertFalse(g.fresh())
    }
}
