package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Trackpad Row's tokens on the LANDSCAPE board, end to end through the real [HorizKeebService]
 * wiring: a real touch on a quick-access button of [NativeLandscapeKeyboardView] reaches the
 * service's token path, the Tools Panel opens over the landscape board on the right tab, is usable
 * (a side-column nav that leaves the tab the board's full height), can be closed with Back, and the
 * board is back to typing afterwards. 2688 x 1215 px at xxhdpi — the phone this was reported on.
 *
 * Fixture technique: [HorizKeebServiceToolsRowModeTest]'s — a manually built board installed by
 * reflection plus the REAL private `ensureToolsPanel`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceLandscapeToolsTest {

    private class Fixture(
        val service: HorizKeebService,
        val container: FrameLayout,
        val view: NativeLandscapeKeyboardView,
    ) {
        val panel: NativeToolsPanel get() = DeviceParityHarness.field(service, "toolsPanel") as NativeToolsPanel
        var now = 2_000_000L

        fun relayout() {
            val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
        }

        /** A real touch through the container, so whatever is on top gets it. */
        fun touch(x: Float, y: Float, holdMs: Long = 40L, moves: List<Pair<Float, Float>> = emptyList()) {
            val t = now
            container.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
            for ((mx, my) in moves) {
                now += 16
                container.dispatchTouchEvent(MotionEvent.obtain(t, now, MotionEvent.ACTION_MOVE, mx, my, 0))
            }
            now += holdMs
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(holdMs))
            val (ux, uy) = moves.lastOrNull() ?: (x to y)
            container.dispatchTouchEvent(MotionEvent.obtain(t, now, MotionEvent.ACTION_UP, ux, uy, 0))
            // a panel that just opened has not been measured yet (a GONE child is skipped by layout)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            relayout()
        }

        /** Taps quick-access button [token], scrolling the strip to bring it in reach first. */
        fun tapButton(token: String, holdMs: Long = 40L) {
            val i = view.quickTokensForTest.indexOf(token)
            assertTrue("$token has a button in ${view.quickTokensForTest}", i >= 0)
            view.setQuickScrollForTest(i * LandportQuickRow.MIN_TILE_W)
            relayout()
            val r = view.quickTileRectPxForTest(token)!!
            touch(r.centerX(), r.centerY(), holdMs)
        }

        /** The panel's Back button, in container pixels — the side column's foot. */
        fun backCentre(): Pair<Float, Float> {
            val scale = view.width / LandportLayout.LW.toFloat()
            val kbh = Math.round(view.height / scale)
            val r = ToolsNavLayout.backRect(LandportLayout.LW, kbh, "vscroll")
            return (r.x + r.w / 2f) * scale to (r.y + r.h / 2f) * scale
        }

        val kbhDu: Int get() = Math.round(view.height / (view.width / LandportLayout.LW.toFloat()))

        class RailNode(val label: String, val rect: android.graphics.Rect, val visible: Boolean)

        /** The panel's accessibility nodes — Back, then the column's tabs — as drawn right now. */
        fun railNodes(): List<RailNode> {
            val provider = panel.accessibilityNodeProvider!!
            val out = ArrayList<RailNode>()
            var id = 0
            while (true) {
                val info = provider.createAccessibilityNodeInfo(id) ?: break
                val r = android.graphics.Rect().also { info.getBoundsInParent(it) }
                out += RailNode(info.contentDescription.toString(), r, info.isVisibleToUser)
                id++
            }
            return out
        }

        fun idOf(label: String): String = mapOf(
            "Clipboard" to "clip", "Emoji" to "emoji", "GIFs" to "gif", "Symbols" to "sym", "AI" to "ai",
            "Transform" to "xform", "Macros" to "macro", "Stickers" to "sticker", "Voice" to "voice", "Sign" to "sign",
            "Generator" to "pwgen", "Dictionary" to "define", "Recovery" to "recover", "Float" to "float", "Vernacular" to "vernacular",
        )[label] ?: error("no tab labelled $label")

        /** Taps the column's tab labelled [label] — dragging the column until it shows when it does not. */
        fun tapRailTab(label: String) {
            val scale = view.width / LandportLayout.LW.toFloat()
            var guard = 0
            while (railNodes().first { it.label == label }.visible.not() && guard++ < 12) {
                val x = 60f * scale
                // a finger moving up scrolls to later tabs, one moving down back to earlier ones
                val above = railNodes().first { it.label == label }.rect.top < 0
                if (above) touch(x, 60f * scale, moves = listOf(x to 150f * scale, x to 250f * scale))
                else touch(x, 250f * scale, moves = listOf(x to 150f * scale, x to 60f * scale))
            }
            val n = railNodes().first { it.label == label }
            assertTrue("$label is visible in the column", n.visible)
            touch(n.rect.exactCenterX(), n.rect.exactCenterY())
        }
    }

    private fun prefs(): SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    private fun build(seed: (SharedPreferences.Editor) -> Unit = {}): Fixture {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        prefs().edit().clear().putString("land_layout", "console").also(seed).commit()
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val container = FrameLayout(service)
        val view = NativeLandscapeKeyboardView(service)
        view.applyPrefs(prefs())
        view.listener = DeviceParityHarness.field(service, "nativeListener") as NativeKeyboardListener
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        DeviceParityHarness.setField(service, "nativeLandscapeView", view)
        DeviceParityHarness.setField(service, "usingNative", true)
        DeviceParityHarness.setField(service, "rootContainer", container)
        view.onFieldStart("see you")
        val f = Fixture(service, container, view)
        ToolsTabs.registerAll()
        DeviceParityHarness.call(service, "ensureToolsPanel", FrameLayout::class.java to container)
        f.relayout()
        DeviceParityHarness.call(service, "syncToolsPanelGeometry")
        DeviceParityHarness.call(service, "pushToolsNav")
        DeviceParityHarness.call(service, "pushToolsTheme")
        DeviceParityHarness.call(service, "refreshToolsCapabilities")
        f.relayout()
        return f
    }

    private val TAB_ROW = "emoji,tools,clip,gif,ai,xform,macro,sticker,voice,sign,pwgen,define"

    @Test
    fun `the board is landscape and its panel is told so`() {
        val f = build()
        assertTrue(RuntimeEnvironment.getApplication().resources.displayMetrics.let { it.widthPixels > it.heightPixels })
        assertEquals("vscroll", f.panel.navShapeForTest())
    }

    @Test
    fun `a real tap on each quick button opens that tab in the landscape panel and Back returns to typing`() {
        val f = build { it.putString("row_items", TAB_ROW) }
        val expected = listOf("emoji", "clip", "gif", "ai", "xform", "macro", "sticker", "voice", "sign", "pwgen", "define")
        for (token in expected) {
            assertFalse("$token: panel closed before the tap", f.panel.isOpen)
            f.tapButton(token)
            assertTrue("$token opened the panel", f.panel.isOpen)
            assertEquals(token, ToolsTabs.tabForToken(token), f.panel.currentTab)
            // landscape never enters portrait's row mode: the full nav (a side column here), no moved row
            assertFalse("$token: nav not suppressed", f.panel.navSuppressedForTest())
            assertNull("$token: no row mode", DeviceParityHarness.field(f.service, "toolsRowModeTabId"))
            assertEquals("vscroll", f.panel.navShapeForTest())
            // usable: the tab's body is the board's full height, beside the column, not under a bar
            val body = f.panel.bodyBoundsForTest()
            assertEquals("$token body top", 0f, body.y, 0f)
            assertEquals("$token body height", f.kbhDu.toFloat(), body.h, 0.5f)
            assertEquals("$token body starts after the column", ToolsNavLayout.VSCROLL_W, body.x, 0f)
            // closable: Back, a real tap in the column's foot
            val (bx, by) = f.backCentre()
            f.touch(bx, by)
            assertFalse("$token: Back closed the panel", f.panel.isOpen)
            // and the board is typing again — its buttons answer
            assertTrue(f.view.quickRowRectPxForTest() != null)
        }
    }

    @Test
    fun `the landscape panel gives its tab far more height than a bottom bar would`() {
        val f = build { it.putString("row_items", TAB_ROW) }
        f.tapButton("clip")
        val body = f.panel.bodyBoundsForTest()
        val bottomBarBody = f.kbhDu - ToolsNavLayout.BAR_H
        // at 2688 px a design unit is 0.28 dp: the board is ~127 dp, a bottom bar's body ~67 dp
        assertTrue("body ${body.h} du vs ${bottomBarBody} du under a bottom bar", body.h >= bottomBarBody * 1.8f)
        assertTrue(body.h * 0.28f >= 120f)
    }

    @Test
    fun `the column lists every tab the service offers, whatever the nav pick and the row's own buttons`() {
        // default row: emoji, tools, clip — all three reach a tab or the panel — and hfixed's seven
        val f = build { it.putString("row_items", "tools").putString("nav_bar_layout", "hfixed") }
        f.tapButton("tools")
        assertEquals("clip", f.panel.currentTab)
        val all = listOf("Back", "Clipboard", "Emoji", "GIFs", "Symbols", "AI", "Transform", "Macros", "Stickers", "Voice", "Sign", "Generator", "Dictionary")
        assertEquals(all, railLabels(f).take(all.size))

        // a row of buttons for most tabs drops none of them from the column: the strip is under the
        // panel, so in here the column is the only way to the next tab
        val g = build { it.putString("row_items", "clip,emoji,gif,ai,xform,macro,sticker,voice,sign,pwgen,define,tools").putString("nav_bar_layout", "hfixed") }
        g.tapButton("tools")
        assertEquals(all, railLabels(g).take(all.size))

        // hscroll / vscroll list every eligible tab too
        val h = build { it.putString("row_items", "tools").putString("nav_bar_layout", "hscroll") }
        h.tapButton("tools")
        assertEquals("vscroll", h.panel.navShapeForTest())
        assertEquals(all, railLabels(h).take(all.size))
    }

    @Test
    fun `with the user's own row, the panel opened from clip reaches the other tabs one tap at a time`() {
        val f = build { it.putString("row_items", "clip,emoji,gif,ai,xform,macro,sticker,voice,sign,pwgen,define,hand,tools") }
        f.tapButton("clip")
        assertEquals("clip", f.panel.currentTab)
        assertEquals("the open tab is the active one", SkinTheme().glowColor, f.panel.tabColorForTest("clip"))
        // every other tab the board's buttons reach is a tab in the column, tapped where it is drawn
        for ((label, id) in listOf("Emoji" to "emoji", "GIFs" to "gif", "AI" to "ai", "Transform" to "xform", "Macros" to "macro", "Stickers" to "sticker", "Voice" to "voice", "Sign" to "sign", "Generator" to "pwgen", "Dictionary" to "define", "Clipboard" to "clip")) {
            f.tapRailTab(label)
            assertTrue("$id: panel still open", f.panel.isOpen)
            assertEquals(id, f.panel.currentTab)
            assertEquals("$id is now the active tab", SkinTheme().glowColor, f.panel.tabColorForTest(id))
        }
        val (bx, by) = f.backCentre()
        f.touch(bx, by)
        assertFalse(f.panel.isOpen)
    }

    @Test
    fun `Back has a 44dp target on the phone, bigger than its pill, and the list ends where it begins`() {
        val f = build()
        f.tapButton("tools")
        val provider = f.panel.accessibilityNodeProvider!!
        val back = provider.createAccessibilityNodeInfo(0)!!
        assertEquals("Back", back.contentDescription.toString())
        val r = android.graphics.Rect().also { back.getBoundsInParent(it) }
        val dp = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        assertTrue("Back target ${r.height() / dp} dp", r.height() / dp >= 43.9f)
        assertTrue("and wide: ${r.width() / dp} dp", r.width() / dp >= 44f)
        // a real tap in the part of the target above the drawn pill closes the panel
        val scale = f.view.width / LandportLayout.LW.toFloat()
        val pill = ToolsNavLayout.backRect(LandportLayout.LW, f.kbhDu, "vscroll")
        f.touch((pill.x + pill.w / 2f) * scale, (pill.y - 12f) * scale)
        assertFalse("a tap just above the pill is still Back", f.panel.isOpen)
        // while a tap on the bottom tab of the list, just above the target, is that tab and no more
        f.tapButton("tools")
        val above = r.top.toFloat() - 6f
        f.touch(60f * scale, above)
        assertTrue("a tap above Back's target is not Back", f.panel.isOpen)
    }

    private fun railLabels(f: Fixture): List<String> {
        val provider = f.panel.accessibilityNodeProvider!!
        val out = ArrayList<String>()
        var id = 0
        while (true) {
            val info = provider.createAccessibilityNodeInfo(id) ?: break
            out += info.contentDescription.toString()
            id++
        }
        return out
    }

    @Test
    fun `the column scrolls by dragging and a tab in it switches the tab`() {
        val f = build { it.putString("row_items", "tools") }
        f.tapButton("tools")
        // fifteen 152 du tabs do not fit the ~300 du between the board's top and the Back target
        assertEquals(0f, f.panel.navScrollOffsetForTest(), 0f)
        val scale = f.view.width / LandportLayout.LW.toFloat()
        val x = 60f * scale
        f.touch(x, 200f * scale, moves = listOf(x to 150f * scale, x to 80f * scale, x to 20f * scale))
        assertTrue("dragging the column scrolls it", f.panel.navScrollOffsetForTest() > 0f)
        // tap a tab that is wholly visible after the scroll: the panel switches to it
        val shown = f.railNodes().filter { it.label != "Back" && it.visible }
        assertTrue("some tab is visible after the scroll: $shown", shown.isNotEmpty())
        val target = shown.first { it.label != "Clipboard" }
        f.touch(target.rect.exactCenterX(), target.rect.exactCenterY())
        assertEquals(f.idOf(target.label), f.panel.currentTab)
        assertTrue("it is a different tab than the one that was open", f.panel.currentTab != "clip")
    }

    @Test
    fun `holding tools opens the Float tab, like portrait`() {
        val f = build()
        f.tapButton("tools", holdMs = 700L)
        assertTrue(f.panel.isOpen)
        assertEquals(ToolsTabFloat.ID, f.panel.currentTab)
    }

    @Test
    fun `tapping tools reopens the last tab, then Back closes it`() {
        val f = build { it.putString("row_items", TAB_ROW) }
        f.tapButton("voice")
        assertEquals("voice", f.panel.currentTab)
        val (bx, by) = f.backCentre()
        f.touch(bx, by)
        assertFalse(f.panel.isOpen)
        f.tapButton("tools")
        assertTrue(f.panel.isOpen)
        assertEquals("voice", f.panel.currentTab)
    }

    @Test
    fun `the strip's buttons are reachable on the linear layout too, and open the same panel`() {
        val f = build { it.putString("land_layout", "linear").putString("row_items", TAB_ROW) }
        f.tapButton("emoji")
        assertEquals("emoji", f.panel.currentTab)
        val (bx, by) = f.backCentre()
        f.touch(bx, by)
        assertFalse(f.panel.isOpen)
        f.tapButton("define")
        assertEquals("define", f.panel.currentTab)
    }

    @Test
    fun `every tab the Trackpad Row can open is reachable from the landscape board`() {
        // the tokens the strip leaves out must not strand a tab. "hand" is the one tab that is meant to
        // be unreachable here (one-handed mode is portrait-only, and the panel's nav never lists it);
        // "fn" has no strip button (the default row would no longer fit the strip whole), so its tab
        // must be in the panel's landscape column — one tap from Tools — although portrait's nav omits it.
        val f = build { it.putString("row_items", "shift,sym,emoji,tools,clip,hand,punct,ctrl,alt,collapse,gif,ai,xform,macro,sticker,voice,sign,pwgen,define,pad,blank,fn") }
        f.tapButton("tools")
        val column = f.panel.navTabIds()
        for (t in LandportQuickRow.EXCLUDED) {
            val tab = ToolsTabs.tabForToken(t) ?: continue
            if (t == "hand") continue
            assertTrue("excluded token $t's tab $tab is in the landscape column $column", tab in column)
        }
        assertTrue("the Fn tab is reachable on the landscape board", ToolsTabFn.ID in column)
        f.touch(f.backCentre().first, f.backCentre().second)
        assertFalse(f.panel.isOpen)
        // and every other tab token has a button when it is on the row
        val shown = f.view.quickTokensForTest
        for (t in listOf("emoji", "clip", "gif", "ai", "xform", "macro", "sticker", "voice", "sign", "pwgen", "define")) {
            assertTrue("$t has a button", t in shown)
            assertNotNull(ToolsTabs.tabForToken(t))
        }
    }

    @Test
    fun `an edit to the Trackpad Row reaches the board through the service's own field-focus re-apply`() {
        val f = build { it.putString("row_items", "emoji,tools,clip") }
        assertEquals(listOf("emoji", "tools", "clip"), f.view.quickTokensForTest)
        prefs().edit().putString("row_items", "gif,voice").commit()
        // what onStartInputView's reuse branch does with the board
        f.view.applyPrefs(prefs(), null)
        DeviceParityHarness.call(f.service, "pushToolsNav")
        f.relayout()
        assertEquals(listOf("gif", "voice"), f.view.quickTokensForTest)
        f.tapButton("voice")
        assertEquals("voice", f.panel.currentTab)
    }
}
