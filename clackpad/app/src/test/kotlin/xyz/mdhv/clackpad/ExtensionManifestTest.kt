package xyz.mdhv.clackpad

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The strict manifest validator: the golden manifest parses, the SDK starter parses, and each malformed variant is refused with a pointed message. */
class ExtensionManifestTest {

    private fun mutate(f: (JSONObject) -> Unit): ManifestResult {
        val o = ExtTestKit.fullManifest(); f(o); return ExtTestKit.parse(o)
    }

    private fun assertRejected(r: ManifestResult, vararg fragments: String) {
        assertFalse("expected rejection", r.ok)
        assertNull(r.manifest)
        val text = r.issues.joinToString(" | ")
        for (f in fragments) assertTrue("'$f' not in: $text", text.contains(f))
    }

    @Test fun `the golden manifest parses with every contribution`() {
        val r = ExtTestKit.parse(ExtTestKit.fullManifest())
        assertTrue(r.issues.toString(), r.ok)
        val m = r.manifest!!
        assertEquals("com.example.full", m.id)
        assertEquals(8, m.permissions.size)
        assertEquals(7, m.config.size)                 // 6 + the settingsPage field
        assertEquals(6, m.actions.size)
        assertEquals(1, m.toolsTabs.size)
        assertEquals(1, m.suggestionSurfaces.size)
        assertEquals(listOf(0, 1), m.suggestionSurfaces[0].placement)
        assertEquals("both", m.suggestionSurfaces[0].gesture)
        assertEquals(1, m.themes.size)
        assertEquals("Completa", m.displayName("es-MX"))
        assertEquals("Full", m.displayName("fr"))
        assertEquals(listOf("icon.png", "themes/dusk.json", "pages/a.html"), m.referencedFiles)
    }

    @Test fun `the sdk hello starter is a valid extension`() {
        val f = File("../extensions-sdk/templates/hello/extension.json")
        assertTrue("run from clackpad/app: ${f.absolutePath}", f.isFile)
        val r = ExtensionManifestParser.parse(f.readText(), 100)
        assertTrue(r.issues.toString(), r.ok)
    }

    @Test fun `the minimal manifest is valid`() = assertTrue(ExtTestKit.parse(ExtTestKit.minimalManifest()).ok)

    @Test fun `not json and oversize`() {
        assertRejected(ExtensionManifestParser.parse("{nope"), "not valid JSON")
        assertRejected(ExtensionManifestParser.parse("x".repeat(300_000)), "larger than 256 KB")
        assertRejected(ExtensionManifestParser.parse("[]"), "not valid JSON")
    }

    @Test fun `identity fields`() {
        assertRejected(mutate { it.put("schema", "clackpad-extension/2") }, "schema")
        assertRejected(mutate { it.remove("schema") }, "schema: is required")
        for (bad in listOf("Hello", "hello", "com.Example.x", "com..x", ".com.x", "com.x.", "com.ex ample.x", "1com.x", "com.x/y", "a".repeat(70) + ".b"))
            assertRejected(mutate { it.put("id", bad) }, "id")
        for (bad in listOf("1", "1.0", "1.0.0.0", "01.0.0", "v1.0.0", "1.0.0+build5", "1.0.0-", "", "latest"))
            assertRejected(mutate { it.put("version", bad) }, "version")
        assertRejected(mutate { it.put("name", "x".repeat(41)) }, "name: longer than 40")
        assertRejected(mutate { it.put("name", "   ") }, "name")
        assertRejected(mutate { it.put("description", "x".repeat(141)) }, "description")
        assertRejected(mutate { it.put("author", 5) }, "author: must be a string")
        assertRejected(mutate { it.put("homepage", "http://example.com") }, "https")
        assertRejected(mutate { it.put("name", "a\u0001b") }, "control characters")
        assertRejected(mutate { it.put("extra", 1) }, "extra: unknown key")
    }

    @Test fun `minClackpad is checked against the host`() {
        assertRejected(mutate { it.put("minClackpad", 0) }, "minClackpad")
        assertRejected(mutate { it.put("minClackpad", "10") }, "minClackpad")
        assertRejected(mutate { it.put("minClackpad", 999) }, "needs Clackpad build 999")
        assertRejected(mutate { it.remove("minClackpad") }, "minClackpad: is required")
    }

    @Test fun `icon must be a safe png path`() {
        for (bad in listOf("../icon.png", "/icon.png", "a\\b.png", "icon.jpg", "a//b.png", "./icon.png", "c:/x.png"))
            assertRejected(mutate { it.put("icon", bad) }, "icon")
    }

    @Test fun `permissions`() {
        assertRejected(mutate { it.put("permissions", JSONArray(listOf("typed:read", "root"))) }, "unknown permission \"root\"")
        assertRejected(mutate { it.put("permissions", JSONArray(listOf("uri:file"))) }, "unknown permission")
        assertRejected(mutate { it.put("permissions", JSONArray(listOf("uri:"))) }, "unknown permission")
        assertRejected(mutate { it.put("permissions", JSONArray(listOf("net:*.example.com"))) }, "plain host")
        assertRejected(mutate { it.put("permissions", JSONArray(listOf("net:http://x.com"))) }, "plain host")
        assertRejected(mutate { it.put("permissions", JSONArray(listOf("typed:read", "typed:read"))) }, "duplicate")
        assertRejected(mutate { it.put("permissions", JSONArray((1..17).map { "net:h$it.example.com" })) }, "more than 16")
        assertRejected(mutate { it.put("permissions", JSONArray((1..9).map { "net:h$it.example.com" }.plus(listOf("typed:read")))) }, "net hosts")
        assertRejected(mutate { it.put("permissions", "typed:read") }, "permissions: must be an array")
        assertRejected(mutate { it.put("permissions", JSONArray(listOf(5))) }, "must be a string")
    }

    @Test fun `contributes shape`() {
        assertRejected(mutate { it.remove("contributes") }, "contributes")
        assertRejected(mutate { it.getJSONObject("contributes").put("widget", JSONArray()) }, "contributes.widget: unknown key")
        assertRejected(ExtTestKit.parse(ExtTestKit.minimalManifest().also { it.put("contributes", JSONObject()) }), "declares nothing")
    }

    @Test fun `templates and permission derivation`() {
        // typed needs typed:read
        val noTyped = ExtTestKit.minimalManifest()
        noTyped.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("template", "got {{typed}}")
        assertRejected(ExtTestKit.parse(noTyped), "typed:read")
        noTyped.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("template", "{{clipboard}}")
        assertRejected(ExtTestKit.parse(noTyped), "clipboard")
        noTyped.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("template", "{{selection}}")
        assertRejected(ExtTestKit.parse(noTyped), "typed:read")
        for (bad in listOf("{{nope}}", "{{ config.x }}", "{{", "}}", "{{typed", "{{config.Bad}}", "{{config.}}", "{{param}}", "{{a b}}"))
            assertRejected(mutate { m -> m.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("template", bad) })
        assertRejected(mutate { m -> m.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("template", "{{config.missing}}") }, "config field that does not exist")
        assertRejected(mutate { m -> m.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("template", "x".repeat(4001)) }, "longer than 4000")
    }

    @Test fun `action types`() {
        fun act(j: String) = mutate { m -> m.getJSONObject("contributes").getJSONArray("action").put(JSONObject(j)) }
        assertRejected(act("""{"id":"x","type":"runShell","template":"ls"}"""), "unknown action type")
        assertRejected(act("""{"id":"ins","type":"insertText","template":"dup"}"""), "duplicate action id")
        assertRejected(act("""{"id":"X","type":"insertText","template":"a"}"""), "id")
        assertRejected(act("""{"id":"y","type":"insertText","template":"a","evil":1}"""), "unknown key")
        assertRejected(act("""{"id":"y","type":"openUri","uriTemplate":"file:///etc/passwd"}"""), "literal scheme")
        assertRejected(act("""{"id":"y","type":"openUri","uriTemplate":"javascript:alert(1)"}"""), "literal scheme")
        assertRejected(act("""{"id":"y","type":"openUri","uriTemplate":"intent://x#Intent;end"}"""), "literal scheme")
        assertRejected(act("""{"id":"y","type":"openUri","uriTemplate":"{{typed}}://x"}"""), "literal scheme")
        assertRejected(act("""{"id":"y","type":"openUri","uriTemplate":"noscheme"}"""), "literal scheme")
        assertRejected(act("""{"id":"y","type":"openUri","uriTemplate":"mailto:a@b.c"}"""), "uri:mailto")
        assertRejected(act("""{"id":"y","type":"saveToFolder","folder":"vault","template":"x"}"""), "type folder")
        assertRejected(act("""{"id":"y","type":"saveToFolder","folder":"dir","template":"x","mode":"overwrite"}"""), "append or create")
        assertRejected(act("""{"id":"y","type":"launchExtensionPage","page":"../x.html"}"""), "safe relative path")
        assertRejected(act("""{"id":"y","type":"launchExtensionPage","page":"p.txt"}"""), ".html")
        assertTrue(act("""{"id":"y","type":"openUri","uriTemplate":"https://example.com/?q={{typed}}"}""").ok)
    }

    @Test fun `permissions required by action type`() {
        val m = ExtTestKit.minimalManifest()
        val a = m.getJSONObject("contributes").getJSONArray("action")
        a.put(JSONObject("""{"id":"c","type":"copyToClipboard","template":"x"}"""))
        assertRejected(ExtTestKit.parse(m), "copyToClipboard needs the \"clipboard\"")
        m.put("permissions", JSONArray(listOf("clipboard")))
        assertTrue(ExtTestKit.parse(m).issues.toString(), ExtTestKit.parse(m).ok)
        val s = ExtTestKit.minimalManifest()
        s.put("config", JSONArray("""[{"key":"d","type":"folder","label":"D"}]"""))
        s.getJSONObject("contributes").getJSONArray("action").put(JSONObject("""{"id":"s","type":"saveToFolder","folder":"d","template":"x"}"""))
        assertRejected(ExtTestKit.parse(s), "folder:write")
    }

    @Test fun `config fields`() {
        fun cfg(j: String) = mutate { it.put("config", JSONArray("[$j]")) }.let { r -> r }
        assertRejected(cfg("""{"key":"Bad","type":"text","label":"x"}"""), "key")
        assertRejected(cfg("""{"key":"a","type":"slider","label":"x"}"""), "unknown field type")
        assertRejected(cfg("""{"key":"a","type":"toggle","label":"x","default":"yes"}"""), "true or false")
        assertRejected(cfg("""{"key":"a","type":"number","label":"x","default":9,"min":1,"max":5}"""), "outside min..max")
        assertRejected(cfg("""{"key":"a","type":"number","label":"x","min":5,"max":1}"""), "greater than max")
        assertRejected(cfg("""{"key":"a","type":"color","label":"x","default":"red"}"""), "#RRGGBB")
        assertRejected(cfg("""{"key":"a","type":"choice","label":"x"}"""), "options")
        assertRejected(cfg("""{"key":"a","type":"choice","label":"x","options":[{"value":"1","label":"1"}],"default":"2"}"""), "not one of the options")
        assertRejected(cfg("""{"key":"a","type":"folder","label":"x","default":"content://x"}"""), "no default")
        assertRejected(cfg("""{"key":"a","type":"text","label":"x","options":[]}"""), "only a choice")
        assertRejected(cfg("""{"key":"a","type":"text","label":"x","maxLength":9999}"""), "1 to 500")
        assertRejected(cfg("""{"key":"a","type":"text","label":"x"},{"key":"a","type":"text","label":"y"}"""), "duplicate config key")
        assertRejected(mutate { it.put("config", JSONArray((0..24).map { i -> JSONObject("""{"key":"k$i","type":"text","label":"x"}""") })) }, "more than 24")
    }

    @Test fun `tools tab ui`() {
        fun tab(ui: String) = mutate { m -> m.getJSONObject("contributes").getJSONArray("toolsTab").getJSONObject(0).put("ui", JSONArray(ui)) }
        assertRejected(tab("[]"), "ui")
        assertRejected(tab("""[{"type":"webview","url":"https://x"}]"""), "unknown UI element")
        assertRejected(tab("""[{"type":"button","label":"x","action":"nope"}]"""), "unknown action")
        assertRejected(tab("""[{"type":"field","config":"nope","label":"x"}]"""), "config field that does not exist")
        assertRejected(tab("""[{"type":"row","children":[]}]"""), "1 to 3 buttons")
        assertRejected(tab("""[{"type":"row","children":[{"type":"text","text":"x"}]}]"""), "only buttons")
        assertRejected(tab("""[{"type":"list","items":[]}]"""), "list holds")
        assertRejected(tab("""[{"type":"text","text":"x","style":"huge"}]"""), "title, body or caption")
        assertRejected(tab("[" + (0..60).joinToString(",") { """{"type":"divider"}""" } + "]"), "more than 60")
        assertRejected(tab("""[{"type":"button","label":"x","action":"ins","params":{"Bad":"1"}}]"""), "param names")
        assertRejected(mutate { m -> m.getJSONObject("contributes").getJSONArray("toolsTab").getJSONObject(0).put("title", "A very long tab title") }, "title")
        assertRejected(mutate { m -> m.getJSONObject("contributes").put("toolsTab", JSONArray((0..4).map { i -> JSONObject("""{"id":"t$i","title":"T","icon":"T","ui":[{"type":"divider"}]}""") })) }, "more than 4")
    }

    @Test fun `suggestion surface`() {
        fun surf(j: String) = mutate { m -> m.getJSONObject("contributes").put("suggestionSurface", JSONArray("[$j]")) }
        assertRejected(surf("""{"surface":"keys"}"""), "only surface is")
        assertRejected(surf("""{"surface":"frets","maxCandidates":6}"""), "1 to 5")
        assertRejected(surf("""{"surface":"frets","fontSize":30}"""), "8 to 18")
        assertRejected(surf("""{"surface":"frets","gesture":"shake"}"""), "tap, flick-up or both")
        assertRejected(surf("""{"surface":"frets","placement":[3]}"""), "0, 1 or 2")
        assertRejected(surf("""{"surface":"frets","placement":[1,1]}"""), "duplicate fret")
        assertRejected(surf("""{"surface":"frets","colorRole":"red"}"""), "text, accent or dim")
        assertRejected(surf("""{"surface":"frets","acceptSource":"extension"}"""), "keyboard supplies the candidates")
        val noPerm = ExtTestKit.fullManifest()
        noPerm.put("permissions", JSONArray(noPerm.getJSONArray("permissions").let { a -> (0 until a.length()).map { a.getString(it) }.filter { it != "suggestions:surface" } }))
        assertRejected(ExtTestKit.parse(noPerm), "suggestions:surface")
    }

    @Test fun `suggestion surface defaults`() {
        val m = ExtTestKit.fullManifest()
        m.getJSONObject("contributes").put("suggestionSurface", JSONArray("""[{"surface":"frets"}]"""))
        val s = ExtTestKit.parse(m).manifest!!.suggestionSurfaces[0]
        assertEquals(3, s.maxCandidates); assertEquals("tap", s.gesture); assertEquals(listOf(0, 1, 2), s.placement); assertTrue(s.showOnLandscape); assertEquals("host", s.acceptSource)
    }

    @Test fun `theme contributions`() {
        fun th(j: String) = mutate { m -> m.getJSONObject("contributes").put("theme", JSONArray("[$j]")) }
        assertRejected(th("""{}"""), "exactly one")
        assertRejected(th("""{"file":"a.json","pack":{"format":"clackpad-theme/1"}}"""), "exactly one")
        assertRejected(th("""{"file":"../a.json"}"""), "safe relative path")
        assertRejected(th("""{"file":"a.txt"}"""), ".json")
        assertRejected(th("""{"pack":{"format":"other"}}"""), "clackpad-theme/1")
        assertTrue(th("""{"pack":{"format":"clackpad-theme/1","id":"xx","name":"X"}}""").ok)
    }

    @Test fun `i18n`() {
        assertRejected(mutate { it.put("i18n", JSONObject("""{"EN_us":{"name":"x"}}""")) }, "locale tag")
        assertRejected(mutate { it.put("i18n", JSONObject("""{"es":{"title":"x"}}""")) }, "unknown key")
        assertRejected(mutate { it.put("i18n", JSONObject("""{"es":{"name":"${"x".repeat(41)}"}}""")) }, "longer than 40")
    }

    @Test fun `lookup helpers`() {
        val m = ExtTestKit.parse(ExtTestKit.fullManifest()).manifest!!
        assertNotNull(m.action("obs")); assertNull(m.action("zzz")); assertNotNull(m.field("dir")); assertEquals("insertText", m.action("ins")!!.typeName)
    }

    // ── round 28: what the first installable extensions needed
    @Test fun `template sections are validated`() {
        fun act(t: String) = mutate { m -> m.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("template", t) }
        assertTrue(act("{{#config.on}}[{{typed}}]{{/config.on}}{{^config.mode=b}}x{{/config.mode=b}}").ok)
        assertRejected(act("{{#config.on}}never closed"), "never closed")
        assertRejected(act("{{/config.on}}"), "closes a section that is not open")
        assertRejected(act("{{#config.on}}x{{/config.vault}}"), "closes a section that is not open", "never closed")
        assertRejected(act("{{#typed}}x{{/typed}}"), "bad section")
        assertRejected(act("{{#config.nope}}x{{/config.nope}}"), "config field that does not exist")
    }

    @Test fun `a text option can be a template of the restricted vocabulary`() {
        fun fld(j: String) = mutate { m -> m.getJSONArray("config").put(JSONObject(j)) }
        assertTrue(fld("""{"key":"nm","type":"text","label":"N","default":"{{date}} {{title}}","template":true}""").ok)
        assertRejected(fld("""{"key":"nm","type":"text","label":"N","default":"{{typed}}","template":true}"""), "not allowed in an option template")
        assertRejected(fld("""{"key":"nm","type":"text","label":"N","default":"{{config.vault}}","template":true}"""), "not allowed in an option template")
        assertRejected(fld("""{"key":"nm","type":"toggle","label":"N","template":true}"""), "only a text field can be a template")
        assertRejected(fld("""{"key":"nm","type":"text","label":"N","template":"yes"}"""), "true or false")
        assertTrue(ExtTestKit.parse(ExtTestKit.fullManifest()).manifest!!.config.none { it.template })
    }

    @Test fun `appendWhen names a choice option and its values`() {
        fun save(extra: String) = mutate { m ->
            m.getJSONObject("contributes").getJSONArray("action").put(JSONObject("""{"id":"s2","type":"saveToFolder","folder":"dir","template":"x",$extra}"""))
        }
        val ok = save("\"appendWhen\":{\"config\":\"mode\",\"in\":[\"b\"]}")
        assertTrue(ok.issues.toString(), ok.ok)
        val sp = ok.manifest!!.action("s2") as ActionSpec.SaveToFolder
        assertEquals("mode", sp.appendKey); assertEquals(listOf("b"), sp.appendIn); assertFalse(sp.append)
        assertRejected(save("\"appendWhen\":{\"config\":\"vault\",\"in\":[\"b\"]}"), "must name a choice option")
        assertRejected(save("\"appendWhen\":{\"config\":\"mode\",\"in\":[\"zz\"]}"), "is not an option of mode")
        assertRejected(save("\"mode\":\"append\",\"appendWhen\":{\"config\":\"mode\",\"in\":[\"b\"]}"), "either mode or appendWhen")
        assertRejected(save("\"appendWhen\":{\"config\":\"mode\"}"), "1 to 24 option values")
    }

    @Test fun `openSettings is an action with no extras and a field can say what empty means`() {
        val m = mutate { o ->
            val c = o.getJSONObject("contributes")
            c.getJSONArray("action").put(JSONObject("""{"id":"conn","type":"openSettings","label":"Connect"}"""))
            c.getJSONArray("toolsTab").getJSONObject(0).getJSONArray("ui").put(JSONObject("""{"type":"field","config":"dir","label":"Vault","empty":"Not connected"}"""))
        }
        assertTrue(m.issues.toString(), m.ok)
        assertEquals("openSettings", m.manifest!!.action("conn")!!.typeName)
        assertEquals("Not connected", (m.manifest!!.toolsTabs[0].ui.last() as UiNode.Field).empty)
        assertRejected(mutate { o -> o.getJSONObject("contributes").getJSONArray("action").put(JSONObject("""{"id":"conn","type":"openSettings","template":"x"}""")) }, "unknown key")
    }

    @Test fun `replaceStrip is the inverse alias of keepStrip and the two may not contradict`() {
        fun surf(j: String) = mutate { m -> m.getJSONObject("contributes").put("suggestionSurface", JSONArray("[$j]")) }
        assertTrue(surf("""{"surface":"frets"}""").manifest!!.suggestionSurfaces[0].keepStrip)
        val a = surf("""{"surface":"frets","replaceStrip":true}""").manifest!!.suggestionSurfaces[0]
        assertFalse(a.keepStrip); assertTrue(a.replaceStrip)
        val b = surf("""{"surface":"frets","replaceStrip":false,"keepStrip":true}""").manifest!!.suggestionSurfaces[0]
        assertTrue(b.keepStrip); assertFalse(b.replaceStrip)
        assertRejected(surf("""{"surface":"frets","replaceStrip":true,"keepStrip":true}"""), "contradicts keepStrip")
        assertRejected(surf("""{"surface":"frets","replaceStrip":false,"keepStrip":false}"""), "contradicts keepStrip")
        assertRejected(surf("""{"surface":"frets","replaceStrip":"yes"}"""), "true or false")
    }

    @Test fun `a surface look is plate or text, defaults to plate and can come from an option`() {
        fun surf(j: String) = mutate { m -> m.getJSONObject("contributes").put("suggestionSurface", JSONArray("[$j]")) }
        assertEquals("plate", surf("""{"surface":"frets"}""").manifest!!.suggestionSurfaces[0].look)
        assertEquals("text", surf("""{"surface":"frets","look":"text"}""").manifest!!.suggestionSurfaces[0].look)
        assertRejected(surf("""{"surface":"frets","look":"neon"}"""), "plate or text")
        assertRejected(surf("""{"surface":"frets","look":1}"""), "must be a string")
        val s = SuggestionSurfaceSpec("frets", 12, "text", 3, listOf(0, 1, 2), "tap", true, "host", fromConfig = mapOf("look" to "lk"))
        assertEquals("text", s.resolved(mapOf("lk" to "text")).look)
        assertEquals("plate", s.resolved(mapOf("lk" to "neon")).look)       // a value that does not fit falls back to the declared one
        assertEquals("plate", s.resolved(emptyMap()).look)
    }

    @Test fun `a surface can take its values from options`() {
        fun surf(j: String) = mutate { m -> m.getJSONObject("contributes").put("suggestionSurface", JSONArray("[$j]")) }
        val r = surf("""{"surface":"frets","layout":"above-next-letter","keepStrip":false,"fromConfig":{"maxCandidates":"size","keepStrip":"on"}}""")
        assertTrue(r.issues.toString(), r.ok)
        val s = r.manifest!!.suggestionSurfaces[0]
        assertEquals("above-next-letter", s.layout); assertFalse(s.keepStrip)
        val eff = s.resolved(mapOf("size" to "5", "on" to "true"))
        assertEquals(5, eff.maxCandidates); assertTrue(eff.keepStrip)
        assertEquals(3, s.resolved(mapOf("size" to "99")).maxCandidates)          // out of range falls back to the declared value
        assertEquals(3, s.resolved(emptyMap()).maxCandidates)
        assertRejected(surf("""{"surface":"frets","layout":"diagonal"}"""), "even or above-next-letter")
        assertRejected(surf("""{"surface":"frets","keepStrip":"no"}"""), "true or false")
        assertRejected(surf("""{"surface":"frets","fromConfig":{"surface":"size"}}"""), "cannot be driven")
        assertRejected(surf("""{"surface":"frets","fromConfig":{"maxCandidates":"nope"}}"""), "does not exist")
        assertRejected(surf("""{"surface":"frets","fromConfig":{"maxCandidates":"vault"}}"""), "needs a number option")
        assertRejected(surf("""{"surface":"frets","fromConfig":{"gesture":"mode"}}"""), "not valid for gesture")
    }
}
