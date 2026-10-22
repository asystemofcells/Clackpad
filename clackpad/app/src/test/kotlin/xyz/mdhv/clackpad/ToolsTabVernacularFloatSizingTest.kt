package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Vernacular and Float tabs at a real phone's density (xxhdpi, 1215px
 * wide — the user's screenshots; also 1080px wide and landscape): every
 * control clears Android's 48dp minimum and every label is sized in design
 * units, while the tabs still do exactly what they did before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real text metrics, so widths and line counts are true
class ToolsTabVernacularFloatSizingTest {

    private val pkg = "com.example.chat"
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val widthPx: Int get() = context.resources.displayMetrics.widthPixels
    private val portraitScale: Float get() = widthPx / PortraitLayout.KBW.toFloat()
    private val minTargetPx get() = 48f * context.resources.displayMetrics.density

    /** The portrait body above the bottom nav bar (~651du on the phone). */
    private val portraitBodyPx: Int get() = (PortraitLayout.KBW * 0.4f * portraitScale).toInt()

    private class Calls {
        var saved: String? = null
        val toggled = mutableListOf<String>()
        var preset: Int? = null
        var floatMode: Boolean? = null
        var section: String? = null
    }

    private fun host(store: String, calls: Calls): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) { calls.section = section }
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = ""
        override fun textAfterCursor(n: Int): String = ""
        override fun speak(text: String) {}
        override fun clipHistory(): String = "[]"
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {}
        override fun clipDelete(id: String) {}
        override fun clipClear() {}
        override fun gifList(): String = "[]"
        override fun insertGif(name: String) {}
        override fun gifSearchOnline(query: String) {}
        override fun insertGifOnline(url: String) {}
        override fun stickerList(): String = "[]"
        override fun insertSticker(name: String) {}
        override fun saveStickerPng(bytes: ByteArray): String = ""
        override fun insertSignaturePng(bytes: ByteArray) {}
        override fun recognizeInk(payload: String) {}
        override fun aiSupported(): Boolean = true
        override fun aiRewrite(text: String, tone: String) {}
        override fun aiComplete(context: String) {}
        override fun translateText(text: String) {}
        override fun autoTranslate(source: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun learnedWords(): String = calls.saved ?: store
        override fun saveLearnedWords(json: String) { calls.saved = json }
        override fun currentAppPackage(): String = pkg
        override fun toggleVernPause(pkg: String): Boolean {
            calls.toggled += pkg
            val s = JSONObject(learnedWords())
            val off = s.optJSONArray("_offApps") ?: org.json.JSONArray()
            val list = (0 until off.length()).map { off.getString(it) }.toMutableList()
            val nowPaused = if (pkg in list) { list.remove(pkg); false } else { list.add(pkg); true }
            s.put("_offApps", org.json.JSONArray(list))
            calls.saved = s.toString()
            return nowPaused
        }
        override fun startVoice() {}
        override fun holdVoiceStart() {}
        override fun holdVoiceStop() {}
        override fun setVoiceHoldMode(on: Boolean) {}
        override fun recoveryHistory(): String = "[]"
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String { calls.floatMode = on; return "ok" }
        override fun setFloatPreset(i: Int) { calls.preset = i }
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override fun translateTargetLabel(): String = ""
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private fun env(host: ToolsHost, scale: Float = portraitScale, theme: SkinTheme = SkinTheme()) = object : ToolsTabEnv {
        override val host: ToolsHost = host
        override val theme: SkinTheme = theme
        override val scale: Float = scale
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    private fun laidOut(view: View, w: Int = widthPx, h: Int = portraitBodyPx): View {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun textViews(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { textViews(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun <T : View> find(v: View, type: Class<T>): T? = when {
        type.isInstance(v) -> type.cast(v)
        v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it), type) }
        else -> null
    }

    /** [v]'s bounds in [root]'s coordinates, through every ancestor's scroll. */
    private fun rectIn(root: View, v: View): Rect {
        var x = v.left
        var y = v.top
        var p = v.parent as View
        while (true) {
            x -= p.scrollX; y -= p.scrollY
            if (p === root) break
            x += p.left; y += p.top
            p = p.parent as View
        }
        return Rect(x, y, x + v.width, y + v.height)
    }

    /** The part of [v] that still takes touches: its rect cut by every
     *  ancestor's bounds (each clips its children), up to [root]. */
    private fun hitRect(root: View, v: View): Rect {
        val r = rectIn(root, v)
        var p = v.parent as View
        while (p !== root) {
            r.intersect(rectIn(root, p))
            p = p.parent as View
        }
        r.intersect(0, 0, root.width, root.height)
        return r
    }

    private fun List<TextView>.withText(s: String) = single { it.text.toString() == s }

    private fun du(v: TextView, scale: Float = portraitScale) = v.textSize / scale

    private fun assertTarget(what: String, v: View) =
        assertTrue("$what is ${v.width}x${v.height}px", v.width >= minTargetPx && v.height >= minTargetPx)

    private val link = "All apps →"

    private val store = """{
        "en@$pkg": {"trackpad": 9, "quic": 7, "buttom": 5, "sothing": 3, "emty": 1},
        "en@com.other.app": {"invoice": 30}
    }"""

    private val pausedStore = """{"_offApps": ["$pkg"], "en@$pkg": {"trackpad": 9, "quic": 7}}"""

    /** Ten words: five rows, more than the body shows. */
    private val longStore = """{"en@$pkg": {"w0": 20, "w1": 19, "w2": 18, "w3": 17, "w4": 16,
        "w5": 15, "w6": 14, "w7": 13, "w8": 12, "w9": 11}}"""

    private fun vernacular(calls: Calls = Calls(), s: String = store, theme: SkinTheme = SkinTheme()): View {
        val h = host(s, calls)
        return laidOut(VernacularTabView(context, h, env(h, theme = theme)))
    }

    private fun assertVernacularTargets(view: View) {
        val tvs = textViews(view)
        val removes = tvs.filter { it.text.toString() == "✕" }
        assertTrue(removes.isNotEmpty())
        removes.forEach { assertTarget("✕", it) }
        assertTarget("Pause/Resume", tvs.single { it.text.toString() == "Pause" || it.text.toString() == "Resume" })
        assertTarget("link", tvs.withText(link))
    }

    @Test
    fun `vernacular controls clear 48dp and its text is legible`() {
        val view = vernacular()
        assertVernacularTargets(view)
        assertEquals(5, textViews(view).count { it.text.toString() == "✕" })
        assertVernacularTargets(vernacular(s = pausedStore))

        val tvs = textViews(view)
        // round 22: the words, the status line, Pause and the link are the scale's BODY; only the count is a caption
        assertEquals(ToolsType.BODY, du(tvs.withText("trackpad")), 0.01f)
        assertEquals(ToolsType.CAPTION, du(tvs.withText("9")), 0.01f)
        assertEquals(ToolsType.BODY, du(tvs.withText("Vernacular ON in this app")), 0.01f)
        assertEquals(ToolsType.BODY, du(tvs.withText("Pause")), 0.01f)
        assertEquals(ToolsType.BODY, du(tvs.withText(link)), 0.01f)
    }

    @Test
    fun `vernacular words still read strongest first, this app only`() {
        val words = textViews(vernacular()).map { it.text.toString() }
            .filter { it in setOf("trackpad", "quic", "buttom", "sothing", "emty", "invoice") }
        assertEquals(listOf("trackpad", "quic", "buttom", "sothing", "emty"), words)
    }

    @Test
    fun `vernacular remove, pause and full-list link still do what they did`() {
        val calls = Calls()
        val view = vernacular(calls)
        textViews(view).single { it.contentDescription == "Forget quic" }.performClick()
        val saved = JSONObject(calls.saved!!)
        assertFalse(saved.getJSONObject("en@$pkg").has("quic"))
        assertTrue(saved.getJSONObject("en@$pkg").has("trackpad"))
        assertFalse(textViews(view).any { it.text.toString() == "quic" })

        textViews(view).withText("Pause").performClick()
        assertEquals(listOf(pkg), calls.toggled)
        assertEquals("Vernacular paused in this app", textViews(laidOut(view)).first().text.toString())
        assertTrue(textViews(view).any { it.text.toString() == "Resume" })

        textViews(view).withText(link).performClick()
        assertEquals("typing", calls.section)
    }

    @Test
    fun `the all-apps link shares the header row with the status line and Pause, over the words, clear of every ✕`() {
        val view = vernacular()
        val tvs = textViews(view)
        val linkRect = rectIn(view, tvs.withText(link))
        val statusRect = rectIn(view, tvs.withText("Vernacular ON in this app"))
        val scroller = find(view, ScrollView::class.java)!!
        // round 22: the header is the first thing IN the single scroller (it scrolls away with the words, so the list
        // gets the whole body); and ("All apps" being short) on the phone the status line, the link and Pause all share
        // ONE row, so the header costs the list a single row, not two (it took two when the link read "Full list & every app")
        val col = scroller.getChildAt(0) as ViewGroup
        val header = col.getChildAt(0)
        assertTrue("the link is in the header: ${header.top}..${header.bottom} vs $linkRect", linkRect.top >= header.top && linkRect.bottom <= header.bottom)
        val pauseRect = rectIn(view, tvs.withText("Pause"))
        assertTrue("one row: the link $linkRect and the status line $statusRect overlap vertically", linkRect.top < statusRect.bottom && statusRect.top < linkRect.bottom)
        assertTrue("the link is right of the status line", linkRect.left >= statusRect.right - 1)
        assertTrue("the link is left of Pause", linkRect.right <= pauseRect.left + 1)
        assertTrue("the header is one row: ${header.height}px vs a ${minTargetPx}px target", header.height < 2 * minTargetPx)
        val firstWord = rectIn(view, tvs.withText("trackpad"))
        assertTrue("link ends at ${linkRect.bottom}, the first word starts at ${firstWord.top}", linkRect.bottom <= firstWord.top)
        assertEquals("nothing below the list", view.bottom, rectIn(view, scroller).bottom)
        assertEquals("the header is the scroller's first child", 0, header.top - col.top)
    }

    @Test
    fun `three whole rows of words show once the header has scrolled away`() {
        val view = vernacular(s = longStore)
        val scroller = find(view, ScrollView::class.java)!!
        val col = scroller.getChildAt(0) as ViewGroup
        val row = col.getChildAt(1)
        assertTrue("the header scrolls with the words", col.getChildAt(0).height > 0 && scroller.height > col.getChildAt(0).height)
        assertTrue("list is ${scroller.height}px, rows ${row.height}px", scroller.height >= 3 * row.height)
        scroller.scrollTo(0, col.getChildAt(0).height)
        assertEquals("the header is gone", col.getChildAt(0).height, scroller.scrollY)
    }

    @Test
    fun `forgetting a word keeps the list where it was scrolled`() {
        val calls = Calls()
        val view = vernacular(calls, s = longStore)
        val scroller = find(view, ScrollView::class.java)!!
        val rowH = (scroller.getChildAt(0) as ViewGroup).getChildAt(1).height
        scroller.scrollTo(0, 3 * rowH)
        val y = scroller.scrollY
        assertTrue("scrolled to $y", y > 2 * rowH)
        textViews(view).single { it.contentDescription == "Forget w7" }.performClick()
        laidOut(view)
        assertFalse(JSONObject(calls.saved!!).getJSONObject("en@$pkg").has("w7"))
        assertEquals(y, find(view, ScrollView::class.java)!!.scrollY)

        textViews(view).withText("Pause").performClick()
        laidOut(view)
        assertEquals(y, find(view, ScrollView::class.java)!!.scrollY)
    }

    @Test
    fun `each word's count sits on the word's baseline`() {
        val tvs = textViews(vernacular())
        for ((w, n) in listOf("trackpad" to "9", "quic" to "7", "emty" to "1")) {
            val word = tvs.withText(w)
            val count = tvs.withText(n)
            val view = word.rootView
            assertEquals(
                "$w baseline vs its count",
                rectIn(view, word).top + word.baseline,
                rectIn(view, count).top + count.baseline,
            )
        }
    }

    @Test
    fun `Resume is filled from the user's glow colour`() {
        fun fill(theme: SkinTheme): IntArray {
            val resume = textViews(vernacular(s = pausedStore, theme = theme)).withText("Resume")
            return ((resume.background as InsetDrawable).drawable as GradientDrawable).colors!!
        }
        // The default glow keeps (within a few levels) the Float toggle's #6F5FD6 → #4A3FAE.
        for ((got, want) in fill(SkinTheme()).zip(listOf("#6F5FD6", "#4A3FAE").map(Color::parseColor))) {
            for (shift in listOf(16, 8, 0)) {
                assertEquals(((want shr shift) and 0xFF).toFloat(), ((got shr shift) and 0xFF).toFloat(), 6f)
            }
        }
        val teal = Color.parseColor("#14B8A6")
        val hsv = FloatArray(3)
        val glowHsv = FloatArray(3).also { Color.colorToHSV(teal, it) }
        for (c in fill(SkinTheme(glowColor = teal))) {
            Color.colorToHSV(c, hsv)
            assertEquals(glowHsv[0], hsv[0], 2f)
        }
    }

    @Test
    fun `float toggle and size chips clear 48dp and their text is legible`() {
        context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val calls = Calls()
        val h = host("{}", calls)
        val tvs = textViews(laidOut(FloatTabView(context, h, env(h))))
        val toggle = tvs.withText("Floating keyboard: off")
        assertTarget("toggle", toggle)
        assertTrue(du(toggle) >= 36f)
        for (letter in listOf("S", "M", "L")) {
            val chip = tvs.withText(letter)
            assertTarget(letter, chip)
            assertTrue(du(chip) >= 32f)
        }
        val hint = tvs.single { it.text.startsWith("Shows the vertical keyboard") }
        assertTrue(du(hint) >= 30f)
        assertTrue("hint wraps to ${hint.lineCount} lines", hint.lineCount in 1..2)
    }

    @Test
    fun `float toggle, chips and hint are evenly spaced`() {
        context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val h = host("{}", Calls())
        val view = laidOut(FloatTabView(context, h, env(h)))
        val tvs = textViews(view)
        fun visible(v: TextView): Rect = rectIn(view, v).apply {
            val b = v.background as InsetDrawable
            val pad = Rect().also { b.getPadding(it) }
            top += pad.top; bottom -= pad.bottom
        }
        val toggle = visible(tvs.withText("Floating keyboard: off"))
        val chip = visible(tvs.withText("S"))
        val hintView = tvs.single { it.text.startsWith("Shows the vertical keyboard") }
        val cap = Rect().also { hintView.paint.getTextBounds("S", 0, 1, it) }
        val hintCapTop = rectIn(view, hintView).top + hintView.baseline + cap.top
        val above = chip.top - toggle.bottom
        val below = hintCapTop - chip.bottom
        assertTrue("gaps $above / $below px", kotlin.math.abs(above - below) <= 3)
    }

    @Test
    fun `float chips and toggle still drive the host`() {
        context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val calls = Calls()
        val h = host("{}", calls)
        val view = laidOut(FloatTabView(context, h, env(h)))
        textViews(view).withText("M").performClick()
        assertEquals(1, calls.preset)
        textViews(view).withText("Floating keyboard: off").performClick()
        assertEquals(true, calls.floatMode)
        val on = textViews(laidOut(view)).withText("Floating keyboard: on")
        val hint = textViews(view).single { it.text.startsWith("Drag the top bar") }
        assertTrue("hint wraps to ${hint.lineCount} lines", hint.lineCount in 1..2)
        on.performClick()
        assertEquals(false, calls.floatMode)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `controls still clear 48dp on a 1080px-wide phone`() {
        assertEquals(1080, widthPx)
        val view = vernacular()
        assertVernacularTargets(view)
        assertVernacularTargets(vernacular(s = pausedStore))
        val scroller = find(view, ScrollView::class.java)!!
        assertTrue((scroller.getChildAt(0) as ViewGroup).getChildAt(0).height >= minTargetPx)

        context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val h = host("{}", Calls())
        val tvs = textViews(laidOut(FloatTabView(context, h, env(h))))
        assertTarget("toggle", tvs.withText("Floating keyboard: off"))
        listOf("S", "M", "L").forEach { assertTarget(it, tvs.withText(it)) }
    }

    @Test
    @Config(qualifiers = "w900dp-h405dp-xxhdpi")
    fun `the short landscape body still shows the list, the link and every Float control`() {
        val scale = widthPx / LandportLayout.LW.toFloat()
        // the panel body beside the console's side column: ~455 design units tall (item B's landscape audit measured it)
        val bodyH = (455f * scale).toInt()

        val h = host(longStore, Calls())
        val vern = laidOut(VernacularTabView(context, h, env(h, scale)), widthPx, bodyH)
        val scroller = find(vern, ScrollView::class.java)!!
        val firstCell = rectIn(vern, (((scroller.getChildAt(0) as ViewGroup).getChildAt(1)) as ViewGroup).getChildAt(0))
        assertTrue("list is ${scroller.width}x${scroller.height}px", scroller.height >= firstCell.height() * 2 && scroller.width > widthPx / 2)
        val tvs = textViews(vern)
        for (v in listOf(tvs.withText(link), tvs.withText("Pause"), tvs.withText("w0"))) {
            val r = rectIn(vern, v)
            assertTrue("${v.text} at $r in ${widthPx}x$bodyH", r.left >= 0 && r.right <= widthPx && r.centerY() in 0..bodyH)
        }
        // the status line, the link and Pause share ONE header row on the wide panel; the first words are under it
        assertEquals("the link and Pause share a row", rectIn(vern, tvs.withText("Pause")).centerY(), rectIn(vern, tvs.withText(link)).centerY())
        assertTrue("the first word is under the header", rectIn(vern, tvs.withText("w0")).top >= rectIn(vern, tvs.withText("Pause")).bottom - 1)
        for (v in listOf(tvs.withText(link), tvs.withText("Pause"), tvs.first { it.text.toString() == "✕" })) {
            val hit = hitRect(vern, v)
            assertTrue("${v.text} takes touches over $hit", hit.width() >= minTargetPx && hit.height() >= minTargetPx)
        }

        context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val fh = host("{}", Calls())
        val float = laidOut(FloatTabView(context, fh, env(fh, scale)), widthPx, bodyH)
        val ftv = textViews(float)
        val hint = ftv.single { it.text.startsWith("Shows the vertical keyboard") }
        assertTrue("hint wraps to ${hint.lineCount} lines", hint.lineCount in 1..2)
        for (v in listOf(ftv.withText("Floating keyboard: off"), ftv.withText("S"), ftv.withText("L"), hint)) {
            val r = rectIn(float, v)
            val pad = Rect().also { v.background?.getPadding(it) }
            assertTrue(
                "${v.text} at $r in ${widthPx}x$bodyH",
                r.left >= 0 && r.right <= widthPx && r.top + pad.top >= 0 && r.bottom - pad.bottom <= bodyH,
            )
        }
        for (v in listOf(ftv.withText("Floating keyboard: off"), ftv.withText("S"), ftv.withText("M"), ftv.withText("L"))) {
            val hit = hitRect(float, v)
            assertTrue("${v.text} takes touches over $hit", hit.width() >= minTargetPx && hit.height() >= minTargetPx)
        }
        // The pill is drawn as tall as the chips, not squeezed.
        val pill = rectIn(float, ftv.withText("Floating keyboard: off")).height() -
            Rect().also { ftv.withText("Floating keyboard: off").background.getPadding(it) }.let { it.top + it.bottom }
        assertEquals(132f * scale, pill.toFloat(), 2f) // 132 du since round 22 (the toggle's text is the scale's BODY)
    }
}
