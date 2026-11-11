package xyz.mdhv.clackpad

import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.openTab

/**
 * "The font size hierarchy is odd - the body text is smaller than the section label. I think it's
 * better when it's done the other way." The Transform tab drew its sub-tab strip (Case / Lines /
 * Encode / Decode) at 58 du over segment text of 54 du.
 *
 * [ToolsType] is the one small scale (BODY / LABEL / CAPTION, in design units), and its rule — a
 * label, title or heading is never larger than the text it labels — is checked here on what the
 * tabs actually DRAW ([TextCensus] records every string with the size it ends up at in px), at
 * every size a tab is given, not on constants: Transform fits its text to a narrow body at run
 * time, so a constant would prove nothing there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTypeScaleTest {

    @Before fun setUp() { MacroRecorder.discard(); resetMacroNamingStateForTest() }
    @After fun tearDown() { MacroRecorder.discard(); MacroRecorder.listener = null; resetMacroNamingStateForTest() }

    // ── the scale itself ─────────────────────────────────────────────────

    @Test
    fun `the scale is ordered, and meets the minimum legible sizes on the 405 dp phone`() {
        assertTrue(ToolsType.CAPTION <= ToolsType.LABEL && ToolsType.LABEL < ToolsType.BODY)
        val ratio = ToolsType.LABEL / ToolsType.BODY
        assertTrue("label is $ratio of body", ratio in ToolsType.LABEL_RATIO_MIN..ToolsType.LABEL_RATIO_MAX)
        assertTrue("body ${ToolsType.spOnPhone(ToolsType.BODY)} sp", ToolsType.spOnPhone(ToolsType.BODY) >= 14f)
        assertTrue("label ${ToolsType.spOnPhone(ToolsType.LABEL)} sp", ToolsType.spOnPhone(ToolsType.LABEL) >= 11f)
        assertTrue("caption ${ToolsType.spOnPhone(ToolsType.CAPTION)} sp", ToolsType.spOnPhone(ToolsType.CAPTION) >= 11f)
        assertEquals("a title over 42 du of body is capped at the body", 42f, ToolsType.title(48f, 42f), 0f)
        assertEquals("a title already under its body is left alone", 30f, ToolsType.title(30f, 42f), 0f)
        assertEquals(ToolsType.LABEL, ToolsType.label(ToolsType.BODY), 0.01f)
    }

    // ── Transform: the reported tab, at every size it is given ──────────

    private data class Body(val name: String, val wPx: Int, val hPx: Int, val scale: Float, val phoneLike: Boolean)

    private val bodies = listOf(
        Body("phone, bottom nav", 1215, 482, 1215 / 1637f, true),
        Body("phone, side nav column", 1039, 641, 1215 / 1637f, true),
        Body("a narrower body still", 800, 641, 1215 / 1637f, false),
        Body("288 dpi render (same pixels, lower density)", 1215, 482, 1215 / 1637f, true),
        Body("landscape board's panel", 2490, 382, 0.84f, false),
    )

    private fun transformView(b: Body): TransformTabView {
        val host = FakeToolsHost()
        val v = TransformTabView(RuntimeEnvironment.getApplication(), host, FakeToolsEnv(host, b.scale))
        v.measure(View.MeasureSpec.makeMeasureSpec(b.wPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(b.hPx, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, b.wPx, b.hPx)
        return v
    }

    @Test
    fun `Transform - the sub-tab titles and row labels are smaller than the segment text, never larger, in every category and body`() {
        val maxRatio = ToolsType.LABEL_RATIO_MAX + 0.01f
        for (b in bodies) {
            val v = transformView(b)
            for (g in TextTransforms.GROUPS.indices) {
                v.selectGroup(g)
                val c = TextCensus.of(v)
                val stripBottom = ToolsCategoryStrip.HEIGHT * b.scale
                val groupName = TextTransforms.GROUPS[g].first
                val what = "${b.name} / $groupName"
                val titles = c.runs.filter { it.y <= stripBottom && it.text in TextTransforms.GROUPS.map { gr -> gr.first } }
                assertEquals("$what: every sub-tab title is drawn", TextTransforms.GROUPS.size, titles.size)
                val rows = ToolsTabTransform.ROWS[groupName].orEmpty()
                val options = rows.flatMap { r -> r.options.map { (key, short) -> key to short } }.map { (key, short) ->
                    val rect = v.optionBounds(key)
                    assertNotNull("$what: option $key has bounds", rect)
                    c.runs.first { it.text == short && rect!!.contains(it.x, it.y) }
                }
                val rowLabels = rows.map { r -> c.runs.first { it.text == r.label && it.y > stripBottom && it.x < options.minOf { o -> o.x } } }
                val body = options.minOf { it.sizePx }
                assertTrue("$what: option sizes are one size, not ${options.map { it.sizePx }}", options.all { abs(it.sizePx - body) < 0.05f })
                for (t in titles + rowLabels) {
                    assertTrue("$what: label '${t.text}' ${t.sizePx}px is not under the body text's ${body}px",
                        t.sizePx < body)
                    assertTrue("$what: label '${t.text}' ${t.sizePx}px is ${t.sizePx / body} of the body's ${body}px (max $maxRatio)",
                        t.sizePx <= body * maxRatio)
                    assertTrue("$what: label '${t.text}' cap ${t.capPx} is not under the body's cap ${options.first().capPx}",
                        t.capPx <= options.first().capPx)
                }
                // minimum legible sizes, on the bodies a phone really has
                if (b.phoneLike) {
                    val density = 3f // the 405 dp xxhdpi phone the du are calibrated on
                    for (t in titles + rowLabels) assertTrue("$what: '${t.text}' ${t.sizePx / density} sp is under 11 sp", t.sizePx / density >= 11f - 0.05f)
                }
                // nothing clipped: every option's text inside its own segment, with room either side
                for ((key, short) in rows.flatMap { r -> r.options }) {
                    val rect = v.optionBounds(key)!!
                    val run = c.runs.first { it.text == short && rect.contains(it.x, it.y) }
                    val margin = (rect.width() - run.widthPx) / 2f
                    assertTrue("$what: '$short' ${run.widthPx}px in a ${rect.width()}px segment (margin $margin)", margin >= 20f * b.scale - 0.5f)
                }
                // …and every sub-tab title inside the body
                val lastTitle = titles.maxByOrNull { it.x }!!
                assertTrue("$what: '${lastTitle.text}' runs past the body", lastTitle.x + lastTitle.widthPx / 2f <= b.wPx)
            }
        }
    }

    @Test
    fun `Transform - the body text is at least 14 sp on the phone, and the labels 11 sp, where the body is not squeezed`() {
        val v = transformView(bodies[0])
        val c = TextCensus.of(v)
        val option = c.runs.first { it.text == "Pascal" }
        assertTrue("segment text ${option.sizePx / 3f} sp", option.sizePx / 3f >= 14f - 0.05f)
        val label = c.runs.first { it.text == "Code" }
        assertTrue("row label ${label.sizePx / 3f} sp", label.sizePx / 3f >= 11f - 0.05f)
    }

    // ── the other tabs the audit found with a label over its body ──────

    private fun censusOf(f: DeviceParityHarness.Fixture): List<TextCensus.Run> {
        DeviceParityHarness.settle(f)
        val b = f.panel.bodyBoundsForTest()
        val scale = f.panel.width / PortraitLayout.KBW.toFloat()
        return TextCensus.of(f.panel).runs.filter { it.y >= b.y * scale && it.y <= (b.y + b.h) * scale }
    }

    private fun List<TextCensus.Run>.px(text: String): Float = first { it.text == text }.sizePx

    private fun checkOtherTabs() {
        // Recovery: the heading is a title, no larger than the controls it heads
        run {
            val f = DeviceParityHarness.build { it.putString("recovery_window", "5m") }
            openTab(f, ToolsTabRecovery.ID)
            val c = censusOf(f)
            val heading = c.px("Delete something you typed and it shows up here")
            assertTrue("Recovery heading ${heading}px over its controls ${c.px("1 min")}px", heading <= c.px("1 min") + 0.05f)
            assertTrue("Recovery row label ${c.px("Keep deleted text")}px", c.px("Keep deleted text") <= c.px("1 min") + 0.05f)
            val off = DeviceParityHarness.build()
            openTab(off, ToolsTabRecovery.ID)
            val co = censusOf(off)
            assertTrue("Recovery (off) heading", co.px("Bring back text you deleted by mistake") <= co.px("1 min") + 0.05f)
        }
        // Macros: the record button's caption is no larger than the macro rows
        run {
            val names = listOf("Sign-off", "Delete word")
            val f = DeviceParityHarness.build { prefs ->
                prefs.putString(MacroStore.KEY_MACROS, MacroMath.encodeMacros(names.mapIndexed { i, n ->
                    MacroMath.Macro(n, List(i + 1) { MacroMath.MacroStep("commitText", listOf("step $it")) })
                }))
            }
            openTab(f, ToolsTabMacro.ID)
            val c = censusOf(f)
            // round 22: the record key's caption wraps under the key ("Record new" / "macro"), so look it up by its first word
            val caption = c.first { it.text.startsWith("Record") }.sizePx
            val row = c.first { it.text.startsWith("Sign-off") }.sizePx
            assertTrue("Macros caption ${caption}px over its rows ${row}px", caption <= row + 0.05f)
        }
        // Vernacular: the header is no larger than the link and Pause button it sits with
        run {
            val pkg = "com.example.chat"
            val f = DeviceParityHarness.build { it.putString("learned_words", """{"en@$pkg": {"trackpad": 4, "quic": 2}}""") }
            val field = android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            field.isAccessible = true
            field.set(f.service, android.view.inputmethod.EditorInfo().apply { packageName = pkg })
            openTab(f, ToolsTabVernacular.ID)
            val c = censusOf(f)
            assertTrue("Vernacular header ${c.px("Vernacular ON in this app")}px over Pause ${c.px("Pause")}px",
                c.px("Vernacular ON in this app") <= c.px("Pause") + 0.05f)
            assertTrue("header over the words", c.px("Vernacular ON in this app") <= c.px("trackpad") + 0.05f)
        }
        // One-handed: pill > chips > hint (the hint is a caption of the chips, not bigger than them)
        run {
            val f = DeviceParityHarness.build()
            DeviceParityHarness.token(f, "hand")
            val c = censusOf(f)
            val hint = c.first { it.text.startsWith("Narrows the keyboard") }.sizePx
            // round 22: the hint is text to read, the pill and the chips are controls - all of them ToolsType.BODY
            assertTrue("One-handed hint ${hint}px over its chips ${c.px("Right hand")}px", hint <= c.px("Right hand") + 0.05f)
            assertTrue("One-handed chips over the status pill", c.px("Right hand") <= c.px("One-handed: off") + 0.05f)
        }
    }

    @Test
    fun `no tab draws a heading, caption or label over the controls and text it labels - phone density`() {
        checkOtherTabs()
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `no tab draws a heading, caption or label over the controls and text it labels - 288 dpi`() {
        checkOtherTabs()
    }

    // ── round 22: the rule, for EVERY tab, on what is drawn ──────────────

    /**
     * Every Tools Panel tab in its states ([ToolsTabAuditCases]) at the 1215 px phone board: body text at least
     * 14 sp on the 405 dp phone (the Dictionary's gloss 12 sp, said so in its case), labels at most 0.83 x the body and at
     * least 11 sp, captions under the label, nothing clipped or printed over, every control 44 dp (the exceptions are
     * named in their cases, with why). The table goes to `build/device-parity/census/tabscale_<prefix>.tsv` first.
     */
    private fun auditEveryTab(prefix: String) {
        val env = PortraitAuditEnv()
        val rows = ArrayList<ToolsTabAudit.Row>()
        val failures = ArrayList<String>()
        val dump = StringBuilder()
        for ((name, build) in ToolsTabAuditCases(env).cases()) {
            MacroRecorder.discard(); resetMacroNamingStateForTest()
            val built = build()
            val r = ToolsTabAudit.audit(built.fixture, built.case, env)
            rows += r.rows
            failures += r.failures
            dump.append("== ").append(name).append('\n').append(r.dump.joinToString("\n")).append('\n')
        }
        ToolsTabAudit.write("tabscale_$prefix.tsv", ToolsTabAudit.tsv(rows, 3f))
        ToolsTabAudit.write("tabscale_${prefix}_runs.txt", dump.toString())
        assertTrue("${failures.size} findings:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `every tab obeys the scale on what it draws - phone density`() {
        auditEveryTab("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `every tab obeys the scale on what it draws - 288 dpi`() {
        auditEveryTab("lowdpi")
    }
}
