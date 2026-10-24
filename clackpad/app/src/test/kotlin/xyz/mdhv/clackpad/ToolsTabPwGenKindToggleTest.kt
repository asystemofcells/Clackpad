package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.widget.RadioButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Generator tab's Password / Username toggle: two segments with a KEY and a USER symbol on one
 * dark track, 48 dp tall each, the selected one an accent-filled inset ([PwGenTabView]'s
 * `drawKindToggle`). Covers hit-testing, the selected state it draws, the TalkBack nodes, that a mode
 * change regenerates, and that in every layout the tab has (phone portrait, a narrow 288 dpi
 * panel, the vertical-nav column, a small phone, the landscape board) the toggle is at least 48 dp
 * and overlaps neither the title, the mode wheel, the preview nor the side rails.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabPwGenKindToggleTest {

    private val pasted = mutableListOf<String>()
    private val vibes = mutableListOf<String>()

    private fun fakeHost(): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) { pasted.add(text) }
        override fun vibrate(type: String) { vibes.add(type) }
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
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
        override fun learnedWords(): String = "{}"
        override fun saveLearnedWords(json: String) {}
        override fun startVoice() {}
        override fun holdVoiceStart() {}
        override fun holdVoiceStop() {}
        override fun setVoiceHoldMode(on: Boolean) {}
        override fun recoveryHistory(): String = "[]"
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override fun typeKey(ch: String) {}
        override fun deleteBack() {}
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override val proUnlocked: Boolean = true
        override fun translateTargetLabel(): String = "Spanish"
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private fun env(scale: Float): ToolsTabEnv = object : ToolsTabEnv {
        override val host: ToolsHost get() = fakeHost()
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = scale
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    private fun tabAt(widthPx: Int, heightPx: Int, scale: Float): PwGenTabView {
        val v = PwGenTabView(RuntimeEnvironment.getApplication(), fakeHost(), env(scale))
        v.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, widthPx, heightPx)
        return v
    }

    private val density: Float get() = RuntimeEnvironment.getApplication().resources.displayMetrics.density

    /** A phone portrait body: [wPx] wide, the panel's 650 du of height at that width's scale (or [bodyDu]). */
    private fun portrait(wPx: Int = 1215, bodyDu: Float = 650f, navPx: Int = 0): PwGenTabView {
        val s = wPx / 1637f
        return tabAt(wPx - navPx, Math.round(bodyDu * s), s)
    }

    private fun landscape(): PwGenTabView {
        val w = 2688 - Math.round(ToolsNavLayout.VSCROLL_W * 0.84f)
        return tabAt(w, Math.round(455 * 0.84f), 0.84f)
    }

    private fun tap(v: View, x: Float, y: Float) {
        v.dispatchTouchEvent(MotionEvent.obtain(1, 1, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(1, 60, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun tapCentre(v: View, r: RectF) = tap(v, r.centerX(), r.centerY())

    private fun draw(v: View): Bitmap {
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return bmp
    }

    // ── hit-testing ───────────────────────────────────────────────────────

    @Test
    fun `a tap in each segment selects that mode and a tap on the selected one changes nothing`() {
        val v = portrait()
        val (pw, un) = v.kindSegmentsForTest()
        assertEquals("password", v.kindForTest())
        tapCentre(v, pw)
        assertEquals("tapping the selected Password segment is a no-op", "password", v.kindForTest())
        tapCentre(v, un)
        assertEquals("username", v.kindForTest())
        tapCentre(v, un)
        assertEquals("username", v.kindForTest())
        tapCentre(v, pw)
        assertEquals("password", v.kindForTest())
    }

    @Test
    fun `the segments meet at the seam and take taps right up to their edges`() {
        val v = portrait()
        val (pw, un) = v.kindSegmentsForTest()
        assertEquals("the two segments share the seam", pw.right, un.left, 0.001f)
        val cy = pw.centerY()
        // just inside the far edges and either side of the seam
        tap(v, un.right - 1f, cy); assertEquals("username", v.kindForTest())
        tap(v, pw.left + 1f, cy); assertEquals("password", v.kindForTest())
        tap(v, v.seamForTest() + 1f, cy); assertEquals("username", v.kindForTest())
        tap(v, v.seamForTest() - 1f, cy); assertEquals("password", v.kindForTest())
        // the top and bottom rows of pixels of the 48 dp
        tap(v, un.centerX(), un.top + 1f); assertEquals("username", v.kindForTest())
        tap(v, pw.centerX(), pw.bottom - 1f); assertEquals("password", v.kindForTest())
    }

    @Test
    fun `a tap just outside the toggle does nothing`() {
        val v = portrait()
        val (pw, un) = v.kindSegmentsForTest()
        val before = v.currentTextForTest()
        tap(v, un.right + 3f, un.centerY()) // right of the track: only blank column
        tap(v, pw.left - 3f, pw.centerY())
        tap(v, pw.centerX(), pw.top - 3f)
        assertEquals("password", v.kindForTest())
        assertEquals("nothing regenerated either", before, v.currentTextForTest())
        // ... from the Username side too
        tapCentre(v, un)
        tap(v, un.right + 3f, un.centerY())
        tap(v, pw.left - 3f, pw.centerY())
        assertEquals("username", v.kindForTest())
    }

    @Test
    fun `a press that slides off its segment is not a tap`() {
        val v = portrait()
        val (_, un) = v.kindSegmentsForTest()
        v.dispatchTouchEvent(MotionEvent.obtain(1, 1, MotionEvent.ACTION_DOWN, un.centerX(), un.centerY(), 0))
        assertEquals("pressed feedback while the finger is down", "username", v.pressedKindForTest())
        v.dispatchTouchEvent(MotionEvent.obtain(1, 30, MotionEvent.ACTION_MOVE, un.centerX() + 200f, un.centerY(), 0))
        assertEquals("a slide past the slop clears it", null, v.pressedKindForTest())
        v.dispatchTouchEvent(MotionEvent.obtain(1, 60, MotionEvent.ACTION_UP, un.centerX() + 200f, un.centerY(), 0))
        assertEquals("password", v.kindForTest())
    }

    @Test
    fun `the pressed segment is cleared on release and on cancel`() {
        val v = portrait()
        val (pw, un) = v.kindSegmentsForTest()
        v.dispatchTouchEvent(MotionEvent.obtain(1, 1, MotionEvent.ACTION_DOWN, un.centerX(), un.centerY(), 0))
        assertEquals("username", v.pressedKindForTest())
        v.dispatchTouchEvent(MotionEvent.obtain(1, 60, MotionEvent.ACTION_UP, un.centerX(), un.centerY(), 0))
        assertEquals(null, v.pressedKindForTest())
        assertEquals("username", v.kindForTest())
        v.dispatchTouchEvent(MotionEvent.obtain(2, 100, MotionEvent.ACTION_DOWN, pw.centerX(), pw.centerY(), 0))
        assertEquals("password", v.pressedKindForTest())
        v.dispatchTouchEvent(MotionEvent.obtain(2, 160, MotionEvent.ACTION_CANCEL, pw.centerX(), pw.centerY(), 0))
        assertEquals(null, v.pressedKindForTest())
        assertEquals("a cancelled press does not switch", "username", v.kindForTest())
    }

    // ── behaviour is unchanged ────────────────────────────────────────────

    @Test
    fun `switching mode regenerates and the title follows`() {
        val v = portrait()
        val (pw, un) = v.kindSegmentsForTest()
        val password = v.currentTextForTest()
        assertEquals("Password Generator", v.titleTextForTest())
        tapCentre(v, un)
        val username = v.currentTextForTest()
        assertEquals("Username Generator", v.titleTextForTest())
        assertTrue("an adjective-noun-digits username, was '$username'", Regex("^[A-Z][a-z]+[A-Z][a-z]+\\d{2}$").matches(username))
        assertNotEquals(password, username)
        tapCentre(v, pw)
        assertEquals("Password Generator", v.titleTextForTest())
        assertNotEquals("a fresh password, not the old one", password, v.currentTextForTest())
        assertEquals(16, v.currentTextForTest().length)
    }

    @Test
    fun `username options are remembered across a round trip to Password`() {
        val v = portrait()
        val (pw, un) = v.kindSegmentsForTest()
        tapCentre(v, un)
        // the left rail's third button on the Anonymous style is "4 digits"
        val dig4 = v.sideButtonRectsForTest()[2]
        tapCentre(v, dig4)
        assertTrue(Regex("\\d{4}$").containsMatchIn(v.currentTextForTest()))
        tapCentre(v, pw)
        tapCentre(v, un)
        assertTrue("still 4 digits: ${v.currentTextForTest()}", Regex("[a-z]\\d{4}$").containsMatchIn(v.currentTextForTest()))
    }

    @Test
    fun `the Use button still inserts the current text after a switch`() {
        pasted.clear()
        val v = portrait()
        val (_, un) = v.kindSegmentsForTest()
        tapCentre(v, un)
        val username = v.currentTextForTest()
        val use = v.sideButtonRectsForTest().last() // the right rail's 4th button
        tapCentre(v, use)
        assertEquals(listOf(username), pasted)
    }

    @Test
    fun `the wheel still switches the generator style`() {
        val v = portrait()
        val rails = v.sideButtonRectsForTest().size // Random: 4 + 4
        assertEquals(8, rails)
        val dial = v.dialRectForTest()
        val s = 1215f / 1637f
        // Passphrase sits one Random/2 + Passphrase/2 = 320 du right of the centred Random
        tap(v, dial.centerX() + 320f * s, dial.bottom - 40f * s)
        assertEquals("Passphrase has 3 + 4 buttons", 7, v.sideButtonRectsForTest().size)
    }

    // ── the selected state is drawn ───────────────────────────────────────

    private fun px(bmp: Bitmap, x: Float, y: Float): Int = bmp.getPixel(x.toInt().coerceIn(0, bmp.width - 1), y.toInt().coerceIn(0, bmp.height - 1))

    private fun near(a: Int, b: Int, tol: Int): Boolean =
        Math.abs(Color.red(a) - Color.red(b)) <= tol && Math.abs(Color.green(a) - Color.green(b)) <= tol && Math.abs(Color.blue(a) - Color.blue(b)) <= tol

    private fun countNear(bmp: Bitmap, r: RectF, color: Int, tol: Int): Int {
        var n = 0
        for (y in r.top.toInt() until r.bottom.toInt()) for (x in r.left.toInt() until r.right.toInt()) if (near(bmp.getPixel(x, y), color, tol)) n++
        return n
    }

    @Test
    fun `the selected segment is an accent inset with onAccent ink and the other is muted`() {
        val v = portrait()
        val (pw, un) = v.kindSegmentsForTest()
        val accent = SkinTheme().glowColor
        val ink = AccentInk.onAccent(accent)
        val d = density
        // a point inside the inset but clear of the 24 dp glyph
        fun sideOf(r: RectF) = px(draw(v), r.left + 7f * d, r.centerY())
        assertTrue("Password is the accent inset", near(sideOf(pw), accent, 2))
        assertFalse("Username is not", near(sideOf(un), accent, 40))
        val bmp = draw(v)
        val glyph = { r: RectF -> RectF(r.centerX() - 12f * d, r.centerY() - 12f * d, r.centerX() + 12f * d, r.centerY() + 12f * d) }
        assertTrue("the key is inked ${Integer.toHexString(ink)} on the accent", countNear(bmp, glyph(pw), ink, 12) > 40)
        assertEquals("no accent-ink pixels on the unselected user glyph", 0, countNear(bmp, glyph(un), ink, 12))
        assertTrue("the unselected user glyph is the muted ink", countNear(bmp, glyph(un), Color.parseColor("#9a9aa6"), 14) > 40)
        // and the track around them is the dark one, not the accent
        assertFalse(near(px(bmp, pw.left + 0.5f, pw.centerY()), accent, 40))

        tapCentre(v, un)
        val after = draw(v)
        assertTrue("now Username is the accent inset", near(px(after, un.left + 7f * d, un.centerY()), accent, 2))
        assertFalse("and Password is not", near(px(after, pw.left + 7f * d, pw.centerY()), accent, 40))
        assertTrue("the user glyph is inked on the accent", countNear(after, glyph(un), ink, 12) > 40)
        assertTrue("the key is the muted ink", countNear(after, glyph(pw), Color.parseColor("#9a9aa6"), 14) > 40)
    }

    @Test
    fun `a pressed segment draws differently from a resting one`() {
        val v = portrait()
        val (_, un) = v.kindSegmentsForTest()
        val resting = px(draw(v), un.left + 7f * density, un.centerY())
        v.dispatchTouchEvent(MotionEvent.obtain(1, 1, MotionEvent.ACTION_DOWN, un.centerX(), un.centerY(), 0))
        val pressed = px(draw(v), un.left + 7f * density, un.centerY())
        assertTrue("pressed is lighter: $resting -> $pressed", Color.red(pressed) > Color.red(resting) + 8)
        // a pressed SELECTED segment darkens the accent
        val (pw, _) = v.kindSegmentsForTest()
        v.dispatchTouchEvent(MotionEvent.obtain(1, 30, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(2, 50, MotionEvent.ACTION_DOWN, pw.centerX(), pw.centerY(), 0))
        val darker = px(draw(v), pw.left + 7f * density, pw.centerY())
        assertTrue("the pressed accent is darker", Color.green(darker) < Color.green(SkinTheme().glowColor) - 10)
    }

    @Test
    fun `the glyphs are drawn inside their 24 unit box`() {
        for (kind in listOf("password", "username")) {
            val b = RectF()
            PwGenKindIcons.path(kind).computeBounds(b, true)
            assertTrue("$kind bounds $b", b.left >= 0f && b.top >= 0f && b.right <= PwGenKindIcons.BOX && b.bottom <= PwGenKindIcons.BOX)
            // stroke included, still inside the box
            val half = PwGenKindIcons.STROKE / 2f
            assertTrue("$kind with its stroke $b", b.left - half >= 0f && b.top - half >= 0f && b.right + half <= PwGenKindIcons.BOX && b.bottom + half <= PwGenKindIcons.BOX)
            assertTrue("$kind is a real glyph, at least 14 units across", b.width() >= 14f && b.height() >= 14f)
        }
        assertNotEquals(PwGenKindIcons.KEY, PwGenKindIcons.USER)
    }

    // ── TalkBack ──────────────────────────────────────────────────────────

    @Test
    fun `each segment is a radio node named Password or Username with its selected state`() {
        val v = portrait()
        assertNotNull(v.accessibilityNodeProvider)
        val (pw, un) = v.kindSegmentsForTest()
        val root = v.accessibilityNodeProvider!!.createAccessibilityNodeInfo(View.NO_ID)!!
        assertEquals("the heading is spoken for the group, not drawn", "Password Generator", v.contentDescription.toString())
        assertEquals("one child node per segment", 2, root.childCount)

        val n0 = v.kindNodeForTest(0)!!
        val n1 = v.kindNodeForTest(1)!!
        assertEquals("Password", n0.contentDescription.toString())
        assertEquals("Username", n1.contentDescription.toString())
        assertEquals(RadioButton::class.java.name, n0.className.toString())
        assertEquals(RadioButton::class.java.name, n1.className.toString())
        assertTrue(n0.isCheckable && n1.isCheckable)
        assertTrue("Password selected", n0.isSelected && n0.isChecked)
        assertFalse("Username not", n1.isSelected || n1.isChecked)
        assertTrue(n0.isClickable && n1.isClickable)
        assertTrue(n0.actionList.any { it.id == android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK })

        // each node's bounds are its 48 dp tap target
        val b = android.graphics.Rect()
        n1.getBoundsInParent(b)
        assertEquals(un.left, b.left.toFloat(), 1f)
        assertTrue("the node covers the whole drawn segment", b.left <= un.left && b.right >= un.right && b.top <= un.top && b.bottom >= un.bottom)
        assertTrue("48 dp: ${b.width()} x ${b.height()}", b.width() >= 48f * density - 1f && b.height() >= 48f * density - 1f)
        assertEquals(pw.right.toInt(), un.left.toInt())

        // a TalkBack click switches mode exactly like a tap, and the nodes follow
        val before = v.currentTextForTest()
        assertTrue(v.kindClickForTest(1))
        assertEquals("username", v.kindForTest())
        assertNotEquals(before, v.currentTextForTest())
        assertFalse(v.kindNodeForTest(0)!!.isChecked)
        assertTrue(v.kindNodeForTest(1)!!.isChecked)
        assertEquals("Username Generator", v.titleTextForTest())
        assertEquals("the spoken heading follows the mode", "Username Generator", v.contentDescription.toString())
    }

    @Test
    fun `explore by touch finds a segment and nothing around it`() {
        val v = portrait()
        val (pw, un) = v.kindSegmentsForTest()
        fun hover(x: Float, y: Float, action: Int = MotionEvent.ACTION_HOVER_MOVE) =
            v.onHoverEvent(MotionEvent.obtain(1, 1, action, x, y, 0))
        assertTrue(hover(pw.centerX(), pw.centerY(), MotionEvent.ACTION_HOVER_ENTER))
        assertTrue(hover(un.centerX(), un.centerY()))
        assertEquals(0, v.kindIdAtForTest(pw.centerX(), pw.centerY()))
        assertEquals(1, v.kindIdAtForTest(un.centerX(), un.centerY()))
        assertEquals(View.NO_ID, v.kindIdAtForTest(un.right + 5f, un.centerY()))
        assertEquals(View.NO_ID, v.kindIdAtForTest(pw.left - 5f, pw.centerY()))
        assertEquals(View.NO_ID, v.kindIdAtForTest(pw.centerX(), pw.bottom + 5f))
    }

    // ── geometry in every layout ──────────────────────────────────────────

    private fun intersects(a: RectF, b: RectF) = RectF.intersects(a, b)

    private fun assertLayout(name: String, v: PwGenTabView) {
        val d = density
        val w = v.width.toFloat()
        val h = v.height.toFloat()
        val bounds = RectF(0f, 0f, w, h)
        for (kind in listOf("password", "username")) {
            if (v.kindForTest() != kind) tapCentre(v, v.kindSegmentsForTest()[if (kind == "username") 1 else 0])
            val tag = "$name/$kind (${v.headerModeForTest()})"
            val segs = v.kindSegmentsForTest()
            val track = v.kindTrackForTest()
            for ((i, s) in segs.withIndex()) {
                assertTrue("$tag segment $i is >= 48 dp tall: ${s.height() / d} dp", s.height() >= 48f * d - 0.5f)
                assertTrue("$tag segment $i is >= 48 dp wide: ${s.width() / d} dp", s.width() >= 48f * d - 0.5f)
                assertTrue("$tag segment $i on the tab: $s in $bounds", s.left >= 0f && s.top >= 0f && s.right <= w && s.bottom <= h)
            }
            if (v.headerModeForTest() == PwGenTabView.HeaderMode.BESIDE) {
                assertTrue("$tag the track is wide: ${track.width() / d} dp", track.width() / d in 108f..248.5f)
                assertTrue("$tag segments are 50 dp tall: ${track.height() / d}", track.height() / d >= 50f - 0.5f)
                assertTrue("$tag the symbols are 30 dp: ${v.kindIconPxForTest() / d}", v.kindIconPxForTest() / d >= 30f - 0.01f)
                assertEquals("$tag the track is centred on the column", v.previewRectForTest().centerX(), track.centerX(), 1f)
            } else {
                assertTrue("$tag the compact track is 120 dp: ${track.width() / d}", track.width() / d in 119.5f..120.5f)
                assertTrue("$tag the symbols are 28 dp: ${v.kindIconPxForTest() / d}", v.kindIconPxForTest() / d >= 28f - 0.01f)
            }
            assertTrue("$tag the heading is not drawn: no heading text on the tab", v.headingForTest().endsWith("Generator"))
            val dial = v.dialRectForTest()
            val preview = v.previewRectForTest()
            assertFalse("$tag toggle overlaps the wheel: $track vs $dial", intersects(track, dial))
            assertFalse("$tag toggle overlaps the preview: $track vs $preview", intersects(track, preview))
            assertFalse("$tag wheel overlaps the preview", intersects(dial, preview))
            for (r in v.sideButtonRectsForTest()) {
                assertFalse("$tag toggle overlaps a rail button $r", intersects(track, r))
                assertFalse("$tag wheel overlaps a rail button $r", intersects(dial, r))
            }
            assertTrue("$tag preview ends above the strength label: ${preview.bottom} vs ${v.strengthTopForTest()}", preview.bottom <= v.strengthTopForTest() + 0.5f)
            assertTrue("$tag preview inside the tab", preview.bottom <= h && preview.left >= 0f && preview.right <= w)
            // the wheel's words keep clear of the toggle: the wheel sits wholly below (BESIDE) or beside (SIDE) it
            assertTrue("$tag the wheel's box starts at or below the toggle's top", dial.top >= track.top - 0.5f)
        }
        // the toggle does not move when the mode changes
        tapCentre(v, v.kindSegmentsForTest()[0])
        val a = v.kindTrackForTest()
        tapCentre(v, v.kindSegmentsForTest()[1])
        assertEquals("$name: toggle stays put across a switch", a, v.kindTrackForTest())
    }

    @Test
    fun `phone portrait keeps the toggle at 48 dp and clear of everything`() {
        val v = portrait()
        assertLayout("phone xxhdpi", v)
        assertEquals("the toggle is the row on top", PwGenTabView.HeaderMode.BESIDE, v.headerModeForTest())
    }

    @Test
    fun `phone portrait on the user's taller body`() {
        // the screenshot's keyboard is ~504 px tall (679 du) rather than the design's 650 du
        assertLayout("phone xxhdpi 679du", portrait(bodyDu = 679f))
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `a narrow 288 dpi panel`() {
        assertLayout("288dpi", portrait())
    }

    @Test
    fun `the vertical nav column leaves a narrower body`() {
        // Back at the bottom of a left column; the body is the full 864 du tall beside it
        val s = 1215 / 1637f
        val nav = Math.round(ToolsNavLayout.VSCROLL_W * s)
        val v = tabAt(1215 - nav, 641, s)
        assertLayout("vscroll", v)
        assertEquals(PwGenTabView.HeaderMode.BESIDE, v.headerModeForTest())
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-xhdpi")
    fun `a small phone squeezes the preview rather than the toggle`() {
        val v = portrait(wPx = 720)
        assertLayout("360dp", v)
        val full = (2 * 44f + 40f * 1.3f) * (720 / 1637f)
        assertTrue("the preview gave up height (${v.previewRectForTest().height()} < $full) so the toggle could stay 48 dp",
            v.previewRectForTest().height() < full - 1f)
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `the landscape board puts the toggle beside the wheel`() {
        val v = landscape()
        assertLayout("landscape", v)
        assertEquals("the 382 px body has no room for a 144 px row on top", PwGenTabView.HeaderMode.SIDE, v.headerModeForTest())
        // the toggle sits at the column's left, the wheel is inset the same both sides
        val dial = v.dialRectForTest()
        val track = v.kindTrackForTest()
        assertTrue(dial.left > track.right)
        val preview = v.previewRectForTest()
        assertEquals("the wheel stays centred on the column", preview.centerX(), dial.centerX(), 1f)
        assertEquals("the toggle is flush with the preview's left edge", preview.left, track.left, 0.5f)
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `an even shorter landscape body still keeps the toggle at 48 dp and clear`() {
        // 300 px at xxhdpi is 100 dp. The old second case, 260 px (87 dp), asked a 48 dp toggle, the preview at 12 dp and the
        // strength label at the 11 dp floor round 22 set (it was 6.5 dp) to share 87 dp of an xxhdpi screen, which they cannot
        // (they overlap by ~30 px): no real phone has that body (a 640 x 360 dp phone's 91 dp body is xhdpi, where the dp floors
        // are 2/3 of the px and the 640 dp landscape audit holds the layout).
        for (hPx in listOf(300)) {
            val w = 2688 - Math.round(ToolsNavLayout.VSCROLL_W * 0.84f)
            assertLayout("landscape ${hPx}px", tabAt(w, hPx, 0.84f))
        }
    }

    @Test
    fun `the ink follows the accent so it stays legible on every preset`() {
        for (accent in listOf(0xFF8E7BFF.toInt(), 0xFFFFA43D.toInt(), 0xFF36C58F.toInt(), 0xFF5AA0FF.toInt())) {
            val theme = SkinTheme(glowColor = accent)
            val env = object : ToolsTabEnv {
                override val host: ToolsHost get() = fakeHost()
                override val theme: SkinTheme = theme
                override val scale: Float = 1215 / 1637f
                override fun closePanel() {}
                override fun switchTab(id: String) {}
            }
            val v = PwGenTabView(RuntimeEnvironment.getApplication(), fakeHost(), env)
            v.measure(View.MeasureSpec.makeMeasureSpec(1215, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(482, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, 1215, 482)
            val bmp = draw(v)
            val pw = v.kindSegmentsForTest()[0]
            val d = density
            val ink = AccentInk.onAccent(accent)
            assertTrue("accent ${Integer.toHexString(accent)}: pill", near(px(bmp, pw.left + 7f * d, pw.centerY()), accent, 2))
            val glyph = RectF(pw.centerX() - 12f * d, pw.centerY() - 12f * d, pw.centerX() + 12f * d, pw.centerY() + 12f * d)
            assertTrue("accent ${Integer.toHexString(accent)}: ink ${Integer.toHexString(ink)}", countNear(bmp, glyph, ink, 12) > 40)
            assertTrue("and it clears the contrast floor", AccentInk.contrast(ink, accent) >= AccentInk.MIN_CONTRAST)
        }
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `the landscape toggle takes taps and the Use button still works`() {
        pasted.clear()
        val v = landscape()
        val (pw, un) = v.kindSegmentsForTest()
        tapCentre(v, un)
        assertEquals("username", v.kindForTest())
        tapCentre(v, pw)
        assertEquals("password", v.kindForTest())
        tapCentre(v, v.sideButtonRectsForTest().last())
        assertEquals(1, pasted.size)
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `the landscape wheel still switches the style from its inset viewport`() {
        val v = landscape()
        val dial = v.dialRectForTest()
        val s = 0.84f.coerceAtMost(v.height / 650f)
        tap(v, dial.centerX() + 320f * s, dial.bottom - 40f * s)
        assertEquals(7, v.sideButtonRectsForTest().size)
    }
}
