package xyz.mdhv.clackpad

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression coverage for "opening one of the things on the Trackpad Row
 * shouldn't also show the bottom strip with the Back button and all that" —
 * [NativeToolsPanel.open]'s new `suppressNav` param. Pins [NativeToolsPanel]'s
 * own half of the feature: no nav bar drawn, the body gets the panel's full
 * bounds instead of [ToolsNavLayout.bodyBounds], nothing in the old Back/tab
 * region is tappable, and nothing is exposed to accessibility there — all via
 * the same "read the computed value/seam directly" technique
 * [NativeToolsPanelOffListActiveTabTest]/[NativeToolsPanelBackLabelAlignmentTest]
 * already use, not a rasterised bitmap. The HOST half (hiding the Trackpad
 * Row's own nav position swap, the container's topMargin, the row-icon
 * open/close toggle) is covered separately in
 * [HorizKeebServiceToolsRowModeTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeToolsPanelSuppressNavTest {

    private fun fakeHost(): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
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
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    private val kbw = PortraitLayout.KBW
    private val kbh = 2000

    private fun panel(): NativeToolsPanel {
        val context = RuntimeEnvironment.getApplication()
        val panel = NativeToolsPanel(context, fakeHost())
        panel.setGeometry(kbw = kbw, kbh = kbh, scale = 1f)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(kbw, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(kbh, android.view.View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, kbw, kbh)
        return panel
    }

    // ── baseline: suppressNav defaults to false, unaffected ──────────────

    @Test
    fun `open with no suppressNav keeps the ordinary nav bar and body bounds`() {
        val p = panel()
        p.open("clip")

        assertFalse(p.navSuppressedForTest())
        val body = p.bodyBoundsForTest()
        assertEquals(0f, body.y, 0f)
        assertEquals((kbh - ToolsNavLayout.BAR_H).toFloat(), body.h, 0.01f)
    }

    // ── the feature: suppressNav=true ─────────────────────────────────────

    @Test
    fun `open with suppressNav true hides the nav bar and gives the body the full panel`() {
        val p = panel()
        p.open("clip", suppressNav = true)

        assertTrue(p.navSuppressedForTest())
        val body = p.bodyBoundsForTest()
        assertEquals(0f, body.x, 0f)
        assertEquals(0f, body.y, 0f)
        assertEquals(kbw.toFloat(), body.w, 0.01f)
        assertEquals(kbh.toFloat(), body.h, 0.01f)
    }

    @Test
    fun `tapping where Back normally sits does nothing while nav is suppressed`() {
        val p = panel()
        p.open("clip", suppressNav = true)

        // Back's ordinary hfixed rect sits near the panel's own left/bottom —
        // same region ToolsNavLayoutTest pins for "hfixed Back".
        val backPx = ToolsNavLayout.backRect(kbw, kbh, "hfixed")
        val x = backPx.x + backPx.w / 2f
        val y = backPx.y + backPx.h / 2f
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(0, 0, MotionEvent.ACTION_UP, x, y, 0)
        p.onTouchEvent(down)
        p.onTouchEvent(up)
        down.recycle()
        up.recycle()

        assertTrue("a tap in the old Back region must not close a nav-suppressed panel", p.isOpen)
    }

    @Test
    fun `a later open without suppressNav restores the ordinary nav bar`() {
        val p = panel()
        p.open("clip", suppressNav = true)
        assertTrue(p.navSuppressedForTest())

        p.open("gif")
        assertFalse(p.navSuppressedForTest())
        assertEquals((kbh - ToolsNavLayout.BAR_H).toFloat(), p.bodyBoundsForTest().h, 0.01f)
    }

    // ── accessibility: nothing exposed in the suppressed region ───────────

    @Test
    fun `nav-suppressed panel exposes no Back or tab accessibility nodes`() {
        val p = panel()
        p.open("clip", suppressNav = true)

        val provider = p.getAccessibilityNodeProvider()
        val root = provider.createAccessibilityNodeInfo(android.view.View.NO_ID)
        assertEquals("the root node's only child is the open tab's own view while nav is suppressed",
            1, root?.childCount ?: 0)
        assertNull("no Back node while nav is suppressed", provider.createAccessibilityNodeInfo(0))
    }

    @Test
    fun `an ordinary open still exposes Back plus every visible tab`() {
        val p = panel()
        p.open("clip")

        val provider = p.getAccessibilityNodeProvider()
        val root = provider.createAccessibilityNodeInfo(android.view.View.NO_ID)
        // The open tab's own view, then Back and each tab.
        assertEquals(1 + 1 + NativeToolsPanel.DEFAULT_FIXED_TABS.size, root?.childCount ?: 0)
    }
}
