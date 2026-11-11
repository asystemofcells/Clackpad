package xyz.mdhv.clackpad

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Template expansion and the action runner, with a fake environment: escaping, allowlists, permissions, the privacy gate. */
class ExtensionActionsTest {
    private val env = ExtTestKit.FakeEnv()
    private val runner = ActionRunner(env)
    private val typed = ExtGestureContext(false, "Buy milk\nand eggs & #bread", "milk")

    private fun refused(r: ActionResult, why: ExtRefusal) { assertTrue("got $r", r is ActionResult.Refused && r.why == why) }

    /** A one-action extension with the given permissions; [config] values override defaults. */
    private fun ext(action: String, perms: List<String> = emptyList(), config: String = "[]", values: Map<String, String> = emptyMap()): ExtensionRegistry.Live {
        // Parsed with every permission declared (so the validator accepts the fixture), then narrowed to [perms]:
        // the runner's own checks are what is under test, independent of the install-time validator.
        val all = listOf("typed:read", "clipboard", "folder:write", "uri:https", "uri:obsidian", "uri:mailto")
        val m = JSONObject("""{"schema":"clackpad-extension/1","id":"com.example.t","name":"T","version":"1.0.0","author":"A","description":"d","minClackpad":1,
          "permissions":${JSONArray(all)},"config":$config,"contributes":{"action":[$action]}}""")
        val live = ExtTestKit.live(m, values)
        return ExtensionRegistry.Live(live.extId, live.status, live.manifest.copy(permissions = perms), live.config, emptyList())
    }

    @Before fun utc() { java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC")) }

    // ── the engine
    @Test fun `uri escaping encodes every reserved character`() {
        assertEquals("a%20b%26c%3Dd%23e%2Ff%3Fg%25h", ExtTemplateEngine.uriEncode("a b&c=d#e/f?g%h"))
        assertEquals("%C3%A9%E2%82%AC%F0%9F%98%80", ExtTemplateEngine.uriEncode("é€😀"))
        assertEquals("A-z_0.9~", ExtTemplateEngine.uriEncode("A-z_0.9~"))
    }

    @Test fun `filename escaping drops separators and reserved characters`() {
        assertEquals("a b c", ExtTemplateEngine.fileName("a/b\\c"))
        assertEquals("x y", ExtTemplateEngine.fileName("x:*?\"<>|y"))
        assertEquals("hidden", ExtTemplateEngine.fileName("...hidden"))
        assertEquals("", ExtTemplateEngine.fileName("///"))
        assertEquals(80, ExtTemplateEngine.fileName("a".repeat(200)).length)
        assertEquals("one two", ExtTemplateEngine.fileName("one\n\t two"))
    }

    @Test fun `expansion is one pass and never recursive`() {
        val out = ExtTemplateEngine.expand("[{{a}}]", ExtEscape.TEXT) { if (it == "a") "{{b}}" else "SHOULD NOT" }
        assertEquals("[{{b}}]", out)
        assertEquals("[]", ExtTemplateEngine.expand("[{{ unknown }}]", ExtEscape.TEXT) { null })
        assertEquals("x{y}z", ExtTemplateEngine.expand("x{{ v }}z", ExtEscape.TEXT) { "{y}" })
    }

    // ── insertText / copy / share
    @Test fun `insertText expands typed date and config`() {
        val e = ext("""{"id":"a","type":"insertText","template":"{{typed}} | {{config.who}} | {{date}} {{time}}"}""", listOf("typed:read"),
            """[{"key":"who","type":"text","label":"W","default":"me"}]""")
        assertEquals(ActionResult.Done, runner.run(e, "a", emptyMap(), typed))
        assertEquals("Buy milk\nand eggs & #bread | me | 2026-01-01 00:00", env.inserted.single())
    }

    @Test fun `typed is empty without the permission and the action refuses`() {
        val e = ext("""{"id":"a","type":"insertText","template":"{{typed}}"}""", emptyList())
        // the manifest parser rejects this combination at install; the runner refuses it too
        refused(runner.run(e, "a", emptyMap(), typed), ExtRefusal.NO_PERMISSION)
        assertTrue(env.inserted.isEmpty())
    }

    @Test fun `nothing typed is refused rather than sending a blank note`() {
        val e = ext("""{"id":"a","type":"insertText","template":"x{{typed}}"}""", listOf("typed:read"))
        refused(runner.run(e, "a", emptyMap(), ExtGestureContext(false, "  ", null)), ExtRefusal.NOTHING_TYPED)
        refused(runner.run(e, "a", emptyMap(), ExtGestureContext.NONE), ExtRefusal.NOTHING_TYPED)
    }

    @Test fun `clipboard needs its permission and is read only when used`() {
        val e = ext("""{"id":"c","type":"copyToClipboard","template":"<{{clipboard}}>"}""", listOf("clipboard"))
        assertEquals(ActionResult.Done, runner.run(e, "c", emptyMap(), ExtGestureContext.NONE))
        assertEquals("<clip-text>", env.copied.single())
        val none = ext("""{"id":"c","type":"copyToClipboard","template":"<{{clipboard}}>"}""", emptyList())
        refused(runner.run(none, "c", emptyMap(), ExtGestureContext.NONE), ExtRefusal.NO_PERMISSION)
    }

    @Test fun `share passes text and subject`() {
        val e = ext("""{"id":"s","type":"share","template":"{{selection}}","subject":"Re {{title}}"}""", listOf("typed:read"))
        assertEquals(ActionResult.Done, runner.run(e, "s", emptyMap(), typed))
        assertEquals("milk" to "Re Buy milk", env.shared.single())
    }

    @Test fun `a clipboard that contains a template stays literal`() {
        env.clip = "{{typed}} {{config.who}}"
        val e = ext("""{"id":"i","type":"insertText","template":"{{clipboard}}"}""", listOf("clipboard"))
        runner.run(e, "i", emptyMap(), ExtGestureContext.NONE)
        assertEquals("{{typed}} {{config.who}}", env.inserted.single())
    }

    // ── openUri
    @Test fun `openUri encodes values so typed text cannot add parameters`() {
        val e = ext("""{"id":"o","type":"openUri","uriTemplate":"obsidian://new?vault={{config.vault}}&name={{title}}&content={{typed}}"}""",
            listOf("typed:read", "uri:obsidian"), """[{"key":"vault","type":"text","label":"V","default":"My Vault"}]""")
        assertEquals(ActionResult.Done, runner.run(e, "o", emptyMap(), ExtGestureContext(false, "Plan & go #1\nline two=x", null)))
        assertEquals("obsidian://new?vault=My%20Vault&name=Plan%20%26%20go%20%231&content=Plan%20%26%20go%20%231%0Aline%20two%3Dx", env.uris.single())
    }

    @Test fun `openUri title can come from the caller`() {
        val e = ext("""{"id":"o","type":"openUri","uriTemplate":"https://example.com/?t={{title}}"}""", listOf("uri:https"))
        runner.run(e, "o", mapOf("title" to "A B"), ExtGestureContext.NONE)
        assertEquals("https://example.com/?t=A%20B", env.uris.single())
    }

    @Test fun `openUri refuses a scheme outside the allowlist or the permissions`() {
        val e = ext("""{"id":"o","type":"openUri","uriTemplate":"mailto:a@b.c"}""", emptyList())
        refused(runner.run(e, "o", emptyMap(), ExtGestureContext.NONE), ExtRefusal.BAD_URI)
        // a registry entry that bypassed validation with a hostile scheme still cannot act
        for (bad in listOf("javascript:alert(1)", "file:///etc/passwd", "intent://x#Intent;end", "content://x/y", "tel:123")) {
            val live = ExtensionRegistry.Live("com.example.min", "x", ExtensionManifest("com.example.min", "M", "1.0.0", "A", null, null, "d", 1, null, listOf("uri:https"), emptyList(), emptyMap(),
                emptyList(), emptyList(), listOf(ActionSpec.OpenUri("o", "o", false, bad)), emptyList()), emptyMap(), emptyList())
            refused(runner.run(live, "o", emptyMap(), ExtGestureContext.NONE), ExtRefusal.BAD_URI)
        }
        assertTrue(env.uris.isEmpty())
    }

    @Test fun `openUri too long`() {
        val e = ext("""{"id":"o","type":"openUri","uriTemplate":"https://e.com/?q={{typed}}"}""", listOf("typed:read", "uri:https"))
        refused(runner.run(e, "o", emptyMap(), ExtGestureContext(false, "\u00e9".repeat(2000), null)), ExtRefusal.TOO_LONG)
    }

    @Test fun `failure of the side effect is reported`() {
        env.ok = false
        val e = ext("""{"id":"o","type":"openUri","uriTemplate":"https://e.com"}""", listOf("uri:https"))
        assertEquals(ActionResult.Failed, runner.run(e, "o", emptyMap(), ExtGestureContext.NONE))
    }

    // ── saveToFolder
    private val folderCfg = """[{"key":"dir","type":"folder","label":"D"}]"""
    @Test fun `saveToFolder writes a sanitised file name into the chosen folder`() {
        val e = ext("""{"id":"s","type":"saveToFolder","folder":"dir","fileName":"{{date}} {{title}}.md","template":"# {{title}}\n\n{{typed}}\n","mode":"append"}""",
            listOf("typed:read", "folder:write"), folderCfg, mapOf("dir" to "content://tree/vault"))
        assertEquals(ActionResult.Done, runner.run(e, "s", emptyMap(), ExtGestureContext(false, "Trip: a/b?\nbody", null)))
        val s = env.saves.single()
        assertEquals("content://tree/vault", s.folder); assertTrue(s.append)
        assertTrue(s.name, s.name.endsWith("Trip a b.md") && !s.name.contains('/') && !s.name.contains(':'))
        assertEquals("# Trip: a/b?\n\nTrip: a/b?\nbody\n", s.content)
    }

    @Test fun `saveToFolder without a chosen folder or permission`() {
        val noDir = ext("""{"id":"s","type":"saveToFolder","folder":"dir","template":"x"}""", listOf("folder:write"), folderCfg)
        refused(runner.run(noDir, "s", emptyMap(), ExtGestureContext.NONE), ExtRefusal.NO_FOLDER)
        val noPerm = ext("""{"id":"s","type":"saveToFolder","folder":"dir","template":"x"}""", emptyList(), folderCfg, mapOf("dir" to "content://t"))
        refused(runner.run(noPerm, "s", emptyMap(), ExtGestureContext.NONE), ExtRefusal.NO_PERMISSION)
    }

    @Test fun `a folder uri is never exposed to templates`() {
        val e = ext("""{"id":"i","type":"insertText","template":"[{{config.dir}}]"}""", emptyList(), folderCfg, mapOf("dir" to "content://secret"))
        runner.run(e, "i", emptyMap(), ExtGestureContext.NONE)
        assertEquals("[]", env.inserted.single())
    }

    // ── the privacy gate
    @Test fun `nothing typed reaches an extension from a private field`() {
        val e = ext("""{"id":"o","type":"openUri","uriTemplate":"https://e.com/?q={{typed}}"}""", listOf("typed:read", "uri:https"))
        refused(runner.run(e, "o", emptyMap(), ExtGestureContext.BLOCKED), ExtRefusal.PRIVATE_FIELD)
        // even if a buggy host passed text along with the blocked flag, the runner does not use it
        refused(runner.run(e, "o", emptyMap(), ExtGestureContext(true, "secret", "secret")), ExtRefusal.PRIVATE_FIELD)
        assertTrue(env.uris.isEmpty())
        val sel = ext("""{"id":"i","type":"insertText","template":"{{selection}}"}""", listOf("typed:read"))
        refused(runner.run(sel, "i", emptyMap(), ExtGestureContext.BLOCKED), ExtRefusal.PRIVATE_FIELD)
        val clip = ext("""{"id":"i","type":"insertText","template":"{{clipboard}}"}""", listOf("clipboard"))
        refused(runner.run(clip, "i", emptyMap(), ExtGestureContext.BLOCKED), ExtRefusal.PRIVATE_FIELD)
        assertTrue(env.inserted.isEmpty())
    }

    @Test fun `a blocked field still allows an action that uses none of the private variables`() {
        val e = ext("""{"id":"i","type":"insertText","template":"fixed {{date}}"}""")
        assertEquals(ActionResult.Done, runner.run(e, "i", emptyMap(), ExtGestureContext.BLOCKED))
    }

    @Test fun `title never leaks typed text in a blocked field`() {
        val e = ext("""{"id":"c","type":"copyToClipboard","template":"{{title}}"}""", listOf("clipboard", "typed:read"))
        runner.run(e, "c", emptyMap(), ExtGestureContext(true, "SECRET TITLE", null))
        assertTrue(env.copied.single().startsWith("Note "))
        assertTrue(!env.copied.single().contains("SECRET"))
    }

    // ── misc
    @Test fun `unknown action and page launch`() {
        val e = ext("""{"id":"p","type":"launchExtensionPage","page":"pages/a.html"}""")
        refused(runner.run(e, "zzz", emptyMap(), ExtGestureContext.NONE), ExtRefusal.UNKNOWN_ACTION)
        assertEquals(ActionResult.Done, runner.run(e, "p", emptyMap(), ExtGestureContext.NONE))
        assertEquals("com.example.t" to "pages/a.html", env.pages.single())
    }

    @Test fun `param variables come only from the caller`() {
        val e = ext("""{"id":"i","type":"insertText","template":"{{param.x}}-{{param.y}}"}""")
        runner.run(e, "i", mapOf("x" to "1"), ExtGestureContext.NONE)
        assertEquals("1-", env.inserted.single())
    }

    @Test fun `title is the first line without markdown hashes and shortened`() {
        val d = java.util.Date(0)
        assertEquals("Hello", runner.titleOf("\n\n# Hello\nrest", d))
        assertEquals(60, runner.titleOf("x".repeat(100), d).length)
        assertTrue(runner.titleOf("  ", d).startsWith("Note "))
    }

    @Test fun `output over the cap is refused`() {
        val e = ext("""{"id":"i","type":"insertText","template":"{{typed}}{{typed}}{{typed}}"}""", listOf("typed:read"))
        refused(runner.run(e, "i", emptyMap(), ExtGestureContext(false, "x".repeat(60_000), null)), ExtRefusal.TOO_LONG)
    }

    // ── round 28: sections, option templates, conditional append, openSettings
    private val modeCfg = """[{"key":"dir","type":"folder","label":"D"},{"key":"mode","type":"choice","label":"M","default":"new","options":[{"value":"new","label":"New"},{"value":"daily","label":"Daily"}]},
        |{"key":"fm","type":"toggle","label":"F","default":true},{"key":"tags","type":"text","label":"T","default":""},{"key":"nm","type":"text","label":"N","default":"{{date}} {{title}}","template":true}]""".trimMargin()

    @Test fun `sections show their body by option value and are decided before any text is inserted`() {
        val a = """{"id":"i","type":"insertText","template":"{{#config.fm}}F{{/config.fm}}|{{^config.fm}}notF{{/config.fm}}|{{#config.mode=new}}N{{/config.mode=new}}{{#config.mode=daily}}D{{/config.mode=daily}}|{{#config.tags}}[{{config.tags}}]{{/config.tags}}|{{typed}}"}"""
        val e = ext(a, listOf("typed:read"), modeCfg, mapOf("tags" to "x, y"))
        runner.run(e, "i", emptyMap(), ExtGestureContext(false, "{{#config.fm}}hi{{/config.fm}}", null))
        assertEquals("F||N|[x, y]|{{#config.fm}}hi{{/config.fm}}", env.inserted.single())      // typed text that looks like a section is literal
        env.inserted.clear()
        runner.run(ext(a, listOf("typed:read"), modeCfg, mapOf("fm" to "false", "mode" to "daily", "tags" to "")), "i", emptyMap(), typed)
        assertEquals("|notF|D||Buy milk\nand eggs & #bread", env.inserted.single())
        env.inserted.clear()
        val nested = """{"id":"i","type":"insertText","template":"{{#config.fm}}a{{#config.mode=daily}}b{{/config.mode=daily}}c{{/config.fm}}d"}"""
        runner.run(ext(nested, emptyList(), modeCfg, mapOf("mode" to "daily")), "i", emptyMap(), typed)
        runner.run(ext(nested, emptyList(), modeCfg), "i", emptyMap(), typed)
        runner.run(ext(nested, emptyList(), modeCfg, mapOf("fm" to "false", "mode" to "daily")), "i", emptyMap(), typed)
        assertEquals(listOf("abcd", "acd", "d"), env.inserted)
    }

    @Test fun `an option template expands one level with only title date time and params`() {
        val a = """{"id":"s","type":"saveToFolder","folder":"dir","fileName":"{{config.nm}}.md","template":"{{typed}}"}"""
        val e = ext(a, listOf("typed:read", "folder:write"), modeCfg, mapOf("dir" to "content://x/tree/t"))
        runner.run(e, "s", emptyMap(), typed)
        assertEquals("2026-01-01 Buy milk.md", env.saves.single().name)
        env.saves.clear()
        // an option template can never reach typed text, the clipboard or other options, even if the stored value tries to
        val sneaky = ext(a, listOf("typed:read", "folder:write"), modeCfg, mapOf("dir" to "content://x/tree/t", "nm" to "{{typed}}{{clipboard}}{{config.tags}}z"))
        runner.run(sneaky, "s", emptyMap(), typed)
        assertEquals("z.md", env.saves.single().name)
        assertTrue(ExtensionStore(ExtTestKit.tmp(), MemoryExtPrefs()).fits(ExtTestKit.parse(JSONObject("""{"schema":"clackpad-extension/1","id":"com.example.t","name":"T","version":"1.0.0","author":"A","description":"d","minClackpad":1,"config":$modeCfg,"contributes":{}}""")).manifest!!.field("nm")!!, "{{date}} x"))
    }

    @Test fun `append follows the chosen option and a long name keeps its extension`() {
        val a = """{"id":"s","type":"saveToFolder","folder":"dir","fileName":"{{title}}.md","template":"{{typed}}","appendWhen":{"config":"mode","in":["daily"]}}"""
        val dir = mapOf("dir" to "content://x/tree/t")
        runner.run(ext(a, listOf("typed:read", "folder:write"), modeCfg, dir), "s", emptyMap(), typed)
        runner.run(ext(a, listOf("typed:read", "folder:write"), modeCfg, dir + ("mode" to "daily")), "s", emptyMap(), typed)
        assertEquals(listOf(false, true), env.saves.map { it.append })
        assertEquals("x".repeat(77) + ".md", ExtTemplateEngine.fileName("x".repeat(200) + ".md"))
        assertEquals("a b c d", ExtTemplateEngine.fileName("a[b]c#d"))
        assertEquals("a b", ExtTemplateEngine.fileName("a^b"))
    }

    @Test fun `the title comes from the clipboard when that is what is sent`() {
        val a = """{"id":"s","type":"saveToFolder","folder":"dir","fileName":"{{title}}.md","template":"{{clipboard}}"}"""
        env.clip = "# Heading line\nbody"
        runner.run(ext(a, listOf("clipboard", "folder:write"), modeCfg, mapOf("dir" to "content://x/tree/t")), "s", emptyMap(), ExtGestureContext.NONE)
        assertEquals("Heading line.md", env.saves.single().name)
    }

    @Test fun `openSettings asks the host and needs no permission, even in a private field`() {
        val open = ext("""{"id":"o","type":"openSettings"}""")
        assertEquals(ActionResult.Done, runner.run(open, "o", emptyMap(), ExtGestureContext.BLOCKED))
    }
}
