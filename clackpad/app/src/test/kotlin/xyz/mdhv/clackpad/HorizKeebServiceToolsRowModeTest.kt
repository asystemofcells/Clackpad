package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * End-to-end coverage for "when opening one of the things that's outside (on
 * the Trackpad Row), we shouldn't show the bottom strip with the back button
 * and all that. The trackpad row remains and moves up to align with the top
 * edge of the keyboard." This class pins the WIRING across all three pieces
 * — [HorizKeebService.handleNativeToolsToken]'s own-icon-opens/own-icon-
 * closes toggle, [NativeToolsPanel]'s nav suppression (see
 * [NativeToolsPanelSuppressNavTest] for that class's own, narrower
 * coverage), and [NativeKeyboardView]'s row reposition (see
 * [NativeKeyboardViewToolsRowModeTest]) — actually happen TOGETHER on a real
 * [HorizKeebService], not just in isolation.
 *
 * Fixture technique: same as [HorizKeebServiceAppSuggestOverlayTest] — a
 * manually-built, measured/laid-out [NativeKeyboardView] installed via
 * reflection (Robolectric's own `onCreateInputView`/`onStartInputView` path
 * never reliably sizes the board for real pixel-geometry assertions — see
 * that class's own doc), plus a REAL [NativeToolsPanel] built through the
 * actual private `ensureToolsPanel` (not a hand-rolled stand-in — this test
 * is specifically about wiring `ensureToolsPanel` itself sets up, like
 * `onClosed`, so a copy that skips it would test nothing).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceToolsRowModeTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun setPrivateField(service: HorizKeebService, name: String, value: Any?) {
        val field = HorizKeebService::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(service, value)
    }

    private fun nativeListenerOf(service: HorizKeebService): NativeKeyboardListener {
        val field = HorizKeebService::class.java.getDeclaredField("nativeListener")
        field.isAccessible = true
        return field.get(service) as NativeKeyboardListener
    }

    private fun installNativeView(service: HorizKeebService): NativeKeyboardView {
        val prefs: SharedPreferences = service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = nativeListenerOf(service)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        setPrivateField(service, "nativeView", view)
        setPrivateField(service, "usingNative", true)
        return view
    }

    private fun installToolsPanel(service: HorizKeebService): NativeToolsPanel {
        ToolsTabs.registerAll()
        val method = HorizKeebService::class.java.getDeclaredMethod("ensureToolsPanel", FrameLayout::class.java)
        method.isAccessible = true
        return method.invoke(service, FrameLayout(service)) as NativeToolsPanel
    }

    private fun syncGeometry(service: HorizKeebService) {
        val method = HorizKeebService::class.java.getDeclaredMethod("syncToolsPanelGeometry")
        method.isAccessible = true
        method.invoke(service)
    }

    private fun pushNav(service: HorizKeebService) {
        val method = HorizKeebService::class.java.getDeclaredMethod("pushToolsNav")
        method.isAccessible = true
        method.invoke(service)
    }

    private data class Fixture(val service: HorizKeebService, val view: NativeKeyboardView, val panel: NativeToolsPanel)

    private fun buildFixture(): Fixture {
        val service = newService()
        val view = installNativeView(service)
        val panel = installToolsPanel(service)
        syncGeometry(service)
        pushNav(service)
        return Fixture(service, view, panel)
    }

    private fun handleToken(service: HorizKeebService, token: String) {
        val method = HorizKeebService::class.java.getDeclaredMethod("handleNativeToolsToken", String::class.java)
        method.isAccessible = true
        method.invoke(service, token)
    }

    /** Forces the synchronous relayout Robolectric won't fire on its own
     *  after [NativeKeyboardView.setToolsRowModeActive]'s `requestLayout()`.
     *  A plain re-`.layout()` with UNCHANGED bounds is a no-op in real
     *  Android — `View.layout()` only invokes `onLayout` when its own frame
     *  actually changed OR `PFLAG_LAYOUT_REQUIRED` is set, and that flag is
     *  only (re)set by a forced `measure()` pass — so this re-measures at
     *  the SAME 1637px width [installNativeView] used before re-laying out,
     *  same technique [NativeKeyboardViewToolsRowModeTest] uses. */
    private fun relayout(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private val ordinaryFuncY = PortraitLayout.compute(PortraitGeometryInput()).funcY

    // ── opening from the row ──────────────────────────────────────────────

    @Test
    fun `tapping a Trackpad Row icon opens its tab with the nav bar suppressed and the row moved to the top`() {
        val (service, view, panel) = buildFixture()

        handleToken(service, "clip")
        relayout(view)

        assertEquals(View.VISIBLE, panel.visibility)
        assertEquals("clip", panel.currentTab)
        assertTrue("opening from the row must suppress the panel's own nav bar", panel.navSuppressedForTest())
        assertTrue(view.toolsRowModeActiveForTest())
        assertEquals("the row must sit at the keyboard's literal top edge", 0, view.functionRowTopForTest())
    }

    @Test
    fun `entering row mode reserves exactly one function-row band atop the panel's own container`() {
        val (service, view, panel) = buildFixture()
        handleToken(service, "clip")

        val lp = panel.layoutParams as FrameLayout.LayoutParams
        // scale==1 at this fixture's 1637px width, so the margin equals FUNC_H exactly.
        assertEquals(PortraitLayout.FUNC_H, lp.topMargin)
        assertEquals(view.height - PortraitLayout.FUNC_H, panel.bodyBoundsForTest().h.toInt())
    }

    // ── closing: re-tap the SAME row icon ────────────────────────────────

    @Test
    fun `tapping the same row icon again closes the panel and restores the ordinary layout`() {
        val (service, view, panel) = buildFixture()
        handleToken(service, "clip")
        relayout(view)
        assertTrue(panel.navSuppressedForTest())

        handleToken(service, "clip")

        assertEquals(View.GONE, panel.visibility)
        assertFalse("row mode must not outlive the panel closing", view.toolsRowModeActiveForTest())
        val lp = panel.layoutParams as FrameLayout.LayoutParams
        assertEquals("the reserved top margin must be given back", 0, lp.topMargin)
        relayout(view)
        assertEquals(ordinaryFuncY, view.functionRowTopForTest())
    }

    // ── switching row-mode tabs via a DIFFERENT row icon ─────────────────

    @Test
    fun `tapping a different row icon while in row mode switches tabs and stays in row mode`() {
        val (service, view, panel) = buildFixture()
        handleToken(service, "clip")
        relayout(view)

        handleToken(service, "emoji")
        relayout(view)

        assertEquals(View.VISIBLE, panel.visibility)
        assertEquals("emoji", panel.currentTab)
        assertTrue("switching row tabs must stay in row mode, not fall back to full nav",
            panel.navSuppressedForTest())
        assertEquals(0, view.functionRowTopForTest())
    }

    // ── the generic "tools" icon is the other way out ────────────────────

    @Test
    fun `tapping the generic tools icon from row mode switches to full-nav mode`() {
        val (service, view, panel) = buildFixture()
        handleToken(service, "clip")
        relayout(view)
        assertTrue(panel.navSuppressedForTest())

        handleToken(service, "tools")
        relayout(view)

        assertEquals(View.VISIBLE, panel.visibility)
        assertFalse("the generic tools icon must always show the full nav", panel.navSuppressedForTest())
        assertFalse(view.toolsRowModeActiveForTest())
        assertEquals(ordinaryFuncY, view.functionRowTopForTest())
        val lp = panel.layoutParams as FrameLayout.LayoutParams
        assertEquals(0, lp.topMargin)
    }

    // ── an in-tab search must not silently drop row mode ─────────────────

    @Test
    fun `returning from an in-tab search restores row mode if it was active before the search`() {
        val (service, _, panel) = buildFixture()
        handleToken(service, "clip")
        assertTrue(panel.navSuppressedForTest())

        val openSearch = HorizKeebService::class.java.getDeclaredMethod(
            "doOpenKeyboardSearch", KeyboardSearchKind::class.java, String::class.java,
            String::class.java, String::class.java, ToolsHost.KeyboardSearchCallback::class.java,
        )
        openSearch.isAccessible = true
        openSearch.invoke(service, KeyboardSearchKind.CLIP, "clip", "", "", null)
        assertEquals("an in-tab search hands the board over, closing the panel underneath it",
            View.GONE, panel.visibility)

        val exitSearch = HorizKeebService::class.java.getDeclaredMethod("exitSearchToPanel")
        exitSearch.isAccessible = true
        exitSearch.invoke(service)

        assertEquals(View.VISIBLE, panel.visibility)
        assertTrue("row mode must survive a round trip through an in-tab search, not silently " +
            "promote the user into the full-nav panel they never asked to see",
            panel.navSuppressedForTest())
    }

    @Test
    fun `returning from an in-tab search opened from full-nav mode stays in full-nav mode`() {
        val (service, _, panel) = buildFixture()
        handleToken(service, "tools") // ordinary full-nav open
        assertFalse(panel.navSuppressedForTest())

        val openSearch = HorizKeebService::class.java.getDeclaredMethod(
            "doOpenKeyboardSearch", KeyboardSearchKind::class.java, String::class.java,
            String::class.java, String::class.java, ToolsHost.KeyboardSearchCallback::class.java,
        )
        openSearch.isAccessible = true
        openSearch.invoke(service, KeyboardSearchKind.CLIP, "clip", "", "", null)

        val exitSearch = HorizKeebService::class.java.getDeclaredMethod("exitSearchToPanel")
        exitSearch.isAccessible = true
        exitSearch.invoke(service)

        assertFalse("a search opened from the full-nav panel must return to the full-nav panel",
            panel.navSuppressedForTest())
    }
}
