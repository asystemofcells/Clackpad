package xyz.mdhv.clackpad

import android.graphics.RectF
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText

/** One tab in one state, built and opened, with how to read it. */
internal class Built(val case: AuditCase, val fixture: AuditFixture)

/**
 * The cases [ToolsTabAudit] runs, one per Tools Panel tab and state, for the portrait phone (1215 px wide: xxhdpi and
 * 288 dpi — the same board in design units). The landscape set is [landscape]. A case is built on demand (a service per
 * case) so the whole set never sits in memory at once.
 */
internal class ToolsTabAuditCases(private val env: AuditEnv) {

    // ── seeds shared with the render tests ──────────────────────────────

    fun macroSeed(n: Int): (android.content.SharedPreferences.Editor) -> Unit = { prefs ->
        val names = listOf("Sign-off", "Delete word", "Address block", "Meeting reply")
        prefs.putString(MacroStore.KEY_MACROS, MacroMath.encodeMacros(names.take(n).mapIndexed { i, nm ->
            MacroMath.Macro(nm, List(i % 3 + 1) { MacroMath.MacroStep("commitText", listOf("step $it")) })
        }))
    }

    fun seedRecovery(f: AuditFixture, texts: List<String>) {
        @Suppress("UNCHECKED_CAST")
        val deque = DeviceParityHarness.field(f.service, "recoveryItems") as ArrayDeque<Any>
        val cls = Class.forName("xyz.mdhv.clackpad.HorizKeebService\$RecoveryItem")
        val ctor = cls.declaredConstructors.first { it.parameterCount == 5 }
        ctor.isAccessible = true
        val now = System.currentTimeMillis()
        texts.forEachIndexed { i, t -> deque.addLast(ctor.newInstance("r$i", t, now - i, "delete", "")) }
    }

    fun attachField(f: AuditFixture, text: String) {
        val editText = EditText(f.service)
        editText.setText(text)
        editText.setSelection(text.length)
        val ic = requireNotNull(editText.onCreateInputConnection(EditorInfo().apply { packageName = "com.example.dict" }))
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(f.service, ic)
    }

    fun tap(v: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0))
    }

    fun drag(v: View, x0: Float, y0: Float, x1: Float, y1: Float) {
        val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x0, y0, 0))
        for (i in 1..6) v.dispatchTouchEvent(MotionEvent.obtain(t, t + i * 10L, MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / 6f, y0 + (y1 - y0) * i / 6f, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 80, MotionEvent.ACTION_UP, x1, y1, 0))
    }

    inline fun <reified T : View> tabView(f: AuditFixture): T =
        (0 until f.panel.childCount).map { f.panel.getChildAt(it) }.filterIsInstance<T>().single()

    private fun rects(vararg r: Pair<String, RectF?>): List<Pair<String, RectF>> = r.mapNotNull { (n, x) -> x?.let { n to it } }

    private fun du(r: RectF, s: Float) = RectF(r.left * s, r.top * s, r.right * s, r.bottom * s)

    private val POWER_LABELS = Texts("Password Generator", "Username Generator", "ABC", "abc", "123", "#!%", "Aa", "+9", "-_#", "No #", "2 digits", "4 digits", "Rescan", "Close", "New", "Copy", "Use", "2", "digits", "4", "No", "#")

    /** Far longer than the Voice tab's two lines hold: what is being said NOW is its end. */
    private val LONG_PARTIAL = "please remind me to call the dentist tomorrow morning and then pick up the dry cleaning before lunch"

    // ── the cases ───────────────────────────────────────────────────────

    /** Every tab and state: a lazily-built [Built] each. */
    fun cases(): List<Pair<String, () -> Built>> = listOf(
        "xform_case" to { transform(0) },
        "xform_lines" to { transform(1) },
        "xform_encode" to { transform(2) },
        "macro_idle" to {
            val f = env.build(macroSeed(0)); env.open(f, ToolsTabMacro.ID)
            Built(AuditCase("macro_idle", labels = Texts("HOW IT WORKS", "SAVED MACROS", "1", "2", "3"), scrolls = true,
                hits = { tabView<MacroTabView>(it).hitTargetsForTest() }), f)
        },
        "macro_saved" to {
            val f = env.build(macroSeed(4)); env.open(f, ToolsTabMacro.ID)
            Built(AuditCase("macro_saved", labels = Texts("SAVED MACROS"), exempt = Texts("▶", "✕"), scrolls = true,
                hits = { tabView<MacroTabView>(it).hitTargetsForTest() }), f)
        },
        "macro_naming" to {
            val f = env.build(macroSeed(1)); env.open(f, ToolsTabMacro.ID)
            Built(AuditCase("macro_naming", labels = Texts("SAVED MACROS"), exempt = Texts("▶", "✕"), scrolls = true,
                prepare = { tabView<MacroTabView>(it).apply { uiState = MacroTabView.UiState.NAMING; nameText = ""; invalidate() } },
                hits = { tabView<MacroTabView>(it).hitTargetsForTest() }), f)
        },
        "recover_off" to {
            val f = env.build(); env.open(f, ToolsTabRecovery.ID)
            Built(AuditCase("recover_off", labels = Texts("Keep deleted text"), hits = { tabView<RecoveryTabView>(it).hitTargetsForTest() }), f)
        },
        "recover_on_empty" to {
            val f = env.build { it.putString("recovery_window", "5m") }; env.open(f, ToolsTabRecovery.ID)
            Built(AuditCase("recover_on_empty", labels = Texts("Keep deleted text"), hits = { tabView<RecoveryTabView>(it).hitTargetsForTest() }), f)
        },
        "recover_on_controls" to {
            val f = env.build { it.putString("recovery_window", "5m") }
            seedRecovery(f, listOf("Hi Sam, thanks for sending the draft over.", "meet at the north entrance"))
            env.open(f, ToolsTabRecovery.ID)
            val v = tabView<RecoveryTabView>(f)
            v.targetHitRectPxForTest(RecoveryTabView.TARGET_CHIP)?.let { tap(v, it.centerX(), it.centerY()) }
            Built(AuditCase("recover_on_controls", labels = Texts("Keep deleted text"), hits = { tabView<RecoveryTabView>(it).hitTargetsForTest() }), f)
        },
        "recover_on_info" to {
            // the privacy note opened: at the body size it is taller than the tab, so the block scrolls (with a chevron to say so)
            val f = env.build { it.putString("recovery_window", "5m") }; env.open(f, ToolsTabRecovery.ID)
            val v = tabView<RecoveryTabView>(f)
            v.infoHitRectPxForTest()?.let { tap(v, it.centerX(), it.centerY()) }
            Built(AuditCase("recover_on_info", labels = Texts("Keep deleted text"), scrolls = true, hits = { tabView<RecoveryTabView>(it).hitTargetsForTest() }), f)
        },
        "recover_on_cards" to {
            val f = env.build { it.putString("recovery_window", "5m") }
            seedRecovery(f, listOf("Hi Sam, thanks for sending the draft over.", "meet at the north entrance", "Thanks so much for the help!"))
            env.open(f, ToolsTabRecovery.ID)
            Built(AuditCase("recover_on_cards", labels = Texts("Tap to reveal", "↑ restore"), captions = Texts("re:Deleted .*", "re:Draft you left.*", "re:\\d+ characters?"),
                coverflow = true, hits = { tabView<RecoveryTabView>(it).hitTargetsForTest() }), f)
        },
        "vernacular" to {
            val pkg = "com.example.chat"
            val f = env.build { it.putString("learned_words", """{"en@$pkg": {"trackpad": 4, "quic": 2, "buttom": 2, "sothing": 2, "emty": 1}}""") }
            val field = InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            field.isAccessible = true
            field.set(f.service, EditorInfo().apply { packageName = pkg })
            env.open(f, ToolsTabVernacular.ID)
            Built(AuditCase("vernacular", captions = Texts("re:\\d+"), exempt = Texts("✕"), scrolls = true,
                hits = { ToolsTabAudit.clickables(it.panel, tabView<VernacularTabView>(it)) }), f)
        },
        "vernacular_empty" to {
            val f = env.build(); env.open(f, ToolsTabVernacular.ID)
            Built(AuditCase("vernacular_empty", hits = { ToolsTabAudit.clickables(it.panel, tabView<VernacularTabView>(it)) }), f)
        },
        "float_off" to {
            val f = env.build { it.putBoolean("float_mode", false).putString("float_preset", "2") }; env.open(f, ToolsTabFloat.ID)
            Built(AuditCase("float_off", hits = { ToolsTabAudit.clickables(it.panel, tabView<FloatTabView>(it)) }), f)
        },
        "float_on" to {
            val f = env.build { it.putBoolean("float_mode", true).putString("float_preset", "2") }; env.open(f, ToolsTabFloat.ID)
            Built(AuditCase("float_on", hits = { ToolsTabAudit.clickables(it.panel, tabView<FloatTabView>(it)) }), f)
        },
        "hand" to {
            val f = env.build(); env.row(f, "hand", ToolsTabHand.ID)
            Built(AuditCase("hand", scrolls = true, hits = { ToolsTabAudit.clickables(it.panel, tabView<HandTabView>(it)) }), f)
        },
        "sign_empty" to {
            val f = env.build(); env.open(f, ToolsTabSign.ID)
            Built(AuditCase("sign_empty", hits = { tabView<SignTabView>(it).hitTargetsForTest() }), f)
        },
        "sign_stroke" to {
            val f = env.build(); env.open(f, ToolsTabSign.ID)
            val v = tabView<SignTabView>(f)
            drag(v, 400f, 300f, 800f, 380f)
            Built(AuditCase("sign_stroke", hits = { tabView<SignTabView>(it).hitTargetsForTest() }), f)
        },
        "voice" to {
            val f = env.build(); env.open(f, ToolsTabVoice.ID)
            Built(AuditCase("voice", hits = { voiceHits(tabView<VoiceTabView>(it), it) }), f)
        },
        "voice_listening_long" to {
            // listening, with a partial transcript far longer than its two lines: the newest words must be the ones shown
            val f = env.build(); env.open(f, ToolsTabVoice.ID)
            val v = tabView<VoiceTabView>(f)
            v.onVoiceState("on")
            v.onVoicePartial(LONG_PARTIAL)
            Built(AuditCase("voice_listening_long", hits = { voiceHits(tabView<VoiceTabView>(it), it) }), f)
        },
        "sym" to {
            val f = env.build(); env.open(f, ToolsTabSymbols.ID)
            Built(AuditCase("sym", labels = Texts("re:[A-Za-z]{3,}"), hscrolls = true,
                hitExceptions = mapOf(
                    "category" to "the category strip is the reference's 108 du (26.7 dp) tall row of 8 labels; the grid starts under it",
                    "grid:" to "the glyph cells are the reference's 128 du columns (31.7 dp), three rows in the 160 dp body",
                ),
                hits = { symbolHits(it) }), f)
        },
        "emoji" to {
            val f = env.build(); env.open(f, ToolsTabEmoji.ID)
            Built(AuditCase("emoji", scrolls = true,
                hitExceptions = mapOf(
                    "cat:" to "ten category icons and the search glyph share the 405 dp row: 11 x 44 dp would be 484 dp",
                    "cell:" to "nine columns of three rows of emoji fill the 160 dp body: a row is 40 dp, 44 dp would leave 2.6 rows",
                ),
                hits = { emojiHits(it) }), f)
        },
        "sticker" to {
            val f = env.build(); env.open(f, ToolsTabStickers.ID)
            Built(AuditCase("sticker", labels = Texts("re:[A-Za-z]+"), scrolls = true, hscrolls = true,
                hitExceptions = mapOf("strip" to "the label strip is the reference's 108 du (26.7 dp) row"),
                hits = { stickerHits(it) }), f)
        },
        "gif" to {
            val f = env.build(); env.open(f, ToolsTabGif.ID)
            Built(AuditCase("gif", allowNoText = true, scrolls = true, hits = { gifHits(it) }), f)
        },
        "clip" to {
            val f = env.build { it.putString("clip_history", DeviceParityHarness.sampleClipsJson(System.currentTimeMillis())) }
            env.row(f, "clip", ToolsTabClip.ID)
            Built(AuditCase("clip", labels = Texts("ALL", "123", "@", "Abc"), captions = Texts("↑ paste", "↓ remove"),
                exempt = Texts("📌"), coverflow = true, scrolls = true,
                hitExceptions = mapOf("rail" to "the rail stacks search and five filters in 160 dp of body: 5 x 44 dp would be 220 dp"),
                hits = { clipHits(it) }), f)
        },
        "clip_empty" to {
            // the empty clipboard's five help cards: every tip must show whole (a tip cut by an ellipsis is lost content)
            val f = env.build(); env.row(f, "clip", ToolsTabClip.ID)
            Built(AuditCase("clip_empty", labels = Texts("HOW IT WORKS", "PASTE", "TIDY UP", "STAY HIDDEN", "FIND FAST"),
                coverflow = true, noEllipsis = true), f)
        },
        "pwgen_password" to {
            val f = env.build(); env.open(f, ToolsTabPwGen.ID)
            Built(pwCase("pwgen_password"), f)
        },
        "pwgen_long" to {
            // the slider at its far end: a 64-character password, which no one line holds at 12 sp
            val f = env.build(); env.open(f, ToolsTabPwGen.ID)
            f.settle()
            tabView<PwGenTabView>(f).sliderToForTest(1f)
            Built(pwCase("pwgen_long", fenced = true), f)
        },
        "pwgen_passphrase" to {
            // eight words
            val f = env.build(); env.open(f, ToolsTabPwGen.ID)
            f.settle()
            val v = tabView<PwGenTabView>(f)
            v.setModeForTest(PwMode.PASSPHRASE)
            f.settle()
            v.sliderToForTest(1f)
            Built(pwCase("pwgen_passphrase", fenced = true), f)
        },
        "pwgen_username" to {
            val f = env.build(); env.open(f, ToolsTabPwGen.ID)
            f.settle()
            val v = tabView<PwGenTabView>(f)
            val seg = v.kindSegmentsForTest()[1]
            tap(v, seg.centerX(), seg.centerY())
            Built(pwCase("pwgen_username"), f)
        },
        "define_landing" to {
            val f = env.build(); env.open(f, ToolsTabDefine.ID)
            Built(defineCase("define_landing", landing = true), f)
        },
        "define_key" to {
            val f = env.build(); attachField(f, "I am key"); env.open(f, ToolsTabDefine.ID)
            Built(defineCase("define_key"), f)
        },
        "define_happy" to {
            val f = env.build(); attachField(f, "I am happy"); env.open(f, ToolsTabDefine.ID)
            Built(defineCase("define_happy"), f)
        },
        "define_key_langs_open" to {
            val f = env.build(); attachField(f, "I am key"); env.open(f, ToolsTabDefine.ID)
            Built(defineCase("define_key_langs_open", open = true), f)
        },
        "define_zzqxv" to {
            val f = env.build(); attachField(f, "I am zzqxv"); env.open(f, ToolsTabDefine.ID)
            Built(defineCase("define_zzqxv"), f)
        },
        "ai_free" to {
            val f = env.build { it.putBoolean("pro_unlocked", false) }; env.open(f, ToolsTabAi.ID)
            Built(AuditCase("ai_free", reportOnly = true), f)
        },
        "ai_pro" to {
            val f = env.build {
                it.putBoolean("pro_unlocked", true).putBoolean("byo_enabled", true)
                    .putString("byo_endpoint", "https://example.com/v1").putString("byo_key", "sk-test")
            }
            env.open(f, ToolsTabAi.ID)
            Built(AuditCase("ai_pro", reportOnly = true), f)
        },
    )

    private fun transform(group: Int): Built {
        val f = env.build(); env.open(f, ToolsTabTransform.ID)
        val v = tabView<TransformTabView>(f)
        v.selectGroup(group)
        val name = TextTransforms.GROUPS[group].first
        val rowLabels = ToolsTabTransform.ROWS[name].orEmpty().map { it.label }
        val labels = Texts(*(TextTransforms.GROUPS.map { it.first } + rowLabels).toTypedArray())
        val keys = ToolsTabTransform.ROWS[name].orEmpty().flatMap { r -> r.options.map { it.first } }
        return Built(AuditCase("xform_${name.lowercase().substringBefore(' ')}", labels = labels,
            hits = { keys.mapNotNull { k -> v.optionHitBounds(k)?.let { r -> k to r } } }), f)
    }

    /** [fenced]: the generated text is a long one, which wraps to two lines at 12 sp (not prose: it is not part of the
     *  scale's body/label ratio) and must stay inside the preview box (`ToolsTabPwGenShortBodyTest` holds its size). */
    private fun pwCase(name: String, fenced: Boolean = false) = AuditCase(name, labels = POWER_LABELS, captions = Texts("Weak", "Fair", "Strong", "Very Strong"),
        exempt = if (fenced) Texts("re:\\S{12,}") else Texts(),
        hitExceptions = mapOf(
            "side:" to "the four side buttons stack in a 160 dp body: 4 x 44 dp would be 176 dp (they are 39 dp pitch)",
        ),
        within = { f -> if (!fenced) emptyList() else listOf("preview" to inPanel(tabView<PwGenTabView>(f), tabView<PwGenTabView>(f).previewRectForTest())) },
        hits = { f ->
            val v = tabView<PwGenTabView>(f)
            v.kindSegmentsForTest().mapIndexed { i, r -> (if (i == 0) "kind:password" else "kind:username") to r } +
                v.sideButtonRectsForTest().mapIndexed { i, r -> "side:$i" to r }
        })

    /** [r] (in a tab view's own pixels) in the panel's coordinates. */
    private fun inPanel(tab: View, r: RectF) = RectF(r).apply { offset(tab.left.toFloat(), tab.top.toFloat()) }

    private fun voiceHits(v: VoiceTabView, f: AuditFixture): List<Pair<String, RectF>> {
        val s = f.panel.scaleForTest()
        val r = v.modeBtnHitRect() ?: return emptyList()
        val px = du(r, s)
        val half = px.width() / 2f
        return listOf("hold" to RectF(px.left, px.top, px.left + half, px.bottom), "tap" to RectF(px.left + half, px.top, px.right, px.bottom))
    }

    private fun symbolHits(f: AuditFixture): List<Pair<String, RectF>> {
        val s = f.panel.scaleForTest()
        val cell = tabView<SymbolsTabView>(f).cellSizeForTest()
        return listOfNotNull(
            "category:strip" to RectF(0f, 0f, 150f * s, ToolsCategoryStrip.HEIGHT * s),
            cell?.let { "grid:cell" to RectF(0f, 0f, it.first, it.second) },
        )
    }

    private fun emojiHits(f: AuditFixture): List<Pair<String, RectF>> =
        ToolsTabAudit.clickables(f.panel, tabView<EmojiTabView>(f)).map { (n, r) ->
            (if (n.contains("category") || n.startsWith("search")) "cat:$n" else "cell:$n") to r
        }

    private fun stickerHits(f: AuditFixture): List<Pair<String, RectF>> =
        ToolsTabAudit.clickables(f.panel, tabView<StickerTabView>(f)).map { (n, r) -> "strip:$n" to r }

    private fun clipHits(f: AuditFixture): List<Pair<String, RectF>> {
        val v = tabView<ClipTabView>(f)
        val s = v.scaleForTest()
        return v.chipRectsForTest().mapIndexed { i, r -> "rail:chip$i" to du(r, s) } +
            listOfNotNull(v.searchBoxRectForTest()?.let { "rail:search" to du(it, s) }, v.pinHitRectForTest()?.let { "pin" to du(it, s) })
    }

    private fun gifHits(f: AuditFixture): List<Pair<String, RectF>> {
        val v = tabView<GifTabView>(f)
        val s = v.scaleForTest()
        return v.railHitRectsForTest().mapIndexed { i, r -> "rail:${if (i == 0) "search" else "recents"}" to du(r, s) }
    }

    private fun defineCase(name: String, landing: Boolean = false, open: Boolean = false) = AuditCase(
        name,
        // part of speech, sense numbers, the synonym / opposite lines and the credit are the entry's captions
        captions = Texts(
            "noun", "verb", "adjective", "adverb", "pronoun", "preposition", "conjunction", "interjection", "determiner", "article",
            "re:\\d{1,2}", "Synonyms:", "Opposite:", ",", "cheerful", "joyful", "contented", "delighted", "sad", "unhappy",
            "re:Definitions.*", "re:.*WordNet.*", "re:.*Clackpad.*", "Did you mean:", "Related:",
        ),
        // the language tiles are painted by LangTilePainter; the ghost words behind the landing are decoration
        exempt = Texts("re:(En|De|Fr|It|Es|Jp|Kr|Cn|Ar)"),
        ghostAlpha = 140,
        // the headword is the entry's title: 76 du, bigger than body by design
        titleAbovePx = 52f,
        scrolls = true,
        bodyFloorSp = 12f,
        floorReason = "the entry's gloss is a dense reading surface: ToolsType.BODY_DENSE, 12.1 sp, so ~3 senses show over the folded language row",
        prepare = { f ->
            val tab = (0 until f.panel.childCount).map { f.panel.getChildAt(it) }.filterIsInstance<DefineTabView>().single()
            val content = tab.contentViewForTest()
            content.directBody = true
            if (open) content.toggleLangRowForTest()
        },
        hitExceptions = mapOf("link:" to "tappable words sit in running text, like links"),
        hits = { f -> defineHits(f) },
    )

    private fun defineHits(f: AuditFixture): List<Pair<String, RectF>> {
        val tab = (0 until f.panel.childCount).map { f.panel.getChildAt(it) }.filterIsInstance<DefineTabView>().single()
        val c = tab.contentViewForTest()
        val s = f.panel.scaleForTest()
        return rects(
            "search" to du(c.searchHitForTest(), s),
            "chip" to c.chipHitForTest()?.let { du(it, s) },
        ) + c.langOptionsForTest().map { "lang:${it.first}" to du(it.third, s) } +
            c.hitsForTest().map { "link:${it.word}" to du(it.rect, s) }
    }
}
